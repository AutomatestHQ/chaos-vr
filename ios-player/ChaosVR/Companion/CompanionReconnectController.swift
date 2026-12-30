// SPDX-License-Identifier: MIT
import Foundation
import Network
import SwiftUI
#if canImport(CryptoKit)
import CryptoKit
#endif
#if canImport(Security)
import Security
#endif

/// Outcome of a deduplicated manual/pull-to-refresh companion probe.
public enum CompanionRefreshOutcome: Equatable, Sendable {
    case refreshed
    case coalesced
    case unpaired
    case offline
    case cancelled
}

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
    private var refreshGeneration: UInt64 = 0
    private let onReconnectRequested: (CompanionPairingConfig, CompanionNetworkTransport, Bool) -> Void
    private let verifyCatalogHandler: @Sendable (CompanionPairingConfig, CompanionNetworkTransport, Bool) async -> Bool

    public init(
        store: CompanionPairingStore = CompanionPairingStore(),
        onReconnectRequested: @escaping (CompanionPairingConfig, CompanionNetworkTransport, Bool) -> Void = { _, _, _ in },
        verifyCatalogHandler: (@Sendable (CompanionPairingConfig, CompanionNetworkTransport, Bool) async -> Bool)? = nil
    ) {
        self.store = store
        self.onReconnectRequested = onReconnectRequested
        self.verifyCatalogHandler = verifyCatalogHandler ?? { cfg, _, preferTunnel in
            await CompanionSpkiPinnedProbe.verifyCatalog(config: cfg, preferTunnel: preferTunnel)
        }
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
        refreshGeneration &+= 1
        isRefreshing = false
        activeConfig = config
        lastSeenAt = nil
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
        refreshGeneration &+= 1
        store.clearPairing(manual: true)
        activeConfig = nil
        preferTunnel = false
        lastSeenAt = nil
        isRefreshing = false
        statusText = "Companion: Not paired. Tap Pair Companion."
    }

    /// Deduplicated manual/pull-to-refresh companion sync returning a typed outcome.
    /// Guards all post-await state updates with a monotonic generation token so unpair/re-pair
    /// during an in-flight probe can never be overwritten by a stale completion.
    public func refreshCompanionOutcome(now: Date = Date()) async -> CompanionRefreshOutcome {
        guard !isRefreshing else { return .coalesced }
        guard let cfg = activeConfig else {
            statusText = "Companion: Not paired. Tap Pair Companion."
            return .unpaired
        }
        guard activeTransport != .offline else {
            statusText = "Companion: Offline · Waiting for network"
            return .offline
        }
        refreshGeneration &+= 1
        let myGen = refreshGeneration
        let transportSnapshot = activeTransport
        let tunnelSnapshot = preferTunnel
        isRefreshing = true
        defer {
            if refreshGeneration == myGen {
                isRefreshing = false
            }
        }
        lastReconnectAt = now
        let mode = tunnelSnapshot ? "Internet" : "LAN"
        onReconnectRequested(cfg, transportSnapshot, tunnelSnapshot)
        let ok = await verifyCatalogHandler(cfg, transportSnapshot, tunnelSnapshot)
        guard !Task.isCancelled, refreshGeneration == myGen, activeConfig == cfg else {
            return .cancelled
        }
        if ok {
            lastSeenAt = now
            statusText = "Companion: \(mode) · \(cfg.host):\(cfg.port)"
            return .refreshed
        } else {
            statusText = "Companion: Offline · \(cfg.host):\(cfg.port)"
            return .offline
        }
    }

    /// Convenience boolean wrapper around `refreshCompanionOutcome(now:)`.
    @discardableResult
    public func refreshCompanion(now: Date = Date()) async -> Bool {
        await refreshCompanionOutcome(now: now) == .refreshed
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

/// Real SPKI-pinned TLSv1.3 + HMAC server-proof companion catalog probe.
/// - LAN: pins leaf cert SPKI SHA-256 + self-signed anchor validity/SAN (`SecTrustSetAnchorCertificatesOnly`, zero public CA fallback).
/// - Tunnel: validates system CA + hostname (`SecTrustEvaluateWithError`) + `X-ChaosVR-SPKI` + `X-ChaosVR-Server-Proof`.
public enum CompanionSpkiPinnedProbe {
    public static func formatHostForUrl(_ host: String) -> String {
        let trimmed = host.trimmingCharacters(in: .whitespacesAndNewlines)
        if trimmed.contains(":") && !trimmed.hasPrefix("[") {
            return "[\(trimmed)]"
        }
        return trimmed
    }

    public static func verifyCatalog(
        config: CompanionPairingConfig,
        preferTunnel: Bool,
        timeoutSec: TimeInterval = 5.0
    ) async -> Bool {
        #if canImport(CryptoKit) && canImport(Security)
        let normalizedPin = config.spkiPinHex.lowercased()
        guard normalizedPin.count == 64 else { return false }
        let usingTunnel: Bool
        let baseStr: String
        if preferTunnel, let tunnel = config.tunnelUrl {
            usingTunnel = true
            baseStr = tunnel
        } else {
            usingTunnel = false
            baseStr = "https://\(formatHostForUrl(config.host)):\(config.port)"
        }
        guard let url = URL(string: "\(baseStr)/api/v1/catalog") else { return false }
        let nonce = randomHex(byteCount: 16)
        var req = URLRequest(url: url, cachePolicy: .reloadIgnoringLocalCacheData, timeoutInterval: timeoutSec)
        req.httpMethod = "GET"
        req.setValue(config.token, forHTTPHeaderField: "X-ChaosVR-Token")
        req.setValue(nonce, forHTTPHeaderField: "X-ChaosVR-Nonce")

        let delegate = SpkiPinDelegate(expectedSpkiPinHex: normalizedPin, useSystemCaForTunnel: usingTunnel)
        let sessionCfg = URLSessionConfiguration.ephemeral
        sessionCfg.timeoutIntervalForRequest = timeoutSec
        sessionCfg.timeoutIntervalForResource = timeoutSec
        sessionCfg.tlsMinimumSupportedProtocolVersion = .TLSv13
        let session = URLSession(configuration: sessionCfg, delegate: delegate, delegateQueue: nil)
        defer { session.invalidateAndCancel() }

        do {
            let (_, response) = try await session.data(for: req)
            guard let http = response as? HTTPURLResponse, http.statusCode == 200 else { return false }
            guard let serverSpki = http.value(forHTTPHeaderField: "X-ChaosVR-SPKI")?.lowercased(),
                  constantTimeEquals(serverSpki, normalizedPin)
            else {
                return false
            }
            guard let proof = http.value(forHTTPHeaderField: "X-ChaosVR-Server-Proof")?.lowercased() else {
                return false
            }
            let expected = expectedServerProofHex(
                token: config.token,
                spkiPinHex: normalizedPin,
                nonce: nonce,
                path: "/api/v1/catalog"
            )
            return constantTimeEquals(proof, expected)
        } catch {
            return false
        }
        #else
        _ = (config, preferTunnel, timeoutSec)
        return false
        #endif
    }

    /// Extracts DER SubjectPublicKeyInfo TLV from an X.509 DER certificate for exact SPKI SHA-256 pinning.
    public static func extractSpkiDer(from certDer: Data) -> Data? {
        let bytes = [UInt8](certDer)
        guard let outer = readTlv(bytes, at: 0), outer.tag == 0x30 else { return nil }
        guard let tbs = readTlv(bytes, at: outer.valueStart), tbs.tag == 0x30 else { return nil }
        var pos = tbs.valueStart
        let tbsEnd = tbs.nextOffset
        guard pos < tbsEnd, let first = readTlv(bytes, at: pos) else { return nil }
        if first.tag == 0xA0 {
            // Optional [0] EXPLICIT version
            pos = first.nextOffset
        }
        // Skip 5 required fields: serialNumber, signature, issuer, validity, subject
        for _ in 0..<5 {
            guard pos < tbsEnd, let field = readTlv(bytes, at: pos) else { return nil }
            pos = field.nextOffset
        }
        guard pos < tbsEnd, let spki = readTlv(bytes, at: pos), spki.tag == 0x30 else { return nil }
        return Data(bytes[pos..<spki.nextOffset])
    }

    private struct DerTlv {
        let tag: UInt8
        let valueStart: Int
        let nextOffset: Int
    }

    private static func readTlv(_ bytes: [UInt8], at offset: Int) -> DerTlv? {
        guard offset + 2 <= bytes.count else { return nil }
        let tag = bytes[offset]
        let lenByte = bytes[offset + 1]
        var idx = offset + 2
        let length: Int
        if lenByte & 0x80 == 0 {
            length = Int(lenByte)
        } else {
            let count = Int(lenByte & 0x7F)
            guard count > 0, count <= 4, idx + count <= bytes.count else { return nil }
            var acc = 0
            for i in 0..<count {
                acc = (acc << 8) | Int(bytes[idx + i])
            }
            length = acc
            idx += count
        }
        guard length >= 0, idx + length <= bytes.count else { return nil }
        return DerTlv(tag: tag, valueStart: idx, nextOffset: idx + length)
    }

    #if canImport(CryptoKit)
    private static func expectedServerProofHex(token: String, spkiPinHex: String, nonce: String, path: String) -> String {
        let key = SymmetricKey(data: Data(token.utf8))
        let msg = Data("chaos-vr-v1|\(spkiPinHex)|\(nonce)|\(path)".utf8)
        let mac = HMAC<SHA256>.authenticationCode(for: msg, using: key)
        return mac.map { String(format: "%02x", $0) }.joined()
    }
    #endif

    private static func randomHex(byteCount: Int) -> String {
        var bytes = [UInt8](repeating: 0, count: byteCount)
        for i in 0..<byteCount {
            bytes[i] = UInt8.random(in: 0...255)
        }
        return bytes.map { String(format: "%02x", $0) }.joined()
    }

    private static func constantTimeEquals(_ a: String, _ b: String) -> Bool {
        let ab = [UInt8](a.utf8)
        let bb = [UInt8](b.utf8)
        guard ab.count == bb.count else { return false }
        var diff: UInt8 = 0
        for i in 0..<ab.count {
            diff |= (ab[i] ^ bb[i])
        }
        return diff == 0
    }

    #if canImport(CryptoKit) && canImport(Security)
    private final class SpkiPinDelegate: NSObject, URLSessionDelegate, @unchecked Sendable {
        private let expectedSpkiPinHex: String
        private let useSystemCaForTunnel: Bool

        init(expectedSpkiPinHex: String, useSystemCaForTunnel: Bool) {
            self.expectedSpkiPinHex = expectedSpkiPinHex
            self.useSystemCaForTunnel = useSystemCaForTunnel
        }

        func urlSession(
            _ session: URLSession,
            didReceive challenge: URLAuthenticationChallenge,
            completionHandler: @escaping (URLSession.AuthChallengeDisposition, URLCredential?) -> Void
        ) {
            guard challenge.protectionSpace.authenticationMethod == NSURLAuthenticationMethodServerTrust,
                  let trust = challenge.protectionSpace.serverTrust
            else {
                completionHandler(.cancelAuthenticationChallenge, nil)
                return
            }
            if useSystemCaForTunnel {
                var cfError: CFError?
                if SecTrustEvaluateWithError(trust, &cfError) {
                    completionHandler(.useCredential, URLCredential(trust: trust))
                } else {
                    completionHandler(.cancelAuthenticationChallenge, nil)
                }
                return
            }
            guard expectedSpkiPinHex.count == 64,
                  let certs = SecTrustCopyCertificateChain(trust) as? [SecCertificate],
                  let leaf = certs.first
            else {
                completionHandler(.cancelAuthenticationChallenge, nil)
                return
            }
            let der = SecCertificateCopyData(leaf) as Data
            guard let spki = CompanionSpkiPinnedProbe.extractSpkiDer(from: der) else {
                completionHandler(.cancelAuthenticationChallenge, nil)
                return
            }
            let digestHex = SHA256.hash(data: spki).map { String(format: "%02x", $0) }.joined()
            guard CompanionSpkiPinnedProbe.constantTimeEquals(digestHex, expectedSpkiPinHex) else {
                completionHandler(.cancelAuthenticationChallenge, nil)
                return
            }
            // Pin strictly to this verified self-signed leaf and evaluate certificate dates & host SANs (zero public CA fallback).
            SecTrustSetAnchorCertificates(trust, [leaf] as CFArray)
            SecTrustSetAnchorCertificatesOnly(trust, true)
            var cfError: CFError?
            if SecTrustEvaluateWithError(trust, &cfError) {
                completionHandler(.useCredential, URLCredential(trust: trust))
            } else {
                completionHandler(.cancelAuthenticationChallenge, nil)
            }
        }
    }
    #endif
}
