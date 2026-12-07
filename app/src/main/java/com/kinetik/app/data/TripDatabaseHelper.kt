package com.kinetik.app.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

object TripSql {
    const val TABLE_TRIPS = "trips"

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
            track_blob BLOB NOT NULL
        )
    """.trimIndent()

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
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Initial schema v1
    }

    companion object {
        private const val DB_NAME = "trips.db"
        private const val DB_VERSION = 1
    }
}
