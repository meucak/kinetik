package com.kinetik.app

import com.kinetik.app.data.GpxActivityType
import com.kinetik.app.data.GpxExporter
import com.kinetik.app.data.TrackPoint
import com.kinetik.app.data.TripDetail
import com.kinetik.app.data.TripSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

class GpxExporterTest {

    private fun makeSummary(
        id: Long = 42L,
        startedAtMs: Long = 1_767_100_000_000L, // 2025-12-30T13:06:40Z
        title: String = "Morning Ride"
    ) = TripSummary(
        id = id,
        startedAtMs = startedAtMs,
        endedAtMs = startedAtMs + 60_000L,
        durationMs = 60_000L,
        movingDurationMs = 55_000L,
        distanceM = 1200.0,
        avgSpeedKmh = 25.0f,
        maxSpeedKmh = 35.0f,
        isSaved = true,
        title = title,
        pointCount = 3,
        blobBytes = 128
    )

    private fun parseXml(xml: String): Element {
        val factory = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = factory.newDocumentBuilder().parse(InputSource(StringReader(xml)))
        return doc.documentElement
    }

    @Test
    fun toGpxReturnsNullForFewerThanTwoValidPoints() {
        val t0 = 1_767_100_000_000L
        assertNull(GpxExporter.toGpx(TripDetail(makeSummary(), emptyList())))
        assertNull(
            GpxExporter.toGpx(
                TripDetail(
                    makeSummary(),
                    listOf(TrackPoint(t0, 41.0, 29.0, 20f, isMoving = true))
                )
            )
        )
        assertNull(
            GpxExporter.toGpx(
                TripDetail(
                    makeSummary(),
                    listOf(
                        TrackPoint(t0, Double.NaN, 29.0, 20f, isMoving = true),
                        TrackPoint(t0 + 1000L, 95.0, 29.0, 20f, isMoving = true),
                        TrackPoint(0L, 41.0, 29.0, 20f, isMoving = true),
                        TrackPoint(t0 + 2000L, 41.0, 29.0, 20f, isMoving = true)
                    )
                )
            )
        )
    }

    @Test
    fun toGpxProducesValidXmlWithoutElevationAndIgnoresTurkishLocaleDecimalComma() {
        val prevLocale = Locale.getDefault()
        Locale.setDefault(Locale.forLanguageTag("tr-TR"))
        try {
            val t0 = 1_767_100_000_000L
            val points = listOf(
                TrackPoint(t0, 41.012345, 29.123456, 22f, isMoving = true),
                TrackPoint(t0 + 1000L, 41.012445, 29.123556, 24f, isMoving = true),
                TrackPoint(t0 + 2500L, 41.012545, 29.123656, 23f, isMoving = true)
            )
            val detail = TripDetail(makeSummary(title = "SPICY: Aşk & <3 \"Test\""), points)
            val gpx = GpxExporter.toGpx(detail, GpxActivityType.WALKING)
            assertNotNull(gpx)
            gpx!!

            assertFalse("GPX must not include elevation tags", gpx.contains("<ele>"))
            assertTrue(gpx.contains("lat=\"41.012345\" lon=\"29.123456\""))
            assertFalse("Must use decimal dot, never comma", gpx.contains("41,012345"))

            val root = parseXml(gpx)
            assertEquals("gpx", root.localName)
            assertEquals("1.1", root.getAttribute("version"))

            val typeNode = root.getElementsByTagName("type").item(0)
            assertEquals("walking", typeNode.textContent)

            val nameNode = root.getElementsByTagName("name").item(0)
            assertEquals("SPICY: Aşk & <3 \"Test\"", nameNode.textContent)

            val trkSegs = root.getElementsByTagName("trkseg")
            assertEquals(1, trkSegs.length)

            val trkPts = root.getElementsByTagName("trkpt")
            assertEquals(3, trkPts.length)
            val thirdTime = (trkPts.item(2) as Element).getElementsByTagName("time").item(0).textContent
            assertTrue("Expected fractional ISO UTC timestamp, got $thirdTime", thirdTime.endsWith(".500Z"))
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun toGpxSplitsSegmentsOnSignalGapsAndFiltersOutInvalidPoints() {
        val t0 = 1_767_100_000_000L
        val points = listOf(
            TrackPoint(t0, 41.0000, 29.0000, 30f, isMoving = true),
            TrackPoint(t0 + 1000L, 41.0002, 29.0000, 30f, isMoving = true),
            TrackPoint(t0 + 1500L, Double.POSITIVE_INFINITY, 29.0000, 30f, isMoving = true),
            // Gap > 25s and > 250m (e.g. pause-jump or tunnel outage)
            TrackPoint(t0 + 60_000L, 41.0100, 29.0050, 30f, isMoving = true),
            TrackPoint(t0 + 61_000L, 41.0102, 29.0050, 30f, isMoving = true)
        )
        val gpx = GpxExporter.toGpx(TripDetail(makeSummary(), points), GpxActivityType.CYCLING)
        assertNotNull(gpx)
        val root = parseXml(gpx!!)
        assertEquals(2, root.getElementsByTagName("trkseg").length)
        assertEquals(4, root.getElementsByTagName("trkpt").length)
    }

    @Test
    fun toGpxSortsOutOfOrderTimestampsDeterministically() {
        val t0 = 1_767_100_000_000L
        val points = listOf(
            TrackPoint(t0 + 2000L, 41.0004, 29.0000, 20f, isMoving = true),
            TrackPoint(t0, 41.0000, 29.0000, 20f, isMoving = true),
            TrackPoint(t0 + 1000L, 41.0002, 29.0000, 20f, isMoving = true)
        )
        val gpx = GpxExporter.toGpx(TripDetail(makeSummary(), points))
        assertNotNull(gpx)
        val root = parseXml(gpx!!)
        val pts = root.getElementsByTagName("trkpt")
        assertEquals("41.000000", (pts.item(0) as Element).getAttribute("lat"))
        assertEquals("41.000200", (pts.item(1) as Element).getAttribute("lat"))
        assertEquals("41.000400", (pts.item(2) as Element).getAttribute("lat"))
    }

    @Test
    fun escapeXmlStripsIllegalControlCharacters() {
        val escaped = GpxExporter.escapeXml("A\u0000B\u0007C&<>\"'")
        assertEquals("ABC&amp;&lt;&gt;&quot;&apos;", escaped)
    }

    @Test
    fun buildFileNameSanitizesTurkishAndTraversalCharacters() {
        val name = GpxExporter.buildFileName(
            makeSummary(
                startedAtMs = 1_767_100_000_000L, // 2025-12-30 13:06 UTC
                title = "../SPICY: Aşk & Güçlük <3>"
            )
        )
        assertTrue(name.startsWith("kinetik_20251230_1306_"))
        assertTrue(name.endsWith(".gpx"))
        assertFalse(name.contains(".."))
        assertFalse(name.contains("/"))
        assertFalse(name.contains("<"))
        assertTrue(name.contains("spicy_ask_gucluk_3"))
    }

    @Test
    fun buildFileNameHandlesUppercaseTurkishDottedIWithoutCombiningUnderscore() {
        val name = GpxExporter.buildFileName(
            makeSummary(startedAtMs = 1_767_100_000_000L, title = "İstanbul İnişi")
        )
        assertEquals("kinetik_20251230_1306_istanbul_inisi.gpx", name)
    }

    @Test
    fun buildFileNameFallsBackCleanlyWhenTitleBlank() {
        val name = GpxExporter.buildFileName(
            makeSummary(startedAtMs = 0L, id = 7L, title = "   ")
        )
        assertEquals("kinetik_trip_7.gpx", name)
    }
}
