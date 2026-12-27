// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.depth

import java.security.MessageDigest

data class DepthModelManifest(
    val modelId: String = "depth-anything-v2-small-w8a16",
    val quantization: String = "W8A16",
    val license: String = "Apache-2.0",
    val expectedSha256: String,
    val inputWidth: Int = 392,
    val inputHeight: Int = 224,
)

enum class ActiveDepthMode { DISABLED_2D_SAFE, CVR3D_SIDECAR_BYPASS, QNN_HTP_W8A16, LITERT_GPU_FP16 }

object DepthRuntimeController {
    const val MAX_PARALLAX_DEG = 1.5f
    const val DEFAULT_PARALLAX_DEG = 1.0f

    fun isValidParallaxDeg(deg: Float): Boolean = deg.isFinite() && deg in 0.0f..MAX_PARALLAX_DEG

    fun clampParallaxDeg(deg: Float): Float =
        if (!deg.isFinite()) DEFAULT_PARALLAX_DEG else deg.coerceIn(0.0f, MAX_PARALLAX_DEG)

    fun resolveMode(
        manifest: DepthModelManifest,
        observedModelSha256: String?,
        widevineTierB: Boolean,
        thermalSevere: Boolean,
        verifiedCvr3dSidecar: Boolean,
        hasLibQnnHtp: Boolean,
        hasGpuFp16: Boolean,
    ): ActiveDepthMode {
        if (widevineTierB) return ActiveDepthMode.DISABLED_2D_SAFE
        if (verifiedCvr3dSidecar) return ActiveDepthMode.CVR3D_SIDECAR_BYPASS
        if (thermalSevere || manifest.quantization != "W8A16") return ActiveDepthMode.DISABLED_2D_SAFE
        if (observedModelSha256 == null || observedModelSha256 != manifest.expectedSha256) {
            return ActiveDepthMode.DISABLED_2D_SAFE
        }
        return when {
            hasLibQnnHtp -> ActiveDepthMode.QNN_HTP_W8A16
            hasGpuFp16 -> ActiveDepthMode.LITERT_GPU_FP16
            else -> ActiveDepthMode.DISABLED_2D_SAFE
        }
    }
}

object Cvr3dSidecarLoader {
    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun verifySidecarPayload(payload: ByteArray, expectedSha256: String): Boolean =
        expectedSha256.length == 64 &&
            expectedSha256.all { it in '0'..'9' || it in 'a'..'f' } &&
            sha256Hex(payload) == expectedSha256
}
