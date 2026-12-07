package com.kinetik.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TrackCodecTest {

    @Test
    fun emptyRoundTrip() {
        val bytes = TrackCodec.encode(emptyList())
        val decoded = TrackCodec.decode(bytes)
        assertTrue(decoded.isEmpty())
    }

    @Test
    fun oneHourRideCompressesCompactlyAndRoundTripsAccurately() {
        val baseTime = 1_733_500_000_000L
        val points = ArrayList<TrackPoint>(3600)
        var lat = 41.00820
        var lon = 28.97840
        for (i in 0 until 3600) {
            lat += 0.00005
            lon += 0.00002
            val speed = 22.0f + (i % 10) * 0.3f
            points.add(TrackPoint(baseTime + i * 1000L, lat, lon, speed, isMoving = true))
        }

        val encoded = TrackCodec.encode(points)
        assertTrue("1 hour (3600 pts) should be < 25 KB, was ${encoded.size} B", encoded.size < 25_000)

        val decoded = TrackCodec.decode(encoded)
        assertEquals(3600, decoded.size)
        for (i in listOf(0, 1, 1799, 3599)) {
            assertEquals(points[i].timestampMs, decoded[i].timestampMs)
            assertEquals(points[i].lat, decoded[i].lat, 0.00002)
            assertEquals(points[i].lon, decoded[i].lon, 0.00002)
            assertEquals(points[i].speedKmh, decoded[i].speedKmh, 0.11f)
            assertEquals(points[i].isMoving, decoded[i].isMoving)
        }
    }

    @Test
    fun longPauseGapDoesNotOverflowTimestampDelta() {
        val t0 = 1_733_500_000_000L
        val twoHoursMs = 2L * 3600L * 1000L
        val points = listOf(
            TrackPoint(t0, 41.0082, 28.9784, 18.4f, true),
            TrackPoint(t0 + twoHoursMs, 41.0282, 28.9984, 21.6f, true)
        )
        val decoded = TrackCodec.decode(TrackCodec.encode(points))
        assertEquals(2, decoded.size)
        assertEquals(t0 + twoHoursMs, decoded[1].timestampMs)
    }

    @Test
    fun crashRecoveryStreamAppendsAndReadsBack() {
        val temp = File.createTempFile("kinetik_recovery", ".tmp")
        temp.deleteOnExit()
        temp.delete()

        val p1 = TrackPoint(1000L, 41.001, 28.901, 15.2f, true)
        val p2 = TrackPoint(2000L, 41.002, 28.902, 16.8f, true)
        TrackCodec.appendPointToStream(temp, p1)
        TrackCodec.appendPointToStream(temp, p2)

        val recovered = TrackCodec.readRecoveryStream(temp)
        assertEquals(2, recovered.size)
        assertEquals(p1.timestampMs, recovered[0].timestampMs)
        assertEquals(p2.speedKmh, recovered[1].speedKmh, 0.01f)
    }

    @Test
    fun coarseAndReconstructedFlagsRoundTripInBlobAndStream() {
        val t0 = 1_733_500_000_000L
        val pts = listOf(
            TrackPoint(t0, 41.001, 28.901, 32.0f, isMoving = true, isCoarse = false, isReconstructed = false),
            TrackPoint(t0 + 15_000L, 41.003, 28.903, 45.0f, isMoving = true, isCoarse = true, isReconstructed = false),
            TrackPoint(t0 + 30_000L, 41.005, 28.905, 48.0f, isMoving = true, isCoarse = false, isReconstructed = true)
        )

        val decoded = TrackCodec.decode(TrackCodec.encode(pts))
        assertEquals(3, decoded.size)
        assertEquals(false, decoded[0].isCoarse)
        assertEquals(false, decoded[0].isReconstructed)
        assertEquals(true, decoded[1].isCoarse)
        assertEquals(false, decoded[1].isReconstructed)
        assertEquals(false, decoded[2].isCoarse)
        assertEquals(true, decoded[2].isReconstructed)

        val temp = File.createTempFile("kinetik_recovery_v2", ".tmp")
        temp.deleteOnExit()
        temp.delete()
        pts.forEach { TrackCodec.appendPointToStream(temp, it) }
        val recovered = TrackCodec.readRecoveryStream(temp)
        assertEquals(3, recovered.size)
        assertEquals(true, recovered[1].isCoarse)
        assertEquals(true, recovered[2].isReconstructed)
    }
}
