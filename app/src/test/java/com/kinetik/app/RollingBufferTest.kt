package com.kinetik.app.data

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.sql.Connection
import java.sql.DriverManager

class RollingBufferTest {

    private lateinit var conn: Connection

    @Before
    fun setup() {
        conn = DriverManager.getConnection("jdbc:sqlite::memory:")
        conn.createStatement().use { st ->
            st.execute(TripSql.CREATE_TABLE_SQL)
            st.execute(TripSql.CREATE_INDEX_SQL)
        }
    }

    @After
    fun teardown() {
        conn.close()
    }

    private fun insertTrip(startedAt: Long, title: String, isSaved: Int = 0): Long {
        conn.prepareStatement(
            """
            INSERT INTO trips (
                started_at, ended_at, duration_ms, moving_duration_ms,
                distance_m, avg_speed_kmh, max_speed_kmh, is_saved,
                title, point_count, track_blob
            ) VALUES (?, ?, 60000, 55000, 1200.0, 18.5, 29.0, ?, ?, 10, X'0102')
            """.trimIndent()
        ).use { ps ->
            ps.setLong(1, startedAt)
            ps.setLong(2, startedAt + 60_000L)
            ps.setInt(3, isSaved)
            ps.setString(4, title)
            ps.executeUpdate()
        }
        conn.createStatement().use { st ->
            st.execute(TripSql.PRUNE_ROLLING_SQL)
            val rs = st.executeQuery("SELECT last_insert_rowid()")
            rs.next()
            return rs.getLong(1)
        }
    }

    private fun queryTitles(savedFilter: Int): List<String> {
        val list = ArrayList<String>()
        conn.prepareStatement("SELECT title FROM trips WHERE is_saved = ? ORDER BY started_at DESC, id DESC").use { ps ->
            ps.setInt(1, savedFilter)
            val rs = ps.executeQuery()
            while (rs.next()) list.add(rs.getString(1))
        }
        return list
    }

    @Test
    fun insertingFiveUnsavedTripsRetainsOnlyThreeNewest() {
        for (i in 1..5) {
            insertTrip(i * 100_000L, "Trip $i")
        }
        val recent = queryTitles(0)
        assertEquals(listOf("Trip 5", "Trip 4", "Trip 3"), recent)
        assertEquals(emptyList<String>(), queryTitles(1))
    }

    @Test
    fun savingFlightReportProtectsItFromRollingEviction() {
        insertTrip(100_000L, "Trip 1")
        val id2 = insertTrip(200_000L, "Trip 2")
        // Promote Trip 2 to Flight Report
        conn.prepareStatement("UPDATE trips SET is_saved = 1 WHERE id = ?").use { ps ->
            ps.setLong(1, id2)
            ps.executeUpdate()
        }

        // Insert 3 more unsaved trips
        insertTrip(300_000L, "Trip 3")
        insertTrip(400_000L, "Trip 4")
        insertTrip(500_000L, "Trip 5")

        assertEquals(listOf("Trip 2"), queryTitles(1))
        assertEquals(listOf("Trip 5", "Trip 4", "Trip 3"), queryTitles(0))
    }

    @Test
    fun unsavingFlightReportEnforcesRollingThreeLimit() {
        val id1 = insertTrip(100_000L, "Old Saved", isSaved = 1)
        insertTrip(200_000L, "Recent A")
        insertTrip(300_000L, "Recent B")
        insertTrip(400_000L, "Recent C")

        // Unsave Old Saved -> now 4 unsaved rows exist -> prune removes Old Saved
        conn.prepareStatement("UPDATE trips SET is_saved = 0 WHERE id = ?").use { ps ->
            ps.setLong(1, id1)
            ps.executeUpdate()
        }
        conn.createStatement().use { it.execute(TripSql.PRUNE_ROLLING_SQL) }

        assertEquals(listOf("Recent C", "Recent B", "Recent A"), queryTitles(0))
        assertEquals(emptyList<String>(), queryTitles(1))
    }

    @Test
    fun schemaMigrationAddsBatteryColumnsAndPreservesExistingRows() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { legacyConn ->
            legacyConn.createStatement().use { st ->
                st.execute(
                    """
                    CREATE TABLE trips (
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
                )
                st.execute(
                    """
                    INSERT INTO trips (
                        started_at, ended_at, duration_ms, moving_duration_ms,
                        distance_m, avg_speed_kmh, max_speed_kmh, is_saved,
                        title, point_count, track_blob
                    ) VALUES (1000, 2000, 1000, 1000, 100.0, 10.0, 15.0, 0, 'Legacy', 2, X'0102')
                    """.trimIndent()
                )
                st.execute(TripSql.ALTER_ADD_BATTERY_START_SQL)
                st.execute(TripSql.ALTER_ADD_BATTERY_END_SQL)
                st.execute(
                    """
                    INSERT INTO trips (
                        started_at, ended_at, duration_ms, moving_duration_ms,
                        distance_m, avg_speed_kmh, max_speed_kmh, is_saved,
                        title, point_count, track_blob, battery_start, battery_end
                    ) VALUES (3000, 4000, 1000, 1000, 200.0, 12.0, 18.0, 0, 'WithBattery', 2, X'0102', 88, 83)
                    """.trimIndent()
                )
                val rs = st.executeQuery(
                    "SELECT title, battery_start, battery_end FROM trips ORDER BY started_at ASC"
                )
                rs.next()
                assertEquals("Legacy", rs.getString(1))
                assertNull(rs.getObject(2))
                assertNull(rs.getObject(3))

                rs.next()
                assertEquals("WithBattery", rs.getString(1))
                assertEquals(88, rs.getInt(2))
                assertEquals(83, rs.getInt(3))
            }
        }
    }
}
