// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import org.automatest.chaosvr.ui.caliber.CaliberAsyncAction
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-JVM companion catalog lifecycle coordinator guarding Cinema tab open, manual refresh,
 * and tunnel-rotation beacon failover so stale tunnels never trap the UI in "Connecting...".
 *
 * Key invariants:
 * - State transitions (activeClient, inFlight, epochCounter) are synchronized under stateLock.
 * - Opening Cinema while a startup/failover fetch is already in flight coalesces cleanly instead
 *   of cancelling the in-flight beacon recovery or saturating the executor.
 * - Opening Cinema after a failed fetch or with an empty catalog triggers immediate beacon-backed
 *   recovery.
 * - Every completed, failed, or rejected fetch transitions statusText deterministically out of
 *   "Connecting...".
 * - Rotated tunnel configs discovered via CVRB1 beacon are atomically swapped and persisted.
 */
class CompanionCatalogCoordinator(
    private val ioExecutor: Executor,
    private val uiExecutor: Executor,
    private val fetchCatalogFn: (CompanionLanClient) -> CompanionLanClient.CatalogRecoveryResult = { client ->
        client.fetchCatalogWithBeaconRecovery(maxRetries = 1)
    },
    private val onPersistRotatedConfig: (CompanionPairingConfig) -> Unit = {},
    private val onStateChanged: (Snapshot) -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    data class Snapshot(
        val config: CompanionPairingConfig?,
        val catalog: CompanionCatalog,
        val statusText: String,
        val inFlight: Boolean,
        val lastFailed: Boolean,
        val hideHint: Boolean = false,
        val lastSeenEpochMs: Long? = null,
        val errorReason: String? = null,
    )

    private val stateLock = Any()
    private val epochCounter = AtomicLong(0L)
    private var lastNetworkTriggerMs: Long = -10_000L

    @Volatile var activeClient: CompanionLanClient? = null
        private set

    @Volatile var activeCatalog: CompanionCatalog = CompanionCatalog(emptyList(), emptyList())
        private set

    @Volatile var statusText: String = DEFAULT_UNPAIRED_STATUS
        private set

    @Volatile var inFlight: Boolean = false
        private set

    @Volatile var lastFailed: Boolean = false
        private set

    @Volatile var lastSeenEpochMs: Long? = null
        private set

    @Volatile var lastErrorReason: String? = null
        private set

    fun isCatalogEmpty(): Boolean = synchronized(stateLock) {
        activeCatalog.movies.isEmpty() && activeCatalog.experiences.isEmpty()
    }

    fun attachClient(client: CompanionLanClient, initialCatalog: CompanionCatalog = activeCatalog) {
        synchronized(stateLock) {
            epochCounter.incrementAndGet()
            activeClient = client
            activeCatalog = initialCatalog
            inFlight = false
            lastFailed = false
            lastErrorReason = null
        }
    }

    fun onStartup(client: CompanionLanClient): Boolean {
        attachClient(client, activeCatalog)
        return requestFetch(force = false)
    }

    fun onPaired(client: CompanionLanClient): Boolean {
        attachClient(client, CompanionCatalog(emptyList(), emptyList()))
        return requestFetch(force = true)
    }

    /**
     * Triggered when the user opens the Cinema tab. Coalesces with an in-flight beacon recovery
     * instead of cancelling it, and immediately retries if the catalog is empty or previously failed.
     */
    fun onCinemaTabOpened(): Boolean {
        val shouldFetch = synchronized(stateLock) {
            activeClient != null && !inFlight && (lastFailed || (activeCatalog.movies.isEmpty() && activeCatalog.experiences.isEmpty()))
        }
        return if (shouldFetch) requestFetch(force = false) else false
    }

    /**
     * Manual refresh (button tap or pull-to-refresh). Uses the in-flight dedupe lock by default
     * (`force = false`) so concurrent taps coalesce cleanly instead of stampeding the companion.
     */
    fun onManualRefresh(force: Boolean = false): Boolean = requestFetch(force = force)

    /**
     * Triggered by Android `ConnectivityManager.NetworkCallback` on Wi-Fi <-> 5G switch or
     * network restoration. Immediately updates LAN/tunnel preference and triggers beacon-backed
     * reconnect/failover while debouncing rapid same-transport flaps.
     */
    fun onNetworkSwitch(
        isCellular: Boolean,
        transportChanged: Boolean,
        nowElapsedMs: Long = System.nanoTime() / 1_000_000L,
    ): Boolean {
        val shouldFetch: Boolean
        val shouldForce: Boolean
        synchronized(stateLock) {
            val client = activeClient ?: return false
            val elapsedSinceLast = nowElapsedMs - lastNetworkTriggerMs
            if (!transportChanged && !lastFailed &&
                elapsedSinceLast < CompanionPersistencePolicy.NETWORK_SWITCH_DEBOUNCE_MS
            ) {
                return false
            }
            if (transportChanged && inFlight && elapsedSinceLast < CompanionPersistencePolicy.NETWORK_SWITCH_DEBOUNCE_MS) {
                // Coalesce rapid Wi-Fi <-> 5G flaps instead of starving in-flight beacon recovery.
                client.onNetworkTransportChanged(isCellular)
                return false
            }
            lastNetworkTriggerMs = nowElapsedMs
            client.onNetworkTransportChanged(isCellular)
            shouldFetch = transportChanged || lastFailed || (activeCatalog.movies.isEmpty() && activeCatalog.experiences.isEmpty())
            shouldForce = transportChanged
        }
        return if (shouldFetch) requestFetch(force = shouldForce) else false
    }

    /**
     * Triggered on foreground resume (parity with iOS `scenePhase == .active`).
     */
    fun onForegroundResume(nowElapsedMs: Long = System.nanoTime() / 1_000_000L): Boolean {
        val shouldFetch = synchronized(stateLock) {
            if (activeClient == null || inFlight) {
                false
            } else {
                val needsRecovery = lastFailed || (activeCatalog.movies.isEmpty() && activeCatalog.experiences.isEmpty())
                if (needsRecovery) {
                    lastNetworkTriggerMs = nowElapsedMs
                }
                needsRecovery
            }
        }
        return if (shouldFetch) requestFetch(force = false) else false
    }

    fun onCleared() {
        val snap = synchronized(stateLock) {
            epochCounter.incrementAndGet()
            inFlight = false
            lastFailed = false
            activeClient = null
            activeCatalog = CompanionCatalog(emptyList(), emptyList())
            lastSeenEpochMs = null
            lastErrorReason = null
            statusText = DEFAULT_UNPAIRED_STATUS
            snapshotLocked(hideHint = false)
        }
        uiExecutor.execute { onStateChanged(snap) }
    }

    fun requestFetch(force: Boolean = false): Boolean {
        val client: CompanionLanClient
        val epoch: Long
        val cfg: CompanionPairingConfig
        val connectingSnap: Snapshot
        synchronized(stateLock) {
            val cur = activeClient ?: return false
            if (!force && inFlight) return false
            client = cur
            epoch = epochCounter.incrementAndGet()
            inFlight = true
            lastErrorReason = null
            cfg = client.config
            statusText = "Companion: Connecting to ${cfg.displayEndpointLabel(null)}..."
            connectingSnap = snapshotLocked(hideHint = false)
        }
        uiExecutor.execute { onStateChanged(connectingSnap) }

        val task = Runnable {
            try {
                val result = fetchCatalogFn(client)
                val resolvedClient = result.updatedClient ?: client
                val resolvedCfg = result.updatedConfig ?: cfg
                val cat = result.catalog
                uiExecutor.execute {
                    val rotatedToPersist: CompanionPairingConfig?
                    val snap: Snapshot?
                    synchronized(stateLock) {
                        if (activeClient !== client || epoch != epochCounter.get()) {
                            rotatedToPersist = null
                            snap = null
                        } else {
                            inFlight = false
                            lastFailed = false
                            lastErrorReason = null
                            lastSeenEpochMs = clockMs()
                            if (result.updatedConfig != null && result.updatedClient != null) {
                                activeClient = resolvedClient
                                rotatedToPersist = resolvedCfg
                            } else {
                                rotatedToPersist = null
                            }
                            activeCatalog = cat
                            val mode = resolvedClient.activeTransportLabel()
                            val endpoint = resolvedCfg.displayEndpointLabel(mode)
                            statusText = "Companion: $mode • $endpoint (${cat.movies.size} movies, ${cat.experiences.size} rides)"
                            snap = snapshotLocked(hideHint = true)
                        }
                    }
                    if (rotatedToPersist != null) {
                        onPersistRotatedConfig(rotatedToPersist)
                    }
                    if (snap != null) {
                        onStateChanged(snap)
                    }
                }
            } catch (err: Throwable) {
                uiExecutor.execute {
                    val snap = synchronized(stateLock) {
                        if (activeClient !== client || epoch != epochCounter.get()) {
                            null
                        } else {
                            inFlight = false
                            lastFailed = true
                            lastErrorReason = CaliberAsyncAction.redactErrorReason(err.javaClass.simpleName)
                            activeCatalog = CompanionCatalog(emptyList(), emptyList())
                            statusText = "Companion: Offline • ${cfg.displayEndpointLabel(null)} [${err.javaClass.simpleName}]"
                            snapshotLocked(hideHint = false)
                        }
                    }
                    if (snap != null) {
                        onStateChanged(snap)
                    }
                }
            }
        }

        try {
            ioExecutor.execute(task)
        } catch (err: Throwable) {
            val failSnap = synchronized(stateLock) {
                if (activeClient === client && epoch == epochCounter.get()) {
                    inFlight = false
                    lastFailed = true
                    lastErrorReason = CaliberAsyncAction.redactErrorReason(err.javaClass.simpleName)
                    statusText = "Companion: Offline • ${cfg.displayEndpointLabel(null)} [${err.javaClass.simpleName}]"
                    snapshotLocked(hideHint = false)
                } else {
                    null
                }
            }
            if (failSnap != null) {
                uiExecutor.execute { onStateChanged(failSnap) }
            }
            return false
        }
        return true
    }

    private fun snapshotLocked(hideHint: Boolean): Snapshot = Snapshot(
        config = activeClient?.config,
        catalog = activeCatalog,
        statusText = statusText,
        inFlight = inFlight,
        lastFailed = lastFailed,
        hideHint = hideHint,
        lastSeenEpochMs = lastSeenEpochMs,
        errorReason = lastErrorReason,
    )

    companion object {
        const val DEFAULT_UNPAIRED_STATUS = "Companion: Not paired — tap PAIR"
    }
}
