// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Pure-Kotlin CVRP wire codec matching tools/rog-baker/chaos_vr_baker/remote_play_relay.py:
 *   Header (52B big-endian): magic(4s) ver(B) flags(B) channels(H) seq(I) ptsMs(I) w(H) h(H) mac(32s)
 *   Body: videoLen(I) audioLen(I) depthLen(I) + video + audioPcmF32Le + depthU8
 *   HMAC-SHA256(token, header[0..20] + body)
 */
object CvrpPacketCodec {
    val CVRP_MAGIC: ByteArray = "CVRP".toByteArray(Charsets.US_ASCII)
    const val CVRP_VERSION: Int = 1
    const val HEADER_SIZE: Int = 52
    const val HEADER_AUTH_PREFIX_SIZE: Int = 20
    const val BODY_LENGTH_PREFIX_SIZE: Int = 12
    const val FLAG_HAS_VIDEO: Int = 1
    const val FLAG_HAS_AUDIO_71: Int = 2
    const val FLAG_HAS_DEPTH_MAP: Int = 4
    const val MAX_CVRP_PACKET_BYTES: Int = 64 * 1024 * 1024
    private val VALID_AUDIO_CHANNELS = setOf(0, 2, 6, 8)

    data class RelayFramePacket(
        val sequence: Long,
        val ptsMs: Long,
        val width: Int,
        val height: Int,
        val audioChannels: Int,
        val videoPayload: ByteArray = ByteArray(0),
        val audioPcmF32Le: ByteArray = ByteArray(0),
        val depthU8Payload: ByteArray = ByteArray(0),
    )

    fun pack(pkt: RelayFramePacket, token: String): ByteArray {
        require(token.trim().length >= 16 && pkt.audioChannels in VALID_AUDIO_CHANNELS) {
            "Invalid session token or audio channel count"
        }
        val vl = pkt.videoPayload.size
        val al = pkt.audioPcmF32Le.size
        val dl = pkt.depthU8Payload.size
        val totalLen = HEADER_SIZE.toLong() + BODY_LENGTH_PREFIX_SIZE + vl + al + dl
        require(totalLen <= MAX_CVRP_PACKET_BYTES.toLong()) { "CVRP packet exceeds size cap" }
        if (al > 0) {
            require(pkt.audioChannels > 0 && al % (pkt.audioChannels * 4) == 0) {
                "CVRP audio PCM length not aligned to channels*4"
            }
        }
        var flags = 0
        if (vl > 0) flags = flags or FLAG_HAS_VIDEO
        if (al > 0) flags = flags or FLAG_HAS_AUDIO_71
        if (dl > 0) flags = flags or FLAG_HAS_DEPTH_MAP

        val bodyLen = BODY_LENGTH_PREFIX_SIZE + vl + al + dl
        val buf = ByteBuffer.allocate(HEADER_SIZE + bodyLen).order(ByteOrder.BIG_ENDIAN)
        buf.put(CVRP_MAGIC)
        buf.put(CVRP_VERSION.toByte())
        buf.put(flags.toByte())
        buf.putShort(pkt.audioChannels.toShort())
        buf.putInt((pkt.sequence and 0xFFFF_FFFFL).toInt())
        buf.putInt((pkt.ptsMs and 0xFFFF_FFFFL).toInt())
        buf.putShort(pkt.width.coerceIn(0, 65535).toShort())
        buf.putShort(pkt.height.coerceIn(0, 65535).toShort())
        val macOffset = buf.position()
        buf.position(HEADER_SIZE)
        buf.putInt(vl)
        buf.putInt(al)
        buf.putInt(dl)
        buf.put(pkt.videoPayload)
        buf.put(pkt.audioPcmF32Le)
        buf.put(pkt.depthU8Payload)

        val raw = buf.array()
        val mac = computeHmac(token, raw, 0, HEADER_AUTH_PREFIX_SIZE, HEADER_SIZE, bodyLen)
        System.arraycopy(mac, 0, raw, macOffset, 32)
        return raw
    }

    fun unpack(raw: ByteArray, token: String): RelayFramePacket {
        require(token.trim().length >= 16) { "Invalid session token" }
        require(raw.size >= HEADER_SIZE + BODY_LENGTH_PREFIX_SIZE && raw.size <= MAX_CVRP_PACKET_BYTES) {
            "Invalid CVRP packet size"
        }
        val buf = ByteBuffer.wrap(raw).order(ByteOrder.BIG_ENDIAN)
        val magic = ByteArray(4)
        buf.get(magic)
        val ver = buf.get().toInt() and 0xFF
        val flags = buf.get().toInt() and 0xFF
        val ch = buf.short.toInt() and 0xFFFF
        val seq = buf.int.toLong() and 0xFFFF_FFFFL
        val pts = buf.int.toLong() and 0xFFFF_FFFFL
        val w = buf.short.toInt() and 0xFFFF
        val h = buf.short.toInt() and 0xFFFF
        val receivedMac = ByteArray(32)
        buf.get(receivedMac)

        if (!magic.contentEquals(CVRP_MAGIC) || ver != CVRP_VERSION || ch !in VALID_AUDIO_CHANNELS) {
            throw IllegalArgumentException("Invalid CVRP magic/version/channel count")
        }
        val bodyLen = raw.size - HEADER_SIZE
        val expectedMac = computeHmac(token, raw, 0, HEADER_AUTH_PREFIX_SIZE, HEADER_SIZE, bodyLen)
        if (!MessageDigest.isEqual(receivedMac, expectedMac)) {
            throw SecurityException("CVRP HMAC-SHA256 verification failed")
        }
        val vl = buf.int
        val al = buf.int
        val dl = buf.int
        if (vl < 0 || al < 0 || dl < 0 ||
            BODY_LENGTH_PREFIX_SIZE.toLong() + vl.toLong() + al.toLong() + dl.toLong() != bodyLen.toLong()
        ) {
            throw IllegalArgumentException("CVRP payload size mismatch")
        }
        var expectedFlags = 0
        if (vl > 0) expectedFlags = expectedFlags or FLAG_HAS_VIDEO
        if (al > 0) expectedFlags = expectedFlags or FLAG_HAS_AUDIO_71
        if (dl > 0) expectedFlags = expectedFlags or FLAG_HAS_DEPTH_MAP
        if (flags != expectedFlags) {
            throw IllegalArgumentException("CVRP header flags mismatch payload")
        }
        if (al > 0 && (ch == 0 || al % (ch * 4) != 0)) {
            throw IllegalArgumentException("CVRP audio PCM length not aligned to channels*4")
        }
        val video = ByteArray(vl).also { buf.get(it) }
        val audio = ByteArray(al).also { buf.get(it) }
        val depth = ByteArray(dl).also { buf.get(it) }
        return RelayFramePacket(seq, pts, w, h, ch, video, audio, depth)
    }

    fun decodePcmF32Le(bytes: ByteArray): FloatArray {
        require(bytes.size % 4 == 0) { "PCM f32le byte count must be multiple of 4" }
        val count = bytes.size / 4
        val out = FloatArray(count)
        val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until count) {
            val s = bb.float
            out[i] = if (s.isFinite()) s else 0f
        }
        return out
    }

    fun encodePcmF32Le(samples: FloatArray): ByteArray {
        val bb = ByteBuffer.allocate(samples.size * 4).order(ByteOrder.LITTLE_ENDIAN)
        for (s in samples) {
            bb.putFloat(if (s.isFinite()) s else 0f)
        }
        return bb.array()
    }

    /**
     * Resolves a CVRP depth payload into (rawU8Pixels, width, height):
     * 1. Explicit 4-byte big-endian (width: u16, height: u16) header followed by width*height bytes.
     * 2. Unprefixed full-resolution buffer matching videoWidth * videoHeight.
     * 3. Legacy unprefixed 64x36 synthetic depth buffer.
     * Returns null (fail-closed) when payload bytes do not match any valid geometry.
     */
    fun resolveDepthDimensions(
        depthPayload: ByteArray,
        videoWidth: Int,
        videoHeight: Int,
    ): Triple<ByteArray, Int, Int>? {
        if (depthPayload.isEmpty()) return null
        if (depthPayload.size >= 4) {
            val dw = ((depthPayload[0].toInt() and 0xFF) shl 8) or (depthPayload[1].toInt() and 0xFF)
            val dh = ((depthPayload[2].toInt() and 0xFF) shl 8) or (depthPayload[3].toInt() and 0xFF)
            if (dw in 1..4096 && dh in 1..4096 && 4L + dw.toLong() * dh.toLong() == depthPayload.size.toLong()) {
                return Triple(depthPayload.copyOfRange(4, depthPayload.size), dw, dh)
            }
        }
        if (videoWidth > 0 && videoHeight > 0 && depthPayload.size.toLong() == videoWidth.toLong() * videoHeight.toLong()) {
            return Triple(depthPayload, videoWidth, videoHeight)
        }
        if (depthPayload.size == 64 * 36) {
            return Triple(depthPayload, 64, 36)
        }
        return null
    }

    /**
     * Pure-Kotlin frame luma variance probe for FLAG_SECURE blackout detection (zero glReadPixels).
     */
    fun computeLumaVarianceFromU8(samples: ByteArray, stride: Int = 1): Float {
        if (samples.isEmpty()) return 0f
        val step = stride.coerceAtLeast(1)
        var count = 0
        var sum = 0.0
        var sumSq = 0.0
        var i = 0
        while (i < samples.size) {
            val v = (samples[i].toInt() and 0xFF) / 255.0
            sum += v
            sumSq += v * v
            count++
            i += step
        }
        if (count == 0) return 0f
        val mean = sum / count
        return (sumSq / count - mean * mean).coerceAtLeast(0.0).toFloat()
    }

    fun parseGlesVersion(versionString: String?): Pair<Int, Int> {
        if (versionString.isNullOrBlank()) return 3 to 0
        val m = Regex("""(\d+)\.(\d+)""").find(versionString) ?: return 3 to 0
        return (m.groupValues[1].toIntOrNull() ?: 3) to (m.groupValues[2].toIntOrNull() ?: 0)
    }

    /**
     * Ensures VS and FS share the exact same #version directive:
     * #version 320 es on GLES 3.2+ drivers, #version 300 es on GLES 3.0/3.1.
     */
    fun adaptShaderVersion(source: String, major: Int, minor: Int): String {
        val is32Plus = major > 3 || (major == 3 && minor >= 2)
        return if (is32Plus) {
            source.replaceFirst(Regex("""#version\s+300\s+es"""), "#version 320 es")
        } else {
            source.replaceFirst(Regex("""#version\s+320\s+es"""), "#version 300 es")
        }
    }

    private fun computeHmac(
        token: String,
        raw: ByteArray,
        prefixOffset: Int,
        prefixLen: Int,
        bodyOffset: Int,
        bodyLen: Int,
    ): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(token.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        mac.update(raw, prefixOffset, prefixLen)
        mac.update(raw, bodyOffset, bodyLen)
        return mac.doFinal()
    }
}
