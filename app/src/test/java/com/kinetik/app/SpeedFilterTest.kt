package com.kinetik.app.tracking

import com.kinetik.app.data.SmoothingProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpeedFilterTest {

    @Test
    fun walkingSpeedPreservedWhileStationaryDriftIgnored() {
        val filter = SpeedFilter(autoPauseEnabled = true)
        var lat = 41.0082
        val lon = 28.9784
        var t = 1_000_000L

        // Initial anchor sample
        val first = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 6f, 0f))
        assertTrue(first.accepted)

        // 5 samples of stationary GPS jitter (< 1.2 km/h = 0.333 m/s)
        for (i in 1..5) {
            t += 1000L
            val jitterLat = lat + (if (i % 2 == 0) 0.0000015 else -0.0000015)
            val out = filter.onSample(SpeedFilter.SampleInput(t, jitterLat, lon, 8f, 0.2f))
            assertTrue(out.accepted)
            assertEquals(0f, out.displaySpeedKmh, 0.001f)
            assertFalse(out.point!!.isMoving)
            assertEquals(0.0, out.distanceM, 0.001)
            assertEquals(0L, out.movingMs)
        }

        // 5 samples of steady walking (~3.8 km/h = 1.055 m/s)
        // ~0.0000095 deg lat per second ≈ 1.056 m
        for (i in 1..5) {
            t += 1000L
            lat += 0.0000095
            val out = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 1.055f))
            assertTrue(out.accepted)
            assertTrue("Expected walking speed > 2.0 km/h, got ${out.displaySpeedKmh}", out.displaySpeedKmh > 2.0f)
            assertTrue(out.point!!.isMoving)
        }

        val finalOut = filter.onSample(SpeedFilter.SampleInput(t + 1000L, lat + 0.0000095, lon, 5f, 1.055f))
        assertTrue("Distance should accumulate while walking", finalOut.distanceM in 5.0..8.0)
        assertEquals(6000L, finalOut.movingMs)
        assertTrue("Avg speed should be ~3.8 km/h", finalOut.avgSpeedKmh in 3.3f..4.2f)
    }

    @Test
    fun singleSampleGpsSpikeDoesNotPolluteMaxSpeed() {
        val filter = SpeedFilter(autoPauseEnabled = true)
        var lat = 41.0100
        val lon = 28.9800
        var t = 2_000_000L

        filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 5.0f)) // 18 km/h anchor

        // Consistent cycling ~25.2 km/h (7.0 m/s)
        for (i in 1..4) {
            t += 1000L
            lat += 0.000063
            val out = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 7.0f))
            assertTrue(out.accepted)
        }

        // Single 1-second GPS Doppler spike to 140 km/h (38.9 m/s)
        t += 1000L
        lat += 0.000063 // spatial step still normal ~7m, Doppler glitches to 38.9 m/s
        val spikeOut = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 38.9f))
        assertTrue("Max speed must NOT jump to 140 km/h from 1 sample: ${spikeOut.maxSpeedKmh}", spikeOut.maxSpeedKmh < 35f)

        // Back to normal 25.2 km/h
        t += 1000L
        lat += 0.000063
        val recoverOut = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 7.0f))
        assertTrue(recoverOut.maxSpeedKmh in 24f..27f)
    }

    @Test
    fun poorAccuracySampleIsRejected() {
        val filter = SpeedFilter()
        filter.onSample(SpeedFilter.SampleInput(1000L, 41.0, 29.0, 5f, 4f))
        val bad = filter.onSample(SpeedFilter.SampleInput(2000L, 41.001, 29.001, 45f, 20f))
        assertFalse(bad.accepted)
        assertEquals(0.0, bad.distanceM, 0.001)
    }

    @Test
    fun pauseIsolatesDistanceAndPreventsResumeTeleportJump() {
        val filter = SpeedFilter()
        var lat = 41.0200
        val lon = 28.9900
        var t = 5_000_000L

        filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 5.0f))
        t += 1000L
        lat += 0.000045 // ~5m
        val beforePause = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 5.0f))
        val distBeforePause = beforePause.distanceM
        assertTrue(distBeforePause > 4.0)

        filter.onPause(t + 500L)

        // Samples arriving while paused must be ignored
        val whilePaused = filter.onSample(SpeedFilter.SampleInput(t + 2000L, lat + 0.001, lon, 5f, 8.0f))
        assertFalse(whilePaused.accepted)
        assertEquals(distBeforePause, whilePaused.distanceM, 0.001)

        // User moves 500m while paused, then resumes
        filter.onResume(t + 60_000L)
        val resumeAnchor = filter.onSample(SpeedFilter.SampleInput(t + 61_000L, lat + 0.0045, lon, 5f, 5.0f))
        assertTrue(resumeAnchor.accepted)
        assertNotNull(resumeAnchor.point)
        assertEquals("Resuming 500m away must NOT add teleport distance", distBeforePause, resumeAnchor.distanceM, 0.001)
        assertEquals(1000L, resumeAnchor.elapsedMs)
    }

    @Test
    fun calibrationFactorScalesSpeedAccurately() {
        val filterUp = SpeedFilter(calibrationFactor = 1.10f, smoothingProfile = SmoothingProfile.FAST)
        val filterDown = SpeedFilter(calibrationFactor = 0.90f, smoothingProfile = SmoothingProfile.FAST)

        var lat = 41.0000
        val lon = 29.0000
        var t = 1_000_000L

        filterUp.onSample(SpeedFilter.SampleInput(t, lat, lon, 4f, 5.0f))
        filterDown.onSample(SpeedFilter.SampleInput(t, lat, lon, 4f, 5.0f))

        for (i in 1..6) {
            t += 1000L
            lat += 0.000045 // ~5 m/s = 18.0 km/h raw
            filterUp.onSample(SpeedFilter.SampleInput(t, lat, lon, 4f, 5.0f))
            filterDown.onSample(SpeedFilter.SampleInput(t, lat, lon, 4f, 5.0f))
        }

        val outUp = filterUp.onSample(SpeedFilter.SampleInput(t + 1000L, lat + 0.000045, lon, 4f, 5.0f))
        val outDown = filterDown.onSample(SpeedFilter.SampleInput(t + 1000L, lat + 0.000045, lon, 4f, 5.0f))

        assertEquals(19.8f, outUp.displaySpeedKmh, 0.4f)
        assertEquals(16.2f, outDown.displaySpeedKmh, 0.4f)
    }

    @Test
    fun hysteresisPreventsStationaryFlickerAtThreshold() {
        val filter = SpeedFilter(deadzoneKmh = 2.0f) // start=2.0, stop=1.44 km/h
        var lat = 41.0000
        val lon = 29.0000
        var t = 1_000_000L

        filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 0f))

        // 1.7 km/h (0.472 m/s) while stationary must stay 0 (below start threshold 2.0)
        t += 1000L
        lat += 0.000004
        val stillStationary = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 0.472f))
        assertFalse(stillStationary.point!!.isMoving)
        assertEquals(0f, stillStationary.displaySpeedKmh, 0.01f)

        // Accelerate to 3.6 km/h (1.0 m/s) -> starts moving
        t += 1000L
        lat += 0.000009
        val moving = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 1.0f))
        assertTrue(moving.point!!.isMoving)
        assertTrue(moving.displaySpeedKmh >= 3.0f)

        // Drop slightly to 1.7 km/h -> stays moving because hysteresis stop threshold is 1.44 km/h
        t += 1000L
        lat += 0.000004
        val hysteresisHold = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 0.472f))
        assertTrue(hysteresisHold.point!!.isMoving)

        // Drop to 1.0 km/h (0.277 m/s) -> below 1.44 -> stops cleanly
        t += 1000L
        lat += 0.000002
        val stopped = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 0.277f))
        assertFalse(stopped.point!!.isMoving)
        assertEquals(0f, stopped.displaySpeedKmh, 0.01f)
    }

    @Test
    fun dopplerSpikeIsSuppressedOnBothDisplayAndMaxSpeed() {
        val filter = SpeedFilter(smoothingProfile = SmoothingProfile.FAST)
        var lat = 41.0100
        val lon = 28.9800
        var t = 2_000_000L

        filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 4f, 6.0f))
        for (i in 1..4) {
            t += 1000L
            lat += 0.000054 // ~6.0 m/s = 21.6 km/h
            filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 4f, 6.0f))
        }

        // Sudden 1-second Doppler spike to 35 m/s (126 km/h) while spatial step is ~6m
        t += 1000L
        lat += 0.000054
        val spike = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 4f, 35.0f))
        assertTrue("Display speed must stay realistic during Doppler spike, got ${spike.displaySpeedKmh}", spike.displaySpeedKmh < 28f)
        assertTrue("Max speed must stay realistic during Doppler spike, got ${spike.maxSpeedKmh}", spike.maxSpeedKmh < 28f)
    }

    @Test
    fun noisyDopplerBlendsWithAccurateSpatialSpeed() {
        val filter = SpeedFilter(smoothingProfile = SmoothingProfile.FAST)
        var lat = 41.0100
        val lon = 28.9800
        var t = 3_000_000L

        filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 4f, 5.0f, 0.3f))
        // Spatial step = ~5 m/s (18 km/h), accurate position (4m), but noisy Doppler = 9 m/s (32.4 km/h) with speedAcc = 4.0 m/s
        t += 1000L
        lat += 0.000045
        val blended = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 4f, 9.0f, 4.0f))
        // Should pull strongly toward spatial ~18 km/h instead of accepting raw 32.4 km/h
        assertTrue("Expected blended speed near ~21-26 km/h, got ${blended.rawFilteredSpeedKmh}", blended.rawFilteredSpeedKmh in 19f..27f)
    }

    @Test
    fun smoothingProfilesControlStepResponseRate() {
        val fast = SpeedFilter(smoothingProfile = SmoothingProfile.FAST)
        val smooth = SpeedFilter(smoothingProfile = SmoothingProfile.SMOOTH)
        var lat = 41.0000
        val lon = 29.0000
        var t = 4_000_000L

        fast.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 3.0f)) // 10.8 km/h
        smooth.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 3.0f))

        // Step jump to 7.0 m/s (25.2 km/h)
        t += 1000L
        lat += 0.000063
        val outFast = fast.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 7.0f))
        val outSmooth = smooth.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 7.0f))

        assertTrue(
            "FAST (${outFast.displaySpeedKmh}) should converge faster than SMOOTH (${outSmooth.displaySpeedKmh})",
            outFast.displaySpeedKmh > outSmooth.displaySpeedKmh + 2.0f
        )
    }

    @Test
    fun staleFixDecaysAndZerosSpeedWithoutChangingDistance() {
        val filter = SpeedFilter()
        var lat = 41.0000
        val lon = 29.0000
        var t = 5_000_000L

        filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 6.0f))
        t += 1000L
        lat += 0.000054
        val active = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 6.0f))
        val distBefore = active.distanceM
        assertTrue(active.displaySpeedKmh > 18f)

        // At 2s gap -> no decay yet
        val fresh = filter.onStaleTick(t + 2000L)
        assertEquals(active.displaySpeedKmh, fresh, 0.01f)

        // At 4s gap -> decayed
        val decayed = filter.onStaleTick(t + 4000L)
        assertTrue("Expected decay at 4s, got $decayed vs ${active.displaySpeedKmh}", decayed < active.displaySpeedKmh && decayed > 0f)

        // At 6s gap -> zeroed
        val zeroed = filter.onStaleTick(t + 6000L)
        assertEquals(0f, zeroed, 0.001f)
        assertEquals(distBefore, active.distanceM, 0.001)
    }

    @Test
    fun weakGpsAcceptedAfterEightSecondOutageWithoutSpikingMaxSpeed() {
        val filter = SpeedFilter(smoothingProfile = SmoothingProfile.FAST)
        var lat = 41.0000
        val lon = 29.0000
        var t = 1_000_000L

        filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 10.0f)) // 36 km/h
        t += 1000L
        lat += 0.00009 // ~10m
        val crisp = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 10.0f))
        val crispMax = crisp.maxSpeedKmh
        assertTrue(crispMax in 34f..38f)

        // 9 seconds later, weak GPS (55m accuracy) arrives with faster noisy speed -> accepted as coarse, maxSpeed unchanged
        t += 9000L
        lat += 0.0015 // ~167m
        val weak = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 55f, 25.0f))
        assertTrue(weak.accepted)
        assertTrue(weak.point!!.isCoarse)
        assertEquals(crispMax, weak.maxSpeedKmh, 0.01f)
        assertTrue(weak.distanceM > crisp.distanceM)
    }

    @Test
    fun networkFallbackAcceptedAfterTwelveSecondsAndIgnoresStationaryJitter() {
        val filter = SpeedFilter()
        var lat = 41.0000
        val lon = 29.0000
        var t = 1_000_000L

        val first = filter.onSample(SpeedFilter.SampleInput(t, lat, lon, 5f, 5.0f))
        assertTrue(first.accepted)

        // 15s later, network fix 250m away (accuracy 180m) -> accepted as coarse breadcrumb
        t += 15_000L
        lat += 0.00225
        val netMove = filter.onSample(
            SpeedFilter.SampleInput(t, lat, lon, 180f, null, null, SpeedFilter.ProviderKind.NETWORK)
        )
        assertTrue(netMove.accepted)
        assertTrue(netMove.point!!.isCoarse)
        assertTrue(netMove.distanceM > 200.0)
        assertEquals(0f, netMove.maxSpeedKmh, 0.01f)

        // 15s later, network fix only 20m away -> rejected as stationary cell jitter
        t += 15_000L
        lat += 0.00018
        val netJitter = filter.onSample(
            SpeedFilter.SampleInput(t, lat, lon, 180f, null, null, SpeedFilter.ProviderKind.NETWORK)
        )
        assertFalse(netJitter.accepted)
    }

    @Test
    fun restoreFromRecoveryRebuildsDistanceAndContinuesSmoothly() {
        val filter = SpeedFilter()
        val pts = listOf(
            com.kinetik.app.data.TrackPoint(1000L, 41.0000, 29.0000, 36f, isMoving = true),
            com.kinetik.app.data.TrackPoint(2000L, 41.0001, 29.0000, 36f, isMoving = true),
            com.kinetik.app.data.TrackPoint(3000L, 41.0002, 29.0000, 40f, isMoving = true)
        )
        filter.restoreFromRecovery(pts)
        val next = filter.onSample(SpeedFilter.SampleInput(4000L, 41.0003, 29.0000, 5f, 11.0f))
        assertTrue(next.accepted)
        assertTrue("Recovered + next distance should be > 30m, got ${next.distanceM}", next.distanceM > 30.0)
        assertEquals(3000L, next.movingMs)
    }
}
