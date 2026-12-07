package com.kinetik.app.tracking

import com.kinetik.app.data.SegmentMode
import com.kinetik.app.data.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SegmentCalculatorTest {

    private fun buildStraightTrack(
        zoneDistancesM: List<Double>,
        zoneSpeedsKmh: List<Float>
    ): List<TrackPoint> {
        val points = ArrayList<TrackPoint>()
        var lat = 41.0000
        val lon = 29.0000
        var t = 1_000_000L
        points.add(TrackPoint(t, lat, lon, zoneSpeedsKmh.first(), true))

        // 1 deg lat ≈ 111_195 m
        val degPerMeter = 1.0 / 111_195.0
        for (z in zoneDistancesM.indices) {
            val totalM = zoneDistancesM[z]
            val speedKmh = zoneSpeedsKmh[z]
            val speedMps = speedKmh / 3.6
            val steps = 10
            val stepM = totalM / steps
            val dtMs = ((stepM / speedMps) * 1000.0).toLong().coerceAtLeast(1L)
            for (s in 1..steps) {
                t += dtMs
                lat += stepM * degPerMeter
                points.add(TrackPoint(t, lat, lon, speedKmh, true))
            }
        }
        return points
    }

    @Test
    fun fiveZonesComputesDistinctSegmentAverages() {
        val speeds = listOf(10f, 20f, 30f, 15f, 25f)
        val distances = listOf(1000.0, 1000.0, 1000.0, 1000.0, 1000.0)
        val track = buildStraightTrack(distances, speeds)

        val segments = SegmentCalculator.computeSegments(track, SegmentMode.FIVE_ZONES)
        assertEquals(5, segments.size)
        for (i in 0 until 5) {
            assertEquals("Zone $i avg speed mismatch", speeds[i], segments[i].avgSpeedKmh, 1.5f)
            assertTrue(segments[i].midLat > 41.0)
        }
    }

    @Test
    fun sparseAndShortTripsDoNotCrash() {
        assertTrue(SegmentCalculator.computeSegments(emptyList(), SegmentMode.FIVE_ZONES).isEmpty())
        assertTrue(
            SegmentCalculator.computeSegments(
                listOf(TrackPoint(1000L, 41.0, 29.0, 10f, true)),
                SegmentMode.FIVE_ZONES
            ).isEmpty()
        )

        val shortTrack = buildStraightTrack(listOf(60.0), listOf(12f))
        val shortSegs = SegmentCalculator.computeSegments(shortTrack, SegmentMode.FIVE_ZONES)
        assertEquals(1, shortSegs.size)
        assertEquals(12f, shortSegs[0].avgSpeedKmh, 1.0f)
    }

    @Test
    fun fixed2KmMergesShortTrailingSliverIntoPreviousSegment() {
        // 4150m total -> two 2km buckets + 150m sliver (< 20% of 2000m = 400m) -> merged to 2 segments
        val track = buildStraightTrack(listOf(2000.0, 2000.0, 150.0), listOf(20f, 30f, 28f))
        val segments = SegmentCalculator.computeSegments(track, SegmentMode.FIXED_2KM)
        assertEquals(2, segments.size)
        assertEquals(20f, segments[0].avgSpeedKmh, 1.5f)
        assertTrue(segments[1].avgSpeedKmh in 27f..31f)
    }

    @Test
    fun fixed1KmProducesOneSegmentPerKilometer() {
        val track = buildStraightTrack(listOf(1000.0, 1000.0, 1000.0), listOf(18f, 22f, 26f))
        val segments = SegmentCalculator.computeSegments(track, SegmentMode.FIXED_1KM)
        assertEquals(3, segments.size)
    }
}
