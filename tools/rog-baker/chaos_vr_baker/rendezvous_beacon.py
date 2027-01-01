# SPDX-License-Identifier: MIT
"""Zero-knowledge encrypted rendezvous beacon (CVRB1) for Chaos VR."""
from __future__ import annotations

import hashlib
import hmac
import json
import math
import re
import secrets
import ssl
import struct
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from typing import Callable

BEACON_VERSION = "CVRB1"
DEFAULT_BEACON_RELAY_URL = "https://ntfy.sh"
BEACON_MAX_AGE_MS = 72 * 60 * 60 * 1000
BEACON_MAX_FUTURE_SKEW_MS = 5 * 60 * 1000
BEACON_PUBLISH_INTERVAL_S = 90 * 60
BEACON_FAILURE_RETRY_S = 5 * 60
BEACON_MAX_FAILURE_BACKOFF_S = 30 * 60
MIN_BEACON_REFRESH_INTERVAL_S = 60
MAX_BEACON_REFRESH_INTERVAL_S = 72 * 60 * 60
BEACON_HTTP_TIMEOUT_S = 8.0
BEACON_MAX_RESPONSE_BYTES = 256 * 1024
_BEACON_MAX_CT_HEX_LEN = 8192

_PIN_HEX_RE = re.compile(r"^[0-9a-f]{64}$")
_LOWER_HEX_RE = re.compile(r"^[0-9a-f]+$")


def validate_tunnel_url(raw: str | None) -> str:
    """Accept only clean https:// origin URLs without credentials, paths, query strings, or control chars."""
    if raw is None:
        return ""
    if not isinstance(raw, str):
        raise ValueError("Invalid HTTPS tunnel URL")
    if any(ord(ch) < 32 or 0x7F <= ord(ch) <= 0x9F or ch in ("\u2028", "\u2029", "\\") for ch in raw):
        raise ValueError("Invalid HTTPS tunnel URL")
    cleaned = raw.strip().rstrip("/")
    if not cleaned:
        return ""
    if "?" in cleaned or "#" in cleaned or any(ch.isspace() for ch in cleaned):
        raise ValueError("Invalid HTTPS tunnel URL")
    try:
        parsed = urllib.parse.urlsplit(cleaned)
        port = parsed.port
    except ValueError as exc:
        raise ValueError("Invalid HTTPS tunnel URL") from exc
    if port is not None and not (1 <= port <= 65535):
        raise ValueError("Invalid HTTPS tunnel URL port")
    if (
        parsed.scheme.lower() != "https"
        or not parsed.hostname
        or parsed.username is not None
        or parsed.password is not None
        or parsed.path
        or parsed.query
        or parsed.fragment
    ):
        raise ValueError("Invalid HTTPS tunnel URL")
    host = parsed.hostname.lower()
    if ":" in host and not host.startswith("["):
        host = f"[{host}]"
    port_suffix = f":{port}" if port is not None and port != 443 else ""
    return f"https://{host}{port_suffix}"


def validate_relay_url(raw: str | None) -> str:
    """Validate and normalize an HTTPS-only rendezvous relay origin URL."""
    cleaned = validate_tunnel_url(raw)
    if not cleaned:
        raise ValueError("Relay URL must be a valid https:// origin")
    return cleaned


def _validate_positive_timeout_s(raw: int | float, label: str, *, max_s: float | None = None) -> float:
    if isinstance(raw, bool) or not isinstance(raw, (int, float)):
        raise ValueError(f"Beacon {label} must be a positive finite number")
    try:
        val = float(raw)
    except OverflowError as exc:
        raise ValueError(f"Beacon {label} must be a positive finite number") from exc
    if not math.isfinite(val) or val <= 0.0:
        raise ValueError(f"Beacon {label} must be a positive finite number")
    if max_s is not None and val > max_s:
        raise ValueError(f"Beacon {label} exceeds maximum {max_s}s")
    return val


def validate_beacon_interval_s(raw: int | float) -> float:
    """Validate bounded CVRB1 beacon refresh interval (60s..72h)."""
    val = _validate_positive_timeout_s(raw, "refresh interval")
    if val < MIN_BEACON_REFRESH_INTERVAL_S or val > MAX_BEACON_REFRESH_INTERVAL_S:
        raise ValueError(
            f"Beacon refresh interval must be between {MIN_BEACON_REFRESH_INTERVAL_S}s "
            f"and {MAX_BEACON_REFRESH_INTERVAL_S}s"
        )
    return val


def _normalize_pin(spki_pin_hex: str) -> str:
    pin = (spki_pin_hex or "").strip().lower()
    if not _PIN_HEX_RE.fullmatch(pin):
        raise ValueError("SPKI pin must be 64 hex characters")
    return pin


def _validate_token_bytes(token: str) -> bytes:
    if not isinstance(token, str) or len(token) < 16:
        raise ValueError("Token must be at least 16 characters")
    return token.encode("utf-8")


def _hmac_sha256(key: bytes, msg: bytes) -> bytes:
    return hmac.new(key, msg, hashlib.sha256).digest()


def derive_beacon_topic(token: str, spki_pin_hex: str) -> str:
    """Return opaque deterministic relay topic: cvr-<32 lowercase hex>."""
    token_bytes = _validate_token_bytes(token)
    pin = _normalize_pin(spki_pin_hex)
    digest = _hmac_sha256(token_bytes, f"chaos-vr-beacon-topic-v1|{pin}".encode("utf-8"))
    return f"cvr-{digest.hex()[:32]}"


def derive_beacon_keys(token: str, spki_pin_hex: str) -> tuple[bytes, bytes]:
    """Derive independent encryption and MAC keys via domain-separated HMAC-SHA256."""
    token_bytes = _validate_token_bytes(token)
    pin = _normalize_pin(spki_pin_hex)
    enc_key = _hmac_sha256(token_bytes, f"cvrb1-enc|{pin}".encode("utf-8"))
    mac_key = _hmac_sha256(token_bytes, f"cvrb1-mac|{pin}".encode("utf-8"))
    return enc_key, mac_key


def _ctr_xor(enc_key: bytes, iv: bytes, data: bytes) -> bytes:
    out = bytearray(len(data))
    offset = 0
    block_idx = 0
    while offset < len(data):
        keystream = _hmac_sha256(enc_key, iv + struct.pack(">I", block_idx))
        chunk_len = min(len(keystream), len(data) - offset)
        for i in range(chunk_len):
            out[offset + i] = data[offset + i] ^ keystream[i]
        offset += chunk_len
        block_idx += 1
    return bytes(out)


def _compute_tag(mac_key: bytes, pin: str, iv_hex: str, ct_hex: str) -> str:
    msg = f"{BEACON_VERSION}|{pin}|{iv_hex}|{ct_hex}".encode("utf-8")
    return _hmac_sha256(mac_key, msg).hex()


def encrypt_beacon(
    token: str,
    spki_pin_hex: str,
    tunnel_url: str,
    *,
    host: str = "",
    port: int = 8765,
    ts_ms: int | None = None,
    iv_bytes: bytes | None = None,
) -> str:
    """Encrypt and authenticate a CVRB1 beacon payload using Encrypt-then-MAC."""
    pin = _normalize_pin(spki_pin_hex)
    enc_key, mac_key = derive_beacon_keys(token, pin)
    clean_url = validate_tunnel_url(tunnel_url)
    if not clean_url:
        raise ValueError("Beacon tunnel_url must be a non-empty https:// origin")
    if isinstance(port, bool) or not isinstance(port, int) or not (1 <= port <= 65535):
        raise ValueError("Beacon port must be in 1..65535")
    if not isinstance(host, str):
        raise ValueError("Beacon host must be a string")
    if ts_ms is None:
        eff_ts = int(time.time() * 1000)
    else:
        if isinstance(ts_ms, bool) or not isinstance(ts_ms, int):
            raise ValueError("Beacon ts_ms must be an integer")
        eff_ts = ts_ms
    if iv_bytes is None:
        iv = secrets.token_bytes(16)
    else:
        if len(iv_bytes) != 16:
            raise ValueError("Beacon IV must be exactly 16 bytes")
        iv = bytes(iv_bytes)

    plaintext = json.dumps(
        {"url": clean_url, "ts": eff_ts, "host": host, "port": port},
        separators=(",", ":"),
        ensure_ascii=True,
    ).encode("utf-8")
    iv_hex = iv.hex()
    ct_hex = _ctr_xor(enc_key, iv, plaintext).hex()
    if len(ct_hex) > _BEACON_MAX_CT_HEX_LEN:
        raise ValueError("Beacon payload exceeds maximum size")
    tag_hex = _compute_tag(mac_key, pin, iv_hex, ct_hex)
    return f"{BEACON_VERSION}:{iv_hex}:{ct_hex}:{tag_hex}"


def decrypt_beacon(
    wire: str,
    token: str,
    spki_pin_hex: str,
    *,
    now_ms: int | None = None,
) -> dict[str, object] | None:
    """Verify tag in constant time before decrypting and validating a CVRB1 beacon."""
    if not isinstance(wire, str):
        return None
    parts = wire.strip().split(":")
    if len(parts) != 4:
        return None
    ver, iv_hex, ct_hex, tag_hex = parts
    if ver != BEACON_VERSION:
        return None
    if len(iv_hex) != 32 or not _LOWER_HEX_RE.fullmatch(iv_hex):
        return None
    if (
        len(ct_hex) < 2
        or len(ct_hex) > _BEACON_MAX_CT_HEX_LEN
        or len(ct_hex) % 2 != 0
        or not _LOWER_HEX_RE.fullmatch(ct_hex)
    ):
        return None
    if len(tag_hex) != 64 or not _LOWER_HEX_RE.fullmatch(tag_hex):
        return None

    try:
        pin = _normalize_pin(spki_pin_hex)
        enc_key, mac_key = derive_beacon_keys(token, pin)
    except ValueError:
        return None

    expected_tag = _compute_tag(mac_key, pin, iv_hex, ct_hex)
    if not hmac.compare_digest(expected_tag, tag_hex):
        return None

    try:
        plaintext = _ctr_xor(enc_key, bytes.fromhex(iv_hex), bytes.fromhex(ct_hex))
        payload = json.loads(plaintext.decode("utf-8"))
    except (ValueError, UnicodeDecodeError):
        return None
    if not isinstance(payload, dict):
        return None

    raw_url = payload.get("url")
    ts = payload.get("ts")
    host = payload.get("host")
    port = payload.get("port")
    if not isinstance(raw_url, str):
        return None
    try:
        clean_url = validate_tunnel_url(raw_url)
    except ValueError:
        return None
    if not clean_url:
        return None
    if isinstance(ts, bool) or not isinstance(ts, int):
        return None
    eff_now = int(time.time() * 1000) if now_ms is None else now_ms
    if eff_now - ts > BEACON_MAX_AGE_MS or ts - eff_now > BEACON_MAX_FUTURE_SKEW_MS:
        return None
    if not isinstance(host, str):
        return None
    if isinstance(port, bool) or not isinstance(port, int) or not (1 <= port <= 65535):
        return None

    return {"url": clean_url, "ts": ts, "host": host, "port": port}


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    def redirect_request(  # type: ignore[override]
        self,
        req: urllib.request.Request,
        fp: object,
        code: int,
        msg: str,
        headers: object,
        newurl: str,
    ) -> urllib.request.Request | None:
        return None


def _build_default_opener() -> urllib.request.OpenerDirector:
    ctx = ssl.create_default_context()
    ctx.minimum_version = ssl.TLSVersion.TLSv1_2
    return urllib.request.build_opener(
        urllib.request.HTTPSHandler(context=ctx),
        _NoRedirectHandler(),
    )


def _read_bounded(resp: object, max_bytes: int = BEACON_MAX_RESPONSE_BYTES) -> bytes:
    buf = bytearray()
    while True:
        chunk = resp.read(min(16384, max_bytes + 1 - len(buf)))  # type: ignore[attr-defined]
        if not chunk:
            break
        buf.extend(chunk)
        if len(buf) > max_bytes:
            raise ValueError("Relay response exceeded size cap")
    return bytes(buf)


def publish_beacon(
    token: str,
    spki_pin_hex: str,
    tunnel_url: str,
    *,
    host: str = "",
    port: int = 8765,
    relay_url: str = DEFAULT_BEACON_RELAY_URL,
    timeout_s: float = BEACON_HTTP_TIMEOUT_S,
    opener: urllib.request.OpenerDirector | None = None,
    ts_ms: int | None = None,
    iv_bytes: bytes | None = None,
) -> tuple[bool, str]:
    """Publish an encrypted CVRB1 beacon to the HTTPS relay without leaking secrets."""
    clean_relay = validate_relay_url(relay_url)
    wire = encrypt_beacon(
        token,
        spki_pin_hex,
        tunnel_url,
        host=host,
        port=port,
        ts_ms=ts_ms,
        iv_bytes=iv_bytes,
    )
    topic = derive_beacon_topic(token, spki_pin_hex)
    req = urllib.request.Request(
        f"{clean_relay}/{topic}",
        data=wire.encode("utf-8"),
        method="POST",
        headers={
            "Content-Type": "text/plain",
            "User-Agent": "chaos-vr-companion/1",
        },
    )
    eff_opener = opener if opener is not None else _build_default_opener()
    try:
        with eff_opener.open(req, timeout=timeout_s) as resp:
            status = int(getattr(resp, "status", 0) or resp.getcode())
            _read_bounded(resp)
            if 200 <= status < 300:
                return True, f"beacon published (HTTP {status})"
            return False, f"beacon publish failed (HTTP {status})"
    except urllib.error.HTTPError as exc:
        return False, f"beacon publish failed (HTTP {exc.code})"
    except urllib.error.URLError as exc:
        return False, f"beacon publish failed ({type(exc.reason).__name__})"
    except (OSError, ValueError, ssl.SSLError) as exc:
        return False, f"beacon publish failed ({type(exc).__name__})"


class RendezvousBeaconPublisher:
    """Background daemon publisher that refreshes encrypted CVRB1 beacons every 90m with exponential backoff."""

    def __init__(
        self,
        token: str,
        spki_pin_hex: str,
        *,
        host: str = "",
        port: int = 8765,
        relay_url: str = DEFAULT_BEACON_RELAY_URL,
        interval_s: float = BEACON_PUBLISH_INTERVAL_S,
        failure_retry_s: float = BEACON_FAILURE_RETRY_S,
        max_failure_backoff_s: float = BEACON_MAX_FAILURE_BACKOFF_S,
        publish_fn: Callable[..., tuple[bool, str]] | None = None,
        on_event: Callable[[str], None] | None = None,
    ) -> None:
        self.relay_url = validate_relay_url(relay_url)
        self.token = token
        self.spki_pin_hex = _normalize_pin(spki_pin_hex)
        self.host = host
        self.port = port
        max_wait_s = float(MAX_BEACON_REFRESH_INTERVAL_S)
        self.interval_s = _validate_positive_timeout_s(interval_s, "interval_s", max_s=max_wait_s)
        self.failure_retry_s = _validate_positive_timeout_s(failure_retry_s, "failure_retry_s", max_s=max_wait_s)
        self.max_failure_backoff_s = _validate_positive_timeout_s(
            max_failure_backoff_s,
            "max_failure_backoff_s",
            max_s=max_wait_s,
        )
        self._publish_fn = publish_fn or publish_beacon
        self._on_event = on_event
        self._cond = threading.Condition()
        self._stopped = False
        self._target_url = ""
        self._dirty = False
        self._consecutive_failures = 0
        self._thread: threading.Thread | None = None

    def next_retry_delay_s(self) -> float:
        """Compute bounded exponential retry delay for consecutive transient publish failures."""
        if self._consecutive_failures <= 0:
            return self.interval_s
        cap = min(self.interval_s, self.max_failure_backoff_s)
        exponent = min(self._consecutive_failures - 1, 30)
        return min(cap, self.failure_retry_s * (2 ** exponent))

    def notify_tunnel_url(self, tunnel_url: str, *, force: bool = False) -> None:
        clean = validate_tunnel_url(tunnel_url)
        if not clean:
            return
        with self._cond:
            if self._stopped:
                return
            if (
                not force
                and clean == self._target_url
                and self._thread is not None
                and self._thread.is_alive()
            ):
                return
            self._target_url = clean
            self._dirty = True
            self._consecutive_failures = 0
            if self._thread is None or not self._thread.is_alive():
                self._thread = threading.Thread(
                    target=self._run,
                    name="cvr-beacon-publisher",
                    daemon=True,
                )
                self._thread.start()
            self._cond.notify_all()

    def clear_tunnel_url(self) -> None:
        """Clear target tunnel URL so dead tunnels are not rebroadcast during respawn."""
        with self._cond:
            self._target_url = ""
            self._dirty = False
            self._consecutive_failures = 0
            self._cond.notify_all()

    def _run(self) -> None:
        wait_s = self.interval_s
        while True:
            with self._cond:
                if self._stopped:
                    return
                if not self._dirty:
                    self._cond.wait(timeout=wait_s)
                if self._stopped:
                    return
                url = self._target_url
                self._dirty = False
            if not url:
                continue
            try:
                ok, msg = self._publish_fn(
                    self.token,
                    self.spki_pin_hex,
                    url,
                    host=self.host,
                    port=self.port,
                    relay_url=self.relay_url,
                )
            except Exception as exc:  # noqa: BLE001
                ok, msg = False, f"beacon publish failed ({type(exc).__name__})"
            with self._cond:
                if ok:
                    self._consecutive_failures = 0
                    wait_s = self.interval_s
                else:
                    self._consecutive_failures += 1
                    wait_s = self.next_retry_delay_s()
            if self._on_event is not None:
                self._on_event(msg)

    def stop(self, timeout_s: float = 1.0) -> None:
        with self._cond:
            self._stopped = True
            self._cond.notify_all()
            thread = self._thread
        if thread is not None and thread.is_alive() and thread is not threading.current_thread():
            thread.join(timeout=timeout_s)
