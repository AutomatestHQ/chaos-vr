// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import org.automatest.chaosvr.media.CompanionLanClient
import org.automatest.chaosvr.media.MiniJson
import org.automatest.chaosvr.media.RemotePlaySessionConfig
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.EOFException
import java.io.IOException
import java.util.Locale

/**
 * Pure-Kotlin authenticated client for /api/v1/remoteplay/{status,start,stream,input,stop}
 * layered directly over CompanionLanClient's pinned TLSv1.3 / HMAC-verified tunnel.
 *
 * Wire format matches tools/rog-baker/chaos_vr_baker/remote_play_relay.py:
 * /stream yields concatenated `!I` (4-byte big-endian uint32) length-prefixed CVRP packets.
 */
class RemotePlayApiClient(private val lanClient: CompanionLanClient) {
    data class RemotePlayBridgeStatus(
        val ready: Boolean,
        val active: Boolean,
        val fps: Float,
        val rttMs: Int,
        val targetApp: String,
    )

    fun fetchStatus(): RemotePlayBridgeStatus {
        val (conn, _) = lanClient.openAuthenticatedConnection(
            PATH_STATUS,
            readTimeoutMs = CompanionLanClient.DEFAULT_TUNNEL_PROBE_READ_TIMEOUT_MS,
        )
        return try {
            val code = conn.responseCode
            if (code != 200) throw IOException("RemotePlay status HTTP $code")
            val body = conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            val map = MiniJson.parse(body) as? Map<*, *> ?: emptyMap<Any, Any>()
            RemotePlayBridgeStatus(
                ready = (map["ready"] as? Boolean) ?: false,
                active = (map["active"] as? Boolean) ?: false,
                fps = (map["fps"] as? Number)?.toFloat() ?: 0f,
                rttMs = (map["rtt_ms"] as? Number)?.toInt() ?: -1,
                targetApp = map["target_app"]?.toString().orEmpty(),
            )
        } finally {
            conn.disconnect()
        }
    }

    fun startSession(
        config: RemotePlaySessionConfig,
        captureMode: String = "auto",
        codec: String = "h264",
        width: Int = RemotePlayAndroidHost.STREAM_WIDTH,
        height: Int = RemotePlayAndroidHost.STREAM_HEIGHT,
        fps: Int = 60,
        depthEnabled: Boolean = true,
        depthModelId: String = "depth-anything-v2-small-fp16",
        depthSpdxLicense: String = "Apache-2.0",
    ): Boolean {
        val norm = config.normalized()
        val audioChannels = if (norm.surround71Enabled) 8 else 2
        val payload = String.format(
            Locale.US,
            "{\"capture_mode\":\"%s\",\"codec\":\"%s\",\"width\":%d,\"height\":%d,\"fps\":%d,\"audio_channels\":%d,\"depth_enabled\":%s,\"depth_model_id\":\"%s\",\"depth_spdx_license\":\"%s\",\"target\":\"%s\",\"mode\":%d,\"upscale\":%d,\"surround71\":%s,\"panini_d\":%.3f,\"fov_deg\":%.1f,\"parallax_deg\":%.2f}",
            captureMode,
            codec,
            width,
            height,
            fps,
            audioChannels,
            depthEnabled,
            depthModelId,
            depthSpdxLicense,
            norm.targetApp.packageName,
            norm.immersiveMode.nativeCode,
            norm.upscaleTier.nativeCode,
            norm.surround71Enabled,
            norm.paniniD,
            norm.domeHorizontalFovDeg,
            norm.parallaxDeg,
        )
        return postJson(PATH_START, payload)
    }

    fun sendInput(payloadJson: String): Boolean = postJson(PATH_INPUT, payloadJson)

    fun stopSession(): Boolean = postJson(PATH_STOP, "{}")

    /**
     * Incrementally reads `!I` length-prefixed HMAC-SHA256-authenticated CVRP frames from
     * `/api/v1/remoteplay/stream` without buffering the whole response in memory.
     * Invokes [onPacket] for each verified frame; returning false stops reading early.
     */
    fun streamFrames(
        maxFrames: Int = 60,
        synthetic: Boolean = false,
        onPacket: (CvrpPacketCodec.RelayFramePacket) -> Boolean,
    ): Int {
        val clampedMax = maxFrames.coerceIn(1, MAX_STREAM_FRAMES)
        val synVal = if (synthetic) 1 else 0
        val path = "$PATH_STREAM?max_frames=$clampedMax&synthetic=$synVal"
        val (conn, _) = lanClient.openAuthenticatedConnection(
            path,
            readTimeoutMs = CompanionLanClient.DEFAULT_TUNNEL_PROBE_READ_TIMEOUT_MS,
        )
        return try {
            val code = conn.responseCode
            if (code == 204) return 0
            if (code != 200) throw IOException("RemotePlay stream HTTP $code")
            var received = 0
            val dis = DataInputStream(BufferedInputStream(conn.inputStream, 16 * 1024))
            while (received < clampedMax) {
                val frameLenSigned = try {
                    dis.readInt()
                } catch (_: EOFException) {
                    break
                }
                val frameLen = frameLenSigned.toLong() and 0xFFFF_FFFFL
                if (frameLen < 1L || frameLen > CvrpPacketCodec.MAX_CVRP_PACKET_BYTES.toLong()) {
                    throw IOException("Invalid CVRP frame length prefix: $frameLen")
                }
                val frameBytes = ByteArray(frameLen.toInt())
                dis.readFully(frameBytes)
                val pkt = CvrpPacketCodec.unpack(frameBytes, lanClient.config.token)
                received++
                if (!onPacket(pkt)) break
            }
            received
        } finally {
            conn.disconnect()
        }
    }

    fun fetchStreamFrames(
        maxFrames: Int = 60,
        synthetic: Boolean = false,
    ): List<CvrpPacketCodec.RelayFramePacket> {
        val out = ArrayList<CvrpPacketCodec.RelayFramePacket>()
        streamFrames(maxFrames = maxFrames, synthetic = synthetic) { pkt ->
            out += pkt
            true
        }
        return out
    }

    private fun postJson(path: String, jsonBody: String): Boolean {
        val (conn, _) = lanClient.openAuthenticatedConnection(
            path,
            method = "POST",
            readTimeoutMs = CompanionLanClient.DEFAULT_TUNNEL_PROBE_READ_TIMEOUT_MS,
        )
        return try {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            conn.outputStream.use { it.write(jsonBody.toByteArray(Charsets.UTF_8)) }
            conn.responseCode in 200..204
        } finally {
            conn.disconnect()
        }
    }

    companion object {
        const val MAX_STREAM_FRAMES = 600
        const val PATH_STATUS = "/api/v1/remoteplay/status"
        const val PATH_START = "/api/v1/remoteplay/start"
        const val PATH_STREAM = "/api/v1/remoteplay/stream"
        const val PATH_INPUT = "/api/v1/remoteplay/input"
        const val PATH_STOP = "/api/v1/remoteplay/stop"
    }
}
