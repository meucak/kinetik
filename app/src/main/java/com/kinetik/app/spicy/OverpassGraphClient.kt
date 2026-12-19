package com.kinetik.app.spicy

import com.kinetik.app.tracking.RouteGapResolver
import com.kinetik.app.tracking.SpeedFilter
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.Locale
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

data class GraphNode(
    val id: Long,
    val lat: Double,
    val lon: Double
)

data class GraphEdge(
    val to: Long,
    val lengthM: Double,
    val modeMultiplier: Double,
    val wayId: Long
)

data class RoadGraph(
    val nodes: Map<Long, GraphNode>,
    val adj: Map<Long, List<GraphEdge>>
)

object OverpassGraphClient {
    private const val HTTP_TIMEOUT_MS = 20_000
    private const val CACHE_TTL_MS = 15L * 60L * 1000L
    private const val MAX_SYNTHETIC_NODES = 6_000
    private const val METERS_PER_DEG_LAT = 111_320.0
    private const val USER_AGENT = "Kinetik/1.4 (Android)"

    private val OVERPASS_MIRRORS = listOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter"
    )

    private data class CachedGraph(
        val mode: SpicyTravelMode,
        val s: Double,
        val w: Double,
        val n: Double,
        val e: Double,
        val fetchedAtMs: Long,
        val graph: RoadGraph
    )

    private var cachedGraph: CachedGraph? = null

    @Synchronized
    fun clearCache() {
        cachedGraph = null
    }

    @Synchronized
    private fun getCachedCovering(
        mode: SpicyTravelMode,
        s: Double,
        w: Double,
        n: Double,
        e: Double,
        nowMs: Long
    ): RoadGraph? {
        val c = cachedGraph ?: return null
        if (c.mode != mode || (nowMs - c.fetchedAtMs) > CACHE_TTL_MS) return null
        return if (c.s <= s && c.w <= w && c.n >= n && c.e >= e) c.graph else null
    }

    @Synchronized
    private fun putCached(
        mode: SpicyTravelMode,
        s: Double,
        w: Double,
        n: Double,
        e: Double,
        graph: RoadGraph,
        nowMs: Long
    ) {
        cachedGraph = CachedGraph(mode, s, w, n, e, nowMs, graph)
    }

    private val WALK_FORBIDDEN = setOf(
        "motorway", "motorway_link", "trunk", "trunk_link",
        "bus_guideway", "raceway", "construction", "proposed", "abandoned"
    )

    private val BIKE_FORBIDDEN = setOf(
        "motorway", "motorway_link", "trunk", "trunk_link",
        "steps", "corridor", "construction", "proposed", "abandoned"
    )

    fun edgeMultiplier(
        highway: String,
        tags: Map<String, String>,
        mode: SpicyTravelMode
    ): Double? {
        val hw = highway.lowercase(Locale.US)
        if (tags["access"]?.lowercase(Locale.US) == "private") return null

        return when (mode) {
            SpicyTravelMode.WALK -> {
                if (hw in WALK_FORBIDDEN) return null
                if (tags["foot"]?.lowercase(Locale.US) == "no") return null
                when (hw) {
                    "footway", "pedestrian", "path", "living_street", "residential", "unclassified" -> 1.0
                    "cycleway" -> 1.05
                    "service", "track", "tertiary", "tertiary_link", "steps" -> 1.15
                    "secondary", "secondary_link" -> 1.40
                    "primary", "primary_link" -> 1.75
                    else -> 1.25
                }
            }
            SpicyTravelMode.BIKE -> {
                if (hw in BIKE_FORBIDDEN) return null
                if (tags["bicycle"]?.lowercase(Locale.US) == "no") return null
                val bikeTag = tags["bicycle"]?.lowercase(Locale.US)
                when (hw) {
                    "cycleway" -> 0.92
                    "residential", "living_street", "unclassified", "path", "track", "tertiary", "tertiary_link" -> 1.0
                    "service", "secondary", "secondary_link" -> 1.22
                    "footway", "pedestrian" -> if (bikeTag in setOf("yes", "designated", "permissive")) 1.08 else 1.70
                    "primary", "primary_link" -> 1.60
                    else -> 1.25
                }
            }
        }
    }

    fun parseOverpassJson(json: String, mode: SpicyTravelMode): RoadGraph {
        val root = JSONObject(json)
        val elements = root.optJSONArray("elements") ?: return RoadGraph(emptyMap(), emptyMap())

        val nodes = HashMap<Long, GraphNode>(elements.length())
        val adj = HashMap<Long, MutableList<GraphEdge>>()

        // First pass: nodes
        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            if (el.optString("type") == "node") {
                val id = el.optLong("id")
                val lat = el.optDouble("lat", Double.NaN)
                val lon = el.optDouble("lon", Double.NaN)
                if (lat.isFinite() && lon.isFinite()) {
                    nodes[id] = GraphNode(id, lat, lon)
                }
            }
        }

        // Second pass: ways
        for (i in 0 until elements.length()) {
            val el = elements.optJSONObject(i) ?: continue
            if (el.optString("type") != "way") continue
            val tagsObj = el.optJSONObject("tags") ?: continue
            val highway = tagsObj.optString("highway", "")
            if (highway.isBlank()) continue

            val tags = HashMap<String, String>()
            val keys = tagsObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                tags[k] = tagsObj.optString(k, "")
            }

            val mult = edgeMultiplier(highway, tags, mode) ?: continue
            val wayId = el.optLong("id")
            val nds = el.optJSONArray("nodes") ?: continue
            val oneway = tags["oneway"]?.lowercase(Locale.US)
            val onewayBike = tags["oneway:bicycle"]?.lowercase(Locale.US)
            val isBikeOneWay = mode == SpicyTravelMode.BIKE &&
                (oneway == "yes" || oneway == "1" || oneway == "true") &&
                onewayBike != "no"
            val reverseMult = if (isBikeOneWay) mult * 2.8 else mult

            for (j in 0 until nds.length() - 1) {
                val uId = nds.optLong(j)
                val vId = nds.optLong(j + 1)
                if (uId == vId) continue
                val u = nodes[uId] ?: continue
                val v = nodes[vId] ?: continue
                val len = SpeedFilter.haversineMeters(u.lat, u.lon, v.lat, v.lon)
                if (len < 0.2) continue
                adj.getOrPut(uId) { ArrayList(2) }.add(GraphEdge(vId, len, mult, wayId))
                adj.getOrPut(vId) { ArrayList(2) }.add(GraphEdge(uId, len, reverseMult, wayId))
            }
        }

        val usedNodes = nodes.filterKeys { adj.containsKey(it) }
        return RoadGraph(usedNodes, adj)
    }

    /**
     * Subdivides long street edges into segments of at most [maxEdgeLenM] so shapes can
     * snap mid-block rather than jumping exclusively between intersections.
     * Shares synthetic node IDs across bidirectional pairs while preserving directional multipliers.
     */
    fun subdivideLongEdges(graph: RoadGraph, maxEdgeLenM: Double = 35.0): RoadGraph {
        if (graph.nodes.isEmpty() || graph.adj.isEmpty()) return graph
        val step = if (graph.nodes.size > 4_000) max(maxEdgeLenM, 60.0) else maxEdgeLenM.coerceAtLeast(15.0)

        val newNodes = HashMap<Long, GraphNode>(graph.nodes.size + 512)
        newNodes.putAll(graph.nodes)
        val newAdj = HashMap<Long, MutableList<GraphEdge>>(graph.adj.size + 512)

        // Map (min(u,v), max(u,v), wayId) -> list of synthetic intermediate node IDs in (min -> max) order
        val chainCache = HashMap<Triple<Long, Long, Long>, List<Long>>()
        var nextSyntheticId = -1L
        var addedNodes = 0

        for ((uId, edges) in graph.adj) {
            val uNode = graph.nodes[uId] ?: continue
            val outList = newAdj.getOrPut(uId) { ArrayList(edges.size) }
            for (edge in edges) {
                val vId = edge.to
                val vNode = graph.nodes[vId] ?: continue
                if (edge.lengthM <= step * 1.25 || (addedNodes >= MAX_SYNTHETIC_NODES && !chainCache.containsKey(
                        Triple(min(uId, vId), max(uId, vId), edge.wayId)
                    ))
                ) {
                    outList.add(edge)
                    continue
                }

                val lo = min(uId, vId)
                val hi = max(uId, vId)
                val key = Triple(lo, hi, edge.wayId)
                val forwardIsLoToHi = uId == lo

                var midIds = chainCache[key]
                if (midIds == null) {
                    val loNode = if (forwardIsLoToHi) uNode else vNode
                    val hiNode = if (forwardIsLoToHi) vNode else uNode
                    val parts = ceil(edge.lengthM / step).toInt().coerceAtLeast(2)
                    val remainingBudget = MAX_SYNTHETIC_NODES - addedNodes
                    if (parts - 1 > remainingBudget) {
                        outList.add(edge)
                        continue
                    }
                    val created = ArrayList<Long>(parts - 1)
                    for (k in 1 until parts) {
                        val t = k.toDouble() / parts.toDouble()
                        val sid = nextSyntheticId--
                        newNodes[sid] = GraphNode(
                            id = sid,
                            lat = loNode.lat + (hiNode.lat - loNode.lat) * t,
                            lon = loNode.lon + (hiNode.lon - loNode.lon) * t
                        )
                        created.add(sid)
                        addedNodes++
                    }
                    chainCache[key] = created
                    midIds = created
                }

                val orderedMids = if (forwardIsLoToHi) midIds else midIds.asReversed()
                val segLen = edge.lengthM / (orderedMids.size + 1).toDouble()
                val firstMid = orderedMids.first()
                outList.add(GraphEdge(firstMid, segLen, edge.modeMultiplier, edge.wayId))

                for (idx in 0 until orderedMids.size - 1) {
                    val a = orderedMids[idx]
                    val b = orderedMids[idx + 1]
                    newAdj.getOrPut(a) { ArrayList(2) }.add(GraphEdge(b, segLen, edge.modeMultiplier, edge.wayId))
                }
                val lastMid = orderedMids.last()
                newAdj.getOrPut(lastMid) { ArrayList(2) }.add(GraphEdge(vId, segLen, edge.modeMultiplier, edge.wayId))
            }
        }
        return RoadGraph(newNodes, newAdj)
    }

    fun fetchRoadGraph(
        targetPoints: List<GeoCoord>,
        scaleMeters: Double,
        mode: SpicyTravelMode,
        extraPadFactor: Double = 0.35
    ): RoadGraph? {
        if (targetPoints.isEmpty()) return null
        var minLat = Double.POSITIVE_INFINITY
        var maxLat = Double.NEGATIVE_INFINITY
        var minLon = Double.POSITIVE_INFINITY
        var maxLon = Double.NEGATIVE_INFINITY
        for (p in targetPoints) {
            if (p.lat < minLat) minLat = p.lat
            if (p.lat > maxLat) maxLat = p.lat
            if (p.lon < minLon) minLon = p.lon
            if (p.lon > maxLon) maxLon = p.lon
        }

        val midLat = 0.5 * (minLat + maxLat)
        val reqPadM = max(180.0, scaleMeters * 0.20)
        val reqDLat = reqPadM / METERS_PER_DEG_LAT
        val reqDLon = reqPadM / (METERS_PER_DEG_LAT * cos(Math.toRadians(midLat)).coerceAtLeast(0.1))

        val nowMs = System.currentTimeMillis()
        getCachedCovering(
            mode,
            minLat - reqDLat,
            minLon - reqDLon,
            maxLat + reqDLat,
            maxLon + reqDLon,
            nowMs
        )?.let { return it }

        val padM = max(240.0, scaleMeters * extraPadFactor.coerceAtLeast(0.25))
        val dLat = padM / METERS_PER_DEG_LAT
        val dLon = padM / (METERS_PER_DEG_LAT * cos(Math.toRadians(midLat)).coerceAtLeast(0.1))

        val s = minLat - dLat
        val w = minLon - dLon
        val n = maxLat + dLat
        val e = maxLon + dLon

        val query = String.format(
            Locale.US,
            "[out:json][timeout:20];way[\"highway\"](%.6f,%.6f,%.6f,%.6f);(._;>;);out body;",
            s, w, n, e
        )
        val body = "data=" + URLEncoder.encode(query, "UTF-8")

        for (mirror in OVERPASS_MIRRORS) {
            val resp = httpPost(mirror, body) ?: continue
            val graph = runCatching { parseOverpassJson(resp, mode) }.getOrNull()
            if (graph != null && graph.nodes.size >= 4) {
                putCached(mode, s, w, n, e, graph, System.currentTimeMillis())
                return graph
            }
        }
        return null
    }

    fun fetchOsrmFallbackStrokes(
        strokes: List<List<GeoCoord>>,
        mode: SpicyTravelMode
    ): List<List<GeoCoord>>? {
        val valid = strokes.filter { it.size >= 2 }
        if (valid.isEmpty()) return null
        if (valid.size > 6) {
            val single = fetchOsrmFallbackRoute(valid.flatten(), mode) ?: return null
            return listOf(single)
        }
        val out = ArrayList<List<GeoCoord>>(valid.size)
        for (st in valid) {
            val snapped = fetchOsrmFallbackRoute(st, mode)
            if (snapped != null && snapped.size >= 2) {
                out.add(snapped)
            }
        }
        return if (out.isEmpty()) null else out
    }

    fun fetchOsrmFallbackRoute(
        targetPoints: List<GeoCoord>,
        mode: SpicyTravelMode
    ): List<GeoCoord>? {
        if (targetPoints.size < 2) return null
        val sampled = sampleUpTo(targetPoints, 24)
        val coordsParam = sampled.joinToString(";") {
            String.format(Locale.US, "%.6f,%.6f", it.lon, it.lat)
        }

        val urls = when (mode) {
            SpicyTravelMode.WALK -> listOf(
                "https://routing.openstreetmap.de/routed-foot/route/v1/foot/$coordsParam?overview=full&geometries=geojson",
                "https://router.project-osrm.org/route/v1/driving/$coordsParam?overview=full&geometries=geojson"
            )
            SpicyTravelMode.BIKE -> listOf(
                "https://routing.openstreetmap.de/routed-bike/route/v1/bike/$coordsParam?overview=full&geometries=geojson",
                "https://router.project-osrm.org/route/v1/driving/$coordsParam?overview=full&geometries=geojson"
            )
        }

        for (url in urls) {
            val resp = httpGet(url) ?: continue
            val latLons = runCatching { RouteGapResolver.parseOsrmCoordinates(resp, "routes") }.getOrNull()
            if (!latLons.isNullOrEmpty() && latLons.size >= 2) {
                return latLons.map { GeoCoord(it.first, it.second) }
            }
        }
        return null
    }

    private fun sampleUpTo(points: List<GeoCoord>, maxCount: Int): List<GeoCoord> {
        if (points.size <= maxCount) return points
        val out = ArrayList<GeoCoord>(maxCount)
        val step = (points.size - 1).toDouble() / (maxCount - 1).toDouble()
        for (i in 0 until maxCount) {
            out.add(points[(i * step).roundToInt().coerceIn(0, points.size - 1)])
        }
        return out
    }

    private fun httpPost(urlStr: String, formBody: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = HTTP_TIMEOUT_MS
                readTimeout = HTTP_TIMEOUT_MS
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            }
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(formBody) }
            if (conn.responseCode !in 200..299) return null
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun httpGet(urlStr: String): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
                connectTimeout = HTTP_TIMEOUT_MS
                readTimeout = HTTP_TIMEOUT_MS
                requestMethod = "GET"
                setRequestProperty("User-Agent", USER_AGENT)
            }
            if (conn.responseCode !in 200..299) return null
            BufferedReader(InputStreamReader(conn.inputStream, Charsets.UTF_8)).use { it.readText() }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
