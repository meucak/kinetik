package com.kinetik.app.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.sin

class MotionFusionEngineTest {

    @Test
    fun stationaryLinearAccelTransitionsToStationaryAndTracksDuration() {
        val engine = MotionFusionEngine()
        var t = 1_000L

        // 4 seconds of very low noise (< 0.08 m/s^2) at 10 Hz
        for (i in 0..40) {
            val noise = if (i % 2 == 0) 0.04f else -0.04f
            engine.onLinearAcceleration(t, noise, 0.02f, -0.02f)
            t += 100L
        }

        val snap = engine.snapshot(t + 7_000L)
        val freshSnap = engine.snapshot(t + 1_000L)
        assertEquals(MotionState.STATIONARY, freshSnap.motionState)
        assertTrue("Expected stationaryDurationMs >= 1000ms, got ${freshSnap.stationaryDurationMs}", freshSnap.stationaryDurationMs >= 1_000L)
        assertEquals(MotionState.UNKNOWN, snap.motionState)
    }

    @Test
    fun walkingRhythmTriggersMovingThenReturnsToStationary() {
        val engine = MotionFusionEngine()
        var t = 10_000L

        // Start stationary
        for (i in 0..42) {
            engine.onLinearAcceleration(t, 0.03f, 0.02f, 0.01f)
            t += 100L
        }
        assertEquals(MotionState.STATIONARY, engine.snapshot(t).motionState)

        // Walking oscillation (~1.8 m/s^2 peaks at ~2 Hz step cadence)
        for (i in 0..20) {
            val stepPulse = (1.6 * sin(i * 0.65)).toFloat()
            engine.onLinearAcceleration(t, 0.2f, stepPulse, 0.3f)
            t += 100L
        }
        assertEquals(MotionState.MOVING, engine.snapshot(t).motionState)

        // Sit back down for 6 seconds (window 2.5s clears + 2.5s confirm)
        for (i in 0..60) {
            engine.onLinearAcceleration(t, 0.02f, -0.02f, 0.01f)
            t += 100L
        }
        assertEquals(MotionState.STATIONARY, engine.snapshot(t).motionState)
    }

    @Test
    fun rawAccelerometerSubtractsGravityAndDetectsMotion() {
        val engine = MotionFusionEngine()
        var t = 1_000L

        // Resting phone with gravity on Y axis (9.81 m/s^2)
        for (i in 0..42) {
            engine.onRawAccelerometer(t, 0.02f, 9.81f, -0.01f)
            t += 100L
        }
        assertEquals(MotionState.STATIONARY, engine.snapshot(t).motionState)

        // Walking pulses on top of gravity
        for (i in 0..20) {
            val pulse = (1.8 * sin(i * 0.7)).toFloat()
            engine.onRawAccelerometer(t, 0.3f, 9.81f + pulse, 0.2f)
            t += 100L
        }
        assertEquals(MotionState.MOVING, engine.snapshot(t).motionState)
    }

    @Test
    fun compassHeadingNormalizesAndExpiresWhenStale() {
        val engine = MotionFusionEngine()
        engine.onLinearAcceleration(1_000L, 0f, 0f, 0f)
        engine.onCompassHeading(1_000L, -45f)

        val fresh = engine.snapshot(2_000L)
        assertEquals(315f, fresh.headingDeg ?: -1f, 0.01f)

        val expired = engine.snapshot(7_000L)
        assertNull(expired.headingDeg)
    }
}
