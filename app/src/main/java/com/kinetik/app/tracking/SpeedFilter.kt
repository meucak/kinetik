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
        val providerKind: ProviderKind = ProviderKind.GPS,
        val bearingDeg: Float? = null,
        val sensorMotion: MotionState = MotionState.UNKNOWN,
        val compassHeadingDeg: Float? = null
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
    private var lastGpsPrecisionMs: Long = 0L
    private var firstAnchorAttemptMs: Long = 0L
    private var lastLat: Double = 0.0
    private var lastLon: Double = 0.0
    private var lastAccuracyM: Float = MAX_ACCURACY_M

    private var stationaryLocked: Boolean = true
    private var stationaryAnchorLat: Double = 0.0
    private var stationaryAnchorLon: Double = 0.0
    private var stationaryAnchorAccM: Float = MAX_ACCURACY_M

    private var pendingDistM: Double = 0.0
    private var pendingPathM: Double = 0.0
    private var pendingMovingMs: Long = 0L
    private var pendingMaxSpeedKmh: Float = 0f
    private var breakoutStreak: Int = 0

    private var progressAnchorLat: Double = 0.0
    private var progressAnchorLon: Double = 0.0
    private var progressAnchorAccM: Float = MAX_ACCURACY_M
    private var progressAnchorMs: Long = 0L

    private var coarseCandidateLat: Double? = null
    private var coarseCandidateLon: Double? = null
    private var coarseCandidateDistM: Double = 0.0
    private var networkCandidateLat: Double? = null
    private var networkCandidateLon: Double? = null
    private var networkCandidateDistM: Double = 0.0

    private var distanceM: Double = 0.0
    private var elapsedMs: Long = 0L
    private var movingMs: Long = 0L
    private var displaySpeedKmh: Float = 0f
    private var maxSpeedKmh: Float = 0f
    private var prevValidSpeedKmh: Float? = null
    private var wasMoving: Boolean = false
    private var lastSpeedDeltaKmh: Float = 0f
    private var lastMovingGpsBearingDeg: Float? = null
    private var lastMovingCompassDeg: Float? = null

    fun reset() {
        paused = false
        needsAnchor = true
        lastSampleMs = 0L
        lastPrecisionMs = 0L
        lastGpsPrecisionMs = 0L
        firstAnchorAttemptMs = 0L
        lastLat = 0.0
        lastLon = 0.0
        lastAccuracyM = MAX_ACCURACY_M
        stationaryLocked = true
        stationaryAnchorLat = 0.0
        stationaryAnchorLon = 0.0
        stationaryAnchorAccM = MAX_ACCURACY_M
        progressAnchorLat = 0.0
        progressAnchorLon = 0.0
        progressAnchorAccM = MAX_ACCURACY_M
        progressAnchorMs = 0L
        clearPendingMovement()
        distanceM = 0.0
        elapsedMs = 0L
        movingMs = 0L
        displaySpeedKmh = 0f
        maxSpeedKmh = 0f
        prevValidSpeedKmh = null
        wasMoving = false
        lastSpeedDeltaKmh = 0f
        lastMovingGpsBearingDeg = null
        lastMovingCompassDeg = null
    }

    private fun clearPendingMovement() {
        pendingDistM = 0.0
        pendingPathM = 0.0
        pendingMovingMs = 0L
        pendingMaxSpeedKmh = 0f
        breakoutStreak = 0
        coarseCandidateLat = null
        coarseCandidateLon = null
        coarseCandidateDistM = 0.0
        networkCandidateLat = null
        networkCandidateLon = null
        networkCandidateDistM = 0.0
    }

    private fun lockStationaryAt(lat: Double, lon: Double, accM: Float) {
        stationaryLocked = true
        stationaryAnchorLat = lat
        stationaryAnchorLon = lon
        stationaryAnchorAccM = accM
        clearPendingMovement()
    }

    private fun resetProgressAnchor(lat: Double, lon: Double, accM: Float, tsMs: Long) {
        progressAnchorLat = lat
        progressAnchorLon = lon
        progressAnchorAccM = accM
        progressAnchorMs = tsMs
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
        lastAccuracyM = if (last.isCoarse) MAX_WEAK_GPS_ACCURACY_M else MAX_ACCURACY_M
        stationaryAnchorLat = last.lat
        stationaryAnchorLon = last.lon
        stationaryAnchorAccM = lastAccuracyM
        resetProgressAnchor(last.lat, last.lon, lastAccuracyM, last.timestampMs)
        stationaryLocked = !last.isMoving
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
        lastGpsPrecisionMs = lastCrispMs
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
        lastMovingGpsBearingDeg = null
        lastMovingCompassDeg = null
        clearPendingMovement()
    }

    fun onResume(nowMs: Long) {
        if (!paused) return
        paused = false
        needsAnchor = true
        stationaryLocked = true
        lastAccuracyM = MAX_ACCURACY_M
        prevValidSpeedKmh = null
        wasMoving = false
        lastSpeedDeltaKmh = 0f
        lastMovingGpsBearingDeg = null
        lastMovingCompassDeg = null
        clearPendingMovement()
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
            if (!needsAnchor) {
                lockStationaryAt(lastLat, lastLon, lastAccuracyM)
            }
        } else if (ageMs >= STALE_DECAY_START_MS) {
            displaySpeedKmh *= 0.55f
            if (displaySpeedKmh < 0.5f) {
                displaySpeedKmh = 0f
                wasMoving = false
                lastSpeedDeltaKmh = 0f
                if (!needsAnchor) {
                    lockStationaryAt(lastLat, lastLon, lastAccuracyM)
                }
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

        if (sample.providerKind == ProviderKind.FUSED &&
            lastGpsPrecisionMs > 0L &&
            (sample.timestampMs - lastGpsPrecisionMs) < FUSED_SUPPRESS_AFTER_GPS_MS
        ) {
            return rejectedOutput()
        }

        if (sample.providerKind == ProviderKind.NETWORK) {
            return handleNetworkFallbackSample(sample, factor, startThresh)
        }

        if (sample.providerKind == ProviderKind.FUSED) {
            return if (sample.accuracyM <= MAX_WEAK_GPS_ACCURACY_M) {
                handleWeakGpsSample(sample, factor, startThresh, stopThresh)
            } else {
                rejectedOutput()
            }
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
            if (sample.providerKind == ProviderKind.GPS) {
                lastGpsPrecisionMs = sample.timestampMs
            }
            lastLat = sample.lat
            lastLon = sample.lon
            lastAccuracyM = sample.accuracyM
            val dopplerMps = sample.dopplerSpeedMps
                ?.takeIf { it in 0f..MAX_PLAUSIBLE_MPS }
                ?.takeIf { sample.speedAccuracyMps == null || it > sample.speedAccuracyMps * DOPPLER_NOISE_FLOOR_RATIO }
            val rawKmh = (dopplerMps ?: 0f) * 3.6f * factor
            val moving = sample.sensorMotion != MotionState.STATIONARY && rawKmh >= startThresh
            stationaryAnchorLat = sample.lat
            stationaryAnchorLon = sample.lon
            stationaryAnchorAccM = sample.accuracyM
            resetProgressAnchor(sample.lat, sample.lon, sample.accuracyM, sample.timestampMs)
            clearPendingMovement()
            stationaryLocked = !(moving && sample.accuracyM <= 12f && rawKmh >= max(startThresh, INITIAL_MOVING_UNLOCK_KMH))
            val emitMoving = moving && (!stationaryLocked || (sample.accuracyM <= 8f && dopplerMps != null))
            val clamped = if (emitMoving) rawKmh else 0f
            wasMoving = emitMoving
            displaySpeedKmh = clamped
            prevValidSpeedKmh = if (emitMoving) clamped else null
            lastSpeedDeltaKmh = 0f
            val pt = TrackPoint(sample.timestampMs, sample.lat, sample.lon, clamped, emitMoving, isCoarse = false)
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

        // Accelerometer stationary gate with vehicle/cycling safety net
        if (sample.sensorMotion == MotionState.STATIONARY) {
            val hasStrongVehicleEvidence =
                (dopplerMps != null &&
                    dopplerMps >= VEHICLE_OVERRIDE_MIN_MPS &&
                    sample.accuracyM <= VEHICLE_OVERRIDE_MAX_ACC_M &&
                    (sample.speedAccuracyMps == null || sample.speedAccuracyMps <= VEHICLE_OVERRIDE_MAX_SPEED_ACC_MPS) &&
                    spatialMps >= VEHICLE_OVERRIDE_MIN_SPATIAL_MPS) ||
                    (stepDistM >= max(35.0, sample.accuracyM * 2.5) && spatialMps >= 2.0f)

            if (!hasStrongVehicleEvidence) {
                if (!stationaryLocked) {
                    lockStationaryAt(lastLat, lastLon, lastAccuracyM)
                } else {
                    clearPendingMovement()
                }
                wasMoving = false
                displaySpeedKmh = 0f
                prevValidSpeedKmh = 0f
                lastSpeedDeltaKmh = 0f
                elapsedMs += dtMs
                lastSampleMs = sample.timestampMs
                lastPrecisionMs = sample.timestampMs
                if (sample.providerKind == ProviderKind.GPS) {
                    lastGpsPrecisionMs = sample.timestampMs
                }
                lastLat = stationaryAnchorLat
                lastLon = stationaryAnchorLon
                lastAccuracyM = stationaryAnchorAccM
                val pinnedPoint = TrackPoint(
                    timestampMs = sample.timestampMs,
                    lat = stationaryAnchorLat,
                    lon = stationaryAnchorLon,
                    speedKmh = 0f,
                    isMoving = false,
                    isCoarse = false
                )
                return acceptedOutput(0f, pinnedPoint)
            }
        }

        val fusedSpeedMps = resolveFusedSpeedMps(
            dopplerMps = dopplerMps,
            spatialMps = spatialMps,
            accuracyM = sample.accuracyM,
            prevAccuracyM = lastAccuracyM,
            stepDistM = stepDistM,
            speedAccuracyMps = sample.speedAccuracyMps,
            dtSec = dtSec,
            factor = factor
        )

        val calibratedKmh = (fusedSpeedMps * 3.6f * factor).coerceAtLeast(0f)
        var isMoving = if (wasMoving) calibratedKmh >= stopThresh else calibratedKmh >= startThresh

        // Pure-GPS static drift guard when Doppler is missing while starting from rest
        if (isMoving && !wasMoving && dopplerMps == null && stepDistM < max(3.5, sample.accuracyM * 0.6)) {
            isMoving = false
        }

        val stepBearing = if (stepDistM >= 0.5) {
            computeBearingDeg(lastLat, lastLon, sample.lat, sample.lon)
        } else {
            sample.bearingDeg
        }

        // Compass / bearing zig-zag rejection for slow-speed multipath bounce-back
        if (isMoving && calibratedKmh < COMPASS_GUARD_MAX_KMH && stepDistM < max(8.0, sample.accuracyM * 0.8) && stepDistM >= 0.5) {
            val prevGpsBearing = lastMovingGpsBearingDeg
            val curCompass = sample.compassHeadingDeg
            val prevCompass = lastMovingCompassDeg
            if (stepBearing != null && prevGpsBearing != null && curCompass != null && prevCompass != null) {
                if (angularDiffDeg(stepBearing, prevGpsBearing) > 130f &&
                    angularDiffDeg(curCompass, prevCompass) < 35f
                ) {
                    isMoving = false
                }
            }
        }

        val filteredKmh = if (isMoving) calibratedKmh else 0f

        elapsedMs += dtMs
        if (isMoving) {
            val dopplerReliable = dopplerMps != null &&
                (sample.speedAccuracyMps == null || dopplerMps > sample.speedAccuracyMps * DOPPLER_NOISE_FLOOR_RATIO)
            val maxDopplerStepM = fusedSpeedMps * dtSec * 1.8 + 2.5
            val safeStepM = if (dopplerReliable &&
                stepDistM > maxDopplerStepM &&
                stepDistM <= max(sample.accuracyM, lastAccuracyM) * 2.0
            ) {
                (fusedSpeedMps * dtSec).coerceAtLeast(0.0)
            } else {
                stepDistM
            }

            if (stationaryLocked) {
                val distFromAnchor = haversineMeters(stationaryAnchorLat, stationaryAnchorLon, sample.lat, sample.lon)
                val effectiveAnchorAcc = (sample.accuracyM + stationaryAnchorAccM) / 2.0
                val breakoutRadiusM = if (effectiveAnchorAcc <= 10.0) {
                    max(6.0, effectiveAnchorAcc * 1.1)
                } else {
                    max(14.0, effectiveAnchorAcc * 1.35)
                }

                pendingDistM += safeStepM
                pendingPathM += stepDistM
                pendingMovingMs += dtMs

                val prev = prevValidSpeedKmh
                if (dtMs <= MAX_SPEED_MAX_DT_MS &&
                    (filteredKmh <= pendingMaxSpeedKmh || (prev != null && abs(filteredKmh - prev) <= MAX_STEP_DELTA_KMH))
                ) {
                    pendingMaxSpeedKmh = max(pendingMaxSpeedKmh, filteredKmh)
                }

                val requiredStreak = when {
                    sample.accuracyM <= 8f && calibratedKmh >= 3.0f && dopplerReliable -> 1
                    sample.accuracyM <= 10f -> 2
                    else -> 3
                }
                val straightness = if (pendingPathM > 0.1) distFromAnchor / pendingPathM else 1.0
                if (distFromAnchor >= breakoutRadiusM && straightness >= 0.45) {
                    breakoutStreak++
                } else {
                    breakoutStreak = 0
                    if (pendingPathM > breakoutRadiusM * 2.5 && distFromAnchor < breakoutRadiusM) {
                        clearPendingMovement()
                    }
                }

                val showPendingMotion = sample.accuracyM <= 8f && dopplerReliable
                if (breakoutStreak >= requiredStreak) {
                    stationaryLocked = false
                    distanceM += minOf(pendingDistM, distFromAnchor * 1.25)
                    movingMs += pendingMovingMs
                    maxSpeedKmh = max(maxSpeedKmh, pendingMaxSpeedKmh)
                    resetProgressAnchor(sample.lat, sample.lon, sample.accuracyM, sample.timestampMs)
                    clearPendingMovement()
                    wasMoving = true
                    updateDisplaySpeed(filteredKmh, dtSec, sample.accuracyM, sample.speedAccuracyMps)
                    prevValidSpeedKmh = filteredKmh
                    if (stepDistM >= 1.5 && stepBearing != null) {
                        lastMovingGpsBearingDeg = stepBearing
                        lastMovingCompassDeg = sample.compassHeadingDeg
                    }
                } else if (showPendingMotion) {
                    wasMoving = true
                    updateDisplaySpeed(filteredKmh, dtSec, sample.accuracyM, sample.speedAccuracyMps)
                    if (dtMs <= MAX_SPEED_MAX_DT_MS) {
                        prevValidSpeedKmh = filteredKmh
                    }
                    if (stepDistM >= 1.5 && stepBearing != null) {
                        lastMovingGpsBearingDeg = stepBearing
                        lastMovingCompassDeg = sample.compassHeadingDeg
                    }
                } else {
                    wasMoving = false
                    displaySpeedKmh = 0f
                    prevValidSpeedKmh = 0f
                    lastSpeedDeltaKmh = 0f
                }

                lastSampleMs = sample.timestampMs
                lastPrecisionMs = sample.timestampMs
                if (sample.providerKind == ProviderKind.GPS) {
                    lastGpsPrecisionMs = sample.timestampMs
                }
                lastLat = sample.lat
                lastLon = sample.lon
                lastAccuracyM = sample.accuracyM

                val emitMoving = !stationaryLocked || showPendingMotion
                val emitKmh = if (emitMoving) filteredKmh else 0f
                val point = TrackPoint(
                    timestampMs = sample.timestampMs,
                    lat = sample.lat,
                    lon = sample.lon,
                    speedKmh = emitKmh,
                    isMoving = emitMoving,
                    isCoarse = false
                )
                return acceptedOutput(emitKmh, point)
            } else {
                val progDist = haversineMeters(progressAnchorLat, progressAnchorLon, sample.lat, sample.lon)
                val progThresh = max(10.0, max(sample.accuracyM, progressAnchorAccM) * 1.1)
                val reclaimWindowMs = if (calibratedKmh < 3.0f) {
                    LOW_SPEED_RECLAIM_WINDOW_MS
                } else {
                    STATIONARY_RECLAIM_WINDOW_MS
                }
                if (progDist >= progThresh) {
                    resetProgressAnchor(sample.lat, sample.lon, sample.accuracyM, sample.timestampMs)
                } else if (sample.timestampMs - progressAnchorMs >= reclaimWindowMs) {
                    lockStationaryAt(
                        progressAnchorLat,
                        progressAnchorLon,
                        max(sample.accuracyM, progressAnchorAccM)
                    )
                    wasMoving = false
                    displaySpeedKmh = 0f
                    prevValidSpeedKmh = 0f
                    lastSpeedDeltaKmh = 0f
                    lastLat = stationaryAnchorLat
                    lastLon = stationaryAnchorLon
                    lastAccuracyM = stationaryAnchorAccM
                    lastSampleMs = sample.timestampMs
                    lastPrecisionMs = sample.timestampMs
                    if (sample.providerKind == ProviderKind.GPS) {
                        lastGpsPrecisionMs = sample.timestampMs
                    }
                    val reclaimedPoint = TrackPoint(
                        timestampMs = sample.timestampMs,
                        lat = stationaryAnchorLat,
                        lon = stationaryAnchorLon,
                        speedKmh = 0f,
                        isMoving = false,
                        isCoarse = false
                    )
                    return acceptedOutput(0f, reclaimedPoint)
                }

                wasMoving = true
                distanceM += safeStepM
                movingMs += dtMs
                updateDisplaySpeed(filteredKmh, dtSec, sample.accuracyM, sample.speedAccuracyMps)

                val prev = prevValidSpeedKmh
                if (dtMs <= MAX_SPEED_MAX_DT_MS &&
                    (filteredKmh <= maxSpeedKmh || (prev != null && abs(filteredKmh - prev) <= MAX_STEP_DELTA_KMH))
                ) {
                    maxSpeedKmh = max(maxSpeedKmh, filteredKmh)
                    prevValidSpeedKmh = filteredKmh
                } else if (dtMs > MAX_SPEED_MAX_DT_MS) {
                    prevValidSpeedKmh = filteredKmh
                }

                if (stepDistM >= 1.5 && stepBearing != null) {
                    lastMovingGpsBearingDeg = stepBearing
                    lastMovingCompassDeg = sample.compassHeadingDeg
                }
                lastSampleMs = sample.timestampMs
                lastPrecisionMs = sample.timestampMs
                if (sample.providerKind == ProviderKind.GPS) {
                    lastGpsPrecisionMs = sample.timestampMs
                }
                lastLat = sample.lat
                lastLon = sample.lon
                lastAccuracyM = sample.accuracyM

                val point = TrackPoint(
                    timestampMs = sample.timestampMs,
                    lat = sample.lat,
                    lon = sample.lon,
                    speedKmh = filteredKmh,
                    isMoving = true,
                    isCoarse = false
                )
                return acceptedOutput(filteredKmh, point)
            }
        } else {
            wasMoving = false
            displaySpeedKmh = 0f
            prevValidSpeedKmh = 0f
            lastSpeedDeltaKmh = 0f

            if (!stationaryLocked) {
                lockStationaryAt(sample.lat, sample.lon, sample.accuracyM)
            } else {
                clearPendingMovement()
                if (sample.accuracyM < stationaryAnchorAccM * 0.85f) {
                    stationaryAnchorLat = sample.lat
                    stationaryAnchorLon = sample.lon
                    stationaryAnchorAccM = sample.accuracyM
                }
            }

            lastSampleMs = sample.timestampMs
            lastPrecisionMs = sample.timestampMs
            if (sample.providerKind == ProviderKind.GPS) {
                lastGpsPrecisionMs = sample.timestampMs
            }
            lastLat = stationaryAnchorLat
            lastLon = stationaryAnchorLon
            lastAccuracyM = stationaryAnchorAccM

            val point = TrackPoint(
                timestampMs = sample.timestampMs,
                lat = stationaryAnchorLat,
                lon = stationaryAnchorLon,
                speedKmh = 0f,
                isMoving = false,
                isCoarse = false
            )
            return acceptedOutput(0f, point)
        }
    }

    private fun updateDisplaySpeed(
        filteredKmh: Float,
        dtSec: Double,
        accuracyM: Float,
        speedAccuracyMps: Float?
    ) {
        val deltaKmh = filteredKmh - displaySpeedKmh
        displaySpeedKmh = if (displaySpeedKmh == 0f) {
            filteredKmh
        } else {
            val alpha = computeAdaptiveAlpha(
                dtSec = dtSec,
                accuracyM = accuracyM,
                speedAccuracyMps = speedAccuracyMps,
                deltaKmh = deltaKmh
            )
            alpha * filteredKmh + (1f - alpha) * displaySpeedKmh
        }
        lastSpeedDeltaKmh = deltaKmh
    }

    private fun handleWeakGpsSample(
        sample: SampleInput,
        factor: Float,
        startThresh: Float,
        stopThresh: Float
    ): FilterOutput {
        val waitInitial = if (sample.providerKind == ProviderKind.FUSED) FUSED_INITIAL_WAIT_MS else WEAK_INITIAL_WAIT_MS
        val waitFallback = if (sample.providerKind == ProviderKind.FUSED) FUSED_FALLBACK_WAIT_MS else WEAK_FALLBACK_WAIT_MS
        val allowed = if (lastPrecisionMs == 0L) {
            sample.timestampMs - firstAnchorAttemptMs >= waitInitial
        } else {
            sample.timestampMs - lastPrecisionMs >= waitFallback
        }
        if (!allowed) {
            return rejectedOutput()
        }

        if (needsAnchor) {
            needsAnchor = false
            lastSampleMs = sample.timestampMs
            lastLat = sample.lat
            lastLon = sample.lon
            lastAccuracyM = sample.accuracyM
            lockStationaryAt(sample.lat, sample.lon, sample.accuracyM)
            resetProgressAnchor(sample.lat, sample.lon, sample.accuracyM, sample.timestampMs)
            wasMoving = false
            displaySpeedKmh = 0f
            lastSpeedDeltaKmh = 0f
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

        if (sample.sensorMotion == MotionState.STATIONARY &&
            stepDistM < max(80.0, sample.accuracyM * 2.0)
        ) {
            return rejectedOutput()
        }

        if (stationaryLocked) {
            val anchorDist = haversineMeters(stationaryAnchorLat, stationaryAnchorLon, sample.lat, sample.lon)
            val breakoutRadiusM = max(45.0, max(sample.accuracyM, stationaryAnchorAccM) * 1.5)
            if (anchorDist < breakoutRadiusM) {
                coarseCandidateLat = null
                coarseCandidateLon = null
                coarseCandidateDistM = 0.0
                return rejectedOutput()
            }
        }

        // Ignore stationary weak-fix / fused jitter inside combined accuracy envelope
        val minStepM = max(30.0, max(sample.accuracyM, lastAccuracyM) * 1.35)
        if (stepDistM < minStepM) {
            return rejectedOutput()
        }

        val spatialMps = (stepDistM / dtSec).toFloat()
        val dopplerMps = sample.dopplerSpeedMps?.takeIf { it in 0f..MAX_PLAUSIBLE_MPS }
        val fusedSpeedMps = resolveFusedSpeedMps(
            dopplerMps = dopplerMps,
            spatialMps = spatialMps,
            accuracyM = sample.accuracyM,
            prevAccuracyM = lastAccuracyM,
            stepDistM = stepDistM,
            speedAccuracyMps = sample.speedAccuracyMps,
            dtSec = dtSec,
            factor = factor
        )

        val calibratedKmh = (fusedSpeedMps * 3.6f * factor).coerceIn(0f, 160f)
        val isMoving = if (wasMoving) calibratedKmh >= stopThresh else calibratedKmh >= startThresh
        val filteredKmh = if (isMoving) calibratedKmh else 0f

        if (stationaryLocked) {
            val distFromAnchor = haversineMeters(stationaryAnchorLat, stationaryAnchorLon, sample.lat, sample.lon)
            val breakoutRadiusM = max(45.0, max(sample.accuracyM, stationaryAnchorAccM) * 1.5)
            val massiveJump = distFromAnchor >= max(150.0, max(sample.accuracyM, stationaryAnchorAccM) * 2.5) &&
                calibratedKmh >= 10f

            if (!isMoving || distFromAnchor < breakoutRadiusM) {
                coarseCandidateLat = null
                coarseCandidateLon = null
                coarseCandidateDistM = 0.0
                return rejectedOutput()
            }

            var confirmed = massiveJump
            if (!confirmed) {
                val candLat = coarseCandidateLat
                val candLon = coarseCandidateLon
                if (candLat == null || candLon == null) {
                    coarseCandidateLat = sample.lat
                    coarseCandidateLon = sample.lon
                    coarseCandidateDistM = distFromAnchor
                    return rejectedOutput()
                }
                val stepFromCand = haversineMeters(candLat, candLon, sample.lat, sample.lon)
                val sameSide = stepFromCand <= max(distFromAnchor, coarseCandidateDistM) * 1.25 &&
                    distFromAnchor >= coarseCandidateDistM * 0.9
                if (sameSide) {
                    confirmed = true
                } else {
                    coarseCandidateLat = sample.lat
                    coarseCandidateLon = sample.lon
                    coarseCandidateDistM = distFromAnchor
                    return rejectedOutput()
                }
            }

            stationaryLocked = false
            coarseCandidateLat = null
            coarseCandidateLon = null
            coarseCandidateDistM = 0.0
            elapsedMs += dtMs
            distanceM += distFromAnchor
            movingMs += dtMs
            wasMoving = true
            updateDisplaySpeed(filteredKmh, dtSec, sample.accuracyM, sample.speedAccuracyMps)
            resetProgressAnchor(sample.lat, sample.lon, sample.accuracyM, sample.timestampMs)
            lastSampleMs = sample.timestampMs
            lastLat = sample.lat
            lastLon = sample.lon
            lastAccuracyM = sample.accuracyM

            val point = TrackPoint(
                timestampMs = sample.timestampMs,
                lat = sample.lat,
                lon = sample.lon,
                speedKmh = filteredKmh,
                isMoving = true,
                isCoarse = true
            )
            return acceptedOutput(filteredKmh, point)
        }

        elapsedMs += dtMs
        wasMoving = isMoving
        if (isMoving) {
            distanceM += stepDistM
            movingMs += dtMs
            updateDisplaySpeed(filteredKmh, dtSec, sample.accuracyM, sample.speedAccuracyMps)
            resetProgressAnchor(sample.lat, sample.lon, sample.accuracyM, sample.timestampMs)
        } else {
            displaySpeedKmh = 0f
            lastSpeedDeltaKmh = 0f
            lockStationaryAt(sample.lat, sample.lon, sample.accuracyM)
        }

        // Weak GPS / FUSED never updates maxSpeedKmh
        lastSampleMs = sample.timestampMs
        lastLat = sample.lat
        lastLon = sample.lon
        lastAccuracyM = sample.accuracyM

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
            lastAccuracyM = sample.accuracyM
            lockStationaryAt(sample.lat, sample.lon, sample.accuracyM)
            resetProgressAnchor(sample.lat, sample.lon, sample.accuracyM, sample.timestampMs)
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
        if (sample.sensorMotion == MotionState.STATIONARY &&
            stepDistM < max(80.0, sample.accuracyM * 2.0)
        ) {
            return rejectedOutput()
        }
        if (stationaryLocked) {
            val anchorDist = haversineMeters(stationaryAnchorLat, stationaryAnchorLon, sample.lat, sample.lon)
            val breakoutRadiusM = max(180.0, max(sample.accuracyM, stationaryAnchorAccM) * 1.5)
            if (anchorDist < breakoutRadiusM) {
                networkCandidateLat = null
                networkCandidateLon = null
                networkCandidateDistM = 0.0
                return rejectedOutput()
            }
        }
        val minStepM = max(120.0, max(sample.accuracyM, lastAccuracyM) * 1.25)
        if (stepDistM < minStepM) {
            return rejectedOutput()
        }

        val impliedKmh = ((stepDistM / dtSec) * 3.6 * factor).toFloat().coerceIn(0f, 130f)
        val isMoving = impliedKmh >= max(startThresh, NETWORK_MIN_SPEED_KMH)

        if (stationaryLocked) {
            val distFromAnchor = haversineMeters(stationaryAnchorLat, stationaryAnchorLon, sample.lat, sample.lon)
            val breakoutRadiusM = max(180.0, max(sample.accuracyM, stationaryAnchorAccM) * 1.5)
            if (!isMoving || distFromAnchor < breakoutRadiusM) {
                networkCandidateLat = null
                networkCandidateLon = null
                networkCandidateDistM = 0.0
                return rejectedOutput()
            }

            val candLat = networkCandidateLat
            val candLon = networkCandidateLon
            if (candLat == null || candLon == null) {
                networkCandidateLat = sample.lat
                networkCandidateLon = sample.lon
                networkCandidateDistM = distFromAnchor
                return rejectedOutput()
            }

            val stepFromCand = haversineMeters(candLat, candLon, sample.lat, sample.lon)
            val sameSide = stepFromCand <= max(distFromAnchor, networkCandidateDistM) * 1.25 &&
                distFromAnchor >= networkCandidateDistM * 0.9
            if (!sameSide) {
                networkCandidateLat = sample.lat
                networkCandidateLon = sample.lon
                networkCandidateDistM = distFromAnchor
                return rejectedOutput()
            }

            stationaryLocked = false
            networkCandidateLat = null
            networkCandidateLon = null
            networkCandidateDistM = 0.0
            elapsedMs += dtMs
            distanceM += distFromAnchor
            movingMs += dtMs
            wasMoving = true
            resetProgressAnchor(sample.lat, sample.lon, sample.accuracyM, sample.timestampMs)
            lastSampleMs = sample.timestampMs
            lastLat = sample.lat
            lastLon = sample.lon
            lastAccuracyM = sample.accuracyM

            val point = TrackPoint(
                timestampMs = sample.timestampMs,
                lat = sample.lat,
                lon = sample.lon,
                speedKmh = impliedKmh,
                isMoving = true,
                isCoarse = true
            )
            return acceptedOutput(impliedKmh, point)
        }

        wasMoving = isMoving
        elapsedMs += dtMs
        if (isMoving) {
            distanceM += stepDistM
            movingMs += dtMs
            resetProgressAnchor(sample.lat, sample.lon, sample.accuracyM, sample.timestampMs)
        }

        // Network fallback never updates maxSpeedKmh or spikes displaySpeedKmh
        lastSampleMs = sample.timestampMs
        lastLat = sample.lat
        lastLon = sample.lon
        lastAccuracyM = sample.accuracyM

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
        prevAccuracyM: Float,
        stepDistM: Double,
        speedAccuracyMps: Float?,
        dtSec: Double,
        factor: Float
    ): Float {
        val combinedAccM = max(accuracyM, prevAccuracyM).toDouble()
        val spatialReliable = stepDistM >= max(3.5, combinedAccM * 0.85)

        if (dopplerMps == null) {
            return if (spatialReliable) spatialMps else 0f
        }

        if (speedAccuracyMps != null && dopplerMps <= speedAccuracyMps * DOPPLER_NOISE_FLOOR_RATIO) {
            return if (spatialReliable) minOf(dopplerMps, spatialMps) else 0f
        }

        // Reject single-sample Doppler spike if it disagrees strongly with both prior speed and spatial step
        val prev = prevValidSpeedKmh
        val dopplerCalibratedKmh = dopplerMps * 3.6f * factor
        if (prev != null &&
            abs(dopplerCalibratedKmh - prev) > MAX_STEP_DELTA_KMH &&
            abs(dopplerMps - spatialMps) > DOPPLER_SPATIAL_DISCREPANCY_MPS
        ) {
            return if (spatialReliable || wasMoving) spatialMps else 0f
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
        private const val FUSED_SUPPRESS_AFTER_GPS_MS = 6_000L
        private const val VEHICLE_OVERRIDE_MIN_MPS = 2.2f
        private const val VEHICLE_OVERRIDE_MAX_ACC_M = 15f
        private const val VEHICLE_OVERRIDE_MAX_SPEED_ACC_MPS = 1.5f
        private const val VEHICLE_OVERRIDE_MIN_SPATIAL_MPS = 1.8f
        private const val COMPASS_GUARD_MAX_KMH = 6.5f
        private const val WEAK_INITIAL_WAIT_MS = 5_000L
        private const val WEAK_FALLBACK_WAIT_MS = 8_000L
        private const val FUSED_INITIAL_WAIT_MS = 4_000L
        private const val FUSED_FALLBACK_WAIT_MS = 6_000L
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
        private const val DOPPLER_NOISE_FLOOR_RATIO = 0.85f
        private const val INITIAL_MOVING_UNLOCK_KMH = 5.0f
        private const val LOW_SPEED_RECLAIM_WINDOW_MS = 5_000L
        private const val STATIONARY_RECLAIM_WINDOW_MS = 15_000L
        private const val NETWORK_MIN_SPEED_KMH = 4.0f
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

        fun computeBearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
            val rLat1 = lat1 * PI / 180.0
            val rLat2 = lat2 * PI / 180.0
            val dLon = (lon2 - lon1) * PI / 180.0
            val y = sin(dLon) * cos(rLat2)
            val x = cos(rLat1) * sin(rLat2) - sin(rLat1) * cos(rLat2) * cos(dLon)
            val deg = (atan2(y, x) * 180.0 / PI).toFloat()
            return ((deg % 360f) + 360f) % 360f
        }

        fun angularDiffDeg(a: Float, b: Float): Float {
            val diff = abs(((a - b + 540f) % 360f) - 180f)
            return diff
        }
    }
}
