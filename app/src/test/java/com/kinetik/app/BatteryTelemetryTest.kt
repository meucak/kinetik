package com.kinetik.app

import com.kinetik.app.tracking.BatteryTelemetry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BatteryTelemetryTest {

    @Test
    fun formatDetailShortTripDrainOmitsHourlyRate() {
        assertEquals(
            "92% → 90% (-2%)",
            BatteryTelemetry.formatDetail(92, 90, 4L * 60_000L, "sa")
        )
    }

    @Test
    fun formatDetailLongerTripIncludesHourlyRate() {
        // 30 minutes, 4% drain -> 8.0%/sa
        assertEquals(
            "85% → 81% (-4% · 8.0%/sa)",
            BatteryTelemetry.formatDetail(85, 81, 30L * 60_000L, "sa")
        )
        assertEquals(
            "85% → 81% (-4% · 8.0%/h)",
            BatteryTelemetry.formatDetail(85, 81, 30L * 60_000L, "h")
        )
    }

    @Test
    fun formatDetailZeroAndPositiveDelta() {
        assertEquals(
            "60% → 60% (0%)",
            BatteryTelemetry.formatDetail(60, 60, 45L * 60_000L, "sa")
        )
        assertEquals(
            "40% → 55% (+15%)",
            BatteryTelemetry.formatDetail(40, 55, 60L * 60_000L, "sa")
        )
    }

    @Test
    fun formatDetailPartialAndNull() {
        assertEquals("75% → —", BatteryTelemetry.formatDetail(75, null, 60_000L, "sa"))
        assertEquals("— → 70%", BatteryTelemetry.formatDetail(null, 70, 60_000L, "sa"))
        assertNull(BatteryTelemetry.formatDetail(null, null, 60_000L, "sa"))
    }

    @Test
    fun formatCompactCoversAllCases() {
        assertEquals("92%→88% (-4%)", BatteryTelemetry.formatCompact(92, 88))
        assertEquals("80%→80% (0%)", BatteryTelemetry.formatCompact(80, 80))
        assertEquals("50%→62% (+12%)", BatteryTelemetry.formatCompact(50, 62))
        assertEquals("75%→—", BatteryTelemetry.formatCompact(75, null))
        assertEquals("—→70%", BatteryTelemetry.formatCompact(null, 70))
        assertNull(BatteryTelemetry.formatCompact(null, null))
    }
}
