package com.kinetik.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

object TripSql {
    const val TABLE_TRIPS = "trips"
    const val TABLE_SPICY_ROUTES = "spicy_routes"

    val CREATE_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS trips (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            started_at INTEGER NOT NULL,
            ended_at INTEGER NOT NULL,
            duration_ms INTEGER NOT NULL,
            moving_duration_ms INTEGER NOT NULL,
            distance_m REAL NOT NULL,
            avg_speed_kmh REAL NOT NULL,
            max_speed_kmh REAL NOT NULL,
            is_saved INTEGER NOT NULL DEFAULT 0,
            title TEXT NOT NULL,
            point_count INTEGER NOT NULL,
            track_blob BLOB NOT NULL,
            battery_start INTEGER,
            battery_end INTEGER
        )
    """.trimIndent()

    const val ALTER_ADD_BATTERY_START_SQL = "ALTER TABLE trips ADD COLUMN battery_start INTEGER"
    const val ALTER_ADD_BATTERY_END_SQL = "ALTER TABLE trips ADD COLUMN battery_end INTEGER"

    val CREATE_INDEX_SQL = """
        CREATE INDEX IF NOT EXISTS idx_trips_saved_started
        ON trips(is_saved, started_at DESC, id DESC)
    """.trimIndent()

    val PRUNE_ROLLING_SQL = """
        DELETE FROM trips
        WHERE is_saved = 0
          AND id NOT IN (
              SELECT id FROM trips
              WHERE is_saved = 0
              ORDER BY started_at DESC, id DESC
              LIMIT 3
          )
    """.trimIndent()

    val CREATE_SPICY_TABLE_SQL = """
        CREATE TABLE IF NOT EXISTS spicy_routes (
            id INTEGER PRIMARY KEY AUTOINCREMENT,
            name TEXT NOT NULL,
            created_at INTEGER NOT NULL,
            travel_mode TEXT NOT NULL,
            source_kind TEXT NOT NULL,
            source_text TEXT NOT NULL,
            center_lat REAL NOT NULL,
            center_lon REAL NOT NULL,
            scale_m REAL NOT NULL,
            rotation_deg REAL NOT NULL,
            target_blob BLOB NOT NULL,
            route_blob BLOB NOT NULL,
            distance_m REAL NOT NULL,
            est_duration_sec INTEGER NOT NULL,
            similarity_pct INTEGER NOT NULL,
            routing_source TEXT NOT NULL DEFAULT 'OSM',
            run_count INTEGER NOT NULL DEFAULT 0,
            last_run_at INTEGER
        )
    """.trimIndent()

    val CREATE_SPICY_INDEX_SQL = """
        CREATE INDEX IF NOT EXISTS idx_spicy_created
        ON spicy_routes(created_at DESC, id DESC)
    """.trimIndent()
}

class TripDatabaseHelper(context: Context) :
    SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.rawQuery("PRAGMA auto_vacuum = INCREMENTAL", null).use { it.moveToFirst() }
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(TripSql.CREATE_TABLE_SQL)
        db.execSQL(TripSql.CREATE_INDEX_SQL)
        db.execSQL(TripSql.CREATE_SPICY_TABLE_SQL)
        db.execSQL(TripSql.CREATE_SPICY_INDEX_SQL)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        if (oldVersion < 2) {
            if (!hasColumn(db, TripSql.TABLE_TRIPS, "battery_start")) {
                db.execSQL(TripSql.ALTER_ADD_BATTERY_START_SQL)
            }
            if (!hasColumn(db, TripSql.TABLE_TRIPS, "battery_end")) {
                db.execSQL(TripSql.ALTER_ADD_BATTERY_END_SQL)
            }
        }
        if (oldVersion < 3) {
            db.execSQL(TripSql.CREATE_SPICY_TABLE_SQL)
            db.execSQL(TripSql.CREATE_SPICY_INDEX_SQL)
        }
    }

    private fun hasColumn(db: SQLiteDatabase, tableName: String, columnName: String): Boolean {
        db.rawQuery("PRAGMA table_info($tableName)", null).use { c ->
            val nameIdx = c.getColumnIndex("name")
            while (c.moveToNext()) {
                if (nameIdx >= 0 && c.getString(nameIdx) == columnName) {
                    return true
                }
            }
        }
        return false
    }

    companion object {
        private const val DB_NAME = "trips.db"
        private const val DB_VERSION = 3
    }
}
