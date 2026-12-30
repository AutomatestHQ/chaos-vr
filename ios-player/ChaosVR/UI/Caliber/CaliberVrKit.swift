// SPDX-License-Identifier: MIT
import Foundation
import SwiftUI
#if canImport(UIKit)
import UIKit
#endif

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
    public static let primaryCtaFillHex = emeraldLightHex
    public static let primaryCtaTextHex = "#FFFFFF"
    public static let minWcagAaTextContrast: Double = 4.5
    public static let garnetErrorHex = "#C4162A"

    /// House default hit-target floor (48.0pt >= 44.0pt Apple HIG minimum).
    public static let iosMinHitTargetPt: CGFloat = 48.0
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

    public static func relativeLuminance(_ hex: String) -> Double? {
        let cleaned = hex.trimmingCharacters(in: .whitespacesAndNewlines)
            .trimmingCharacters(in: CharacterSet(charactersIn: "#"))
        guard cleaned.count == 6, let rgb = UInt64(cleaned, radix: 16) else { return nil }
        func channel(_ shift: UInt64) -> Double {
            let srgb = Double((rgb >> shift) & 0xFF) / 255.0
            return srgb <= 0.03928 ? (srgb / 12.92) : pow((srgb + 0.055) / 1.055, 2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    public static func contrastRatio(_ hexA: String, _ hexB: String) -> Double? {
        guard let l1 = relativeLuminance(hexA), let l2 = relativeLuminance(hexB) else { return nil }
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }

    /// Caliber v2.1 primary CTA contrast guard: #FFFFFF on #3C8527 (4.59:1), never #4ADE32 on #3C8527.
    public static func isValidPrimaryCtaContrast(backgroundHex: String, foregroundHex: String) -> Bool {
        let bg = backgroundHex.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        let fg = foregroundHex.trimmingCharacters(in: .whitespacesAndNewlines).uppercased()
        if bg == emeraldLightHex && fg == emeraldDarkHex { return false }
        guard let ratio = contrastRatio(bg, fg) else { return false }
        return ratio >= minWcagAaTextContrast
    }
}

/// All 10 Caliber v2.1 motion & UX laws ([11]..[20]) adapted for 120Hz ProMotion SwiftUI.
@MainActor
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

    public static let reducedMotionMs = 0
    public static let confirmPulseDurationMsValue = 220
    public static let opticalIconSwapDurationMsValue = 180
    public static let confirmPulsePressedScale: CGFloat = 0.96
    public static let opticalIconSwapMinScale: CGFloat = 0.88

    public static var reduceMotionEnabled: Bool {
        #if canImport(UIKit)
        return UIAccessibility.isReduceMotionEnabled
        #else
        return false
        #endif
    }

    /// [11] ConfirmPulse: crisp 120Hz ProMotion spring matching Kotlin/Baker k = 520, 220ms settle, safe scale floor (0.96).
    public static func confirmPulseAnimation(reduceMotion: Bool? = nil) -> Animation? {
        (reduceMotion ?? reduceMotionEnabled) ? nil : .spring(response: 0.276, dampingFraction: 0.72)
    }

    /// [11] ConfirmPulse perceptual duration (220ms normal, 0ms under Reduce Motion).
    public static func confirmPulseDurationMs(reduceMotion: Bool? = nil) -> Int {
        (reduceMotion ?? reduceMotionEnabled) ? reducedMotionMs : confirmPulseDurationMsValue
    }

    /// [11] ConfirmPulse pressed scale (0.96 normal, 1.0 under Reduce Motion).
    public static func confirmPulseScale(pressed: Bool, reduceMotion: Bool? = nil) -> CGFloat {
        (pressed && !(reduceMotion ?? reduceMotionEnabled)) ? confirmPulsePressedScale : 1.0
    }

    /// [12] SharedElementMorph: world-card transition duration (0ms under Reduce Motion).
    public static func sharedElementDurationMs(reduceMotion: Bool? = nil) -> Int {
        (reduceMotion ?? reduceMotionEnabled) ? reducedMotionMs : 300
    }

    /// [13] OpticalIconSwap: 180ms optical transition (0ms under Reduce Motion).
    public static func opticalIconSwapDurationMs(reduceMotion: Bool? = nil) -> Int {
        (reduceMotion ?? reduceMotionEnabled) ? reducedMotionMs : opticalIconSwapDurationMsValue
    }

    /// [13] OpticalIconSwap animation (180ms easeInOut, nil under Reduce Motion).
    public static func opticalIconSwapAnimation(reduceMotion: Bool? = nil) -> Animation? {
        let ms = opticalIconSwapDurationMs(reduceMotion: reduceMotion)
        return ms > 0 ? .easeInOut(duration: Double(ms) / 1000.0) : nil
    }

    /// [13] OpticalIconSwap non-zero scale floor (0.88 normal, 1.0 under Reduce Motion).
    public static func opticalIconSwapScale(swapping: Bool, reduceMotion: Bool? = nil) -> CGFloat {
        (swapping && !(reduceMotion ?? reduceMotionEnabled)) ? opticalIconSwapMinScale : 1.0
    }

    /// [14] RubberBandBoundary: overflow-safe d' = sign(d) * r / (1 + r / |d|), r = c * R.
    public static func rubberBandOffset(distance: CGFloat, range: CGFloat, c: CGFloat = CaliberVrTokens.rubberBandCoefficient) -> CGFloat {
        guard distance.isFinite, range.isFinite, c.isFinite, range > 0, c > 0, distance != 0 else { return 0 }
        let mag = abs(distance)
        let r = c * range
        guard r > 0, r.isFinite, mag > 0 else { return 0 }
        let damped = r / (1.0 + r / mag)
        return distance < 0 ? -damped : damped
    }

    /// [15] MaskedDirectionalReveal duration.
    public static func maskedRevealDurationMs(reduceMotion: Bool? = nil) -> Int {
        (reduceMotion ?? reduceMotionEnabled) ? 0 : 260
    }

    /// [16] StagedFocusScrim opacity.
    public static let stagedFocusScrimOpacity: Double = CaliberVrTokens.scrimAlpha

    /// [17] FrequencyZeroGate: 0ms for head-tracking, HUD telemetry ticks, or Reduce Motion.
    public static func frequencyZeroDurationMs(
        requestedMs: Int,
        highFrequency: Bool,
        reduceMotion: Bool? = nil
    ) -> Int {
        if highFrequency || (reduceMotion ?? reduceMotionEnabled) || requestedMs <= 0 { return 0 }
        return requestedMs
    }

    /// [18] FittsHitTargetGuard: enforces 48pt house floor (>= 44pt Apple HIG) on iOS/iPadOS.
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
    public let focusRingPt: CGFloat
    public let motionMs: Int
}

public extension CaliberComponentKind {
    @MainActor
    func stateStyle(
        for state: CaliberComponentState,
        darkTheme: Bool = true,
        reduceMotion: Bool? = nil
    ) -> CaliberStateStyle {
        let l1 = darkTheme ? CaliberVrTokens.darkSurfaceL1Hex : CaliberVrTokens.lightSurfaceL1Hex
        let l2 = CaliberVrTokens.surfaceL2Hex(darkTheme: darkTheme)
        let accent = CaliberVrTokens.accentHex(darkTheme: darkTheme)
        let fg = darkTheme ? "#FFFFFF" : "#0F172A"
        let muted = darkTheme ? "#CBD5E1" : "#475569"
        let highFreq = (self == .metricTile || self == .statusIndicator)
        let requestedMs = (self == .sharedModalSheet) ? 300 : 180
        let ms = CaliberVrMotion.frequencyZeroDurationMs(
            requestedMs: requestedMs,
            highFrequency: highFreq,
            reduceMotion: reduceMotion
        )

        switch state {
        case .default:
            return CaliberStateStyle(state: state, containerHex: l1, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: fg, opacity: 1.0, focusRingPt: 0.0, motionMs: ms)
        case .hover:
            return CaliberStateStyle(state: state, containerHex: l2, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: fg, opacity: 1.0, focusRingPt: 0.0, motionMs: ms)
        case .focusVisible:
            return CaliberStateStyle(state: state, containerHex: l2, borderHex: accent, contentHex: fg, opacity: 1.0, focusRingPt: 2.0, motionMs: ms)
        case .active:
            return CaliberStateStyle(state: state, containerHex: accent, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: darkTheme ? "#0F172A" : "#FFFFFF", opacity: 1.0, focusRingPt: 0.0, motionMs: ms)
        case .disabled:
            return CaliberStateStyle(state: state, containerHex: l1, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: muted, opacity: 0.52, focusRingPt: 0.0, motionMs: 0)
        case .loading:
            return CaliberStateStyle(state: state, containerHex: l2, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: muted, opacity: 0.88, focusRingPt: 0.0, motionMs: ms)
        case .empty:
            return CaliberStateStyle(state: state, containerHex: l1, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: muted, opacity: 1.0, focusRingPt: 0.0, motionMs: ms)
        case .error:
            return CaliberStateStyle(state: state, containerHex: CaliberVrTokens.garnetErrorHex, borderHex: CaliberVrTokens.borderInteractiveHex, contentHex: "#FFFFFF", opacity: 1.0, focusRingPt: 2.0, motionMs: ms)
        }
    }
}

private extension Color {
    init(caliberHex hex: String) {
        let cleaned = hex.trimmingCharacters(in: CharacterSet(charactersIn: "#"))
        var value: UInt64 = 0
        Scanner(string: cleaned).scanHexInt64(&value)
        let r = Double((value >> 16) & 0xFF) / 255.0
        let g = Double((value >> 8) & 0xFF) / 255.0
        let b = Double(value & 0xFF) / 255.0
        self.init(red: r, green: g, blue: b)
    }
}

private struct CaliberStateChromeModifier: ViewModifier {
    @Environment(\.accessibilityReduceMotion) private var accessibilityReduceMotion
    let kind: CaliberComponentKind
    let state: CaliberComponentState
    let darkTheme: Bool
    let cornerRadius: CGFloat
    let overrideFillHex: String?
    let overrideTextHex: String?

    @MainActor
    func body(content: Content) -> some View {
        let reduceMotion = accessibilityReduceMotion || CaliberVrMotion.reduceMotionEnabled
        let style = kind.stateStyle(for: state, darkTheme: darkTheme, reduceMotion: reduceMotion)
        let shape = RoundedRectangle(cornerRadius: cornerRadius, style: .continuous)
        let strokeWidth = style.focusRingPt > 0 ? style.focusRingPt : 1.0
        let fillHex = overrideFillHex ?? style.containerHex
        let textHex = overrideTextHex ?? style.contentHex
        let animation: Animation? = style.motionMs > 0
            ? .easeInOut(duration: Double(style.motionMs) / 1000.0)
            : nil
        return content
            .foregroundStyle(Color(caliberHex: textHex))
            .background(shape.fill(Color(caliberHex: fillHex)))
            .overlay(shape.stroke(Color(caliberHex: style.borderHex), lineWidth: strokeWidth))
            .opacity(style.opacity)
            .disabled(state == .disabled || state == .loading)
            .animation(animation, value: state)
    }
}

public extension View {
    /// Applies shared-element geometry morphing with 48pt minimum hit target guard.
    func caliberMatchedWorldCard(id: String, in namespace: Namespace.ID) -> some View {
        self
            .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .matchedGeometryEffect(id: id, in: namespace)
    }

    @MainActor
    internal func caliberStateChrome(
        _ kind: CaliberComponentKind,
        state: CaliberComponentState,
        darkTheme: Bool,
        cornerRadius: CGFloat = 12,
        overrideFillHex: String? = nil,
        overrideTextHex: String? = nil
    ) -> some View {
        modifier(
            CaliberStateChromeModifier(
                kind: kind,
                state: state,
                darkTheme: darkTheme,
                cornerRadius: cornerRadius,
                overrideFillHex: overrideFillHex,
                overrideTextHex: overrideTextHex
            )
        )
    }
}

/// 12 SwiftUI CaliberKit component shells covering all 8 states and 48x48pt house floor.
public struct CaliberSquircleBadge: View {
    @Environment(\.colorScheme) private var colorScheme
    public let label: String
    public let state: CaliberComponentState
    public init(label: String, state: CaliberComponentState = .default) { self.label = label; self.state = state }
    public var body: some View {
        Text(label).font(.caption.weight(.semibold)).padding(8)
            .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .caliberStateChrome(.squircleBadge, state: state, darkTheme: colorScheme == .dark, cornerRadius: 12)
    }
}

public struct CaliberActionButton: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var accessibilityReduceMotion
    @State private var isPulsing: Bool = false
    @State private var pulseTask: Task<Void, Never>?
    public let title: String
    public let state: CaliberComponentState
    public let isPrimaryCta: Bool
    public let action: () -> Void
    public init(
        title: String,
        state: CaliberComponentState = .default,
        isPrimaryCta: Bool = false,
        action: @escaping () -> Void
    ) {
        self.title = title
        self.state = state
        self.isPrimaryCta = isPrimaryCta
        self.action = action
    }
    public var body: some View {
        let reduceMotion = accessibilityReduceMotion || CaliberVrMotion.reduceMotionEnabled
        let pulseAnim = CaliberVrMotion.confirmPulseAnimation(reduceMotion: reduceMotion)
        let usePrimaryFill = isPrimaryCta && state != .error && state != .disabled
        Button(action: {
            pulseTask?.cancel()
            if !reduceMotion {
                isPulsing = true
                let resetDelayNs = UInt64(CaliberVrMotion.confirmPulseDurationMs(reduceMotion: false)) * 500_000
                pulseTask = Task { @MainActor in
                    try? await Task.sleep(nanoseconds: resetDelayNs)
                    guard !Task.isCancelled else { return }
                    isPulsing = false
                }
            } else {
                isPulsing = false
            }
            action()
        }) {
            Text(title)
                .font(.subheadline.weight(.semibold))
                .padding(.horizontal, 16)
                .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .caliberStateChrome(
            .actionButton,
            state: state,
            darkTheme: colorScheme == .dark,
            cornerRadius: 12,
            overrideFillHex: usePrimaryFill ? CaliberVrTokens.primaryCtaFillHex : nil,
            overrideTextHex: usePrimaryFill ? CaliberVrTokens.primaryCtaTextHex : nil
        )
        .scaleEffect(CaliberVrMotion.confirmPulseScale(pressed: isPulsing, reduceMotion: reduceMotion))
        .animation(pulseAnim, value: isPulsing)
        .onDisappear {
            pulseTask?.cancel()
            pulseTask = nil
            isPulsing = false
        }
    }
}

/// Explicit 48pt x 48pt Caliber v2.1 dismiss button (SC 1.4.11 #64748B border, ✕ glyph, ConfirmPulse).
public struct CaliberCloseButton: View {
    @Environment(\.accessibilityReduceMotion) private var accessibilityReduceMotion
    @State private var isPulsing: Bool = false
    @State private var pulseTask: Task<Void, Never>?
    public let accessibilityLabelText: String
    public let action: () -> Void

    public init(accessibilityLabelText: String = "Close", action: @escaping () -> Void) {
        self.accessibilityLabelText = accessibilityLabelText
        self.action = action
    }

    public var body: some View {
        let reduceMotion = accessibilityReduceMotion || CaliberVrMotion.reduceMotionEnabled
        let shape = RoundedRectangle(cornerRadius: 24, style: .continuous)
        Button(action: {
            pulseTask?.cancel()
            if !reduceMotion {
                isPulsing = true
                let resetDelayNs = UInt64(CaliberVrMotion.confirmPulseDurationMs(reduceMotion: false)) * 500_000
                pulseTask = Task { @MainActor in
                    try? await Task.sleep(nanoseconds: resetDelayNs)
                    guard !Task.isCancelled else { return }
                    isPulsing = false
                }
            } else {
                isPulsing = false
            }
            action()
        }) {
            Text("✕")
                .font(.headline.weight(.bold))
                .foregroundStyle(Color(caliberHex: CaliberVrTokens.primaryCtaTextHex))
                .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
                .background(shape.fill(Color(caliberHex: CaliberVrTokens.darkBgL0Hex)))
                .overlay(shape.stroke(Color(caliberHex: CaliberVrTokens.borderInteractiveHex), lineWidth: 1.5))
                .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .scaleEffect(CaliberVrMotion.confirmPulseScale(pressed: isPulsing, reduceMotion: reduceMotion))
        .animation(CaliberVrMotion.confirmPulseAnimation(reduceMotion: reduceMotion), value: isPulsing)
        .accessibilityLabel(accessibilityLabelText)
        .onDisappear {
            pulseTask?.cancel()
            pulseTask = nil
            isPulsing = false
        }
    }
}

public struct CaliberCalmPill: View {
    @Environment(\.colorScheme) private var colorScheme
    public let title: String
    public let state: CaliberComponentState
    public init(title: String, state: CaliberComponentState = .default) { self.title = title; self.state = state }
    public var body: some View {
        Text(title).padding(.horizontal, 12).padding(.vertical, 8)
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .caliberStateChrome(.calmPill, state: state, darkTheme: colorScheme == .dark, cornerRadius: 24)
    }
}

public struct CaliberCardSurface<Content: View>: View {
    @Environment(\.colorScheme) private var colorScheme
    public let state: CaliberComponentState
    public let content: () -> Content
    public init(state: CaliberComponentState = .default, @ViewBuilder content: @escaping () -> Content) {
        self.state = state; self.content = content
    }
    public var body: some View {
        content().padding(16)
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt, alignment: .leading)
            .caliberStateChrome(.cardSurface, state: state, darkTheme: colorScheme == .dark, cornerRadius: 16)
    }
}

public struct CaliberSharedModalSheet<Content: View>: View {
    @Environment(\.colorScheme) private var colorScheme
    public let state: CaliberComponentState
    public let onDismiss: (() -> Void)?
    public let content: () -> Content
    public init(
        state: CaliberComponentState = .default,
        onDismiss: (() -> Void)? = nil,
        @ViewBuilder content: @escaping () -> Content
    ) {
        self.state = state
        self.onDismiss = onDismiss
        self.content = content
    }
    public var body: some View {
        ZStack {
            if let onDismiss {
                Color(caliberHex: CaliberVrTokens.darkBgL0Hex)
                    .opacity(CaliberVrMotion.stagedFocusScrimOpacity)
                    .ignoresSafeArea()
                    .contentShape(Rectangle())
                    .onTapGesture { onDismiss() }
                    .accessibilityAddTraits(.isButton)
                    .accessibilityLabel("Dismiss")
            } else {
                Color(caliberHex: CaliberVrTokens.darkBgL0Hex)
                    .opacity(CaliberVrMotion.stagedFocusScrimOpacity)
                    .ignoresSafeArea()
            }
            content().padding(20)
                .caliberStateChrome(.sharedModalSheet, state: state, darkTheme: colorScheme == .dark, cornerRadius: 20)
        }
    }
}

public struct CaliberSegmentedSwitch: View {
    @Environment(\.colorScheme) private var colorScheme
    public let options: [String]
    @Binding public var selection: Int
    public let state: CaliberComponentState
    public init(options: [String], selection: Binding<Int>, state: CaliberComponentState = .default) {
        self.options = options; self._selection = selection; self.state = state
    }
    public var body: some View {
        let dark = (colorScheme == .dark)
        let activeFill = Color(caliberHex: CaliberVrTokens.accentHex(darkTheme: dark))
        let activeFg = Color(caliberHex: dark ? "#0F172A" : "#FFFFFF")
        let inactiveFg = Color(caliberHex: dark ? "#FFFFFF" : "#0F172A")
        HStack(spacing: 4) {
            ForEach(options.indices, id: \.self) { idx in
                let selected = (idx == selection)
                Button(action: { selection = idx }) {
                    Text(options[idx])
                        .font(.subheadline.weight(selected ? .semibold : .regular))
                        .padding(.horizontal, 10)
                        .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
                        .foregroundStyle(selected ? activeFg : inactiveFg)
                        .background(
                            RoundedRectangle(cornerRadius: 8, style: .continuous)
                                .fill(selected ? activeFill : Color.clear)
                        )
                        .contentShape(Rectangle())
                }
                .buttonStyle(.plain)
                .accessibilityAddTraits(selected ? .isSelected : [])
            }
        }
        .padding(4)
        .caliberStateChrome(.segmentedSwitch, state: state, darkTheme: dark, cornerRadius: 12)
    }
}

public struct CaliberStatusIndicator: View {
    @Environment(\.colorScheme) private var colorScheme
    public let text: String
    public let state: CaliberComponentState
    public init(text: String, state: CaliberComponentState = .default) { self.text = text; self.state = state }
    public var body: some View {
        Text(text).font(.caption).monospacedDigit()
            .padding(.horizontal, 10)
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .caliberStateChrome(.statusIndicator, state: state, darkTheme: colorScheme == .dark, cornerRadius: 12)
    }
}

public struct CaliberDisclosurePanel<Content: View>: View {
    @Environment(\.colorScheme) private var colorScheme
    public let title: String
    public let state: CaliberComponentState
    public let content: () -> Content
    public init(title: String, state: CaliberComponentState = .default, @ViewBuilder content: @escaping () -> Content) {
        self.title = title; self.state = state; self.content = content
    }
    public var body: some View {
        DisclosureGroup(title, content: content)
            .padding(.horizontal, 12)
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt)
            .caliberStateChrome(.disclosurePanel, state: state, darkTheme: colorScheme == .dark, cornerRadius: 12)
    }
}

public struct CaliberToastBanner: View {
    @Environment(\.colorScheme) private var colorScheme
    public let message: String
    public let state: CaliberComponentState
    public init(message: String, state: CaliberComponentState = .default) { self.message = message; self.state = state }
    public var body: some View {
        Text(message).padding(12)
            .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt, alignment: .leading)
            .caliberStateChrome(.toastBanner, state: state, darkTheme: colorScheme == .dark, cornerRadius: 12)
    }
}

public struct CaliberSearchCommandBar: View {
    @Environment(\.colorScheme) private var colorScheme
    public let label: String
    public let placeholder: String
    @Binding public var query: String
    public let state: CaliberComponentState
    public init(
        label: String,
        placeholder: String = "",
        query: Binding<String>,
        state: CaliberComponentState = .default
    ) {
        self.label = label
        self.placeholder = placeholder
        self._query = query
        self.state = state
    }
    public var body: some View {
        VStack(alignment: .leading, spacing: 4) {
            Text(label).font(.caption)
            TextField(placeholder, text: $query)
                .accessibilityLabel(label)
                .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt)
        }
        .padding(.horizontal, 12)
        .padding(.vertical, 6)
        .caliberStateChrome(.searchCommandBar, state: state, darkTheme: colorScheme == .dark, cornerRadius: 12)
    }
}

public struct CaliberMetricTile: View {
    @Environment(\.colorScheme) private var colorScheme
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
        .padding(12)
        .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt, alignment: .leading)
        .caliberStateChrome(.metricTile, state: state, darkTheme: colorScheme == .dark, cornerRadius: 12)
    }
}

public struct CaliberEmptyErrorState: View {
    @Environment(\.colorScheme) private var colorScheme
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
                CaliberActionButton(title: primaryActionTitle, state: .default, action: primaryAction)
            }
        }
        .padding(16)
        .frame(minHeight: CaliberVrTokens.iosMinHitTargetPt, alignment: .leading)
        .caliberStateChrome(.emptyErrorState, state: state, darkTheme: colorScheme == .dark, cornerRadius: 16)
    }
}
