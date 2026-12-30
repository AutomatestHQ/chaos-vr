// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

/**
 * Pure-JVM persistence & automatic companion reconnect policy for Android (`#106`).
 *
 * Guarantees:
 * - Pairing URI (`chaos_vr_companion`) and Cinema preferences (`chaos_vr_prefs`) survive process kill,
 *   APK update (`ACTION_MY_PACKAGE_REPLACED`), and device reboot (`ACTION_BOOT_COMPLETED`).
 * - Respects explicit `manualUnpaired == true` (never resurrects sealed owner asset).
 * - Preserves COPPA zero-egress: never performs any network I/O when unpaired or without relay URL.
 * - Atomically tracks Wi-Fi <-> 5G cellular `NetworkCallback` transitions, ignoring routine
 *   same-transport RSSI/link-bandwidth capability updates and unknown/VPN transports.
 */
object CompanionPersistencePolicy {
    const val PREF_KEY_LAST_BOOT_VERIFIED_MS = "last_boot_verified_ms"
    const val PREF_KEY_PENDING_BEACON_REFRESH = "pending_beacon_refresh"
    const val PREF_KEY_LAST_RECEIVER_ACTION = "last_receiver_action"
    const val NETWORK_SWITCH_DEBOUNCE_MS = 600L
    const val RECEIVER_BEACON_TIMEOUT_MS = 6_500L

    enum class NetworkTransport {
        WIFI,
        CELLULAR,
        ETHERNET,
        OTHER,
        OFFLINE,
    }

    enum class ReceiverOutcome {
        NO_OP_UNSUPPORTED_ACTION,
        NO_OP_MANUALLY_UNPAIRED,
        NO_OP_UNPAIRED,
        DURABILITY_VERIFIED_LAN_ONLY,
        DURABILITY_VERIFIED_SCHEDULE_BEACON_REFRESH,
    }

    enum class NetworkReconnectAction {
        IGNORE_OFFLINE,
        IGNORE_DEBOUNCED,
        IGNORE_UNPAIRED,
        IGNORE_SAME_TRANSPORT,
        RECONNECT_LAN_OR_TUNNEL,
        FAILOVER_CELLULAR_TUNNEL,
    }

    data class TransitionDecision(
        val previousTransport: NetworkTransport,
        val nextTransport: NetworkTransport,
        val transportChanged: Boolean,
        val recoveredFromOffline: Boolean,
        val action: NetworkReconnectAction,
    )

    data class DurabilityReport(
        val outcome: ReceiverOutcome,
        val pairingConfig: CompanionPairingConfig?,
        val cinemaPreferences: CinemaPreferencesState,
        val shouldRefreshBeaconNow: Boolean,
        val verifiedAtMs: Long,
    )

    interface KeyValueStore {
        fun getString(key: String): String?
        fun getBoolean(key: String, defaultValue: Boolean): Boolean
        fun getLong(key: String, defaultValue: Long): Long
        fun putString(key: String, value: String)
        fun putBoolean(key: String, value: Boolean)
        fun putLong(key: String, value: Long)
        fun remove(key: String)
        fun commit()
    }

    fun isSupportedLifecycleBroadcast(action: String?): Boolean =
        action == "android.intent.action.BOOT_COMPLETED" ||
            action == "android.intent.action.MY_PACKAGE_REPLACED"

    fun isSameCompanionServer(a: CompanionPairingConfig?, b: CompanionPairingConfig?): Boolean {
        if (a == null || b == null) return false
        return a.host.equals(b.host, ignoreCase = true) &&
            a.port == b.port &&
            a.spkiPinHex.equals(b.spkiPinHex, ignoreCase = true) &&
            a.token == b.token
    }

    /**
     * Evaluates durability across reboot (`BOOT_COMPLETED`) and APK upgrade (`MY_PACKAGE_REPLACED`),
     * recording verified markers without violating COPPA zero-egress or explicit unpair.
     */
    fun handleBootOrPackageReplaced(
        action: String?,
        companionStore: KeyValueStore,
        cinemaPrefsStore: KeyValueStore,
        nowMs: Long,
    ): DurabilityReport {
        val cinemaPrefs = CinemaPreferencesState.deserialize(
            cinemaPrefsStore.getString(CinemaPreferencesState.PREF_KEY_CINEMA_STATE),
        ).normalized()
        if (!isSupportedLifecycleBroadcast(action)) {
            return DurabilityReport(
                outcome = ReceiverOutcome.NO_OP_UNSUPPORTED_ACTION,
                pairingConfig = null,
                cinemaPreferences = cinemaPrefs,
                shouldRefreshBeaconNow = false,
                verifiedAtMs = nowMs,
            )
        }
        val manuallyUnpaired = companionStore.getBoolean(CompanionPairingConfig.PREF_KEY_MANUAL_UNPAIRED, false)
        if (manuallyUnpaired) {
            companionStore.putBoolean(PREF_KEY_PENDING_BEACON_REFRESH, false)
            companionStore.putLong(PREF_KEY_LAST_BOOT_VERIFIED_MS, nowMs)
            companionStore.putString(PREF_KEY_LAST_RECEIVER_ACTION, action!!)
            companionStore.commit()
            return DurabilityReport(
                outcome = ReceiverOutcome.NO_OP_MANUALLY_UNPAIRED,
                pairingConfig = null,
                cinemaPreferences = cinemaPrefs,
                shouldRefreshBeaconNow = false,
                verifiedAtMs = nowMs,
            )
        }
        val rawUri = companionStore.getString(CompanionPairingConfig.PREF_KEY_PAIRING_URI)
        val parsed = rawUri?.let { CompanionPairingConfig.parsePairingUri(it) }
        if (parsed == null) {
            companionStore.putBoolean(PREF_KEY_PENDING_BEACON_REFRESH, false)
            companionStore.putLong(PREF_KEY_LAST_BOOT_VERIFIED_MS, nowMs)
            companionStore.putString(PREF_KEY_LAST_RECEIVER_ACTION, action!!)
            companionStore.commit()
            return DurabilityReport(
                outcome = ReceiverOutcome.NO_OP_UNPAIRED,
                pairingConfig = null,
                cinemaPreferences = cinemaPrefs,
                shouldRefreshBeaconNow = false,
                verifiedAtMs = nowMs,
            )
        }
        val hasRelayOrTunnel = parsed.normalizedRelayUrl() != null || parsed.normalizedTunnelUrl() != null
        companionStore.putString(CompanionPairingConfig.PREF_KEY_PAIRING_URI, parsed.toPairingUri())
        companionStore.putBoolean(PREF_KEY_PENDING_BEACON_REFRESH, hasRelayOrTunnel)
        companionStore.putLong(PREF_KEY_LAST_BOOT_VERIFIED_MS, nowMs)
        companionStore.putString(PREF_KEY_LAST_RECEIVER_ACTION, action!!)
        companionStore.commit()

        val outcome = if (hasRelayOrTunnel) {
            ReceiverOutcome.DURABILITY_VERIFIED_SCHEDULE_BEACON_REFRESH
        } else {
            ReceiverOutcome.DURABILITY_VERIFIED_LAN_ONLY
        }
        return DurabilityReport(
            outcome = outcome,
            pairingConfig = parsed,
            cinemaPreferences = cinemaPrefs,
            shouldRefreshBeaconNow = hasRelayOrTunnel,
            verifiedAtMs = nowMs,
        )
    }

    /**
     * Thread-safe atomic monotonic debouncer & transport classifier for Android `NetworkCallback`.
     * Ignores routine same-transport `onCapabilitiesChanged` RSSI updates (preventing beacon/LAN storms)
     * and triggers only on genuine transport switches or `OFFLINE -> online` recovery.
     */
    class NetworkSwitchTracker(
        private val debounceMs: Long = NETWORK_SWITCH_DEBOUNCE_MS,
    ) {
        private var lastTransport: NetworkTransport = NetworkTransport.OFFLINE
        private var lastNonOfflineTransport: NetworkTransport = NetworkTransport.OFFLINE
        private var lastTriggerElapsedMs: Long = -10_000L

        @Synchronized
        fun currentTransport(): NetworkTransport = lastTransport

        @Synchronized
        fun recordTransition(
            next: NetworkTransport,
            hasPairedCompanion: Boolean,
            nowElapsedMs: Long,
        ): TransitionDecision {
            val prev = lastTransport
            val prevOnline = lastNonOfflineTransport
            lastTransport = next
            if (next == NetworkTransport.OFFLINE) {
                return TransitionDecision(prev, next, prev != next, false, NetworkReconnectAction.IGNORE_OFFLINE)
            }
            val recoveredFromOffline = (prev == NetworkTransport.OFFLINE)
            val effectiveChanged = prevOnline != next
            lastNonOfflineTransport = next
            if (!hasPairedCompanion) {
                return TransitionDecision(prev, next, effectiveChanged, recoveredFromOffline, NetworkReconnectAction.IGNORE_UNPAIRED)
            }
            // Routine RSSI / link-bandwidth update on the same already-online transport must NEVER re-trigger fetches.
            if (!effectiveChanged && !recoveredFromOffline) {
                return TransitionDecision(prev, next, false, false, NetworkReconnectAction.IGNORE_SAME_TRANSPORT)
            }
            val elapsed = nowElapsedMs - lastTriggerElapsedMs
            if (recoveredFromOffline && !effectiveChanged && elapsed < debounceMs) {
                return TransitionDecision(prev, next, false, true, NetworkReconnectAction.IGNORE_DEBOUNCED)
            }
            if (effectiveChanged && prevOnline != NetworkTransport.OFFLINE && elapsed < (debounceMs / 2L)) {
                return TransitionDecision(prev, next, true, recoveredFromOffline, NetworkReconnectAction.IGNORE_DEBOUNCED)
            }
            lastTriggerElapsedMs = nowElapsedMs
            val action = if (next == NetworkTransport.CELLULAR) {
                NetworkReconnectAction.FAILOVER_CELLULAR_TUNNEL
            } else {
                NetworkReconnectAction.RECONNECT_LAN_OR_TUNNEL
            }
            return TransitionDecision(prev, next, effectiveChanged, recoveredFromOffline, action)
        }

        fun onTransportChanged(
            next: NetworkTransport,
            hasPairedCompanion: Boolean,
            nowElapsedMs: Long,
        ): NetworkReconnectAction = recordTransition(next, hasPairedCompanion, nowElapsedMs).action
    }
}
