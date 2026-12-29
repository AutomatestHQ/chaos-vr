// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.media

import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong

/**
 * Pure-JVM companion catalog lifecycle coordinator guarding Cinema tab open, manual refresh,
 * and tunnel-rotation beacon failover so stale tunnels never trap the UI in "Connecting...".
 *
 * Key invariants:
 * - Opening Cinema while a startup/failover fetch is already in flight coalesces cleanly instead
 *   of cancelling the in-flight beacon recovery or saturating the bounded I/O executor.
 * - Opening Cinema after a failed fetch or with an empty catalog triggers immediate beacon-backed
 *   recovery.
 * - Every completed or failed fetch transitions statusText deterministically out of "Connecting...".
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
) {
    data class Snapshot(
        val config: CompanionPairingConfig?,
        val catalog: CompanionCatalog,
        val statusText: String,
        val inFlight: Boolean,
        val lastFailed: Boolean,
        val hideHint: Boolean = false,
    )

    private val epochCounter = AtomicLong(0L)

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

    fun isCatalogEmpty(): Boolean = activeCatalog.movies.isEmpty() && activeCatalog.experiences.isEmpty()

    fun attachClient(client: CompanionLanClient, initialCatalog: CompanionCatalog = activeCatalog) {
        activeClient = client
        activeCatalog = initialCatalog
        lastFailed = false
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
        if (activeClient == null) return false
        if (inFlight) return false
        if (lastFailed || isCatalogEmpty()) {
            return requestFetch(force = false)
        }
        return false
    }

    fun onManualRefresh(): Boolean = requestFetch(force = true)

    fun onCleared() {
        epochCounter.incrementAndGet()
        inFlight = false
        lastFailed = false
        activeClient = null
        activeCatalog = CompanionCatalog(emptyList(), emptyList())
        statusText = DEFAULT_UNPAIRED_STATUS
        emitState(hideHint = false)
    }

    fun requestFetch(force: Boolean = false): Boolean {
        val client = activeClient ?: return false
        if (!force && inFlight) return false
        val epoch = epochCounter.incrementAndGet()
        inFlight = true
        val cfg = client.config
        statusText = "Companion: Connecting to ${cfg.displayEndpointLabel(null)}..."
        emitState(hideHint = false)
        ioExecutor.execute {
            try {
                val result = fetchCatalogFn(client)
                val resolvedClient = result.updatedClient ?: client
                val resolvedCfg = result.updatedConfig ?: cfg
                val cat = result.catalog
                uiExecutor.execute {
                    if (activeClient !== client || epoch != epochCounter.get()) return@execute
                    inFlight = false
                    lastFailed = false
                    if (result.updatedConfig != null && result.updatedClient != null) {
                        activeClient = resolvedClient
                        onPersistRotatedConfig(resolvedCfg)
                    }
                    activeCatalog = cat
                    val mode = resolvedClient.activeTransportLabel()
                    val endpoint = resolvedCfg.displayEndpointLabel(mode)
                    statusText = "Companion: $mode • $endpoint (${cat.movies.size} movies, ${cat.experiences.size} rides)"
                    emitState(hideHint = true)
                }
            } catch (err: Throwable) {
                uiExecutor.execute {
                    if (activeClient !== client || epoch != epochCounter.get()) return@execute
                    inFlight = false
                    lastFailed = true
                    activeCatalog = CompanionCatalog(emptyList(), emptyList())
                    statusText = "Companion: Offline • ${cfg.displayEndpointLabel(null)} [${err.javaClass.simpleName}]"
                    emitState(hideHint = false)
                }
            }
        }
        return true
    }

    private fun emitState(hideHint: Boolean) {
        onStateChanged(
            Snapshot(
                config = activeClient?.config,
                catalog = activeCatalog,
                statusText = statusText,
                inFlight = inFlight,
                lastFailed = lastFailed,
                hideHint = hideHint,
            ),
        )
    }

    companion object {
        const val DEFAULT_UNPAIRED_STATUS = "Companion: Not paired — tap PAIR"
    }
}
