package com.kinetik.app.spicy

import com.kinetik.app.tracking.SpeedFilter
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

object SpicyGeometry {
    private const val METERS_PER_DEG_LAT = 111_320.0

    fun rdpSimplify(points: List<NormPoint>, epsilon: Float = 0.012f): List<NormPoint> {
        if (points.size <= 2) return points
        var maxDist = 0f
        var maxIdx = 0
        val start = points.first()
        val end = points.last()
        for (i in 1 until points.size - 1) {
            val d = perpendicularDistNorm(points[i], start, end)
            if (d > maxDist) {
                maxDist = d
                maxIdx = i
            }
        }
        return if (maxDist > epsilon) {
            val left = rdpSimplify(points.subList(0, maxIdx + 1), epsilon)
            val right = rdpSimplify(points.subList(maxIdx, points.size), epsilon)
            left.dropLast(1) + right
        } else {
            listOf(start, end)
        }
    }

    private fun perpendicularDistNorm(p: NormPoint, a: NormPoint, b: NormPoint): Float {
        val dx = b.x - a.x
        val dy = b.y - a.y
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-8f) return hypot((p.x - a.x).toDouble(), (p.y - a.y).toDouble()).toFloat()
        val t = (((p.x - a.x) * dx + (p.y - a.y) * dy) / lenSq).coerceIn(0f, 1f)
        val px = a.x + t * dx
        val py = a.y + t * dy
        return hypot((p.x - px).toDouble(), (p.y - py).toDouble()).toFloat()
    }

    fun orderAndConnectStrokes(strokes: List<List<NormPoint>>): List<NormPoint> {
        val remaining = strokes.filter { it.size >= 2 }.toMutableList()
        if (remaining.isEmpty()) return emptyList()

        val connected = ArrayList<NormPoint>()
        var current = remaining.removeAt(0)
        connected.addAll(current)

        while (remaining.isNotEmpty()) {
            val tail = connected.last()
            var bestIdx = 0
            var bestDist = Double.POSITIVE_INFINITY
            var bestReverse = false

            for (i in remaining.indices) {
                val cand = remaining[i]
                val dStart = distNorm(tail, cand.first())
                if (dStart < bestDist) {
                    bestDist = dStart
                    bestIdx = i
                    bestReverse = false
                }
                val dEnd = distNorm(tail, cand.last())
                if (dEnd < bestDist) {
                    bestDist = dEnd
                    bestIdx = i
                    bestReverse = true
                }
            }

            current = remaining.removeAt(bestIdx)
            val ordered = if (bestReverse) current.reversed() else current
            if (distNorm(connected.last(), ordered.first()) < 0.005) {
                connected.addAll(ordered.drop(1))
            } else {
                connected.addAll(ordered)
            }
        }
        return connected
    }

    private fun distNorm(a: NormPoint, b: NormPoint): Double =
        hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())

    fun projectStrokesToGeo(
        strokes: List<List<NormPoint>>,
        centerLat: Double,
        centerLon: Double,
        scaleMeters: Double,
        rotationDeg: Float
    ): List<GeoCoord> {
        val simplified = strokes
            .filter { it.size >= 2 }
            .map { rdpSimplify(it, 0.012f) }
        val connected = orderAndConnectStrokes(simplified)
        if (connected.size < 2) return emptyList()
        return connected.map { normToGeo(it, centerLat, centerLon, scaleMeters, rotationDeg) }
    }

    fun projectSeparateStrokesToGeo(
        strokes: List<List<NormPoint>>,
        centerLat: Double,
        centerLon: Double,
        scaleMeters: Double,
        rotationDeg: Float
    ): List<List<GeoCoord>> {
        return strokes
            .filter { it.size >= 2 }
            .map { st ->
                rdpSimplify(st, 0.010f).map { normToGeo(it, centerLat, centerLon, scaleMeters, rotationDeg) }
            }
    }

    fun normToGeo(
        p: NormPoint,
        centerLat: Double,
        centerLon: Double,
        scaleMeters: Double,
        rotationDeg: Float
    ): GeoCoord {
        val rad = Math.toRadians(rotationDeg.toDouble())
        val cosR = cos(rad)
        val sinR = sin(rad)
        val metersPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(centerLat)).coerceAtLeast(0.1)

        val localX = (p.x - 0.5f) * scaleMeters
        val localY = (0.5f - p.y) * scaleMeters // y=0 is North (+dy)
        // Clockwise compass rotation
        val rotX = localX * cosR + localY * sinR
        val rotY = -localX * sinR + localY * cosR

        return GeoCoord(
            lat = centerLat + rotY / METERS_PER_DEG_LAT,
            lon = centerLon + rotX / metersPerDegLon
        )
    }

    fun polylineDistanceMeters(points: List<GeoCoord>): Double {
        if (points.size < 2) return 0.0
        var sum = 0.0
        for (i in 0 until points.size - 1) {
            sum += SpeedFilter.haversineMeters(
                points[i].lat, points[i].lon,
                points[i + 1].lat, points[i + 1].lon
            )
        }
        return sum
    }

    fun resamplePolylineMeters(points: List<GeoCoord>, stepMeters: Double): List<GeoCoord> {
        if (points.size < 2 || stepMeters <= 0.1) return points
        val out = ArrayList<GeoCoord>()
        out.add(points.first())
        var carry = 0.0
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val segLen = SpeedFilter.haversineMeters(a.lat, a.lon, b.lat, b.lon)
            if (segLen < 1e-4) continue
            var dist = stepMeters - carry
            while (dist <= segLen) {
                val t = dist / segLen
                out.add(GeoCoord(a.lat + (b.lat - a.lat) * t, a.lon + (b.lon - a.lon) * t))
                dist += stepMeters
            }
            carry = segLen - (dist - stepMeters)
        }
        val last = points.last()
        if (SpeedFilter.haversineMeters(out.last().lat, out.last().lon, last.lat, last.lon) > 1.0) {
            out.add(last)
        }
        return out
    }

    fun projectPointOntoSegment(p: GeoCoord, a: GeoCoord, b: GeoCoord): Pair<Double, Double> {
        val mPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(a.lat)).coerceAtLeast(0.1)
        val ax = 0.0
        val ay = 0.0
        val bx = (b.lon - a.lon) * mPerDegLon
        val by = (b.lat - a.lat) * METERS_PER_DEG_LAT
        val px = (p.lon - a.lon) * mPerDegLon
        val py = (p.lat - a.lat) * METERS_PER_DEG_LAT

        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq < 1e-6) {
            return 0.0 to sqrt(px * px + py * py)
        }
        val t = ((px * dx + py * dy) / lenSq).coerceIn(0.0, 1.0)
        val projX = t * dx
        val projY = t * dy
        return t to hypot(px - projX, py - projY)
    }

    fun pointToSegmentDistanceMeters(p: GeoCoord, a: GeoCoord, b: GeoCoord): Double =
        projectPointOntoSegment(p, a, b).second

    fun bearingDeg(a: GeoCoord, b: GeoCoord): Double {
        val lat1 = Math.toRadians(a.lat)
        val lat2 = Math.toRadians(b.lat)
        val dLon = Math.toRadians(b.lon - a.lon)
        val y = sin(dLon) * cos(lat2)
        val x = cos(lat1) * sin(lat2) - sin(lat1) * cos(lat2) * cos(dLon)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Negative = left turn, Positive = right turn, range (-180, 180]. */
    fun signedTurnAngleDeg(prevBearing: Double, nextBearing: Double): Double {
        var delta = (nextBearing - prevBearing) % 360.0
        if (delta > 180.0) delta -= 360.0
        if (delta <= -180.0) delta += 360.0
        return delta
    }

    fun computeSimilarityPct(
        target: List<GeoCoord>,
        snapped: List<GeoCoord>,
        scaleMeters: Double
    ): Int {
        if (target.size < 2 || snapped.size < 2) return 0
        val tLen = polylineDistanceMeters(target).coerceAtLeast(10.0)
        val sLen = polylineDistanceMeters(snapped).coerceAtLeast(10.0)
        val tSample = resamplePolylineMeters(target, max(5.0, tLen / 40.0))
        val sSample = resamplePolylineMeters(snapped, max(5.0, sLen / 40.0))

        var errA = 0.0
        for (p in tSample) {
            errA += minDistToPolyline(p, snapped)
        }
        errA /= tSample.size

        var errB = 0.0
        for (p in sSample) {
            errB += minDistToPolyline(p, target)
        }
        errB /= sSample.size

        val avgErr = 0.5 * (errA + errB)
        val normRef = max(40.0, scaleMeters * 0.24)
        return ((1.0 - avgErr / normRef).coerceIn(0.0, 1.0) * 100.0).roundToInt()
    }

    private fun minDistToPolyline(p: GeoCoord, line: List<GeoCoord>): Double {
        var best = Double.POSITIVE_INFINITY
        for (i in 0 until line.size - 1) {
            val d = pointToSegmentDistanceMeters(p, line[i], line[i + 1])
            if (d < best) best = d
        }
        return if (best.isFinite()) best else abs(0.0)
    }
}
