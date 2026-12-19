package com.kinetik.app.spicy

import com.kinetik.app.tracking.SpeedFilter
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

object SpicyNavigator {

    sealed class VoiceEvent {
        data class PreTurn(val maneuver: ManeuverType, val distM: Int) : VoiceEvent()
        data class TurnNow(val maneuver: ManeuverType) : VoiceEvent()
        data class OffRoute(val distM: Int) : VoiceEvent()
        data object BackOnRoute : VoiceEvent()
        data class PauseTransfer(val completedStroke: Int, val totalStrokes: Int) : VoiceEvent()
        data object Arrived : VoiceEvent()
    }

    data class NavSnapshot(
        val elapsedDistM: Double,
        val remainingDistM: Double,
        val totalDistM: Double,
        val progressPct: Int,
        val elapsedPath: List<GeoCoord>,
        val remainingPath: List<GeoCoord>,
        val isOffRoute: Boolean,
        val offRouteDistM: Double,
        val nextInstruction: NavInstruction?,
        val distToNextTurnM: Double,
        val arrived: Boolean,
        val voiceEvent: VoiceEvent?
    )

    fun computeCumulativeDistances(routePoints: List<GeoCoord>): DoubleArray {
        val cum = DoubleArray(routePoints.size)
        for (i in 1 until routePoints.size) {
            cum[i] = cum[i - 1] + SpeedFilter.haversineMeters(
                routePoints[i - 1].lat, routePoints[i - 1].lon,
                routePoints[i].lat, routePoints[i].lon
            )
        }
        return cum
    }

    fun generateInstructions(
        routePoints: List<GeoCoord>,
        strokeBreakIndices: Set<Int> = emptySet()
    ): List<NavInstruction> {
        if (routePoints.size < 2) return emptyList()
        val cum = computeCumulativeDistances(routePoints)
        val out = ArrayList<NavInstruction>()

        for (i in 1 until routePoints.size - 1) {
            val cur = routePoints[i]
            if (i in strokeBreakIndices) {
                out.add(NavInstruction(i, ManeuverType.PAUSE_TRANSFER, 0.0, cum[i], cur.lat, cur.lon))
                continue
            }
            if ((i - 1) in strokeBreakIndices || (i + 1) in strokeBreakIndices) {
                continue
            }
            val prevAnchor = findPointAtOffset(routePoints, cum, i, -15.0)
            val nextAnchor = findPointAtOffset(routePoints, cum, i, +15.0)
            if (SpeedFilter.haversineMeters(prevAnchor.lat, prevAnchor.lon, cur.lat, cur.lon) < 4.0 ||
                SpeedFilter.haversineMeters(cur.lat, cur.lon, nextAnchor.lat, nextAnchor.lon) < 4.0
            ) {
                continue
            }
            val b1 = SpicyGeometry.bearingDeg(prevAnchor, cur)
            val b2 = SpicyGeometry.bearingDeg(cur, nextAnchor)
            val turn = SpicyGeometry.signedTurnAngleDeg(b1, b2)
            val maneuver = classifyTurn(turn) ?: continue

            val prev = out.lastOrNull()
            if (prev != null && prev.maneuver != ManeuverType.PAUSE_TRANSFER && (cum[i] - prev.distFromStartM) < 18.0) {
                // Keep the sharper turn inside a short intersection cluster
                if (abs(turn) > abs(prev.turnAngleDeg)) {
                    out[out.size - 1] = NavInstruction(i, maneuver, turn, cum[i], cur.lat, cur.lon)
                }
            } else {
                out.add(NavInstruction(i, maneuver, turn, cum[i], cur.lat, cur.lon))
            }
        }

        val last = routePoints.last()
        out.add(
            NavInstruction(
                routePointIndex = routePoints.size - 1,
                maneuver = ManeuverType.ARRIVE,
                turnAngleDeg = 0.0,
                distFromStartM = cum.last(),
                lat = last.lat,
                lon = last.lon
            )
        )
        return out
    }

    private fun classifyTurn(signedAngleDeg: Double): ManeuverType? {
        val absAngle = abs(signedAngleDeg)
        return when {
            absAngle < 28.0 -> null
            absAngle >= 145.0 -> ManeuverType.U_TURN
            signedAngleDeg < 0.0 -> when {
                absAngle < 55.0 -> ManeuverType.SLIGHT_LEFT
                absAngle < 120.0 -> ManeuverType.TURN_LEFT
                else -> ManeuverType.SHARP_LEFT
            }
            else -> when {
                absAngle < 55.0 -> ManeuverType.SLIGHT_RIGHT
                absAngle < 120.0 -> ManeuverType.TURN_RIGHT
                else -> ManeuverType.SHARP_RIGHT
            }
        }
    }

    private fun findPointAtOffset(
        pts: List<GeoCoord>,
        cum: DoubleArray,
        fromIdx: Int,
        deltaM: Double
    ): GeoCoord {
        val target = (cum[fromIdx] + deltaM).coerceIn(0.0, cum.last())
        if (deltaM < 0) {
            var j = fromIdx
            while (j > 0 && cum[j] > target) j--
            return pts[j]
        } else {
            var j = fromIdx
            while (j < pts.size - 1 && cum[j] < target) j++
            return pts[j]
        }
    }
}

class SpicyNavTracker(
    val routePoints: List<GeoCoord>,
    val mode: SpicyTravelMode,
    val strokeBreakIndices: Set<Int> = emptySet()
) {
    private val cumDistM = SpicyNavigator.computeCumulativeDistances(routePoints)
    val totalDistM: Double = cumDistM.lastOrNull() ?: 0.0
    val instructions: List<NavInstruction> = SpicyNavigator.generateInstructions(routePoints, strokeBreakIndices)
    private val orderedBreakIndices: List<Int> = strokeBreakIndices.sorted()
    private val totalStrokes: Int = orderedBreakIndices.size + 1

    companion object {
        fun fromPlan(plan: SpicyRoutePlan): SpicyNavTracker {
            val strokes = plan.routeStrokes.filter { it.size >= 2 }
            if (strokes.size <= 1) {
                return SpicyNavTracker(plan.routePoints, plan.travelMode, emptySet())
            }
            val breaks = HashSet<Int>(strokes.size - 1)
            val flattened = ArrayList<GeoCoord>(strokes.sumOf { it.size })
            for (s in strokes.indices) {
                flattened.addAll(strokes[s])
                if (s < strokes.lastIndex) {
                    breaks.add(flattened.lastIndex)
                }
            }
            return SpicyNavTracker(flattened, plan.travelMode, breaks)
        }
    }

    private val offRouteThresholdM = if (mode == SpicyTravelMode.BIKE) 45.0 else 35.0
    private val preTurnDistM = if (mode == SpicyTravelMode.BIKE) 90.0 else 55.0
    private val turnNowDistM = if (mode == SpicyTravelMode.BIKE) 28.0 else 16.0
    private val offRouteCooldownMs = 25_000L

    private var matchedSegIdx = 0
    private var matchedSegT = 0.0
    private var consecutiveOffRoute = 0
    private var currentlyOffRoute = false
    private var lastOffRouteVoiceMs = -1L
    private var arrived = false

    private val preTurnAnnounced = HashSet<Int>()
    private val turnNowAnnounced = HashSet<Int>()

    fun reset() {
        matchedSegIdx = 0
        matchedSegT = 0.0
        consecutiveOffRoute = 0
        currentlyOffRoute = false
        lastOffRouteVoiceMs = -1L
        arrived = false
        preTurnAnnounced.clear()
        turnNowAnnounced.clear()
    }

    fun update(lat: Double, lon: Double, nowMs: Long): SpicyNavigator.NavSnapshot {
        if (routePoints.size < 2) {
            return SpicyNavigator.NavSnapshot(
                elapsedDistM = 0.0,
                remainingDistM = 0.0,
                totalDistM = 0.0,
                progressPct = 0,
                elapsedPath = emptyList(),
                remainingPath = routePoints,
                isOffRoute = false,
                offRouteDistM = 0.0,
                nextInstruction = null,
                distToNextTurnM = 0.0,
                arrived = true,
                voiceEvent = null
            )
        }

        val user = GeoCoord(lat, lon)
        val segCount = routePoints.size - 1
        val startSeg = max(0, matchedSegIdx - 2)
        val baseDist = cumDistM[matchedSegIdx]
        val allowWideSearch = consecutiveOffRoute > 3

        var bestSeg = matchedSegIdx
        var bestT = matchedSegT
        var bestDist = Double.POSITIVE_INFINITY

        for (i in startSeg until segCount) {
            if (!allowWideSearch && (cumDistM[i] - baseDist) > 220.0 && i > matchedSegIdx + 3) {
                break
            }
            val (t, d) = SpicyGeometry.projectPointOntoSegment(user, routePoints[i], routePoints[i + 1])
            if (d < bestDist) {
                bestDist = d
                bestSeg = i
                bestT = t
            }
        }

        // Prevent minor backward jitter when already well along the segment
        val candidateElapsed = cumDistM[bestSeg] + bestT * (cumDistM[bestSeg + 1] - cumDistM[bestSeg])
        val currentElapsed = cumDistM[matchedSegIdx] + matchedSegT * (cumDistM[matchedSegIdx + 1] - cumDistM[matchedSegIdx])
        val shouldAdvance = bestDist <= offRouteThresholdM * 1.4 || candidateElapsed >= currentElapsed - 15.0
        if (shouldAdvance && (bestSeg > matchedSegIdx || (bestSeg == matchedSegIdx && bestT >= matchedSegT) || bestDist < offRouteThresholdM)) {
            if (candidateElapsed >= currentElapsed - 12.0) {
                matchedSegIdx = bestSeg
                matchedSegT = bestT
            }
        }

        val segA = routePoints[matchedSegIdx]
        val segB = routePoints[matchedSegIdx + 1]
        val projPoint = GeoCoord(
            lat = segA.lat + (segB.lat - segA.lat) * matchedSegT,
            lon = segA.lon + (segB.lon - segA.lon) * matchedSegT
        )
        val elapsedDistM = (cumDistM[matchedSegIdx] + matchedSegT * (cumDistM[matchedSegIdx + 1] - cumDistM[matchedSegIdx]))
            .coerceIn(0.0, totalDistM)
        val remainingDistM = (totalDistM - elapsedDistM).coerceAtLeast(0.0)
        val progressPct = if (totalDistM > 0.0) ((elapsedDistM / totalDistM) * 100.0).roundToInt().coerceIn(0, 100) else 0

        val elapsedPath = ArrayList<GeoCoord>(matchedSegIdx + 2)
        for (i in 0..matchedSegIdx) elapsedPath.add(routePoints[i])
        elapsedPath.add(projPoint)

        val remainingPath = ArrayList<GeoCoord>(routePoints.size - matchedSegIdx + 1)
        remainingPath.add(projPoint)
        for (i in (matchedSegIdx + 1) until routePoints.size) remainingPath.add(routePoints[i])

        val offRoute = bestDist > offRouteThresholdM
        val wasOffRoute = currentlyOffRoute
        var voiceEvent: SpicyNavigator.VoiceEvent? = null

        if (offRoute) {
            consecutiveOffRoute++
            currentlyOffRoute = true
            if (!arrived && (lastOffRouteVoiceMs < 0L || (nowMs - lastOffRouteVoiceMs) >= offRouteCooldownMs)) {
                lastOffRouteVoiceMs = nowMs
                voiceEvent = SpicyNavigator.VoiceEvent.OffRoute(bestDist.roundToInt())
            }
        } else {
            consecutiveOffRoute = 0
            currentlyOffRoute = false
            if (wasOffRoute && !arrived) {
                voiceEvent = SpicyNavigator.VoiceEvent.BackOnRoute
            }
        }

        // Next upcoming instruction
        val nextInstr = instructions.firstOrNull { it.distFromStartM >= elapsedDistM - 6.0 }
            ?: instructions.lastOrNull()
        val distToNextTurnM = if (nextInstr != null) {
            (nextInstr.distFromStartM - elapsedDistM).coerceAtLeast(0.0)
        } else {
            remainingDistM
        }

        if (!arrived && remainingDistM <= 20.0 && progressPct >= 85) {
            arrived = true
            voiceEvent = SpicyNavigator.VoiceEvent.Arrived
        } else if (!arrived && !offRoute && nextInstr != null && nextInstr.maneuver != ManeuverType.ARRIVE && voiceEvent == null) {
            val idxKey = nextInstr.routePointIndex
            if (nextInstr.maneuver == ManeuverType.PAUSE_TRANSFER) {
                if (distToNextTurnM <= turnNowDistM && turnNowAnnounced.add(idxKey)) {
                    preTurnAnnounced.add(idxKey)
                    val completedNum = (orderedBreakIndices.indexOf(idxKey) + 1).coerceAtLeast(1)
                    voiceEvent = SpicyNavigator.VoiceEvent.PauseTransfer(completedNum, totalStrokes)
                }
            } else if (distToNextTurnM <= turnNowDistM && turnNowAnnounced.add(idxKey)) {
                preTurnAnnounced.add(idxKey)
                voiceEvent = SpicyNavigator.VoiceEvent.TurnNow(nextInstr.maneuver)
            } else if (distToNextTurnM <= preTurnDistM && distToNextTurnM > turnNowDistM && preTurnAnnounced.add(idxKey)) {
                voiceEvent = SpicyNavigator.VoiceEvent.PreTurn(nextInstr.maneuver, distToNextTurnM.roundToInt())
            }
        }

        return SpicyNavigator.NavSnapshot(
            elapsedDistM = elapsedDistM,
            remainingDistM = remainingDistM,
            totalDistM = totalDistM,
            progressPct = progressPct,
            elapsedPath = elapsedPath,
            remainingPath = remainingPath,
            isOffRoute = offRoute,
            offRouteDistM = bestDist,
            nextInstruction = nextInstr,
            distToNextTurnM = distToNextTurnM,
            arrived = arrived,
            voiceEvent = voiceEvent
        )
    }
}
