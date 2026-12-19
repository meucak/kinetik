package com.kinetik.app.spicy

import com.kinetik.app.data.TripSql
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.sql.DriverManager

class SpicyRoutePersistenceTest {

    @Test
    fun codecRoundTripPreservesCoordinatesWithinOneMeter() {
        val original = listOf(
            GeoCoord(41.008238, 28.978359),
            GeoCoord(41.009112, 28.979421),
            GeoCoord(41.010500, 28.981205),
            GeoCoord(41.008238, 28.978359)
        )
        val encoded = SpicyRouteCodec.encodeCoords(original)
        assertTrue(encoded.isNotEmpty())
        val decoded = SpicyRouteCodec.decodeCoords(encoded)
        assertEquals(original.size, decoded.size)
        for (i in original.indices) {
            assertEquals(original[i].lat, decoded[i].lat, 1e-5)
            assertEquals(original[i].lon, decoded[i].lon, 1e-5)
        }
    }

    @Test
    fun codecV2MultiStrokeRoundTripAndLegacyCompat() {
        val s1 = listOf(GeoCoord(41.000, 29.000), GeoCoord(41.001, 29.000))
        val s2 = listOf(GeoCoord(41.000, 29.003), GeoCoord(41.001, 29.003), GeoCoord(41.002, 29.004))
        val v2Blob = SpicyRouteCodec.encodeStrokes(listOf(s1, s2))
        val decodedStrokes = SpicyRouteCodec.decodeStrokes(v2Blob)
        assertEquals(2, decodedStrokes.size)
        assertEquals(2, decodedStrokes[0].size)
        assertEquals(3, decodedStrokes[1].size)
        assertEquals(s2[2].lon, decodedStrokes[1][2].lon, 1e-5)

        val flattened = SpicyRouteCodec.decodeCoords(v2Blob)
        assertEquals(5, flattened.size)

        // Legacy SPC1 blob decodes as single-stroke list
        val v1Blob = SpicyRouteCodec.encodeCoords(s1)
        val legacyStrokes = SpicyRouteCodec.decodeStrokes(v1Blob)
        assertEquals(1, legacyStrokes.size)
        assertEquals(2, legacyStrokes[0].size)
    }

    @Test
    fun sqliteMigrationV2ToV3PreservesTripsAndSupportsSpicyCrud() {
        DriverManager.getConnection("jdbc:sqlite::memory:").use { conn ->
            conn.createStatement().use { st ->
                st.execute(TripSql.CREATE_TABLE_SQL)
                st.execute(TripSql.CREATE_INDEX_SQL)
                st.execute(
                    """
                    INSERT INTO trips (
                        started_at, ended_at, duration_ms, moving_duration_ms,
                        distance_m, avg_speed_kmh, max_speed_kmh, is_saved,
                        title, point_count, track_blob
                    ) VALUES (1000, 2000, 1000, 1000, 123.0, 10.0, 14.0, 1, 'Existing Trip', 2, X'0102')
                    """.trimIndent()
                )

                // Run v3 migration statements
                st.execute(TripSql.CREATE_SPICY_TABLE_SQL)
                st.execute(TripSql.CREATE_SPICY_INDEX_SQL)

                val tripRs = st.executeQuery("SELECT title FROM trips")
                assertTrue(tripRs.next())
                assertEquals("Existing Trip", tripRs.getString(1))
            }

            val blob = SpicyRouteCodec.encodeCoords(listOf(GeoCoord(41.0, 29.0), GeoCoord(41.001, 29.001)))
            conn.prepareStatement(
                """
                INSERT INTO spicy_routes (
                    name, created_at, travel_mode, source_kind, source_text,
                    center_lat, center_lon, scale_m, rotation_deg,
                    target_blob, route_blob, distance_m, est_duration_sec,
                    similarity_pct, routing_source, run_count
                ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            ).use { ps ->
                ps.setString(1, "Kadikoy Heart")
                ps.setLong(2, 5000L)
                ps.setString(3, "walk")
                ps.setString(4, "text")
                ps.setString(5, "<3")
                ps.setDouble(6, 40.99)
                ps.setDouble(7, 29.02)
                ps.setDouble(8, 600.0)
                ps.setFloat(9, 0f)
                ps.setBytes(10, blob)
                ps.setBytes(11, blob)
                ps.setDouble(12, 850.0)
                ps.setLong(13, 640L)
                ps.setInt(14, 84)
                ps.setString(15, "OSM")
                ps.setInt(16, 0)
                ps.executeUpdate()
            }

            conn.createStatement().use { st ->
                st.execute("UPDATE spicy_routes SET run_count = run_count + 1, last_run_at = 9999")
                val rs = st.executeQuery("SELECT name, travel_mode, similarity_pct, run_count FROM spicy_routes")
                assertTrue(rs.next())
                assertEquals("Kadikoy Heart", rs.getString(1))
                assertEquals("walk", rs.getString(2))
                assertEquals(84, rs.getInt(3))
                assertEquals(1, rs.getInt(4))
            }
        }
    }
}
