// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import javax.net.ssl.HttpsURLConnection

/**
 * Verifies pairing & preferences durability across device reboot (`ACTION_BOOT_COMPLETED`) and
 * APK upgrade (`ACTION_MY_PACKAGE_REPLACED`), and executes a hard-bounded (`<= 6.5s`, well below
 * Android's 10s `goAsync()` ANR budget) COPPA-safe background `CVRB1` rendezvous beacon refresh
 * when paired with a relay URL. Disconnects sockets immediately on timeout and verifies both
 * `manual_unpaired` and exact server identity (`host/port/spki/token`) before committing updates.
 */
class CompanionReconnectReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        if (!CompanionPersistencePolicy.isSupportedLifecycleBroadcast(action)) return

        val appCtx = context.applicationContext ?: context
        val companionPrefs = appCtx.getSharedPreferences(CompanionPairingConfig.PREFS_NAME, Context.MODE_PRIVATE)
        val cinemaPrefs = appCtx.getSharedPreferences(CinemaPreferencesState.PREFS_NAME, Context.MODE_PRIVATE)
        val report = CompanionPersistencePolicy.handleBootOrPackageReplaced(
            action = action,
            companionStore = SharedPreferencesKeyValueStore(companionPrefs, asyncApply = true),
            cinemaPrefsStore = SharedPreferencesKeyValueStore(cinemaPrefs, asyncApply = true),
            nowMs = System.currentTimeMillis(),
        )
        val cfg = report.pairingConfig
        if (!report.shouldRefreshBeaconNow || cfg == null || cfg.normalizedRelayUrl() == null) {
            return
        }

        val pendingResult = goAsync()
        val activeConn = AtomicReference<HttpsURLConnection?>(null)
        val worker = Executors.newSingleThreadExecutor { r ->
            Thread(r, "chaosvr-boot-beacon").apply { isDaemon = true }
        }
        val watchdog = Executors.newSingleThreadExecutor { r ->
            Thread(r, "chaosvr-boot-watchdog").apply { isDaemon = true }
        }
        watchdog.execute {
            val future = worker.submit {
                val relay = cfg.normalizedRelayUrl() ?: return@submit
                val beacon = EncryptedRendezvousBeacon.pollLatestBeacon(
                    token = cfg.token,
                    spkiPinHex = cfg.spkiPinHex,
                    currentTunnelUrl = cfg.normalizedTunnelUrl(),
                    relayUrl = relay,
                    connectionFactory = { url ->
                        val conn = (url.openConnection() as HttpsURLConnection).apply {
                            connectTimeout = 2_500
                            readTimeout = 3_000
                        }
                        activeConn.set(conn)
                        conn
                    },
                )
                val newTunnel = CompanionPairingConfig.validateTunnelUrl(beacon?.url)
                if (newTunnel != null && newTunnel != cfg.normalizedTunnelUrl()) {
                    val manuallyUnpaired = companionPrefs.getBoolean(CompanionPairingConfig.PREF_KEY_MANUAL_UNPAIRED, false)
                    val liveSaved = companionPrefs.getString(CompanionPairingConfig.PREF_KEY_PAIRING_URI, null)
                        ?.let { CompanionPairingConfig.parsePairingUri(it) }
                    // Guard against both explicit unpair and re-pairing to a different server while in flight.
                    if (!manuallyUnpaired && CompanionPersistencePolicy.isSameCompanionServer(liveSaved, cfg)) {
                        val updated = cfg.copy(tunnelUrl = newTunnel)
                        companionPrefs.edit()
                            .putString(CompanionPairingConfig.PREF_KEY_PAIRING_URI, updated.toPairingUri())
                            .putBoolean(CompanionPersistencePolicy.PREF_KEY_PENDING_BEACON_REFRESH, false)
                            .apply()
                    }
                }
            }
            try {
                future.get(CompanionPersistencePolicy.RECEIVER_BEACON_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            } catch (_: Throwable) {
                activeConn.getAndSet(null)?.disconnect()
                future.cancel(true)
            } finally {
                activeConn.set(null)
                pendingResult.finish()
                worker.shutdownNow()
                watchdog.shutdownNow()
            }
        }
    }

    internal class SharedPreferencesKeyValueStore(
        private val prefs: SharedPreferences,
        private val asyncApply: Boolean = false,
    ) : CompanionPersistencePolicy.KeyValueStore {
        private val pendingEdits = mutableListOf<(SharedPreferences.Editor) -> Unit>()

        override fun getString(key: String): String? = prefs.getString(key, null)
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = prefs.getBoolean(key, defaultValue)
        override fun getLong(key: String, defaultValue: Long): Long = prefs.getLong(key, defaultValue)
        override fun putString(key: String, value: String) {
            pendingEdits.add { it.putString(key, value) }
        }
        override fun putBoolean(key: String, value: Boolean) {
            pendingEdits.add { it.putBoolean(key, value) }
        }
        override fun putLong(key: String, value: Long) {
            pendingEdits.add { it.putLong(key, value) }
        }
        override fun remove(key: String) {
            pendingEdits.add { it.remove(key) }
        }
        override fun commit() {
            val ed = prefs.edit()
            pendingEdits.forEach { it(ed) }
            pendingEdits.clear()
            if (asyncApply) ed.apply() else ed.commit()
        }
    }
}
