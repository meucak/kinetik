package com.kinetik.app.data

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.roundToInt

object TrackCodec {
    private const val FORMAT_VERSION: Byte = 1
    private const val STREAM_MAGIC: Int = 0x4B4E5431 // "KNT1"
    private const val STREAM_MAGIC_V2: Int = 0x4B4E5432 // "KNT2"
    private const val COORD_SCALE = 100_000.0 // 1e-5 deg ≈ 1.1 m
    private const val FLAG_MOVING = 1
    private const val FLAG_COARSE = 2
    private const val FLAG_RECONSTRUCTED = 4

    fun encode(points: List<TrackPoint>): ByteArray {
        val baos = ByteArrayOutputStream()
        GZIPOutputStream(baos).use { gzip ->
            DataOutputStream(gzip).use { dos ->
                dos.writeByte(FORMAT_VERSION.toInt())
                dos.writeInt(points.size)
                if (points.isNotEmpty()) {
                    var prevTime = points[0].timestampMs
                    var prevLatE5 = (points[0].lat * COORD_SCALE).roundToInt()
                    var prevLonE5 = (points[0].lon * COORD_SCALE).roundToInt()
                    dos.writeLong(prevTime)
                    dos.writeInt(prevLatE5)
                    dos.writeInt(prevLonE5)

                    for (pt in points) {
                        val dtMs = (pt.timestampMs - prevTime).coerceIn(0L, Int.MAX_VALUE.toLong()).toInt()
                        val latE5 = (pt.lat * COORD_SCALE).roundToInt()
                        val lonE5 = (pt.lon * COORD_SCALE).roundToInt()
                        val dLat = latE5 - prevLatE5
                        val dLon = lonE5 - prevLonE5
                        val speedDeci = (pt.speedKmh * 10f).roundToInt().coerceIn(0, Short.MAX_VALUE.toInt())
                        val flags = encodeFlags(pt)

                        dos.writeInt(dtMs)
                        dos.writeInt(dLat)
                        dos.writeInt(dLon)
                        dos.writeShort(speedDeci)
                        dos.writeByte(flags)

                        prevTime += dtMs.toLong()
                        prevLatE5 = latE5
                        prevLonE5 = lonE5
                    }
                }
            }
        }
        return baos.toByteArray()
    }

    fun decode(bytes: ByteArray): List<TrackPoint> {
        if (bytes.isEmpty()) return emptyList()
        DataInputStream(GZIPInputStream(ByteArrayInputStream(bytes))).use { dis ->
            val version = dis.readByte()
            if (version != FORMAT_VERSION) return emptyList()
            val count = dis.readInt()
            if (count <= 0) return emptyList()

            var curTime = dis.readLong()
            var curLatE5 = dis.readInt()
            var curLonE5 = dis.readInt()
            val result = ArrayList<TrackPoint>(count)

            for (i in 0 until count) {
                val dtMs = dis.readInt()
                val dLat = dis.readInt()
                val dLon = dis.readInt()
                val speedDeci = dis.readUnsignedShort()
                val flags = dis.readUnsignedByte()

                curTime += dtMs.toLong()
                curLatE5 += dLat
                curLonE5 += dLon

                result.add(
                    TrackPoint(
                        timestampMs = curTime,
                        lat = curLatE5 / COORD_SCALE,
                        lon = curLonE5 / COORD_SCALE,
                        speedKmh = speedDeci / 10f,
                        isMoving = (flags and FLAG_MOVING) != 0,
                        isCoarse = (flags and FLAG_COARSE) != 0,
                        isReconstructed = (flags and FLAG_RECONSTRUCTED) != 0
                    )
                )
            }
            return result
        }
    }

    fun appendPointToStream(file: File, point: TrackPoint) {
        val isNew = !file.exists() || file.length() == 0L
        DataOutputStream(FileOutputStream(file, true)).use { dos ->
            if (isNew) {
                dos.writeInt(STREAM_MAGIC_V2)
            }
            dos.writeLong(point.timestampMs)
            dos.writeDouble(point.lat)
            dos.writeDouble(point.lon)
            dos.writeFloat(point.speedKmh)
            dos.writeByte(encodeFlags(point))
        }
    }

    fun readRecoveryStream(file: File): List<TrackPoint> {
        if (!file.exists() || file.length() < 4L) return emptyList()
        val points = ArrayList<TrackPoint>()
        DataInputStream(FileInputStream(file)).use { dis ->
            val magic = try {
                dis.readInt()
            } catch (_: EOFException) {
                return emptyList()
            }
            if (magic != STREAM_MAGIC && magic != STREAM_MAGIC_V2) return emptyList()
            val isV2 = magic == STREAM_MAGIC_V2
            while (true) {
                try {
                    val ts = dis.readLong()
                    val lat = dis.readDouble()
                    val lon = dis.readDouble()
                    val speed = dis.readFloat()
                    if (isV2) {
                        val flags = dis.readUnsignedByte()
                        points.add(
                            TrackPoint(
                                timestampMs = ts,
                                lat = lat,
                                lon = lon,
                                speedKmh = speed,
                                isMoving = (flags and FLAG_MOVING) != 0,
                                isCoarse = (flags and FLAG_COARSE) != 0,
                                isReconstructed = (flags and FLAG_RECONSTRUCTED) != 0
                            )
                        )
                    } else {
                        val moving = dis.readBoolean()
                        points.add(TrackPoint(ts, lat, lon, speed, moving))
                    }
                } catch (_: EOFException) {
                    break
                }
            }
        }
        return points
    }

    private fun encodeFlags(pt: TrackPoint): Int {
        var flags = 0
        if (pt.isMoving) flags = flags or FLAG_MOVING
        if (pt.isCoarse) flags = flags or FLAG_COARSE
        if (pt.isReconstructed) flags = flags or FLAG_RECONSTRUCTED
        return flags
    }
}
