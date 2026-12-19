package com.kinetik.app.spicy

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import com.kinetik.app.data.TripDatabaseHelper
import com.kinetik.app.data.TripSql

class SpicyRouteRepository(context: Context) {

    private val dbHelper = TripDatabaseHelper(context.applicationContext)

    fun saveRoute(plan: SpicyRoutePlan): Long {
        val db = dbHelper.writableDatabase
        val cv = ContentValues().apply {
            put("name", plan.name.trim())
            put("created_at", plan.createdAtMs)
            put("travel_mode", plan.travelMode.key)
            put("source_kind", plan.sourceKind)
            put("source_text", plan.sourceText)
            put("center_lat", plan.centerLat)
            put("center_lon", plan.centerLon)
            put("scale_m", plan.scaleMeters)
            put("rotation_deg", plan.rotationDeg)
            val targetStrokes = plan.targetStrokes.ifEmpty {
                if (plan.targetPoints.size >= 2) listOf(plan.targetPoints) else emptyList()
            }
            val routeStrokes = plan.routeStrokes.ifEmpty {
                if (plan.routePoints.size >= 2) listOf(plan.routePoints) else emptyList()
            }
            put("target_blob", SpicyRouteCodec.encodeStrokes(targetStrokes))
            put("route_blob", SpicyRouteCodec.encodeStrokes(routeStrokes))
            put("distance_m", plan.distanceM)
            put("est_duration_sec", plan.estimatedDurationSec)
            put("similarity_pct", plan.similarityPct)
            put("routing_source", plan.routingSource)
            put("run_count", plan.runCount)
            if (plan.lastRunAtMs != null) put("last_run_at", plan.lastRunAtMs) else putNull("last_run_at")
        }
        return db.insertOrThrow(TripSql.TABLE_SPICY_ROUTES, null, cv)
    }

    fun getAllRoutes(): List<SpicyRoutePlan> {
        val db = dbHelper.readableDatabase
        val list = ArrayList<SpicyRoutePlan>()
        db.rawQuery(
            """
            SELECT id, name, created_at, travel_mode, source_kind, source_text,
                   center_lat, center_lon, scale_m, rotation_deg,
                   target_blob, route_blob, distance_m, est_duration_sec,
                   similarity_pct, routing_source, run_count, last_run_at
            FROM ${TripSql.TABLE_SPICY_ROUTES}
            ORDER BY created_at DESC, id DESC
            """.trimIndent(),
            null
        ).use { c ->
            while (c.moveToNext()) {
                list.add(cursorToPlan(c))
            }
        }
        return list
    }

    fun getRouteById(id: Long): SpicyRoutePlan? {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT id, name, created_at, travel_mode, source_kind, source_text,
                   center_lat, center_lon, scale_m, rotation_deg,
                   target_blob, route_blob, distance_m, est_duration_sec,
                   similarity_pct, routing_source, run_count, last_run_at
            FROM ${TripSql.TABLE_SPICY_ROUTES}
            WHERE id = ?
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { c ->
            return if (c.moveToFirst()) cursorToPlan(c) else null
        }
    }

    fun deleteRoute(id: Long) {
        val db = dbHelper.writableDatabase
        db.delete(TripSql.TABLE_SPICY_ROUTES, "id = ?", arrayOf(id.toString()))
    }

    fun recordRun(id: Long, nowMs: Long = System.currentTimeMillis()) {
        val db = dbHelper.writableDatabase
        db.execSQL(
            "UPDATE ${TripSql.TABLE_SPICY_ROUTES} SET run_count = run_count + 1, last_run_at = ? WHERE id = ?",
            arrayOf(nowMs, id)
        )
    }

    fun getRouteCount(): Int {
        val db = dbHelper.readableDatabase
        db.rawQuery("SELECT COUNT(*) FROM ${TripSql.TABLE_SPICY_ROUTES}", null).use { c ->
            return if (c.moveToFirst()) c.getInt(0) else 0
        }
    }

    private fun cursorToPlan(c: Cursor): SpicyRoutePlan {
        val targetStrokes = runCatching { SpicyRouteCodec.decodeStrokes(c.getBlob(10)) }.getOrDefault(emptyList())
        val routeStrokes = runCatching { SpicyRouteCodec.decodeStrokes(c.getBlob(11)) }.getOrDefault(emptyList())
        val targetPoints = if (targetStrokes.size == 1) targetStrokes[0] else targetStrokes.flatten()
        val routePoints = if (routeStrokes.size == 1) routeStrokes[0] else routeStrokes.flatten()
        return SpicyRoutePlan(
            id = c.getLong(0),
            name = c.getString(1),
            createdAtMs = c.getLong(2),
            travelMode = SpicyTravelMode.fromKey(c.getString(3)),
            sourceKind = c.getString(4),
            sourceText = c.getString(5),
            centerLat = c.getDouble(6),
            centerLon = c.getDouble(7),
            scaleMeters = c.getDouble(8),
            rotationDeg = c.getFloat(9),
            targetPoints = targetPoints,
            routePoints = routePoints,
            distanceM = c.getDouble(12),
            estimatedDurationSec = c.getLong(13),
            similarityPct = c.getInt(14),
            routingSource = c.getString(15) ?: "OSM",
            runCount = c.getInt(16),
            lastRunAtMs = if (c.isNull(17)) null else c.getLong(17),
            targetStrokes = targetStrokes,
            routeStrokes = routeStrokes,
            connectMode = if (routeStrokes.size > 1) SpicyConnectMode.PAUSE_JUMP else SpicyConnectMode.CONTINUOUS
        )
    }
}
