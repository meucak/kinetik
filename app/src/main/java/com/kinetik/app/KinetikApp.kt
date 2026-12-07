package com.kinetik.app

import android.app.Application
import com.kinetik.app.data.AppPrefs
import com.kinetik.app.ui.LocaleHelper
import com.kinetik.app.ui.MapTileConfig
import org.osmdroid.config.Configuration
import java.io.File

class KinetikApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val prefs = AppPrefs(this)
        LocaleHelper.applyLocale(prefs.languageTag)

        if (prefs.tileCacheVersion < 2) {
            MapTileConfig.clearCache(this)
            prefs.tileCacheVersion = 2
        }

        val osmBase = File(cacheDir, "osmdroid")
        val osmTiles = File(osmBase, "tiles")
        osmTiles.mkdirs()

        val cfg = Configuration.getInstance()
        cfg.userAgentValue = "Kinetik/${BuildConfig.VERSION_NAME} (Android; osmdroid)"
        cfg.osmdroidBasePath = osmBase
        cfg.osmdroidTileCache = osmTiles
        cfg.tileFileSystemCacheMaxBytes = MapTileConfig.MAX_CACHE_BYTES
        cfg.tileFileSystemCacheTrimBytes = MapTileConfig.TRIM_CACHE_BYTES
    }
}
