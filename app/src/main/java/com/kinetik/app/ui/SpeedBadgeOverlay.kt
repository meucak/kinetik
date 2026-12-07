package com.kinetik.app.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Point
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Typeface
import androidx.core.content.ContextCompat
import com.kinetik.app.R
import com.kinetik.app.data.SpeedSegment
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Overlay
import java.util.Locale

/**
 * Draws S13-styled average speed badges at each segment's midpoint,
 * automatically hiding overlapping badges when zoomed out.
 */
class SpeedBadgeOverlay(
    context: Context,
    private val segments: List<SpeedSegment>
) : Overlay() {

    private val density = context.resources.displayMetrics.density
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.oled_void)
        style = Paint.Style.FILL
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.accent_gold)
        style = Paint.Style.STROKE
        strokeWidth = 1.2f * density
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.ink_primary)
        textSize = 11.5f * density
        typeface = Typeface.create("monospace", Typeface.BOLD)
        fontFeatureSettings = "tnum"
        textAlign = Paint.Align.CENTER
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = ContextCompat.getColor(context, R.color.accent_gold)
        style = Paint.Style.FILL
    }

    private val screenPt = Point()
    private val textBounds = Rect()
    private val placedRects = ArrayList<RectF>()

    override fun draw(canvas: Canvas, mapView: MapView, shadow: Boolean) {
        if (shadow || segments.isEmpty()) return

        val projection = mapView.projection
        val padH = 7f * density
        val padV = 4f * density
        val margin = 6f * density
        val corner = 2f * density

        placedRects.clear()

        for (seg in segments) {
            projection.toPixels(GeoPoint(seg.midLat, seg.midLon), screenPt)
            val label = String.format(Locale.US, "%.1f km/h", seg.avgSpeedKmh)
            textPaint.getTextBounds(label, 0, label.length, textBounds)

            val boxW = textBounds.width() + padH * 2f
            val boxH = textBounds.height() + padV * 2f
            val left = screenPt.x - boxW / 2f
            val top = screenPt.y - boxH / 2f
            val candidate = RectF(left - margin, top - margin, left + boxW + margin, top + boxH + margin)

            val collides = placedRects.any { RectF.intersects(it, candidate) }
            if (collides) continue
            placedRects.add(candidate)

            val drawRect = RectF(left, top, left + boxW, top + boxH)
            canvas.drawRoundRect(drawRect, corner, corner, fillPaint)
            canvas.drawRoundRect(drawRect, corner, corner, borderPaint)

            val textY = drawRect.centerY() - (textPaint.descent() + textPaint.ascent()) / 2f
            canvas.drawText(label, drawRect.centerX(), textY, textPaint)

            // Tiny gold anchor tick on bottom edge
            canvas.drawCircle(screenPt.x.toFloat(), drawRect.bottom, 2f * density, dotPaint)
        }
    }
}
