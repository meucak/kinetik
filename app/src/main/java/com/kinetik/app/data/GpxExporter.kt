package com.kinetik.app.data

import com.kinetik.app.tracking.RouteGapResolver
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class GpxActivityType(val key: String, val gpxTag: String) {
    CYCLING("cycling", "cycling"),
    RUNNING("running", "running"),
    WALKING("walking", "walking"),
    HIKING("hiking", "hiking");

    companion object {
        fun fromKey(key: String?): GpxActivityType =
            entries.firstOrNull { it.key == key } ?: CYCLING
    }
}

object GpxExporter {

    private const val MIN_EXPORT_POINTS = 2
    private const val MAX_FILE_SLUG_LENGTH = 48
    private val FILE_DATE_FORMAT: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyyMMdd_HHmm", Locale.US).withZone(ZoneOffset.UTC)

    /**
     * Serializes a [TripDetail] into a Strava-compatible GPX 1.1 document without elevation (<ele>).
     * Splits `<trkseg>` whenever [RouteGapResolver.isGapStep] detects a signal outage or pause-jump,
     * preventing straight-line artifacts across discontinuities.
     *
     * Returns null if fewer than 2 valid track points exist.
     */
    fun toGpx(
        detail: TripDetail,
        activityType: GpxActivityType = GpxActivityType.CYCLING,
        creator: String = "Kinetik"
    ): String? {
        val validPoints = sanitizePoints(detail.points)
        if (validPoints.size < MIN_EXPORT_POINTS) return null

        val segments = splitIntoSegments(validPoints)
        val safeTitle = escapeXml(detail.summary.title.ifBlank { "Kinetik Trip" })
        val safeCreator = escapeXml(creator.ifBlank { "Kinetik" })
        val safeType = escapeXml(activityType.gpxTag)
        val metadataTimeMs = if (detail.summary.startedAtMs > 0L) {
            detail.summary.startedAtMs
        } else {
            validPoints.first().timestampMs
        }

        val sb = StringBuilder(validPoints.size * 72 + 512)
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"").append(safeCreator).append("\" ")
        sb.append("xmlns=\"http://www.topografix.com/GPX/1/1\" ")
        sb.append("xmlns:xsi=\"http://www.w3.org/2001/XMLSchema-instance\" ")
        sb.append("xsi:schemaLocation=\"http://www.topografix.com/GPX/1/1 ")
        sb.append("http://www.topografix.com/GPX/1/1/gpx.xsd\">\n")

        sb.append("  <metadata>\n")
        sb.append("    <name>").append(safeTitle).append("</name>\n")
        sb.append("    <time>").append(formatIsoUtc(metadataTimeMs)).append("</time>\n")
        sb.append("  </metadata>\n")

        sb.append("  <trk>\n")
        sb.append("    <name>").append(safeTitle).append("</name>\n")
        sb.append("    <type>").append(safeType).append("</type>\n")

        for (segment in segments) {
            sb.append("    <trkseg>\n")
            for (pt in segment) {
                sb.append("      <trkpt lat=\"")
                    .append(formatCoord(pt.lat))
                    .append("\" lon=\"")
                    .append(formatCoord(pt.lon))
                    .append("\"><time>")
                    .append(formatIsoUtc(pt.timestampMs))
                    .append("</time></trkpt>\n")
            }
            sb.append("    </trkseg>\n")
        }

        sb.append("  </trk>\n")
        sb.append("</gpx>\n")
        return sb.toString()
    }

    /**
     * Generates a filesystem-safe `.gpx` filename using the UTC start timestamp and sanitized title.
     */
    fun buildFileName(summary: TripSummary): String {
        val datePart = if (summary.startedAtMs > 0L) {
            FILE_DATE_FORMAT.format(Instant.ofEpochMilli(summary.startedAtMs))
        } else {
            "trip_${summary.id}"
        }
        val slug = sanitizeFileSlug(summary.title)
        return if (slug.isNotEmpty()) {
            "kinetik_${datePart}_${slug}.gpx"
        } else {
            "kinetik_${datePart}.gpx"
        }
    }

    internal fun sanitizePoints(points: List<TrackPoint>): List<TrackPoint> {
        if (points.isEmpty()) return emptyList()
        val filtered = ArrayList<TrackPoint>(points.size)
        var nonDecreasing = true
        var prevTs = Long.MIN_VALUE

        for (pt in points) {
            if (!pt.lat.isFinite() || !pt.lon.isFinite()) continue
            if (pt.lat !in -90.0..90.0 || pt.lon !in -180.0..180.0) continue
            if (pt.timestampMs <= 0L) continue
            if (pt.timestampMs < prevTs) nonDecreasing = false
            prevTs = pt.timestampMs
            filtered.add(pt)
        }

        if (!nonDecreasing) {
            filtered.sortBy { it.timestampMs }
        }
        return filtered
    }

    internal fun splitIntoSegments(points: List<TrackPoint>): List<List<TrackPoint>> {
        if (points.isEmpty()) return emptyList()
        val segments = ArrayList<List<TrackPoint>>()
        var current = ArrayList<TrackPoint>()
        current.add(points[0])

        for (i in 1 until points.size) {
            val prev = points[i - 1]
            val curr = points[i]
            if (RouteGapResolver.isGapStep(prev, curr)) {
                segments.add(current)
                current = ArrayList()
            }
            current.add(curr)
        }
        if (current.isNotEmpty()) {
            segments.add(current)
        }
        return segments
    }

    internal fun formatCoord(value: Double): String =
        String.format(Locale.US, "%.6f", value)

    internal fun formatIsoUtc(timestampMs: Long): String =
        Instant.ofEpochMilli(timestampMs).toString()

    internal fun escapeXml(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when {
                ch == '&' -> sb.append("&amp;")
                ch == '<' -> sb.append("&lt;")
                ch == '>' -> sb.append("&gt;")
                ch == '"' -> sb.append("&quot;")
                ch == '\'' -> sb.append("&apos;")
                ch.code in 0x00..0x08 || ch.code == 0x0B || ch.code == 0x0C || ch.code in 0x0E..0x1F -> Unit
                else -> sb.append(ch)
            }
        }
        return sb.toString().trim()
    }

    internal fun sanitizeFileSlug(raw: String): String {
        val sb = StringBuilder(raw.length)
        var lastWasUnderscore = false
        for (ch in raw) {
            val mapped = when (ch) {
                'Ç', 'ç' -> 'c'
                'Ğ', 'ğ' -> 'g'
                'İ', 'I', 'ı' -> 'i'
                'Ö', 'ö' -> 'o'
                'Ş', 'ş' -> 's'
                'Ü', 'ü' -> 'u'
                in 'a'..'z', in '0'..'9' -> ch
                in 'A'..'Z' -> ch.lowercaseChar()
                else -> '_'
            }
            if (mapped == '_') {
                if (!lastWasUnderscore && sb.isNotEmpty()) {
                    sb.append('_')
                    lastWasUnderscore = true
                }
            } else {
                sb.append(mapped)
                lastWasUnderscore = false
            }
            if (sb.length >= MAX_FILE_SLUG_LENGTH) break
        }
        return sb.toString().trim('_')
    }
}
