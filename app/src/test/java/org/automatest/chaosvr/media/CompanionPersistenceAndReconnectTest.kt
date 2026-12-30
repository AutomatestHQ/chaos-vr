// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger

class CompanionPersistenceAndReconnectTest {

    private class InMemoryKeyValueStore : CompanionPersistencePolicy.KeyValueStore {
        private val map = mutableMapOf<String, Any>()
        var commitCount = 0

        override fun getString(key: String): String? = map[key] as? String
        override fun getBoolean(key: String, defaultValue: Boolean): Boolean = (map[key] as? Boolean) ?: defaultValue
        override fun getLong(key: String, defaultValue: Long): Long = (map[key] as? Long) ?: defaultValue
        override fun putString(key: String, value: String) {
            map[key] = value
        }
        override fun putBoolean(key: String, value: Boolean) {
            map[key] = value
        }
        override fun putLong(key: String, value: Long) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
        override fun commit() {
            commitCount++
        }
    }

    private val samplePin = "a".repeat(64)
    private val sampleToken = "tok_0123456789abcdef"

    @Test
    fun bootAndPackageReplacedVerifyPairingAndCinemaPreferencesDurability() {
        val compStore = InMemoryKeyValueStore()
        val cinStore = InMemoryKeyValueStore()
        val cfg = CompanionPairingConfig(
            host = "192.168.1.44",
            port = 8765,
            spkiPinHex = samplePin,
            token = sampleToken,
            tunnelUrl = "https://vr-alpha.trycloudflare.com",
            relayUrl = "https://relay.example.org",
        )
        compStore.putString(CompanionPairingConfig.PREF_KEY_PAIRING_URI, cfg.toPairingUri())
        val savedPrefs = CinemaPreferencesState(
            immersiveFullscreen = true,
            sgsrEnabled = true,
            interpEnabled = false,
            surroundPreset = 2,
            reclineMode = true,
            gazeRecenterEnabled = true,
            preparedLocalFiles = setOf("film.mkv"),
            resumePositionsMs = mapOf("film.mkv" to 123_456L),
        )
        cinStore.putString(CinemaPreferencesState.PREF_KEY_CINEMA_STATE, savedPrefs.serialize())

        val bootReport = CompanionPersistencePolicy.handleBootOrPackageReplaced(
            action = "android.intent.action.BOOT_COMPLETED",
            companionStore = compStore,
            cinemaPrefsStore = cinStore,
            nowMs = 1_700_000_000_000L,
        )
        assertEquals(CompanionPersistencePolicy.ReceiverOutcome.DURABILITY_VERIFIED_SCHEDULE_BEACON_REFRESH, bootReport.outcome)
        assertTrue(bootReport.shouldRefreshBeaconNow)
        assertNotNull(bootReport.pairingConfig)
        assertEquals("192.168.1.44", bootReport.pairingConfig?.host)
        assertEquals(123_456L, bootReport.cinemaPreferences.resumePositionFor("film.mkv"))
        assertTrue(compStore.getBoolean(CompanionPersistencePolicy.PREF_KEY_PENDING_BEACON_REFRESH, false))
        assertEquals(1_700_000_000_000L, compStore.getLong(CompanionPersistencePolicy.PREF_KEY_LAST_BOOT_VERIFIED_MS, 0L))

        val pkgReport = CompanionPersistencePolicy.handleBootOrPackageReplaced(
            action = "android.intent.action.MY_PACKAGE_REPLACED",
            companionStore = compStore,
            cinemaPrefsStore = cinStore,
            nowMs = 1_700_000_010_000L,
        )
        assertEquals(CompanionPersistencePolicy.ReceiverOutcome.DURABILITY_VERIFIED_SCHEDULE_BEACON_REFRESH, pkgReport.outcome)
        assertEquals("android.intent.action.MY_PACKAGE_REPLACED", compStore.getString(CompanionPersistencePolicy.PREF_KEY_LAST_RECEIVER_ACTION))
    }

    @Test
    fun bootReceiverRespectsManualUnpairAndCoppaZeroEgressWhenUnpaired() {
        val compStore = InMemoryKeyValueStore()
        val cinStore = InMemoryKeyValueStore()

        val unpaired = CompanionPersistencePolicy.handleBootOrPackageReplaced(
            action = "android.intent.action.BOOT_COMPLETED",
            companionStore = compStore,
            cinemaPrefsStore = cinStore,
            nowMs = 1000L,
        )
        assertEquals(CompanionPersistencePolicy.ReceiverOutcome.NO_OP_UNPAIRED, unpaired.outcome)
        assertFalse(unpaired.shouldRefreshBeaconNow)

        compStore.putBoolean(CompanionPairingConfig.PREF_KEY_MANUAL_UNPAIRED, true)
        val manual = CompanionPersistencePolicy.handleBootOrPackageReplaced(
            action = "android.intent.action.MY_PACKAGE_REPLACED",
            companionStore = compStore,
            cinemaPrefsStore = cinStore,
            nowMs = 2000L,
        )
        assertEquals(CompanionPersistencePolicy.ReceiverOutcome.NO_OP_MANUALLY_UNPAIRED, manual.outcome)
        assertNull(manual.pairingConfig)
        assertFalse(manual.shouldRefreshBeaconNow)

        compStore.putBoolean(CompanionPairingConfig.PREF_KEY_MANUAL_UNPAIRED, false)
        val lanOnlyCfg = CompanionPairingConfig("192.168.1.9", 8765, samplePin, sampleToken)
        compStore.putString(CompanionPairingConfig.PREF_KEY_PAIRING_URI, lanOnlyCfg.toPairingUri())
        val lanReport = CompanionPersistencePolicy.handleBootOrPackageReplaced(
            action = "android.intent.action.BOOT_COMPLETED",
            companionStore = compStore,
            cinemaPrefsStore = cinStore,
            nowMs = 3000L,
        )
        assertEquals(CompanionPersistencePolicy.ReceiverOutcome.DURABILITY_VERIFIED_LAN_ONLY, lanReport.outcome)
        assertFalse(lanReport.shouldRefreshBeaconNow)

        val ignored = CompanionPersistencePolicy.handleBootOrPackageReplaced(
            action = "android.intent.action.AIRPLANE_MODE",
            companionStore = compStore,
            cinemaPrefsStore = cinStore,
            nowMs = 4000L,
        )
        assertEquals(CompanionPersistencePolicy.ReceiverOutcome.NO_OP_UNSUPPORTED_ACTION, ignored.outcome)
    }

    @Test
    fun networkSwitchDispatchesUiStateOnlyOnUiExecutorAndDebouncesOfflineFlaps() {
        val tracker = CompanionPersistencePolicy.NetworkSwitchTracker(debounceMs = 600L)
        assertEquals(
            CompanionPersistencePolicy.NetworkReconnectAction.IGNORE_OFFLINE,
            tracker.onTransportChanged(CompanionPersistencePolicy.NetworkTransport.OFFLINE, true, 100L),
        )
        assertEquals(
            CompanionPersistencePolicy.NetworkReconnectAction.IGNORE_UNPAIRED,
            tracker.onTransportChanged(CompanionPersistencePolicy.NetworkTransport.WIFI, false, 200L),
        )
        val cellDecision = tracker.recordTransition(CompanionPersistencePolicy.NetworkTransport.CELLULAR, true, 500L)
        assertEquals(CompanionPersistencePolicy.NetworkReconnectAction.FAILOVER_CELLULAR_TUNNEL, cellDecision.action)
        assertTrue(cellDecision.transportChanged)
        assertEquals(CompanionPersistencePolicy.NetworkTransport.CELLULAR, tracker.currentTransport())

        // Routine RSSI / capability update on the SAME already-online transport must NEVER re-trigger fetches
        assertEquals(
            CompanionPersistencePolicy.NetworkReconnectAction.IGNORE_SAME_TRANSPORT,
            tracker.onTransportChanged(CompanionPersistencePolicy.NetworkTransport.CELLULAR, true, 5_000L),
        )

        // Brief OFFLINE drop followed by same CELLULAR within debounce window must still debounce
        assertEquals(
            CompanionPersistencePolicy.NetworkReconnectAction.IGNORE_OFFLINE,
            tracker.onTransportChanged(CompanionPersistencePolicy.NetworkTransport.OFFLINE, true, 5_100L),
        )
        assertEquals(
            CompanionPersistencePolicy.NetworkReconnectAction.FAILOVER_CELLULAR_TUNNEL,
            tracker.onTransportChanged(CompanionPersistencePolicy.NetworkTransport.CELLULAR, true, 5_800L),
        )

        // Server identity equality check prevents stale boot beacon from clobbering newly paired host
        val otherCfg = CompanionPairingConfig("192.168.1.99", 8765, samplePin, sampleToken)
        assertTrue(CompanionPersistencePolicy.isSameCompanionServer(otherCfg, otherCfg.copy(tunnelUrl = "https://t.example.org")))
        assertFalse(CompanionPersistencePolicy.isSameCompanionServer(otherCfg, otherCfg.copy(host = "192.168.1.100")))

        // Genuine switch back to Wi-Fi past min window reconnects LAN/tunnel
        val wifiDecision = tracker.recordTransition(CompanionPersistencePolicy.NetworkTransport.WIFI, true, 6_500L)
        assertEquals(CompanionPersistencePolicy.NetworkReconnectAction.RECONNECT_LAN_OR_TUNNEL, wifiDecision.action)
        assertTrue(wifiDecision.transportChanged)

        // Verify CompanionCatalogCoordinator dispatches onStateChanged ONLY via uiExecutor (never synchronously on caller thread)
        val uiDispatchCount = AtomicInteger(0)
        val uiQueue = ArrayDeque<Runnable>()
        val deferredUiExec = Executor { r ->
            uiDispatchCount.incrementAndGet()
            uiQueue.addLast(r)
        }
        val directIoExec = Executor { it.run() }
        val fetchCalls = AtomicInteger(0)
        val rotatedSaved = mutableListOf<CompanionPairingConfig>()
        val uiCallbacksSeen = AtomicInteger(0)
        val cfg = CompanionPairingConfig(
            host = "192.168.1.44",
            port = 8765,
            spkiPinHex = samplePin,
            token = sampleToken,
            tunnelUrl = "https://old-tunnel.trycloudflare.com",
            relayUrl = "https://relay.example.org",
        )
        val rotatedCfg = cfg.copy(tunnelUrl = "https://new-tunnel.trycloudflare.com")
        val client = CompanionLanClient(cfg)

        val coordinator = CompanionCatalogCoordinator(
            ioExecutor = directIoExec,
            uiExecutor = deferredUiExec,
            fetchCatalogFn = { _ ->
                fetchCalls.incrementAndGet()
                CompanionLanClient.CatalogRecoveryResult(
                    catalog = CompanionCatalog(emptyList(), emptyList()),
                    updatedConfig = rotatedCfg,
                    updatedClient = CompanionLanClient(rotatedCfg),
                )
            },
            onPersistRotatedConfig = { rotatedSaved.add(it) },
            onStateChanged = { uiCallbacksSeen.incrementAndGet() },
        )
        coordinator.attachClient(client)

        // Switching to cellular queues UI updates strictly on uiExecutor (0 synchronous callbacks on ConnectivityThread)
        assertTrue(coordinator.onNetworkSwitch(isCellular = true, transportChanged = true, nowElapsedMs = 2_000L))
        assertEquals(0, uiCallbacksSeen.get())
        assertTrue(uiDispatchCount.get() >= 2)
        while (uiQueue.isNotEmpty()) uiQueue.removeFirst().run()
        assertEquals(1, fetchCalls.get())
        assertEquals(1, rotatedSaved.size)
        assertEquals("https://new-tunnel.trycloudflare.com", rotatedSaved.first().tunnelUrl)

        // Rapid same-transport callback within debounce window does not stampede
        assertFalse(coordinator.onNetworkSwitch(isCellular = true, transportChanged = false, nowElapsedMs = 2_100L))
        assertEquals(1, fetchCalls.get())

        // Switching back to Wi-Fi clears tunnel preference & triggers immediate LAN probe
        assertTrue(coordinator.onNetworkSwitch(isCellular = false, transportChanged = true, nowElapsedMs = 3_000L))
        while (uiQueue.isNotEmpty()) uiQueue.removeFirst().run()
        assertEquals(2, fetchCalls.get())
        assertFalse(coordinator.activeClient!!.isUsingTunnel())

        // Foreground resume when catalog is empty triggers reconnect
        assertTrue(coordinator.onForegroundResume(nowElapsedMs = 4_000L))
        while (uiQueue.isNotEmpty()) uiQueue.removeFirst().run()
        assertEquals(3, fetchCalls.get())
    }
}
