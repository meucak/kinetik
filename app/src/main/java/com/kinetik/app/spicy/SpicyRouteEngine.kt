package com.kinetik.app.spicy

import com.kinetik.app.tracking.SpeedFilter
import java.util.ArrayDeque
import java.util.PriorityQueue
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.roundToLong

object SpicyRouteEngine {
    private const val WALK_SPEED_MPS = 1.33
    private const val BIKE_SPEED_MPS = 4.44
    private const val MAX_TRANSITION_EXPANSIONS = 2_400
    private const val MAX_FALLBACK_ASTAR_EXPANSIONS = 10_000
    private const val MAX_CONNECTOR_EXPANSIONS = 8_000
    private const val GRID_CELL_M = 85.0
    private const val METERS_PER_DEG_LAT = 111_320.0
    private const val SUBDIVIDE_EDGE_M = 35.0
    private const val MAX_SPIKE_LOOP_M = 75.0
    private const val MAX_SPIKE_HOPS = 12
    private const val VITERBI_K = 5
    private const val CHAMFER_MAX_DIM = 96

    data class SnapResult(
        val routePoints: List<GeoCoord>,
        val distanceM: Double,
        val estimatedDurationSec: Long,
        val similarityPct: Int,
        val routingSource: String,
        val routeStrokes: List<List<GeoCoord>> = if (routePoints.size >= 2) listOf(routePoints) else emptyList(),
        val targetStrokes: List<List<GeoCoord>> = emptyList(),
        val connectMode: SpicyConnectMode = SpicyConnectMode.CONTINUOUS
    )

    data class AutoFitResult(
        val plan: SpicyRoutePlan,
        val deltaLatM: Double,
        val deltaLonM: Double,
        val deltaRotDeg: Float,
        val scaleRatio: Double,
        val improvedByPct: Int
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
    ): SnapResult? = snapStrokesToGraph(
        graph = graph,
        targetStrokes = listOf(targetPoints),
        mode = mode,
        connectMode = SpicyConnectMode.CONTINUOUS
    )

    fun snapStrokesToGraph(
        graph: RoadGraph,
        targetStrokes: List<List<GeoCoord>>,
        mode: SpicyTravelMode,
        connectMode: SpicyConnectMode
    ): SnapResult? {
        val validTargets = targetStrokes.filter { it.size >= 2 }
        if (validTargets.isEmpty() || graph.nodes.size < 2) return null
        val subdivided = OverpassGraphClient.subdivideLongEdges(graph, SUBDIVIDE_EDGE_M)
        val mainGraph = extractLargestComponent(subdivided)
        if (mainGraph.nodes.size < 2) return null
        val refLat = validTargets[0][0].lat
        val grid = SpatialNodeGrid(mainGraph, refLat)
        return snapStrokesOnPreparedGraph(mainGraph, grid, validTargets, mode, connectMode, refLat)
    }

    private fun snapStrokesOnPreparedGraph(
        mainGraph: RoadGraph,
        grid: SpatialNodeGrid,
        targetStrokes: List<List<GeoCoord>>,
        mode: SpicyTravelMode,
        connectMode: SpicyConnectMode,
        refLat: Double
    ): SnapResult? {
        val orderedTargets = SpicyGeometry.orderStrokesGreedy(targetStrokes)
        if (orderedTargets.isEmpty()) return null

        val cosLat = cos(Math.toRadians(refLat)).coerceAtLeast(0.1)
        val mPerDegLon = METERS_PER_DEG_LAT * cosLat
        val scaleEst = max(100.0, estimateShapeScale(orderedTargets.flatten()))
        val usedEdges = HashSet<Long>()

        val snappedNodeChains = ArrayList<List<Long>>(orderedTargets.size)
        val snappedCoordStrokes = ArrayList<List<GeoCoord>>(orderedTargets.size)
        val matchedTargets = ArrayList<List<GeoCoord>>(orderedTargets.size)

        for (stroke in orderedTargets) {
            val chain = snapSingleStrokeViterbi(mainGraph, grid, stroke, scaleEst, usedEdges, cosLat, mPerDegLon)
            if (chain != null && chain.size >= 2) {
                val pruned = pruneBacktrackSpikes(mainGraph, chain, MAX_SPIKE_LOOP_M)
                if (pruned.size >= 2) {
                    for (j in 0 until pruned.size - 1) {
                        usedEdges.add(undirectedEdgeKey(pruned[j], pruned[j + 1]))
                    }
                    val coords = pruned.mapNotNull { id -> mainGraph.nodes[id]?.let { GeoCoord(it.lat, it.lon) } }
                    if (coords.size >= 2) {
                        snappedNodeChains.add(pruned)
                        snappedCoordStrokes.add(coords)
                        matchedTargets.add(stroke)
                    }
                }
            }
        }

        if (snappedCoordStrokes.isEmpty()) return null

        return if (connectMode == SpicyConnectMode.PAUSE_JUMP || snappedCoordStrokes.size <= 1) {
            val allPts = if (snappedCoordStrokes.size == 1) snappedCoordStrokes[0] else snappedCoordStrokes.flatten()
            val dist = snappedCoordStrokes.sumOf { SpicyGeometry.polylineDistanceMeters(it) }
            val simPct = SpicyGeometry.computeMultiStrokeSimilarityPct(orderedTargets, snappedCoordStrokes, scaleEst)
            SnapResult(
                routePoints = allPts,
                distanceM = dist,
                estimatedDurationSec = estimateDurationSec(dist, mode),
                similarityPct = simPct,
                routingSource = "OSM",
                routeStrokes = snappedCoordStrokes,
                targetStrokes = orderedTargets,
                connectMode = if (snappedCoordStrokes.size > 1) SpicyConnectMode.PAUSE_JUMP else connectMode
            )
        } else {
            // CONTINUOUS mode: stitch separate strokes with backtrack-preferring A* connectors
            val stitchedIds = ArrayList<Long>()
            stitchedIds.addAll(snappedNodeChains[0])
            for (k in 0 until snappedNodeChains.size - 1) {
                val fromId = stitchedIds.last()
                val nextChain = snappedNodeChains[k + 1]
                val toId = nextChain.first()
                if (fromId != toId) {
                    val conn = connectorAStar(mainGraph, fromId, toId, usedEdges)
                    if (conn != null && conn.size >= 2) {
                        for (j in 1 until conn.size - 1) {
                            stitchedIds.add(conn[j])
                        }
                    }
                }
                for (j in (if (stitchedIds.last() == nextChain.first()) 1 else 0) until nextChain.size) {
                    stitchedIds.add(nextChain[j])
                }
            }
            val cleaned = pruneBacktrackSpikes(mainGraph, stitchedIds, 45.0)
            val coords = cleaned.mapNotNull { id -> mainGraph.nodes[id]?.let { GeoCoord(it.lat, it.lon) } }
            if (coords.size < 2) return null
            val dist = SpicyGeometry.polylineDistanceMeters(coords)
            val simPct = SpicyGeometry.computeMultiStrokeSimilarityPct(
                listOf(orderedTargets.flatten()),
                listOf(coords),
                scaleEst
            )
            SnapResult(
                routePoints = coords,
                distanceM = dist,
                estimatedDurationSec = estimateDurationSec(dist, mode),
                similarityPct = simPct,
                routingSource = "OSM",
                routeStrokes = listOf(coords),
                targetStrokes = orderedTargets,
                connectMode = SpicyConnectMode.CONTINUOUS
            )
        }
    }

    /**
     * Removes dead-end/lollipop loops (`A -> ... -> A`) up to [maxLoopM] meters and [MAX_SPIKE_HOPS] hops.
     * Iterates until no further short backtrack spikes remain.
     */
    fun pruneBacktrackSpikes(
        graph: RoadGraph,
        nodeIds: List<Long>,
        maxLoopM: Double = MAX_SPIKE_LOOP_M
    ): List<Long> {
        if (nodeIds.size < 3) return nodeIds
        var current = nodeIds.toMutableList()
        var changed = true
        while (changed && current.size >= 3) {
            changed = false
            val out = ArrayList<Long>(current.size)
            var i = 0
            while (i < current.size) {
                val id = current[i]
                var cutTo = -1
                var loopDist = 0.0
                val maxJ = min(current.lastIndex, i + MAX_SPIKE_HOPS)
                var prevNode = graph.nodes[id]
                for (j in (i + 1)..maxJ) {
                    val curNode = graph.nodes[current[j]]
                    if (prevNode != null && curNode != null) {
                        loopDist += SpeedFilter.haversineMeters(prevNode.lat, prevNode.lon, curNode.lat, curNode.lon)
                    }
                    prevNode = curNode
                    if (loopDist > maxLoopM) break
                    if (j >= i + 2 && current[j] == id) {
                        cutTo = j
                    }
                }
                if (cutTo > i) {
                    out.add(id)
                    i = cutTo + 1
                    changed = true
                } else {
                    out.add(id)
                    i++
                }
            }
            current = out
        }
        return current
    }

    private fun snapSingleStrokeViterbi(
        graph: RoadGraph,
        grid: SpatialNodeGrid,
        stroke: List<GeoCoord>,
        scaleEst: Double,
        usedEdges: Set<Long>,
        cosLat: Double,
        mPerDegLon: Double
    ): List<Long>? {
        val strokeLen = SpicyGeometry.polylineDistanceMeters(stroke)
        if (strokeLen < 5.0) return null

        var baseStep = (strokeLen / 22.0).coerceIn(35.0, 90.0)
        var samples = SpicyGeometry.sampleCornerPreserving(stroke, baseStepM = baseStep)
        var guard = 0
        while (samples.size > 30 && guard < 4) {
            baseStep *= 1.45
            samples = SpicyGeometry.sampleCornerPreserving(stroke, baseStepM = baseStep)
            guard++
        }
        if (samples.size < 2) return null

        val maxRadiusM = max(110.0, scaleEst * 0.25)
        val candidates = ArrayList<List<Pair<Long, Double>>>(samples.size)
        val keptSamples = ArrayList<TargetSample>(samples.size)
        for (sample in samples) {
            val cands = grid.findTopKCandidates(sample.coord, VITERBI_K, maxRadiusM, minSpacingM = 22.0)
            if (cands.isNotEmpty()) {
                candidates.add(cands)
                keptSamples.add(sample)
            }
        }
        if (keptSamples.size < 2) return null

        val nSteps = keptSamples.size
        val emissions = Array(nSteps) { i ->
            val sample = keptSamples[i]
            val cands = candidates[i]
            DoubleArray(cands.size) { cIdx ->
                val (nodeId, distM) = cands[cIdx]
                val alignPenalty = minIncidentAnglePenalty(graph, nodeId, sample.tangentBearingDeg, cosLat)
                distM * 1.45 + alignPenalty * 22.0
            }
        }

        val dp = Array(nSteps) { i -> DoubleArray(candidates[i].size) { Double.POSITIVE_INFINITY } }
        val prevIdx = Array(nSteps) { i -> IntArray(candidates[i].size) { -1 } }
        val prevLeg = Array(nSteps) { i -> Array<List<Long>?>(candidates[i].size) { null } }

        for (cIdx in candidates[0].indices) {
            dp[0][cIdx] = emissions[0][cIdx]
        }

        for (i in 1 until nSteps) {
            val prevCands = candidates[i - 1]
            val curCands = candidates[i]
            val sA = keptSamples[i - 1]
            val sB = keptSamples[i]
            val targetIdSet = HashSet<Long>(curCands.size * 2)
            for ((vid, _) in curCands) targetIdSet.add(vid)

            val segStraightLen = SpeedFilter.haversineMeters(
                sA.coord.lat, sA.coord.lon, sB.coord.lat, sB.coord.lon
            )
            val segBearing = SpicyGeometry.fastBearingDeg(
                sA.coord.lat, sA.coord.lon, sB.coord.lat, sB.coord.lon, cosLat
            )
            val detourLimitM = max(45.0, segStraightLen * 2.1 + 35.0)

            var anyReachable = false
            for (uIdx in prevCands.indices) {
                val uCost = dp[i - 1][uIdx]
                if (!uCost.isFinite()) continue
                val uId = prevCands[uIdx].first

                // Determine incoming bearing into uId for anti-U-turn smoothness
                val incomingLeg = prevLeg[i - 1][uIdx]
                val incomingBearing = if (incomingLeg != null && incomingLeg.size >= 2) {
                    val pNode = graph.nodes[incomingLeg[incomingLeg.size - 2]]
                    val uNode = graph.nodes[uId]
                    if (pNode != null && uNode != null) {
                        SpicyGeometry.fastBearingDeg(pNode.lat, pNode.lon, uNode.lat, uNode.lon, cosLat)
                    } else null
                } else null

                val paths = multiTargetShapeDijkstra(
                    graph = graph,
                    startId = uId,
                    targetIds = targetIdSet,
                    wA = sA.coord,
                    wB = sB.coord,
                    segBearing = segBearing,
                    usedEdges = usedEdges,
                    cosLat = cosLat,
                    mPerDegLon = mPerDegLon
                )

                for (vIdx in curCands.indices) {
                    val vId = curCands[vIdx].first
                    val res = paths[vId] ?: continue
                    val (pathNodes, shapeCost, pathLenM) = res
                    val detourPenalty = if (pathLenM > detourLimitM) (pathLenM - detourLimitM) * 2.2 else 0.0

                    var smoothnessPenalty = 0.0
                    if (incomingBearing != null && !sA.isCorner && pathNodes.size >= 2) {
                        val uNode = graph.nodes[uId]
                        val nextNode = graph.nodes[pathNodes[1]]
                        if (uNode != null && nextNode != null) {
                            val outBearing = SpicyGeometry.fastBearingDeg(uNode.lat, uNode.lon, nextNode.lat, nextNode.lon, cosLat)
                            if (SpicyGeometry.angleDiffDirectedDeg(incomingBearing, outBearing) > 145.0) {
                                smoothnessPenalty = 35.0
                            }
                        }
                    }

                    val total = uCost + shapeCost + detourPenalty + smoothnessPenalty + emissions[i][vIdx]
                    if (total < dp[i][vIdx]) {
                        dp[i][vIdx] = total
                        prevIdx[i][vIdx] = uIdx
                        prevLeg[i][vIdx] = pathNodes
                        anyReachable = true
                    }
                }
            }

            // Fallback wider A* bridge if all K*K pairs hit expansion cap
            if (!anyReachable) {
                var bestUIdx = 0
                var bestUCost = Double.POSITIVE_INFINITY
                for (uIdx in prevCands.indices) {
                    if (dp[i - 1][uIdx] < bestUCost) {
                        bestUCost = dp[i - 1][uIdx]
                        bestUIdx = uIdx
                    }
                }
                if (!bestUCost.isFinite()) bestUIdx = 0
                val fallbackLeg = aStarLeg(
                    graph = graph,
                    startId = prevCands[bestUIdx].first,
                    goalId = curCands[0].first,
                    wA = sA.coord,
                    wB = sB.coord,
                    segBearing = segBearing,
                    usedEdges = usedEdges,
                    cosLat = cosLat,
                    mPerDegLon = mPerDegLon
                )
                if (fallbackLeg != null && fallbackLeg.size >= 2) {
                    val baseCost = if (bestUCost.isFinite()) bestUCost else 0.0
                    dp[i][0] = baseCost + 250.0 + emissions[i][0]
                    prevIdx[i][0] = bestUIdx
                    prevLeg[i][0] = fallbackLeg
                } else {
                    // Preserve DP continuity so remaining samples can still stitch
                    dp[i][0] = (if (bestUCost.isFinite()) bestUCost else 0.0) + 500.0 + emissions[i][0]
                    prevIdx[i][0] = bestUIdx
                    prevLeg[i][0] = listOf(curCands[0].first)
                }
            }
        }

        // Backtrack argmin on final step
        var bestEndIdx = 0
        var bestEndCost = Double.POSITIVE_INFINITY
        for (cIdx in candidates[nSteps - 1].indices) {
            if (dp[nSteps - 1][cIdx] < bestEndCost) {
                bestEndCost = dp[nSteps - 1][cIdx]
                bestEndIdx = cIdx
            }
        }
        if (!bestEndCost.isFinite()) return null

        val legStack = ArrayList<List<Long>>(nSteps)
        var curStep = nSteps - 1
        var curCandIdx = bestEndIdx
        while (curStep > 0) {
            val leg = prevLeg[curStep][curCandIdx]
            if (leg != null) legStack.add(leg)
            val pIdx = prevIdx[curStep][curCandIdx]
            if (pIdx < 0) break
            curCandIdx = pIdx
            curStep--
        }
        legStack.reverse()

        val stitched = ArrayList<Long>()
        for (leg in legStack) {
            for (nid in leg) {
                if (stitched.isEmpty() || stitched.last() != nid) {
                    stitched.add(nid)
                }
            }
        }
        val isClosedStroke = stroke.size >= 3 &&
            SpeedFilter.haversineMeters(
                stroke.first().lat, stroke.first().lon,
                stroke.last().lat, stroke.last().lon
            ) < 25.0
        if (isClosedStroke && stitched.size >= 3 && stitched.first() != stitched.last()) {
            val endNode = graph.nodes[stitched.last()]
            val startNode = graph.nodes[stitched.first()]
            if (endNode != null && startNode != null) {
                val closeGap = flatDistMeters(endNode.lat, endNode.lon, startNode.lat, startNode.lon, mPerDegLon)
                if (closeGap <= 180.0) {
                    val segBearing = SpicyGeometry.fastBearingDeg(
                        endNode.lat, endNode.lon, startNode.lat, startNode.lon, cosLat
                    )
                    val closingLeg = aStarLeg(
                        graph = graph,
                        startId = stitched.last(),
                        goalId = stitched.first(),
                        wA = stroke[stroke.lastIndex - 1],
                        wB = stroke.last(),
                        segBearing = segBearing,
                        usedEdges = emptySet(),
                        cosLat = cosLat,
                        mPerDegLon = mPerDegLon
                    )
                    if (closingLeg != null && closingLeg.size >= 2) {
                        for (j in 1 until closingLeg.size) {
                            stitched.add(closingLeg[j])
                        }
                    }
                }
            }
        }
        return if (stitched.size >= 2) stitched else null
    }

    private fun minIncidentAnglePenalty(
        graph: RoadGraph,
        nodeId: Long,
        targetTangentDeg: Double,
        cosLat: Double
    ): Double {
        val u = graph.nodes[nodeId] ?: return 1.0
        val edges = graph.adj[nodeId] ?: return 1.0
        if (edges.isEmpty()) return 1.0
        var best = 1.0
        for (e in edges) {
            val v = graph.nodes[e.to] ?: continue
            val eb = SpicyGeometry.fastBearingDeg(u.lat, u.lon, v.lat, v.lon, cosLat)
            val diffRad = Math.toRadians(SpicyGeometry.angleDiffUndirectedDeg(eb, targetTangentDeg))
            val pen = 1.0 - cos(diffRad)
            if (pen < best) best = pen
        }
        return best
    }

    private data class DijkstraHit(val path: List<Long>, val cost: Double, val lengthM: Double)

    private fun multiTargetShapeDijkstra(
        graph: RoadGraph,
        startId: Long,
        targetIds: Set<Long>,
        wA: GeoCoord,
        wB: GeoCoord,
        segBearing: Double,
        usedEdges: Set<Long>,
        cosLat: Double,
        mPerDegLon: Double
    ): Map<Long, DijkstraHit> {
        val found = HashMap<Long, DijkstraHit>(targetIds.size * 2)
        if (startId in targetIds) {
            found[startId] = DijkstraHit(listOf(startId), 0.0, 0.0)
            if (found.size == targetIds.size) return found
        }

        val gScore = HashMap<Long, Double>(256)
        val gLen = HashMap<Long, Double>(256)
        val cameFrom = HashMap<Long, Long>(256)
        val closed = HashSet<Long>(256)
        val open = PriorityQueue<HeapEntry>(compareBy { it.f })

        gScore[startId] = 0.0
        gLen[startId] = 0.0
        open.add(HeapEntry(startId, 0.0))

        var expansions = 0
        while (open.isNotEmpty() && expansions < MAX_TRANSITION_EXPANSIONS) {
            val cur = open.poll() ?: break
            if (!closed.add(cur.id)) continue
            if (cur.id in targetIds && !found.containsKey(cur.id)) {
                found[cur.id] = DijkstraHit(
                    path = reconstructPath(cameFrom, cur.id),
                    cost = cur.f,
                    lengthM = gLen[cur.id] ?: 0.0
                )
                if (found.size == targetIds.size) break
            }
            expansions++

            val uNode = graph.nodes[cur.id] ?: continue
            val uG = gScore[cur.id] ?: continue
            val uL = gLen[cur.id] ?: 0.0
            val edges = graph.adj[cur.id] ?: continue
            for (e in edges) {
                if (e.to in closed) continue
                val vNode = graph.nodes[e.to] ?: continue
                val midLat = 0.5 * (uNode.lat + vNode.lat)
                val midLon = 0.5 * (uNode.lon + vNode.lon)
                val devM = pointToSegFastMeters(midLat, midLon, wA, wB, mPerDegLon)
                val edgeBearing = SpicyGeometry.fastBearingDeg(uNode.lat, uNode.lon, vNode.lat, vNode.lon, cosLat)
                val angDiffRad = Math.toRadians(SpicyGeometry.angleDiffDirectedDeg(edgeBearing, segBearing))
                val angPenalty = 1.55 * (1.0 - cos(angDiffRad))
                val reusePenalty = if (undirectedEdgeKey(cur.id, e.to) in usedEdges) e.lengthM * 0.45 else 0.0
                val stepCost = e.lengthM * (e.modeMultiplier + angPenalty) + devM * (e.lengthM / 16.0) * 1.35 + reusePenalty
                val tentativeG = uG + stepCost
                val prevG = gScore[e.to]
                if (prevG == null || tentativeG < prevG) {
                    gScore[e.to] = tentativeG
                    gLen[e.to] = uL + e.lengthM
                    cameFrom[e.to] = cur.id
                    open.add(HeapEntry(e.to, tentativeG))
                }
            }
        }
        return found
    }

    private fun aStarLeg(
        graph: RoadGraph,
        startId: Long,
        goalId: Long,
        wA: GeoCoord,
        wB: GeoCoord,
        segBearing: Double,
        usedEdges: Set<Long>,
        cosLat: Double,
        mPerDegLon: Double
    ): List<Long>? {
        if (startId == goalId) return listOf(startId)
        val goalNode = graph.nodes[goalId] ?: return null
        val startNode = graph.nodes[startId] ?: return null

        val gScore = HashMap<Long, Double>()
        val cameFrom = HashMap<Long, Long>()
        val closed = HashSet<Long>()
        val open = PriorityQueue<HeapEntry>(compareBy { it.f })

        gScore[startId] = 0.0
        val h0 = flatDistMeters(startNode.lat, startNode.lon, goalNode.lat, goalNode.lon, mPerDegLon) * 0.90
        open.add(HeapEntry(startId, h0))

        var expansions = 0
        while (open.isNotEmpty() && expansions < MAX_FALLBACK_ASTAR_EXPANSIONS) {
            val cur = open.poll() ?: break
            if (!closed.add(cur.id)) continue
            if (cur.id == goalId) return reconstructPath(cameFrom, goalId)
            expansions++

            val uNode = graph.nodes[cur.id] ?: continue
            val uG = gScore[cur.id] ?: continue
            val edges = graph.adj[cur.id] ?: continue
            for (e in edges) {
                if (e.to in closed) continue
                val vNode = graph.nodes[e.to] ?: continue
                val midLat = 0.5 * (uNode.lat + vNode.lat)
                val midLon = 0.5 * (uNode.lon + vNode.lon)
                val devM = pointToSegFastMeters(midLat, midLon, wA, wB, mPerDegLon)
                val edgeBearing = SpicyGeometry.fastBearingDeg(uNode.lat, uNode.lon, vNode.lat, vNode.lon, cosLat)
                val angDiffRad = Math.toRadians(SpicyGeometry.angleDiffDirectedDeg(edgeBearing, segBearing))
                val angPenalty = 1.2 * (1.0 - cos(angDiffRad))
                val reusePenalty = if (undirectedEdgeKey(cur.id, e.to) in usedEdges) e.lengthM * 0.40 else 0.0
                val stepCost = e.lengthM * (e.modeMultiplier + angPenalty) + devM * (e.lengthM / 18.0) * 1.25 + reusePenalty
                val tentativeG = uG + stepCost
                val prevG = gScore[e.to]
                if (prevG == null || tentativeG < prevG) {
                    gScore[e.to] = tentativeG
                    cameFrom[e.to] = cur.id
                    val h = flatDistMeters(vNode.lat, vNode.lon, goalNode.lat, goalNode.lon, mPerDegLon) * 0.90
                    open.add(HeapEntry(e.to, tentativeG + h))
                }
            }
        }
        return null
    }

    /** Backtrack-preferring A* connector for CONTINUOUS mode: retraces already-drawn strokes at 0.55x cost. */
    private fun connectorAStar(
        graph: RoadGraph,
        startId: Long,
        goalId: Long,
        drawnEdges: Set<Long>
    ): List<Long>? {
        if (startId == goalId) return listOf(startId)
        val goalNode = graph.nodes[goalId] ?: return null
        val startNode = graph.nodes[startId] ?: return null
        val mPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(startNode.lat)).coerceAtLeast(0.1)

        val gScore = HashMap<Long, Double>()
        val cameFrom = HashMap<Long, Long>()
        val closed = HashSet<Long>()
        val open = PriorityQueue<HeapEntry>(compareBy { it.f })

        gScore[startId] = 0.0
        open.add(HeapEntry(startId, flatDistMeters(startNode.lat, startNode.lon, goalNode.lat, goalNode.lon, mPerDegLon) * 0.5))

        var expansions = 0
        while (open.isNotEmpty() && expansions < MAX_CONNECTOR_EXPANSIONS) {
            val cur = open.poll() ?: break
            if (!closed.add(cur.id)) continue
            if (cur.id == goalId) return reconstructPath(cameFrom, goalId)
            expansions++

            val uG = gScore[cur.id] ?: continue
            val edges = graph.adj[cur.id] ?: continue
            for (e in edges) {
                if (e.to in closed) continue
                val vNode = graph.nodes[e.to] ?: continue
                val key = undirectedEdgeKey(cur.id, e.to)
                val costFactor = if (key in drawnEdges) 0.55 else 1.25
                val tentativeG = uG + e.lengthM * e.modeMultiplier * costFactor
                val prevG = gScore[e.to]
                if (prevG == null || tentativeG < prevG) {
                    gScore[e.to] = tentativeG
                    cameFrom[e.to] = cur.id
                    val h = flatDistMeters(vNode.lat, vNode.lon, goalNode.lat, goalNode.lon, mPerDegLon) * 0.5
                    open.add(HeapEntry(e.to, tentativeG + h))
                }
            }
        }
        return null
    }

    /**
     * Chamfer-guided global pose optimizer: tests rotations (including detected dominant street
     * grid angle), small shifts, and slight scale adjustments using a fast 2D distance transform,
     * then runs full Viterbi snapping on baseline + top 3 poses. Never returns worse than baseline.
     */
    fun findBestPoseAndSnap(
        graph: RoadGraph,
        strokes: List<List<NormPoint>>,
        centerLat: Double,
        centerLon: Double,
        scaleMeters: Double,
        rotationDeg: Float,
        mode: SpicyTravelMode,
        connectMode: SpicyConnectMode
    ): Triple<SnapResult, Pose, Int>? {
        val validNorm = strokes.filter { it.size >= 2 }
        if (validNorm.isEmpty() || graph.nodes.size < 2) return null

        val subdivided = OverpassGraphClient.subdivideLongEdges(graph, SUBDIVIDE_EDGE_M)
        val mainGraph = extractLargestComponent(subdivided)
        if (mainGraph.nodes.size < 2) return null
        val grid = SpatialNodeGrid(mainGraph, centerLat)

        val baselinePose = Pose(centerLat, centerLon, scaleMeters, rotationDeg)
        val baselineTargets = SpicyGeometry.projectSeparateStrokesToGeo(
            validNorm, centerLat, centerLon, scaleMeters, rotationDeg
        )
        val baselineSnap = snapStrokesOnPreparedGraph(
            mainGraph, grid, baselineTargets, mode, connectMode, centerLat
        )

        val chamfer = ChamferGrid.build(mainGraph, centerLat)
        val dominantGridDeg = chamfer.dominantGridAngleDeg
        val mPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(centerLat)).coerceAtLeast(0.1)

        // Build deduplicated rotation offsets
        val rotDeltas = ArrayList<Float>(8)
        for (d in floatArrayOf(0f, -25f, -12f, 12f, 25f)) rotDeltas.add(d)
        val align1 = normalizeRotDeltaDeg(dominantGridDeg - rotationDeg)
        val align2 = normalizeRotDeltaDeg(dominantGridDeg + 90f - rotationDeg)
        for (ad in floatArrayOf(align1, align2)) {
            val clamped = ad.coerceIn(-45f, 45f)
            if (rotDeltas.none { abs(it - clamped) < 4f }) {
                rotDeltas.add(clamped)
            }
        }

        val shiftM = (scaleMeters * 0.14).coerceIn(35.0, 140.0)
        val shifts = arrayOf(
            0.0 to 0.0,
            shiftM to 0.0,
            -shiftM to 0.0,
            0.0 to shiftM,
            0.0 to -shiftM,
            shiftM to shiftM,
            -shiftM to shiftM,
            shiftM to -shiftM,
            -shiftM to -shiftM
        )
        val scaleFactors = doubleArrayOf(0.85, 1.0, 1.12, 1.25)

        // Resample strokes densely along edges (NOT just RDP corners!) for accurate Chamfer scoring
        val totalPtsBudget = 44
        val perStrokeBudget = max(6, totalPtsBudget / validNorm.size)
        val scoreNormPts = validNorm.flatMap { st ->
            resampleNormPolyline(SpicyGeometry.rdpSimplify(st, 0.012f), perStrokeBudget)
        }

        val scoredPoses = ArrayList<Pair<Pose, Double>>(rotDeltas.size * shifts.size * scaleFactors.size)
        for (dRot in rotDeltas) {
            val rot = normalizeAngle180(rotationDeg + dRot)
            for ((dxM, dyM) in shifts) {
                val pLat = centerLat + dyM / METERS_PER_DEG_LAT
                val pLon = centerLon + dxM / mPerDegLon
                for (sf in scaleFactors) {
                    val sc = (scaleMeters * sf).coerceIn(150.0, 3000.0)
                    val score = chamfer.scorePose(scoreNormPts, pLat, pLon, sc, rot)
                    scoredPoses.add(Pose(pLat, pLon, sc, rot) to score)
                }
            }
        }
        scoredPoses.sortBy { it.second }

        // Select top 5 distinct poses from baseline
        val evalPoses = ArrayList<Pose>(5)
        for ((pose, _) in scoredPoses) {
            val distFromBase = flatDistMeters(pose.lat, pose.lon, baselinePose.lat, baselinePose.lon, mPerDegLon)
            val rotFromBase = abs(normalizeRotDeltaDeg(pose.rotationDeg - baselinePose.rotationDeg))
            val scaleFromBase = abs(pose.scaleMeters - baselinePose.scaleMeters)
            if (distFromBase < 12.0 && rotFromBase < 3f && scaleFromBase < 15.0) continue
            val tooCloseToPicked = evalPoses.any { p ->
                flatDistMeters(pose.lat, pose.lon, p.lat, p.lon, mPerDegLon) < 25.0 &&
                    abs(normalizeRotDeltaDeg(pose.rotationDeg - p.rotationDeg)) < 8f &&
                    abs(pose.scaleMeters - p.scaleMeters) < 40.0
            }
            if (!tooCloseToPicked) {
                evalPoses.add(pose)
                if (evalPoses.size >= 5) break
            }
        }

        var bestSnap = baselineSnap
        var bestPose = baselinePose
        val baseSim = baselineSnap?.similarityPct ?: 0

        for (pose in evalPoses) {
            val targets = SpicyGeometry.projectSeparateStrokesToGeo(
                validNorm, pose.lat, pose.lon, pose.scaleMeters, pose.rotationDeg
            )
            val cand = snapStrokesOnPreparedGraph(mainGraph, grid, targets, mode, connectMode, pose.lat) ?: continue
            val curBest = bestSnap
            if (curBest == null || cand.similarityPct > curBest.similarityPct) {
                bestSnap = cand
                bestPose = pose
            } else if (cand.similarityPct == curBest.similarityPct && bestPose != baselinePose) {
                val candShift = flatDistMeters(pose.lat, pose.lon, centerLat, centerLon, mPerDegLon)
                val bestShift = flatDistMeters(bestPose.lat, bestPose.lon, centerLat, centerLon, mPerDegLon)
                if (candShift < bestShift) {
                    bestSnap = cand
                    bestPose = pose
                }
            }
        }

        val finalSnap = bestSnap ?: return null
        val improvedBy = (finalSnap.similarityPct - baseSim).coerceAtLeast(0)
        return Triple(finalSnap, bestPose, improvedBy)
    }

    data class Pose(
        val lat: Double,
        val lon: Double,
        val scaleMeters: Double,
        val rotationDeg: Float
    )

    fun planRoute(
        name: String,
        strokes: List<List<NormPoint>>,
        sourceKind: String,
        sourceText: String,
        centerLat: Double,
        centerLon: Double,
        scaleMeters: Double,
        rotationDeg: Float,
        mode: SpicyTravelMode,
        connectMode: SpicyConnectMode = SpicyConnectMode.PAUSE_JUMP
    ): SpicyRoutePlan? {
        val separateTargets = SpicyGeometry.projectSeparateStrokesToGeo(
            strokes = strokes,
            centerLat = centerLat,
            centerLon = centerLon,
            scaleMeters = scaleMeters,
            rotationDeg = rotationDeg
        )
        if (separateTargets.isEmpty()) return null
        val flatTarget = separateTargets.flatten()

        val graph = OverpassGraphClient.fetchRoadGraph(flatTarget, scaleMeters, mode)
        val snap = graph?.let { snapStrokesToGraph(it, separateTargets, mode, connectMode) }
            ?: runOsrmFallback(separateTargets, scaleMeters, mode, connectMode)
            ?: return null

        return buildRoutePlan(
            name = name,
            sourceKind = sourceKind,
            sourceText = sourceText,
            pose = Pose(centerLat, centerLon, scaleMeters, rotationDeg),
            mode = mode,
            snap = snap
        )
    }

    fun planRouteAutoFit(
        name: String,
        strokes: List<List<NormPoint>>,
        sourceKind: String,
        sourceText: String,
        centerLat: Double,
        centerLon: Double,
        scaleMeters: Double,
        rotationDeg: Float,
        mode: SpicyTravelMode,
        connectMode: SpicyConnectMode = SpicyConnectMode.PAUSE_JUMP
    ): AutoFitResult? {
        val separateTargets = SpicyGeometry.projectSeparateStrokesToGeo(
            strokes = strokes,
            centerLat = centerLat,
            centerLon = centerLon,
            scaleMeters = scaleMeters,
            rotationDeg = rotationDeg
        )
        if (separateTargets.isEmpty()) return null
        val flatTarget = separateTargets.flatten()

        val graph = OverpassGraphClient.fetchRoadGraph(flatTarget, scaleMeters, mode, extraPadFactor = 0.42)
        if (graph != null) {
            val found = findBestPoseAndSnap(
                graph = graph,
                strokes = strokes,
                centerLat = centerLat,
                centerLon = centerLon,
                scaleMeters = scaleMeters,
                rotationDeg = rotationDeg,
                mode = mode,
                connectMode = connectMode
            )
            if (found != null) {
                val (snap, bestPose, improvedBy) = found
                val mPerDegLon = METERS_PER_DEG_LAT * cos(Math.toRadians(centerLat)).coerceAtLeast(0.1)
                val plan = buildRoutePlan(name, sourceKind, sourceText, bestPose, mode, snap)
                return AutoFitResult(
                    plan = plan,
                    deltaLatM = (bestPose.lat - centerLat) * METERS_PER_DEG_LAT,
                    deltaLonM = (bestPose.lon - centerLon) * mPerDegLon,
                    deltaRotDeg = normalizeRotDeltaDeg(bestPose.rotationDeg - rotationDeg),
                    scaleRatio = bestPose.scaleMeters / scaleMeters.coerceAtLeast(1.0),
                    improvedByPct = improvedBy
                )
            }
        }

        val fallbackSnap = runOsrmFallback(separateTargets, scaleMeters, mode, connectMode) ?: return null
        val pose = Pose(centerLat, centerLon, scaleMeters, rotationDeg)
        return AutoFitResult(
            plan = buildRoutePlan(name, sourceKind, sourceText, pose, mode, fallbackSnap),
            deltaLatM = 0.0,
            deltaLonM = 0.0,
            deltaRotDeg = 0f,
            scaleRatio = 1.0,
            improvedByPct = 0
        )
    }

    private fun runOsrmFallback(
        separateTargets: List<List<GeoCoord>>,
        scaleMeters: Double,
        mode: SpicyTravelMode,
        connectMode: SpicyConnectMode
    ): SnapResult? {
        return if (connectMode == SpicyConnectMode.PAUSE_JUMP && separateTargets.size > 1) {
            val ordered = SpicyGeometry.orderStrokesGreedy(separateTargets)
            val strokes = OverpassGraphClient.fetchOsrmFallbackStrokes(ordered, mode) ?: return null
            val dist = strokes.sumOf { SpicyGeometry.polylineDistanceMeters(it) }
            val sim = SpicyGeometry.computeMultiStrokeSimilarityPct(ordered, strokes, scaleMeters)
            SnapResult(
                routePoints = strokes.flatten(),
                distanceM = dist,
                estimatedDurationSec = estimateDurationSec(dist, mode),
                similarityPct = sim,
                routingSource = "OSRM",
                routeStrokes = strokes,
                targetStrokes = ordered,
                connectMode = if (strokes.size > 1) SpicyConnectMode.PAUSE_JUMP else SpicyConnectMode.CONTINUOUS
            )
        } else {
            val flat = separateTargets.flatten()
            val fallbackPts = OverpassGraphClient.fetchOsrmFallbackRoute(flat, mode) ?: return null
            val dist = SpicyGeometry.polylineDistanceMeters(fallbackPts)
            SnapResult(
                routePoints = fallbackPts,
                distanceM = dist,
                estimatedDurationSec = estimateDurationSec(dist, mode),
                similarityPct = SpicyGeometry.computeSimilarityPct(flat, fallbackPts, scaleMeters),
                routingSource = "OSRM",
                routeStrokes = listOf(fallbackPts),
                targetStrokes = separateTargets,
                connectMode = SpicyConnectMode.CONTINUOUS
            )
        }
    }

    private fun buildRoutePlan(
        name: String,
        sourceKind: String,
        sourceText: String,
        pose: Pose,
        mode: SpicyTravelMode,
        snap: SnapResult
    ): SpicyRoutePlan {
        val tStrokes = snap.targetStrokes.ifEmpty {
            if (snap.routePoints.size >= 2) listOf(snap.routePoints) else emptyList()
        }
        return SpicyRoutePlan(
            id = 0L,
            name = name,
            createdAtMs = System.currentTimeMillis(),
            travelMode = mode,
            sourceKind = sourceKind,
            sourceText = sourceText,
            centerLat = pose.lat,
            centerLon = pose.lon,
            scaleMeters = pose.scaleMeters,
            rotationDeg = pose.rotationDeg,
            targetPoints = if (tStrokes.size == 1) tStrokes[0] else tStrokes.flatten(),
            routePoints = snap.routePoints,
            distanceM = snap.distanceM,
            estimatedDurationSec = snap.estimatedDurationSec,
            similarityPct = snap.similarityPct,
            routingSource = snap.routingSource,
            targetStrokes = tStrokes,
            routeStrokes = snap.routeStrokes,
            connectMode = snap.connectMode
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

    private fun undirectedEdgeKey(a: Long, b: Long): Long {
        val lo = if (a < b) a else b
        val hi = if (a < b) b else a
        return lo * 31_000_003L xor hi * 1_000_003L
    }

    private fun flatDistMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double, mPerDegLon: Double): Double {
        val dy = (lat2 - lat1) * METERS_PER_DEG_LAT
        val dx = (lon2 - lon1) * mPerDegLon
        return hypot(dx, dy)
    }

    private fun pointToSegFastMeters(
        pLat: Double,
        pLon: Double,
        a: GeoCoord,
        b: GeoCoord,
        mPerDegLon: Double
    ): Double {
        val bx = (b.lon - a.lon) * mPerDegLon
        val by = (b.lat - a.lat) * METERS_PER_DEG_LAT
        val px = (pLon - a.lon) * mPerDegLon
        val py = (pLat - a.lat) * METERS_PER_DEG_LAT
        val lenSq = bx * bx + by * by
        if (lenSq < 1e-6) return hypot(px, py)
        val t = ((px * bx + py * by) / lenSq).coerceIn(0.0, 1.0)
        return hypot(px - t * bx, py - t * by)
    }

    private fun normalizeRotDeltaDeg(delta: Float): Float {
        var d = delta % 360f
        if (d > 180f) d -= 360f
        if (d <= -180f) d += 360f
        return d
    }

    private fun normalizeAngle180(deg: Float): Float = normalizeRotDeltaDeg(deg)

    private fun resampleNormPolyline(pts: List<NormPoint>, targetCount: Int): List<NormPoint> {
        if (pts.size < 2 || targetCount <= 2) return pts
        var totalLen = 0.0
        for (i in 0 until pts.size - 1) {
            totalLen += hypot((pts[i + 1].x - pts[i].x).toDouble(), (pts[i + 1].y - pts[i].y).toDouble())
        }
        if (totalLen < 1e-5) return listOf(pts.first())
        val step = totalLen / (targetCount - 1).toDouble()
        val out = ArrayList<NormPoint>(targetCount)
        out.add(pts.first())
        var carry = 0.0
        for (i in 0 until pts.size - 1) {
            val a = pts[i]
            val b = pts[i + 1]
            val segLen = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
            if (segLen < 1e-6) continue
            var d = step - carry
            while (d <= segLen && out.size < targetCount - 1) {
                val t = (d / segLen).toFloat()
                out.add(NormPoint(a.x + (b.x - a.x) * t, a.y + (b.y - a.y) * t))
                d += step
            }
            carry = segLen - (d - step)
        }
        out.add(pts.last())
        return out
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
            val cands = findTopKCandidates(coord, k = 1, maxRadiusM = GRID_CELL_M * 4.5, minSpacingM = 0.0)
            if (cands.isNotEmpty()) return cands[0].first
            var bestId: Long? = null
            var bestDist = Double.POSITIVE_INFINITY
            for (node in graph.nodes.values) {
                val d = flatDistMeters(coord.lat, coord.lon, node.lat, node.lon, mPerDegLon)
                if (d < bestDist) {
                    bestDist = d
                    bestId = node.id
                }
            }
            return bestId
        }

        /**
         * Returns up to [k] candidate `(nodeId, distMeters)` pairs within [maxRadiusM], prioritizing
         * spatial diversity (>= [minSpacingM] apart) or distinct incident OSM way IDs.
         */
        fun findTopKCandidates(
            coord: GeoCoord,
            k: Int,
            maxRadiusM: Double,
            minSpacingM: Double
        ): List<Pair<Long, Double>> {
            val cx0 = floor(coord.lon * mPerDegLon / GRID_CELL_M).toInt()
            val cy0 = floor(coord.lat * METERS_PER_DEG_LAT / GRID_CELL_M).toInt()
            val maxRing = max(1, kotlin.math.ceil(maxRadiusM / GRID_CELL_M).toInt()).coerceAtMost(8)

            val raw = ArrayList<Pair<GraphNode, Double>>(32)
            for (dx in -maxRing..maxRing) {
                for (dy in -maxRing..maxRing) {
                    val list = cells[cellKey(cx0 + dx, cy0 + dy)] ?: continue
                    for (node in list) {
                        val d = flatDistMeters(coord.lat, coord.lon, node.lat, node.lon, mPerDegLon)
                        if (d <= maxRadiusM) {
                            raw.add(node to d)
                        }
                    }
                }
            }
            if (raw.isEmpty()) return emptyList()
            raw.sortBy { it.second }
            if (k <= 1) return listOf(raw[0].first.id to raw[0].second)

            val picked = ArrayList<Pair<GraphNode, Double>>(k)
            val leftovers = ArrayList<Pair<GraphNode, Double>>()
            val wayCache = HashMap<Long, Set<Long>>()
            fun waysOf(id: Long): Set<Long> = wayCache.getOrPut(id) {
                graph.adj[id]?.mapTo(HashSet()) { it.wayId }.orEmpty()
            }

            for (entry in raw) {
                if (picked.size >= k) break
                val node = entry.first
                val tooCloseSameWay = picked.any { (pNode, _) ->
                    val spacing = flatDistMeters(node.lat, node.lon, pNode.lat, pNode.lon, mPerDegLon)
                    if (spacing >= minSpacingM) {
                        false
                    } else {
                        val wA = waysOf(node.id)
                        val wB = waysOf(pNode.id)
                        wA.isNotEmpty() && wB.isNotEmpty() && wA.any { it in wB }
                    }
                }
                if (!tooCloseSameWay) {
                    picked.add(entry)
                } else {
                    leftovers.add(entry)
                }
            }

            for (entry in leftovers) {
                if (picked.size >= k) break
                picked.add(entry)
            }
            return picked.map { it.first.id to it.second }
        }

        private fun cellKey(x: Int, y: Int): Long = (x.toLong() shl 32) xor (y.toLong() and 0xFFFF_FFFFL)
    }

    /** Fast 2D Chamfer (3-4) distance transform over the road graph for pose ranking. */
    private class ChamferGrid private constructor(
        private val minLat: Double,
        private val minLon: Double,
        private val cellSizeM: Double,
        private val mPerDegLon: Double,
        private val width: Int,
        private val height: Int,
        private val distM: FloatArray,
        val dominantGridAngleDeg: Float
    ) {
        fun scorePose(
            normPts: List<NormPoint>,
            centerLat: Double,
            centerLon: Double,
            scaleMeters: Double,
            rotationDeg: Float
        ): Double {
            if (normPts.isEmpty()) return Double.POSITIVE_INFINITY
            val dists = DoubleArray(normPts.size)
            var sum = 0.0
            for (i in normPts.indices) {
                val gc = SpicyGeometry.normToGeo(normPts[i], centerLat, centerLon, scaleMeters, rotationDeg)
                val gx = ((gc.lon - minLon) * mPerDegLon / cellSizeM).toInt()
                val gy = ((gc.lat - minLat) * METERS_PER_DEG_LAT / cellSizeM).toInt()
                val d = if (gx < 0 || gx >= width || gy < 0 || gy >= height) {
                    val cx = gx.coerceIn(0, width - 1)
                    val cy = gy.coerceIn(0, height - 1)
                    val oobDist = hypot((gx - cx).toDouble(), (gy - cy).toDouble()) * cellSizeM
                    distM[cy * width + cx] + oobDist * 1.8 + 40.0
                } else {
                    distM[gy * width + gx].toDouble()
                }
                dists[i] = d
                sum += d
            }
            val mean = sum / normPts.size
            dists.sort()
            val p90Idx = ((dists.size - 1) * 0.90).roundToInt().coerceIn(0, dists.lastIndex)
            return 0.60 * mean + 0.40 * dists[p90Idx]
        }

        companion object {
            fun build(graph: RoadGraph, refLat: Double): ChamferGrid {
                val cosLat = cos(Math.toRadians(refLat)).coerceAtLeast(0.1)
                val mPerDegLon = METERS_PER_DEG_LAT * cosLat

                var minLat = Double.POSITIVE_INFINITY
                var maxLat = Double.NEGATIVE_INFINITY
                var minLon = Double.POSITIVE_INFINITY
                var maxLon = Double.NEGATIVE_INFINITY
                for (n in graph.nodes.values) {
                    if (n.lat < minLat) minLat = n.lat
                    if (n.lat > maxLat) maxLat = n.lat
                    if (n.lon < minLon) minLon = n.lon
                    if (n.lon > maxLon) maxLon = n.lon
                }

                val spanLatM = max(100.0, (maxLat - minLat) * METERS_PER_DEG_LAT)
                val spanLonM = max(100.0, (maxLon - minLon) * mPerDegLon)
                val maxSpan = max(spanLatM, spanLonM)
                val cellSizeM = max(12.0, maxSpan / (CHAMFER_MAX_DIM - 4).toDouble())
                val width = (spanLonM / cellSizeM).toInt().coerceIn(8, CHAMFER_MAX_DIM) + 2
                val height = (spanLatM / cellSizeM).toInt().coerceIn(8, CHAMFER_MAX_DIM) + 2

                val inf = 1e6f
                val grid = FloatArray(width * height) { inf }
                val oriHist = DoubleArray(18) // 5-degree bins modulo 90 degrees
                val oriWeightedSum = DoubleArray(18)

                for ((uId, edges) in graph.adj) {
                    val u = graph.nodes[uId] ?: continue
                    val ux = ((u.lon - minLon) * mPerDegLon / cellSizeM)
                    val uy = ((u.lat - minLat) * METERS_PER_DEG_LAT / cellSizeM)
                    for (e in edges) {
                        if (e.to <= uId) continue // process undirected edge once
                        val v = graph.nodes[e.to] ?: continue
                        val vx = ((v.lon - minLon) * mPerDegLon / cellSizeM)
                        val vy = ((v.lat - minLat) * METERS_PER_DEG_LAT / cellSizeM)

                        val steps = max(1, kotlin.math.ceil(max(abs(vx - ux), abs(vy - uy))).toInt())
                        for (s in 0..steps) {
                            val t = s.toDouble() / steps.toDouble()
                            val px = (ux + (vx - ux) * t).toInt().coerceIn(0, width - 1)
                            val py = (uy + (vy - uy) * t).toInt().coerceIn(0, height - 1)
                            grid[py * width + px] = 0f
                        }

                        val b = SpicyGeometry.fastBearingDeg(u.lat, u.lon, v.lat, v.lon, cosLat)
                        val mod90 = ((b % 90.0) + 90.0) % 90.0
                        val bin = (mod90 / 5.0).toInt().coerceIn(0, 17)
                        oriHist[bin] += e.lengthM
                        oriWeightedSum[bin] += mod90 * e.lengthM
                    }
                }

                // 2-pass Chamfer 3-4 distance transform
                val orth = cellSizeM.toFloat()
                val diag = (cellSizeM * 1.4142).toFloat()
                for (y in 0 until height) {
                    val row = y * width
                    for (x in 0 until width) {
                        var d = grid[row + x]
                        if (x > 0) d = min(d, grid[row + x - 1] + orth)
                        if (y > 0) {
                            val prev = (y - 1) * width
                            d = min(d, grid[prev + x] + orth)
                            if (x > 0) d = min(d, grid[prev + x - 1] + diag)
                            if (x + 1 < width) d = min(d, grid[prev + x + 1] + diag)
                        }
                        grid[row + x] = d
                    }
                }
                for (y in height - 1 downTo 0) {
                    val row = y * width
                    for (x in width - 1 downTo 0) {
                        var d = grid[row + x]
                        if (x + 1 < width) d = min(d, grid[row + x + 1] + orth)
                        if (y + 1 < height) {
                            val next = (y + 1) * width
                            d = min(d, grid[next + x] + orth)
                            if (x > 0) d = min(d, grid[next + x - 1] + diag)
                            if (x + 1 < width) d = min(d, grid[next + x + 1] + diag)
                        }
                        grid[row + x] = d
                    }
                }

                var bestBin = 0
                var bestWeight = -1.0
                for (b in oriHist.indices) {
                    if (oriHist[b] > bestWeight) {
                        bestWeight = oriHist[b]
                        bestBin = b
                    }
                }
                val domAngle = if (oriHist[bestBin] > 0.0) {
                    (oriWeightedSum[bestBin] / oriHist[bestBin]).toFloat()
                } else {
                    (bestBin * 5.0 + 2.5).toFloat()
                }
                return ChamferGrid(minLat, minLon, cellSizeM, mPerDegLon, width, height, grid, domAngle)
            }
        }
    }
}
