package com.kinetik.app.data

data class TrackPoint(
    val timestampMs: Long,
    val lat: Double,
    val lon: Double,
    val speedKmh: Float,
    val isMoving: Boolean,
    val isCoarse: Boolean = false,
    val isReconstructed: Boolean = false
)

data class TripSummary(
    val id: Long,
    val startedAtMs: Long,
    val endedAtMs: Long,
    val durationMs: Long,
    val movingDurationMs: Long,
    val distanceM: Double,
    val avgSpeedKmh: Float,
    val maxSpeedKmh: Float,
    val isSaved: Boolean,
    val title: String,
    val pointCount: Int,
    val blobBytes: Int,
    val batteryStartPct: Int? = null,
    val batteryEndPct: Int? = null
)

data class TripDetail(
    val summary: TripSummary,
    val points: List<TrackPoint>
)

enum class SegmentMode(val key: String) {
    FIVE_ZONES("five_zones"),
    FIXED_2KM("fixed_2km"),
    FIXED_1KM("fixed_1km");

    companion object {
        fun fromKey(key: String?): SegmentMode =
            entries.firstOrNull { it.key == key } ?: FIVE_ZONES
    }
}

data class SpeedSegment(
    val index: Int,
    val avgSpeedKmh: Float,
    val midLat: Double,
    val midLon: Double,
    val distanceM: Double
)

enum class RecordStatus {
    IDLE,
    RECORDING,
    PAUSED
}

enum class UsageMode(val key: String) {
    ACTIVE("active"),
    BACKGROUND("background");

    companion object {
        fun fromKey(key: String?): UsageMode =
            entries.firstOrNull { it.key == key } ?: ACTIVE
    }
}

enum class MapStyle(val key: String) {
    OSM_DARK("osm_dark"),
    OSM_LIGHT("osm_light"),
    OPEN_TOPO("open_topo");

    companion object {
        fun fromKey(key: String?): MapStyle =
            entries.firstOrNull { it.key == key } ?: OSM_DARK
    }
}

enum class SmoothingProfile(val key: String, val tauSec: Float) {
    FAST("fast", 0.55f),
    BALANCED("balanced", 1.05f),
    SMOOTH("smooth", 1.80f);

    companion object {
        fun fromKey(key: String?): SmoothingProfile =
            entries.firstOrNull { it.key == key } ?: BALANCED
    }
}

enum class SignalSource {
    NONE,
    GPS,
    FUSED,
    NETWORK
}

data class TrackingState(
    val status: RecordStatus = RecordStatus.IDLE,
    val liveSpeedKmh: Float = 0f,
    val distanceM: Double = 0.0,
    val elapsedMs: Long = 0L,
    val movingMs: Long = 0L,
    val avgSpeedKmh: Float = 0f,
    val maxSpeedKmh: Float = 0f,
    val accuracyM: Float? = null,
    val signalSource: SignalSource = SignalSource.NONE,
    val lastLat: Double? = null,
    val lastLon: Double? = null
)
