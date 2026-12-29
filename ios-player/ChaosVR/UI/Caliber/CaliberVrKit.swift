// SPDX-License-Identifier: MIT
import SwiftUI
import UIKit

/// Caliber Design System v2.1 tokens and ProMotion 120Hz configuration for Chaos VR iOS/iPadOS.
public enum CaliberVrTokens {
    public static let designSystemVersion = "2.1"
    public static let dataGeometry = "caliber-v1"
    public static let productionTunerEnabled = false
    public static let caDisableMinimumFrameDurationOnPhone = true

    public static let lightBgL0Hex = "#FFFFFF"
    public static let lightSurfaceL1Hex = "#F8FAFC"
    public static let lightSurfaceL2Hex = "#E2E8F0"
    public static let darkBgL0Hex = "#0F172A"
    public static let darkSurfaceL1Hex = "#162033"
    public static let darkSurfaceL2Hex = "#1E293B"
    public static let borderInteractiveHex = "#64748B"
    public static let titaniumRailHex = "#526378"
    public static let deepNavyRailHex = "#00335C"
    public static let emeraldLightHex = "#3C8527"
    public static let emeraldDarkHex = "#4ADE32"
    public static let garnetErrorHex = "#C4162A"

    public static let iosMinHitTargetPt: CGFloat = 44.0
    public static let displayLineHeightMultiplier: CGFloat = 1.15
    public static let numericFormat = "tabular-nums slashed-zero"
    public static let maxPrimaryCtasPerSurface = 1
    public static let syncFeedbackMaxMs = 100
    public static let totalSettleMaxMs = 400
    public static let scrimAlpha: Double = 0.56
    public static let rubberBandCoefficient: CGFloat = 0.55

    public static func accentHex(darkTheme: Bool) -> String {
        darkTheme ? emeraldDarkHex : emeraldLightHex
    }

    public static func surfaceL2Hex(darkTheme: Bool) -> String {
        darkTheme ? darkSurfaceL2Hex : lightSurfaceL2Hex
    }

    public static func concentricOuterRadius(innerRadius: CGFloat, padding: CGFloat) -> CGFloat {
        max(0, innerRadius) + max(0, padding)
    }
}

/// All 10 Caliber v2.1 motion & UX laws ([11]..[20]) adapted for 120Hz ProMotion SwiftUI.
public enum CaliberVrMotion {
    public static let allLaws: [String] = [
        "ConfirmPulse",
        "SharedElementMorph",
        "OpticalIconSwap",
        "RubberBandBoundary",
        "MaskedDirectionalReveal",
        "StagedFocusScrim",
        "FrequencyZeroGate",
        "FittsHitTargetGuard",
        "HicksProgressiveDisclosure",
        "DohertyFlowBudget",
    ]

    public static var reduceMotionEnabled: Bool {
        UIAccessibility.isReduceMotionEnabled
    }

    /// [11] ConfirmPulse: crisp 120Hz ProMotion spring, safe scale floor (0.96).
    public static func confirmPulseAnimation(reduceMotion: Bool = reduceMotionEnabled) -> Animation? {
        reduceMotion ? nil : .spring(response: 0.24, dampingFraction: 0.72)
    }

    /// [12] SharedElementMorph: world-card transition duration (0ms under Reduce Motion).
    public static func sharedElementDurationMs(reduceMotion: Bool = reduceMotionEnabled) -> Int {
        reduceMotion ? 0 : 300
    }

    /// [13] OpticalIconSwap: 180ms optical transition (0ms under Reduce Motion).
    public static func opticalIconSwapDurationMs(reduceMotion: Bool = reduceMotionEnabled) -> Int {
        reduceMotion ? 0 : 180
    }

    /// [14] RubberBandBoundary: d' = (0.55 * d * R) / (d + 0.55 * R).
    public static func rubberBandOffset(distance: CGFloat, range: CGFloat, c: CGFloat = CaliberVrTokens.rubberBandCoefficient) -> CGFloat {
        guard distance.isFinite, range.isFinite, c.isFinite, range > 0, c > 0, distance != 0 else { return 0 }
        let mag = abs(distance)
        let damped = (c * mag * range) / (mag + c * range)
        return distance < 0 ? -damped : damped
    }

    /// [15] MaskedDirectionalReveal duration.
    public static func maskedRevealDurationMs(reduceMotion: Bool = reduceMotionEnabled) -> Int {
        reduceMotion ? 0 : 260
    }

    /// [16] StagedFocusScrim opacity.
    public static let stagedFocusScrimOpacity: Double = CaliberVrTokens.scrimAlpha

    /// [17] FrequencyZeroGate: 0ms for head-tracking, HUD telemetry ticks, or Reduce Motion.
    public static func frequencyZeroDurationMs(
        requestedMs: Int,
        highFrequency: Bool,
        reduceMotion: Bool = reduceMotionEnabled
    ) -> Int {
        if highFrequency || reduceMotion || requestedMs <= 0 { return 0 }
        return requestedMs
    }

    /// [18] FittsHitTargetGuard: enforces 44x44pt minimum touch target on iOS/iPadOS.
    public static func enforceHitTargetPt(_ requested: CGFloat) -> CGFloat {
        guard requested.isFinite, requested >= CaliberVrTokens.iosMinHitTargetPt else {
            return CaliberVrTokens.iosMinHitTargetPt
        }
        return requested
    }

    /// [19] HicksProgressiveDisclosure: max 1 primary CTA per card or dialog.
    public static func allowsPrimaryCtaCount(_ count: Int) -> Bool {
        (0...CaliberVrTokens.maxPrimaryCtasPerSurface).contains(count)
    }

    /// [20] DohertyFlowBudget: <= 100ms feedback and <= 400ms total settle.
    public static func withinDohertyBudget(feedbackMs: Int, settleMs: Int) -> Bool {
        feedbackMs >= 0 && feedbackMs <= CaliberVrTokens.syncFeedbackMaxMs &&
            settleMs >= feedbackMs && settleMs <= CaliberVrTokens.totalSettleMaxMs
    }
}

/// All 8 required states for every CaliberKit SwiftUI component.
public enum CaliberComponentState: String, CaseIterable, Sendable {
    case `default` = "default"
    case hover = "hover"
    case focusVisible = "focus_visible"
    case active = "active"
    case disabled = "disabled"
    case loading = "loading"
    case empty = "empty"
    case error = "error"
}

/// All 12 shared CaliberKit component identifiers.
public enum CaliberComponentKind: String, CaseIterable, Sendable {
    case squircleBadge = "CaliberSquircleBadge"
    case actionButton = "CaliberActionButton"
    case calmPill = "CaliberCalmPill"
    case cardSurface = "CaliberCardSurface"
    case sharedModalSheet = "CaliberSharedModalSheet"
    case segmentedSwitch = "CaliberSegmentedSwitch"
    case statusIndicator = "CaliberStatusIndicator"
    case disclosurePanel = "CaliberDisclosurePanel"
    case toastBanner = "CaliberToastBanner"
    case searchCommandBar = "CaliberSearchCommandBar"
    case metricTile = "CaliberMetricTile"
    case emptyErrorState = "CaliberEmptyErrorState"
}

public struct CaliberStateStyle: Sendable {
    public let state: CaliberComponentState
    public let containerHex: String
    public let borderHex: String
    public let contentHex: String
    public let opacity: Double
    public let motionMs: Int
}

public extension CaliberComponentKind {
    func stateStyle(
        for state: CaliberComponentState,
        darkTheme: Bool = true,
        reduceMotion: Bool = CaliberVrMotion.reduceMotionEnabled
    ) -> CaliberStateStyle {
        let l1 = darkTheme ? CaliberVrTokens.darkSurfaceL1Hex : CaliberVrTokens.lightSurfaceL1Hex
        let l2 = CaliberVrTokens.surfaceL2Hex(darkTheme: darkTheme)
        let accent = CaliberVrTokens.accentHex(darkTheme: darkTheme)
        let fg = darkTheme ? "#FFFFFF" : "#0F172A"
        let muted = darkTheme ? "#CBD5E1" : "#475569"
        let highFreq = (self == .metricTile || self == .statusIndicator)
        let ms = CaliberVrMotion.frequencyZeroDurationMs(requestedMs: 180, highFrequency: highFreq, reduceMotion: reduceMotion)

        switch state {
        case .default:
            return CaliberStateStyle(state: state, containerHex: l1, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: fg, opacity: 1.0, motionMs: ms)
        case .hover:
            return CaliberStateStyle(state: state, containerHex: l2, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: fg, opacity: 1.0, motionMs: ms)
        case .focusVisible:
            return CaliberStateStyle(state: state, containerHex: l2, borderHex: accent, contentHex: fg, opacity: 1.0, motionMs: ms)
        case .active:
            return CaliberStateStyle(state: state, containerHex: accent, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: darkTheme ? "#0F172A" : "#FFFFFF", opacity: 1.0, motionMs: ms)
        case .disabled:
            return CaliberStateStyle(state: state, containerHex: l1, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: muted, opacity: 0.52, motionMs: 0)
        case .loading:
            return CaliberStateStyle(state: state, containerHex: l2, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: muted, opacity: 0.88, motionMs: ms)
        case .empty:
            return CaliberStateStyle(state: state, containerHex: l1, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: muted, opacity: 1.0, motionMs: ms)
        case .error:
            return CaliberStateStyle(state: state, containerHex: CaliberVrTokens.garnetErrorHex, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: "#FFFFFF", opacity: 1.0, motionMs: ms)
        }
    }
}

public extension View {
    /// Applies shared-element geometry morphing with 44pt minimum hit target guard.
    func caliberMatchedWorldCard(id: String, in namespace: Namespace.ID) -> some View {
        self
            .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .matchedGeometryEffect(id: id, in: namespace)
    }
}

/// 12 SwiftUI CaliberKit component shells covering all 8 states and 44x44pt Fitts floor.
public struct CaliberSquircleBadge: View {
    public let label: String
    public let state: CaliberComponentState
    public init(label: String, state: CaliberComponentState = .default) { self.label = label; self.state = state }
    public var body: some View {
        Text(label).font(.caption.weight(.semibold)).padding(8)
            .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .opacity(CaliberComponentKind.squircleBadge.stateStyle(for: state).opacity)
    }
}

public struct CaliberActionButton: View {
    public let title: String
    public let state: CaliberComponentState
    public let action: () -> Void
    public init(title: String, state: CaliberComponentState = .default, action: @escaping () -> Void) {
        self.title = title; self.state = state; self.action = action
    }
    public var body: some View {
        Button(title, action: action)
            .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .disabled(state == .disabled || state == .loading)
            .opacity(CaliberComponentKind.actionButton.stateStyle(for: state).opacity)
    }
}

public struct CaliberCalmPill: View {
    public let title: String
    public let state: CaliberComponentState
    public init(title: String, state: CaliberComponentState = .default) { self.title = title; self.state = state }
    public var body: some View {
        Text(title).padding(.horizontal, 12).padding(.vertical, 8)
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .opacity(CaliberComponentKind.calmPill.stateStyle(for: state).opacity)
    }
}

public struct CaliberCardSurface<Content: View>: View {
    public let state: CaliberComponentState
    public let content: () -> Content
    public init(state: CaliberComponentState = .default, @ViewBuilder content: @escaping () -> Content) {
        self.state = state; self.content = content
    }
    public var body: some View {
        content().padding(16)
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt, alignment: .leading)
            .opacity(CaliberComponentKind.cardSurface.stateStyle(for: state).opacity)
    }
}

public struct CaliberSharedModalSheet<Content: View>: View {
    public let state: CaliberComponentState
    public let content: () -> Content
    public init(state: CaliberComponentState = .default, @ViewBuilder content: @escaping () -> Content) {
        self.state = state; self.content = content
    }
    public var body: some View {
        ZStack {
            Color.black.opacity(CaliberVrMotion.stagedFocusScrimOpacity)
            content().padding(20)
                .opacity(CaliberComponentKind.sharedModalSheet.stateStyle(for: state).opacity)
        }
    }
}

public struct CaliberSegmentedSwitch: View {
    public let options: [String]
    @Binding public var selection: Int
    public let state: CaliberComponentState
    public init(options: [String], selection: Binding<Int>, state: CaliberComponentState = .default) {
        self.options = options; self._selection = selection; self.state = state
    }
    public var body: some View {
        HStack {
            ForEach(options.indices, id: \.self) { idx in
                Button(options[idx]) { selection = idx }
                    .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
            }
        }
        .opacity(CaliberComponentKind.segmentedSwitch.stateStyle(for: state).opacity)
    }
}

public struct CaliberStatusIndicator: View {
    public let text: String
    public let state: CaliberComponentState
    public init(text: String, state: CaliberComponentState = .default) { self.text = text; self.state = state }
    public var body: some View {
        Text(text).font(.caption).monospacedDigit()
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .opacity(CaliberComponentKind.statusIndicator.stateStyle(for: state).opacity)
    }
}

public struct CaliberDisclosurePanel<Content: View>: View {
    public let title: String
    public let state: CaliberComponentState
    public let content: () -> Content
    public init(title: String, state: CaliberComponentState = .default, @ViewBuilder content: @escaping () -> Content) {
        self.title = title; self.state = state; self.content = content
    }
    public var body: some View {
        DisclosureGroup(title, content: content)
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .opacity(CaliberComponentKind.disclosurePanel.stateStyle(for: state).opacity)
    }
}

public struct CaliberToastBanner: View {
    public let message: String
    public let state: CaliberComponentState
    public init(message: String, state: CaliberComponentState = .default) { self.message = message; self.state = state }
    public var body: some View {
        Text(message).padding(12)
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt, alignment: .leading)
            .opacity(CaliberComponentKind.toastBanner.stateStyle(for: state).opacity)
    }
}

public struct CaliberSearchCommandBar: View {
    public let label: String
    @Binding public var query: String
    public let state: CaliberComponentState
    public init(label: String, query: Binding<String>, state: CaliberComponentState = .default) {
        self.label = label; self._query = query; self.state = state
    }
    public var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.caption)
            TextField(label, text: $query)
                .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt)
        }
        .opacity(CaliberComponentKind.searchCommandBar.stateStyle(for: state).opacity)
    }
}

public struct CaliberMetricTile: View {
    public let label: String
    public let value: String
    public let state: CaliberComponentState
    public init(label: String, value: String, state: CaliberComponentState = .default) {
        self.label = label; self.value = value; self.state = state
    }
    public var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(label).font(.caption)
            Text(value).font(.headline).monospacedDigit()
        }
        .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt, alignment: .leading)
        .opacity(CaliberComponentKind.metricTile.stateStyle(for: state).opacity)
    }
}

public struct CaliberEmptyErrorState: View {
    public let title: String
    public let message: String
    public let state: CaliberComponentState
    public let primaryActionTitle: String?
    public let primaryAction: (() -> Void)?
    public init(
        title: String,
        message: String,
        state: CaliberComponentState = .empty,
        primaryActionTitle: String? = nil,
        primaryAction: (() -> Void)? = nil
    ) {
        self.title = title
        self.message = message
        self.state = state
        self.primaryActionTitle = primaryActionTitle
        self.primaryAction = primaryAction
    }
    public var body: some View {
        VStack(alignment: .leading, spacing: 8) {
            Text(title).font(.headline)
            Text(message).font(.body)
            if let primaryActionTitle, let primaryAction {
                CaliberActionButton(title: primaryActionTitle, state: state, action: primaryAction)
            }
        }
        .opacity(CaliberComponentKind.emptyErrorState.stateStyle(for: state).opacity)
    }
}
