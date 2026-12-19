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

    @Test
    fun sampleCornerPreservingRetainsSharpCornerVertex() {
        val corner = GeoCoord(41.0015, 29.0000)
        val path = listOf(
            GeoCoord(41.0000, 29.0000),
            GeoCoord(41.0007, 29.0000),
            corner,
            GeoCoord(41.0015, 29.0010),
            GeoCoord(41.0015, 29.0020)
        )
        val samples = SpicyGeometry.sampleCornerPreserving(path, baseStepM = 120.0, cornerAngleDeg = 28.0)
        assertTrue("Expected corner vertex to be preserved", samples.any {
            it.isCorner && abs(it.coord.lat - corner.lat) < 1e-6 && abs(it.coord.lon - corner.lon) < 1e-6
        })
        assertTrue("Start and end should be corners", samples.first().isCorner && samples.last().isCorner)
    }

    @Test
    fun discreteFrechetZeroForIdenticalAndPositiveForDivergent() {
        val a = listOf(
            GeoCoord(41.000, 29.000),
            GeoCoord(41.001, 29.000),
            GeoCoord(41.002, 29.000)
        )
        assertEquals(0.0, SpicyGeometry.discreteFrechetMeters(a, a), 1e-6)
        val reversed = a.reversed()
        assertTrue(SpicyGeometry.discreteFrechetMeters(a, reversed) > 100.0)
    }

    @Test
    fun recommendedMinScaleIncreasesWithComplexity() {
        val simple = listOf(listOf(NormPoint(0.2f, 0.2f), NormPoint(0.8f, 0.2f)))
        val complex = SingleStrokeFont.textToStrokes("SELAM")
        val simpleMin = SpicyGeometry.recommendedMinScaleMeters(simple)
        val complexMin = SpicyGeometry.recommendedMinScaleMeters(complex)
        assertTrue("Expected complex text min scale ($complexMin) > simple line ($simpleMin)", complexMin > simpleMin)
    }

    @Test
    fun orderStrokesGreedyMinimizesTransferWithoutMerging() {
        val s1 = listOf(GeoCoord(41.000, 29.000), GeoCoord(41.001, 29.000))
        val sFar = listOf(GeoCoord(41.000, 29.010), GeoCoord(41.001, 29.010))
        val sNearReversed = listOf(GeoCoord(41.001, 29.003), GeoCoord(41.001, 29.001))
        val ordered = SpicyGeometry.orderStrokesGreedy(listOf(s1, sFar, sNearReversed))
        assertEquals(3, ordered.size)
        // Second stroke should be sNearReversed flipped so it starts at (41.001, 29.001)
        assertEquals(29.001, ordered[1].first().lon, 1e-6)
        assertEquals(29.003, ordered[1].last().lon, 1e-6)
    }
}
