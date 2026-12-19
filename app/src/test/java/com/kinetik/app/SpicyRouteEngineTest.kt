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
}
