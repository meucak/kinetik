package com.kinetik.app.tracking

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import kotlin.math.PI
import kotlin.math.sqrt

enum class MotionState {
    UNKNOWN,
    STATIONARY,
    MOVING
}

data class SensorSnapshot(
    val motionState: MotionState = MotionState.UNKNOWN,
    val linearAccelRms: Float = 0f,
    val stationaryDurationMs: Long = 0L,
    val headingDeg: Float? = null,
    val headingAgeMs: Long = Long.MAX_VALUE
)

/**
 * Pure-Kotlin rolling-window accelerometer + compass fusion engine.
 * Classifies phone motion into UNKNOWN / STATIONARY / MOVING without requiring
 * ACTIVITY_RECOGNITION runtime permission.
 */
class MotionFusionEngine {

    private data class AccelSample(val timestampMs: Long, val mag: Float)

    private val lock = Any()
    private val window = ArrayDeque<AccelSample>()

    private var currentState: MotionState = MotionState.UNKNOWN
    private var lastAccelMs: Long = 0L
    private var lowActivitySinceMs: Long = 0L
    private var stationarySinceMs: Long = 0L
    private var lastRms: Float = 0f

    private var hasGravity: Boolean = false
    private var gx: Float = 0f
    private var gy: Float = 0f
    private var gz: Float = 0f

    private var lastHeadingDeg: Float? = null
    private var lastHeadingMs: Long = 0L

    fun reset() {
        synchronized(lock) {
            window.clear()
            currentState = MotionState.UNKNOWN
            lastAccelMs = 0L
            lowActivitySinceMs = 0L
            stationarySinceMs = 0L
            lastRms = 0f
            hasGravity = false
            gx = 0f
            gy = 0f
            gz = 0f
            lastHeadingDeg = null
            lastHeadingMs = 0L
        }
    }

    fun onRawAccelerometer(timestampMs: Long, ax: Float, ay: Float, az: Float): MotionState {
        synchronized(lock) {
            if (!hasGravity) {
                gx = ax
                gy = ay
                gz = az
                hasGravity = true
            } else {
                gx = GRAVITY_ALPHA * gx + (1f - GRAVITY_ALPHA) * ax
                gy = GRAVITY_ALPHA * gy + (1f - GRAVITY_ALPHA) * ay
                gz = GRAVITY_ALPHA * gz + (1f - GRAVITY_ALPHA) * az
            }
            return onLinearAccelerationLocked(timestampMs, ax - gx, ay - gy, az - gz)
        }
    }

    fun onLinearAcceleration(timestampMs: Long, ax: Float, ay: Float, az: Float): MotionState {
        synchronized(lock) {
            return onLinearAccelerationLocked(timestampMs, ax, ay, az)
        }
    }

    private fun onLinearAccelerationLocked(
        timestampMs: Long,
        ax: Float,
        ay: Float,
        az: Float
    ): MotionState {
        if (lastAccelMs > 0L && timestampMs < lastAccelMs) {
            return currentState
        }
        val mag = sqrt((ax * ax + ay * ay + az * az).toDouble()).toFloat()
        window.addLast(AccelSample(timestampMs, mag))
        lastAccelMs = timestampMs

        val cutoff = timestampMs - WINDOW_MS
        while (window.isNotEmpty() && window.first().timestampMs < cutoff) {
            window.removeFirst()
        }

        var sumSq = 0.0
        var peaks = 0
        for (sample in window) {
            sumSq += sample.mag * sample.mag
            if (sample.mag >= PEAK_THRESHOLD_MPS2) {
                peaks++
            }
        }
        val rms = if (window.isNotEmpty()) sqrt(sumSq / window.size).toFloat() else 0f
        lastRms = rms

        val spanMs = if (window.size >= 2) window.last().timestampMs - window.first().timestampMs else 0L

        if (rms >= MOVING_RMS_THRESHOLD || (peaks >= 2 && rms >= MOVING_PEAK_RMS_THRESHOLD)) {
            currentState = MotionState.MOVING
            lowActivitySinceMs = 0L
            stationarySinceMs = 0L
            return currentState
        }

        if (spanMs < MIN_INIT_SPAN_MS && currentState == MotionState.UNKNOWN) {
            return currentState
        }

        if (rms < STATIONARY_RMS_THRESHOLD && peaks == 0) {
            if (lowActivitySinceMs == 0L) {
                lowActivitySinceMs = timestampMs
            }
            if (timestampMs - lowActivitySinceMs >= STATIONARY_CONFIRM_MS) {
                if (currentState != MotionState.STATIONARY) {
                    currentState = MotionState.STATIONARY
                    stationarySinceMs = timestampMs
                }
            }
        } else {
            lowActivitySinceMs = 0L
        }

        return currentState
    }

    fun onCompassHeading(timestampMs: Long, headingDeg: Float) {
        synchronized(lock) {
            val normalized = ((headingDeg % 360f) + 360f) % 360f
            lastHeadingDeg = normalized
            lastHeadingMs = timestampMs
        }
    }

    fun snapshot(nowMs: Long): SensorSnapshot {
        synchronized(lock) {
            val accelStale = lastAccelMs == 0L || (nowMs - lastAccelMs) > STALE_ACCEL_MS
            val state = if (accelStale) MotionState.UNKNOWN else currentState
            val stationaryDur = if (state == MotionState.STATIONARY && stationarySinceMs > 0L) {
                (nowMs - stationarySinceMs).coerceAtLeast(0L)
            } else {
                0L
            }
            val headingAge = if (lastHeadingDeg != null && lastHeadingMs > 0L) {
                (nowMs - lastHeadingMs).coerceAtLeast(0L)
            } else {
                Long.MAX_VALUE
            }
            val validHeading = if (headingAge <= STALE_HEADING_MS) lastHeadingDeg else null
            return SensorSnapshot(
                motionState = state,
                linearAccelRms = if (accelStale) 0f else lastRms,
                stationaryDurationMs = stationaryDur,
                headingDeg = validHeading,
                headingAgeMs = headingAge
            )
        }
    }

    companion object {
        private const val WINDOW_MS = 2500L
        private const val MIN_INIT_SPAN_MS = 1200L
        private const val STATIONARY_CONFIRM_MS = 2500L
        private const val STALE_ACCEL_MS = 6000L
        private const val STALE_HEADING_MS = 5000L
        private const val GRAVITY_ALPHA = 0.85f
        private const val PEAK_THRESHOLD_MPS2 = 0.80f
        private const val MOVING_RMS_THRESHOLD = 0.42f
        private const val MOVING_PEAK_RMS_THRESHOLD = 0.30f
        private const val STATIONARY_RMS_THRESHOLD = 0.30f
    }
}

/**
 * Low-power hardware sensor gate using batched accelerometer (~10 Hz) and
 * on-demand rotation-vector compass (~5 Hz, disabled while stationary).
 */
class MotionSensorGate(
    context: Context,
    private val onMotionStateChanged: (MotionState) -> Unit
) : SensorEventListener {

    private val sensorManager = context.applicationContext.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    private val mainHandler = Handler(Looper.getMainLooper())
    private val engine = MotionFusionEngine()

    private val accelSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_LINEAR_ACCELERATION)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    private val accelIsLinear: Boolean = accelSensor?.type == Sensor.TYPE_LINEAR_ACCELERATION

    private val rotationSensor: Sensor? = sensorManager?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR)

    private val rotMatrix = FloatArray(9)
    private val orientAngles = FloatArray(3)

    private var started = false
    private var orientationRequested = true
    private var orientationRegistered = false
    private var lastReportedState = MotionState.UNKNOWN

    fun start() {
        if (started) return
        started = true
        engine.reset()
        lastReportedState = MotionState.UNKNOWN
        runCatching {
            accelSensor?.let { sensor ->
                sensorManager?.registerListener(
                    this,
                    sensor,
                    ACCEL_SAMPLING_US,
                    BATCH_LATENCY_US,
                    mainHandler
                )
            }
            if (orientationRequested) {
                registerOrientationLocked()
            }
        }
    }

    fun stop() {
        if (!started) return
        started = false
        orientationRegistered = false
        runCatching {
            sensorManager?.unregisterListener(this)
        }
        engine.reset()
        lastReportedState = MotionState.UNKNOWN
    }

    fun setOrientationEnabled(enabled: Boolean) {
        if (orientationRequested == enabled) return
        orientationRequested = enabled
        if (!started) return
        runCatching {
            if (enabled) {
                registerOrientationLocked()
            } else if (orientationRegistered) {
                rotationSensor?.let { sensorManager?.unregisterListener(this, it) }
                orientationRegistered = false
            }
        }
    }

    private fun registerOrientationLocked() {
        if (orientationRegistered) return
        rotationSensor?.let { sensor ->
            val ok = sensorManager?.registerListener(
                this,
                sensor,
                ORIENTATION_SAMPLING_US,
                BATCH_LATENCY_US,
                mainHandler
            ) ?: false
            orientationRegistered = ok
        }
    }

    fun snapshot(nowElapsedMs: Long = SystemClock.elapsedRealtime()): SensorSnapshot =
        engine.snapshot(nowElapsedMs)

    override fun onSensorChanged(event: SensorEvent) {
        val nowElapsed = if (event.timestamp > 0L) {
            event.timestamp / 1_000_000L
        } else {
            SystemClock.elapsedRealtime()
        }
        when (event.sensor.type) {
            Sensor.TYPE_LINEAR_ACCELERATION -> {
                if (event.values.size >= 3) {
                    val next = engine.onLinearAcceleration(nowElapsed, event.values[0], event.values[1], event.values[2])
                    dispatchIfChanged(next)
                }
            }
            Sensor.TYPE_ACCELEROMETER -> {
                if (!accelIsLinear && event.values.size >= 3) {
                    val next = engine.onRawAccelerometer(nowElapsed, event.values[0], event.values[1], event.values[2])
                    dispatchIfChanged(next)
                }
            }
            Sensor.TYPE_ROTATION_VECTOR,
            Sensor.TYPE_GEOMAGNETIC_ROTATION_VECTOR -> {
                if (event.values.size >= 3) {
                    SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                    SensorManager.getOrientation(rotMatrix, orientAngles)
                    val azimuthDeg = (orientAngles[0] * (180.0 / PI)).toFloat()
                    engine.onCompassHeading(nowElapsed, azimuthDeg)
                }
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {
        // No-op
    }

    private fun dispatchIfChanged(next: MotionState) {
        if (next != lastReportedState) {
            lastReportedState = next
            mainHandler.post { onMotionStateChanged(next) }
        }
    }

    companion object {
        private const val ACCEL_SAMPLING_US = 100_000 // 10 Hz
        private const val ORIENTATION_SAMPLING_US = 200_000 // 5 Hz
        private const val BATCH_LATENCY_US = 500_000 // 500 ms hardware batching
    }
}
