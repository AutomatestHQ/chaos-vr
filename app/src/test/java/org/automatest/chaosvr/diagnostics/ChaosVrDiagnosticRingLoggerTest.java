// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.diagnostics;

import org.automatest.chaosvr.diagnostics.ChaosVrDiagnosticRingLogger.LogEvent;
import org.automatest.chaosvr.diagnostics.ChaosVrDiagnosticRingLogger.Severity;
import org.automatest.chaosvr.diagnostics.ChaosVrDiagnosticRingLogger.Subsystem;
import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.List;

/**
 * JUnit 4 + standalone JDK 17 unit test suite for {@link ChaosVrDiagnosticRingLogger}.
 */
public final class ChaosVrDiagnosticRingLoggerTest {

    private static void assertTrue(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError(msg);
        }
    }

    @Test
    public void verifiesZeroPiiScrubbingStormSamplingPermsJsonEscapingAndCrashLedger() throws Exception {
        runAllAssertions();
    }

    public static void main(String[] args) throws Exception {
        runAllAssertions();
        System.out.println("PASS: ChaosVrDiagnosticRingLoggerTest (20/20 assertions)");
    }

    private static void runAllAssertions() throws Exception {
        // 1. Zero-PII redaction: tokens, pins, quoted secrets, Auth/Cookie headers, IPv4, IPv6 (fe80::1, ::ffff:), paths, emails.
        String raw = "Bearer tok_secret Authorization: Basic dXNlcjpwYXNz "
                + "chaosvr://pair?host=10.0.0.8&port=8765&pin=deadbeef00112233&token=xyz&apikey=my_api_key "
                + "token=\"my spaced secret\" fe80::1:2:3%wlan0 ::ffff:192.0.2.1 2001:db8::1:2:3 "
                + "/storage/emulated/0/DCIM/v.mp4 /data/data/org.pkg/f /sdcard/x.mkv /Users/alice/a user@test.org\n"
                + "Cookie: sid=abc; sessionid=real_cookie_secret";
        String clean = ChaosVrDiagnosticRingLogger.scrubZeroPii(raw);
        assertTrue(!clean.contains("tok_secret") && !clean.contains("xyz") && !clean.contains("deadbeef00112233") && !clean.contains("my_api_key"),
                "token/pin/apikey leaked: " + clean);
        assertTrue(!clean.contains("dXNlcjpwYXNz") && !clean.contains("sid=abc") && !clean.contains("real_cookie_secret") && !clean.contains("spaced secret"),
                "auth/cookie/quoted secret leaked: " + clean);
        assertTrue(!clean.contains("fe80::1") && !clean.contains("wlan0") && !clean.contains("192.0.2.1") && !clean.contains("2001:db8") && !clean.contains(":2:3"),
                "IPv6 scrub defect: " + clean);
        assertTrue(!clean.contains("10.0.0.8") && !clean.contains("/storage/emulated/0")
                && !clean.contains("/data/data/") && !clean.contains("/sdcard/") && !clean.contains("/Users/alice")
                && !clean.contains("user@test.org"),
                "endpoint/path/email leaked: " + clean);
        assertTrue("".equals(ChaosVrDiagnosticRingLogger.scrubZeroPii(null)), "null scrub must return empty");

        // 2. RFC 8259 JSON control-character escaping.
        String escaped = ChaosVrDiagnosticRingLogger.escapeJson("a\"b\\c\td\u0007e");
        assertTrue(escaped.contains("\\\"") && escaped.contains("\\\\") && escaped.contains("\\t") && escaped.contains("\\u0007"),
                "JSON control escaping failed: " + escaped);

        // 3. 90 Hz error storm sampling (250 identical GL errors -> only 3 disk writes: 1, 10, 100) + 0600 perms.
        Path tmpDir = Files.createTempDirectory("cvr-diag-test");
        ChaosVrDiagnosticRingLogger logger = new ChaosVrDiagnosticRingLogger(tmpDir);
        for (int i = 0; i < 250; i++) {
            logger.offerNonBlocking(new LogEvent(
                    1_700_000_000_000L + i * 11L,
                    i * 11_000_000L,
                    Severity.ERROR,
                    Subsystem.GL_STEREO,
                    "GL_INVALID_OPERATION",
                    "shader failed\t\u0001 at 192.168.1.9?token=sec",
                    "RuntimeException",
                    List.of("ChaosVrGlRenderer.kt:214", "StereoWorldScene.kt:88")
            ));
        }
        int written = logger.flushPendingToDisk();
        assertTrue(written == 3, "expected 3 power-of-10 records (1, 10, 100), got " + written);
        assertTrue(logger.droppedEventsCount() == 0L, "dropped count must be 0 under capacity");
        Path ring0 = tmpDir.resolve("ring-0.jsonl");
        String perms = PosixFilePermissions.toString(Files.getPosixFilePermissions(ring0));
        assertTrue("rw-------".equals(perms), "ring-0.jsonl must have 0600 perms, got " + perms);
        String disk = new String(Files.readAllBytes(ring0), StandardCharsets.UTF_8);
        assertTrue(!disk.contains("192.168.1.9") && !disk.contains("sec") && disk.contains("\\t\\u0001"),
                "disk JSONL leaked PII or unescaped control chars");

        // 4. Queue overflow tracks droppedEvents accurately.
        for (int i = 0; i < ChaosVrDiagnosticRingLogger.QUEUE_CAPACITY + 5; i++) {
            logger.offerNonBlocking(new LogEvent(i, i, Severity.DEBUG, Subsystem.NAV, "BURST", "m", "None", List.of()));
        }
        assertTrue(logger.droppedEventsCount() == 5L, "expected 5 dropped events, got " + logger.droppedEventsCount());
        logger.flushPendingToDisk();

        // 5. Crash ledger rolling preservation + ring-1 chronological readback.
        Files.write(tmpDir.resolve("ring-1.jsonl"), "{\"sev\":\"INFO\",\"msg\":\"older-ring\"}\n".getBytes(StandardCharsets.UTF_8));
        for (int i = 0; i < 40; i++) {
            logger.appendCrashLedgerRecord(new LogEvent(
                    1_700_000_010_000L + i,
                    99_000_000L + i,
                    Severity.FATAL,
                    Subsystem.CODEC,
                    "ERROR_RECLAIMED",
                    "codec died at /data/user/0/org.automatest.chaosvr/cache " + "x".repeat(900),
                    "IllegalStateException",
                    List.of("CinemaMoviePlayer.kt:412")
            ));
        }
        Path ledger = tmpDir.resolve("crash-ledger.jsonl");
        assertTrue(Files.size(ledger) <= ChaosVrDiagnosticRingLogger.MAX_CRASH_LEDGER_BYTES + 2048,
                "crash ledger must stay bounded");
        String bundle = logger.readRecentScrubbedBundle(100);
        assertTrue(bundle.contains("older-ring") && bundle.contains("ERROR_RECLAIMED") && !bundle.contains("/data/user/0"),
                "bundle must contain ring-1 + scrubbed crash ledger");

        // 6. ProcessStateSummary <= 128 bytes, SIGKILL=9 OOM folding & crash-loop shader self-heal.
        byte[] summary = ChaosVrDiagnosticRingLogger.encodeProcessStateSummary("cinema", "obsidian-theater", "full_sbs", "hevc_mediacodec");
        assertTrue(summary.length > 0 && summary.length <= 128, "summary exceeded 128B");
        assertTrue(ChaosVrDiagnosticRingLogger.shouldSelfHealShaderCaches(2, 8_000L), "2 crashes in 8s must trigger self-heal");
        assertTrue(!ChaosVrDiagnosticRingLogger.shouldSelfHealShaderCaches(2, 45_000L), "post-15s crash must not purge caches");
        assertTrue("OOM_OR_LMK_SIGKILL".equals(ChaosVrDiagnosticRingLogger.classifyExitReason(5, 9)),
                "SIGKILL=9 must fold into OOM_OR_LMK_SIGKILL");
        assertTrue("LOW_MEMORY_OOM".equals(ChaosVrDiagnosticRingLogger.classifyExitReason(3, 0)),
                "reason 3 must classify LOW_MEMORY_OOM");
        assertTrue("APP_CRASH".equals(ChaosVrDiagnosticRingLogger.classifyExitReason(4, 0)),
                "reason 4 must classify APP_CRASH");
        assertTrue("ANR".equals(ChaosVrDiagnosticRingLogger.classifyExitReason(6, 0)),
                "reason 6 must classify ANR");
    }
}
