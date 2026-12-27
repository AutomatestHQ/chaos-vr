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
 * Real Android Emulator E2E test suite powered by SHAFT_ENGINE + Appium UiAutomator2.
 * Covers the core kid UX flows and directly guards against the v1.0.0 Touch-Shield lockout bug.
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
    public void hubOpensImmediatelyAndSwitchesWorlds() {
        driver.assertThat().element(AppiumBy.accessibilityId("active_world_title"))
                .text().isEqualTo("Voxel Bastion").perform();

        driver.element().click(AppiumBy.accessibilityId("world_card_02-starlight-observatory"));
        driver.assertThat().element(AppiumBy.accessibilityId("active_world_title"))
                .text().isEqualTo("Starlight Dome").perform();

        driver.element().click(AppiumBy.accessibilityId("world_card_03-coral-reef-sanctuary"));
        driver.assertThat().element(AppiumBy.accessibilityId("active_world_title"))
                .text().isEqualTo("Coral Lagoon").perform();

        driver.element().click(AppiumBy.accessibilityId("world_card_voxel-bastion"));
        driver.assertThat().element(AppiumBy.accessibilityId("active_world_title"))
                .text().isEqualTo("Voxel Bastion").perform();
    }

    @Test(priority = 2)
    public void playInVrEntersStereoHudAndExecutesBastionActions() {
        // assert-justified: live 3D orbiting Shadow Sprite may intersect gaze reticle and dissolve (+1 Sprite/Shard) instead of placing a Wall/Beacon
        driver.element().click(AppiumBy.accessibilityId("play_vr_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("bastion_stats_text"))
                .text().contains("Walls: 0").perform();

        driver.element().click(AppiumBy.accessibilityId("bastion_action_btn"));
        String afterFirst = driver.getDriver().findElement(AppiumBy.accessibilityId("bastion_stats_text")).getText();
        Assert.assertEquals(
                parseActionTotal(afterFirst),
                1,
                "Expected exactly 1 action (Wall placed or Shadow Sprite dissolved), got: " + afterFirst
        );

        driver.element().click(AppiumBy.accessibilityId("hotbar_beacon"));
        driver.element().click(AppiumBy.accessibilityId("bastion_action_btn"));
        String afterSecond = driver.getDriver().findElement(AppiumBy.accessibilityId("bastion_stats_text")).getText();
        Assert.assertEquals(
                parseActionTotal(afterSecond),
                2,
                "Expected exactly 2 total actions after second tap, got: " + afterSecond
        );
    }

    private int parseActionTotal(String statsText) {
        return parseCounter(statsText, "Walls:")
                + parseCounter(statsText, "Beacons:")
                + parseCounter(statsText, "Sprites:");
    }

    private int parseCounter(String statsText, String key) {
        int idx = statsText.indexOf(key);
        if (idx < 0) return 0;
        String rest = statsText.substring(idx + key.length()).trim();
        int end = 0;
        while (end < rest.length() && Character.isDigit(rest.charAt(end))) end++;
        return end == 0 ? 0 : Integer.parseInt(rest.substring(0, end));
    }

    @Test(priority = 3)
    public void parentLockShortTapNeverTrapsAndFiveSecondHoldOpensDrawer() {
        // Short tap must NOT trap the user or unlock Parents prematurely.
        driver.element().click(AppiumBy.accessibilityId("vr_parent_unlock_btn"));
        Assert.assertTrue(
                driver.getDriver().findElements(AppiumBy.accessibilityId("ipd_value_text")).isEmpty(),
                "Short tap must not open Parent Drawer"
        );

        // Continuous 5.3s hold must auto-unlock and open ParentDrawerView.
        holdElement(AppiumBy.accessibilityId("vr_parent_unlock_btn"), 5300L);
        driver.assertThat().element(AppiumBy.accessibilityId("ipd_value_text"))
                .text().isEqualTo("54.0 mm").perform();

        driver.element().click(AppiumBy.accessibilityId("ipd_plus_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("ipd_value_text"))
                .text().isEqualTo("54.5 mm").perform();

        driver.element().click(AppiumBy.accessibilityId("parent_exit_vr_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("play_vr_btn")).exists().perform();
    }

    @Test(priority = 4)
    public void parentTriggeredRestBreakShowsNonSkippableSanctuary() {
        holdElement(AppiumBy.accessibilityId("parent_lock_btn"), 5300L);
        driver.element().click(AppiumBy.accessibilityId("parent_rest_btn"));
        driver.assertThat().element(AppiumBy.accessibilityId("rest_sanctuary_banner"))
                .text().contains("Rest your eyes!").perform();
    }

    private void holdElement(org.openqa.selenium.By locator, long holdMs) {
        WebElement el = driver.getDriver().findElement(locator);
        Point loc = el.getLocation();
        Dimension size = el.getSize();
        int cx = loc.getX() + size.getWidth() / 2;
        int cy = loc.getY() + size.getHeight() / 2;
        PointerInput finger = new PointerInput(PointerInput.Kind.TOUCH, "parentFinger");
        Sequence seq = new Sequence(finger, 0);
        seq.addAction(finger.createPointerMove(Duration.ZERO, PointerInput.Origin.viewport(), cx, cy));
        seq.addAction(finger.createPointerDown(PointerInput.MouseButton.LEFT.asArg()));
        seq.addAction(finger.createPointerMove(Duration.ofMillis(holdMs), PointerInput.Origin.viewport(), cx, cy));
        seq.addAction(finger.createPointerUp(PointerInput.MouseButton.LEFT.asArg()));
        ((AndroidDriver) driver.getDriver()).perform(List.of(seq));
    }
}
