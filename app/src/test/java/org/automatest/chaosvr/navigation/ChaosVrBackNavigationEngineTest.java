// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.navigation;

import org.automatest.chaosvr.navigation.ChaosVrBackNavigationEngine.BackSource;
import org.automatest.chaosvr.navigation.ChaosVrBackNavigationEngine.NavigationAction;
import org.automatest.chaosvr.navigation.ChaosVrBackNavigationEngine.NavigationDecision;
import org.automatest.chaosvr.navigation.ChaosVrBackNavigationEngine.RuntimeSnapshot;
import org.automatest.chaosvr.navigation.ChaosVrBackNavigationEngine.ToastRenderSpec;
import org.junit.Test;

/**
 * JUnit 4 + standalone JDK 17 unit test suite for {@link ChaosVrBackNavigationEngine}.
 */
public final class ChaosVrBackNavigationEngineTest {

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    @Test
    public void verifiesEdgeSwipePopHierarchyAndDoubleSwipeExit() {
        runAllAssertions();
    }

    public static void main(String[] args) {
        runAllAssertions();
        System.out.println("PASS: ChaosVrBackNavigationEngineTest (22/22 assertions)");
    }

    private static void runAllAssertions() {
        ChaosVrBackNavigationEngine eng = new ChaosVrBackNavigationEngine();

        // 1. Edge-swipe geometry arbitrator (<= 28dp gutter, >= 32dp inward travel, |dx| > 1.8 * |dy|).
        assertTrue(ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(20f, 500f, 180f, 515f, 2400, 3.0f),
                "left edge inward swipe must qualify");
        assertTrue(ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(2370f, 500f, 2190f, 520f, 2400, 3.0f),
                "right edge inward swipe must qualify");
        assertTrue(!ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(2370f, 500f, 2395f, 505f, 2400, 3.0f),
                "right edge outward swipe must not qualify");
        assertTrue(!ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(2370f, 200f, 2240f, 450f, 2400, 3.0f),
                "right edge vertical diagonal must not qualify");
        assertTrue(!ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(400f, 500f, 700f, 505f, 2400, 3.0f),
                "mid-screen pan must not trigger back");
        assertTrue(!ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(20f, 200f, 160f, 450f, 2400, 3.0f),
                "diagonal vertical scroll must not trigger back");
        assertTrue(!ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(20f, 500f, 50f, 500f, 2400, 3.0f),
                "short swipe under 32dp must not qualify");
        assertTrue(!ChaosVrBackNavigationEngine.isQualifyingInwardEdgeSwipe(20f, 500f, 180f, 500f, 0, 3.0f),
                "invalid viewport must not qualify");

        // 2. ADR-007 RestSanctuaryOverlay cannot be bypassed via callback OR edge swipe.
        NavigationDecision rest = eng.dispatchBack(
                BackSource.ON_BACK_INVOKED_CALLBACK,
                new RuntimeSnapshot(true, false, false, false, false, false, true, true),
                1_000L, true);
        assertTrue(rest.action() == NavigationAction.BLOCKED_REST_SANCTUARY_MANDATORY, "RestSanctuary must block callback");

        NavigationDecision restEdge = eng.dispatchBack(
                BackSource.EDGE_SWIPE_FALLBACK,
                new RuntimeSnapshot(true, false, false, false, false, false, true, true),
                1_200L, true);
        assertTrue(restEdge.action() == NavigationAction.BLOCKED_REST_SANCTUARY_MANDATORY, "RestSanctuary must block edge swipe");

        // 3. Locked VisorTouchShield blocks raw screen edge brushes but permits BT/hardware back.
        NavigationDecision shield = eng.dispatchBack(
                BackSource.EDGE_SWIPE_FALLBACK,
                new RuntimeSnapshot(false, true, false, false, false, false, true, true),
                1_400L, true);
        assertTrue(shield.action() == NavigationAction.BLOCKED_VISOR_TOUCH_SHIELD_LOCKED, "shield must block edge brush");

        // 4. Full 7-rung pop-by-one hierarchy (including BT back while VisorTouchShield is locked).
        NavigationDecision popDialog = eng.dispatchBack(
                BackSource.HARDWARE_OR_BT_KEY_BACK,
                new RuntimeSnapshot(false, true, true, true, true, true, true, true),
                1_600L, true);
        assertTrue(popDialog.action() == NavigationAction.DISMISS_COMPANION_DIALOG, "must dismiss dialog first");

        NavigationDecision popDrawer = eng.dispatchBack(
                BackSource.ON_BACK_INVOKED_CALLBACK,
                new RuntimeSnapshot(false, false, false, true, true, true, true, true),
                1_800L, true);
        assertTrue(popDrawer.action() == NavigationAction.CLOSE_PARENT_DRAWER, "must close parent drawer next");

        NavigationDecision popDeck = eng.dispatchBack(
                BackSource.ON_BACK_INVOKED_CALLBACK,
                new RuntimeSnapshot(false, false, false, false, true, true, true, true),
                2_000L, true);
        assertTrue(popDeck.action() == NavigationAction.CLOSE_DIEGETIC_VR_MENU, "must close diegetic deck next");

        NavigationDecision popRemote = eng.dispatchBack(
                BackSource.ON_BACK_INVOKED_CALLBACK,
                new RuntimeSnapshot(false, false, false, false, false, true, true, true),
                2_200L, true);
        assertTrue(popRemote.action() == NavigationAction.STOP_REMOTE_PLAY_TO_HUB, "must stop remote play next");

        NavigationDecision popCinema = eng.dispatchBack(
                BackSource.HARDWARE_OR_BT_KEY_BACK,
                new RuntimeSnapshot(false, true, false, false, false, false, true, true),
                2_400L, true);
        assertTrue(popCinema.action() == NavigationAction.STOP_CINEMA_PLAYBACK_TO_LIBRARY, "BT back must stop cinema even when shield locked");

        // Dedup check within 180ms when both edge recognizer and OnBackInvokedCallback fire on same swipe.
        NavigationDecision dup = eng.dispatchBack(
                BackSource.EDGE_SWIPE_FALLBACK,
                new RuntimeSnapshot(false, false, false, false, false, false, false, true),
                2_520L, true);
        assertTrue(dup.action() == NavigationAction.IGNORED_DEDUP, "120ms duplicate event must be ignored");

        NavigationDecision popVr = eng.dispatchBack(
                BackSource.ON_BACK_INVOKED_CALLBACK,
                new RuntimeSnapshot(false, false, false, false, false, false, false, true),
                2_700L, true);
        assertTrue(popVr.action() == NavigationAction.EXIT_VR_WORLD_TO_MAIN_MENU, "must exit VR world to Main Menu");

        // 5. Main Menu 1st swipe -> floating Caliber v2.1 toast; expiry after 2,200ms -> re-arms; 2nd swipe -> exit.
        RuntimeSnapshot rootMenu = new RuntimeSnapshot(false, false, false, false, false, false, false, false);
        NavigationDecision toast1 = eng.dispatchBack(BackSource.ON_BACK_INVOKED_CALLBACK, rootMenu, 3_000L, true);
        assertTrue(toast1.action() == NavigationAction.SHOW_FLOATING_EXIT_TOAST
                && toast1.exitArmed()
                && toast1.triggerConfirmHaptic()
                && toast1.toastSpec().visible()
                && "#4ADE32".equals(toast1.toastSpec().emeraldDotHex()), "1st root swipe must show Caliber toast");

        NavigationDecision expired = eng.dispatchBack(BackSource.ON_BACK_INVOKED_CALLBACK, rootMenu, 5_500L, false);
        assertTrue(expired.action() == NavigationAction.SHOW_FLOATING_EXIT_TOAST
                && "#3C8527".equals(expired.toastSpec().emeraldDotHex()), "swipe after 2500ms must re-arm light toast");

        NavigationDecision exitApp = eng.dispatchBack(BackSource.ON_BACK_INVOKED_CALLBACK, rootMenu, 6_800L, false);
        assertTrue(exitApp.action() == NavigationAction.EXIT_APPLICATION && !exitApp.exitArmed(),
                "2nd swipe within 2200ms must exit cleanly");

        ToastRenderSpec stereoToast = ChaosVrBackNavigationEngine.buildFloatingToastSpec(true, true, true);
        assertTrue(stereoToast.stereoDualEyeHud() && stereoToast.stereoDisparityDeg() <= 1.5f,
                "stereo HUD toast disparity must remain <= 1.5 deg");
    }
}
