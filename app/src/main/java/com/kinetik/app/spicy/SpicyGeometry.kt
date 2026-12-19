package com.kinetik.app.spicy

import com.kinetik.app.tracking.SpeedFilter
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

data class TargetSample(
    val coord: GeoCoord,
    val tangentBearingDeg: Double,
    val isCorner: Boolean
)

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

    /** Directed angular difference in [0, 180]. */
    fun angleDiffDirectedDeg(a: Double, b: Double): Double =
        abs(signedTurnAngleDeg(a, b))

    /** Undirected street orientation difference in [0, 90]. */
    fun angleDiffUndirectedDeg(a: Double, b: Double): Double {
        val d = angleDiffDirectedDeg(a, b)
        return if (d > 90.0) 180.0 - d else d
    }

    /** Fast flat-earth bearing approximation in degrees [0, 360) for inner loops. */
    fun fastBearingDeg(aLat: Double, aLon: Double, bLat: Double, bLon: Double, cosLat: Double): Double {
        val dx = (bLon - aLon) * cosLat
        val dy = bLat - aLat
        return (Math.toDegrees(atan2(dx, dy)) + 360.0) % 360.0
    }

    /**
     * Resamples a polyline while always retaining endpoints and sharp corners
     * (turn angle >= [cornerAngleDeg]). Subdivides spans to stay <= [baseStepM].
     */
    fun sampleCornerPreserving(
        points: List<GeoCoord>,
        baseStepM: Double,
        cornerAngleDeg: Double = 28.0
    ): List<TargetSample> {
        if (points.isEmpty()) return emptyList()
        if (points.size == 1) return listOf(TargetSample(points[0], 0.0, true))

        val cleaned = ArrayList<GeoCoord>(points.size)
        cleaned.add(points[0])
        for (i in 1 until points.size) {
            val prev = cleaned.last()
            val cur = points[i]
            if (SpeedFilter.haversineMeters(prev.lat, prev.lon, cur.lat, cur.lon) > 0.5) {
                cleaned.add(cur)
            }
        }
        if (cleaned.size == 1) return listOf(TargetSample(cleaned[0], 0.0, true))
        if (cleaned.size == 2) {
            val b = bearingDeg(cleaned[0], cleaned[1])
            val step = baseStepM.coerceAtLeast(10.0)
            val segLen = SpeedFilter.haversineMeters(cleaned[0].lat, cleaned[0].lon, cleaned[1].lat, cleaned[1].lon)
            val nSub = max(1, kotlin.math.ceil(segLen / step).toInt())
            val out = ArrayList<TargetSample>(nSub + 1)
            for (k in 0..nSub) {
                val t = k.toDouble() / nSub.toDouble()
                out.add(
                    TargetSample(
                        coord = GeoCoord(
                            cleaned[0].lat + (cleaned[1].lat - cleaned[0].lat) * t,
                            cleaned[0].lon + (cleaned[1].lon - cleaned[0].lon) * t
                        ),
                        tangentBearingDeg = b,
                        isCorner = k == 0 || k == nSub
                    )
                )
            }
            return out
        }

        // Identify corners
        val isCornerIdx = BooleanArray(cleaned.size)
        isCornerIdx[0] = true
        isCornerIdx[cleaned.lastIndex] = true
        for (i in 1 until cleaned.lastIndex) {
            val bPrev = bearingDeg(cleaned[i - 1], cleaned[i])
            val bNext = bearingDeg(cleaned[i], cleaned[i + 1])
            if (abs(signedTurnAngleDeg(bPrev, bNext)) >= cornerAngleDeg) {
                isCornerIdx[i] = true
            }
        }

        val step = baseStepM.coerceAtLeast(10.0)
        val raw = ArrayList<Pair<GeoCoord, Boolean>>()
        raw.add(cleaned[0] to true)
        var lastKept = cleaned[0]
        var accumDist = 0.0

        for (i in 1 until cleaned.size) {
            val prev = cleaned[i - 1]
            val cur = cleaned[i]
            val segLen = SpeedFilter.haversineMeters(prev.lat, prev.lon, cur.lat, cur.lon)
            if (isCornerIdx[i]) {
                // Subdivide from lastKept if span is very long
                val directLen = SpeedFilter.haversineMeters(lastKept.lat, lastKept.lon, cur.lat, cur.lon)
                if (directLen > step * 1.35) {
                    val nSub = kotlin.math.ceil(directLen / step).toInt()
                    for (k in 1 until nSub) {
                        val t = k.toDouble() / nSub.toDouble()
                        raw.add(
                            GeoCoord(
                                lastKept.lat + (cur.lat - lastKept.lat) * t,
                                lastKept.lon + (cur.lon - lastKept.lon) * t
                            ) to false
                        )
                    }
                }
                raw.add(cur to true)
                lastKept = cur
                accumDist = 0.0
            } else {
                accumDist += segLen
                if (accumDist >= step) {
                    raw.add(cur to false)
                    lastKept = cur
                    accumDist = 0.0
                }
            }
        }

        val out = ArrayList<TargetSample>(raw.size)
        for (i in raw.indices) {
            val (coord, corner) = raw[i]
            val b = when {
                raw.size == 1 -> 0.0
                i == 0 -> bearingDeg(raw[0].first, raw[1].first)
                i == raw.lastIndex -> bearingDeg(raw[raw.lastIndex - 1].first, raw[raw.lastIndex].first)
                else -> bearingDeg(raw[i - 1].first, raw[i + 1].first)
            }
            out.add(TargetSample(coord, b, corner))
        }
        return out
    }

    /** Orders separate geographic strokes (reversing if closer) without merging them. */
    fun orderStrokesGreedy(strokes: List<List<GeoCoord>>): List<List<GeoCoord>> {
        val remaining = strokes.filter { it.size >= 2 }.toMutableList()
        if (remaining.size <= 1) return remaining

        val ordered = ArrayList<List<GeoCoord>>(remaining.size)
        var current = remaining.removeAt(0)
        ordered.add(current)

        while (remaining.isNotEmpty()) {
            val tail = current.last()
            var bestIdx = 0
            var bestDist = Double.POSITIVE_INFINITY
            var bestReverse = false

            for (i in remaining.indices) {
                val cand = remaining[i]
                val dStart = SpeedFilter.haversineMeters(tail.lat, tail.lon, cand.first().lat, cand.first().lon)
                if (dStart < bestDist) {
                    bestDist = dStart
                    bestIdx = i
                    bestReverse = false
                }
                val dEnd = SpeedFilter.haversineMeters(tail.lat, tail.lon, cand.last().lat, cand.last().lon)
                if (dEnd < bestDist) {
                    bestDist = dEnd
                    bestIdx = i
                    bestReverse = true
                }
            }

            val next = remaining.removeAt(bestIdx)
            current = if (bestReverse) next.reversed() else next
            ordered.add(current)
        }
        return ordered
    }

    /** Estimates minimum readable urban scale (meters) for a normalized drawing. */
    fun recommendedMinScaleMeters(strokes: List<List<NormPoint>>): Int {
        val valid = strokes.filter { it.size >= 2 }
        if (valid.isEmpty()) return 250
        var totalNormLen = 0.0
        for (st in valid) {
            for (i in 0 until st.size - 1) {
                totalNormLen += distNorm(st[i], st[i + 1])
            }
        }
        val raw = (totalNormLen * 85.0 + valid.size * 55.0).roundToInt()
        val rounded = ((raw + 25) / 50) * 50
        return rounded.coerceIn(250, 2500)
    }

    /** Iterative discrete Fréchet distance in meters between two polylines. */
    fun discreteFrechetMeters(a: List<GeoCoord>, b: List<GeoCoord>): Double {
        if (a.isEmpty() || b.isEmpty()) return Double.POSITIVE_INFINITY
        val p = downsampleUpTo(a, 36)
        val q = downsampleUpTo(b, 36)
        val n = p.size
        val m = q.size
        val dp = Array(n) { DoubleArray(m) }

        for (i in 0 until n) {
            for (j in 0 until m) {
                val d = SpeedFilter.haversineMeters(p[i].lat, p[i].lon, q[j].lat, q[j].lon)
                dp[i][j] = when {
                    i == 0 && j == 0 -> d
                    i == 0 -> max(dp[0][j - 1], d)
                    j == 0 -> max(dp[i - 1][0], d)
                    else -> max(min(min(dp[i - 1][j], dp[i - 1][j - 1]), dp[i][j - 1]), d)
                }
            }
        }
        return dp[n - 1][m - 1]
    }

    fun computeSimilarityPct(
        target: List<GeoCoord>,
        snapped: List<GeoCoord>,
        scaleMeters: Double
    ): Int {
        if (target.size < 2 || snapped.size < 2) return 0
        val tLen = polylineDistanceMeters(target).coerceAtLeast(10.0)
        val sLen = polylineDistanceMeters(snapped).coerceAtLeast(10.0)
        val tSample = downsampleUpTo(resamplePolylineMeters(target, max(5.0, tLen / 35.0)), 36)
        val sSample = downsampleUpTo(resamplePolylineMeters(snapped, max(5.0, sLen / 35.0)), 36)

        val dT2S = DoubleArray(tSample.size)
        var sumT2S = 0.0
        for (i in tSample.indices) {
            val d = minDistToPolyline(tSample[i], snapped)
            dT2S[i] = d
            sumT2S += d
        }
        val meanT2S = sumT2S / tSample.size

        var sumS2T = 0.0
        for (p in sSample) {
            sumS2T += minDistToPolyline(p, target)
        }
        val meanS2T = sumS2T / sSample.size

        val chamferErr = 0.5 * (meanT2S + meanS2T)
        dT2S.sort()
        val p90Idx = ((dT2S.size - 1) * 0.90).roundToInt().coerceIn(0, dT2S.lastIndex)
        val p90Err = dT2S[p90Idx]
        val frechetFwd = discreteFrechetMeters(tSample, sSample)
        val frechetRev = discreteFrechetMeters(tSample, sSample.asReversed())
        val frechetM = min(frechetFwd, frechetRev)

        val combinedErr = 0.45 * chamferErr + 0.30 * p90Err + 0.25 * frechetM
        val normRef = max(45.0, scaleMeters * 0.22)
        return ((1.0 - combinedErr / normRef).coerceIn(0.0, 1.0) * 100.0).roundToInt()
    }

    fun computeMultiStrokeSimilarityPct(
        targetStrokes: List<List<GeoCoord>>,
        snappedStrokes: List<List<GeoCoord>>,
        scaleMeters: Double
    ): Int {
        val validT = targetStrokes.filter { it.size >= 2 }
        val validS = snappedStrokes.filter { it.size >= 2 }
        if (validT.isEmpty() || validS.isEmpty()) return 0
        if (validT.size == 1 && validS.size == 1) {
            return computeSimilarityPct(validT[0], validS[0], scaleMeters)
        }

        if (validT.size == validS.size) {
            var weightedSum = 0.0
            var totalWeight = 0.0
            for (i in validT.indices) {
                val w = polylineDistanceMeters(validT[i]).coerceAtLeast(10.0)
                weightedSum += computeSimilarityPct(validT[i], validS[i], scaleMeters) * w
                totalWeight += w
            }
            return (weightedSum / totalWeight).roundToInt().coerceIn(0, 100)
        }

        // Stroke count mismatch: bidirectional stroke-set Chamfer + missing-stroke penalty
        val flatT = validT.flatMap { st ->
            val len = polylineDistanceMeters(st).coerceAtLeast(10.0)
            downsampleUpTo(resamplePolylineMeters(st, max(8.0, len / 14.0)), 14)
        }
        val flatS = validS.flatMap { st ->
            val len = polylineDistanceMeters(st).coerceAtLeast(10.0)
            downsampleUpTo(resamplePolylineMeters(st, max(8.0, len / 14.0)), 14)
        }
        var sumT2S = 0.0
        for (p in flatT) {
            var best = Double.POSITIVE_INFINITY
            for (st in validS) {
                val d = minDistToPolyline(p, st)
                if (d < best) best = d
            }
            sumT2S += best
        }
        var sumS2T = 0.0
        for (p in flatS) {
            var best = Double.POSITIVE_INFINITY
            for (st in validT) {
                val d = minDistToPolyline(p, st)
                if (d < best) best = d
            }
            sumS2T += best
        }
        val avgErr = 0.5 * (sumT2S / flatT.size + sumS2T / flatS.size)
        val normRef = max(45.0, scaleMeters * 0.22)
        val raw = (1.0 - avgErr / normRef).coerceIn(0.0, 1.0)
        val countRatio = min(validT.size, validS.size).toDouble() / max(validT.size, validS.size).toDouble()
        return (raw * (0.7 + 0.3 * countRatio) * 100.0).roundToInt().coerceIn(0, 100)
    }

    private fun downsampleUpTo(points: List<GeoCoord>, maxCount: Int): List<GeoCoord> {
        if (points.size <= maxCount) return points
        val out = ArrayList<GeoCoord>(maxCount)
        val step = (points.size - 1).toDouble() / (maxCount - 1).toDouble()
        for (i in 0 until maxCount) {
            out.add(points[(i * step).roundToInt().coerceIn(0, points.lastIndex)])
        }
        return out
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
