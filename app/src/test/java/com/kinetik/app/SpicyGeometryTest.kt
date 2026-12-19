package com.kinetik.app.spicy

import com.kinetik.app.tracking.SpeedFilter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class SpicyGeometryTest {

    @Test
    fun rdpSimplifyRemovesCollinearNoise() {
        val pts = listOf(
            NormPoint(0f, 0f),
            NormPoint(0.25f, 0.002f),
            NormPoint(0.5f, -0.001f),
            NormPoint(0.75f, 0.001f),
            NormPoint(1f, 0f)
        )
        val simp = SpicyGeometry.rdpSimplify(pts, epsilon = 0.01f)
        assertEquals(2, simp.size)
        assertEquals(pts.first(), simp.first())
        assertEquals(pts.last(), simp.last())
    }

    @Test
    fun orderAndConnectStrokesReversesWhenEndIsCloser() {
        val s1 = listOf(NormPoint(0f, 0f), NormPoint(0.5f, 0f))
        val s2 = listOf(NormPoint(1f, 0f), NormPoint(0.52f, 0f)) // End is closer to s1 end
        val merged = SpicyGeometry.orderAndConnectStrokes(listOf(s1, s2))
        assertEquals(4, merged.size)
        assertEquals(0.52f, merged[2].x, 0.001f)
        assertEquals(1.0f, merged[3].x, 0.001f)
    }

    @Test
    fun projectToGeoRespectsScaleAndNorthRotation() {
        val centerLat = 41.0
        val centerLon = 29.0
        val scaleM = 1000.0

        val north = SpicyGeometry.normToGeo(NormPoint(0.5f, 0.0f), centerLat, centerLon, scaleM, 0f)
        val south = SpicyGeometry.normToGeo(NormPoint(0.5f, 1.0f), centerLat, centerLon, scaleM, 0f)
        val dist = SpeedFilter.haversineMeters(north.lat, north.lon, south.lat, south.lon)
        assertEquals(1000.0, dist, 5.0)
        assertTrue("y=0 should be North of y=1", north.lat > south.lat)

        val eastRot = SpicyGeometry.normToGeo(NormPoint(0.5f, 0.0f), centerLat, centerLon, scaleM, 90f)
        assertTrue("90 deg rotation moves North point East", eastRot.lon > centerLon)
        assertTrue("90 deg rotation keeps lat near center", abs(eastRot.lat - centerLat) < 0.0001)
    }

    @Test
    fun signedTurnAngleDistinguishesLeftRightAndUturn() {
        assertEquals(90.0, SpicyGeometry.signedTurnAngleDeg(0.0, 90.0), 0.1)
        assertEquals(-90.0, SpicyGeometry.signedTurnAngleDeg(90.0, 0.0), 0.1)
        assertEquals(-10.0, SpicyGeometry.signedTurnAngleDeg(5.0, 355.0), 0.1)
        assertEquals(180.0, SpicyGeometry.signedTurnAngleDeg(0.0, 180.0), 0.1)
    }

    @Test
    fun similarityScoreHighForIdenticalAndLowerForShifted() {
        val line = listOf(
            GeoCoord(41.000, 29.000),
            GeoCoord(41.005, 29.000),
            GeoCoord(41.005, 29.005)
        )
        val identical = SpicyGeometry.computeSimilarityPct(line, line, 600.0)
        assertTrue("Expected >= 95% for identical, got $identical", identical >= 95)

        val shifted = line.map { GeoCoord(it.lat + 0.001, it.lon + 0.001) }
        val lower = SpicyGeometry.computeSimilarityPct(line, shifted, 600.0)
        assertTrue("Expected shifted < identical ($lower vs $identical)", lower < identical)
    }
}
