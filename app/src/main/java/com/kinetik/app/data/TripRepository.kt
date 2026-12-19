package com.kinetik.app.data

import android.content.ContentValues
import android.content.Context
import android.database.Cursor

class TripRepository(context: Context) {

    private val dbHelper = TripDatabaseHelper(context.applicationContext)

    fun saveFinishedTrip(
        points: List<TrackPoint>,
        startedAtMs: Long,
        endedAtMs: Long,
        durationMs: Long,
        movingDurationMs: Long,
        distanceM: Double,
        avgSpeedKmh: Float,
        maxSpeedKmh: Float,
        defaultTitle: String,
        batteryStartPct: Int? = null,
        batteryEndPct: Int? = null
    ): Long {
        val blob = TrackCodec.encode(points)
        val db = dbHelper.writableDatabase
        var insertedId = -1L
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("started_at", startedAtMs)
                put("ended_at", endedAtMs)
                put("duration_ms", durationMs)
                put("moving_duration_ms", movingDurationMs)
                put("distance_m", distanceM)
                put("avg_speed_kmh", avgSpeedKmh)
                put("max_speed_kmh", maxSpeedKmh)
                put("is_saved", 0)
                put("title", defaultTitle)
                put("point_count", points.size)
                put("track_blob", blob)
                if (batteryStartPct != null) put("battery_start", batteryStartPct) else putNull("battery_start")
                if (batteryEndPct != null) put("battery_end", batteryEndPct) else putNull("battery_end")
            }
            insertedId = db.insertOrThrow(TripSql.TABLE_TRIPS, null, cv)
            db.execSQL(TripSql.PRUNE_ROLLING_SQL)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        incrementalVacuum()
        return insertedId
    }

    fun getRecentTrips(): List<TripSummary> = querySummaries(savedFlag = 0, limit = 3)

    fun getFlightReports(): List<TripSummary> = querySummaries(savedFlag = 1, limit = null)

    fun getLatestTripId(): Long? {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT id FROM trips ORDER BY started_at DESC, id DESC LIMIT 1",
            null
        ).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else null
        }
    }

    fun getTripDetail(id: Long): TripDetail? {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            """
            SELECT id, started_at, ended_at, duration_ms, moving_duration_ms,
                   distance_m, avg_speed_kmh, max_speed_kmh, is_saved,
                   title, point_count, LENGTH(track_blob),
                   battery_start, battery_end, track_blob
            FROM trips WHERE id = ?
            """.trimIndent(),
            arrayOf(id.toString())
        ).use { c ->
            if (!c.moveToFirst()) return null
            val summary = cursorToSummary(c)
            val blob = c.getBlob(14)
            val points = TrackCodec.decode(blob)
            return TripDetail(summary, points)
        }
    }

    fun setFlightReport(id: Long, saved: Boolean, customTitle: String? = null) {
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("is_saved", if (saved) 1 else 0)
                if (!customTitle.isNullOrBlank()) {
                    put("title", customTitle.trim())
                }
            }
            db.update(TripSql.TABLE_TRIPS, cv, "id = ?", arrayOf(id.toString()))
            if (!saved) {
                db.execSQL(TripSql.PRUNE_ROLLING_SQL)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        if (!saved) incrementalVacuum()
    }

    fun updateTripTrack(id: Long, points: List<TrackPoint>, distanceM: Double, avgSpeedKmh: Float) {
        val blob = TrackCodec.encode(points)
        val db = dbHelper.writableDatabase
        db.beginTransaction()
        try {
            val cv = ContentValues().apply {
                put("distance_m", distanceM)
                put("avg_speed_kmh", avgSpeedKmh)
                put("point_count", points.size)
                put("track_blob", blob)
            }
            db.update(TripSql.TABLE_TRIPS, cv, "id = ?", arrayOf(id.toString()))
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        incrementalVacuum()
    }

    fun deleteTrip(id: Long) {
        val db = dbHelper.writableDatabase
        db.delete(TripSql.TABLE_TRIPS, "id = ?", arrayOf(id.toString()))
        incrementalVacuum()
    }

    fun getFlightReportsStorageBytes(): Long {
        val db = dbHelper.readableDatabase
        db.rawQuery(
            "SELECT COALESCE(SUM(LENGTH(track_blob)), 0) FROM trips WHERE is_saved = 1",
            null
        ).use { c ->
            return if (c.moveToFirst()) c.getLong(0) else 0L
        }
    }

    private fun querySummaries(savedFlag: Int, limit: Int?): List<TripSummary> {
        val db = dbHelper.readableDatabase
        val limitClause = if (limit != null) " LIMIT $limit" else ""
        val list = ArrayList<TripSummary>()
        db.rawQuery(
            """
            SELECT id, started_at, ended_at, duration_ms, moving_duration_ms,
                   distance_m, avg_speed_kmh, max_speed_kmh, is_saved,
                   title, point_count, LENGTH(track_blob),
                   battery_start, battery_end
            FROM trips
            WHERE is_saved = ?
            ORDER BY started_at DESC, id DESC$limitClause
            """.trimIndent(),
            arrayOf(savedFlag.toString())
        ).use { c ->
            while (c.moveToNext()) {
                list.add(cursorToSummary(c))
            }
        }
        return list
    }

    private fun cursorToSummary(c: Cursor): TripSummary =
        TripSummary(
            id = c.getLong(0),
            startedAtMs = c.getLong(1),
            endedAtMs = c.getLong(2),
            durationMs = c.getLong(3),
            movingDurationMs = c.getLong(4),
            distanceM = c.getDouble(5),
            avgSpeedKmh = c.getFloat(6),
            maxSpeedKmh = c.getFloat(7),
            isSaved = c.getInt(8) != 0,
            title = c.getString(9),
            pointCount = c.getInt(10),
            blobBytes = c.getInt(11),
            batteryStartPct = if (c.isNull(12)) null else c.getInt(12),
            batteryEndPct = if (c.isNull(13)) null else c.getInt(13)
        )

    private fun incrementalVacuum() {
        runCatching {
            dbHelper.writableDatabase.rawQuery("PRAGMA incremental_vacuum(64)", null).use {
                it.moveToFirst()
            }
        }
    }
}
