package com.kinetik.app.spicy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SpicyRouteEngineTest {

    @Test
    fun overpassParserFiltersPrivateMotorwayAndAppliesModeWeights() {
        val json = """
            {
              "elements": [
                {"type":"node","id":1,"lat":41.000,"lon":29.000},
                {"type":"node","id":2,"lat":41.001,"lon":29.000},
                {"type":"node","id":3,"lat":41.002,"lon":29.000},
                {"type":"node","id":4,"lat":41.003,"lon":29.000},
                {"type":"way","id":10,"nodes":[1,2],"tags":{"highway":"footway"}},
                {"type":"way","id":11,"nodes":[2,3],"tags":{"highway":"motorway"}},
                {"type":"way","id":12,"nodes":[3,4],"tags":{"highway":"residential","access":"private"}},
                {"type":"way","id":13,"nodes":[1,4],"tags":{"highway":"residential","oneway":"yes"}}
              ]
            }
        """.trimIndent()

        val walkGraph = OverpassGraphClient.parseOverpassJson(json, SpicyTravelMode.WALK)
        assertTrue(walkGraph.adj[1]?.any { it.to == 2L } == true)
        assertTrue(walkGraph.adj[2]?.none { it.to == 3L } == true)
        assertNull(walkGraph.adj[3])
        val walkRev = walkGraph.adj[4]?.firstOrNull { it.to == 1L }
        assertNotNull(walkRev)
        assertEquals(1.0, walkRev!!.modeMultiplier, 0.01)

        val bikeGraph = OverpassGraphClient.parseOverpassJson(json, SpicyTravelMode.BIKE)
        val bikeFwd = bikeGraph.adj[1]?.firstOrNull { it.to == 4L }
        val bikeRev = bikeGraph.adj[4]?.firstOrNull { it.to == 1L }
        assertNotNull(bikeFwd)
        assertNotNull(bikeRev)
        assertTrue("Reverse oneway for bike should be penalized", bikeRev!!.modeMultiplier > bikeFwd!!.modeMultiplier * 2.0)

        assertNull(OverpassGraphClient.edgeMultiplier("steps", emptyMap(), SpicyTravelMode.BIKE))
        assertNotNull(OverpassGraphClient.edgeMultiplier("steps", emptyMap(), SpicyTravelMode.WALK))
    }

    @Test
    fun snapShapeToSyntheticStreetGridFindsHighSimilarityPath() {
        // Build a 4x4 grid with ~100m spacing
        val nodes = HashMap<Long, GraphNode>()
        val adj = HashMap<Long, MutableList<GraphEdge>>()
        val stepLat = 0.0009 // ~100m
        val stepLon = 0.0012 // ~100m at 41 deg

        fun idOf(r: Int, c: Int): Long = (r * 10 + c + 1).toLong()
        for (r in 0..3) {
            for (c in 0..3) {
                val id = idOf(r, c)
                nodes[id] = GraphNode(id, 41.0 + r * stepLat, 29.0 + c * stepLon)
            }
        }
        fun connect(a: Long, b: Long) {
            val na = nodes[a]!!
            val nb = nodes[b]!!
            val d = com.kinetik.app.tracking.SpeedFilter.haversineMeters(na.lat, na.lon, nb.lat, nb.lon)
            adj.getOrPut(a) { ArrayList() }.add(GraphEdge(b, d, 1.0, a * 100 + b))
            adj.getOrPut(b) { ArrayList() }.add(GraphEdge(a, d, 1.0, a * 100 + b))
        }
        for (r in 0..3) {
            for (c in 0..3) {
                if (c < 3) connect(idOf(r, c), idOf(r, c + 1))
                if (r < 3) connect(idOf(r, c), idOf(r + 1, c))
            }
        }
        // Add an isolated disconnected node pair
        nodes[99] = GraphNode(99, 41.01, 29.01)
        nodes[100] = GraphNode(100, 41.011, 29.01)
        connect(99, 100)

        val graph = RoadGraph(nodes, adj)
        val main = SpicyRouteEngine.extractLargestComponent(graph)
        assertEquals(16, main.nodes.size)

        // L-shaped target along outer corner of grid
        val target = listOf(
            GeoCoord(41.0, 29.0),
            GeoCoord(41.0 + 3 * stepLat, 29.0),
            GeoCoord(41.0 + 3 * stepLat, 29.0 + 3 * stepLon)
        )
        val walkSnap = SpicyRouteEngine.snapShapeToGraph(graph, target, SpicyTravelMode.WALK)
        val bikeSnap = SpicyRouteEngine.snapShapeToGraph(graph, target, SpicyTravelMode.BIKE)
        assertNotNull(walkSnap)
        assertNotNull(bikeSnap)
        assertTrue("Expected high similarity >= 80%, got ${walkSnap!!.similarityPct}", walkSnap.similarityPct >= 80)
        assertTrue("Bike ETA should be faster than Walk ETA", bikeSnap!!.estimatedDurationSec < walkSnap.estimatedDurationSec)
    }

    @Test
    fun subdivideLongEdgesSplitsAndPreservesOnewayBikeMultipliers() {
        val nodes = mapOf(
            1L to GraphNode(1L, 41.0000, 29.0000),
            2L to GraphNode(2L, 41.0016, 29.0000) // ~178m
        )
        val len = com.kinetik.app.tracking.SpeedFilter.haversineMeters(41.0000, 29.0000, 41.0016, 29.0000)
        val adj = mapOf(
            1L to listOf(GraphEdge(2L, len, 1.0, 77L)),
            2L to listOf(GraphEdge(1L, len, 2.8, 77L))
        )
        val sub = OverpassGraphClient.subdivideLongEdges(RoadGraph(nodes, adj), maxEdgeLenM = 35.0)
        assertTrue("Expected synthetic intermediate nodes, got ${sub.nodes.size}", sub.nodes.size >= 5)
        // Forward hop multiplier == 1.0
        assertEquals(1.0, sub.adj[1L]!!.first().modeMultiplier, 0.01)
        // Reverse hop multiplier == 2.8
        assertEquals(2.8, sub.adj[2L]!!.first().modeMultiplier, 0.01)
        // Verify shared intermediate chain connects end-to-end
        var cur = 1L
        var hops = 0
        var prev = -99999L
        while (cur != 2L && hops < 20) {
            val next = sub.adj[cur]!!.first { it.to != prev }.to
            prev = cur
            cur = next
            hops++
        }
        assertEquals(2L, cur)
        assertTrue("Expected >= 4 hops, got $hops", hops >= 4)
    }

    @Test
    fun viterbiStaysOnCloserParallelStreetWithoutPingPonging() {
        val nodes = HashMap<Long, GraphNode>()
        val adj = HashMap<Long, MutableList<GraphEdge>>()
        val stepLat = 0.0009 // ~100m N-S blocks
        val sepLon = 0.00083 // ~70m E-W spacing at 41 deg

        fun idOf(r: Int, c: Int): Long = (r * 10 + c + 1).toLong()
        for (r in 0..5) {
            for (c in 0..1) {
                val id = idOf(r, c)
                nodes[id] = GraphNode(id, 41.0 + r * stepLat, 29.0 + c * sepLon)
            }
        }
        fun connect(a: Long, b: Long) {
            val na = nodes[a]!!
            val nb = nodes[b]!!
            val d = com.kinetik.app.tracking.SpeedFilter.haversineMeters(na.lat, na.lon, nb.lat, nb.lon)
            adj.getOrPut(a) { ArrayList() }.add(GraphEdge(b, d, 1.0, a * 100 + b))
            adj.getOrPut(b) { ArrayList() }.add(GraphEdge(a, d, 1.0, a * 100 + b))
        }
        for (r in 0..5) {
            connect(idOf(r, 0), idOf(r, 1))
            if (r < 5) {
                connect(idOf(r, 0), idOf(r + 1, 0))
                connect(idOf(r, 1), idOf(r + 1, 1))
            }
        }

        val graph = RoadGraph(nodes, adj)
        // Target runs N-S slightly closer to street A (c=0, 25m east of street A, 45m west of street B)
        val target = listOf(
            GeoCoord(41.0000, 29.0 + sepLon * 0.35),
            GeoCoord(41.0 + 5 * stepLat, 29.0 + sepLon * 0.35)
        )
        val snap = SpicyRouteEngine.snapShapeToGraph(graph, target, SpicyTravelMode.WALK)
        assertNotNull(snap)
        val streetALon = 29.0
        val maxLonDrift = snap!!.routePoints.maxOf { kotlin.math.abs(it.lon - streetALon) }
        assertTrue("Expected route to stay cleanly on street A without jumping to B, maxLonDrift=$maxLonDrift", maxLonDrift < 1e-5)
    }

    @Test
    fun multiStrokePauseJumpVsContinuousModes() {
        val nodes = HashMap<Long, GraphNode>()
        val adj = HashMap<Long, MutableList<GraphEdge>>()
        val stepLat = 0.0009
        val stepLon = 0.0012
        fun idOf(r: Int, c: Int): Long = (r * 10 + c + 1).toLong()
        for (r in 0..3) {
            for (c in 0..3) {
                val id = idOf(r, c)
                nodes[id] = GraphNode(id, 41.0 + r * stepLat, 29.0 + c * stepLon)
            }
        }
        fun connect(a: Long, b: Long) {
            val na = nodes[a]!!
            val nb = nodes[b]!!
            val d = com.kinetik.app.tracking.SpeedFilter.haversineMeters(na.lat, na.lon, nb.lat, nb.lon)
            adj.getOrPut(a) { ArrayList() }.add(GraphEdge(b, d, 1.0, a * 100 + b))
            adj.getOrPut(b) { ArrayList() }.add(GraphEdge(a, d, 1.0, a * 100 + b))
        }
        for (r in 0..3) {
            for (c in 0..3) {
                if (c < 3) connect(idOf(r, c), idOf(r, c + 1))
                if (r < 3) connect(idOf(r, c), idOf(r + 1, c))
            }
        }
        val graph = RoadGraph(nodes, adj)

        val barLeft = listOf(GeoCoord(41.0, 29.0), GeoCoord(41.0 + 3 * stepLat, 29.0))
        val barRight = listOf(GeoCoord(41.0, 29.0 + 3 * stepLon), GeoCoord(41.0 + 3 * stepLat, 29.0 + 3 * stepLon))

        val pauseRes = SpicyRouteEngine.snapStrokesToGraph(
            graph, listOf(barLeft, barRight), SpicyTravelMode.WALK, SpicyConnectMode.PAUSE_JUMP
        )
        assertNotNull(pauseRes)
        assertEquals(2, pauseRes!!.routeStrokes.size)
        assertEquals(SpicyConnectMode.PAUSE_JUMP, pauseRes.connectMode)
        assertTrue("Expected high similarity for PAUSE_JUMP bars, got ${pauseRes.similarityPct}", pauseRes.similarityPct >= 85)

        val contRes = SpicyRouteEngine.snapStrokesToGraph(
            graph, listOf(barLeft, barRight), SpicyTravelMode.WALK, SpicyConnectMode.CONTINUOUS
        )
        assertNotNull(contRes)
        assertEquals(1, contRes!!.routeStrokes.size)
        assertEquals(SpicyConnectMode.CONTINUOUS, contRes.connectMode)
        assertTrue("CONTINUOUS distance should exceed PAUSE_JUMP drawing distance", contRes.distanceM > pauseRes.distanceM + 200.0)
    }

    @Test
    fun pruneBacktrackSpikesRemovesDeadEndLollipop() {
        val nodes = mapOf(
            1L to GraphNode(1L, 41.0000, 29.0000),
            2L to GraphNode(2L, 41.0005, 29.0000),
            3L to GraphNode(3L, 41.0005, 29.00025), // ~21m dead-end spur
            4L to GraphNode(4L, 41.0005, 29.00038), // ~32m out (64m round-trip)
            5L to GraphNode(5L, 41.0010, 29.0000)
        )
        val graph = RoadGraph(nodes, emptyMap())
        val raw = listOf(1L, 2L, 3L, 4L, 3L, 2L, 5L)
        val pruned = SpicyRouteEngine.pruneBacktrackSpikes(graph, raw, maxLoopM = 75.0)
        assertEquals(listOf(1L, 2L, 5L), pruned)
    }

    @Test
    fun autoFitImprovesMisalignedAndRotatedShapeOnGrid() {
        val nodes = HashMap<Long, GraphNode>()
        val adj = HashMap<Long, MutableList<GraphEdge>>()
        val stepLat = 0.0009 // ~100m
        val stepLon = 0.0012 // ~100m at 41 deg
        fun idOf(r: Int, c: Int): Long = (r * 10 + c + 1).toLong()
        for (r in 0..5) {
            for (c in 0..5) {
                val id = idOf(r, c)
                nodes[id] = GraphNode(id, 41.0 + r * stepLat, 29.0 + c * stepLon)
            }
        }
        fun connect(a: Long, b: Long) {
            val na = nodes[a]!!
            val nb = nodes[b]!!
            val d = com.kinetik.app.tracking.SpeedFilter.haversineMeters(na.lat, na.lon, nb.lat, nb.lon)
            adj.getOrPut(a) { ArrayList() }.add(GraphEdge(b, d, 1.0, a * 100 + b))
            adj.getOrPut(b) { ArrayList() }.add(GraphEdge(a, d, 1.0, a * 100 + b))
        }
        for (r in 0..5) {
            for (c in 0..5) {
                if (c < 5) connect(idOf(r, c), idOf(r, c + 1))
                if (r < 5) connect(idOf(r, c), idOf(r + 1, c))
            }
        }
        val graph = RoadGraph(nodes, adj)
        // Square outline in normalized coordinates
        val square = listOf(
            listOf(
                NormPoint(0.1f, 0.1f),
                NormPoint(0.9f, 0.1f),
                NormPoint(0.9f, 0.9f),
                NormPoint(0.1f, 0.9f),
                NormPoint(0.1f, 0.1f)
            )
        )
        val centerLat = 41.0 + 2.5 * stepLat
        val centerLon = 29.0 + 2.5 * stepLon
        // Intentionally rotate by 25 deg and shift ~55m off grid center
        val misLat = centerLat + 0.00045
        val misLon = centerLon + 0.00045
        val baseTargets = SpicyGeometry.projectSeparateStrokesToGeo(square, misLat, misLon, 360.0, 25f)
        val baseSnap = SpicyRouteEngine.snapStrokesToGraph(graph, baseTargets, SpicyTravelMode.WALK, SpicyConnectMode.CONTINUOUS)
        val fitted = SpicyRouteEngine.findBestPoseAndSnap(
            graph, square, misLat, misLon, 360.0, 25f, SpicyTravelMode.WALK, SpicyConnectMode.CONTINUOUS
        )
        assertNotNull(fitted)
        val (fitSnap, bestPose, _) = fitted!!
        val baseSim = baseSnap?.similarityPct ?: 0
        assertTrue(
            "Expected Auto-Fit similarity (${fitSnap.similarityPct}%) >= baseline+10 ($baseSim%+10) and >= 70%",
            fitSnap.similarityPct >= baseSim + 10 && fitSnap.similarityPct >= 70
        )
        assertTrue(
            "Expected Auto-Fit to align rotated square near 0 deg grid, got ${bestPose.rotationDeg} deg",
            kotlin.math.abs(bestPose.rotationDeg) <= 10f
        )
    }
}
