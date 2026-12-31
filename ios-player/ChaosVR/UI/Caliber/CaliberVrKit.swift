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
        let l1: String
        if darkTheme {
            l1 = CaliberVrTokens.darkSurfaceL1Hex
        } else {
            l1 = CaliberVrTokens.lightSurfaceL1Hex
        }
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

/// Press-down scale style bound directly to configuration.isPressed (0ms under Reduce Motion).
public struct CaliberPressScaleButtonStyle: ButtonStyle {
    public let pressedScale: CGFloat
    public let reduceMotion: Bool

    public init(pressedScale: CGFloat = CaliberAsyncActionTokens.pressScale, reduceMotion: Bool = false) {
        self.pressedScale = pressedScale
        self.reduceMotion = reduceMotion
    }

    public func makeBody(configuration: Configuration) -> some View {
        PressScaleBody(
            label: configuration.label,
            isPressed: configuration.isPressed,
            pressedScale: pressedScale,
            reduceMotion: reduceMotion
        )
    }

    private struct PressScaleBody<Label: View>: View {
        @Environment(\.accessibilityReduceMotion) private var envReduceMotion
        let label: Label
        let isPressed: Bool
        let pressedScale: CGFloat
        let reduceMotion: Bool

        var body: some View {
            let effectiveReduceMotion = reduceMotion || envReduceMotion || CaliberVrMotion.reduceMotionEnabled
            let targetScale = (isPressed && !effectiveReduceMotion) ? pressedScale : 1.0
            let anim: Animation? = effectiveReduceMotion ? nil : CaliberVrMotion.confirmPulseAnimation(reduceMotion: false)
            label
                .scaleEffect(targetScale, anchor: .center)
                .animation(anim, value: isPressed)
        }
    }
}

public struct CaliberActionButton: View {
    @Environment(\.colorScheme) private var colorScheme
    @Environment(\.accessibilityReduceMotion) private var accessibilityReduceMotion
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
        let usePrimaryFill = isPrimaryCta && state != .error && state != .disabled
        Button(action: action) {
            Text(title)
                .font(.subheadline.weight(.semibold))
                .padding(.horizontal, 16)
                .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
                .contentShape(Rectangle())
                .caliberStateChrome(
                    .actionButton,
                    state: state,
                    darkTheme: colorScheme == .dark,
                    cornerRadius: 12,
                    overrideFillHex: usePrimaryFill ? CaliberVrTokens.primaryCtaFillHex : nil,
                    overrideTextHex: usePrimaryFill ? CaliberVrTokens.primaryCtaTextHex : nil
                )
        }
        .buttonStyle(
            CaliberPressScaleButtonStyle(
                pressedScale: CaliberVrMotion.confirmPulseScale(pressed: true, reduceMotion: reduceMotion),
                reduceMotion: reduceMotion
            )
        )
        .disabled(state == .disabled || state == .loading)
    }
}

/// Explicit 48pt x 48pt Caliber v2.1 dismiss button (SC 1.4.11 #64748B border, ✕ glyph, ConfirmPulse).
public struct CaliberCloseButton: View {
    @Environment(\.accessibilityReduceMotion) private var accessibilityReduceMotion
    public let accessibilityLabelText: String
    public let action: () -> Void

    public init(accessibilityLabelText: String = "Close", action: @escaping () -> Void) {
        self.accessibilityLabelText = accessibilityLabelText
        self.action = action
    }

    public var body: some View {
        let reduceMotion = accessibilityReduceMotion || CaliberVrMotion.reduceMotionEnabled
        let shape = RoundedRectangle(cornerRadius: 24, style: .continuous)
        Button(action: action) {
            Text("✕")
                .font(.headline.weight(.bold))
                .foregroundStyle(Color(caliberHex: CaliberVrTokens.primaryCtaTextHex))
                .frame(minWidth: CaliberVrTokens.iosMinHitTargetPt, minHeight: CaliberVrTokens.iosMinHitTargetPt)
                .background(shape.fill(Color(caliberHex: CaliberVrTokens.darkBgL0Hex)))
                .overlay(shape.stroke(Color(caliberHex: CaliberVrTokens.borderInteractiveHex), lineWidth: 1.5))
                .contentShape(Rectangle())
        }
        .buttonStyle(
            CaliberPressScaleButtonStyle(
                pressedScale: CaliberVrMotion.confirmPulseScale(pressed: true, reduceMotion: reduceMotion),
                reduceMotion: reduceMotion
            )
        )
        .accessibilityLabel(accessibilityLabelText)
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

/// 4-phase CaliberAsyncAction lifecycle parity for iOS Refresh / Sync / Retry controls (#124).
public enum CaliberAsyncActionPhase: String, Equatable, Sendable {
    case idle
    case loading
    case success
    case error
}

public enum CaliberHapticCue: String, Equatable, Sendable {
    case none
    case tap
    case confirm
    case reject
}

public enum CaliberAsyncActionTokens {
    public static let reducedMotionMs: Int = 0
    public static let pressScale: CGFloat = 0.97
    public static let minEnterScale: CGFloat = 0.92
    public static let opticalIconSwapMs: Int = 180
    public static let confirmPulseMs: Int = 220
    public static let settledSuccessResetMs: Int = 1_200
    public static let fixedMinWidthPt: CGFloat = 108.0
    public static let quietMinHeightPt: CGFloat = CaliberVrTokens.iosMinHitTargetPt
    public static let spinnerSizePt: CGFloat = 18.0
    public static let opticalAlignmentTolerancePt: CGFloat = 1.0
    public static let defaultIdleLabel = "Refresh"
    public static let loadingLabel = "Syncing"
    public static let successLabel = "✓ Updated"
    public static let retryLabel = "Retry"

    public static func pressScale(reduceMotion: Bool) -> CGFloat {
        reduceMotion ? 1.0 : pressScale
    }

    public static func enterStartScale(reduceMotion: Bool) -> CGFloat {
        reduceMotion ? 1.0 : minEnterScale
    }

    public static func sizerLabels(idleLabel: String) -> [String] {
        var result: [String] = []
        for candidate in [idleLabel, loadingLabel, successLabel, retryLabel] where !result.contains(candidate) {
            result.append(candidate)
        }
        return result
    }

    public static func opticalSwapDurationMs(reduceMotion: Bool) -> Int {
        reduceMotion ? reducedMotionMs : opticalIconSwapMs
    }

    public static func confirmPulseDurationMs(reduceMotion: Bool) -> Int {
        reduceMotion ? reducedMotionMs : confirmPulseMs
    }

    public static func formatRelativeAge(lastSeen: Date?, now: Date = Date()) -> String {
        guard let lastSeen else { return "Never synced" }
        let seconds = max(0, Int(now.timeIntervalSince(lastSeen)))
        if seconds < 5 { return "Just now" }
        if seconds < 60 { return "\(seconds)s ago" }
        if seconds < 3_600 { return "\(seconds / 60)m ago" }
        if seconds < 86_400 { return "\(seconds / 3_600)h ago" }
        return "\(seconds / 86_400)d ago"
    }

    public static func formatCompanionFreshness(
        isPaired: Bool,
        isOnline: Bool,
        lastSeen: Date?,
        now: Date = Date()
    ) -> String {
        guard isPaired else { return "Not paired" }
        let age = formatRelativeAge(lastSeen: lastSeen, now: now)
        if isOnline, lastSeen != nil { return "Synced · \(age)" }
        if !isOnline, lastSeen != nil { return "Offline · \(age)" }
        return isOnline ? "Connected" : "Offline · Not synced"
    }

    private static let escDqVal = #"\\"(?:[^"\\]|\\(?:\\\\"|\\|[^"\\]))*(?:\\"|"|\\?$)"#
    private static let escSqVal = #"\\'(?:[^'\\]|\\(?:\\\\'|\\|[^'\\]))*(?:\\'|'|\\?$)"#
    private static let dqVal = #""(?:\\.|[^"\\])*(?:"|\\?$)"#
    private static let sqVal = #"'(?:\\.|[^'\\])*(?:'|\\?$)"#
    private static let valuePattern = "(?:\(escDqVal)|\(escSqVal)|\(dqVal)|\(sqVal)|[^\\s\"',;&}]+)"
    private static let digestVal = "(?:\(escDqVal)|\(escSqVal)|\(dqVal)|\(sqVal)|[^\\s\",;&}\\]]+)"
    private static let zeroWidthPattern = "[\\u00AD\\u034F\\u061C\\u180E\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F\\uFEFF]+"
    private static let controlAndBidiPattern = "[\\r\\n\\t\\u0000-\\u001F\\u007F\\u0085\\u00A0\\u00AD\\u034F\\u061C\\u1680\\u180E\\u2000-\\u200F\\u2028\\u2029\\u202A-\\u202E\\u202F\\u205F\\u2060-\\u206F\\u3000\\uFEFF]+"

    private static func applyRedactionRules(_ input: String) -> String {
        var safe = input
        safe = replacingMatches(in: safe, pattern: "[a-zA-Z][a-zA-Z0-9+.\\-]*://\\S+", with: "[redacted]")
        safe = replacingMatches(in: safe, pattern: #"(?i)["']?\b(?:authorization|proxy-authorization)["']?\s*[:=]\s*(?:\\"\s*(?:Bearer|Basic|Digest|Token)\b(?:[^"\\]|\\(?:\\\\"|\\|[^"\\]))*(?:\\"|"|\\?$)|\\'\s*(?:Bearer|Basic|Digest|Token)\b(?:[^'\\]|\\(?:\\\\'|\\|[^'\\]))*(?:\\'|'|\\?$)|"\s*(?:Bearer|Basic|Digest|Token)\b(?:\\.|[^"\\])*(?:"|\\?$)|'\s*(?:Bearer|Basic|Digest|Token)\b(?:\\.|[^'\\])*(?:'|\\?$))"#, with: "[redacted]")
        safe = replacingMatches(in: safe, pattern: #"(?i)["']?\b(?:authorization|proxy-authorization)["']?\s*[:=]\s*["']?Digest\b[^\r\n}\]]*(?:["'])?"#, with: "[redacted]")
        safe = replacingMatches(in: safe, pattern: #"(?i)["']?\b(?:authorization|proxy-authorization)["']?\s*[:=]\s*(?:Bearer|Basic|Digest|Token)(?:\s+|[:=]\s*|(?=\\?["'](?!\s*[:=])))"# + valuePattern, with: "[redacted]")
        safe = replacingMatches(in: safe, pattern: #"(?i)["']?\b(?:set-)?cookie["']?\s*[:=]\s*(?:"# + "\(escDqVal)|\(escSqVal)|\(dqVal)|\(sqVal)|[^\\r\\n}\\]]+)", with: "[redacted]")
        safe = replacingMatches(in: safe, pattern: #"(?i)\bDigest(?:\s+|[:=]\s*)[A-Za-z0-9_*-]+\s*=\s*"# + digestVal + #"(?:(?:\s*[,;]\s*|\s+)[A-Za-z0-9_*-]+\s*=\s*"# + digestVal + ")*", with: "Digest [redacted]")
        safe = replacingMatches(in: safe, pattern: #"(?i)\b(Bearer|Basic|Digest|Token)(?:\s+|[:=]\s*|(?=\\?["'](?!\s*[:=])))"# + valuePattern, with: "$1 [redacted]")
        safe = replacingMatches(
            in: safe,
            pattern: #"(?i)["']?(token|pin|spki|secret|password|passwd|key|auth|authorization|cookie|bearer|basic|digest)["']?\s*(?:[:=]|%3D)\s*"# + valuePattern,
            with: "[redacted]"
        )
        safe = replacingMatches(in: safe, pattern: "\\b[0-9a-fA-F]{32,}\\b", with: "[redacted]")
        safe = replacingMatches(in: safe, pattern: "\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d+)?\\b", with: "[host]")
        safe = replacingMatches(in: safe, pattern: "\\[?(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}\\]?(?::\\d+)?", with: "[host]")
        safe = replacingMatches(in: safe, pattern: "(?:/[^\\s/:,;'\"\\\\]+){2,}", with: "[path]")
        safe = replacingMatches(in: safe, pattern: "[A-Za-z]:\\\\[^\\s,;'\"\\\\]+(?:\\\\[^\\s,;'\"\\\\]+)*", with: "[path]")
        return safe.trimmingCharacters(in: .whitespacesAndNewlines)
    }

    public static func redactErrorReason(_ raw: String?) -> String {
        guard let raw, !raw.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty else {
            return "Sync failed - tap Retry"
        }
        let cleaned = replacingMatches(
            in: raw,
            pattern: controlAndBidiPattern,
            with: " "
        ).trimmingCharacters(in: .whitespacesAndNewlines)
        let hasZeroWidth = hasMatch(in: raw, pattern: zeroWidthPattern)
        let stripped: String
        if hasZeroWidth {
            let withoutZeroWidth = replacingMatches(in: raw, pattern: zeroWidthPattern, with: "")
            stripped = replacingMatches(in: withoutZeroWidth, pattern: controlAndBidiPattern, with: " ")
                .trimmingCharacters(in: .whitespacesAndNewlines)
        } else {
            stripped = cleaned
        }
        guard !cleaned.isEmpty || !stripped.isEmpty else { return "Sync failed - tap Retry" }
        let low = cleaned.lowercased()
        let lowStripped = stripped.lowercased()
        if low.contains("timeout") || low.contains("timed out") || lowStripped.contains("timeout") || lowStripped.contains("timed out") {
            return "Companion timed out - tap Retry"
        }
        if low.contains("ssl") || low.contains("spki") || low.contains("pin mismatch") || low.contains("certificate") ||
            lowStripped.contains("ssl") || lowStripped.contains("spki") || lowStripped.contains("pin mismatch") || lowStripped.contains("certificate") {
            return "Companion security pin mismatch - tap Retry"
        }
        if low.contains("offline") || low.contains("unreachable") || low.contains("network") ||
            lowStripped.contains("offline") || lowStripped.contains("unreachable") || lowStripped.contains("network") {
            return "Companion unreachable - tap Retry"
        }
        let redactedSpace = applyRedactionRules(cleaned)
        let safe: String
        if !hasZeroWidth {
            safe = redactedSpace
        } else {
            let redactedStrip = applyRedactionRules(stripped)
            let spaceChanged = redactedSpace != cleaned
            let stripChanged = redactedStrip != stripped
            let spaceNorm = replacingMatches(in: redactedSpace, pattern: " {2,}", with: " ")
            let stripNorm = replacingMatches(in: redactedStrip, pattern: " {2,}", with: " ")
            if !spaceChanged && !stripChanged {
                safe = redactedSpace
            } else if spaceChanged && stripChanged && spaceNorm == stripNorm {
                safe = redactedSpace
            } else {
                safe = ""
            }
        }
        let trimmed = String(safe.trimmingCharacters(in: .whitespacesAndNewlines).prefix(72))
        if trimmed.isEmpty || trimmed == "[redacted]" {
            return "Sync failed - tap Retry"
        }
        return trimmed.lowercased().contains("retry") ? trimmed : "\(trimmed) - tap Retry"
    }

    private static func hasMatch(in text: String, pattern: String) -> Bool {
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return false }
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        return regex.firstMatch(in: text, options: [], range: range) != nil
    }

    private static func replacingMatches(in text: String, pattern: String, with template: String) -> String {
        guard let regex = try? NSRegularExpression(pattern: pattern) else { return text }
        let range = NSRange(text.startIndex..<text.endIndex, in: text)
        return regex.stringByReplacingMatches(in: text, options: [], range: range, withTemplate: template)
    }
}

@MainActor
public final class CaliberAsyncActionController: ObservableObject {
    @Published public private(set) var phase: CaliberAsyncActionPhase = .idle
    @Published public private(set) var errorMessage: String? = nil
    @Published public private(set) var lastUpdatedAt: Date? = nil
    @Published public private(set) var lastHapticCue: CaliberHapticCue = .none

    public let idleLabel: String
    private var generation: UInt64 = 0
    private nonisolated(unsafe) var resetTask: Task<Void, Never>?
    private var disposed: Bool = false

    public init(idleLabel: String = CaliberAsyncActionTokens.defaultIdleLabel) {
        self.idleLabel = idleLabel
    }

    deinit {
        resetTask?.cancel()
        resetTask = nil
    }

    public var isInFlight: Bool { phase == .loading }

    public var currentLabel: String {
        switch phase {
        case .idle: return idleLabel
        case .loading: return CaliberAsyncActionTokens.loadingLabel
        case .success: return CaliberAsyncActionTokens.successLabel
        case .error: return CaliberAsyncActionTokens.retryLabel
        }
    }

    @discardableResult
    public func beginAction() -> Bool {
        guard !disposed, phase != .loading else { return false }
        generation &+= 1
        resetTask?.cancel()
        resetTask = nil
        phase = .loading
        errorMessage = nil
        lastHapticCue = .tap
        emitPlatformHaptic(.tap)
        return true
    }

    @discardableResult
    public func completeSuccess(now: Date = Date(), autoReset: Bool = true) -> Bool {
        guard !disposed else { return false }
        generation &+= 1
        let settledGen = generation
        resetTask?.cancel()
        phase = .success
        errorMessage = nil
        lastUpdatedAt = now
        lastHapticCue = .confirm
        emitPlatformHaptic(.confirm)
        if autoReset {
            let delayNs = UInt64(CaliberAsyncActionTokens.settledSuccessResetMs) * 1_000_000
            resetTask = Task { @MainActor [weak self] in
                try? await Task.sleep(nanoseconds: delayNs)
                guard !Task.isCancelled, let self else { return }
                guard !self.disposed, self.generation == settledGen, self.phase == .success else { return }
                self.phase = .idle
                self.lastHapticCue = .none
            }
        }
        return true
    }

    @discardableResult
    public func completeError(_ rawReason: String?) -> Bool {
        guard !disposed else { return false }
        generation &+= 1
        resetTask?.cancel()
        resetTask = nil
        phase = .error
        errorMessage = CaliberAsyncActionTokens.redactErrorReason(rawReason)
        lastHapticCue = .reject
        emitPlatformHaptic(.reject)
        return true
    }

    public func resetToIdle(clearLastUpdated: Bool = false) {
        guard !disposed else { return }
        generation &+= 1
        resetTask?.cancel()
        resetTask = nil
        phase = .idle
        errorMessage = nil
        lastHapticCue = .none
        if clearLastUpdated {
            lastUpdatedAt = nil
        }
    }

    public func dispose() {
        disposed = true
        generation &+= 1
        resetTask?.cancel()
        resetTask = nil
        phase = .idle
        errorMessage = nil
        lastHapticCue = .none
    }

    private func emitPlatformHaptic(_ cue: CaliberHapticCue) {
        #if canImport(UIKit) && os(iOS)
        switch cue {
        case .none:
            break
        case .tap:
            UIImpactFeedbackGenerator(style: .light).impactOccurred()
        case .confirm:
            UINotificationFeedbackGenerator().notificationOccurred(.success)
        case .reject:
            UINotificationFeedbackGenerator().notificationOccurred(.error)
        }
        #else
        _ = cue
        #endif
    }
}

/// Quiet K03 secondary 48pt refresh button with invisible max-label ZStack sizers (CLS=0 across
/// Dynamic Type), Voxel Emerald spinner, press-bound 0.97 ButtonStyle, OpticalIconSwap 180ms
/// (minEnterScale=0.92), and 0ms reduced motion.
public struct CaliberRefreshButton: View {
    @Environment(\.accessibilityReduceMotion) private var accessibilityReduceMotion
    @ObservedObject private var controller: CaliberAsyncActionController
    private let action: () -> Void

    public init(controller: CaliberAsyncActionController, action: @escaping () -> Void) {
        self.controller = controller
        self.action = action
    }

    public var body: some View {
        let reduceMotion = accessibilityReduceMotion || CaliberVrMotion.reduceMotionEnabled
        let shape = RoundedRectangle(cornerRadius: 12, style: .continuous)
        let fillHex: String = {
            switch controller.phase {
            case .idle: return CaliberVrTokens.darkSurfaceL1Hex
            case .loading, .success: return CaliberVrTokens.darkSurfaceL2Hex
            case .error: return CaliberVrTokens.garnetErrorHex
            }
        }()
        let borderHex: String = {
            switch controller.phase {
            case .success: return CaliberVrTokens.emeraldDarkHex
            case .error: return CaliberVrTokens.primaryCtaTextHex
            case .idle, .loading: return CaliberVrTokens.borderInteractiveHex
            }
        }()
        let textHex: String = (controller.phase == .success)
            ? CaliberVrTokens.emeraldDarkHex
            : CaliberVrTokens.primaryCtaTextHex
        let swapMs = CaliberAsyncActionTokens.opticalSwapDurationMs(reduceMotion: reduceMotion)
        let swapAnim: Animation? = swapMs > 0 ? .easeInOut(duration: Double(swapMs) / 1000.0) : nil
        let enterScale = CaliberAsyncActionTokens.enterStartScale(reduceMotion: reduceMotion)
        let enterTransition: AnyTransition = reduceMotion
            ? .identity
            : .opacity.combined(with: .scale(scale: enterScale, anchor: .center))

        Button(action: action) {
            ZStack(alignment: .center) {
                // Invisible max-label sizers reserve the widest/tallest phase across Dynamic Type (CLS=0).
                ForEach(CaliberAsyncActionTokens.sizerLabels(idleLabel: controller.idleLabel), id: \.self) { label in
                    Text(label)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                        .truncationMode(.tail)
                        .monospacedDigit()
                        .hidden()
                        .accessibilityHidden(true)
                }
                Color.clear
                    .frame(width: CaliberAsyncActionTokens.spinnerSizePt, height: CaliberAsyncActionTokens.spinnerSizePt)
                    .accessibilityHidden(true)

                if controller.phase == .loading {
                    ProgressView()
                        .controlSize(.small)
                        .frame(
                            width: CaliberAsyncActionTokens.spinnerSizePt,
                            height: CaliberAsyncActionTokens.spinnerSizePt
                        )
                        .tint(Color(caliberHex: CaliberVrTokens.emeraldDarkHex))
                        .accessibilityLabel("Syncing")
                        .transition(enterTransition)
                } else {
                    Text(controller.currentLabel)
                        .font(.subheadline.weight(.semibold))
                        .lineLimit(1)
                        .truncationMode(.tail)
                        .monospacedDigit()
                        .foregroundStyle(Color(caliberHex: textHex))
                        .transition(enterTransition)
                }
            }
            .padding(.horizontal, 12)
            .frame(minHeight: CaliberAsyncActionTokens.quietMinHeightPt, alignment: .center)
            .background(shape.fill(Color(caliberHex: fillHex)))
            .overlay(shape.stroke(Color(caliberHex: borderHex), lineWidth: controller.phase == .idle ? 1.0 : 1.5))
            .contentShape(Rectangle())
        }
        .buttonStyle(
            CaliberPressScaleButtonStyle(
                pressedScale: CaliberAsyncActionTokens.pressScale(reduceMotion: reduceMotion),
                reduceMotion: reduceMotion
            )
        )
        .disabled(controller.isInFlight)
        .animation(swapAnim, value: controller.phase)
    }
}
