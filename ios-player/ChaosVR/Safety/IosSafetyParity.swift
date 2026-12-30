// SPDX-License-Identifier: MIT
import SwiftUI

/// Cross-platform Android <-> iOS VR safety & comfort parity invariants (ADR-007, ADR-019, W8).
public enum ChaosVrSafetyInvariants {
    /// ADR-019: COPPA strict zero-microphone / zero-camera / zero-tracking invariant.
    public static let coppaZeroMicrophone = true
    public static let coppaZeroCamera = true
    public static let coppaZeroTelemetry = true

    /// W8 comfort & WCAG 2.3.1 limits matching Android & C++20 native core.
    public static let maxStereoDisparityDeg: Double = 1.5
    public static let maxWcagFlashHz: Double = 3.0
    public static let maxAcousticDba: Double = 82.0

    /// ADR-007: Mandatory non-skippable 20-20-20 eye-rest duration.
    public static let restBreakDurationSeconds: Int = 20
    public static let restSanctuarySkippable: Bool = false
}

/// Non-skippable ADR-007 `RestSanctuaryOverlay` parity view for Chaos VR iOS/iPadOS.
public struct RestSanctuaryOverlayView: View {
    public let remainingSeconds: Int
    public let sessionCapReached: Bool

    public init(remainingSeconds: Int, sessionCapReached: Bool = false) {
        self.remainingSeconds = max(0, remainingSeconds)
        self.sessionCapReached = sessionCapReached
    }

    public var body: some View {
        ZStack {
            Color(red: 15.0 / 255.0, green: 23.0 / 255.0, blue: 42.0 / 255.0)
                .ignoresSafeArea()
            VStack(spacing: 16) {
                Text(sessionCapReached ? "Great adventure! Time to take a break." : "Rest your eyes! Look far away (\(remainingSeconds)s)")
                    .font(.headline.weight(.bold))
                    .foregroundStyle(.white)
                    .multilineTextAlignment(.center)
                    .monospacedDigit()
                Text(sessionCapReached ? "Ask a grown-up to help put the headset away." : "Take slow breaths & watch the glowing lanterns float up.")
                    .font(.subheadline)
                    .foregroundStyle(Color(red: 203.0 / 255.0, green: 213.0 / 255.0, blue: 225.0 / 255.0))
                    .multilineTextAlignment(.center)
            }
            .padding(24)
        }
        .interactiveDismissDisabled(true)
        .accessibilityAddTraits(.isModal)
    }
}
