package com.kinetik.app.data

import android.content.Context
import android.content.SharedPreferences

class AppPrefs(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences("kinetik_prefs", Context.MODE_PRIVATE)

    var segmentMode: SegmentMode
        get() = SegmentMode.fromKey(prefs.getString(KEY_SEGMENT_MODE, SegmentMode.FIVE_ZONES.key))
        set(value) = prefs.edit().putString(KEY_SEGMENT_MODE, value.key).apply()

    var autoPauseEnabled: Boolean
        get() = prefs.getBoolean(KEY_AUTO_PAUSE, true)
        set(value) = prefs.edit().putBoolean(KEY_AUTO_PAUSE, value).apply()

    var keepScreenOnMount: Boolean
        get() = prefs.getBoolean(KEY_KEEP_SCREEN_ON_MOUNT, true)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_SCREEN_ON_MOUNT, value).apply()

    var showLiveMap: Boolean
        get() = prefs.getBoolean(KEY_SHOW_LIVE_MAP, true)
        set(value) = prefs.edit().putBoolean(KEY_SHOW_LIVE_MAP, value).apply()

    /** "tr", "en", or "" (follow system) */
    var languageTag: String
        get() = prefs.getString(KEY_LANGUAGE, "tr") ?: "tr"
        set(value) = prefs.edit().putString(KEY_LANGUAGE, value).apply()

    var usageMode: UsageMode
        get() = UsageMode.fromKey(prefs.getString(KEY_USAGE_MODE, UsageMode.ACTIVE.key))
        set(value) = prefs.edit().putString(KEY_USAGE_MODE, value.key).apply()

    var mapStyle: MapStyle
        get() = MapStyle.fromKey(prefs.getString(KEY_MAP_STYLE, MapStyle.OSM_DARK.key))
        set(value) = prefs.edit().putString(KEY_MAP_STYLE, value.key).apply()

    var calibrationFactor: Float
        get() = prefs.getFloat(KEY_CALIBRATION_FACTOR, 1.0f).coerceIn(0.80f, 1.25f)
        set(value) = prefs.edit().putFloat(KEY_CALIBRATION_FACTOR, value.coerceIn(0.80f, 1.25f)).apply()

    var deadzoneKmh: Float
        get() = prefs.getFloat(KEY_DEADZONE_KMH, 1.2f).coerceIn(0.5f, 4.0f)
        set(value) = prefs.edit().putFloat(KEY_DEADZONE_KMH, value.coerceIn(0.5f, 4.0f)).apply()

    var smoothingProfile: SmoothingProfile
        get() = SmoothingProfile.fromKey(prefs.getString(KEY_SMOOTHING_PROFILE, SmoothingProfile.BALANCED.key))
        set(value) = prefs.edit().putString(KEY_SMOOTHING_PROFILE, value.key).apply()

    var tileCacheVersion: Int
        get() = prefs.getInt(KEY_TILE_CACHE_VERSION, 1)
        set(value) = prefs.edit().putInt(KEY_TILE_CACHE_VERSION, value).apply()

    var activeSessionRecording: Boolean
        get() = prefs.getBoolean(KEY_ACTIVE_SESSION_RECORDING, false)
        set(value) = prefs.edit().putBoolean(KEY_ACTIVE_SESSION_RECORDING, value).apply()

    var activeSessionStartedAtMs: Long
        get() = prefs.getLong(KEY_ACTIVE_SESSION_STARTED_AT_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_ACTIVE_SESSION_STARTED_AT_MS, value).apply()

    var activeSessionBatteryStartPct: Int
        get() = prefs.getInt(KEY_ACTIVE_SESSION_BATTERY_START, -1)
        set(value) = prefs.edit().putInt(KEY_ACTIVE_SESSION_BATTERY_START, value).apply()

    var batteryOptPromptDismissed: Boolean
        get() = prefs.getBoolean(KEY_BATTERY_OPT_PROMPT_DISMISSED, false)
        set(value) = prefs.edit().putBoolean(KEY_BATTERY_OPT_PROMPT_DISMISSED, value).apply()

    var spicyVoiceEnabled: Boolean
        get() = prefs.getBoolean(KEY_SPICY_VOICE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_SPICY_VOICE_ENABLED, value).apply()

    var spicyTravelModeKey: String
        get() = prefs.getString(KEY_SPICY_TRAVEL_MODE, "walk") ?: "walk"
        set(value) = prefs.edit().putString(KEY_SPICY_TRAVEL_MODE, value).apply()

    var spicyConnectModeKey: String
        get() = prefs.getString(KEY_SPICY_CONNECT_MODE, "pause_jump") ?: "pause_jump"
        set(value) = prefs.edit().putString(KEY_SPICY_CONNECT_MODE, value).apply()

    var activeSessionCustomTitle: String
        get() = prefs.getString(KEY_ACTIVE_SESSION_CUSTOM_TITLE, "") ?: ""
        set(value) = prefs.edit().putString(KEY_ACTIVE_SESSION_CUSTOM_TITLE, value).apply()

    var nfcModeEnabled: Boolean
        get() = prefs.getBoolean(KEY_NFC_MODE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(KEY_NFC_MODE_ENABLED, value).apply()

    var nfcAutoSaveEnabled: Boolean
        get() = prefs.getBoolean(KEY_NFC_AUTO_SAVE_ENABLED, true)
        set(value) = prefs.edit().putBoolean(KEY_NFC_AUTO_SAVE_ENABLED, value).apply()

    var activeSessionFromNfc: Boolean
        get() = prefs.getBoolean(KEY_ACTIVE_SESSION_FROM_NFC, false)
        set(value) = prefs.edit().putBoolean(KEY_ACTIVE_SESSION_FROM_NFC, value).apply()

    var lastNfcTriggerMs: Long
        get() = prefs.getLong(KEY_LAST_NFC_TRIGGER_MS, 0L)
        set(value) = prefs.edit().putLong(KEY_LAST_NFC_TRIGGER_MS, value).apply()

    var gpxActivityType: GpxActivityType
        get() = GpxActivityType.fromKey(prefs.getString(KEY_GPX_ACTIVITY_TYPE, GpxActivityType.CYCLING.key))
        set(value) = prefs.edit().putString(KEY_GPX_ACTIVITY_TYPE, value.key).apply()

    companion object {
        private const val KEY_SEGMENT_MODE = "segment_mode"
        private const val KEY_AUTO_PAUSE = "auto_pause"
        private const val KEY_KEEP_SCREEN_ON_MOUNT = "keep_screen_on_mount"
        private const val KEY_SHOW_LIVE_MAP = "show_live_map"
        private const val KEY_LANGUAGE = "language_tag"
        private const val KEY_USAGE_MODE = "usage_mode"
        private const val KEY_MAP_STYLE = "map_style"
        private const val KEY_CALIBRATION_FACTOR = "calibration_factor"
        private const val KEY_DEADZONE_KMH = "deadzone_kmh"
        private const val KEY_SMOOTHING_PROFILE = "smoothing_profile"
        private const val KEY_TILE_CACHE_VERSION = "tile_cache_version"
        private const val KEY_ACTIVE_SESSION_RECORDING = "active_session_recording"
        private const val KEY_ACTIVE_SESSION_STARTED_AT_MS = "active_session_started_at_ms"
        private const val KEY_ACTIVE_SESSION_BATTERY_START = "active_session_battery_start"
        private const val KEY_BATTERY_OPT_PROMPT_DISMISSED = "battery_opt_prompt_dismissed"
        private const val KEY_SPICY_VOICE_ENABLED = "spicy_voice_enabled"
        private const val KEY_SPICY_TRAVEL_MODE = "spicy_travel_mode"
        private const val KEY_SPICY_CONNECT_MODE = "spicy_connect_mode"
        private const val KEY_ACTIVE_SESSION_CUSTOM_TITLE = "active_session_custom_title"
        private const val KEY_NFC_MODE_ENABLED = "nfc_mode_enabled"
        private const val KEY_NFC_AUTO_SAVE_ENABLED = "nfc_auto_save_enabled"
        private const val KEY_ACTIVE_SESSION_FROM_NFC = "active_session_from_nfc"
        private const val KEY_LAST_NFC_TRIGGER_MS = "last_nfc_trigger_ms"
        private const val KEY_GPX_ACTIVITY_TYPE = "gpx_activity_type"
    }
}
