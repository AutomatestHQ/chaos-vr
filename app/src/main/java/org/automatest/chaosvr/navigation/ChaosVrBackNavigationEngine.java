// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.navigation;

import java.util.Objects;

/**
 * Clean-room Wave CVX Predictive & Immersive Side-Swipe Back Navigation Engine for Chaos VR.
 *
 * <p>Solves four concrete live Android 10-16 VR navigation defects audited in v1.20261229.11:
 * <ol>
 *   <li>Pop-by-one hierarchical unwind across active playback/VR/modal states without calling
 *       {@code Activity.finish()} prematurely.</li>
 *   <li>Samsung One UI / Android immersive-sticky edge-swipe arbitration via an inward {@code <= 28dp}
 *       edge-gutter recognizer ({@code |dx| > 1.8 * |dy|}, {@code >= 32dp} travel) paired with a
 *       {@code 180ms} monotonic {@code elapsedRealtime} dedup gate so {@code OnBackInvokedCallback}
 *       and fallback touch gestures never double-pop.</li>
 *   <li>Non-skippable ADR-007 {@code RestSanctuaryOverlay} safety preservation and locked
 *       {@code VisorTouchShield} unintentional-brush protection.</li>
 *   <li>Root {@code MAIN_MENU} double-swipe exit confirmation ({@code 2,200ms} window) emitting a
 *       dual-mode Caliber v2.1 floating exit toast (2D pill on Main Menu; stereo-locked L/R HUD quads
 *       at {@code <= 1.5 deg} disparity when stereo mode is active, never a mono OS {@code Toast}).</li>
 * </ol>
 */
public final class ChaosVrBackNavigationEngine {

    public static final long BACK_DEDUP_WINDOW_MS = 180L;
    public static final long EXIT_CONFIRM_WINDOW_MS = 2_200L;
    public static final float MAX_EDGE_GUTTER_DP = 28.0f;
    public static final float MIN_EDGE_COMMIT_DP = 32.0f;
    public static final float MIN_HORIZONTAL_DOMINANCE_RATIO = 1.8f;
    public static final float MAX_STEREO_TOAST_DISPARITY_DEG = 1.5f;
    public static final String EXIT_TOAST_MESSAGE = "Swipe back again to exit";

    public enum BackSource {
        ON_BACK_INVOKED_CALLBACK,
        EDGE_SWIPE_FALLBACK,
        HARDWARE_OR_BT_KEY_BACK
    }

    public enum NavigationAction {
        IGNORED_DEDUP,
        BLOCKED_REST_SANCTUARY_MANDATORY,
        BLOCKED_VISOR_TOUCH_SHIELD_LOCKED,
        DISMISS_COMPANION_DIALOG,
        CLOSE_PARENT_DRAWER,
        CLOSE_DIEGETIC_VR_MENU,
        STOP_REMOTE_PLAY_TO_HUB,
        STOP_CINEMA_PLAYBACK_TO_LIBRARY,
        EXIT_VR_WORLD_TO_MAIN_MENU,
        SHOW_FLOATING_EXIT_TOAST,
        EXIT_APPLICATION
    }

    public record RuntimeSnapshot(
            boolean restSanctuaryActive,
            boolean visorTouchShieldLocked,
            boolean companionDialogOpen,
            boolean parentDrawerOpen,
            boolean diegeticMenuOpen,
            boolean remotePlayActive,
            boolean cinemaPlaying,
            boolean vrModeActive
    ) {
    }

    public record ToastRenderSpec(
            boolean visible,
            boolean stereoDualEyeHud,
            float stereoDisparityDeg,
            String surfaceHex,
            String borderHex,
            String emeraldDotHex,
            String textHex,
            String message
    ) {
    }

    public record NavigationDecision(
            NavigationAction action,
            boolean exitArmed,
            boolean triggerConfirmHaptic,
            ToastRenderSpec toastSpec
    ) {
    }

    private long lastHandledElapsedMs = -1_000L;
    private boolean exitArmed = false;
    private long exitArmedAtElapsedMs = -10_000L;

    public synchronized void resetExitArm() {
        this.exitArmed = false;
        this.exitArmedAtElapsedMs = -10_000L;
    }

    public static boolean isQualifyingInwardEdgeSwipe(
            float startX,
            float startY,
            float endX,
            float endY,
            int viewportWidthPx,
            float density
    ) {
        if (viewportWidthPx <= 0 || density <= 0.0f) {
            return false;
        }
        float gutterPx = MAX_EDGE_GUTTER_DP * density;
        float minCommitPx = MIN_EDGE_COMMIT_DP * density;
        boolean fromLeft = startX >= 0.0f && startX <= gutterPx;
        boolean fromRight = startX <= viewportWidthPx && startX >= (viewportWidthPx - gutterPx);
        if (!fromLeft && !fromRight) {
            return false;
        }
        float inwardDx = fromLeft ? (endX - startX) : (startX - endX);
        float absDy = Math.abs(endY - startY);
        if (inwardDx < minCommitPx) {
            return false;
        }
        return inwardDx > (MIN_HORIZONTAL_DOMINANCE_RATIO * Math.max(1.0f, absDy));
    }

    public synchronized NavigationDecision dispatchBack(
            BackSource source,
            RuntimeSnapshot state,
            long nowElapsedMs,
            boolean darkTheme
    ) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(state, "state");

        // 0. When inside headset with VisorTouchShield locked, raw screen edge brushes are blocked
        //    WITHOUT consuming the 180ms dedup slot so an immediate BT/hardware back is never dropped.
        if (!state.restSanctuaryActive() && state.visorTouchShieldLocked() && source == BackSource.EDGE_SWIPE_FALLBACK) {
            return new NavigationDecision(
                    NavigationAction.BLOCKED_VISOR_TOUCH_SHIELD_LOCKED, false, false, hiddenToast(darkTheme));
        }

        if ((nowElapsedMs - this.lastHandledElapsedMs) < BACK_DEDUP_WINDOW_MS) {
            return new NavigationDecision(NavigationAction.IGNORED_DEDUP, this.exitArmed, false, hiddenToast(darkTheme));
        }
        this.lastHandledElapsedMs = nowElapsedMs;

        // 1. ADR-007 non-skippable 20-20-20 RestSanctuaryOverlay cannot be bypassed via swipe-back.
        if (state.restSanctuaryActive()) {
            resetExitArm();
            return new NavigationDecision(
                    NavigationAction.BLOCKED_REST_SANCTUARY_MANDATORY, false, false, hiddenToast(darkTheme));
        }

        // 3. Pop-by-one hierarchy: transient dialogs/drawers -> diegetic menu -> active streams/worlds.
        if (state.companionDialogOpen()) {
            resetExitArm();
            return new NavigationDecision(NavigationAction.DISMISS_COMPANION_DIALOG, false, false, hiddenToast(darkTheme));
        }
        if (state.parentDrawerOpen()) {
            resetExitArm();
            return new NavigationDecision(NavigationAction.CLOSE_PARENT_DRAWER, false, false, hiddenToast(darkTheme));
        }
        if (state.diegeticMenuOpen()) {
            resetExitArm();
            return new NavigationDecision(NavigationAction.CLOSE_DIEGETIC_VR_MENU, false, false, hiddenToast(darkTheme));
        }
        if (state.remotePlayActive()) {
            resetExitArm();
            return new NavigationDecision(NavigationAction.STOP_REMOTE_PLAY_TO_HUB, false, false, hiddenToast(darkTheme));
        }
        if (state.cinemaPlaying()) {
            resetExitArm();
            return new NavigationDecision(NavigationAction.STOP_CINEMA_PLAYBACK_TO_LIBRARY, false, false, hiddenToast(darkTheme));
        }
        if (state.vrModeActive()) {
            resetExitArm();
            return new NavigationDecision(NavigationAction.EXIT_VR_WORLD_TO_MAIN_MENU, false, false, hiddenToast(darkTheme));
        }

        // 4. Root Main Menu (KidHubOverlay): double-swipe within 2,200 ms exits; 1st swipe floats Caliber toast.
        if (this.exitArmed && (nowElapsedMs - this.exitArmedAtElapsedMs) <= EXIT_CONFIRM_WINDOW_MS) {
            resetExitArm();
            return new NavigationDecision(NavigationAction.EXIT_APPLICATION, false, false, hiddenToast(darkTheme));
        }

        this.exitArmed = true;
        this.exitArmedAtElapsedMs = nowElapsedMs;
        ToastRenderSpec toast = buildFloatingToastSpec(true, false, darkTheme);
        return new NavigationDecision(NavigationAction.SHOW_FLOATING_EXIT_TOAST, true, true, toast);
    }

    public static ToastRenderSpec buildFloatingToastSpec(boolean visible, boolean stereoMode, boolean darkTheme) {
        String surface = darkTheme ? "#162033" : "#FFFFFF";
        String border = "#64748B";
        String dot = darkTheme ? "#4ADE32" : "#3C8527";
        String text = darkTheme ? "#F8FAFC" : "#0F172A";
        float disparity = stereoMode ? 0.75f : 0.0f;
        return new ToastRenderSpec(
                visible,
                stereoMode,
                disparity,
                surface,
                border,
                dot,
                text,
                visible ? EXIT_TOAST_MESSAGE : ""
        );
    }

    private static ToastRenderSpec hiddenToast(boolean darkTheme) {
        return buildFloatingToastSpec(false, false, darkTheme);
    }
}
