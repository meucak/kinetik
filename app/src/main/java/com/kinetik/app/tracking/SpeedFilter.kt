package com.kinetik.app.tracking

import com.kinetik.app.data.SmoothingProfile
import com.kinetik.app.data.TrackPoint
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

class SpeedFilter(
    var autoPauseEnabled: Boolean = true,
    var calibrationFactor: Float = 1.0f,
    var deadzoneKmh: Float = DEFAULT_DEADZONE_KMH,
    var smoothingProfile: SmoothingProfile = SmoothingProfile.BALANCED
) {

    enum class ProviderKind {
        GPS,
        FUSED,
        NETWORK
    }

    data class SampleInput(
        val timestampMs: Long,
        val lat: Double,
        val lon: Double,
        val accuracyM: Float,
        val dopplerSpeedMps: Float?,
        val speedAccuracyMps: Float? = null,
        val providerKind: ProviderKind = ProviderKind.GPS
    )

    data class FilterOutput(
        val accepted: Boolean,
        val displaySpeedKmh: Float,
        val rawFilteredSpeedKmh: Float,
        val point: TrackPoint?,
        val distanceM: Double,
        val elapsedMs: Long,
        val movingMs: Long,
        val avgSpeedKmh: Float,
        val maxSpeedKmh: Float
    )

    private var paused: Boolean = false
    private var needsAnchor: Boolean = true
    private var lastSampleMs: Long = 0L
    private var lastPrecisionMs: Long = 0L
    private var firstAnchorAttemptMs: Long = 0L
    private var lastLat: Double = 0.0
    private var lastLon: Double = 0.0

    private var distanceM: Double = 0.0
    private var elapsedMs: Long = 0L
    private var movingMs: Long = 0L
    private var displaySpeedKmh: Float = 0f
    private var maxSpeedKmh: Float = 0f
    private var prevValidSpeedKmh: Float? = null
    private var wasMoving: Boolean = false
    private var lastSpeedDeltaKmh: Float = 0f

    fun reset() {
        paused = false
        needsAnchor = true
        lastSampleMs = 0L
        lastPrecisionMs = 0L
        firstAnchorAttemptMs = 0L
        lastLat = 0.0
        lastLon = 0.0
        distanceM = 0.0
        elapsedMs = 0L
        movingMs = 0L
        displaySpeedKmh = 0f
        maxSpeedKmh = 0f
        prevValidSpeedKmh = null
        wasMoving = false
        lastSpeedDeltaKmh = 0f
    }

    fun restoreFromRecovery(points: List<TrackPoint>) {
        reset()
        if (points.isEmpty()) return
        needsAnchor = false
        val first = points.first()
        val last = points.last()
        firstAnchorAttemptMs = first.timestampMs
        lastSampleMs = last.timestampMs
        lastLat = last.lat
        lastLon = last.lon
        elapsedMs = (last.timestampMs - first.timestampMs).coerceAtLeast(0L)

        var dist = 0.0
        var moving = 0L
        var maxKmh = 0f
        var lastCrispMs = 0L

        if (!first.isCoarse && !first.isReconstructed) {
            lastCrispMs = first.timestampMs
            if (first.isMoving) maxKmh = first.speedKmh
        }

        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            val dt = (b.timestampMs - a.timestampMs).coerceAtLeast(0L)
            val step = haversineMeters(a.lat, a.lon, b.lat, b.lon)
            val plausible = dt == 0L || (step / (dt / 1000.0)) <= MAX_PLAUSIBLE_MPS
            if (plausible && (a.isMoving || b.isMoving)) {
                dist += step
                moving += dt
            }
            if (!b.isCoarse && !b.isReconstructed) {
                lastCrispMs = b.timestampMs
                if (b.isMoving && b.speedKmh > maxKmh) {
                    maxKmh = b.speedKmh
                }
            }
        }
        distanceM = dist
        movingMs = moving
        maxSpeedKmh = maxKmh
        lastPrecisionMs = lastCrispMs
        wasMoving = last.isMoving
        displaySpeedKmh = 0f
    }

    fun onPause(nowMs: Long) {
        if (paused) return
        paused = true
        displaySpeedKmh = 0f
        prevValidSpeedKmh = null
        wasMoving = false
        lastSpeedDeltaKmh = 0f
    }

    fun onResume(nowMs: Long) {
        if (!paused) return
        paused = false
        needsAnchor = true
        prevValidSpeedKmh = null
        wasMoving = false
        lastSpeedDeltaKmh = 0f
    }

    fun currentDisplaySpeedKmh(): Float = if (paused) 0f else displaySpeedKmh

    fun currentAvgSpeedKmh(): Float {
        val denomMs = if (autoPauseEnabled) movingMs else elapsedMs
        if (denomMs < 1000L || distanceM <= 0.0) return 0f
        return ((distanceM / (denomMs / 1000.0)) * 3.6).toFloat()
    }

    fun onStaleTick(nowMs: Long): Float {
        if (paused || lastSampleMs <= 0L || displaySpeedKmh <= 0f) {
            return currentDisplaySpeedKmh()
        }
        val ageMs = nowMs - lastSampleMs
        if (ageMs >= STALE_ZERO_MS) {
            displaySpeedKmh = 0f
            wasMoving = false
            lastSpeedDeltaKmh = 0f
        } else if (ageMs >= STALE_DECAY_START_MS) {
            displaySpeedKmh *= 0.55f
            if (displaySpeedKmh < 0.5f) {
                displaySpeedKmh = 0f
                wasMoving = false
                lastSpeedDeltaKmh = 0f
            }
        }
        return displaySpeedKmh
    }

    fun onSample(sample: SampleInput): FilterOutput {
        if (paused || sample.accuracyM <= 0f) {
            return rejectedOutput()
        }
        if (firstAnchorAttemptMs == 0L) {
            firstAnchorAttemptMs = sample.timestampMs
        }

        val factor = calibrationFactor.coerceIn(MIN_CALIBRATION_FACTOR, MAX_CALIBRATION_FACTOR)
        val startThresh = deadzoneKmh.coerceIn(MIN_DEADZONE_KMH, MAX_DEADZONE_KMH)
        val stopThresh = startThresh * STOP_HYSTERESIS_RATIO

        if (sample.providerKind == ProviderKind.NETWORK) {
            return handleNetworkFallbackSample(sample, factor, startThresh)
        }

        if (sample.accuracyM <= MAX_ACCURACY_M) {
            return handlePrecisionSample(sample, factor, startThresh, stopThresh)
        }

        if (sample.accuracyM <= MAX_WEAK_GPS_ACCURACY_M) {
            return handleWeakGpsSample(sample, factor, startThresh, stopThresh)
        }

        return rejectedOutput()
    }

    private fun handlePrecisionSample(
        sample: SampleInput,
        factor: Float,
        startThresh: Float,
        stopThresh: Float
    ): FilterOutput {
        if (needsAnchor) {
            needsAnchor = false
            lastSampleMs = sample.timestampMs
            lastPrecisionMs = sample.timestampMs
            lastLat = sample.lat
            lastLon = sample.lon
            val rawKmh = (sample.dopplerSpeedMps?.takeIf { it in 0f..MAX_PLAUSIBLE_MPS } ?: 0f) * 3.6f * factor
            val moving = rawKmh >= startThresh
            val clamped = if (moving) rawKmh else 0f
            wasMoving = moving
            displaySpeedKmh = clamped
            prevValidSpeedKmh = if (moving) clamped else null
            lastSpeedDeltaKmh = 0f
            val pt = TrackPoint(sample.timestampMs, sample.lat, sample.lon, clamped, moving, isCoarse = false)
            return acceptedOutput(clamped, pt)
        }

        val dtMs = sample.timestampMs - lastSampleMs
        if (dtMs <= 0L) {
            return rejectedOutput()
        }
        val dtSec = dtMs / 1000.0
        val stepDistM = haversineMeters(lastLat, lastLon, sample.lat, sample.lon)

        // Reject spatial teleport (> 60 m/s = 216 km/h)
        if (stepDistM / dtSec > MAX_PLAUSIBLE_MPS) {
            return rejectedOutput()
        }

        val spatialMps = (stepDistM / dtSec).toFloat()
        val dopplerMps = sample.dopplerSpeedMps?.takeIf { it in 0f..MAX_PLAUSIBLE_MPS }

        val fusedSpeedMps = resolveFusedSpeedMps(
            dopplerMps = dopplerMps,
            spatialMps = spatialMps,
            accuracyM = sample.accuracyM,
            speedAccuracyMps = sample.speedAccuracyMps,
            dtSec = dtSec,
            factor = factor
        )

        val calibratedKmh = (fusedSpeedMps * 3.6f * factor).coerceAtLeast(0f)
        val isMoving = if (wasMoving) calibratedKmh >= stopThresh else calibratedKmh >= startThresh
        wasMoving = isMoving
        val filteredKmh = if (isMoving) calibratedKmh else 0f

        elapsedMs += dtMs
        if (isMoving) {
            distanceM += stepDistM
            movingMs += dtMs

            val deltaKmh = filteredKmh - displaySpeedKmh
            displaySpeedKmh = if (displaySpeedKmh == 0f) {
                filteredKmh
            } else {
                val alpha = computeAdaptiveAlpha(
                    dtSec = dtSec,
                    accuracyM = sample.accuracyM,
                    speedAccuracyMps = sample.speedAccuracyMps,
                    deltaKmh = deltaKmh
                )
                alpha * filteredKmh + (1f - alpha) * displaySpeedKmh
            }
            lastSpeedDeltaKmh = deltaKmh

            val prev = prevValidSpeedKmh
            if (dtMs <= MAX_SPEED_MAX_DT_MS &&
                (filteredKmh <= maxSpeedKmh || (prev != null && abs(filteredKmh - prev) <= MAX_STEP_DELTA_KMH))
            ) {
                maxSpeedKmh = max(maxSpeedKmh, filteredKmh)
                prevValidSpeedKmh = filteredKmh
            } else if (dtMs > MAX_SPEED_MAX_DT_MS) {
                prevValidSpeedKmh = filteredKmh
            }
        } else {
            displaySpeedKmh = 0f
            prevValidSpeedKmh = 0f
            lastSpeedDeltaKmh = 0f
        }

        lastSampleMs = sample.timestampMs
        lastPrecisionMs = sample.timestampMs
        lastLat = sample.lat
        lastLon = sample.lon

        val point = TrackPoint(
            timestampMs = sample.timestampMs,
            lat = sample.lat,
            lon = sample.lon,
            speedKmh = filteredKmh,
            isMoving = isMoving,
            isCoarse = false
        )
        return acceptedOutput(filteredKmh, point)
    }

    private fun handleWeakGpsSample(
        sample: SampleInput,
        factor: Float,
        startThresh: Float,
        stopThresh: Float
    ): FilterOutput {
        val allowed = if (lastPrecisionMs == 0L) {
            sample.timestampMs - firstAnchorAttemptMs >= WEAK_INITIAL_WAIT_MS
        } else {
            sample.timestampMs - lastPrecisionMs >= WEAK_FALLBACK_WAIT_MS
        }
        if (!allowed) {
            return rejectedOutput()
        }

        if (needsAnchor) {
            needsAnchor = false
            lastSampleMs = sample.timestampMs
            lastLat = sample.lat
            lastLon = sample.lon
            val rawKmh = (sample.dopplerSpeedMps?.takeIf { it in 0f..MAX_PLAUSIBLE_MPS } ?: 0f) * 3.6f * factor
            val moving = rawKmh >= startThresh
            val clamped = if (moving) rawKmh else 0f
            wasMoving = moving
            displaySpeedKmh = clamped
            lastSpeedDeltaKmh = 0f
            val pt = TrackPoint(sample.timestampMs, sample.lat, sample.lon, clamped, moving, isCoarse = true)
            return acceptedOutput(clamped, pt)
        }

        val dtMs = sample.timestampMs - lastSampleMs
        if (dtMs <= 0L) {
            return rejectedOutput()
        }
        val dtSec = dtMs / 1000.0
        val stepDistM = haversineMeters(lastLat, lastLon, sample.lat, sample.lon)

        if (stepDistM / dtSec > MAX_PLAUSIBLE_MPS) {
            return rejectedOutput()
        }

        // Ignore stationary weak-fix jitter unless meaningful displacement or long interval elapsed
        val minStepM = max(15.0, sample.accuracyM * 0.5)
        if (stepDistM < minStepM && dtMs < 10_000L) {
            return rejectedOutput()
        }

        val spatialMps = (stepDistM / dtSec).toFloat()
        val dopplerMps = sample.dopplerSpeedMps?.takeIf { it in 0f..MAX_PLAUSIBLE_MPS }
        val fusedSpeedMps = resolveFusedSpeedMps(
            dopplerMps = dopplerMps,
            spatialMps = spatialMps,
            accuracyM = sample.accuracyM,
            speedAccuracyMps = sample.speedAccuracyMps,
            dtSec = dtSec,
            factor = factor
        )

        val calibratedKmh = (fusedSpeedMps * 3.6f * factor).coerceIn(0f, 160f)
        val isMoving = if (wasMoving) calibratedKmh >= stopThresh else calibratedKmh >= startThresh
        wasMoving = isMoving
        val filteredKmh = if (isMoving) calibratedKmh else 0f

        elapsedMs += dtMs
        if (isMoving) {
            if (stepDistM > sample.accuracyM * 0.75) {
                distanceM += stepDistM
                movingMs += dtMs
            }
            val deltaKmh = filteredKmh - displaySpeedKmh
            displaySpeedKmh = if (displaySpeedKmh == 0f) {
                filteredKmh
            } else {
                val alpha = computeAdaptiveAlpha(
                    dtSec = dtSec,
                    accuracyM = sample.accuracyM,
                    speedAccuracyMps = sample.speedAccuracyMps,
                    deltaKmh = deltaKmh
                )
                alpha * filteredKmh + (1f - alpha) * displaySpeedKmh
            }
            lastSpeedDeltaKmh = deltaKmh
        } else {
            displaySpeedKmh = 0f
            lastSpeedDeltaKmh = 0f
        }

        // Weak GPS never updates maxSpeedKmh
        lastSampleMs = sample.timestampMs
        lastLat = sample.lat
        lastLon = sample.lon

        val point = TrackPoint(
            timestampMs = sample.timestampMs,
            lat = sample.lat,
            lon = sample.lon,
            speedKmh = filteredKmh,
            isMoving = isMoving,
            isCoarse = true
        )
        return acceptedOutput(filteredKmh, point)
    }

    private fun handleNetworkFallbackSample(
        sample: SampleInput,
        factor: Float,
        startThresh: Float
    ): FilterOutput {
        if (sample.accuracyM > MAX_NETWORK_ACCURACY_M) {
            return rejectedOutput()
        }
        val allowed = if (lastSampleMs == 0L) {
            sample.timestampMs - firstAnchorAttemptMs >= NETWORK_INITIAL_WAIT_MS
        } else {
            sample.timestampMs - lastSampleMs >= NETWORK_FALLBACK_WAIT_MS
        }
        if (!allowed) {
            return rejectedOutput()
        }

        if (needsAnchor) {
            needsAnchor = false
            lastSampleMs = sample.timestampMs
            lastLat = sample.lat
            lastLon = sample.lon
            val pt = TrackPoint(sample.timestampMs, sample.lat, sample.lon, 0f, isMoving = false, isCoarse = true)
            return acceptedOutput(0f, pt)
        }

        val dtMs = sample.timestampMs - lastSampleMs
        if (dtMs <= 0L) {
            return rejectedOutput()
        }
        val dtSec = dtMs / 1000.0
        val stepDistM = haversineMeters(lastLat, lastLon, sample.lat, sample.lon)

        if (stepDistM / dtSec > MAX_PLAUSIBLE_MPS) {
            return rejectedOutput()
        }
        val minStepM = max(60.0, sample.accuracyM * 0.6)
        if (stepDistM < minStepM) {
            return rejectedOutput()
        }

        val impliedKmh = ((stepDistM / dtSec) * 3.6 * factor).toFloat().coerceIn(0f, 130f)
        val isMoving = impliedKmh >= startThresh
        wasMoving = isMoving

        elapsedMs += dtMs
        if (isMoving) {
            distanceM += stepDistM
            movingMs += dtMs
        }

        // Network fallback never updates maxSpeedKmh or spikes displaySpeedKmh
        lastSampleMs = sample.timestampMs
        lastLat = sample.lat
        lastLon = sample.lon

        val point = TrackPoint(
            timestampMs = sample.timestampMs,
            lat = sample.lat,
            lon = sample.lon,
            speedKmh = if (isMoving) impliedKmh else 0f,
            isMoving = isMoving,
            isCoarse = true
        )
        return acceptedOutput(if (isMoving) impliedKmh else 0f, point)
    }

    private fun resolveFusedSpeedMps(
        dopplerMps: Float?,
        spatialMps: Float,
        accuracyM: Float,
        speedAccuracyMps: Float?,
        dtSec: Double,
        factor: Float
    ): Float {
        if (dopplerMps == null) return spatialMps

        // Reject single-sample Doppler spike if it disagrees strongly with both prior speed and spatial step
        val prev = prevValidSpeedKmh
        val dopplerCalibratedKmh = dopplerMps * 3.6f * factor
        if (prev != null &&
            abs(dopplerCalibratedKmh - prev) > MAX_STEP_DELTA_KMH &&
            abs(dopplerMps - spatialMps) > DOPPLER_SPATIAL_DISCREPANCY_MPS
        ) {
            return spatialMps
        }

        // Inverse-variance blend when Doppler speed uncertainty is high while horizontal fix is crisp
        if (speedAccuracyMps != null &&
            speedAccuracyMps > HIGH_SPEED_UNCERTAINTY_MPS &&
            accuracyM <= 10f &&
            dtSec >= 0.8
        ) {
            val varD = (speedAccuracyMps * speedAccuracyMps).toDouble()
            val spatialSigma = accuracyM / dtSec
            val varS = spatialSigma * spatialSigma
            val wD = 1.0 / max(varD, 0.04)
            val wS = 1.0 / max(varS, 0.04)
            return ((wD * dopplerMps + wS * spatialMps) / (wD + wS)).toFloat()
        }

        return dopplerMps
    }

    private fun computeAdaptiveAlpha(
        dtSec: Double,
        accuracyM: Float,
        speedAccuracyMps: Float?,
        deltaKmh: Float
    ): Float {
        var tau = smoothingProfile.tauSec.toDouble()
        if (accuracyM > 12f || (speedAccuracyMps != null && speedAccuracyMps > 1.5f)) {
            tau *= 1.35
        } else if (accuracyM <= 6f && (speedAccuracyMps == null || speedAccuracyMps <= 0.6f)) {
            tau *= 0.80
        }

        val sameTrend = (deltaKmh > 0f && lastSpeedDeltaKmh > 0f) || (deltaKmh < 0f && lastSpeedDeltaKmh < 0f)
        if (sameTrend && abs(deltaKmh) >= 2.5f) {
            tau *= 0.65
        }

        val alpha = 1.0 - exp(-dtSec / max(tau, 0.15))
        return alpha.toFloat().coerceIn(0.18f, 0.88f)
    }

    private fun acceptedOutput(filteredKmh: Float, point: TrackPoint): FilterOutput =
        FilterOutput(
            accepted = true,
            displaySpeedKmh = displaySpeedKmh,
            rawFilteredSpeedKmh = filteredKmh,
            point = point,
            distanceM = distanceM,
            elapsedMs = elapsedMs,
            movingMs = movingMs,
            avgSpeedKmh = currentAvgSpeedKmh(),
            maxSpeedKmh = maxSpeedKmh
        )

    private fun rejectedOutput(): FilterOutput =
        FilterOutput(
            accepted = false,
            displaySpeedKmh = displaySpeedKmh,
            rawFilteredSpeedKmh = 0f,
            point = null,
            distanceM = distanceM,
            elapsedMs = elapsedMs,
            movingMs = movingMs,
            avgSpeedKmh = currentAvgSpeedKmh(),
            maxSpeedKmh = maxSpeedKmh
        )

    companion object {
        private const val MAX_ACCURACY_M = 25f
        private const val MAX_WEAK_GPS_ACCURACY_M = 120f
        private const val MAX_NETWORK_ACCURACY_M = 600f
        private const val WEAK_INITIAL_WAIT_MS = 5_000L
        private const val WEAK_FALLBACK_WAIT_MS = 8_000L
        private const val NETWORK_INITIAL_WAIT_MS = 10_000L
        private const val NETWORK_FALLBACK_WAIT_MS = 12_000L
        private const val MAX_SPEED_MAX_DT_MS = 15_000L
        private const val DEFAULT_DEADZONE_KMH = 1.2f
        private const val MIN_DEADZONE_KMH = 0.5f
        private const val MAX_DEADZONE_KMH = 4.0f
        private const val STOP_HYSTERESIS_RATIO = 0.72f
        private const val MIN_CALIBRATION_FACTOR = 0.80f
        private const val MAX_CALIBRATION_FACTOR = 1.25f
        private const val MAX_PLAUSIBLE_MPS = 60f
        private const val MAX_STEP_DELTA_KMH = 18f
        private const val DOPPLER_SPATIAL_DISCREPANCY_MPS = 4.2f
        private const val HIGH_SPEED_UNCERTAINTY_MPS = 1.8f
        private const val STALE_DECAY_START_MS = 3500L
        private const val STALE_ZERO_MS = 5500L
        private const val EARTH_RADIUS_M = 6_371_000.0

        fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
            val dLat = (lat2 - lat1) * PI / 180.0
            val dLon = (lon2 - lon1) * PI / 180.0
            val rLat1 = lat1 * PI / 180.0
            val rLat2 = lat2 * PI / 180.0
            val a = sin(dLat / 2.0) * sin(dLat / 2.0) +
                cos(rLat1) * cos(rLat2) * sin(dLon / 2.0) * sin(dLon / 2.0)
            val c = 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
            return EARTH_RADIUS_M * c
        }
    }
}
