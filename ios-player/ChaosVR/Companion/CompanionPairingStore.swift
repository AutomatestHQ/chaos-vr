// SPDX-License-Identifier: MIT
import Foundation
import Security

/// Full iOS parity with Android `CompanionPairingConfig` (`chaosvr://pair?...`).
/// Stores credentials strictly in iOS Keychain with `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`
/// using atomic update-or-insert (`SecItemUpdate` -> `SecItemAdd` on `errSecItemNotFound`) so
/// pairing survives app kill, TestFlight/App Store update, and device reboot without iCloud sync.
public struct CompanionPairingConfig: Equatable, Codable, Sendable {
    public let host: String
    public let port: Int
    public let spkiPinHex: String
    public let token: String
    public let tunnelUrl: String?
    public let relayUrl: String?

    public init(
        host: String,
        port: Int,
        spkiPinHex: String,
        token: String,
        tunnelUrl: String? = nil,
        relayUrl: String? = nil
    ) {
        self.host = host
        self.port = port
        self.spkiPinHex = spkiPinHex.lowercased()
        self.token = token
        self.tunnelUrl = Self.validateHttpsOrigin(tunnelUrl)
        self.relayUrl = Self.validateHttpsOrigin(relayUrl)
    }

    public func toPairingUri() -> String {
        var comps = URLComponents()
        comps.scheme = "chaosvr"
        comps.host = "pair"
        var items: [URLQueryItem] = [
            URLQueryItem(name: "host", value: host),
            URLQueryItem(name: "port", value: String(port)),
            URLQueryItem(name: "pin", value: spkiPinHex.lowercased()),
            URLQueryItem(name: "token", value: token),
        ]
        if let tunnel = tunnelUrl {
            items.append(URLQueryItem(name: "tunnel", value: tunnel))
        }
        if let relay = relayUrl {
            items.append(URLQueryItem(name: "relay", value: relay))
        }
        comps.queryItems = items
        if let encodedQuery = comps.percentEncodedQuery {
            comps.percentEncodedQuery = encodedQuery.replacingOccurrences(of: "+", with: "%2B")
        }
        return comps.string ?? ""
    }

    private static func containsControlChars(_ raw: String) -> Bool {
        for scalar in raw.unicodeScalars {
            let v = scalar.value
            if v < 32 || (v >= 0x7F && v <= 0x9F) || v == 0x2028 || v == 0x2029 {
                return true
            }
        }
        return false
    }

    public static func validateHttpsOrigin(_ raw: String?) -> String? {
        guard let raw else { return nil }
        for scalar in raw.unicodeScalars {
            let v = scalar.value
            if v < 32 || (v >= 0x7F && v <= 0x9F) || v == 0x2028 || v == 0x2029 || scalar == "\\" {
                return nil
            }
        }
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard !trimmed.isEmpty,
              trimmed.lowercased().hasPrefix("https://"),
              !trimmed.contains("?"),
              !trimmed.contains("#"),
              !trimmed.contains(where: { $0.isWhitespace })
        else { return nil }
        guard let comps = URLComponents(string: trimmed),
              comps.scheme?.lowercased() == "https",
              let host = comps.host, !host.isEmpty,
              comps.user == nil, comps.password == nil,
              comps.path.isEmpty || comps.path == "/"
        else { return nil }
        let portSuffix: String
        if let p = comps.port, p != 443 {
            guard (1...65535).contains(p) else { return nil }
            portSuffix = ":\(p)"
        } else {
            portSuffix = ""
        }
        let hostOut = host.contains(":") && !host.hasPrefix("[") ? "[\(host.lowercased())]" : host.lowercased()
        return "https://\(hostOut)\(portSuffix)"
    }

    public static func parsePairingUri(_ raw: String) -> CompanionPairingConfig? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let comps = URLComponents(string: trimmed),
              comps.scheme?.lowercased() == "chaosvr",
              comps.host?.lowercased() == "pair",
              let items = comps.percentEncodedQueryItems
        else { return nil }
        var map: [String: String] = [:]
        for item in items {
            guard let decodedName = item.name.replacingOccurrences(of: "+", with: "%20").removingPercentEncoding,
                  !Self.containsControlChars(decodedName)
            else { return nil }
            // Reject duplicate-key parameter pollution
            if map[decodedName] != nil { return nil }
            if let rawVal = item.value {
                // Replace only unencoded literal '+' before percent-decoding so '%2B' preserves '+'
                let formReady = rawVal.replacingOccurrences(of: "+", with: "%20")
                guard let decodedVal = formReady.removingPercentEncoding else { return nil }
                if Self.containsControlChars(decodedVal) { return nil }
                map[decodedName] = decodedVal
            }
        }
        let forbiddenHostChars = CharacterSet(charactersIn: "/\\?#@")
        guard let rawHost = map["host"],
              let host = Optional(rawHost.trimmingCharacters(in: .whitespacesAndNewlines)), !host.isEmpty,
              !host.contains(where: { $0.isWhitespace }),
              host.rangeOfCharacter(from: forbiddenHostChars) == nil,
              let portStr = map["port"]?.trimmingCharacters(in: .whitespacesAndNewlines),
              let port = Int(portStr), (1...65535).contains(port),
              let pin = map["pin"]?.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
              pin.count == 64, pin.allSatisfy({ ("0"..."9").contains($0) || ("a"..."f").contains($0) }),
              let token = map["token"]?.trimmingCharacters(in: .whitespacesAndNewlines), token.count >= 16
        else { return nil }

        let rawTunnel = map["tunnel"]
        if let t = rawTunnel, !t.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, validateHttpsOrigin(t) == nil { return nil }
        let rawRelay = map["relay"]
        if let r = rawRelay, !r.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty, validateHttpsOrigin(r) == nil { return nil }

        return CompanionPairingConfig(
            host: host,
            port: port,
            spkiPinHex: pin,
            token: token,
            tunnelUrl: validateHttpsOrigin(rawTunnel),
            relayUrl: validateHttpsOrigin(rawRelay)
        )
    }
}

/// Persistent iOS Cinema preferences mirrored cleanly in UserDefaults (survives kill/update/reboot).
public struct CinemaPreferencesMirror: Equatable, Codable, Sendable {
    public var immersiveFullscreen: Bool
    public var sgsrEnabled: Bool
    public var interpEnabled: Bool
    public var surroundPreset: Int
    public var reclineMode: Bool
    public var gazeRecenterEnabled: Bool
    public var resumePositionsMs: [String: Int64]

    public init(
        immersiveFullscreen: Bool = false,
        sgsrEnabled: Bool = true,
        interpEnabled: Bool = true,
        surroundPreset: Int = 1,
        reclineMode: Bool = false,
        gazeRecenterEnabled: Bool = false,
        resumePositionsMs: [String: Int64] = [:]
    ) {
        self.immersiveFullscreen = immersiveFullscreen
        self.sgsrEnabled = sgsrEnabled
        self.interpEnabled = interpEnabled
        self.surroundPreset = min(2, max(0, surroundPreset))
        self.reclineMode = reclineMode
        self.gazeRecenterEnabled = gazeRecenterEnabled
        self.resumePositionsMs = resumePositionsMs
    }
}

/// Hardware-backed Keychain + UserDefaults persistence store for Chaos VR iOS (thread-safe via NSLock).
public final class CompanionPairingStore: @unchecked Sendable {
    public static let keychainService = "org.automatest.chaosvr.companion"
    public static let keychainAccountPairingUri = "pairing_uri"
    public static let keyManualUnpaired = "chaosvr_manual_unpaired_v1"
    public static let keyCinemaPrefs = "chaosvr_cinema_prefs_v1"

    private let lock = NSLock()
    private let defaults: UserDefaults
    private let service: String

    public init(defaults: UserDefaults = .standard, service: String = CompanionPairingStore.keychainService) {
        self.defaults = defaults
        self.service = service
    }

    public var isManuallyUnpaired: Bool {
        lock.lock()
        defer { lock.unlock() }
        return defaults.bool(forKey: Self.keyManualUnpaired)
    }

    /// Atomically updates existing Keychain entry or inserts if missing; never deletes before writing.
    @discardableResult
    public func savePairing(_ config: CompanionPairingConfig) -> Bool {
        lock.lock()
        defer { lock.unlock() }
        let uriData = Data(config.toPairingUri().utf8)
        let matchQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: Self.keychainAccountPairingUri,
        ]
        let updateAttrs: [String: Any] = [
            kSecValueData as String: uriData,
            kSecAttrAccessible as String: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly,
        ]
        var status = SecItemUpdate(matchQuery as CFDictionary, updateAttrs as CFDictionary)
        if status == errSecItemNotFound {
            var addQuery = matchQuery
            addQuery[kSecValueData as String] = uriData
            addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
            status = SecItemAdd(addQuery as CFDictionary, nil)
        }
        if status == errSecSuccess {
            defaults.set(false, forKey: Self.keyManualUnpaired)
            return true
        }
        return false
    }

    public func loadPairing() -> CompanionPairingConfig? {
        lock.lock()
        defer { lock.unlock() }
        if defaults.bool(forKey: Self.keyManualUnpaired) { return nil }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: Self.keychainAccountPairingUri,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne,
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess,
              let data = result as? Data,
              let uri = String(data: data, encoding: .utf8)
        else { return nil }
        return CompanionPairingConfig.parsePairingUri(uri)
    }

    public func clearPairing(manual: Bool = true) {
        lock.lock()
        defer { lock.unlock() }
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: Self.keychainAccountPairingUri,
        ]
        SecItemDelete(query as CFDictionary)
        if manual {
            defaults.set(true, forKey: Self.keyManualUnpaired)
        }
    }

    public func saveCinemaPreferences(_ prefs: CinemaPreferencesMirror) {
        lock.lock()
        defer { lock.unlock() }
        if let encoded = try? JSONEncoder().encode(prefs) {
            defaults.set(encoded, forKey: Self.keyCinemaPrefs)
        }
    }

    public func loadCinemaPreferences() -> CinemaPreferencesMirror {
        lock.lock()
        defer { lock.unlock() }
        guard let data = defaults.data(forKey: Self.keyCinemaPrefs),
              let decoded = try? JSONDecoder().decode(CinemaPreferencesMirror.self, from: data)
        else { return CinemaPreferencesMirror() }
        return decoded
    }
}
