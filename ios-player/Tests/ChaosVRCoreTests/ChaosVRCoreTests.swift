// SPDX-License-Identifier: MIT
import Foundation
import XCTest
@testable import ChaosVRCore

final class ChaosVRCoreTests: XCTestCase {
    func testSafetyAndCoppaInvariants() {
        XCTAssertTrue(ChaosVrSafetyInvariants.coppaZeroMicrophone)
        XCTAssertTrue(ChaosVrSafetyInvariants.coppaZeroCamera)
        XCTAssertTrue(ChaosVrSafetyInvariants.coppaZeroTelemetry)
        XCTAssertEqual(ChaosVrSafetyInvariants.maxStereoDisparityDeg, 1.5, accuracy: 0.0001)
        XCTAssertEqual(ChaosVrSafetyInvariants.maxWcagFlashHz, 3.0, accuracy: 0.0001)
        XCTAssertEqual(ChaosVrSafetyInvariants.maxAcousticDba, 82.0, accuracy: 0.0001)
        XCTAssertEqual(ChaosVrSafetyInvariants.restBreakDurationSeconds, 20)
        XCTAssertFalse(ChaosVrSafetyInvariants.restSanctuarySkippable)
    }

    func testPairingUriRoundTripAndHardening() {
        let pin = String(repeating: "a", count: 64)
        let raw = "chaosvr://pair?host=192.168.1.50&port=8765&pin=\(pin)&token=tok%2Balpha+beta012345&tunnel=https%3A%2F%2Fvr.example.com&relay=https%3A%2F%2Frelay.example.com%3A8443"
        let parsed = CompanionPairingConfig.parsePairingUri(raw)
        XCTAssertNotNil(parsed)
        XCTAssertEqual(parsed?.host, "192.168.1.50")
        XCTAssertEqual(parsed?.port, 8765)
        XCTAssertEqual(parsed?.spkiPinHex, pin)
        XCTAssertEqual(parsed?.token, "tok+alpha beta012345")
        XCTAssertEqual(parsed?.tunnelUrl, "https://vr.example.com")
        XCTAssertEqual(parsed?.relayUrl, "https://relay.example.com:8443")

        // Round-trip re-parse must preserve all fields including literal '+' encoded as %2B
        let serialized = parsed?.toPairingUri() ?? ""
        XCTAssertTrue(serialized.contains("tok%2Balpha"))
        let reparsed = CompanionPairingConfig.parsePairingUri(serialized)
        XCTAssertEqual(reparsed, parsed)

        // Reject duplicate query parameters, insecure origins, invalid pin, short token, and control chars
        XCTAssertNil(CompanionPairingConfig.parsePairingUri(raw + "&host=evil.local"))
        XCTAssertNil(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=1.2.3.4&port=8765&pin=short&token=0123456789abcdef"))
        XCTAssertNil(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=1.2.3.4&port=8765&pin=\(pin)&token=short"))
        XCTAssertNil(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=1.2.3.4%0D%0A&port=8765&pin=\(pin)&token=0123456789abcdef"))
        XCTAssertNil(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=1.2.3.4&port=8765&pin=\(pin)&token=0123456789abcd%0Aef"))
        XCTAssertNil(CompanionPairingConfig.parsePairingUri("chaosvr://pair?host=1.2.3.4&port=8765&pin=\(pin)&token=0123456789abcdef&tunnel=http://insecure.example"))
        XCTAssertNil(CompanionPairingConfig.validateHttpsOrigin("https://user:pass@evil.example"))
        XCTAssertNil(CompanionPairingConfig.validateHttpsOrigin("https://evil.example/path"))
        XCTAssertNil(CompanionPairingConfig.validateHttpsOrigin("https://evil.example\r\nX-Hdr:1"))
    }

    func testCinemaPreferencesMirrorClamping() {
        let low = CinemaPreferencesMirror(surroundPreset: -5)
        let high = CinemaPreferencesMirror(surroundPreset: 99)
        XCTAssertEqual(low.surroundPreset, 0)
        XCTAssertEqual(high.surroundPreset, 2)
    }

    @MainActor
    func testCaliberVrTokensMotionAndAll12Components() {
        XCTAssertEqual(CaliberVrTokens.designSystemVersion, "2.1")
        XCTAssertEqual(CaliberVrTokens.dataGeometry, "caliber-v1")
        XCTAssertFalse(CaliberVrTokens.productionTunerEnabled)
        XCTAssertTrue(CaliberVrTokens.caDisableMinimumFrameDurationOnPhone)
        XCTAssertEqual(CaliberVrTokens.iosMinHitTargetPt, 48.0)
        XCTAssertEqual(CaliberVrTokens.accentHex(darkTheme: true), "#4ADE32")
        XCTAssertEqual(CaliberVrTokens.accentHex(darkTheme: false), "#3C8527")
        XCTAssertEqual(CaliberVrMotion.allLaws.count, 10)
        XCTAssertEqual(CaliberComponentKind.allCases.count, 12)
        XCTAssertEqual(CaliberComponentState.allCases.count, 8)

        XCTAssertEqual(CaliberVrMotion.enforceHitTargetPt(24.0), 48.0)
        XCTAssertEqual(CaliberVrMotion.enforceHitTargetPt(56.0), 56.0)
        XCTAssertEqual(CaliberVrMotion.enforceHitTargetPt(.nan), 48.0)
        XCTAssertTrue(CaliberVrMotion.allowsPrimaryCtaCount(1))
        XCTAssertFalse(CaliberVrMotion.allowsPrimaryCtaCount(2))
        XCTAssertTrue(CaliberVrMotion.withinDohertyBudget(feedbackMs: 80, settleMs: 320))
        XCTAssertFalse(CaliberVrMotion.withinDohertyBudget(feedbackMs: 120, settleMs: 320))
        XCTAssertEqual(CaliberVrMotion.frequencyZeroDurationMs(requestedMs: 200, highFrequency: true, reduceMotion: false), 0)
        XCTAssertEqual(CaliberVrMotion.frequencyZeroDurationMs(requestedMs: 200, highFrequency: false, reduceMotion: true), 0)
        XCTAssertEqual(CaliberVrMotion.reducedMotionMs, 0)
        XCTAssertEqual(CaliberVrMotion.confirmPulseDurationMs(reduceMotion: false), 220)
        XCTAssertEqual(CaliberVrMotion.confirmPulseDurationMs(reduceMotion: true), 0)
        XCTAssertEqual(CaliberVrMotion.confirmPulseScale(pressed: true, reduceMotion: false), 0.96, accuracy: 0.0001)
        XCTAssertEqual(CaliberVrMotion.confirmPulseScale(pressed: true, reduceMotion: true), 1.0, accuracy: 0.0001)
        XCTAssertNil(CaliberVrMotion.confirmPulseAnimation(reduceMotion: true))
        XCTAssertNotNil(CaliberVrMotion.confirmPulseAnimation(reduceMotion: false))
        XCTAssertEqual(CaliberVrMotion.opticalIconSwapDurationMs(reduceMotion: false), 180)
        XCTAssertEqual(CaliberVrMotion.opticalIconSwapDurationMs(reduceMotion: true), 0)
        XCTAssertEqual(CaliberVrMotion.opticalIconSwapScale(swapping: true, reduceMotion: false), 0.88, accuracy: 0.0001)
        XCTAssertEqual(CaliberVrMotion.opticalIconSwapScale(swapping: true, reduceMotion: true), 1.0, accuracy: 0.0001)
        XCTAssertNil(CaliberVrMotion.opticalIconSwapAnimation(reduceMotion: true))
        XCTAssertNotNil(CaliberVrMotion.opticalIconSwapAnimation(reduceMotion: false))
        XCTAssertEqual(CaliberVrTokens.primaryCtaFillHex, "#3C8527")
        XCTAssertEqual(CaliberVrTokens.primaryCtaTextHex, "#FFFFFF")
        XCTAssertGreaterThanOrEqual(CaliberVrTokens.contrastRatio("#FFFFFF", "#3C8527") ?? 0.0, 4.55)
        XCTAssertTrue(CaliberVrTokens.isValidPrimaryCtaContrast(backgroundHex: "#3C8527", foregroundHex: "#FFFFFF"))
        XCTAssertFalse(CaliberVrTokens.isValidPrimaryCtaContrast(backgroundHex: "#3C8527", foregroundHex: "#4ADE32"))
        XCTAssertEqual(CaliberVrMotion.rubberBandOffset(distance: .nan, range: 200), 0)
        XCTAssertGreaterThan(CaliberVrMotion.rubberBandOffset(distance: 100, range: 200), 0)

        for kind in CaliberComponentKind.allCases {
            for state in CaliberComponentState.allCases {
                let style = kind.stateStyle(for: state, darkTheme: true, reduceMotion: false)
                XCTAssertNotEqual(style.containerHex.uppercased(), "#" + "005596")
                XCTAssertNotEqual(style.borderHex.uppercased(), "#" + "005596")
                XCTAssertNotEqual(style.contentHex.uppercased(), "#" + "005596")
            }
        }
    }

    func testInfoXtoolPlistCoppaZeroMicAndZeroCameraParity() throws {
        let packageRoot = URL(fileURLWithPath: #filePath)
            .deletingLastPathComponent()
            .deletingLastPathComponent()
            .deletingLastPathComponent()
        let plistURL = packageRoot.appendingPathComponent("Support/Info.xtool.plist")
        let data = try Data(contentsOf: plistURL)
        let raw = try PropertyListSerialization.propertyList(from: data, options: [], format: nil)
        let dict = try XCTUnwrap(raw as? [String: Any])
        XCTAssertEqual(dict["CFBundleDisplayName"] as? String, "Chaos VR")
        XCTAssertNil(dict["NSMicrophoneUsageDescription"])
        XCTAssertNil(dict["NSCameraUsageDescription"])
        XCTAssertNil(dict["NSUserTrackingUsageDescription"])
        let ats = try XCTUnwrap(dict["NSAppTransportSecurity"] as? [String: Any])
        XCTAssertEqual(ats["NSAllowsArbitraryLoads"] as? Bool, false)
    }

    @MainActor
    func testReconnectControllerTransportAndOfflineTransitions() {
        let suiteName = "org.automatest.chaosvr.tests.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let store = CompanionPairingStore(defaults: defaults, service: suiteName)
        let ctrl = CompanionReconnectController(store: store)

        XCTAssertNil(ctrl.activeConfig)
        XCTAssertEqual(ctrl.activeTransport, .offline)
        ctrl.handleTransportTransition(.wifi)
        XCTAssertEqual(ctrl.activeTransport, .wifi)
        XCTAssertFalse(ctrl.preferTunnel)
        ctrl.handleTransportTransition(.offline)
        XCTAssertEqual(ctrl.activeTransport, .offline)
        ctrl.unpair()
        XCTAssertTrue(store.isManuallyUnpaired)
    }

    @MainActor
    func testCaliberAsyncActionFourPhaseLifecycleAndReconnectRefresh() async {
        let controller = CaliberAsyncActionController(idleLabel: "Refresh")
        XCTAssertEqual(controller.phase, .idle)
        XCTAssertEqual(controller.currentLabel, "Refresh")
        XCTAssertEqual(CaliberAsyncActionTokens.pressScale(reduceMotion: false), 0.97, accuracy: 0.0001)
        XCTAssertEqual(CaliberAsyncActionTokens.pressScale(reduceMotion: true), 1.0, accuracy: 0.0001)
        XCTAssertEqual(CaliberAsyncActionTokens.minEnterScale, 0.92, accuracy: 0.0001)
        XCTAssertEqual(CaliberAsyncActionTokens.enterStartScale(reduceMotion: false), 0.92, accuracy: 0.0001)
        XCTAssertEqual(CaliberAsyncActionTokens.enterStartScale(reduceMotion: true), 1.0, accuracy: 0.0001)
        XCTAssertEqual(CaliberAsyncActionTokens.sizerLabels(idleLabel: "Refresh"), ["Refresh", "Syncing", "✓ Updated", "Retry"])
        XCTAssertEqual(CaliberAsyncActionTokens.sizerLabels(idleLabel: "Retry"), ["Retry", "Syncing", "✓ Updated"])
        XCTAssertEqual(CaliberAsyncActionTokens.opticalAlignmentTolerancePt, 1.0, accuracy: 0.0001)
        XCTAssertEqual(CaliberAsyncActionTokens.opticalSwapDurationMs(reduceMotion: false), 180)
        XCTAssertEqual(CaliberAsyncActionTokens.opticalSwapDurationMs(reduceMotion: true), 0)
        XCTAssertEqual(CaliberAsyncActionTokens.confirmPulseDurationMs(reduceMotion: false), 220)
        XCTAssertEqual(CaliberAsyncActionTokens.confirmPulseDurationMs(reduceMotion: true), 0)

        // In-flight dedupe lock rejects concurrent taps while loading
        XCTAssertTrue(controller.beginAction())
        XCTAssertEqual(controller.phase, .loading)
        XCTAssertEqual(controller.lastHapticCue, .tap)
        XCTAssertFalse(controller.beginAction())

        // Success phase transitions to "✓ Updated" with confirm haptic and freshness timestamp
        let now = Date(timeIntervalSince1970: 1_766_952_000)
        XCTAssertTrue(controller.completeSuccess(now: now, autoReset: false))
        XCTAssertEqual(controller.phase, .success)
        XCTAssertEqual(controller.currentLabel, "✓ Updated")
        XCTAssertEqual(controller.lastHapticCue, .confirm)
        XCTAssertEqual(controller.lastUpdatedAt, now)
        XCTAssertEqual(CaliberAsyncActionTokens.formatRelativeAge(lastSeen: now, now: now.addingTimeInterval(2)), "Just now")
        XCTAssertEqual(CaliberAsyncActionTokens.formatRelativeAge(lastSeen: now, now: now.addingTimeInterval(1860)), "31m ago")
        XCTAssertEqual(
            CaliberAsyncActionTokens.formatCompanionFreshness(isPaired: true, isOnline: false, lastSeen: now, now: now.addingTimeInterval(1860)),
            "Offline · 31m ago"
        )

        // Error redacts secrets/URLs/Bearer/Basic/Digest/IPv6/paths/bidi and exposes 1-tap Retry
        XCTAssertTrue(controller.completeError("chaosvr://192.168.1.5:8765 Bearer secretToken123456 Authorization: Basic dXNlcjpwYXNz Proxy-Authorization: Digest c2VjcmV0 {\"token\": \"abcd1234\"} /etc/shadow/file\u{202E}"))
        XCTAssertEqual(controller.phase, .error)
        XCTAssertEqual(controller.currentLabel, "Retry")
        XCTAssertEqual(controller.lastHapticCue, .reject)
        XCTAssertFalse(controller.errorMessage?.contains("secretToken123456") ?? true)
        XCTAssertFalse(controller.errorMessage?.contains("dXNlcjpwYXNz") ?? true)
        XCTAssertFalse(controller.errorMessage?.contains("c2VjcmV0") ?? true)
        XCTAssertFalse(controller.errorMessage?.contains("abcd1234") ?? true)
        XCTAssertFalse(controller.errorMessage?.contains("192.168.1.5") ?? true)
        XCTAssertFalse(controller.errorMessage?.contains("/etc/shadow") ?? true)
        XCTAssertFalse(controller.errorMessage?.contains("\u{202E}") ?? true)

        let basicOnly = CaliberAsyncActionTokens.redactErrorReason("HTTP 401 Authorization: Basic YWRtaW46c3VwZXJzZWNyZXQ=")
        XCTAssertFalse(basicOnly.contains("YWRtaW46c3VwZXJzZWNyZXQ="))
        XCTAssertFalse(basicOnly.contains("Basic"))
        XCTAssertTrue(basicOnly.contains("[redacted]"))
        let standaloneBasic = CaliberAsyncActionTokens.redactErrorReason("Rejected Basic c29tZTpzZWNyZXQ= credential")
        XCTAssertFalse(standaloneBasic.contains("c29tZTpzZWNyZXQ="))
        XCTAssertTrue(standaloneBasic.contains("Basic [redacted]"))
        let digestHdr = CaliberAsyncActionTokens.redactErrorReason("401 Authorization: Digest username=\"alice\", realm=\"api\", cnonce=\"deadbeef\", response=\"cafebabe\"")
        XCTAssertFalse(digestHdr.contains("alice"))
        XCTAssertFalse(digestHdr.contains("deadbeef"))
        XCTAssertFalse(digestHdr.contains("cafebabe"))
        let delims = CaliberAsyncActionTokens.redactErrorReason("Err Basic: YWRtaW46c3VwZXI= Bearer=tok98765 Basic\"c2VjcmV0Mg==\" Bearer\u{00A0}nbspSecret42")
        XCTAssertFalse(delims.contains("YWRtaW46c3VwZXI="))
        XCTAssertFalse(delims.contains("tok98765"))
        XCTAssertFalse(delims.contains("c2VjcmV0Mg=="))
        XCTAssertFalse(delims.contains("nbspSecret42"))
        let cookieQuoted = CaliberAsyncActionTokens.redactErrorReason("Cookie: session=abc123; csrf=xyz789 {\"password\": \"my secret pass\", \"Authorization\": \"Basic YWRtaW46cGFzcw==\"}")
        XCTAssertFalse(cookieQuoted.contains("abc123"))
        XCTAssertFalse(cookieQuoted.contains("xyz789"))
        XCTAssertFalse(cookieQuoted.contains("secret pass"))
        XCTAssertFalse(cookieQuoted.contains("YWRtaW46cGFzcw=="))

        // PDCA-2 RSI (#152): unclosed-quote truncated secrets, standalone Digest, and zero-width chars
        let unclosedBearer = CaliberAsyncActionTokens.redactErrorReason("Err Bearer \"tok123truncated")
        XCTAssertFalse(unclosedBearer.contains("tok123truncated"))
        XCTAssertTrue(unclosedBearer.contains("Bearer [redacted]"))
        let unclosedSingleKv = CaliberAsyncActionTokens.redactErrorReason("Fail password='my truncated secret")
        XCTAssertFalse(unclosedSingleKv.contains("truncated secret"))
        XCTAssertTrue(unclosedSingleKv.contains("[redacted]"))
        let unclosedAuthHeader = CaliberAsyncActionTokens.redactErrorReason("Authorization: Bearer \"hdrTok999")
        XCTAssertFalse(unclosedAuthHeader.contains("hdrTok999"))
        let unclosedCookie = CaliberAsyncActionTokens.redactErrorReason("Cookie: \"sess=leakedCookie77")
        XCTAssertFalse(unclosedCookie.contains("leakedCookie77"))

        let standaloneDigest = CaliberAsyncActionTokens.redactErrorReason("HTTP 401 Digest username=\"alice\", realm=\"api\", nonce=\"n123\", response=\"cafebabe\"")
        XCTAssertFalse(standaloneDigest.contains("alice"))
        XCTAssertFalse(standaloneDigest.contains("n123"))
        XCTAssertFalse(standaloneDigest.contains("cafebabe"))
        XCTAssertTrue(standaloneDigest.contains("Digest [redacted]"))
        let truncatedStandaloneDigest = CaliberAsyncActionTokens.redactErrorReason("401 Digest username=\"bob\", response=\"deadbeef99")
        XCTAssertFalse(truncatedStandaloneDigest.contains("bob"))
        XCTAssertFalse(truncatedStandaloneDigest.contains("deadbeef99"))

        let zwSeparator = CaliberAsyncActionTokens.redactErrorReason("Err Bearer\u{200B}zwTok1 Basic\u{200C}zwTok2 Token\u{200D}zwTok3 Bearer\u{FEFF}zwTok4")
        XCTAssertFalse(zwSeparator.contains("zwTok1"))
        XCTAssertFalse(zwSeparator.contains("zwTok2"))
        XCTAssertFalse(zwSeparator.contains("zwTok3"))
        XCTAssertFalse(zwSeparator.contains("zwTok4"))
        XCTAssertFalse(zwSeparator.contains("\u{200B}"))
        XCTAssertFalse(zwSeparator.contains("\u{200C}"))
        XCTAssertFalse(zwSeparator.contains("\u{200D}"))
        XCTAssertFalse(zwSeparator.contains("\u{FEFF}"))
        let zwIntraWord = CaliberAsyncActionTokens.redactErrorReason("Err Be\u{200B}arer intraTok55 to\u{FEFF}ken=intraSec66")
        XCTAssertFalse(zwIntraWord.contains("intraTok55"))
        XCTAssertFalse(zwIntraWord.contains("intraSec66"))
        let zwAdversarialMixed = CaliberAsyncActionTokens.redactErrorReason("Be\u{200B}arer mixTok1 Basic\u{200B}mixTok2")
        XCTAssertFalse(zwAdversarialMixed.contains("mixTok1"))
        XCTAssertFalse(zwAdversarialMixed.contains("mixTok2"))
        XCTAssertEqual(CaliberAsyncActionTokens.redactErrorReason("\u{200B}\u{200C}\u{200D}\u{FEFF}"), "Sync failed - tap Retry")

        // R1 hardening: split-token ZW, extended Cf/bidi chars, escaped quotes, outer-quoted unclosed headers, space/semicolon/* Digest
        let zwSplitToken = CaliberAsyncActionTokens.redactErrorReason("Err Bearer\u{200B}part1\u{200B}part2")
        XCTAssertFalse(zwSplitToken.contains("part1"))
        XCTAssertFalse(zwSplitToken.contains("part2"))
        let extendedFormatChars = CaliberAsyncActionTokens.redactErrorReason("Err Be\u{2060}arer wjTok1 to\u{00AD}ken=shySec2 Be\u{200E}arer lrmTok3")
        XCTAssertFalse(extendedFormatChars.contains("wjTok1"))
        XCTAssertFalse(extendedFormatChars.contains("shySec2"))
        XCTAssertFalse(extendedFormatChars.contains("lrmTok3"))
        let escapedQuotes = CaliberAsyncActionTokens.redactErrorReason("Bearer \"tok\\\"escSec1\" {\"token\": \"abc\\\"escSec2\"} Cookie: \"sid=abc\\\"escSec3\"")
        XCTAssertFalse(escapedQuotes.contains("escSec1"))
        XCTAssertFalse(escapedQuotes.contains("escSec2"))
        XCTAssertFalse(escapedQuotes.contains("escSec3"))
        let outerUnclosedAuth = CaliberAsyncActionTokens.redactErrorReason("{\"Authorization\": \"Bearer tok1 leakedPart2")
        XCTAssertFalse(outerUnclosedAuth.contains("tok1"))
        XCTAssertFalse(outerUnclosedAuth.contains("leakedPart2"))
        let jsonEscapedDigest = CaliberAsyncActionTokens.redactErrorReason("{\"err\": \"Digest username=\\\"aliceEsc\\\", response=\\\"cafebabeEsc\\\"\"}")
        XCTAssertFalse(jsonEscapedDigest.contains("aliceEsc"))
        XCTAssertFalse(jsonEscapedDigest.contains("cafebabeEsc"))
        let digestSpace = CaliberAsyncActionTokens.redactErrorReason("401 Digest username=\"uSpace\" response=\"rSpace\"")
        XCTAssertFalse(digestSpace.contains("uSpace"))
        XCTAssertFalse(digestSpace.contains("rSpace"))
        let digestSemi = CaliberAsyncActionTokens.redactErrorReason("401 Digest username=\"uSemi\"; response=\"rSemi\"")
        XCTAssertFalse(digestSemi.contains("uSemi"))
        XCTAssertFalse(digestSemi.contains("rSemi"))
        let digestStar = CaliberAsyncActionTokens.redactErrorReason("401 Digest username*=UTF-8''uStar, response=\"rStar\"")
        XCTAssertFalse(digestStar.contains("uStar"))
        XCTAssertFalse(digestStar.contains("rStar"))
        let digestHeaderSemi = CaliberAsyncActionTokens.redactErrorReason("Authorization: Digest username=\"uHdrSemi\"; response=\"rHdrSemi\"")
        XCTAssertFalse(digestHeaderSemi.contains("uHdrSemi"))
        XCTAssertFalse(digestHeaderSemi.contains("rHdrSemi"))
        let trailingBackslash = CaliberAsyncActionTokens.redactErrorReason("Bearer \"tokBackslash\\")
        XCTAssertFalse(trailingBackslash.contains("tokBackslash"))
        let jsonEscapedBearer = CaliberAsyncActionTokens.redactErrorReason("{\"err\": \"Bearer \\\"escTok1 escTok2\\\"\"}")
        XCTAssertFalse(jsonEscapedBearer.contains("escTok1"))
        XCTAssertFalse(jsonEscapedBearer.contains("escTok2"))
        let jsonTripleEscDigest = CaliberAsyncActionTokens.redactErrorReason("{\"err\": \"Digest username=\\\"alice\\\\\\\"bob\\\", response=\\\"rTriple\\\"\"}")
        XCTAssertFalse(jsonTripleEscDigest.contains("alice"))
        XCTAssertFalse(jsonTripleEscDigest.contains("bob"))
        XCTAssertFalse(jsonTripleEscDigest.contains("rTriple"))

        // Dispose prevents further mutations
        controller.dispose()
        XCTAssertEqual(controller.phase, .idle)
        XCTAssertFalse(controller.beginAction())

        // ReconnectController refresh NEVER fabricates success when probe fails; updates lastSeenAt only on verified sync
        let suiteName = "org.automatest.chaosvr.refresh.\(UUID().uuidString)"
        let defaults = UserDefaults(suiteName: suiteName)!
        defer { defaults.removePersistentDomain(forName: suiteName) }
        let store = CompanionPairingStore(defaults: defaults, service: suiteName)
        let pin = String(repeating: "c", count: 64)
        let cfg = CompanionPairingConfig(host: "192.168.1.77", port: 8765, spkiPinHex: pin, token: "0123456789abcdef")

        let failingCtrl = CompanionReconnectController(store: store, verifyCatalogHandler: { _, _, _ in false })
        XCTAssertTrue(failingCtrl.updatePairedConfig(cfg))
        failingCtrl.handleTransportTransition(.wifi, now: now)
        let failedRefresh = await failingCtrl.refreshCompanion(now: now.addingTimeInterval(3))
        XCTAssertFalse(failedRefresh)
        XCTAssertNil(failingCtrl.lastSeenAt)

        let okCtrl = CompanionReconnectController(store: store, verifyCatalogHandler: { _, _, _ in true })
        okCtrl.handleTransportTransition(.wifi, now: now)
        let refreshed = await okCtrl.refreshCompanion(now: now.addingTimeInterval(5))
        XCTAssertTrue(refreshed)
        XCTAssertEqual(okCtrl.lastSeenAt, now.addingTimeInterval(5))

        // IPv6 host bracketing and over-broad "pin" substring guard
        XCTAssertEqual(CompanionSpkiPinnedProbe.formatHostForUrl("fe80::1"), "[fe80::1]")
        XCTAssertEqual(CompanionSpkiPinnedProbe.formatHostForUrl("[::1]"), "[::1]")
        XCTAssertEqual(CompanionSpkiPinnedProbe.formatHostForUrl("192.168.1.5"), "192.168.1.5")
        XCTAssertEqual(CaliberAsyncActionTokens.redactErrorReason("Mapping error"), "Mapping error - tap Retry")
    }
}
