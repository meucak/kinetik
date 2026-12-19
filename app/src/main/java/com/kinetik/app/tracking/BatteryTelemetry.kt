package com.kinetik.app.tracking

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import java.util.Locale
import kotlin.math.roundToInt

object BatteryTelemetry {

    fun readBatteryPercent(context: Context): Int? = runCatching {
        val appCtx = context.applicationContext
        val intent = appCtx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        if (intent != null) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
            if (level >= 0 && scale > 0) {
                return@runCatching ((level * 100f) / scale).roundToInt().coerceIn(0, 100)
            }
        }
        val bm = appCtx.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val cap = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        if (cap != null && cap in 0..100) cap else null
    }.getOrNull()

    fun formatDetail(
        startPct: Int?,
        endPct: Int?,
        durationMs: Long,
        hourUnit: String
    ): String? {
        if (startPct == null && endPct == null) return null
        if (startPct != null && endPct != null) {
            val diff = endPct - startPct
            val diffStr = formatDiff(diff)
            return if (diff < 0 && durationMs >= 5L * 60_000L) {
                val ratePerHour = (-diff).toDouble() / (durationMs / 3_600_000.0)
                String.format(Locale.US, "%d%% → %d%% (%s · %.1f%%/%s)", startPct, endPct, diffStr, ratePerHour, hourUnit)
            } else {
                "$startPct% → $endPct% ($diffStr)"
            }
        }
        return if (startPct != null) {
            "$startPct% → —"
        } else {
            "— → $endPct%"
        }
    }

    fun formatCompact(startPct: Int?, endPct: Int?): String? {
        if (startPct == null && endPct == null) return null
        if (startPct != null && endPct != null) {
            val diffStr = formatDiff(endPct - startPct)
            return "$startPct%→$endPct% ($diffStr)"
        }
        return if (startPct != null) {
            "$startPct%→—"
        } else {
            "—→$endPct%"
        }
    }

    private fun formatDiff(diff: Int): String = when {
        diff > 0 -> "+$diff%"
        diff < 0 -> "$diff%"
        else -> "0%"
    }
}
