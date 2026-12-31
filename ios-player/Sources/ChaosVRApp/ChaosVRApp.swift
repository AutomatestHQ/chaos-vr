// SPDX-License-Identifier: MIT
// Chaos VR iOS 17+ Native SwiftUI Player Entrypoint (Caliber Design System v2.1 + Voxel Emerald).

import ChaosVRCore
import Foundation
import SwiftUI

@main
public struct ChaosVRApp: App {
    @Environment(\.scenePhase) private var scenePhase
    @StateObject private var reconnectController = CompanionReconnectController()
    @State private var pendingDeepLinkConfig: CompanionPairingConfig?
    @State private var deepLinkRejected: Bool = false

    public init() {}

    public var body: some Scene {
        WindowGroup {
            ChaosVRRootView(
                reconnectController: reconnectController,
                pendingDeepLinkConfig: $pendingDeepLinkConfig,
                deepLinkRejected: $deepLinkRejected
            )
            .preferredColorScheme(.dark)
            .onOpenURL { url in
                if let cfg = CompanionPairingConfig.parsePairingUri(url.absoluteString) {
                    deepLinkRejected = false
                    pendingDeepLinkConfig = cfg
                } else {
                    deepLinkRejected = true
                }
            }
            .onChange(of: scenePhase) { _, newPhase in
                reconnectController.handleScenePhaseChange(newPhase)
            }
            .task {
                reconnectController.startNetworkMonitoring()
            }
        }
    }
}

private extension Color {
    init(vrHex hex: String) {
        let cleaned = hex.trimmingCharacters(in: CharacterSet(charactersIn: "#"))
        var value: UInt64 = 0
        Scanner(string: cleaned).scanHexInt64(&value)
        let r = Double((value >> 16) & 0xFF) / 255.0
        let g = Double((value >> 8) & 0xFF) / 255.0
        let b = Double(value & 0xFF) / 255.0
        self.init(red: r, green: g, blue: b)
    }
}

@MainActor
public struct ChaosVRRootView: View {
    @Environment(\.accessibilityReduceMotion) private var accessibilityReduceMotion
    @ObservedObject private var reconnectController: CompanionReconnectController
    @Binding private var pendingDeepLinkConfig: CompanionPairingConfig?
    @Binding private var deepLinkRejected: Bool

    @State private var pairingUriInput: String = ""
    @State private var pairingFeedback: String = "Paste a chaosvr://pair URI from your ROG Companion Baker."
    @State private var pairingError: Bool = false
    @State private var showPairingFeedbackBanner: Bool = true
    @State private var showingRestSanctuary: Bool = false
    @State private var restRemainingSeconds: Int = ChaosVrSafetyInvariants.restBreakDurationSeconds
    @State private var selectedAudioPreset: Int = 1
    @State private var isSwappingAudioIcon: Bool = false
    @State private var swapIconTask: Task<Void, Never>?
    @StateObject private var refreshAction = CaliberAsyncActionController(idleLabel: "Refresh")
    @State private var refreshTask: Task<Void, Never>?

    private let audioPresets = ["Stereo", "HRTF 5.1", "Cinema"]
    private let audioPresetGlyphs = ["speaker.wave.2", "headphones", "film"]

    public init(
        reconnectController: CompanionReconnectController,
        pendingDeepLinkConfig: Binding<CompanionPairingConfig?> = .constant(nil),
        deepLinkRejected: Binding<Bool> = .constant(false)
    ) {
        self.reconnectController = reconnectController
        self._pendingDeepLinkConfig = pendingDeepLinkConfig
        self._deepLinkRejected = deepLinkRejected
    }

    public var body: some View {
        ZStack {
            NavigationStack {
                ScrollView {
                    VStack(alignment: .leading, spacing: 16) {
                        headerSection
                        safetyMetricsSection
                        companionPairingSection
                        cinemaControlsSection
                    }
                    .padding(16)
                }
                .refreshable {
                    await performCompanionRefresh()
                }
                .tint(Color(vrHex: CaliberVrTokens.emeraldDarkHex))
                .background(Color(vrHex: CaliberVrTokens.darkBgL0Hex).ignoresSafeArea())
                .onDisappear {
                    refreshTask?.cancel()
                    refreshTask = nil
                    refreshAction.resetToIdle()
                }
                .navigationTitle("Chaos VR")
                #if os(iOS)
                .navigationBarTitleDisplayMode(.inline)
                #endif
            }
            .disabled(showingRestSanctuary)
            .accessibilityHidden(showingRestSanctuary)
            .dynamicTypeSize(.xSmall ... .accessibility3)
            .alert(
                "Confirm Companion Pairing",
                isPresented: Binding(
                    get: { pendingDeepLinkConfig != nil },
                    set: { if !$0 { pendingDeepLinkConfig = nil } }
                ),
                presenting: pendingDeepLinkConfig
            ) { cfg in
                Button("Pair Companion") {
                    commitPairing(cfg)
                    pendingDeepLinkConfig = nil
                }
                Button("Cancel", role: .cancel) {
                    pendingDeepLinkConfig = nil
                }
            } message: { cfg in
                Text("Pair with \(cfg.host):\(cfg.port) (SPKI \(String(cfg.spkiPinHex.prefix(12)))...)?")
            }
            .onChange(of: deepLinkRejected) { _, rejected in
                if rejected {
                    pairingError = true
                    showPairingFeedbackBanner = true
                    pairingFeedback = "Ignored invalid chaosvr://pair link."
                    deepLinkRejected = false
                }
            }

            if showingRestSanctuary {
                RestSanctuaryOverlayView(
                    remainingSeconds: restRemainingSeconds,
                    sessionCapReached: false
                )
                .task(id: showingRestSanctuary) {
                    await runNonSkippableRestCountdown()
                }
            }
        }
    }

    private var headerSection: some View {
        CaliberCardSurface(state: .default) {
            VStack(alignment: .leading, spacing: 10) {
                HStack(alignment: .center, spacing: 12) {
                    CaliberSquircleBadge(label: "CVR", state: .active)
                    VStack(alignment: .leading, spacing: 2) {
                        Text("Chaos VR")
                            .font(.title3.weight(.bold))
                            .foregroundStyle(.white)
                        Text("Caliber v\(CaliberVrTokens.designSystemVersion) · Voxel Emerald · 120 Hz")
                            .font(.caption)
                            .foregroundStyle(Color(vrHex: "#CBD5E1"))
                    }
                    Spacer()
                    CaliberCalmPill(
                        title: reconnectController.activeTransport.rawValue,
                        state: reconnectController.activeTransport == .offline ? .empty : .default
                    )
                }
                HStack(alignment: .center, spacing: 10) {
                    if reconnectController.lastSeenAt != nil {
                        TimelineView(.periodic(from: .now, by: 1)) { context in
                            CaliberStatusIndicator(
                                text: "\(reconnectController.statusText) · \(CaliberAsyncActionTokens.formatCompanionFreshness(isPaired: reconnectController.activeConfig != nil, isOnline: reconnectController.activeTransport != .offline, lastSeen: reconnectController.lastSeenAt, now: context.date))",
                                state: reconnectController.activeConfig == nil ? .empty : .default
                            )
                        }
                    } else {
                        CaliberStatusIndicator(
                            text: "\(reconnectController.statusText) · \(CaliberAsyncActionTokens.formatCompanionFreshness(isPaired: reconnectController.activeConfig != nil, isOnline: reconnectController.activeTransport != .offline, lastSeen: nil))",
                            state: reconnectController.activeConfig == nil ? .empty : .default
                        )
                    }
                    Spacer(minLength: 4)
                    CaliberRefreshButton(controller: refreshAction) {
                        triggerCompanionRefreshFromButton()
                    }
                }
                if let errMsg = refreshAction.errorMessage, refreshAction.phase == .error {
                    HStack(alignment: .center, spacing: 8) {
                        CaliberToastBanner(message: errMsg, state: .error)
                            .contentShape(Rectangle())
                            .onTapGesture {
                                triggerCompanionRefreshFromButton()
                            }
                            .accessibilityAddTraits(.isButton)
                        CaliberCloseButton(accessibilityLabelText: "Dismiss sync error") {
                            refreshAction.resetToIdle()
                        }
                    }
                }
            }
        }
    }

    private var safetyMetricsSection: some View {
        CaliberCardSurface(state: .default) {
            VStack(alignment: .leading, spacing: 12) {
                Text("ADR-007 & COPPA Safety Guard")
                    .font(.headline.weight(.semibold))
                    .foregroundStyle(.white)
                HStack(spacing: 10) {
                    CaliberMetricTile(
                        label: "Acoustic Cap",
                        value: "\(Int(ChaosVrSafetyInvariants.maxAcousticDba)) dBA",
                        state: .default
                    )
                    CaliberMetricTile(
                        label: "Max Parallax",
                        value: String(format: "%.1f deg", ChaosVrSafetyInvariants.maxStereoDisparityDeg),
                        state: .default
                    )
                }
                HStack(spacing: 10) {
                    CaliberMetricTile(
                        label: "20-20-20 Rest",
                        value: "\(ChaosVrSafetyInvariants.restBreakDurationSeconds)s lock",
                        state: .default
                    )
                    CaliberMetricTile(
                        label: "COPPA Privacy",
                        value: (ChaosVrSafetyInvariants.coppaZeroMicrophone && ChaosVrSafetyInvariants.coppaZeroCamera) ? "0 Mic/Cam" : "Check",
                        state: .default
                    )
                }
                Button(action: startRestSanctuary) {
                    Text("Preview 20s Eye-Rest Sanctuary")
                        .font(.subheadline.weight(.medium))
                        .frame(maxWidth: .infinity, minHeight: CaliberVrTokens.iosMinHitTargetPt)
                        .foregroundStyle(.white)
                        .background(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .fill(Color(vrHex: CaliberVrTokens.darkSurfaceL2Hex))
                        )
                        .overlay(
                            RoundedRectangle(cornerRadius: 12, style: .continuous)
                                .stroke(Color(vrHex: CaliberVrTokens.borderInteractiveHex), lineWidth: 1)
                        )
                }
                .buttonStyle(.plain)
            }
        }
    }

    private var companionPairingSection: some View {
        CaliberCardSurface(state: pairingError ? .error : .default) {
            VStack(alignment: .leading, spacing: 12) {
                Text("ROG Companion Baker Pairing")
                    .font(.headline.weight(.semibold))
                    .foregroundStyle(.white)
                TextField("chaosvr://pair?host=...&port=8765&pin=...&token=...", text: $pairingUriInput)
                    #if os(iOS)
                    .textInputAutocapitalization(.never)
                    .keyboardType(.URL)
                    #endif
                    .autocorrectionDisabled(true)
                    .font(.footnote.monospaced())
                    .padding(12)
                    .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt)
                    .background(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .fill(Color(vrHex: CaliberVrTokens.darkSurfaceL2Hex))
                    )
                    .overlay(
                        RoundedRectangle(cornerRadius: 10, style: .continuous)
                            .stroke(Color(vrHex: CaliberVrTokens.borderInteractiveHex), lineWidth: 1)
                    )
                if showPairingFeedbackBanner {
                    HStack(alignment: .center, spacing: 10) {
                        Text(pairingFeedback)
                            .font(.footnote)
                            .foregroundStyle(pairingError ? .white : Color(vrHex: "#CBD5E1"))
                            .frame(maxWidth: .infinity, alignment: .leading)
                        if pairingError {
                            CaliberCloseButton(accessibilityLabelText: "Dismiss pairing alert") {
                                pairingError = false
                                showPairingFeedbackBanner = false
                            }
                        }
                    }
                }
                HStack(spacing: 12) {
                    CaliberActionButton(
                        title: "Pair Companion",
                        state: reconnectController.activeConfig == nil ? .active : .default,
                        isPrimaryCta: true,
                        action: applyPairingUri
                    )
                    if reconnectController.activeConfig != nil {
                        Button(action: clearCompanionPairing) {
                            Text("Unpair")
                                .font(.subheadline.weight(.medium))
                                .padding(.horizontal, 16)
                                .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
                                .foregroundStyle(.white)
                                .background(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .fill(Color(vrHex: CaliberVrTokens.garnetErrorHex))
                                )
                                .overlay(
                                    RoundedRectangle(cornerRadius: 12, style: .continuous)
                                        .stroke(Color(vrHex: CaliberVrTokens.borderInteractiveHex), lineWidth: 1)
                                )
                        }
                        .buttonStyle(.plain)
                    }
                }
            }
        }
    }

    private var cinemaControlsSection: some View {
        let reduceMotion = accessibilityReduceMotion || CaliberVrMotion.reduceMotionEnabled
        let glyphName = audioPresetGlyphs[min(max(selectedAudioPreset, 0), audioPresetGlyphs.count - 1)]
        return CaliberCardSurface(state: .default) {
            VStack(alignment: .leading, spacing: 12) {
                HStack(spacing: 8) {
                    Image(systemName: glyphName)
                        .font(.headline)
                        .foregroundStyle(Color(vrHex: CaliberVrTokens.emeraldDarkHex))
                        .scaleEffect(CaliberVrMotion.opticalIconSwapScale(swapping: isSwappingAudioIcon, reduceMotion: reduceMotion))
                        .animation(CaliberVrMotion.opticalIconSwapAnimation(reduceMotion: reduceMotion), value: isSwappingAudioIcon)
                    Text("Cinema Acoustic Preset")
                        .font(.headline.weight(.semibold))
                        .foregroundStyle(.white)
                }
                CaliberSegmentedSwitch(
                    options: audioPresets,
                    selection: $selectedAudioPreset,
                    state: .default
                )
                .onChange(of: selectedAudioPreset) { _, _ in
                    swapIconTask?.cancel()
                    guard !reduceMotion else {
                        isSwappingAudioIcon = false
                        return
                    }
                    isSwappingAudioIcon = true
                    let swapNs = UInt64(CaliberVrMotion.opticalIconSwapDurationMs(reduceMotion: false)) * 500_000
                    swapIconTask = Task { @MainActor in
                        try? await Task.sleep(nanoseconds: swapNs)
                        guard !Task.isCancelled else { return }
                        isSwappingAudioIcon = false
                    }
                }
                .onDisappear {
                    swapIconTask?.cancel()
                    swapIconTask = nil
                    isSwappingAudioIcon = false
                }
                Text("Strict zero-telemetry playback. Keychain pairing survives kill, update, and reboot.")
                    .font(.caption)
                    .foregroundStyle(Color(vrHex: "#CBD5E1"))
            }
        }
    }

    private func applyPairingUri() {
        let trimmed = pairingUriInput.trimmingCharacters(in: .whitespacesAndNewlines)
        showPairingFeedbackBanner = true
        guard let config = CompanionPairingConfig.parsePairingUri(trimmed) else {
            pairingError = true
            pairingFeedback = "Invalid chaosvr://pair URI. Require host, port, 64-hex SPKI pin, and >=16-char token."
            return
        }
        commitPairing(config)
    }

    private func commitPairing(_ config: CompanionPairingConfig) {
        showPairingFeedbackBanner = true
        guard reconnectController.updatePairedConfig(config) else {
            pairingError = true
            pairingFeedback = "Failed to save pairing credentials to Keychain. Please retry."
            return
        }
        pairingError = false
        pairingUriInput = ""
        pairingFeedback = "Paired with \(config.host):\(config.port) (SPKI pinned, Keychain stored)."
    }

    private func triggerCompanionRefreshFromButton() {
        refreshTask?.cancel()
        refreshTask = Task { @MainActor in
            await performCompanionRefresh()
        }
    }

    private func performCompanionRefresh() async {
        guard refreshAction.beginAction() else { return }
        guard reconnectController.activeConfig != nil else {
            refreshAction.completeError("Pair Companion first - tap Retry")
            return
        }
        let outcome = await reconnectController.refreshCompanionOutcome()
        guard !Task.isCancelled, reconnectController.activeConfig != nil else {
            refreshAction.resetToIdle()
            return
        }
        switch outcome {
        case .refreshed:
            refreshAction.completeSuccess()
        case .coalesced, .cancelled:
            refreshAction.resetToIdle()
        case .unpaired:
            refreshAction.completeError("Pair Companion first - tap Retry")
        case .offline:
            refreshAction.completeError("Companion offline")
        }
    }

    private func clearCompanionPairing() {
        refreshTask?.cancel()
        refreshTask = nil
        reconnectController.unpair()
        refreshAction.resetToIdle(clearLastUpdated: true)
        pairingError = false
        showPairingFeedbackBanner = true
        pairingFeedback = "Companion unpaired. Credentials cleared from Keychain."
    }

    private func startRestSanctuary() {
        restRemainingSeconds = ChaosVrSafetyInvariants.restBreakDurationSeconds
        showingRestSanctuary = true
    }

    private func runNonSkippableRestCountdown() async {
        while restRemainingSeconds > 0 {
            do {
                try await Task.sleep(for: .seconds(1))
            } catch {
                return
            }
            guard !Task.isCancelled else { return }
            if restRemainingSeconds > 0 {
                restRemainingSeconds -= 1
            }
        }
        guard !Task.isCancelled else { return }
        showingRestSanctuary = false
    }
}
