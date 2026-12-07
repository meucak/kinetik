package com.kinetik.app.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppUpdaterTest {

    @Test
    fun parseVersionManifestValidatesFieldsAndFallsBackApkUrl() {
        val validJson = """
            {
              "versionCode": 4,
              "versionName": "1.3.0",
              "apkUrl": "https://example.com/kinetik.apk",
              "notes": "Bus mode"
            }
        """.trimIndent()
        val release = AppUpdater.parseVersionManifest(validJson)
        assertNotNull(release)
        assertEquals(4, release!!.versionCode)
        assertEquals("1.3.0", release.versionName)
        assertEquals("https://example.com/kinetik.apk", release.apkUrl)
        assertEquals("Bus mode", release.notes)

        val fallbackUrlJson = """{"versionCode": 3, "versionName": "1.2.0"}"""
        val fallback = AppUpdater.parseVersionManifest(fallbackUrlJson)
        assertNotNull(fallback)
        assertEquals(AppUpdater.APK_FALLBACK_URL, fallback!!.apkUrl)

        assertNull(AppUpdater.parseVersionManifest("""{"versionCode": 0, "versionName": "1.0"}"""))
        assertNull(AppUpdater.parseVersionManifest("<html>login</html>"))
    }

    @Test
    fun updateComparisonAndZipHeaderValidation() {
        assertTrue(AppUpdater.isUpdateAvailable(remoteCode = 3, currentCode = 2))
        assertFalse(AppUpdater.isUpdateAvailable(remoteCode = 2, currentCode = 2))
        assertFalse(AppUpdater.isUpdateAvailable(remoteCode = 1, currentCode = 2))

        assertTrue(AppUpdater.isValidZipHeader(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x14)))
        assertFalse(AppUpdater.isValidZipHeader(byteArrayOf(0x3C, 0x21, 0x44, 0x4F))) // "<!DO" HTML
        assertFalse(AppUpdater.isValidZipHeader(byteArrayOf(0x50, 0x4B)))
    }
}
