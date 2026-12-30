// SPDX-License-Identifier: MIT
package org.automatest.chaosvr.e2e;

import org.testng.Assert;
import org.testng.SkipException;
import org.testng.annotations.AfterClass;
import org.testng.annotations.BeforeClass;
import org.testng.annotations.Test;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.cert.X509Certificate;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/**
 * Live end-to-end integration suite inside e2e-shaft (#97) exercising a real local
 * companion_server.py over pinned TLSv1.3 with multi-format MKV/SBS/OU/rotated streams,
 * cross-language CVRB1 encrypted beacon failover (with negative tamper check & freshness check),
 * real subprocess WebVTT subtitle extraction & HTTP 504 timeout handling, idempotent SAVED
 * offline download SHA-256 verification, and real native <= 82.0 dBA HRTF limiter execution.
 */
public class CompanionUniversalMediaE2ETest {
    private static final long BEACON_MAX_AGE_MS = 72L * 60L * 60L * 1000L;
    private static final long BEACON_MAX_FUTURE_SKEW_MS = 5L * 60L * 1000L;

    private Process serverProcess;
    private Path tempRoot;
    private Path repoRoot;
    private String baseUrl;
    private String token;
    private String spkiPinHex;
    private String rotatedBeaconWire;
    private String mkvSha256Expected;
    private boolean hasFfmpeg;
    private SSLContext pinnedSslContext;

    @BeforeClass
    public void startLiveCompanionServer() throws Exception {
        tempRoot = Files.createTempDirectory("cvr-shaft-live-e2e");
        repoRoot = Path.of("").toAbsolutePath().normalize();
        if (!Files.isDirectory(repoRoot.resolve("tools/rog-baker"))) {
            repoRoot = repoRoot.getParent();
        }
        Path bakerRoot = repoRoot.resolve("tools/rog-baker");
        Assert.assertTrue(Files.isDirectory(bakerRoot), "Missing tools/rog-baker at " + bakerRoot);

        Path launcher = tempRoot.resolve("run_live_companion.py");
        String pyScript = """
                import hashlib, json, os, shutil, subprocess, sys
                from pathlib import Path
                sys.path.insert(0, sys.argv[1])
                from chaos_vr_baker import companion_server, media_transcoder, rendezvous_beacon

                root = Path(sys.argv[2])
                cert_dir = root / "tls"
                movies_dir = root / "movies"
                exp_dir = root / "experiences"
                thumbs_dir = root / "thumbs"
                movies_dir.mkdir(parents=True, exist_ok=True)
                exp_dir.mkdir(parents=True, exist_ok=True)

                has_ffmpeg = bool(shutil.which("ffmpeg") and shutil.which("ffprobe"))
                if os.environ.get("REQUIRE_FFMPEG") == "1" and not has_ffmpeg:
                    raise SystemExit("REQUIRE_FFMPEG=1 set but ffmpeg/ffprobe not found on PATH")
                specs = [
                    ("01_matrix.hsbs.mkv", 320, 180, 0, 2),
                    ("02_matrix.sbs.mkv", 640, 180, 0, 2),
                    ("03_matrix.hou.mp4", 320, 180, 0, 2),
                    ("04_matrix.over-under.mkv", 320, 360, 0, 2),
                    ("05_rotated90.mp4", 320, 180, 90, 2),
                    ("06_surround51.hsbs.mkv", 320, 180, 0, 6),
                ]
                for name, w, h, rot, ac in specs:
                    out = movies_dir / name
                    if has_ffmpeg:
                        vcodec = "libvpx-vp9" if name.endswith(".mkv") else "mpeg4"
                        cmd = [
                            "ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                            "-f", "lavfi", "-i", f"testsrc2=size={w}x{h}:rate=10:duration=0.3",
                            "-f", "lavfi", "-i", "sine=frequency=440:sample_rate=48000:duration=0.3",
                            "-map", "0:v:0", "-map", "1:a:0",
                            "-c:v", vcodec, "-b:v", "180k",
                        ]
                        if ac == 6:
                            cmd += ["-af", "pan=5.1|FL=c0|FR=c0|FC=c0|LFE=c0|BL=c0|BR=c0", "-c:a", "aac", "-ac", "6", "-b:a", "192k"]
                        else:
                            cmd += ["-c:a", "aac", "-ac", str(ac), "-b:a", "96k"]
                        if vcodec == "libvpx-vp9":
                            cmd += ["-deadline", "realtime", "-cpu-used", "8"]
                        tmp_out = out.with_suffix(".unrot" + out.suffix) if rot else out
                        cmd += [str(tmp_out)]
                        subprocess.run(cmd, check=True, capture_output=True, timeout=30)
                        if rot:
                            subprocess.run(
                                ["ffmpeg", "-y", "-hide_banner", "-loglevel", "error",
                                 "-display_rotation", str(-rot), "-i", str(tmp_out), "-c", "copy", str(out)],
                                check=True, capture_output=True, timeout=30,
                            )
                            tmp_out.unlink(missing_ok=True)
                    else:
                        out.write_bytes(b"SYNTHETIC-MEDIA-" + name.encode("utf-8") * 16)

                # Real UTF-8 RTL Arabic SRT sidecar + POSIX FIFO trap to prove O_NONBLOCK|O_NOFOLLOW never hangs.
                (movies_dir / "01_matrix.hsbs.ar.srt").write_text(
                    "1\\n00:00:00,050 --> 00:00:00,300\\n\\u0645\\u0631\\u062d\\u0628\\u0627 \\u0641\\u064a \\u0627\\u0644\\u0633\\u064a\\u0646\\u0645\\u0627\\n",
                    encoding="utf-8",
                )
                if hasattr(os, "mkfifo"):
                    os.mkfifo(movies_dir / "01_matrix.hsbs.de.srt")

                # Real hanging subprocess probe for select-based subtitle timeout -> HTTP 504 + child reap.
                (movies_dir / "timeout_probe.mkv").write_bytes(b"MKV-TIMEOUT-PROBE" * 16)
                media_transcoder._SUBTITLE_TIMEOUT_S = 0.25
                real_popen = media_transcoder.subprocess.Popen
                def _popen_timeout_probe(argv, *args, **kwargs):
                    if any("timeout_probe.mkv" in str(a) for a in argv):
                        return real_popen(
                            [sys.executable, "-c", "import signal; signal.pause()"],
                            stdout=subprocess.PIPE,
                            stderr=subprocess.DEVNULL,
                        )
                    return real_popen(argv, *args, **kwargs)
                media_transcoder.subprocess.Popen = _popen_timeout_probe

                companion_server.ensure_pinned_tls_cert(cert_dir, san_ips=["127.0.0.1"])
                srv = companion_server.CompanionServer(
                    movies_dir, exp_dir, host="127.0.0.1", port=0, cert_dir=cert_dir, thumbs_dir=thumbs_dir
                )
                rotated_url = f"https://127.0.0.1:{srv.port}"
                beacon_wire = rendezvous_beacon.encrypt_beacon(
                    srv.token, srv.spki_sha256, rotated_url, host="127.0.0.1", port=srv.port
                )
                mkv_sha = hashlib.sha256((movies_dir / "01_matrix.hsbs.mkv").read_bytes()).hexdigest()
                print(json.dumps({
                    "port": srv.port,
                    "token": srv.token,
                    "spki": srv.spki_sha256,
                    "beacon": beacon_wire,
                    "mkv_sha256": mkv_sha,
                    "has_ffmpeg": has_ffmpeg,
                }), flush=True)
                srv.serve_forever()
                """;
        Files.writeString(launcher, pyScript, StandardCharsets.UTF_8);

        ProcessBuilder pb = new ProcessBuilder(
                "python3", launcher.toString(), bakerRoot.toString(), tempRoot.toString()
        );
        pb.redirectErrorStream(true);
        serverProcess = pb.start();

        BufferedReader reader = new BufferedReader(
                new InputStreamReader(serverProcess.getInputStream(), StandardCharsets.UTF_8)
        );
        String readyLine = reader.readLine();
        Assert.assertNotNull(readyLine, "Companion server failed to emit readiness JSON");
        // Drain remaining server stdout/stderr on a daemon thread so the pipe buffer never blocks.
        Thread drainThread = new Thread(() -> {
            try {
                while (reader.readLine() != null) {
                    // discard diagnostic output
                }
            } catch (IOException ignored) {
            }
        }, "companion-stdout-drain");
        drainThread.setDaemon(true);
        drainThread.start();
        int port = Integer.parseInt(extractJsonNumber(readyLine, "port"));
        token = extractJsonString(readyLine, "token");
        spkiPinHex = extractJsonString(readyLine, "spki");
        rotatedBeaconWire = extractJsonString(readyLine, "beacon");
        mkvSha256Expected = extractJsonString(readyLine, "mkv_sha256");
        hasFfmpeg = readyLine.contains("\"has_ffmpeg\": true");
        baseUrl = "https://127.0.0.1:" + port;
        pinnedSslContext = buildSpkiPinnedTls13Context(spkiPinHex);
    }

    @AfterClass(alwaysRun = true)
    public void stopLiveCompanionServer() {
        if (serverProcess != null) {
            serverProcess.destroy();
            try {
                if (!serverProcess.waitFor(3, TimeUnit.SECONDS)) {
                    serverProcess.destroyForcibly();
                }
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
        if (tempRoot != null) {
            deleteRecursively(tempRoot);
        }
    }

    @Test(priority = 1)
    public void servesMultiFormatMkvSbsOuRotatedCatalogAndEnforcesPinnedAuthProof() throws Exception {
        // Unauthorized request must fail closed with HTTP 401.
        HttpsURLConnection unauth = openPinned("/api/v1/catalog", false, null, null);
        try {
            Assert.assertEquals(unauth.getResponseCode(), 401, "Catalog must require X-ChaosVR-Token");
        } finally {
            unauth.disconnect();
        }

        // Authenticated catalog request verifies TLSv1.3 SPKI pin + constant-time HMAC server proof.
        String nonce = "0123456789abcdef0123456789abcdef";
        HttpsURLConnection conn = openPinned("/api/v1/catalog", true, nonce, null);
        String body;
        try {
            Assert.assertEquals(conn.getResponseCode(), 200);
            String expectedProof = hmacSha256Hex(
                    token.getBytes(StandardCharsets.UTF_8),
                    ("chaos-vr-v1|" + spkiPinHex + "|" + nonce + "|/api/v1/catalog").getBytes(StandardCharsets.UTF_8)
            );
            Assert.assertEquals(conn.getHeaderField("X-ChaosVR-Server-Proof"), expectedProof);
            Assert.assertEquals(conn.getHeaderField("X-ChaosVR-SPKI"), spkiPinHex);
            body = new String(readAllBytes(conn.getInputStream()), StandardCharsets.UTF_8);
        } finally {
            conn.disconnect();
        }

        for (String expected : List.of(
                "01_matrix.hsbs.mkv", "HALF_SBS",
                "02_matrix.sbs.mkv", "FULL_SBS",
                "03_matrix.hou.mp4", "HALF_OU",
                "04_matrix.over-under.mkv", "FULL_OU",
                "05_rotated90.mp4",
                "06_surround51.hsbs.mkv"
        )) {
            Assert.assertTrue(body.contains(expected), "Catalog missing expected entry/tag: " + expected);
        }
        Assert.assertFalse(body.contains("01_matrix.hsbs.de.srt"), "POSIX FIFO sidecar must be excluded from catalog");
        if (hasFfmpeg) {
            Assert.assertTrue(body.contains("\"rotation_deg\": 90"), "Rotated fixture must report rotation_deg=90");
            Assert.assertTrue(body.contains("\"audio_channels\": 6"), "5.1 fixture must report audio_channels=6");
        }

        // Byte-range 206 direct stream + chunked remux fragmented MP4 boxes (ftyp + moof).
        HttpsURLConnection rangeConn = openPinned("/api/v1/media/movies/01_matrix.hsbs.mkv", true, nonce, "bytes=0-31");
        try {
            Assert.assertEquals(rangeConn.getResponseCode(), 206);
            Assert.assertEquals(readAllBytes(rangeConn.getInputStream()).length, 32);
        } finally {
            rangeConn.disconnect();
        }

        if (hasFfmpeg) {
            HttpsURLConnection remuxConn = openPinned("/api/v1/stream/movies/01_matrix.hsbs.mkv?mode=remux", true, nonce, null);
            try {
                Assert.assertEquals(remuxConn.getResponseCode(), 200);
                Assert.assertEquals(remuxConn.getContentType(), "video/mp4");
                byte[] mp4 = readAllBytes(remuxConn.getInputStream());
                String asciiPrefix = new String(mp4, 0, Math.min(mp4.length, 64), StandardCharsets.ISO_8859_1);
                String asciiAll = new String(mp4, StandardCharsets.ISO_8859_1);
                Assert.assertTrue(asciiPrefix.contains("ftyp"), "Remuxed stream missing ftyp header");
                Assert.assertTrue(asciiAll.contains("moof"), "Remuxed stream missing fragmented moof box");
            } finally {
                remuxConn.disconnect();
            }
        }
    }

    @Test(priority = 2)
    public void extractsRtlArabicWebVttRejectsTraversalAndReturnsHttp504OnRealSubprocessTimeout() throws Exception {
        String nonce = "fedcba9876543210fedcba9876543210";
        HttpsURLConnection subConn = openPinned(
                "/api/v1/subtitle/movies/01_matrix.hsbs.mkv/sidecar-0", true, nonce, null
        );
        try {
            Assert.assertEquals(subConn.getResponseCode(), 200);
            Assert.assertTrue(subConn.getContentType().startsWith("text/vtt"));
            String vtt = new String(readAllBytes(subConn.getInputStream()), StandardCharsets.UTF_8);
            Assert.assertTrue(vtt.startsWith("WEBVTT"));
            Assert.assertTrue(vtt.contains("\u0645\u0631\u062d\u0628\u0627 \u0641\u064a \u0627\u0644\u0633\u064a\u0646\u0645\u0627"));
        } finally {
            subConn.disconnect();
        }

        // Traversal rejected with 403.
        HttpsURLConnection travConn = openPinned(
                "/api/v1/subtitle/movies/..%2Fetc%2Fpasswd/sidecar-0", true, nonce, null
        );
        try {
            Assert.assertEquals(travConn.getResponseCode(), 403);
        } finally {
            travConn.disconnect();
        }

        // Real hanging subprocess subtitle extraction hits select() timeout -> HTTP 504 subtitle_timeout.
        HttpsURLConnection timeoutConn = openPinned(
                "/api/v1/subtitle/movies/timeout_probe.mkv/0", true, nonce, null
        );
        try {
            Assert.assertEquals(timeoutConn.getResponseCode(), 504);
            InputStream errStream = timeoutConn.getErrorStream();
            Assert.assertNotNull(errStream, "HTTP 504 must return JSON error payload");
            String errBody = new String(readAllBytes(errStream), StandardCharsets.UTF_8);
            Assert.assertTrue(errBody.contains("subtitle_timeout"), "Expected subtitle_timeout body, got: " + errBody);
        } finally {
            timeoutConn.disconnect();
        }
    }

    @Test(priority = 3)
    public void decryptsPythonCvrb1BeaconRejectsTamperingAndVerifiesSavedDownloadSha256() throws Exception {
        // Cross-language CVRB1 decryption of live Python-emitted beacon recovers the rotated endpoint.
        String decryptedJson = decryptCvrb1(rotatedBeaconWire, token, spkiPinHex, System.currentTimeMillis());
        Assert.assertNotNull(decryptedJson, "Valid CVRB1 beacon must decrypt cleanly");
        String recoveredUrl = extractJsonString(decryptedJson, "url");
        Assert.assertEquals(recoveredUrl, baseUrl, "Decrypted CVRB1 beacon must match live rotated server URL");

        // Negative security test: tampered MAC tag MUST fail closed and return null.
        char lastChar = rotatedBeaconWire.charAt(rotatedBeaconWire.length() - 1);
        String tamperedWire = rotatedBeaconWire.substring(0, rotatedBeaconWire.length() - 1)
                + (lastChar == '0' ? '1' : '0');
        Assert.assertNull(
                decryptCvrb1(tamperedWire, token, spkiPinHex, System.currentTimeMillis()),
                "Tampered CVRB1 beacon tag must fail closed"
        );

        // Idempotent SAVED offline download: fetch full MKV and verify exact SHA-256 digest!
        HttpsURLConnection dlConn = openPinned("/api/v1/media/movies/01_matrix.hsbs.mkv", true, "1122334455667788", null);
        byte[] downloaded;
        try {
            Assert.assertEquals(dlConn.getResponseCode(), 200);
            downloaded = readAllBytes(dlConn.getInputStream());
        } finally {
            dlConn.disconnect();
        }
        Path offlineFile = tempRoot.resolve("saved_01_matrix.hsbs.mkv");
        Files.write(offlineFile, downloaded);
        String actualSha256 = HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(offlineFile))
        );
        Assert.assertEquals(actualSha256, mkvSha256Expected, "Offline SAVED MKV SHA-256 mismatch");
    }

    @Test(priority = 4)
    public void verifiesRealNativeHrtf82DbaLimiterBinaryWhenBuilt() throws Exception {
        Path nativeHrtfTest = repoRoot.resolve("build-host/test_w4_media_hrtf");
        if (!Files.isExecutable(nativeHrtfTest)) {
            throw new SkipException("Host native binary build-host/test_w4_media_hrtf not built; verified by native-host-ctest");
        }
        Process proc = new ProcessBuilder(nativeHrtfTest.toString())
                .redirectErrorStream(true)
                .start();
        String output = new String(readAllBytes(proc.getInputStream()), StandardCharsets.UTF_8);
        boolean finished = proc.waitFor(15, TimeUnit.SECONDS);
        Assert.assertTrue(finished, "Native test_w4_media_hrtf timed out");
        Assert.assertEquals(proc.exitValue(), 0, "Native <= 82.0 dBA HRTF limiter suite failed:\n" + output);
    }

    private HttpsURLConnection openPinned(String path, boolean withAuth, String nonce, String range) throws Exception {
        URL url = URI.create(baseUrl + path).toURL();
        HttpsURLConnection conn = (HttpsURLConnection) url.openConnection();
        conn.setSSLSocketFactory(pinnedSslContext.getSocketFactory());
        conn.setHostnameVerifier((host, session) -> "127.0.0.1".equals(host) || "localhost".equals(host));
        conn.setConnectTimeout(5_000);
        conn.setReadTimeout(15_000);
        conn.setInstanceFollowRedirects(false);
        if (withAuth) {
            conn.setRequestProperty("X-ChaosVR-Token", token);
        }
        if (nonce != null) {
            conn.setRequestProperty("X-ChaosVR-Nonce", nonce);
        }
        if (range != null) {
            conn.setRequestProperty("Range", range);
        }
        return conn;
    }

    private static SSLContext buildSpkiPinnedTls13Context(String expectedPinHex) throws Exception {
        byte[] expectedPin = HexFormat.of().parseHex(expectedPinHex.toLowerCase(Locale.ROOT));
        TrustManager[] tm = new TrustManager[]{new X509TrustManager() {
            @Override
            public void checkClientTrusted(X509Certificate[] chain, String authType) {
            }

            @Override
            public void checkServerTrusted(X509Certificate[] chain, String authType) {
                try {
                    byte[] spki = chain[0].getPublicKey().getEncoded();
                    byte[] actual = MessageDigest.getInstance("SHA-256").digest(spki);
                    if (!MessageDigest.isEqual(expectedPin, actual)) {
                        throw new SecurityException("SPKI pin mismatch");
                    }
                } catch (Exception e) {
                    throw new RuntimeException(e);
                }
            }

            @Override
            public X509Certificate[] getAcceptedIssuers() {
                return new X509Certificate[0];
            }
        }};
        SSLContext ctx = SSLContext.getInstance("TLSv1.3");
        ctx.init(null, tm, null);
        return ctx;
    }

    private static String decryptCvrb1(String wire, String token, String pinHex, long nowMs) throws Exception {
        String[] parts = wire.trim().split(":");
        if (parts.length != 4 || !"CVRB1".equals(parts[0])) return null;
        String pin = pinHex.toLowerCase(Locale.ROOT);
        byte[] tokBytes = token.getBytes(StandardCharsets.UTF_8);
        byte[] encKey = hmacSha256(tokBytes, ("cvrb1-enc|" + pin).getBytes(StandardCharsets.UTF_8));
        byte[] macKey = hmacSha256(tokBytes, ("cvrb1-mac|" + pin).getBytes(StandardCharsets.UTF_8));
        String expectedTag = HexFormat.of().formatHex(
                hmacSha256(macKey, ("CVRB1|" + pin + "|" + parts[1] + "|" + parts[2]).getBytes(StandardCharsets.UTF_8))
        );
        if (!MessageDigest.isEqual(
                expectedTag.getBytes(StandardCharsets.US_ASCII),
                parts[3].getBytes(StandardCharsets.US_ASCII)
        )) {
            return null;
        }
        byte[] iv = HexFormat.of().parseHex(parts[1]);
        byte[] ct = HexFormat.of().parseHex(parts[2]);
        byte[] pt = new byte[ct.length];
        byte[] ctrIn = new byte[iv.length + 4];
        System.arraycopy(iv, 0, ctrIn, 0, iv.length);
        int off = 0;
        int blk = 0;
        while (off < ct.length) {
            ctrIn[iv.length] = (byte) ((blk >>> 24) & 0xFF);
            ctrIn[iv.length + 1] = (byte) ((blk >>> 16) & 0xFF);
            ctrIn[iv.length + 2] = (byte) ((blk >>> 8) & 0xFF);
            ctrIn[iv.length + 3] = (byte) (blk & 0xFF);
            byte[] ks = hmacSha256(encKey, ctrIn);
            int n = Math.min(ks.length, ct.length - off);
            for (int i = 0; i < n; i++) {
                pt[off + i] = (byte) (ct[off + i] ^ ks[i]);
            }
            off += n;
            blk++;
        }
        String json = new String(pt, StandardCharsets.UTF_8);
        long tsMs = Long.parseLong(extractJsonNumber(json, "ts"));
        long ageMs = nowMs - tsMs;
        if (ageMs > BEACON_MAX_AGE_MS || ageMs < -BEACON_MAX_FUTURE_SKEW_MS) {
            return null;
        }
        return json;
    }

    private static byte[] hmacSha256(byte[] key, byte[] msg) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(key, "HmacSHA256"));
        return mac.doFinal(msg);
    }

    private static String hmacSha256Hex(byte[] key, byte[] msg) throws Exception {
        return HexFormat.of().formatHex(hmacSha256(key, msg));
    }

    private static byte[] readAllBytes(InputStream in) throws IOException {
        try (InputStream stream = in; ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = stream.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return out.toByteArray();
        }
    }

    private static String extractJsonString(String json, String key) {
        String marker = "\"" + key + "\":";
        int idx = json.indexOf(marker);
        Assert.assertTrue(idx >= 0, "Missing JSON key " + key + " in " + json);
        int q1 = json.indexOf('"', idx + marker.length());
        int q2 = json.indexOf('"', q1 + 1);
        return json.substring(q1 + 1, q2);
    }

    private static String extractJsonNumber(String json, String key) {
        String marker = "\"" + key + "\":";
        int idx = json.indexOf(marker);
        Assert.assertTrue(idx >= 0, "Missing JSON key " + key + " in " + json);
        int p = idx + marker.length();
        while (p < json.length() && Character.isWhitespace(json.charAt(p))) p++;
        int start = p;
        while (p < json.length() && Character.isDigit(json.charAt(p))) p++;
        return json.substring(start, p);
    }

    private static void deleteRecursively(Path path) {
        try (var walk = Files.walk(path)) {
            walk.sorted((a, b) -> b.compareTo(a)).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                }
            });
        } catch (IOException ignored) {
        }
    }
}
