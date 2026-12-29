// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.remoteplay

import android.content.SharedPreferences
import org.automatest.chaosvr.media.RemotePlayImmersiveMode
import org.automatest.chaosvr.media.RemotePlaySessionConfig
import org.automatest.chaosvr.media.RemotePlayTargetApp
import org.automatest.chaosvr.media.RemotePlayUpscaleTier

/**
 * Persisted Remote Play preferences store backing the Parent-Gate whitelist (fail-closed false)
 * and console projection preferences across process restarts.
 */
class RemotePlayPreferencesStore(private val backing: KeyValueStore) {
    interface KeyValueStore {
        fun getBoolean(key: String, defaultValue: Boolean): Boolean
        fun putBoolean(key: String, value: Boolean)
        fun getString(key: String, defaultValue: String?): String?
        fun putString(key: String, value: String)
    }

    fun loadWhitelist(): Boolean = backing.getBoolean(KEY_PARENT_WHITELISTED, false)

    fun saveWhitelist(allowed: Boolean) {
        backing.putBoolean(KEY_PARENT_WHITELISTED, allowed)
    }

    fun loadConfig(): RemotePlaySessionConfig {
        val target = RemotePlayTargetApp.fromPackage(backing.getString(KEY_TARGET_APP, null))
            ?: RemotePlayTargetApp.PXPLAY
        val modeName = backing.getString(KEY_IMMERSIVE_MODE, null)
        val mode = RemotePlayImmersiveMode.entries.firstOrNull { it.name == modeName }
            ?: RemotePlayImmersiveMode.VR_180_PANINI_DOME
        val tierName = backing.getString(KEY_UPSCALE_TIER, null)
        val tier = RemotePlayUpscaleTier.entries.firstOrNull { it.name == tierName }
            ?: RemotePlayUpscaleTier.BALANCED_4K_SGSR1
        return RemotePlaySessionConfig(
            targetApp = target,
            immersiveMode = mode,
            upscaleTier = tier,
        ).normalized()
    }

    fun saveConfig(config: RemotePlaySessionConfig) {
        val norm = config.normalized()
        backing.putString(KEY_TARGET_APP, norm.targetApp.packageName)
        backing.putString(KEY_IMMERSIVE_MODE, norm.immersiveMode.name)
        backing.putString(KEY_UPSCALE_TIER, norm.upscaleTier.name)
    }

    companion object {
        const val PREFS_NAME = "chaos_vr_remote_play"
        const val KEY_PARENT_WHITELISTED = "remote_play_parent_whitelisted"
        const val KEY_TARGET_APP = "remote_play_target_app"
        const val KEY_IMMERSIVE_MODE = "remote_play_immersive_mode"
        const val KEY_UPSCALE_TIER = "remote_play_upscale_tier"

        fun fromSharedPreferences(prefs: SharedPreferences): RemotePlayPreferencesStore =
            RemotePlayPreferencesStore(object : KeyValueStore {
                override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
                    prefs.getBoolean(key, defaultValue)

                override fun putBoolean(key: String, value: Boolean) {
                    prefs.edit().putBoolean(key, value).commit()
                }

                override fun getString(key: String, defaultValue: String?): String? =
                    prefs.getString(key, defaultValue)

                override fun putString(key: String, value: String) {
                    prefs.edit().putString(key, value).commit()
                }
            })
    }
}
