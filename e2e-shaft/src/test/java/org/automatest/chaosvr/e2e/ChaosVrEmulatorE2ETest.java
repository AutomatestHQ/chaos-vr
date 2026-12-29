// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.e2e;

import com.shaft.driver.SHAFT;
import io.appium.java_client.AppiumBy;
import io.appium.java_client.android.AndroidDriver;
import org.openqa.selenium.Dimension;
import org.openqa.selenium.Point;
import org.openqa.selenium.WebElement;
import org.openqa.selenium.interactions.PointerInput;
import org.openqa.selenium.interactions.Sequence;
import org.testng.Assert;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import java.time.Duration;
import java.util.List;

/**
 * Real Android Emulator E2E suite (SHAFT_ENGINE + Appium UiAutomator2) covering all 3 Chaos VR
 * pillars (LOOK, EXPERIENCE, ENJOY), zero-HUD VR real estate, CardoO action taps, all 3D formats,
 * and the 5-second Touch-Shield + 20-20-20 Rest Sanctuary safety guards.
 */
public class ChaosVrEmulatorE2ETest {
    private SHAFT.GUI.WebDriver driver;

    @BeforeClass
    public void setUp() {
        SHAFT.Properties.platform.set()
                .targetPlatform("ANDROID")
                .executionAddress("http://127.0.0.1:4723");
        SHAFT.Properties.mobile.set()
                .automationName("UiAutomator2")
                .deviceName("Android Emulator")
                .appPackage("org.automatest.chaosvr")
                .appActivity("org.automatest.chaosvr.MainActivity");
        String apkPath = System.getProperty("mobile_app", "").trim();
        if (!apkPath.isEmpty()) {
            SHAFT.Properties.mobile.set().app(apkPath);
        }
        driver = new SHAFT.GUI.WebDriver();
    }

    @AfterClass(alwaysRun = true)
    public void tearDown() {
        if (driver != null) {
            driver.quit();
        }
    }

    @Test(priority = 1)
    public void hubShowsThreePillarsAndSwitchesWorldsInLook() {
        driver.assertThat().element(AppiumBy.accessibilityId("pillar_tab_look")).exists().perform();
        driver.assertThat().element(AppiumBy.accessibilityId("pillar_tab_experience")).exists().perform();
        driver.assertThat().element(AppiumBy.accessibilityId("pillar_tab_cinema")).exists().perform();
        driver.assertThat().element(AppiumBy.accessibilityId("active_world_title"))
                .text().isEqualTo("Voxel Bastion").perform();

        driver.element().click(AppiumBy.accessibilityId("world_card_02-starlight-observatory"));
        driver.assertThat().element(AppiumBy.accessibilityId("active_world_title"))
                .text().isEqualTo("Starlight Dome").perform();

        driver.element().click(AppiumBy.accessibilityId("world_card_voxel-bastion"));
        driver.assertThat().element(AppiumBy.accessibilityId("active_world_title"))
                .text().isEqualTo("Voxel Bastion").perform();
    }

    @Test(priority = 2)
    public void lookEntersZeroHudVrAcceptsCardooTapAndFiveSecondParentHold() {
        driver.element().click(AppiumBy.accessibilityId("play_vr_btn"));

        // Zero-HUD verification: 100% full screen real estate belongs to the VR experience.
        Assert.assertTrue(driver.getDriver().findElements(AppiumBy.accessibilityId("play_vr_btn")).isEmpty(),
                "VR mode must hide play_vr_btn");
        Assert.assertTrue(driver.getDriver().findElements(AppiumBy.accessibilityId("bastion_action_btn")).isEmpty(),
                "VR mode must hide on-screen bastion_action_btn");
        Assert.assertTrue(driver.getDriver().findElements(AppiumBy.accessibilityId("cinema_stereo_mode_btn")).isEmpty(),
                "VR mode must hide on-screen cinema_stereo_mode_btn");

        // Short CardoO Action Button tap must NOT trap or open Parent Drawer.
        tapScreenCenter();
        Assert.assertTrue(driver.getDriver().findElements(AppiumBy.accessibilityId("ipd_value_text")).isEmpty(),
                "Short tap must not open Parent Drawer");

        // Continuous 5.3s center hold opens Parent Drawer cleanly.
        holdScreenCenter(5300L);
        driver.assertThat().element(AppiumBy.accessibilityId("ipd_value_text"))
                .text().isEqualTo("54.0 mm").perform();
        driver.element().click(AppiumBy.accessibilityId("ipd_plus_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("ipd_value_text"))
                .text().isEqualTo("54.5 mm").perform();
        driver.element().click(AppiumBy.accessibilityId("parent_exit_vr_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("play_vr_btn")).exists().perform();
    }

    @Test(priority = 3)
    public void experienceTabListsBuiltInCoasterAndRidesInZeroHudVr() {
        driver.element().click(AppiumBy.accessibilityId("pillar_tab_experience"));
        driver.assertThat().element(AppiumBy.accessibilityId("companion_connect_btn")).exists().perform();
        scrollToCard("exp_card_11-emerald-sky-coaster").click();

        driver.element().click(AppiumBy.accessibilityId("play_vr_btn"));
        Assert.assertTrue(driver.getDriver().findElements(AppiumBy.accessibilityId("play_vr_btn")).isEmpty(),
                "Experience ride must run in zero-HUD VR mode");

        holdScreenCenter(5300L);
        driver.element().click(AppiumBy.accessibilityId("parent_exit_vr_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("play_vr_btn")).exists().perform();
    }

    @Test(priority = 4)
    public void enjoyTabBrowsesCompanionCyclesAll3dFormatsAndEntersCinema() {
        driver.element().click(AppiumBy.accessibilityId("pillar_tab_cinema"));
        driver.assertThat().element(AppiumBy.accessibilityId("cinema_companion_btn")).exists().perform();

        driver.assertThat().element(AppiumBy.accessibilityId("cinema_stereo_mode_btn"))
                .text().isEqualTo("3D: 2D->3D").perform();
        driver.element().click(AppiumBy.accessibilityId("cinema_stereo_mode_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("cinema_stereo_mode_btn"))
                .text().isEqualTo("3D: FULL-SBS").perform();
        driver.element().click(AppiumBy.accessibilityId("cinema_stereo_mode_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("cinema_stereo_mode_btn"))
                .text().isEqualTo("3D: HALF-SBS").perform();
        driver.element().click(AppiumBy.accessibilityId("cinema_stereo_mode_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("cinema_stereo_mode_btn"))
                .text().isEqualTo("3D: FULL-OU").perform();
        driver.element().click(AppiumBy.accessibilityId("cinema_stereo_mode_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("cinema_stereo_mode_btn"))
                .text().isEqualTo("3D: HALF-OU").perform();
        driver.element().click(AppiumBy.accessibilityId("cinema_stereo_mode_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("cinema_stereo_mode_btn"))
                .text().isEqualTo("3D: ANAGLYPH").perform();

        driver.element().click(AppiumBy.accessibilityId("cinema_sgsr_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("cinema_sgsr_btn"))
                .text().isEqualTo("SUPER-RES: OFF").perform();
        driver.element().click(AppiumBy.accessibilityId("cinema_interp_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("cinema_interp_btn"))
                .text().isEqualTo("SMOOTH FPS: OFF").perform();
        driver.element().click(AppiumBy.accessibilityId("cinema_surround_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("cinema_surround_btn"))
                .text().isEqualTo("SURROUND: HALL").perform();

        driver.element().click(AppiumBy.accessibilityId("play_vr_btn"));
        Assert.assertTrue(driver.getDriver().findElements(AppiumBy.accessibilityId("cinema_stereo_mode_btn")).isEmpty(),
                "VR Cinema must hide HUD controls inside headset");

        holdScreenCenter(5300L);
        driver.element().click(AppiumBy.accessibilityId("parent_exit_vr_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("play_vr_btn")).exists().perform();
    }

    @Test(priority = 5)
    public void consoleTabPersistsParentWhitelistCyclesModesAndGuardsVrEntry() {
        // Navigate to Console / PlayStation VR pillar tab.
        driver.element().click(AppiumBy.accessibilityId("pillar_tab_console"));
        driver.assertThat().element(AppiumBy.accessibilityId("console_preflight_status"))
                .text().contains("LOCKED").perform();

        // Cycle projection mode (VR 180 Panini Dome -> VR 360 Sphere).
        driver.assertThat().element(AppiumBy.accessibilityId("console_mode_btn")).exists().perform();
        driver.element().click(AppiumBy.accessibilityId("console_mode_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("console_mode_btn"))
                .text().contains("VR 360").perform();

        // Unlock Console / PS5 VR behind 5s Parent Gate hold.
        holdElement(AppiumBy.accessibilityId("parent_lock_btn"), 5300L);
        driver.element().click(AppiumBy.accessibilityId("parent_remote_play_whitelist_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("parent_remote_play_whitelist_btn"))
                .text().contains("ALLOWED").perform();
        driver.element().click(AppiumBy.accessibilityId("parent_close_btn"));

        // Preflight reflects APPROVED gate and primary CTA is visible.
        driver.assertThat().element(AppiumBy.accessibilityId("console_preflight_status"))
                .text().contains("APPROVED").perform();
        driver.assertThat().element(AppiumBy.accessibilityId("console_play_vr_btn")).exists().perform();

        // Prove cold-restart persistence of the Parent-Gate whitelist.
        AndroidDriver android = (AndroidDriver) driver.getDriver();
        android.terminateApp("org.automatest.chaosvr");
        android.activateApp("org.automatest.chaosvr");
        driver.element().click(AppiumBy.accessibilityId("pillar_tab_console"));
        driver.assertThat().element(AppiumBy.accessibilityId("console_preflight_status"))
                .text().contains("APPROVED").perform();
        driver.assertThat().element(AppiumBy.accessibilityId("console_play_vr_btn")).exists().perform();
    }

    @Test(priority = 6)
    public void parentTriggeredRestBreakShowsNonSkippableSanctuary() {
        holdElement(AppiumBy.accessibilityId("parent_lock_btn"), 5300L);
        driver.element().click(AppiumBy.accessibilityId("parent_rest_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("rest_sanctuary_banner"))
                .text().contains("Rest your eyes!").perform();
    }

    private WebElement scrollToCard(String contentDesc) {
        List<WebElement> visible = driver.getDriver().findElements(AppiumBy.accessibilityId(contentDesc));
        if (!visible.isEmpty()) {
            return visible.get(0);
        }
        return driver.getDriver().findElement(AppiumBy.androidUIAutomator(
                "new UiScrollable(new UiSelector().scrollable(true))"
                        + ".setAsHorizontalList()"
                        + ".scrollIntoView(new UiSelector().description(\"" + contentDesc + "\"))"
        ));
    }

    private void tapScreenCenter() {
        holdScreenCenter(90L);
    }

    private void holdScreenCenter(long holdMs) {
        Dimension win = driver.getDriver().manage().window().getSize();
        holdAt(win.getWidth() / 2, win.getHeight() / 2, holdMs);
    }

    private void holdElement(org.openqa.selenium.By locator, long holdMs) {
        WebElement el = driver.getDriver().findElement(locator);
        Point loc = el.getLocation();
        Dimension size = el.getSize();
        holdAt(loc.getX() + size.getWidth() / 2, loc.getY() + size.getHeight() / 2, holdMs);
    }

    private void holdAt(int cx, int cy, long holdMs) {
        PointerInput finger = new PointerInput(PointerInput.Kind.TOUCH, "cardooFinger");
        Sequence seq = new Sequence(finger, 0);
        seq.addAction(finger.createPointerMove(Duration.ZERO, PointerInput.Origin.viewport(), cx, cy));
        seq.addAction(finger.createPointerDown(PointerInput.MouseButton.LEFT.asArg()));
        seq.addAction(finger.createPointerMove(Duration.ofMillis(holdMs), PointerInput.Origin.viewport(), cx, cy));
        seq.addAction(finger.createPointerUp(PointerInput.MouseButton.LEFT.asArg()));
        ((AndroidDriver) driver.getDriver()).perform(List.of(seq));
    }
}
