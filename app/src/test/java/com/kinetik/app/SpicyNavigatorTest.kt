package com.kinetik.app.spicy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpicyNavigatorTest {

    @Test
    fun generatesLeftRightAndArriveInstructions() {
        // North 100m -> East 100m (RIGHT) -> North 100m (LEFT)
        val route = listOf(
            GeoCoord(41.0000, 29.0000),
            GeoCoord(41.0005, 29.0000),
            GeoCoord(41.0010, 29.0000),
            GeoCoord(41.0010, 29.0006),
            GeoCoord(41.0010, 29.0012),
            GeoCoord(41.0015, 29.0012),
            GeoCoord(41.0020, 29.0012)
        )
        val instructions = SpicyNavigator.generateInstructions(route)
        assertTrue(instructions.any { it.maneuver == ManeuverType.TURN_RIGHT })
        assertTrue(instructions.any { it.maneuver == ManeuverType.TURN_LEFT })
        assertEquals(ManeuverType.ARRIVE, instructions.last().maneuver)
    }

    @Test
    fun elapsedRemainingSplitAndVoiceDeduplicationAndArrival() {
        // Straight East-ish 200m line with a RIGHT turn halfway
        val route = listOf(
            GeoCoord(41.0000, 29.0000),
            GeoCoord(41.0005, 29.0000),
            GeoCoord(41.0009, 29.0000), // ~100m North (turn right here)
            GeoCoord(41.0009, 29.0006),
            GeoCoord(41.0009, 29.0012)  // ~100m East
        )
        val tracker = SpicyNavTracker(route, SpicyTravelMode.WALK)

        // Start
        val s0 = tracker.update(41.0000, 29.0000, 1_000L)
        assertEquals(0, s0.progressPct)
        assertFalse(s0.isOffRoute)

        // 45m before turn -> PreTurn
        val s1 = tracker.update(41.0005, 29.0000, 5_000L)
        assertTrue(s1.voiceEvent is SpicyNavigator.VoiceEvent.PreTurn)
        // Duplicate tick should not repeat PreTurn
        val s1Dup = tracker.update(41.00051, 29.0000, 6_000L)
        assertNull(s1Dup.voiceEvent)

        // At the corner -> TurnNow
        val s2 = tracker.update(41.00088, 29.0000, 10_000L)
        assertTrue(s2.voiceEvent is SpicyNavigator.VoiceEvent.TurnNow)
        assertTrue(s2.elapsedPath.size >= 2)
        assertTrue(s2.remainingPath.size >= 2)

        // Off-route (>35m away)
        val sOff = tracker.update(41.0009, 28.9990, 15_000L)
        assertTrue(sOff.isOffRoute)
        assertTrue(sOff.voiceEvent is SpicyNavigator.VoiceEvent.OffRoute)

        // Back on route
        val sBack = tracker.update(41.0009, 29.0006, 20_000L)
        assertFalse(sBack.isOffRoute)
        assertEquals(SpicyNavigator.VoiceEvent.BackOnRoute, sBack.voiceEvent)

        // Finish
        val sEnd = tracker.update(41.0009, 29.0012, 30_000L)
        assertTrue(sEnd.arrived)
        assertEquals(SpicyNavigator.VoiceEvent.Arrived, sEnd.voiceEvent)
    }

    @Test
    fun selfIntersectingRouteDoesNotJumpAheadPrematurely() {
        // Closed square loop returning to start
        val loop = listOf(
            GeoCoord(41.0000, 29.0000),
            GeoCoord(41.0015, 29.0000),
            GeoCoord(41.0015, 29.0020),
            GeoCoord(41.0000, 29.0020),
            GeoCoord(41.0000, 29.0000)
        )
        val tracker = SpicyNavTracker(loop, SpicyTravelMode.WALK)
        val startSnap = tracker.update(41.0000, 29.0000, 1_000L)
        assertTrue("Should stay near start (<15%), was ${startSnap.progressPct}%", startSnap.progressPct < 15)
        assertNotNull(startSnap.remainingPath)
    }

    @Test
    fun pauseTransferEmittedAtStrokeBoundary() {
        val stroke1 = listOf(
            GeoCoord(41.0000, 29.0000),
            GeoCoord(41.0005, 29.0000),
            GeoCoord(41.0010, 29.0000)
        )
        val stroke2 = listOf(
            GeoCoord(41.0000, 29.0010),
            GeoCoord(41.0005, 29.0010),
            GeoCoord(41.0010, 29.0010)
        )
        val plan = SpicyRoutePlan(
            id = 1L,
            name = "II",
            createdAtMs = 1L,
            travelMode = SpicyTravelMode.WALK,
            sourceKind = "text",
            sourceText = "II",
            centerLat = 41.0005,
            centerLon = 29.0005,
            scaleMeters = 300.0,
            rotationDeg = 0f,
            targetPoints = stroke1 + stroke2,
            routePoints = stroke1 + stroke2,
            distanceM = 222.0,
            estimatedDurationSec = 170L,
            similarityPct = 95,
            targetStrokes = listOf(stroke1, stroke2),
            routeStrokes = listOf(stroke1, stroke2),
            connectMode = SpicyConnectMode.PAUSE_JUMP
        )
        val tracker = SpicyNavTracker.fromPlan(plan)
        assertTrue(tracker.instructions.any { it.maneuver == ManeuverType.PAUSE_TRANSFER })

        val start = tracker.update(41.0000, 29.0000, 1_000L)
        assertFalse(start.arrived)
        val endStroke1 = tracker.update(41.00095, 29.0000, 8_000L)
        assertTrue(
            "Expected PauseTransfer voice event, got ${endStroke1.voiceEvent}",
            endStroke1.voiceEvent is SpicyNavigator.VoiceEvent.PauseTransfer
        )
        val ev = endStroke1.voiceEvent as SpicyNavigator.VoiceEvent.PauseTransfer
        assertEquals(1, ev.completedStroke)
        assertEquals(2, ev.totalStrokes)
    }
}
