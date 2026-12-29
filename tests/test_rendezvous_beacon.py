# SPDX-License-Identifier: MIT
"""Unit and cross-language vector tests for CVRB1 encrypted rendezvous beacon."""
from __future__ import annotations

import io
import json
import sys
import tempfile
import threading
import unittest
import urllib.error
import urllib.request
from pathlib import Path
from unittest import mock

BAKER_ROOT = Path(__file__).resolve().parents[1] / "tools" / "rog-baker"
if str(BAKER_ROOT) not in sys.path:
    sys.path.insert(0, str(BAKER_ROOT))

from chaos_vr_baker import cli  # noqa: E402
from chaos_vr_baker.companion_server import (  # noqa: E402
    CloudflaredTunnelManager,
    write_tunnel_state,
)
from chaos_vr_baker.rendezvous_beacon import (  # noqa: E402
    BEACON_MAX_AGE_MS,
    BEACON_MAX_FUTURE_SKEW_MS,
    BEACON_MAX_RESPONSE_BYTES,
    BEACON_PUBLISH_INTERVAL_S,
    MAX_BEACON_REFRESH_INTERVAL_S,
    MIN_BEACON_REFRESH_INTERVAL_S,
    RendezvousBeaconPublisher,
    _NoRedirectHandler,
    decrypt_beacon,
    derive_beacon_topic,
    encrypt_beacon,
    publish_beacon,
    validate_beacon_interval_s,
    validate_relay_url,
)

VEC_TOKEN = "0123456789abcdef" * 2
VEC_PIN = "a" * 64
VEC_IV = bytes(range(16))
VEC_URL = "https://alpha-beta-vr.trycloudflare.com"
VEC_HOST = "192.168.100.25"
VEC_PORT = 8765
VEC_TS_MS = 1766952000000
VEC_TOPIC = "cvr-ba456a608f88dc4446053a5a1dfa2660"
VEC_WIRE = (
    "CVRB1:000102030405060708090a0b0c0d0e0f:"
    "5d5e1bcb00e27c8429e6ae072bbe8dc7eda734f9fbcad80833bb2798da30828b"
    "cfdba37eca630706c722a48cf6a3168f1e0e70b917edfe9ac83fb6972558e3d2"
    "4be47d976702fb9c10e3d2bb8920f02c98320dbb149122aea362ae7e68b8821c"
    "627a70f2c8f8ed44:"
    "bade798eb84221ed645360279972d93c479b2df64586a357231d91fb6a542036"
)


class _FakeResponse:
    def __init__(self, status: int = 200, body: bytes = b"ok") -> None:
        self.status = status
        self._buf = io.BytesIO(body)

    def read(self, n: int = -1) -> bytes:
        return self._buf.read(n)

    def getcode(self) -> int:
        return self.status

    def __enter__(self) -> _FakeResponse:
        return self

    def __exit__(self, *args: object) -> bool:
        return False


class _FakeOpener:
    def __init__(self, response: _FakeResponse | Exception) -> None:
        self.response = response
        self.requests: list[urllib.request.Request] = []

    def open(self, req: urllib.request.Request, timeout: float = 0) -> _FakeResponse:
        self.requests.append(req)
        if isinstance(self.response, Exception):
            raise self.response
        return self.response


class RendezvousBeaconTest(unittest.TestCase):
    def test_cross_language_fixed_iv_vector(self) -> None:
        self.assertEqual(derive_beacon_topic(VEC_TOKEN, VEC_PIN), VEC_TOPIC)
        self.assertEqual(derive_beacon_topic(VEC_TOKEN, VEC_PIN.upper()), VEC_TOPIC)
        wire = encrypt_beacon(
            VEC_TOKEN,
            VEC_PIN,
            VEC_URL,
            host=VEC_HOST,
            port=VEC_PORT,
            ts_ms=VEC_TS_MS,
            iv_bytes=VEC_IV,
        )
        self.assertEqual(wire, VEC_WIRE)
        dec = decrypt_beacon(wire, VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS + 60_000)
        self.assertEqual(
            dec,
            {"url": VEC_URL, "ts": VEC_TS_MS, "host": VEC_HOST, "port": VEC_PORT},
        )

    def test_rejects_tampering_wrong_key_malformed_and_invalid_fields(self) -> None:
        parts = VEC_WIRE.split(":")
        flipped_tag = parts[3][:-1] + ("0" if parts[3][-1] != "0" else "1")
        tampered_tag = ":".join([parts[0], parts[1], parts[2], flipped_tag])
        self.assertIsNone(decrypt_beacon(tampered_tag, VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS))

        flipped_ct = parts[2][:-1] + ("0" if parts[2][-1] != "0" else "1")
        tampered_ct = ":".join([parts[0], parts[1], flipped_ct, parts[3]])
        self.assertIsNone(decrypt_beacon(tampered_ct, VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS))

        self.assertIsNone(decrypt_beacon(VEC_WIRE, "wrong-secret-value-1234", VEC_PIN, now_ms=VEC_TS_MS))
        self.assertIsNone(decrypt_beacon(VEC_WIRE, VEC_TOKEN, "b" * 64, now_ms=VEC_TS_MS))
        self.assertIsNone(decrypt_beacon("CVRB2:aa:bb:cc", VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS))
        self.assertIsNone(decrypt_beacon("not-a-beacon", VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS))
        self.assertIsNone(decrypt_beacon(VEC_WIRE.upper(), VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS))
        self.assertIsNone(decrypt_beacon(VEC_WIRE, "short", VEC_PIN, now_ms=VEC_TS_MS))

        # Freshness boundary checks: 72h age and +5m future skew.
        self.assertIsNotNone(decrypt_beacon(VEC_WIRE, VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS + BEACON_MAX_AGE_MS))
        self.assertIsNone(decrypt_beacon(VEC_WIRE, VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS + BEACON_MAX_AGE_MS + 1))
        self.assertIsNotNone(decrypt_beacon(VEC_WIRE, VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS - BEACON_MAX_FUTURE_SKEW_MS))
        self.assertIsNone(decrypt_beacon(VEC_WIRE, VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS - BEACON_MAX_FUTURE_SKEW_MS - 1))

        # Invalid URL / relay URL checks (and error messages never echo raw dirty URLs).
        for bad_url in (
            "http://insecure.example",
            "https://evil.example/path",
            "https://evil.example?a=supersecretquery",
            "https://evil.example?",
            "https://evil.example#",
            "https://evil.example/?",
            "https://evil.example:0",
            "https://evil.example:99999",
            "https://[bad-ipv6",
            "https://user:supersecretpass@evil.example",
            "https://evil.example\r\nInjected: true",
            "https://evil.example\tbad",
            "https://evil.example\x00",
            "https://evil.example\x7f",
            "https://evil example.com",
            "https://evil.example\\",
            "https://evil.example\x85",
            "https://evil.example\u2028",
            "",
        ):
            with self.assertRaises(ValueError) as ctx_r:
                validate_relay_url(bad_url)
            self.assertNotIn("supersecret", str(ctx_r.exception))
            with self.assertRaises(ValueError) as ctx_e:
                encrypt_beacon(VEC_TOKEN, VEC_PIN, bad_url)
            self.assertNotIn("supersecret", str(ctx_e.exception))

        # URL normalization strips :443 and lowercases hostnames identically to Kotlin.
        self.assertEqual(validate_relay_url("https://NTFY.SH:443/"), "https://ntfy.sh")
        self.assertEqual(validate_relay_url("https://RELAY.EXAMPLE:8443"), "https://relay.example:8443")

        with self.assertRaises(ValueError):
            encrypt_beacon(VEC_TOKEN, VEC_PIN, VEC_URL, iv_bytes=b"\x00" * 15)
        with self.assertRaises(ValueError):
            encrypt_beacon(VEC_TOKEN, VEC_PIN, VEC_URL, port=True)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            encrypt_beacon(VEC_TOKEN, VEC_PIN, VEC_URL, port=70000)
        with self.assertRaises(ValueError):
            encrypt_beacon(VEC_TOKEN, VEC_PIN, VEC_URL, host="h" * 5000)

        # Multi-block CTR (> 96 bytes JSON) round-trip.
        long_host = "lan-host-" + ("x" * 120)
        long_wire = encrypt_beacon(VEC_TOKEN, VEC_PIN, VEC_URL, host=long_host, port=9443, ts_ms=VEC_TS_MS)
        self.assertEqual(
            decrypt_beacon(long_wire, VEC_TOKEN, VEC_PIN, now_ms=VEC_TS_MS),
            {"url": VEC_URL, "ts": VEC_TS_MS, "host": long_host, "port": 9443},
        )

    def test_publish_beacon_redacts_errors_caps_response_and_disables_redirects(self) -> None:
        ok_opener = _FakeOpener(_FakeResponse(status=200, body=b'{"ok":true}'))
        ok, msg = publish_beacon(
            VEC_TOKEN,
            VEC_PIN,
            VEC_URL,
            host=VEC_HOST,
            port=VEC_PORT,
            relay_url="https://ntfy.sh/",
            opener=ok_opener,  # type: ignore[arg-type]
            ts_ms=VEC_TS_MS,
            iv_bytes=VEC_IV,
        )
        self.assertTrue(ok)
        self.assertIn("200", msg)
        req = ok_opener.requests[0]
        self.assertEqual(req.method, "POST")
        self.assertEqual(req.full_url, f"https://ntfy.sh/{VEC_TOPIC}")
        self.assertEqual(req.get_header("Content-type"), "text/plain")
        self.assertEqual(req.data, VEC_WIRE.encode("utf-8"))

        # Redirect handler must never follow redirects.
        handler = _NoRedirectHandler()
        self.assertIsNone(handler.redirect_request(req, None, 302, "Found", {}, "https://evil.example"))

        # HTTP error / network error / oversized body never leak secrets.
        err_opener = _FakeOpener(
            urllib.error.HTTPError(
                f"https://ntfy.sh/{VEC_TOPIC}",
                429,
                f"rate limit {VEC_TOKEN} {VEC_PIN}",
                hdrs={},  # type: ignore[arg-type]
                fp=None,
            )
        )
        ok_err, msg_err = publish_beacon(
            VEC_TOKEN,
            VEC_PIN,
            VEC_URL,
            opener=err_opener,  # type: ignore[arg-type]
        )
        self.assertFalse(ok_err)
        self.assertEqual(msg_err, "beacon publish failed (HTTP 429)")
        self.assertNotIn(VEC_TOKEN, msg_err)
        self.assertNotIn(VEC_PIN, msg_err)
        self.assertNotIn(VEC_TOPIC, msg_err)

        big_opener = _FakeOpener(_FakeResponse(status=200, body=b"A" * (BEACON_MAX_RESPONSE_BYTES + 16)))
        ok_big, msg_big = publish_beacon(
            VEC_TOKEN,
            VEC_PIN,
            VEC_URL,
            opener=big_opener,  # type: ignore[arg-type]
        )
        self.assertFalse(ok_big)
        self.assertEqual(msg_big, "beacon publish failed (ValueError)")

    def test_publisher_dedupes_rotates_retries_and_integrates_with_adopted_tunnel(self) -> None:
        calls: list[str] = []
        ev1 = threading.Event()
        ev2 = threading.Event()

        def fake_pub(tok: str, pin: str, url: str, **kwargs: object) -> tuple[bool, str]:
            calls.append(url)
            if len(calls) == 1:
                ev1.set()
                return False, "beacon publish failed (URLError)"
            ev2.set()
            return True, "beacon published (HTTP 200)"

        events: list[str] = []
        pub = RendezvousBeaconPublisher(
            VEC_TOKEN,
            VEC_PIN,
            host=VEC_HOST,
            port=VEC_PORT,
            interval_s=3600.0,
            failure_retry_s=0.05,
            publish_fn=fake_pub,
            on_event=events.append,
        )
        try:
            pub.notify_tunnel_url("https://one-vr.trycloudflare.com")
            self.assertTrue(ev1.wait(timeout=3.0))
            # Duplicate notification while thread is alive is ignored unless force=True.
            pub.notify_tunnel_url("https://one-vr.trycloudflare.com")
            # Failure retry triggers second publish quickly.
            self.assertTrue(ev2.wait(timeout=3.0))
            self.assertEqual(calls[0], "https://one-vr.trycloudflare.com")
            # Rotation to a new URL triggers an immediate publish.
            ev3 = threading.Event()
            def fake_pub_rot(tok: str, pin: str, url: str, **kwargs: object) -> tuple[bool, str]:
                calls.append(url)
                ev3.set()
                return True, "beacon published (HTTP 200)"
            pub._publish_fn = fake_pub_rot
            pub.notify_tunnel_url("https://two-vr.trycloudflare.com")
            self.assertTrue(ev3.wait(timeout=3.0))
            self.assertEqual(calls[-1], "https://two-vr.trycloudflare.com")
            # Equivalent uppercase/:443 URL is deduplicated when force=False.
            prev_len = len(calls)
            pub.notify_tunnel_url("https://TWO-VR.trycloudflare.com:443/")
            self.assertEqual(len(calls), prev_len)
            # Reconnect/restart with force=True publishes immediately even for same URL.
            ev4 = threading.Event()
            def fake_pub_force(tok: str, pin: str, url: str, **kwargs: object) -> tuple[bool, str]:
                calls.append(url)
                ev4.set()
                return True, "beacon published (HTTP 200)"
            pub._publish_fn = fake_pub_force
            pub.notify_tunnel_url("https://TWO-VR.trycloudflare.com:443/", force=True)
            self.assertTrue(ev4.wait(timeout=3.0))
            self.assertEqual(len(calls), prev_len + 1)
            self.assertEqual(calls[-1], "https://two-vr.trycloudflare.com")
        finally:
            pub.stop()

        # Adopted live tunnel triggers beacon publish on start() and stops cleanly on stop().
        with tempfile.TemporaryDirectory() as td:
            cdir = Path(td)
            adopted_url = "https://adopted-vr.trycloudflare.com"
            write_tunnel_state(cdir, adopted_url, "quick", ready=True, pid=4242)
            pub_ev = threading.Event()
            seen: list[str] = []
            mgr_pub = RendezvousBeaconPublisher(
                VEC_TOKEN,
                VEC_PIN,
                host=VEC_HOST,
                port=8765,
                publish_fn=lambda _t, _p, url, **_k: (seen.append(url) or pub_ev.set() or True, "beacon published (HTTP 200)"),
            )
            mgr = CloudflaredTunnelManager(8765, cert_dir=cdir, quick_tunnel=True, beacon_publisher=mgr_pub)
            with mock.patch("chaos_vr_baker.companion_server._is_live_cloudflared_pid", return_value=True):
                self.assertEqual(mgr.start(timeout_s=1.0), adopted_url)
            self.assertTrue(pub_ev.wait(timeout=3.0))
            self.assertEqual(seen, [adopted_url])
            mgr.stop()

    def test_cli_rejects_insecure_beacon_relay_url_and_supports_no_beacon(self) -> None:
        with self.assertRaises(ValueError):
            cli.main(["--serve", "--beacon-relay-url", "http://evil.example"])

        with mock.patch.object(cli, "CompanionServer") as mock_srv, \
             mock.patch.object(cli, "CloudflaredTunnelManager") as mock_mgr:
            inst_srv = mock_srv.return_value
            inst_srv.port = 8765
            inst_srv.spki_sha256 = VEC_PIN
            inst_srv.primary_host = "127.0.0.1"
            inst_srv.serve_forever.side_effect = KeyboardInterrupt
            inst_mgr = mock_mgr.return_value
            inst_mgr.mode = "disabled"
            inst_mgr.start.return_value = ""
            rc = cli.main(["--serve", "--no-beacon", "--beacon-relay-url", "http://ignored.when.disabled"])
            self.assertEqual(rc, 0)
            self.assertFalse(mock_mgr.call_args.kwargs["beacon_enabled"])

    def test_beacon_refresh_interval_validation_and_cli_flag(self) -> None:
        self.assertEqual(BEACON_PUBLISH_INTERVAL_S, 5400)
        self.assertEqual(validate_beacon_interval_s(BEACON_PUBLISH_INTERVAL_S), 5400.0)
        self.assertEqual(validate_beacon_interval_s(MIN_BEACON_REFRESH_INTERVAL_S), 60.0)
        self.assertEqual(validate_beacon_interval_s(MAX_BEACON_REFRESH_INTERVAL_S), 259200.0)
        for bad in (True, False, 0, -5, 59, MAX_BEACON_REFRESH_INTERVAL_S + 1, float("nan"), float("inf")):
            with self.assertRaises(ValueError):
                validate_beacon_interval_s(bad)  # type: ignore[arg-type]
        for bad_pub in (True, False, 0, -5, 10**400, float("nan"), float("inf")):
            with self.assertRaises(ValueError):
                RendezvousBeaconPublisher(VEC_TOKEN, VEC_PIN, interval_s=bad_pub)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            RendezvousBeaconPublisher(VEC_TOKEN, VEC_PIN, failure_retry_s=float("nan"))
        with self.assertRaises(ValueError):
            RendezvousBeaconPublisher(VEC_TOKEN, VEC_PIN, failure_retry_s=0)
        with self.assertRaises(ValueError):
            RendezvousBeaconPublisher(VEC_TOKEN, VEC_PIN, failure_retry_s=True)  # type: ignore[arg-type]
        with self.assertRaises(ValueError):
            RendezvousBeaconPublisher(VEC_TOKEN, VEC_PIN, max_failure_backoff_s=0)

        with self.assertRaises(ValueError):
            cli.main(["--serve", "--beacon-refresh-interval-s", "10"])

        with mock.patch.object(cli, "CompanionServer") as mock_srv, \
             mock.patch.object(cli, "CloudflaredTunnelManager") as mock_mgr:
            inst_srv = mock_srv.return_value
            inst_srv.port = 8765
            inst_srv.spki_sha256 = VEC_PIN
            inst_srv.primary_host = "127.0.0.1"
            inst_srv.serve_forever.side_effect = KeyboardInterrupt
            inst_mgr = mock_mgr.return_value
            inst_mgr.mode = "disabled"
            inst_mgr.start.return_value = ""
            rc = cli.main(["--serve", "--beacon-refresh-interval-s", "1800"])
            self.assertEqual(rc, 0)
            self.assertEqual(mock_mgr.call_args.kwargs["beacon_interval_s"], 1800.0)

    def test_exponential_backoff_bounds_and_reset_on_success(self) -> None:
        pub = RendezvousBeaconPublisher(
            VEC_TOKEN,
            VEC_PIN,
            interval_s=5400.0,
            failure_retry_s=300.0,
            max_failure_backoff_s=1800.0,
            publish_fn=lambda *_a, **_k: (True, "ok"),
        )
        self.assertEqual(pub.next_retry_delay_s(), 5400.0)
        pub._consecutive_failures = 1
        self.assertEqual(pub.next_retry_delay_s(), 300.0)
        pub._consecutive_failures = 2
        self.assertEqual(pub.next_retry_delay_s(), 600.0)
        pub._consecutive_failures = 3
        self.assertEqual(pub.next_retry_delay_s(), 1200.0)
        pub._consecutive_failures = 4
        self.assertEqual(pub.next_retry_delay_s(), 1800.0)
        pub._consecutive_failures = 10
        self.assertEqual(pub.next_retry_delay_s(), 1800.0)

        # Cap by interval_s when interval_s < max_failure_backoff_s.
        short_pub = RendezvousBeaconPublisher(
            VEC_TOKEN,
            VEC_PIN,
            interval_s=500.0,
            failure_retry_s=300.0,
            max_failure_backoff_s=1800.0,
            publish_fn=lambda *_a, **_k: (True, "ok"),
        )
        short_pub._consecutive_failures = 3
        self.assertEqual(short_pub.next_retry_delay_s(), 500.0)

        # Failure sequence resets counter to 0 upon success.
        outcomes = iter([
            (False, "beacon publish failed (URLError)"),
            (False, "beacon publish failed (URLError)"),
            (True, "beacon published (HTTP 200)"),
        ])
        done = threading.Event()
        seen_counts: list[int] = []

        def _seq_pub(*_a: object, **_k: object) -> tuple[bool, str]:
            res = next(outcomes)
            if res[0]:
                done.set()
            return res

        def _on_ev(msg: str) -> None:
            seen_counts.append(live_pub._consecutive_failures)
            self.assertNotIn(VEC_TOKEN, msg)
            self.assertNotIn("secret-static.example", msg)

        live_pub = RendezvousBeaconPublisher(
            VEC_TOKEN,
            VEC_PIN,
            interval_s=5400.0,
            failure_retry_s=0.03,
            max_failure_backoff_s=0.12,
            publish_fn=_seq_pub,
            on_event=_on_ev,
        )
        try:
            live_pub.notify_tunnel_url("https://secret-static.example", force=True)
            self.assertTrue(done.wait(timeout=3.0))
            # Wait briefly for final on_event callback.
            for _ in range(50):
                if len(seen_counts) >= 3:
                    break
                threading.Event().wait(0.01)
            self.assertEqual(seen_counts[:3], [1, 2, 0])
        finally:
            live_pub.stop()

    def test_cli_public_url_validation_static_mode_and_alias(self) -> None:
        for bad_url in (
            "http://insecure.example",
            "https://user:supersecret@host.example",
            "https://host.example/subpath",
            "https://host.example?q=secret",
            "https://host.example\nX-Inject: 1",
        ):
            stderr_buf = io.StringIO()
            with mock.patch.object(sys, "stderr", stderr_buf), \
                 mock.patch.object(cli, "CompanionServer") as mock_srv:
                rc = cli.main(["--serve", "--public-url", bad_url])
            self.assertNotEqual(rc, 0)
            mock_srv.assert_not_called()
            self.assertNotIn("supersecret", stderr_buf.getvalue())
            self.assertNotIn("secret", stderr_buf.getvalue())

        # Valid --public-url disables Quick Tunnel churn and enters static mode with immediate beacon publish.
        with tempfile.TemporaryDirectory() as td:
            cdir = Path(td)
            pub_ev = threading.Event()
            published_urls: list[str] = []
            with mock.patch.object(cli, "CompanionServer") as mock_srv, \
                 mock.patch("chaos_vr_baker.rendezvous_beacon.publish_beacon") as mock_pub:
                mock_pub.side_effect = lambda _t, _p, u, **_k: (published_urls.append(u) or pub_ev.set() or True, "beacon published (HTTP 200)")
                inst_srv = mock_srv.return_value
                inst_srv.port = 8765
                inst_srv.spki_sha256 = VEC_PIN
                inst_srv.primary_host = "127.0.0.1"
                inst_srv.serve_forever.side_effect = KeyboardInterrupt
                mgr_holder: list[CloudflaredTunnelManager] = []
                real_attach = lambda mgr: mgr_holder.append(mgr)
                inst_srv.attach_tunnel_manager.side_effect = real_attach

                rc = cli.main([
                    "--serve",
                    "--cert-dir", str(cdir),
                    "--internet-tunnel",
                    "--public-url", "https://VR.EXAMPLE.COM:443/",
                ])
                self.assertEqual(rc, 0)
                self.assertEqual(len(mgr_holder), 1)
                mgr = mgr_holder[0]
                self.assertFalse(mgr.quick_tunnel)
                self.assertEqual(mgr.named_tunnel_url, "https://vr.example.com")
                self.assertEqual(mgr.mode, "stopped")  # stopped cleanly in finally block

            # Directly verify CloudflaredTunnelManager static mode publishes immediately.
            mgr_pub = RendezvousBeaconPublisher(
                VEC_TOKEN,
                VEC_PIN,
                host=VEC_HOST,
                port=8765,
                publish_fn=lambda _t, _p, u, **_k: (published_urls.append(u) or pub_ev.set() or True, "beacon published (HTTP 200)"),
            )
            static_mgr = CloudflaredTunnelManager(
                8765,
                cert_dir=cdir,
                named_tunnel_url="https://static-vr.example.org",
                beacon_publisher=mgr_pub,
            )
            self.assertEqual(static_mgr.start(timeout_s=1.0), "https://static-vr.example.org")
            self.assertEqual(static_mgr.mode, "static")
            self.assertTrue(pub_ev.wait(timeout=3.0))
            self.assertEqual(published_urls[-1], "https://static-vr.example.org")
            static_mgr.stop()

        # Legacy --tunnel-url alias still works when --public-url is omitted.
        with mock.patch.object(cli, "CompanionServer") as mock_srv, \
             mock.patch.object(cli, "CloudflaredTunnelManager") as mock_mgr:
            inst_srv = mock_srv.return_value
            inst_srv.port = 8765
            inst_srv.spki_sha256 = VEC_PIN
            inst_srv.primary_host = "127.0.0.1"
            inst_srv.serve_forever.side_effect = KeyboardInterrupt
            inst_mgr = mock_mgr.return_value
            inst_mgr.mode = "static"
            inst_mgr.start.return_value = "https://legacy-alias.example.org"
            rc = cli.main(["--serve", "--tunnel-url", "https://legacy-alias.example.org/"])
            self.assertEqual(rc, 0)
            self.assertEqual(mock_mgr.call_args.kwargs["named_tunnel_url"], "https://legacy-alias.example.org")

        # Whitespace-only --public-url fails closed with exit 2 instead of silently falling back.
        rc_ws = cli.main(["--serve", "--public-url", "   ", "--tunnel-url", "https://legacy-alias.example.org/"])
        self.assertEqual(rc_ws, 2)


if __name__ == "__main__":
    unittest.main()
