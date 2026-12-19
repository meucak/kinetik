package com.kinetik.app.spicy

import com.kinetik.app.tracking.SpeedFilter
import java.util.ArrayDeque
import java.util.PriorityQueue
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToLong

object SpicyRouteEngine {
    private const val WALK_SPEED_MPS = 1.33
    private const val BIKE_SPEED_MPS = 4.44
    private const val MAX_ASTAR_EXPANSIONS = 12_000
    private const val GRID_CELL_M = 90.0
    private const val METERS_PER_DEG_LAT = 111_320.0

    data class SnapResult(
        val routePoints: List<GeoCoord>,
        val distanceM: Double,
        val estimatedDurationSec: Long,
        val similarityPct: Int,
        val routingSource: String
    )

    fun extractLargestComponent(graph: RoadGraph): RoadGraph {
        if (graph.nodes.isEmpty()) return graph
        val visited = HashSet<Long>(graph.nodes.size)
        var bestComponent = emptySet<Long>()

        for (startId in graph.nodes.keys) {
            if (startId in visited) continue
            val comp = HashSet<Long>()
            val q = ArrayDeque<Long>()
            q.add(startId)
            visited.add(startId)
            comp.add(startId)
            while (q.isNotEmpty()) {
                val u = q.removeFirst()
                val edges = graph.adj[u] ?: continue
                for (e in edges) {
                    if (e.to !in visited && graph.nodes.containsKey(e.to)) {
                        visited.add(e.to)
                        comp.add(e.to)
                        q.add(e.to)
                    }
                }
            }
            if (comp.size > bestComponent.size) {
                bestComponent = comp
            }
        }

        val filteredNodes = graph.nodes.filterKeys { it in bestComponent }
        val filteredAdj = HashMap<Long, List<GraphEdge>>(bestComponent.size)
        for (id in bestComponent) {
            val edges = graph.adj[id]?.filter { it.to in bestComponent }.orEmpty()
            filteredAdj[id] = edges
        }
        return RoadGraph(filteredNodes, filteredAdj)
    }

    fun snapShapeToGraph(
        graph: RoadGraph,
        targetPoints: List<GeoCoord>,
        mode: SpicyTravelMode
    ): SnapResult? {
        if (targetPoints.size < 2 || graph.nodes.size < 2) return null
        val mainGraph = extractLargestComponent(graph)
        if (mainGraph.nodes.size < 2) return null

        val targetLen = SpicyGeometry.polylineDistanceMeters(targetPoints)
        if (targetLen < 5.0) return null
        val stepM = (targetLen / 44.0).coerceIn(30.0, 90.0)
        val waypoints = SpicyGeometry.resamplePolylineMeters(targetPoints, stepM)
        if (waypoints.size < 2) return null

        val refLat = waypoints[0].lat
        val grid = SpatialNodeGrid(mainGraph, refLat)

        // Snap waypoints and keep paired (nodeId, waypointCoord)
        val snappedPairs = ArrayList<Pair<Long, GeoCoord>>(waypoints.size)
        for (wp in waypoints) {
            val nodeId = grid.findNearest(wp) ?: continue
            if (snappedPairs.isEmpty() || snappedPairs.last().first != nodeId) {
                snappedPairs.add(nodeId to wp)
            }
        }
        if (snappedPairs.size < 2) return null

        val usedEdges = HashSet<Long>()
        val stitchedIds = ArrayList<Long>()
        stitchedIds.add(snappedPairs[0].first)

        for (i in 0 until snappedPairs.size - 1) {
            val (startId, wA) = snappedPairs[i]
            val (goalId, wB) = snappedPairs[i + 1]
            if (startId == goalId) continue
            val leg = aStarLeg(mainGraph, startId, goalId, wA, wB, usedEdges)
            if (leg != null && leg.size >= 2) {
                for (j in 0 until leg.size - 1) {
                    usedEdges.add(undirectedEdgeKey(leg[j], leg[j + 1]))
                }
                for (j in 1 until leg.size) {
                    stitchedIds.add(leg[j])
                }
            }
        }

        if (stitchedIds.size < 2) return null
        val prunedIds = pruneTinyUturnSpikes(mainGraph, stitchedIds, 35.0)
        val routePoints = prunedIds.mapNotNull { id ->
            mainGraph.nodes[id]?.let { GeoCoord(it.lat, it.lon) }
        }
        if (routePoints.size < 2) return null

        val distanceM = SpicyGeometry.polylineDistanceMeters(routePoints)
        val estSec = estimateDurationSec(distanceM, mode)
        val scaleEst = max(100.0, estimateShapeScale(targetPoints))
        val simPct = SpicyGeometry.computeSimilarityPct(targetPoints, routePoints, scaleEst)
        return SnapResult(
            routePoints = routePoints,
            distanceM = distanceM,
            estimatedDurationSec = estSec,
            similarityPct = simPct,
            routingSource = "OSM"
        )
    }

    fun planRoute(
        name: String,
        strokes: List<List<NormPoint>>,
        sourceKind: String,
        sourceText: String,
        centerLat: Double,
        centerLon: Double,
        scaleMeters: Double,
        rotationDeg: Float,
        mode: SpicyTravelMode
    ): SpicyRoutePlan? {
        val targetPoints = SpicyGeometry.projectStrokesToGeo(
            strokes = strokes,
            centerLat = centerLat,
            centerLon = centerLon,
            scaleMeters = scaleMeters,
            rotationDeg = rotationDeg
        )
        if (targetPoints.size < 2) return null

        val graph = OverpassGraphClient.fetchRoadGraph(targetPoints, scaleMeters, mode)
        val snap = graph?.let { snapShapeToGraph(it, targetPoints, mode) }
            ?: OverpassGraphClient.fetchOsrmFallbackRoute(targetPoints, mode)?.let { fallbackPts ->
                val dist = SpicyGeometry.polylineDistanceMeters(fallbackPts)
                SnapResult(
                    routePoints = fallbackPts,
                    distanceM = dist,
                    estimatedDurationSec = estimateDurationSec(dist, mode),
                    similarityPct = SpicyGeometry.computeSimilarityPct(targetPoints, fallbackPts, scaleMeters),
                    routingSource = "OSRM"
                )
            }
            ?: return null

        return SpicyRoutePlan(
            id = 0L,
            name = name,
            createdAtMs = System.currentTimeMillis(),
            travelMode = mode,
            sourceKind = sourceKind,
            sourceText = sourceText,
            centerLat = centerLat,
            centerLon = centerLon,
            scaleMeters = scaleMeters,
            rotationDeg = rotationDeg,
            targetPoints = targetPoints,
            routePoints = snap.routePoints,
            distanceM = snap.distanceM,
            estimatedDurationSec = snap.estimatedDurationSec,
            similarityPct = snap.similarityPct,
            routingSource = snap.routingSource
        )
    }

    fun estimateDurationSec(distanceM: Double, mode: SpicyTravelMode): Long {
        val speed = if (mode == SpicyTravelMode.BIKE) BIKE_SPEED_MPS else WALK_SPEED_MPS
        return (distanceM / speed).roundToLong().coerceAtLeast(0L)
    }

    private fun estimateShapeScale(points: List<GeoCoord>): Double {
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (p in points) {
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
        }
        val dy = (maxLat - minLat) * METERS_PER_DEG_LAT
        val dx = (maxLon - minLon) * METERS_PER_DEG_LAT * cos(Math.toRadians(0.5 * (minLat + maxLat))).coerceAtLeast(0.1)
        return max(dx, dy)
    }

    private fun aStarLeg(
        graph: RoadGraph,
        startId: Long,
        goalId: Long,
        wA: GeoCoord,
        wB: GeoCoord,
        usedEdges: Set<Long>
    ): List<Long>? {
        val goalNode = graph.nodes[goalId] ?: return null
        val startNode = graph.nodes[startId] ?: return null

        val gScore = HashMap<Long, Double>()
        val cameFrom = HashMap<Long, Long>()
        val closed = HashSet<Long>()
        val open = PriorityQueue<HeapEntry>(compareBy { it.f })

        gScore[startId] = 0.0
        val h0 = SpeedFilter.haversineMeters(startNode.lat, startNode.lon, goalNode.lat, goalNode.lon) * 0.90
        open.add(HeapEntry(startId, h0))

        var expansions = 0
        while (open.isNotEmpty() && expansions < MAX_ASTAR_EXPANSIONS) {
            val cur = open.poll() ?: break
            if (!closed.add(cur.id)) continue
            if (cur.id == goalId) {
                return reconstructPath(cameFrom, goalId)
            }
            expansions++

            val uNode = graph.nodes[cur.id] ?: continue
            val uG = gScore[cur.id] ?: continue
            val edges = graph.adj[cur.id] ?: continue
            for (e in edges) {
                if (e.to in closed) continue
                val vNode = graph.nodes[e.to] ?: continue
                val mid = GeoCoord(0.5 * (uNode.lat + vNode.lat), 0.5 * (uNode.lon + vNode.lon))
                val deviationM = SpicyGeometry.pointToSegmentDistanceMeters(mid, wA, wB)
                val reusePenalty = if (undirectedEdgeKey(cur.id, e.to) in usedEdges) e.lengthM * 0.35 else 0.0
                val stepCost = e.lengthM * e.modeMultiplier + deviationM * (e.lengthM / 22.0) * 1.15 + reusePenalty
                val tentativeG = uG + stepCost
                val prevG = gScore[e.to]
                if (prevG == null || tentativeG < prevG) {
                    gScore[e.to] = tentativeG
                    cameFrom[e.to] = cur.id
                    val h = SpeedFilter.haversineMeters(vNode.lat, vNode.lon, goalNode.lat, goalNode.lon) * 0.90
                    open.add(HeapEntry(e.to, tentativeG + h))
                }
            }
        }
        return null
    }

    private fun reconstructPath(cameFrom: Map<Long, Long>, goalId: Long): List<Long> {
        val path = ArrayList<Long>()
        var cur: Long? = goalId
        while (cur != null) {
            path.add(cur)
            cur = cameFrom[cur]
        }
        path.reverse()
        return path
    }

    private fun pruneTinyUturnSpikes(
        graph: RoadGraph,
        nodeIds: List<Long>,
        maxSpikeM: Double
    ): List<Long> {
        if (nodeIds.size < 3) return nodeIds
        val out = ArrayList<Long>(nodeIds.size)
        var i = 0
        while (i < nodeIds.size) {
            if (i + 2 < nodeIds.size && nodeIds[i] == nodeIds[i + 2]) {
                val a = graph.nodes[nodeIds[i]]
                val b = graph.nodes[nodeIds[i + 1]]
                if (a != null && b != null && SpeedFilter.haversineMeters(a.lat, a.lon, b.lat, b.lon) < maxSpikeM) {
                    out.add(nodeIds[i])
                    i += 3
                    continue
                }
            }
            out.add(nodeIds[i])
            i++
        }
        return out
    }

    private fun undirectedEdgeKey(a: Long, b: Long): Long {
        val lo = if (a < b) a else b
        val hi = if (a < b) b else a
        return lo * 31_000_003L xor hi * 1_000_003L
    }

    private data class HeapEntry(val id: Long, val f: Double)

    private class SpatialNodeGrid(private val graph: RoadGraph, refLat: Double) {
        private val mPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(refLat)).coerceAtLeast(0.1)
        private val cells = HashMap<Long, MutableList<GraphNode>>()

        init {
            for (node in graph.nodes.values) {
                val cx = floor(node.lon * mPerDegLon / GRID_CELL_M).toInt()
                val cy = floor(node.lat * METERS_PER_DEG_LAT / GRID_CELL_M).toInt()
                cells.getOrPut(cellKey(cx, cy)) { ArrayList(4) }.add(node)
            }
        }

        fun findNearest(coord: GeoCoord): Long? {
            val cx0 = floor(coord.lon * mPerDegLon / GRID_CELL_M).toInt()
            val cy0 = floor(coord.lat * METERS_PER_DEG_LAT / GRID_CELL_M).toInt()
            var bestId: Long? = null
            var bestDist = Double.POSITIVE_INFINITY

            for (radius in 0..4) {
                for (dx in -radius..radius) {
                    for (dy in -radius..radius) {
                        if (radius > 0 && kotlin.math.abs(dx) != radius && kotlin.math.abs(dy) != radius) continue
                        val list = cells[cellKey(cx0 + dx, cy0 + dy)] ?: continue
                        for (node in list) {
                            val d = SpeedFilter.haversineMeters(coord.lat, coord.lon, node.lat, node.lon)
                            if (d < bestDist) {
                                bestDist = d
                                bestId = node.id
                            }
                        }
                    }
                }
                if (bestId != null && radius >= 1) return bestId
            }

            // Fallback full scan if far outside grid rings
            for (node in graph.nodes.values) {
                val d = SpeedFilter.haversineMeters(coord.lat, coord.lon, node.lat, node.lon)
                if (d < bestDist) {
                    bestDist = d
                    bestId = node.id
                }
            }
            return bestId
        }

        private fun cellKey(x: Int, y: Int): Long = (x.toLong() shl 32) xor (y.toLong() and 0xFFFF_FFFFL)
    }
}
