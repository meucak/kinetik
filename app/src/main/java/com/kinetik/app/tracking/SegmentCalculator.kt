package com.kinetik.app.tracking

import com.kinetik.app.data.SegmentMode
import com.kinetik.app.data.SpeedSegment
import com.kinetik.app.data.TrackPoint

object SegmentCalculator {

    private const val SHORT_TRIP_THRESHOLD_M = 100.0
    private const val MAX_STEP_SPEED_MPS = 60.0

    fun computeSegments(points: List<TrackPoint>, mode: SegmentMode): List<SpeedSegment> {
        if (points.size < 2) return emptyList()

        val n = points.size
        val cumDist = DoubleArray(n)
        val segDist = DoubleArray(n - 1)
        val segDtMs = LongArray(n - 1)

        var totalDist = 0.0
        for (i in 0 until n - 1) {
            val a = points[i]
            val b = points[i + 1]
            val dtMs = (b.timestampMs - a.timestampMs).coerceAtLeast(0L)
            val d = SpeedFilter.haversineMeters(a.lat, a.lon, b.lat, b.lon)
            val isJump = dtMs > 0L && (d / (dtMs / 1000.0)) > MAX_STEP_SPEED_MPS
            if (!isJump && (a.isMoving || b.isMoving)) {
                totalDist += d
                segDist[i] = d
                segDtMs[i] = dtMs
            } else {
                segDist[i] = 0.0
                segDtMs[i] = 0L
            }
            cumDist[i + 1] = totalDist
        }

        if (totalDist <= 0.0) return emptyList()

        val ranges = buildBucketRanges(totalDist, mode)
        val result = ArrayList<SpeedSegment>(ranges.size)

        for ((idx, range) in ranges.withIndex()) {
            val startD = range.first
            val endD = range.second
            var bucketDist = 0.0
            var bucketTimeMs = 0.0

            for (i in 0 until n - 1) {
                val s0 = cumDist[i]
                val s1 = cumDist[i + 1]
                val len = s1 - s0
                if (len <= 0.0) continue
                val overlapStart = maxOf(s0, startD)
                val overlapEnd = minOf(s1, endD)
                if (overlapEnd > overlapStart) {
                    val frac = (overlapEnd - overlapStart) / len
                    bucketDist += segDist[i] * frac
                    bucketTimeMs += segDtMs[i] * frac
                }
            }

            val avgKmh = if (bucketTimeMs > 0.0) {
                ((bucketDist / (bucketTimeMs / 1000.0)) * 3.6).toFloat()
            } else {
                val inRange = points.indices.filter { idxPt ->
                    cumDist[idxPt] in startD..endD && points[idxPt].isMoving
                }
                if (inRange.isNotEmpty()) {
                    inRange.map { points[it].speedKmh }.average().toFloat()
                } else {
                    0f
                }
            }

            val midDist = (startD + endD) / 2.0
            val (midLat, midLon) = interpolateAtDistance(points, cumDist, midDist)

            result.add(
                SpeedSegment(
                    index = idx + 1,
                    avgSpeedKmh = avgKmh,
                    midLat = midLat,
                    midLon = midLon,
                    distanceM = endD - startD
                )
            )
        }

        return result
    }

    private fun buildBucketRanges(totalDist: Double, mode: SegmentMode): List<Pair<Double, Double>> {
        if (totalDist < SHORT_TRIP_THRESHOLD_M) {
            return listOf(0.0 to totalDist)
        }

        return when (mode) {
            SegmentMode.FIVE_ZONES -> {
                val step = totalDist / 5.0
                (0 until 5).map { i ->
                    val start = i * step
                    val end = if (i == 4) totalDist else (i + 1) * step
                    start to end
                }
            }

            SegmentMode.FIXED_2KM, SegmentMode.FIXED_1KM -> {
                val step = if (mode == SegmentMode.FIXED_2KM) 2000.0 else 1000.0
                val buckets = ArrayList<Pair<Double, Double>>()
                var cur = 0.0
                while (cur < totalDist) {
                    val next = minOf(cur + step, totalDist)
                    buckets.add(cur to next)
                    cur = next
                }
                if (buckets.size >= 2) {
                    val last = buckets.last()
                    val lastLen = last.second - last.first
                    if (lastLen < step * 0.2) {
                        val prev = buckets[buckets.size - 2]
                        buckets[buckets.size - 2] = prev.first to last.second
                        buckets.removeAt(buckets.size - 1)
                    }
                }
                buckets
            }
        }
    }

    private fun interpolateAtDistance(
        points: List<TrackPoint>,
        cumDist: DoubleArray,
        targetDist: Double
    ): Pair<Double, Double> {
        if (targetDist <= 0.0) return points.first().lat to points.first().lon
        if (targetDist >= cumDist.last()) return points.last().lat to points.last().lon

        for (i in 0 until points.size - 1) {
            val s0 = cumDist[i]
            val s1 = cumDist[i + 1]
            if (targetDist <= s1 && s1 > s0) {
                val t = (targetDist - s0) / (s1 - s0)
                val lat = points[i].lat + t * (points[i + 1].lat - points[i].lat)
                val lon = points[i].lon + t * (points[i + 1].lon - points[i].lon)
                return lat to lon
            }
        }
        return points.last().lat to points.last().lon
    }
}
