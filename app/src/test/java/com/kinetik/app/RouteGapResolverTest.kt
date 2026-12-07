package com.kinetik.app.tracking

import com.kinetik.app.data.TrackPoint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteGapResolverTest {

    @Test
    fun detectGapSpansIdentifiesLongOutageAndCoarseBreadcrumbs() {
        val t0 = 1_000_000L
        val points = listOf(
            TrackPoint(t0, 41.0000, 29.0000, 50f, isMoving = true, isCoarse = false),
            TrackPoint(t0 + 1000L, 41.0002, 29.0000, 50f, isMoving = true, isCoarse = false),
            // Gap with 2 coarse network breadcrumbs across ~2.2 km
            TrackPoint(t0 + 30_000L, 41.0080, 29.0030, 55f, isMoving = true, isCoarse = true),
            TrackPoint(t0 + 60_000L, 41.0150, 29.0060, 55f, isMoving = true, isCoarse = true),
            TrackPoint(t0 + 90_000L, 41.0200, 29.0080, 60f, isMoving = true, isCoarse = false),
            TrackPoint(t0 + 91_000L, 41.0202, 29.0080, 60f, isMoving = true, isCoarse = false)
        )

        val spans = RouteGapResolver.detectGapSpans(points)
        assertEquals(1, spans.size)
        assertEquals(1, spans[0].startIndex)
        assertEquals(4, spans[0].endIndex)
        assertEquals(listOf(2, 3), spans[0].hintIndices)
    }

    @Test
    fun parseOsrmCoordinatesHandlesRouteAndMatchJson() {
        val routeJson = """
            {
              "code": "Ok",
              "routes": [{
                "geometry": {
                  "coordinates": [[29.0000, 41.0000], [29.0040, 41.0100], [29.0080, 41.0200]]
                }
              }]
            }
        """.trimIndent()
        val parsedRoute = RouteGapResolver.parseOsrmCoordinates(routeJson, "routes")
        assertEquals(3, parsedRoute.size)
        assertEquals(41.0100, parsedRoute[1].first, 0.0001)
        assertEquals(29.0040, parsedRoute[1].second, 0.0001)

        val splitMatchJson = """
            {
              "code": "Ok",
              "matchings": [
                {"geometry": {"coordinates": [[29.0, 41.0], [29.002, 41.005]]}},
                {"geometry": {"coordinates": [[29.006, 41.015], [29.008, 41.020]]}}
              ]
            }
        """.trimIndent()
        assertTrue(RouteGapResolver.parseOsrmCoordinates(splitMatchJson, "matchings").isEmpty())
    }

    @Test
    fun buildReconstructedSegmentAndApplyClearsRemainingGaps() {
        val t0 = 1_000_000L
        val pStart = TrackPoint(t0, 41.0000, 29.0000, 50f, isMoving = true)
        val pAnchor1 = TrackPoint(t0 + 1000L, 41.0002, 29.0000, 50f, isMoving = true)
        val pAnchor2 = TrackPoint(t0 + 61_000L, 41.0100, 29.0020, 55f, isMoving = true)
        val pEnd = TrackPoint(t0 + 62_000L, 41.0102, 29.0020, 55f, isMoving = true)
        val raw = listOf(pStart, pAnchor1, pAnchor2, pEnd)

        val spans = RouteGapResolver.detectGapSpans(raw)
        assertEquals(1, spans.size)

        val road = listOf(
            41.0002 to 29.0000,
            41.0035 to 29.0007,
            41.0068 to 29.0014,
            41.0100 to 29.0020
        )
        val interior = RouteGapResolver.buildReconstructedSegment(pAnchor1, pAnchor2, road)
        assertEquals(2, interior.size)
        assertTrue(interior.all { it.isReconstructed && !it.isCoarse && it.isMoving })
        assertTrue(interior[0].timestampMs > pAnchor1.timestampMs)
        assertTrue(interior[1].timestampMs > interior[0].timestampMs)
        assertTrue(interior[1].timestampMs < pAnchor2.timestampMs)

        val replaced = RouteGapResolver.applyGapReplacements(raw, mapOf(spans[0] to interior))
        assertEquals(6, replaced.size)
        assertFalse(RouteGapResolver.detectGapSpans(replaced).isNotEmpty())
    }
}
