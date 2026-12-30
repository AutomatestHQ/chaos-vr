// SPDX-License-Identifier: MIT
import Foundation
import Network
import SwiftUI

/// Transport classification mirrored with Android `ConnectivityManager.NetworkCallback`.
public enum CompanionNetworkTransport: String, Equatable, Sendable {
    case wifi = "WIFI"
    case cellular = "CELLULAR"
    case wired = "WIRED"
    case other = "OTHER"
    case offline = "OFFLINE"
}

/// iOS automatic companion reconnect controller providing full parity with Android:
/// - Restores Keychain-backed `CompanionPairingConfig` on cold launch / reboot / update.
/// - Monitors `NWPathMonitor` for Wi-Fi <-> 5G cellular switches and triggers debounced `CVRB1` failover.
/// - Triggers automatic reconnect on SwiftUI `scenePhase == .active`.
@MainActor
public final class CompanionReconnectController: ObservableObject {
    public static let networkSwitchDebounceSec: TimeInterval = 0.60

    @Published public private(set) var activeConfig: CompanionPairingConfig?
    @Published public private(set) var activeTransport: CompanionNetworkTransport = .offline
    @Published public private(set) var statusText: String = "Companion: Not paired. Tap Pair Companion."
    @Published public private(set) var preferTunnel: Bool = false
    @Published public private(set) var lastSeenAt: Date? = nil
    @Published public private(set) var isRefreshing: Bool = false

    private let store: CompanionPairingStore
    private let monitorQueue = DispatchQueue(label: "org.automatest.chaosvr.nwpath", qos: .utility)
    private nonisolated(unsafe) var pathMonitor: NWPathMonitor?
    private var lastNonOfflineTransport: CompanionNetworkTransport = .offline
    private var lastReconnectAt: Date = .distantPast
    private let onReconnectRequested: (CompanionPairingConfig, CompanionNetworkTransport, Bool) -> Void

    public init(
        store: CompanionPairingStore = CompanionPairingStore(),
        onReconnectRequested: @escaping (CompanionPairingConfig, CompanionNetworkTransport, Bool) -> Void = { _, _, _ in }
    ) {
        self.store = store
        self.onReconnectRequested = onReconnectRequested
        self.activeConfig = store.loadPairing()
        if let cfg = activeConfig {
            self.statusText = "Companion: Restored • \(cfg.host):\(cfg.port)"
        }
    }

    deinit {
        pathMonitor?.cancel()
        pathMonitor = nil
    }

    public func startNetworkMonitoring() {
        guard pathMonitor == nil else { return }
        let monitor = NWPathMonitor()
        monitor.pathUpdateHandler = { [weak self] path in
            let nextTransport = Self.classifyPath(path)
            Task { @MainActor [weak self] in
                self?.handleTransportTransition(nextTransport)
            }
        }
        pathMonitor = monitor
        monitor.start(queue: monitorQueue)
    }

    public func stopNetworkMonitoring() {
        pathMonitor?.cancel()
        pathMonitor = nil
    }

    /// SwiftUI `.onChange(of: scenePhase)` hook restoring durable pairing and triggering auto-reconnect.
    public func handleScenePhaseChange(_ phase: ScenePhase, now: Date = Date()) {
        guard phase == .active else { return }
        if store.isManuallyUnpaired {
            activeConfig = nil
            statusText = "Companion: Not paired. Tap Pair Companion."
            return
        }
        if activeConfig == nil {
            activeConfig = store.loadPairing()
        }
        guard let cfg = activeConfig, activeTransport != .offline else { return }
        triggerReconnectIfAllowed(config: cfg, transport: activeTransport, now: now)
    }

    public func handleTransportTransition(_ next: CompanionNetworkTransport, now: Date = Date()) {
        let wasOffline = (activeTransport == .offline)
        activeTransport = next
        guard let cfg = activeConfig else {
            preferTunnel = false
            return
        }
        if next == .offline {
            preferTunnel = false
            statusText = "Companion: Offline • Waiting for network"
            return
        }
        let changed = (next != lastNonOfflineTransport)
        lastNonOfflineTransport = next
        preferTunnel = (next == .cellular && cfg.tunnelUrl != nil)
        if changed || wasOffline {
            triggerReconnectIfAllowed(config: cfg, transport: next, now: now)
        }
    }

    @discardableResult
    public func updatePairedConfig(_ config: CompanionPairingConfig) -> Bool {
        guard store.savePairing(config) else { return false }
        activeConfig = config
        preferTunnel = (activeTransport == .cellular && config.tunnelUrl != nil)
        if activeTransport != .offline {
            lastReconnectAt = .distantPast
            triggerReconnectIfAllowed(config: config, transport: activeTransport, now: Date())
        } else {
            statusText = "Companion: Paired (Offline) • \(config.host):\(config.port)"
        }
        return true
    }

    public func unpair() {
        store.clearPairing(manual: true)
        activeConfig = nil
        preferTunnel = false
        lastSeenAt = nil
        isRefreshing = false
        statusText = "Companion: Not paired. Tap Pair Companion."
    }

    /// Deduplicated manual/pull-to-refresh companion sync for SwiftUI `.refreshable` and K03 controls.
    @discardableResult
    public func refreshCompanion(now: Date = Date()) async -> Bool {
        guard !isRefreshing else { return false }
        guard let cfg = activeConfig else {
            statusText = "Companion: Not paired. Tap Pair Companion."
            return false
        }
        guard activeTransport != .offline else {
            statusText = "Companion: Offline · Waiting for network"
            return false
        }
        isRefreshing = true
        defer { isRefreshing = false }
        lastReconnectAt = now
        let mode = preferTunnel ? "Internet" : "LAN"
        onReconnectRequested(cfg, activeTransport, preferTunnel)
        lastSeenAt = now
        statusText = "Companion: \(mode) · \(cfg.host):\(cfg.port)"
        return true
    }

    private func triggerReconnectIfAllowed(
        config: CompanionPairingConfig,
        transport: CompanionNetworkTransport,
        now: Date
    ) {
        guard transport != .offline else { return }
        if now.timeIntervalSince(lastReconnectAt) < Self.networkSwitchDebounceSec {
            return
        }
        lastReconnectAt = now
        let mode = preferTunnel ? "Internet" : "LAN"
        statusText = "Companion: Reconnecting (\(mode)) • \(config.host):\(config.port)"
        onReconnectRequested(config, transport, preferTunnel)
    }

    nonisolated public static func classifyPath(_ path: NWPath) -> CompanionNetworkTransport {
        guard path.status == .satisfied else { return .offline }
        if path.usesInterfaceType(.wifi) { return .wifi }
        if path.usesInterfaceType(.cellular) { return .cellular }
        if path.usesInterfaceType(.wiredEthernet) { return .wired }
        return .other
    }
}
