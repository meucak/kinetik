package com.kinetik.app.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.DecelerateInterpolator
import androidx.core.content.ContextCompat
import com.kinetik.app.R
import java.util.Locale
import kotlin.math.abs
import kotlin.math.min

/**
 * Custom Canvas 7-segment LED speedometer for S13 Scandinavian Cockpit.
 * Draws crisp beveled hexagonal LED segments with dim unlit segments, zero blur/glow,
 * and a 2dp hairline speed bar below.
 */
class SevenSegmentSpeedView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : View(context, attrs, defStyleAttr) {

    private var renderedSpeedKmh: Float = 0f
    private var speedAnimator: ValueAnimator? = null
    private val decelerateInterpolator = DecelerateInterpolator()

    var speedKmh: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 199.9f)
            if (abs(field - clamped) < 0.05f && !(clamped == 0f && field != 0f)) {
                return
            }
            field = clamped

            if (visibility != VISIBLE || !isAttachedToWindow) {
                speedAnimator?.cancel()
                renderedSpeedKmh = clamped
                invalidate()
                return
            }

            if (clamped == 0f && abs(renderedSpeedKmh) < 0.6f) {
                speedAnimator?.cancel()
                renderedSpeedKmh = 0f
                invalidate()
                return
            }

            speedAnimator?.cancel()
            val startVal = renderedSpeedKmh
            speedAnimator = ValueAnimator.ofFloat(startVal, clamped).apply {
                duration = 220L
                interpolator = decelerateInterpolator
                addUpdateListener { anim ->
                    renderedSpeedKmh = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        if (visibility != VISIBLE) {
            speedAnimator?.cancel()
            renderedSpeedKmh = speedKmh
        }
    }

    override fun onDetachedFromWindow() {
        speedAnimator?.cancel()
        speedAnimator = null
        super.onDetachedFromWindow()
    }

    var isMountActive: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isPaused: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    private val unlitColor = ContextCompat.getColor(context, R.color.led_unlit)
    private val inkPrimary = ContextCompat.getColor(context, R.color.ink_primary)
    private val inkSecondary = ContextCompat.getColor(context, R.color.ink_secondary)
    private val goldColor = ContextCompat.getColor(context, R.color.accent_gold)
    private val hairlineColor = ContextCompat.getColor(context, R.color.hairline)

    private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = inkSecondary
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        letterSpacing = 0.16f
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val tickPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = hairlineColor
        strokeWidth = 2f
    }

    private val segPath = Path()
    private val skewMatrix = Matrix()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val density = resources.displayMetrics.density
        val unitHeight = 18f * density
        val barAreaHeight = 14f * density
        val digitAreaHeight = (h - unitHeight - barAreaHeight - 16f * density).coerceAtLeast(48f * density)
        val digitH = digitAreaHeight
        val digitW = digitH * 0.56f
        val gap = digitH * 0.11f
        val dotSpace = digitH * 0.13f

        val formatted = String.format(Locale.US, "%.1f", renderedSpeedKmh)
        val parts = formatted.split('.')
        val intPart = parts[0]
        val decChar = parts.getOrElse(1) { "0" }[0]

        // Show 2 integer slots normally (" 0.0" or "24.8"), or 3 if >= 100 ("104.2")
        val displaySlots: List<Char?> = if (intPart.length >= 3) {
            listOf(intPart[0], intPart[1], intPart[2], decChar)
        } else if (intPart.length == 2) {
            listOf(intPart[0], intPart[1], decChar)
        } else {
            listOf(null, intPart[0], decChar)
        }

        val intSlotCount = displaySlots.size - 1
        val totalRawW = displaySlots.size * digitW + (displaySlots.size - 1) * gap + dotSpace
        val scale = min(1f, (w * 0.88f) / totalRawW)

        val scaledDigitW = digitW * scale
        val scaledDigitH = digitH * scale
        val scaledGap = gap * scale
        val scaledDotSpace = dotSpace * scale
        val totalW = displaySlots.size * scaledDigitW + (displaySlots.size - 1) * scaledGap + scaledDotSpace

        val startX = (w - totalW) / 2f
        val topY = ((h - unitHeight - barAreaHeight - scaledDigitH) / 2f).coerceAtLeast(4f * density)

        val litColor = when {
            isPaused -> inkSecondary
            isMountActive -> goldColor
            else -> inkPrimary
        }

        val thickness = scaledDigitH * 0.105f

        var curX = startX
        for (idx in displaySlots.indices) {
            val ch = displaySlots[idx]
            val mask = if (ch == null) 0 else DIGIT_MASKS[ch - '0']

            canvas.save()
            skewMatrix.reset()
            // Subtle 5-degree forward automotive slant anchored at digit center
            skewMatrix.setSkew(-0.085f, 0f, curX + scaledDigitW / 2f, topY + scaledDigitH / 2f)
            canvas.concat(skewMatrix)

            drawSevenSegments(canvas, curX, topY, scaledDigitW, scaledDigitH, thickness, mask, litColor)
            canvas.restore()

            curX += scaledDigitW
            if (idx == intSlotCount - 1) {
                // Draw decimal LED dot
                val dotR = thickness * 0.52f
                val dotCx = curX + (scaledGap + scaledDotSpace) * 0.48f
                val dotCy = topY + scaledDigitH - dotR
                segPaint.color = litColor
                canvas.drawRect(dotCx - dotR, dotCy - dotR, dotCx + dotR, dotCy + dotR, segPaint)
                curX += scaledGap + scaledDotSpace
            } else {
                curX += scaledGap
            }
        }

        // Unit label ("KM/H")
        val unitY = topY + scaledDigitH + unitHeight * 0.85f
        unitPaint.textSize = 11f * density
        unitPaint.color = if (isMountActive && !isPaused) goldColor else inkSecondary
        canvas.drawText("KM/H", w / 2f, unitY, unitPaint)

        // 2dp hairline speed bar (0..50 km/h) with subtle tick marks
        val barW = min(w * 0.62f, 240f * density)
        val barLeft = (w - barW) / 2f
        val barTop = unitY + 8f * density
        val barH = 2f * density

        barPaint.color = hairlineColor
        canvas.drawRect(barLeft, barTop, barLeft + barW, barTop + barH, barPaint)

        val fillFrac = (renderedSpeedKmh / 50f).coerceIn(0f, 1f)
        if (fillFrac > 0f) {
            barPaint.color = if (isPaused) inkSecondary else goldColor
            canvas.drawRect(barLeft, barTop, barLeft + barW * fillFrac, barTop + barH, barPaint)
        }

        // Tick marks at 20%, 40%, 60%, 80% (10/20/30/40 km/h)
        for (t in 1..4) {
            val tx = barLeft + barW * (t * 0.2f)
            canvas.drawLine(tx, barTop - 2f * density, tx, barTop + barH + 2f * density, tickPaint)
        }
    }

    private fun drawSevenSegments(
        canvas: Canvas,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        t: Float,
        mask: Int,
        litColor: Int
    ) {
        val midY = y + h / 2f
        val pad = t * 0.18f

        // Segment bit order: A(0), B(1), C(2), D(3), E(4), F(5), G(6)
        drawHorizSeg(canvas, x + pad, x + w - pad, y, t, (mask and 1) != 0, litColor) // A
        drawVertSeg(canvas, x + w - t, y + pad, midY - pad * 0.5f, t, (mask and 2) != 0, litColor) // B
        drawVertSeg(canvas, x + w - t, midY + pad * 0.5f, y + h - pad, t, (mask and 4) != 0, litColor) // C
        drawHorizSeg(canvas, x + pad, x + w - pad, y + h - t, t, (mask and 8) != 0, litColor) // D
        drawVertSeg(canvas, x, midY + pad * 0.5f, y + h - pad, t, (mask and 16) != 0, litColor) // E
        drawVertSeg(canvas, x, y + pad, midY - pad * 0.5f, t, (mask and 32) != 0, litColor) // F
        drawHorizSeg(canvas, x + pad, x + w - pad, midY - t / 2f, t, (mask and 64) != 0, litColor) // G
    }

    private fun drawHorizSeg(
        canvas: Canvas,
        x1: Float,
        x2: Float,
        y: Float,
        t: Float,
        lit: Boolean,
        litColor: Int
    ) {
        val bevel = t * 0.5f
        segPath.reset()
        segPath.moveTo(x1 + bevel, y)
        segPath.lineTo(x2 - bevel, y)
        segPath.lineTo(x2, y + bevel)
        segPath.lineTo(x2 - bevel, y + t)
        segPath.lineTo(x1 + bevel, y + t)
        segPath.lineTo(x1, y + bevel)
        segPath.close()
        segPaint.color = if (lit) litColor else unlitColor
        canvas.drawPath(segPath, segPaint)
    }

    private fun drawVertSeg(
        canvas: Canvas,
        x: Float,
        y1: Float,
        y2: Float,
        t: Float,
        lit: Boolean,
        litColor: Int
    ) {
        val bevel = t * 0.5f
        segPath.reset()
        segPath.moveTo(x + bevel, y1)
        segPath.lineTo(x + t, y1 + bevel)
        segPath.lineTo(x + t, y2 - bevel)
        segPath.lineTo(x + bevel, y2)
        segPath.lineTo(x, y2 - bevel)
        segPath.lineTo(x, y1 + bevel)
        segPath.close()
        segPaint.color = if (lit) litColor else unlitColor
        canvas.drawPath(segPath, segPaint)
    }

    companion object {
        // Bitmask: A=1, B=2, C=4, D=8, E=16, F=32, G=64
        private val DIGIT_MASKS = intArrayOf(
            0b0111111, // 0
            0b0000110, // 1
            0b1011011, // 2
            0b1001111, // 3
            0b1100110, // 4
            0b1101101, // 5
            0b1111101, // 6
            0b0000111, // 7
            0b1111111, // 8
            0b1101111  // 9
        )
    }
}
