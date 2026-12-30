// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.diagnostics;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Pattern;

/**
 * Clean-room Wave CVX 90Hz-Safe Zero-PII Structured JSONL Ring Logger & Crash Forensics Engine.
 *
 * <p>Guarantees zero disk I/O on Android UI or OpenGL {@code GLThread} via non-blocking
 * {@link ArrayBlockingQueue#offer(Object)}, 16-hex SHA-256 top-5-frame exception deduplication,
 * powers-of-10 storm sampling ({@code 1, 10, 100, 1000}), strict Zero-PII scrubbing (tokens, pins,
 * query secrets, Authorization/Cookie headers, emails, IPv4, compressed/mapped IPv6, local paths),
 * {@code <= 128 B} {@code ActivityManager.setProcessStateSummary} encoding, POSIX {@code 0600}
 * file permissions, RFC 8259 JSON escaping, and {@code 3 x 256 KiB} rotated persistence.
 */
public final class ChaosVrDiagnosticRingLogger {

    public static final String LOG_SCHEMA = "chaosvr-diag-jsonl/v1";
    public static final int QUEUE_CAPACITY = 512;
    public static final int MAX_RING_FILES = 3;
    public static final int MAX_RING_FILE_BYTES = 262_144;
    public static final int MAX_CRASH_LEDGER_BYTES = 32_768;
    public static final int MAX_PROCESS_SUMMARY_BYTES = 128;
    public static final int MAX_TRACE_STREAM_BYTES = 65_536;
    public static final long CRASH_LOOP_WINDOW_MS = 15_000L;
    public static final int CRASH_LOOP_SELF_HEAL_THRESHOLD = 2;

    private static final Set<PosixFilePermission> DIR_PERMS_0700 = PosixFilePermissions.fromString("rwx------");
    private static final Set<PosixFilePermission> FILE_PERMS_0600 = PosixFilePermissions.fromString("rw-------");

    private static final Pattern QUERY_SECRET_RE = Pattern.compile(
            "(?i)([?&](?:token|access_token|auth_token|jwt|session|session_id|pin|key|apikey|api_key|client_secret|sig|auth|secret|pwd|password|cookie)=)[^&\\s\"']+");
    private static final Pattern QUOTED_SECRET_RE = Pattern.compile(
            "(?i)\\b(bearer|basic|token|access_token|auth_token|jwt|session|session_id|pin|apikey|api_key|client_secret|secret|password|authorization|cookie)([:=\\s]+)([\"'])[^\"']*\\3");
    private static final Pattern COOKIE_HEADER_RE = Pattern.compile(
            "(?i)\\b(cookie)(\\s*:\\s*)[^\\r\\n]+");
    private static final Pattern HEADER_AUTH_RE = Pattern.compile(
            "(?i)\\b(authorization)(\\s*:\\s*(?:bearer|basic)?\\s*)[^\\r\\n,;\"']+");
    private static final Pattern BEARER_RE = Pattern.compile(
            "(?i)\\b(bearer|basic|token|access_token|auth_token|jwt|session|session_id|pin|apikey|api_key|client_secret|secret|password)([:=\\s]+)[^\\s\"'&,;]+");
    private static final Pattern EMAIL_RE = Pattern.compile(
            "\\b[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}\\b");
    private static final Pattern IPV6_RE = Pattern.compile(
            "(?i)(?:::ffff:(?:\\d{1,3}\\.){3}\\d{1,3}|(?:[0-9a-f]{1,4}:){2,7}[0-9a-f]{1,4}|(?:[0-9a-f]{1,4}:){1,6}:(?:[0-9a-f]{1,4}(?::[0-9a-f]{1,4})*)?(?:%[A-Za-z0-9_.-]+)?|::[0-9a-f]{1,4}(?::[0-9a-f]{1,4})*(?:%[A-Za-z0-9_.-]+)?|(?<![0-9a-f:])::(?![0-9a-f:]))");
    private static final Pattern IPV4_RE = Pattern.compile(
            "\\b(?:\\d{1,3}\\.){3}\\d{1,3}(?::\\d{1,5})?\\b");
    private static final Pattern USER_PATH_RE = Pattern.compile(
            "(?:/storage/emulated/\\d+/[^\\s\"']+|/sdcard/[^\\s\"']+|/data/(?:user/\\d+|data)/[^\\s\"']+|/home/[A-Za-z0-9_.-]+/[^\\s\"']+|/Users/[A-Za-z0-9_.-]+/[^\\s\"']+|[A-Za-z]:\\\\Users\\\\[^\\s\"']+)");

    public enum Severity {
        DEBUG, INFO, WARN, ERROR, FATAL
    }

    public enum Subsystem {
        NAV, GL_STEREO, CODEC, TUNNEL, IMU, WORLD, SAFETY, UI
    }

    public record LogEvent(
            long timestampUtcMs,
            long elapsedNanos,
            Severity severity,
            Subsystem subsystem,
            String errorCode,
            String message,
            String exceptionClass,
            List<String> topFrames
    ) {
    }

    private static final class SampleState {
        long count;
        long firstSeenMs;
        long lastSeenMs;
    }

    private final Path diagnosticsDir;
    private final ArrayBlockingQueue<LogEvent> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
    private final Map<String, SampleState> fingerprintLru = new LinkedHashMap<>(128, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, SampleState> eldest) {
            return size() > 256;
        }
    };
    private final AtomicLong droppedEvents = new AtomicLong(0L);

    public ChaosVrDiagnosticRingLogger(Path diagnosticsDir) {
        this.diagnosticsDir = Objects.requireNonNull(diagnosticsDir, "diagnosticsDir");
    }

    /**
     * Lock-free/non-blocking hot-path producer safe to invoke from UI thread or 90/120 Hz GLThread.
     */
    public boolean offerNonBlocking(LogEvent event) {
        Objects.requireNonNull(event, "event");
        boolean accepted = queue.offer(event);
        if (!accepted) {
            droppedEvents.incrementAndGet();
        }
        return accepted;
    }

    public long droppedEventsCount() {
        return droppedEvents.get();
    }

    public static String scrubZeroPii(String raw) {
        if (raw == null || raw.isEmpty()) {
            return "";
        }
        String s = QUERY_SECRET_RE.matcher(raw).replaceAll("$1[REDACTED]");
        s = QUOTED_SECRET_RE.matcher(s).replaceAll("$1$2$3[REDACTED]$3");
        s = COOKIE_HEADER_RE.matcher(s).replaceAll("$1$2[REDACTED]");
        s = HEADER_AUTH_RE.matcher(s).replaceAll("$1$2[REDACTED]");
        s = BEARER_RE.matcher(s).replaceAll("$1$2[REDACTED]");
        s = EMAIL_RE.matcher(s).replaceAll("[REDACTED_EMAIL]");
        s = IPV6_RE.matcher(s).replaceAll("[REDACTED_IPV6]");
        s = IPV4_RE.matcher(s).replaceAll("[REDACTED_IPV4]");
        s = USER_PATH_RE.matcher(s).replaceAll("[REDACTED_PATH]");
        return s.replace("\r", " ").replace("\n", " ");
    }

    public static String computeFingerprint(Subsystem sub, String excClass, List<String> frames) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            md.update(sub.name().getBytes(StandardCharsets.UTF_8));
            md.update((byte) '|');
            md.update((excClass == null ? "" : excClass).getBytes(StandardCharsets.UTF_8));
            if (frames != null) {
                int cap = Math.min(5, frames.size());
                for (int i = 0; i < cap; i++) {
                    md.update((byte) '|');
                    md.update(frames.get(i).getBytes(StandardCharsets.UTF_8));
                }
            }
            byte[] dig = md.digest();
            StringBuilder hex = new StringBuilder(16);
            for (int i = 0; i < 8; i++) {
                hex.append(String.format(Locale.ROOT, "%02x", dig[i] & 0xFF));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 unavailable", ex);
        }
    }

    public static boolean isPowerOfTenSample(long count) {
        if (count <= 1L) {
            return count == 1L;
        }
        long n = count;
        while (n % 10L == 0L) {
            n /= 10L;
        }
        return n == 1L;
    }

    public static byte[] encodeProcessStateSummary(String pillar, String world, String stereoMode, String codec) {
        String raw = String.format(
                Locale.ROOT,
                "pillar=%s;world=%s;stereo=%s;codec=%s",
                cleanToken(pillar, 18),
                cleanToken(world, 24),
                cleanToken(stereoMode, 14),
                cleanToken(codec, 16)
        );
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
        if (bytes.length <= MAX_PROCESS_SUMMARY_BYTES) {
            return bytes;
        }
        byte[] out = new byte[MAX_PROCESS_SUMMARY_BYTES];
        System.arraycopy(bytes, 0, out, 0, MAX_PROCESS_SUMMARY_BYTES);
        return out;
    }

    public static boolean shouldSelfHealShaderCaches(int consecutiveColdStartCrashes, long uptimeMs) {
        return consecutiveColdStartCrashes >= CRASH_LOOP_SELF_HEAL_THRESHOLD && uptimeMs <= CRASH_LOOP_WINDOW_MS;
    }

    /**
     * Folds Android OEM OOM kills surfaced as REASON_SIGNALED with SIGKILL (status == 9) into OOM_OR_LMK_SIGKILL.
     */
    public static String classifyExitReason(int reasonCode, int status) {
        if (reasonCode == 5 && status == 9) {
            return "OOM_OR_LMK_SIGKILL";
        }
        if (reasonCode == 3) {
            return "LOW_MEMORY_OOM";
        }
        if (reasonCode == 4) {
            return "APP_CRASH";
        }
        if (reasonCode == 6) {
            return "ANR";
        }
        return "EXIT_" + reasonCode;
    }

    /**
     * Appends one scrubbed FATAL/exit forensics record to {@code crash-ledger.jsonl} with {@code 0600}
     * perms and rolling tail-preservation on {@code > 32 KiB} cap (never wipes full history).
     */
    public synchronized void appendCrashLedgerRecord(LogEvent ev) throws IOException {
        Objects.requireNonNull(ev, "ev");
        ensureSecureDirectory();
        Path ledger = diagnosticsDir.resolve("crash-ledger.jsonl");
        String fp = computeFingerprint(ev.subsystem(), ev.exceptionClass(), ev.topFrames());
        String line = formatJsonLine(ev, fp, 1L, ev.timestampUtcMs());
        byte[] lineBytes = line.getBytes(StandardCharsets.UTF_8);
        if (Files.exists(ledger) && Files.size(ledger) + lineBytes.length > MAX_CRASH_LEDGER_BYTES) {
            List<String> existing = Files.readAllLines(ledger, StandardCharsets.UTF_8);
            int drop = Math.max(1, existing.size() / 2);
            List<String> kept = drop < existing.size() ? existing.subList(drop, existing.size()) : List.of();
            StringBuilder sb = new StringBuilder();
            for (String row : kept) {
                sb.append(row).append('\n');
            }
            sb.append(line);
            Path tmp = diagnosticsDir.resolve("crash-ledger.jsonl.tmp");
            Files.write(tmp, sb.toString().getBytes(StandardCharsets.UTF_8),
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
            applyPrivateFilePermissions(tmp);
            Files.move(tmp, ledger, StandardCopyOption.REPLACE_EXISTING);
        } else {
            Files.write(ledger, lineBytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        }
        applyPrivateFilePermissions(ledger);
    }

    /**
     * Reads up to {@code maxLines} recent scrubbed JSONL lines across rotated rings ({@code ring-2..0})
     * and {@code crash-ledger.jsonl} in chronological order for the in-app Diagnostics Sheet.
     */
    public synchronized String readRecentScrubbedBundle(int maxLines) throws IOException {
        List<String> combined = new ArrayList<>();
        for (int idx = MAX_RING_FILES - 1; idx >= 0; idx--) {
            Path ring = diagnosticsDir.resolve("ring-" + idx + ".jsonl");
            if (Files.exists(ring)) {
                combined.addAll(Files.readAllLines(ring, StandardCharsets.UTF_8));
            }
        }
        Path ledger = diagnosticsDir.resolve("crash-ledger.jsonl");
        if (Files.exists(ledger)) {
            combined.addAll(Files.readAllLines(ledger, StandardCharsets.UTF_8));
        }
        if (combined.isEmpty()) {
            return "";
        }
        int keep = Math.max(1, maxLines);
        int start = Math.max(0, combined.size() - keep);
        return String.join("\n", combined.subList(start, combined.size()));
    }

    /**
     * Drains queued events on the background writer thread, applying storm sampling, Zero-PII
     * redaction, POSIX {@code 0600} perms, and bounded {@code 3 x 256 KiB} ring rotation.
     */
    public synchronized int flushPendingToDisk() throws IOException {
        ensureSecureDirectory();
        Path activeFile = diagnosticsDir.resolve("ring-0.jsonl");
        List<LogEvent> batch = new ArrayList<>();
        queue.drainTo(batch);
        int written = 0;

        for (LogEvent ev : batch) {
            String fp = computeFingerprint(ev.subsystem(), ev.exceptionClass(), ev.topFrames());
            SampleState st = fingerprintLru.computeIfAbsent(fp, k -> {
                SampleState init = new SampleState();
                init.firstSeenMs = ev.timestampUtcMs();
                return init;
            });
            st.count++;
            st.lastSeenMs = ev.timestampUtcMs();
            if (!isPowerOfTenSample(st.count)) {
                continue;
            }
            String line = formatJsonLine(ev, fp, st.count, st.firstSeenMs);
            byte[] lineBytes = line.getBytes(StandardCharsets.UTF_8);
            rotateRingIfNeeded(activeFile, lineBytes.length);
            Files.write(activeFile, lineBytes, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            applyPrivateFilePermissions(activeFile);
            written++;
        }
        return written;
    }

    private void ensureSecureDirectory() throws IOException {
        Files.createDirectories(diagnosticsDir);
        try {
            Files.setPosixFilePermissions(diagnosticsDir, DIR_PERMS_0700);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystem fallback.
        }
    }

    private static void applyPrivateFilePermissions(Path file) {
        try {
            Files.setPosixFilePermissions(file, FILE_PERMS_0600);
        } catch (UnsupportedOperationException | IOException ignored) {
            // Non-POSIX filesystem fallback.
        }
    }

    private String formatJsonLine(LogEvent ev, String fp, long count, long firstMs) {
        String scrubbedMsg = escapeJson(scrubZeroPii(ev.message()));
        return String.format(
                Locale.ROOT,
                "{\"schema\":\"%s\",\"ts_ms\":%d,\"sev\":\"%s\",\"sub\":\"%s\",\"code\":\"%s\",\"fp\":\"%s\",\"count\":%d,\"first_ms\":%d,\"msg\":\"%s\"}%n",
                LOG_SCHEMA,
                ev.timestampUtcMs(),
                ev.severity().name(),
                ev.subsystem().name(),
                escapeJson(cleanToken(ev.errorCode(), 32)),
                fp,
                count,
                firstMs,
                scrubbedMsg
        );
    }

    private void rotateRingIfNeeded(Path activeFile, int incomingBytes) throws IOException {
        long currentLen = Files.exists(activeFile) ? Files.size(activeFile) : 0L;
        if (currentLen + incomingBytes <= MAX_RING_FILE_BYTES) {
            return;
        }
        for (int idx = MAX_RING_FILES - 1; idx >= 1; idx--) {
            Path src = diagnosticsDir.resolve("ring-" + (idx - 1) + ".jsonl");
            Path dst = diagnosticsDir.resolve("ring-" + idx + ".jsonl");
            if (Files.exists(src)) {
                Files.move(src, dst, StandardCopyOption.REPLACE_EXISTING);
                applyPrivateFilePermissions(dst);
            }
        }
    }

    private static String cleanToken(String raw, int maxLen) {
        if (raw == null || raw.isEmpty()) {
            return "none";
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), maxLen));
        for (int i = 0; i < raw.length() && sb.length() < maxLen; i++) {
            char c = raw.charAt(i);
            if ((c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9') || c == '_' || c == '-') {
                sb.append(c);
            }
        }
        return sb.length() == 0 ? "none" : sb.toString();
    }

    public static String escapeJson(String s) {
        if (s == null || s.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 8);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '\\' -> sb.append("\\\\");
                case '"' -> sb.append("\\\"");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                default -> {
                    if (c < 0x20) {
                        sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
                }
            }
        }
        return sb.toString();
    }
}
