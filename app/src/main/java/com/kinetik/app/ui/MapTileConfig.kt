package com.kinetik.app.ui

import android.content.Context
import android.graphics.ColorMatrixColorFilter
import androidx.core.content.ContextCompat
import com.kinetik.app.R
import com.kinetik.app.data.MapStyle
import org.osmdroid.tileprovider.tilesource.XYTileSource
import org.osmdroid.views.MapView
import java.io.File

object MapTileConfig {
    const val MAX_CACHE_BYTES = 25L * 1024L * 1024L
    const val TRIM_CACHE_BYTES = 20L * 1024L * 1024L

    val OSM_STANDARD = XYTileSource(
        "OSM_Standard",
        1,
        19,
        256,
        ".png",
        arrayOf("https://tile.openstreetmap.org/")
    )

    val OPEN_TOPO = XYTileSource(
        "OpenTopoMap",
        1,
        17,
        256,
        ".png",
        arrayOf(
            "https://a.tile.opentopomap.org/",
            "https://b.tile.opentopomap.org/",
            "https://c.tile.opentopomap.org/"
        )
    )

    // Hue-preserving invert + 180-degree hue rotation matrix (Rec.709 luminance weights)
    val DARK_OLED_FILTER = ColorMatrixColorFilter(
        floatArrayOf(
             0.574f, -1.430f, -0.144f, 0f, 255f,
            -0.426f, -0.430f, -0.144f, 0f, 255f,
            -0.426f, -1.430f,  0.856f, 0f, 255f,
             0f,      0f,      0f,     1f, 0f
        )
    )

    fun applyStyle(mapView: MapView, style: MapStyle) {
        when (style) {
            MapStyle.OSM_DARK -> {
                mapView.setTileSource(OSM_STANDARD)
                mapView.overlayManager.tilesOverlay.setColorFilter(DARK_OLED_FILTER)
            }
            MapStyle.OSM_LIGHT -> {
                mapView.setTileSource(OSM_STANDARD)
                mapView.overlayManager.tilesOverlay.setColorFilter(null)
            }
            MapStyle.OPEN_TOPO -> {
                mapView.setTileSource(OPEN_TOPO)
                mapView.overlayManager.tilesOverlay.setColorFilter(null)
            }
        }
        mapView.invalidate()
    }

    fun routeLineColor(context: Context, style: MapStyle): Int {
        val resId = when (style) {
            MapStyle.OSM_DARK -> R.color.accent_gold
            MapStyle.OSM_LIGHT, MapStyle.OPEN_TOPO -> R.color.route_light_accent
        }
        return ContextCompat.getColor(context, resId)
    }

    fun cacheDir(context: Context): File = File(context.cacheDir, "osmdroid")

    fun getCacheSizeBytes(context: Context): Long = folderSize(cacheDir(context))

    fun clearCache(context: Context) {
        val dir = cacheDir(context)
        dir.deleteRecursively()
        File(dir, "tiles").mkdirs()
    }

    private fun folderSize(file: File): Long {
        if (!file.exists()) return 0L
        if (file.isFile) return file.length()
        var sum = 0L
        file.listFiles()?.forEach { sum += folderSize(it) }
        return sum
    }
}
