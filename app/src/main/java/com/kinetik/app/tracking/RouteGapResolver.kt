package com.kinetik.app.tracking

import com.kinetik.app.data.TrackPoint
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

object RouteGapResolver {

    const val GAP_MIN_TIME_MS = 25_000L
    const val GAP_MIN_DIST_M = 250.0
    const val GAP_FORCE_DIST_M = 800.0
    const val COARSE_GAP_DIST_M = 150.0

    private const val MAX_HINTS_PER_SPAN = 12
    private const val OSRM_BASE_URL = "https://router.project-osrm.org"
    private const val HTTP_TIMEOUT_MS = 10_000

    data class GapSpan(
        val startIndex: Int,
        val endIndex: Int,
        val hintIndices: List<Int>
    )

    data class ReconstructResult(
        val points: List<TrackPoint>,
        val resolvedCount: Int,
        val failedCount: Int,
        val totalDistanceM: Double,
        val avgSpeedKmh: Float
    )

    fun isGapStep(a: TrackPoint, b: TrackPoint): Boolean {
        if (a.isReconstructed || b.isReconstructed) return false
        val dtMs = (b.timestampMs - a.timestampMs).coerceAtLeast(0L)
        val distM = SpeedFilter.haversineMeters(a.lat, a.lon, b.lat, b.lon)
        return (dtMs >= GAP_MIN_TIME_MS && distM >= GAP_MIN_DIST_M) ||
            distM >= GAP_FORCE_DIST_M ||
            ((a.isCoarse || b.isCoarse) && distM >= COARSE_GAP_DIST_M)
    }

    fun detectGapSpans(points: List<TrackPoint>): List<GapSpan> {
        if (points.size < 2) return emptyList()
        val spans = ArrayList<GapSpan>()
        val n = points.size
        var minAllowedStart = 0
        var i = 0

        while (i < n - 1) {
            if (!isGapStep(points[i], points[i + 1])) {
                i++
                continue
            }

            var startIdx = i
            while (startIdx > minAllowedStart && points[startIdx].isCoarse) {
                startIdx--
            }

            var endIdx = i + 1
            while (endIdx < n - 1 && (points[endIdx].isCoarse || isGapStep(points[endIdx], points[endIdx + 1]))) {
                endIdx++
            }

            val allInterior = (startIdx + 1 until endIdx).filter { points[it].isCoarse }
            val hints = sampleHints(allInterior, MAX_HINTS_PER_SPAN)
            spans.add(GapSpan(startIndex = startIdx, endIndex = endIdx, hintIndices = hints))

            minAllowedStart = endIdx
            i = endIdx
        }
        return spans
    }

    private fun sampleHints(indices: List<Int>, maxCount: Int): List<Int> {
        if (indices.size <= maxCount) return indices
        val sampled = ArrayList<Int>(maxCount)
        val step = (indices.size - 1).toDouble() / (maxCount - 1).toDouble()
        for (k in 0 until maxCount) {
            sampled.add(indices[(k * step).roundToInt().coerceIn(0, indices.size - 1)])
        }
        return sampled.distinct()
    }

    fun reconstructGaps(points: List<TrackPoint>): ReconstructResult {
        val spans = detectGapSpans(points)
        if (spans.isEmpty()) {
            val (dist, avg) = computeTrackStats(points)
            return ReconstructResult(points, 0, 0, dist, avg)
        }

        val replacements = LinkedHashMap<GapSpan, List<TrackPoint>>()
        var resolved = 0
        var failed = 0

        for (span in spans) {
            val startPt = points[span.startIndex]
            val endPt = points[span.endIndex]
            val directDist = SpeedFilter.haversineMeters(startPt.lat, startPt.lon, endPt.lat, endPt.lon)

            val entryBearing = if (span.startIndex > 0) {
                calculateBearingDeg(points[span.startIndex - 1], startPt)
            } else {
                null
            }
            val exitBearing = if (span.endIndex < points.size - 1) {
                calculateBearingDeg(endPt, points[span.endIndex + 1])
            } else {
                null
            }

            val roadLatLons = fetchOsrmRoadForSpan(
                points = points,
                span = span,
                entryBearing = entryBearing,
                exitBearing = exitBearing
            )

            if (roadLatLons != null && isRoadGeometryPlausible(roadLatLons, directDist)) {
                val interior = buildReconstructedSegment(startPt, endPt, roadLatLons)
                if (interior.isNotEmpty()) {
                    replacements[span] = interior
                    resolved++
                } else {
                    failed++
                }
            } else {
                failed++
            }
        }

        val updated = applyGapReplacements(points, replacements)
        val (dist, avg) = computeTrackStats(updated)
        return ReconstructResult(
            points = updated,
            resolvedCount = resolved,
            failedCount = failed,
            totalDistanceM = dist,
            avgSpeedKmh = avg
        )
    }

    fun isRoadGeometryPlausible(roadLatLons: List<Pair<Double, Double>>, directDistM: Double): Boolean {
        if (roadLatLons.size < 2) return false
        val roadDist = computePathDistanceMeters(roadLatLons)
        if (directDistM < 50.0) return roadDist <= 1000.0
        val minAllowed = directDistM * 0.85
        val maxAllowed = max(directDistM * 3.5, directDistM + 5000.0)
        return roadDist in minAllowed..maxAllowed
    }

    fun buildReconstructedSegment(
        startPt: TrackPoint,
        endPt: TrackPoint,
        roadLatLons: List<Pair<Double, Double>>
    ): List<TrackPoint> {
        if (roadLatLons.size < 2) return emptyList()

        val expanded = if (roadLatLons.size == 2) {
            val midLat = (roadLatLons[0].first + roadLatLons[1].first) / 2.0
            val midLon = (roadLatLons[0].second + roadLatLons[1].second) / 2.0
            listOf(roadLatLons[0], midLat to midLon, roadLatLons[1])
        } else {
            roadLatLons
        }

        val cumDist = DoubleArray(expanded.size)
        for (i in 0 until expanded.size - 1) {
            val step = SpeedFilter.haversineMeters(
                expanded[i].first,
                expanded[i].second,
                expanded[i + 1].first,
                expanded[i + 1].second
            )
            cumDist[i + 1] = cumDist[i] + step
        }

        val totalRoadM = cumDist.last()
        val dtTotalMs = (endPt.timestampMs - startPt.timestampMs).coerceAtLeast(1000L)
        val avgKmh = ((totalRoadM / (dtTotalMs / 1000.0)) * 3.6).toFloat().coerceIn(0f, 160f)

        val result = ArrayList<TrackPoint>()
        var lastTs = startPt.timestampMs
        val lastIdx = expanded.size - 1

        for (i in 0 until expanded.size) {
            val (lat, lon) = expanded[i]
            if (i == 0 && SpeedFilter.haversineMeters(startPt.lat, startPt.lon, lat, lon) < 8.0) continue
            if (i == lastIdx && SpeedFilter.haversineMeters(endPt.lat, endPt.lon, lat, lon) < 8.0) continue

            val frac = if (totalRoadM > 0.0) (cumDist[i] / totalRoadM).coerceIn(0.0, 1.0) else {
                i.toDouble() / lastIdx.toDouble()
            }
            var ts = startPt.timestampMs + (dtTotalMs * frac).toLong()
            if (ts <= lastTs) ts = lastTs + 1L
            if (ts >= endPt.timestampMs) ts = (endPt.timestampMs - 1L).coerceAtLeast(lastTs)
            lastTs = ts

            result.add(
                TrackPoint(
                    timestampMs = ts,
                    lat = lat,
                    lon = lon,
                    speedKmh = avgKmh,
                    isMoving = avgKmh >= 1.2f,
                    isCoarse = false,
                    isReconstructed = true
                )
            )
        }

        // Guarantee at least one reconstructed marker point if endpoints matched within 8m
        if (result.isEmpty()) {
            val midIdx = expanded.size / 2
            val (lat, lon) = expanded[midIdx]
            val ts = startPt.timestampMs + dtTotalMs / 2L
            result.add(
                TrackPoint(
                    timestampMs = ts,
                    lat = lat,
                    lon = lon,
                    speedKmh = avgKmh,
                    isMoving = avgKmh >= 1.2f,
                    isCoarse = false,
                    isReconstructed = true
                )
            )
        }
        return result
    }

    fun applyGapReplacements(
        points: List<TrackPoint>,
        replacements: Map<GapSpan, List<TrackPoint>>
    ): List<TrackPoint> {
        if (replacements.isEmpty()) return points
        val sortedSpans = replacements.entries.sortedBy { it.key.startIndex }
        val out = ArrayList<TrackPoint>(points.size + 64)
        var cursor = 0

        for ((span, interior) in sortedSpans) {
            if (span.startIndex < cursor) continue
            while (cursor <= span.startIndex) {
                out.add(points[cursor])
                cursor++
            }
            out.addAll(interior)
            cursor = span.endIndex
        }
        while (cursor < points.size) {
            out.add(points[cursor])
            cursor++
        }
        return out
    }

    fun parseOsrmCoordinates(json: String, rootKey: String): List<Pair<Double, Double>> {
        val obj = JSONObject(json)
        if (obj.optString("code") != "Ok") return emptyList()
        val arr = obj.optJSONArray(rootKey) ?: return emptyList()
        if (arr.length() == 0) return emptyList()
        // For match API, require a single continuous matching; otherwise let caller fall back to route API
        if (rootKey == "matchings" && arr.length() > 1) return emptyList()

        val geom = arr.optJSONObject(0)?.optJSONObject("geometry") ?: return emptyList()
        val coords = geom.optJSONArray("coordinates") ?: return emptyList()
        val out = ArrayList<Pair<Double, Double>>(coords.length())
        for (i in 0 until coords.length()) {
            val pair = coords.optJSONArray(i) ?: continue
            if (pair.length() >= 2) {
                val lon = pair.getDouble(0)
                val lat = pair.getDouble(1)
                out.add(lat to lon)
            }
        }
        return out
    }

    fun computeTrackStats(points: List<TrackPoint>): Pair<Double, Float> {
        if (points.size < 2) return 0.0 to 0f
        var dist = 0.0
        var movingMs = 0L
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val dt = (b.timestampMs - a.timestampMs).coerceAtLeast(0L)
            val step = SpeedFilter.haversineMeters(a.lat, a.lon, b.lat, b.lon)
            if ((a.isMoving || b.isMoving) && (dt == 0L || step / (dt / 1000.0) <= 60.0)) {
                dist += step
                movingMs += dt
            }
        }
        val avg = if (movingMs >= 1000L && dist > 0.0) {
            ((dist / (movingMs / 1000.0)) * 3.6).toFloat()
        } else {
            0f
        }
        return dist to avg
    }

    private fun computePathDistanceMeters(latLons: List<Pair<Double, Double>>): Double {
        var dist = 0.0
        for (i in 0 until latLons.size - 1) {
            dist += SpeedFilter.haversineMeters(
                latLons[i].first,
                latLons[i].second,
                latLons[i + 1].first,
                latLons[i + 1].second
            )
        }
        return dist
    }

    private fun calculateBearingDeg(a: TrackPoint, b: TrackPoint): Int? {
        if (SpeedFilter.haversineMeters(a.lat, a.lon, b.lat, b.lon) < 5.0) return null
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        val deg = ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).roundToInt() % 360
        return deg
    }

    private fun fetchOsrmRoadForSpan(
        points: List<TrackPoint>,
        span: GapSpan,
        entryBearing: Int?,
        exitBearing: Int?
    ): List<Pair<Double, Double>>? {
        val startPt = points[span.startIndex]
        val endPt = points[span.endIndex]

        if (span.hintIndices.isNotEmpty()) {
            val allIndices = ArrayList<Int>(span.hintIndices.size + 2)
            allIndices.add(span.startIndex)
            allIndices.addAll(span.hintIndices)
            allIndices.add(span.endIndex)

            val coordsParam = allIndices.joinToString(";") { idx ->
                val p = points[idx]
                String.format(Locale.US, "%.6f,%.6f", p.lon, p.lat)
            }
            val radiusesParam = allIndices.joinToString(";") { idx ->
                if (idx == span.startIndex || idx == span.endIndex) "25" else "250"
            }

            val matchUrl = "$OSRM_BASE_URL/match/v1/driving/$coordsParam?overview=full&geometries=geojson&gaps=ignore&tidy=true&radiuses=$radiusesParam"
            val matched = httpGet(matchUrl)?.let { runCatching { parseOsrmCoordinates(it, "matchings") }.getOrNull() }
            if (!matched.isNullOrEmpty()) return matched

            val hintRouteUrl = "$OSRM_BASE_URL/route/v1/driving/$coordsParam?overview=full&geometries=geojson"
            val hintRouted = httpGet(hintRouteUrl)?.let { runCatching { parseOsrmCoordinates(it, "routes") }.getOrNull() }
            if (!hintRouted.isNullOrEmpty()) return hintRouted
        }

        val endpoints = String.format(
            Locale.US,
            "%.6f,%.6f;%.6f,%.6f",
            startPt.lon,
            startPt.lat,
            endPt.lon,
            endPt.lat
        )
        if (entryBearing != null || exitBearing != null) {
            val b1 = entryBearing?.let { "$it,45" } ?: ""
            val b2 = exitBearing?.let { "$it,45" } ?: ""
            val withBearingsUrl = "$OSRM_BASE_URL/route/v1/driving/$endpoints?overview=full&geometries=geojson&bearings=$b1;$b2"
            val routedWithBearings = httpGet(withBearingsUrl)?.let { runCatching { parseOsrmCoordinates(it, "routes") }.getOrNull() }
            if (!routedWithBearings.isNullOrEmpty()) return routedWithBearings
        }

        val plainUrl = "$OSRM_BASE_URL/route/v1/driving/$endpoints?overview=full&geometries=geojson"
        return httpGet(plainUrl)?.let { runCatching { parseOsrmCoordinates(it, "routes") }.getOrNull() }
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = HTTP_TIMEOUT_MS
                readTimeout = HTTP_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", "Kinetik/1.2 (Android)")
            }
            if (conn.responseCode !in 200..299) return null
            BufferedReader(InputStreamReader(conn.inputStream)).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
