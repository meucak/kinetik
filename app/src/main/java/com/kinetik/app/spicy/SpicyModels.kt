package com.kinetik.app.spicy

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToInt

enum class SpicyTravelMode(val key: String) {
    WALK("walk"),
    BIKE("bike");

    companion object {
        fun fromKey(key: String?): SpicyTravelMode =
            entries.firstOrNull { it.key == key } ?: WALK
    }
}

enum class SpicyNavViewMode {
    STANDARD,
    MOUNT,
    POCKET
}

data class NormPoint(
    val x: Float,
    val y: Float
)

data class GeoCoord(
    val lat: Double,
    val lon: Double
)

enum class ManeuverType {
    START,
    STRAIGHT,
    SLIGHT_LEFT,
    TURN_LEFT,
    SHARP_LEFT,
    SLIGHT_RIGHT,
    TURN_RIGHT,
    SHARP_RIGHT,
    U_TURN,
    ARRIVE
}

data class NavInstruction(
    val routePointIndex: Int,
    val maneuver: ManeuverType,
    val turnAngleDeg: Double,
    val distFromStartM: Double,
    val lat: Double,
    val lon: Double
)

data class SpicyRoutePlan(
    val id: Long = 0L,
    val name: String,
    val createdAtMs: Long,
    val travelMode: SpicyTravelMode,
    val sourceKind: String,
    val sourceText: String,
    val centerLat: Double,
    val centerLon: Double,
    val scaleMeters: Double,
    val rotationDeg: Float,
    val targetPoints: List<GeoCoord>,
    val routePoints: List<GeoCoord>,
    val distanceM: Double,
    val estimatedDurationSec: Long,
    val similarityPct: Int,
    val routingSource: String = "OSM",
    val runCount: Int = 0,
    val lastRunAtMs: Long? = null
)

object SpicyRouteCodec {
    private const val MAGIC = 0x53504331 // "SPC1"
    private const val SCALE = 1_000_000.0

    fun encodeCoords(coords: List<GeoCoord>): ByteArray {
        val baos = ByteArrayOutputStream(coords.size * 6 + 16)
        GZIPOutputStream(baos).use { gz ->
            DataOutputStream(gz).use { dos ->
                dos.writeInt(MAGIC)
                dos.writeInt(coords.size)
                var prevLatE6 = 0
                var prevLonE6 = 0
                for (c in coords) {
                    val latE6 = (c.lat * SCALE).roundToInt()
                    val lonE6 = (c.lon * SCALE).roundToInt()
                    writeSignedVarInt(dos, latE6 - prevLatE6)
                    writeSignedVarInt(dos, lonE6 - prevLonE6)
                    prevLatE6 = latE6
                    prevLonE6 = lonE6
                }
            }
        }
        return baos.toByteArray()
    }

    fun decodeCoords(blob: ByteArray): List<GeoCoord> {
        if (blob.isEmpty()) return emptyList()
        return GZIPInputStream(ByteArrayInputStream(blob)).use { gz ->
            DataInputStream(gz).use { dis ->
                val magic = dis.readInt()
                require(magic == MAGIC) { "Invalid spicy route codec magic: $magic" }
                val count = dis.readInt()
                val out = ArrayList<GeoCoord>(count.coerceAtLeast(0))
                var latE6 = 0
                var lonE6 = 0
                for (i in 0 until count) {
                    latE6 += readSignedVarInt(dis)
                    lonE6 += readSignedVarInt(dis)
                    out.add(GeoCoord(latE6 / SCALE, lonE6 / SCALE))
                }
                out
            }
        }
    }

    private fun writeSignedVarInt(dos: DataOutputStream, value: Int) {
        val zigzag = (value shl 1) xor (value shr 31)
        var v = zigzag
        while ((v and 0x7F.inv()) != 0) {
            dos.writeByte((v and 0x7F) or 0x80)
            v = v ushr 7
        }
        dos.writeByte(v and 0x7F)
    }

    private fun readSignedVarInt(dis: DataInputStream): Int {
        var result = 0
        var shift = 0
        while (shift < 35) {
            val b = dis.readUnsignedByte()
            result = result or ((b and 0x7F) shl shift)
            if ((b and 0x80) == 0) {
                return (result ushr 1) xor -(result and 1)
            }
            shift += 7
        }
        throw IllegalStateException("Malformed varint in spicy route blob")
    }
}

object SpicySessionHolder {
    @Volatile
    var activePlan: SpicyRoutePlan? = null
}
