// SPDX-License-Identifier: MIT
package org.automatest.chaosvr

import org.automatest.chaosvr.optics.KidIpdController
import org.automatest.chaosvr.vr.DisplayCadenceNegotiator

object NativeBridge {
    private val fallbackBudgets = mapOf(
        "voxel-bastion" to 400_000,
        "01-caliber-obsidian-cinema" to 120_000,
        "02-starlight-observatory" to 180_000,
        "03-coral-reef-sanctuary" to 250_000,
        "04-emerald-treehouse-canopy" to 260_000,
        "05-alpine-aurora-cabin" to 200_000,
        "06-dino-valley-overlook" to 300_000,
        "07-orbital-station-cupola" to 220_000,
        "08-clockwork-toy-workshop" to 280_000,
        "09-zen-lantern-courtyard" to 160_000,
    )

    private val loaded: Boolean = try {
        System.loadLibrary("chaosvr")
        true
    } catch (_: UnsatisfiedLinkError) {
        false
    }

    fun isLoaded(): Boolean = loaded

    fun engineVersion(): String = if (loaded) nativeGetVersion() else "host-unloaded"

    fun clampKidIpdMm(requestedMm: Float): Float =
        if (loaded) nativeClampKidIpdMm(requestedMm) else KidIpdController.clampAndSnapMm(requestedMm)

    fun negotiateRefreshHz(rates: IntArray): Int =
        if (loaded) nativeNegotiateRefreshHz(rates) else DisplayCadenceNegotiator.negotiateRefreshRateHz(rates)

    fun worldTriangleBudget(slug: String): Int =
        if (loaded) nativeWorldTriangleBudget(slug) else (fallbackBudgets[slug] ?: 120_000)

    @JvmStatic
    private external fun nativeGetVersion(): String

    @JvmStatic
    private external fun nativeClampKidIpdMm(requestedMm: Float): Float

    @JvmStatic
    private external fun nativeNegotiateRefreshHz(rates: IntArray): Int

    @JvmStatic
    private external fun nativeWorldTriangleBudget(slug: String): Int
}
