package com.kinetik.app.spicy

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PointF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import kotlin.math.hypot
import kotlin.math.min

class SpicyDrawCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    var isDrawingEnabled: Boolean = true

    private val rawStrokes = ArrayList<MutableList<PointF>>()
    private var activeStroke: MutableList<PointF>? = null
    private var normPreviewStrokes: List<List<NormPoint>> = emptyList()

    private val bgPaint = Paint().apply {
        color = Color.parseColor("#111317")
        style = Paint.Style.FILL
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#252A33")
        strokeWidth = 1f * resources.displayMetrics.density
        style = Paint.Style.STROKE
    }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#D4AF37")
        strokeWidth = 3.5f * resources.displayMetrics.density
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val startDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.parseColor("#4ADE80")
        style = Paint.Style.FILL
    }
    private val path = Path()

    fun undo() {
        if (rawStrokes.isNotEmpty()) {
            rawStrokes.removeAt(rawStrokes.lastIndex)
            invalidate()
        }
    }

    fun clear() {
        rawStrokes.clear()
        activeStroke = null
        normPreviewStrokes = emptyList()
        invalidate()
    }

    fun hasDrawing(): Boolean =
        rawStrokes.any { it.size >= 2 } || normPreviewStrokes.any { it.size >= 2 }

    fun setNormalizedStrokes(strokes: List<List<NormPoint>>) {
        normPreviewStrokes = strokes
        rawStrokes.clear()
        activeStroke = null
        invalidate()
    }

    fun getNormalizedStrokes(): List<List<NormPoint>> {
        if (!isDrawingEnabled || normPreviewStrokes.isNotEmpty()) {
            return normPreviewStrokes.filter { it.size >= 2 }
        }
        val valid = rawStrokes.filter { it.size >= 2 }
        if (valid.isEmpty()) return emptyList()

        val side = min(width, height).coerceAtLeast(1).toFloat()
        val ox = (width - side) * 0.5f
        val oy = (height - side) * 0.5f
        return valid.map { st ->
            st.map { pt ->
                NormPoint(
                    x = ((pt.x - ox) / side).coerceIn(0f, 1f),
                    y = ((pt.y - oy) / side).coerceIn(0f, 1f)
                )
            }
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isDrawingEnabled) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                normPreviewStrokes = emptyList()
                val st = ArrayList<PointF>()
                st.add(PointF(event.x.coerceIn(0f, width.toFloat()), event.y.coerceIn(0f, height.toFloat())))
                rawStrokes.add(st)
                activeStroke = st
                invalidate()
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val st = activeStroke ?: return false
                val nx = event.x.coerceIn(0f, width.toFloat())
                val ny = event.y.coerceIn(0f, height.toFloat())
                val last = st.lastOrNull()
                if (last == null || hypot((nx - last.x).toDouble(), (ny - last.y).toDouble()) >= 4.0) {
                    st.add(PointF(nx, ny))
                    invalidate()
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                activeStroke = null
                invalidate()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        canvas.drawRect(0f, 0f, w, h, bgPaint)

        // Subtle 4x4 grid
        for (i in 1..3) {
            val gx = w * (i / 4f)
            val gy = h * (i / 4f)
            canvas.drawLine(gx, 0f, gx, h, gridPaint)
            canvas.drawLine(0f, gy, w, gy, gridPaint)
        }

        val dotRadius = 5f * resources.displayMetrics.density
        if (normPreviewStrokes.isNotEmpty()) {
            val side = min(w, h)
            val ox = (w - side) * 0.5f
            val oy = (h - side) * 0.5f
            var firstPt: PointF? = null
            for (st in normPreviewStrokes) {
                if (st.size < 2) continue
                path.reset()
                st.forEachIndexed { idx, p ->
                    val px = ox + p.x * side
                    val py = oy + p.y * side
                    if (idx == 0) {
                        path.moveTo(px, py)
                        if (firstPt == null) firstPt = PointF(px, py)
                    } else {
                        path.lineTo(px, py)
                    }
                }
                canvas.drawPath(path, strokePaint)
            }
            firstPt?.let { canvas.drawCircle(it.x, it.y, dotRadius, startDotPaint) }
        } else {
            var firstPt: PointF? = null
            for (st in rawStrokes) {
                if (st.size < 2) continue
                path.reset()
                st.forEachIndexed { idx, pt ->
                    if (idx == 0) {
                        path.moveTo(pt.x, pt.y)
                        if (firstPt == null) firstPt = pt
                    } else {
                        path.lineTo(pt.x, pt.y)
                    }
                }
                canvas.drawPath(path, strokePaint)
            }
            firstPt?.let { canvas.drawCircle(it.x, it.y, dotRadius, startDotPaint) }
        }
    }
}
