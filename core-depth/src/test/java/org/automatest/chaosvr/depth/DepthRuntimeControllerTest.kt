// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.depth

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DepthRuntimeControllerTest {
    private val goodSha = "a".repeat(64)
    private val manifest = DepthModelManifest(expectedSha256 = goodSha)

    @Test
    fun enforcesKidSafeParallaxCapAndFailClosedRules() {
        assertTrue(DepthRuntimeController.isValidParallaxDeg(1.5f))
        assertFalse(DepthRuntimeController.isValidParallaxDeg(1.51f))
        assertEquals(1.5f, DepthRuntimeController.clampParallaxDeg(3.0f), 1e-4f)

        // Widevine Tier B always disables depth ingest.
        assertEquals(
            ActiveDepthMode.DISABLED_2D_SAFE,
            DepthRuntimeController.resolveMode(manifest, goodSha, true, false, false, true, true),
        )
        // Corrupt SHA-256 falls back to 2D cinema.
        assertEquals(
            ActiveDepthMode.DISABLED_2D_SAFE,
            DepthRuntimeController.resolveMode(manifest, "b".repeat(64), false, false, false, true, true),
        )
        // Verified .cvr3d sidecar bypasses live NPU inference.
        assertEquals(
            ActiveDepthMode.CVR3D_SIDECAR_BYPASS,
            DepthRuntimeController.resolveMode(manifest, null, false, false, true, true, true),
        )
        // QNN HTP preferred, GPU FP16 fallback.
        assertEquals(
            ActiveDepthMode.QNN_HTP_W8A16,
            DepthRuntimeController.resolveMode(manifest, goodSha, false, false, false, true, true),
        )
        assertEquals(
            ActiveDepthMode.LITERT_GPU_FP16,
            DepthRuntimeController.resolveMode(manifest, goodSha, false, false, false, false, true),
        )
        assertTrue(Cvr3dSidecarLoader.verifySidecarPayload("ok".toByteArray(), Cvr3dSidecarLoader.sha256Hex("ok".toByteArray())))
        assertFalse(Cvr3dSidecarLoader.verifySidecarPayload("bad".toByteArray(), Cvr3dSidecarLoader.sha256Hex("ok".toByteArray())))
    }
}
