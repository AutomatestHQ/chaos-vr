# SPDX-License-Identifier: MIT
"""Pinned TLSv1.3 LAN companion media server for Chaos VR."""
from __future__ import annotations

import hashlib
import hmac
import ipaddress
import json
import os
import re
import secrets
import shutil
import socket
import ssl
import subprocess
import threading
import urllib.parse
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from .cvr3d_format import DEFAULT_MODEL_ID
from .pipeline import bake_video_gpu

SUPPORTED_VIDEO_EXTS: frozenset[str] = frozenset({
    ".mp4", ".mkv", ".webm", ".m4v", ".mov", ".avi", ".ts", ".m2ts",
    ".flv", ".3gp", ".wmv", ".mpg", ".mpeg", ".ogv",
})

CONTENT_TYPES: dict[str, str] = {
    ".mp4": "video/mp4",
    ".m4v": "video/mp4",
    ".mkv": "video/x-matroska",
    ".webm": "video/webm",
    ".mov": "video/quicktime",
    ".avi": "video/x-msvideo",
    ".ts": "video/mp2t",
    ".m2ts": "video/mp2t",
    ".flv": "video/x-flv",
    ".3gp": "video/3gpp",
    ".wmv": "video/x-ms-wmv",
    ".mpg": "video/mpeg",
    ".mpeg": "video/mpeg",
    ".ogv": "video/ogg",
}

STREAM_CHUNK_BYTES = 256 * 1024
DEFAULT_CERT_DIR = Path.home() / ".config" / "chaos-vr" / "companion-tls"
_SAFE_NAME_RE = re.compile(r"^[A-Za-z0-9._ -]+$")


def detect_stereo_mode(filename: str) -> str:
    """Classify 3D/spherical playback format from filename tags."""
    lower = filename.lower()
    has_360 = "360" in lower or "vr360" in lower
    has_180 = "vr180" in lower or "180x180" in lower or ".180." in lower or "_180_" in lower or "-180-" in lower
    has_hsbs = any(tok in lower for tok in ("hsbs", "half-sbs", "half_sbs", "h-sbs"))
    has_sbs = "sbs" in lower or "3d-sbs" in lower or "lr" in lower and ("3d" in lower or "360" in lower)
    has_hou = any(tok in lower for tok in ("hou", "htb", "half-ou", "half_ou", "half-tb", "half_tb"))
    has_ou = any(tok in lower for tok in ("over-under", "over_under", "top-bottom", "top_bottom", ".ou.", "_ou.", "-ou.", ".tb.", "_tb.", "-tb.", "3d-ou", "3d-tb"))
    has_anaglyph = "anaglyph" in lower or "red-cyan" in lower or "red_cyan" in lower
    has_flat = "flat2d" in lower or "flat-2d" in lower or "2d-flat" in lower or "2d_flat" in lower

    if has_360 and has_sbs:
        return "VR360_SBS"
    if has_360 and (has_ou or has_hou):
        return "VR360_OU"
    if has_360:
        return "VR360_MONO"
    if has_180:
        return "VR180_SBS"
    if has_hsbs:
        return "HALF_SBS"
    if has_sbs:
        return "FULL_SBS"
    if has_hou:
        return "HALF_OU"
    if has_ou:
        return "FULL_OU"
    if has_anaglyph:
        return "ANAGLYPH_RC"
    if has_flat:
        return "FLAT_2D"
    return "REALTIME_2D_TO_3D"


def detect_local_lan_ips() -> list[str]:
    """Return unique non-loopback IPv4 LAN addresses for certificate SANs."""
    ips: list[str] = []
    try:
        with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
            s.connect(("192.0.2.1", 80))
            cand = s.getsockname()[0]
            if cand and not cand.startswith("127."):
                ips.append(cand)
    except OSError:
        pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            addr = info[4][0]
            if addr and not addr.startswith("127.") and addr not in ips:
                ips.append(addr)
    except OSError:
        pass
    return ips


def _spki_sha256_hex(cert_path: Path) -> str:
    pub = subprocess.run(
        ["openssl", "x509", "-in", str(cert_path), "-pubkey", "-noout"],
        capture_output=True,
        check=True,
        timeout=15,
    )
    der = subprocess.run(
        ["openssl", "pkey", "-pubin", "-outform", "der"],
        input=pub.stdout,
        capture_output=True,
        check=True,
        timeout=15,
    )
    return hashlib.sha256(der.stdout).hexdigest()


def ensure_pinned_tls_cert(cert_dir: Path, san_ips: list[str] | None = None) -> tuple[Path, Path, str]:
    """Generate or reuse a persistent ECDSA P-256 CA:FALSE leaf TLS cert and return its SPKI SHA-256."""
    cert_dir = cert_dir.expanduser().resolve()
    cert_dir.mkdir(parents=True, exist_ok=True)
    os.chmod(cert_dir, 0o700)
    cert_path = cert_dir / "leaf-cert.pem"
    key_path = cert_dir / "leaf-key.pem"
    pin_path = cert_dir / "spki.sha256"

    if cert_path.is_file() and key_path.is_file():
        pin_hex = _spki_sha256_hex(cert_path)
        pin_path.write_text(pin_hex + "\n", encoding="utf-8")
        return cert_path, key_path, pin_hex

    san_entries = ["IP:127.0.0.1", "DNS:localhost"]
    for raw_ip in (san_ips or []):
        try:
            ipaddress.ip_address(raw_ip)
            entry = f"IP:{raw_ip}"
            if entry not in san_entries:
                san_entries.append(entry)
        except ValueError:
            continue

    ext_cfg = cert_dir / "leaf.ext"
    ext_cfg.write_text(
        "\n".join([
            "[req]",
            "distinguished_name = dn",
            "prompt = no",
            "x509_extensions = v3_leaf",
            "[dn]",
            "CN = Chaos VR Companion",
            "[v3_leaf]",
            "basicConstraints = critical,CA:FALSE",
            "keyUsage = critical,digitalSignature,keyEncipherment",
            "extendedKeyUsage = serverAuth",
            f"subjectAltName = {','.join(san_entries)}",
            "",
        ]),
        encoding="utf-8",
    )

    subprocess.run(
        [
            "openssl", "ecparam", "-name", "prime256v1", "-genkey", "-noout",
            "-out", str(key_path),
        ],
        capture_output=True,
        check=True,
        timeout=15,
    )
    os.chmod(key_path, 0o600)

    subprocess.run(
        [
            "openssl", "req", "-new", "-x509",
            "-key", str(key_path),
            "-out", str(cert_path),
            "-days", "825",
            "-sha256",
            "-config", str(ext_cfg),
            "-extensions", "v3_leaf",
        ],
        capture_output=True,
        check=True,
        timeout=15,
    )
    os.chmod(cert_path, 0o644)
    pin_hex = _spki_sha256_hex(cert_path)
    pin_path.write_text(pin_hex + "\n", encoding="utf-8")
    try:
        ext_cfg.unlink()
    except OSError:
        pass
    return cert_path, key_path, pin_hex


def ensure_auth_token(cert_dir: Path) -> str:
    """Return a persistent 32-char hex bearer token stored with mode 0600."""
    cert_dir = cert_dir.expanduser().resolve()
    cert_dir.mkdir(parents=True, exist_ok=True)
    os.chmod(cert_dir, 0o700)
    token_path = cert_dir / "token.hex"
    if token_path.is_file():
        tok = token_path.read_text(encoding="utf-8").strip()
        if len(tok) >= 32:
            return tok
    tok = secrets.token_hex(16)
    token_path.write_text(tok + "\n", encoding="utf-8")
    os.chmod(token_path, 0o600)
    return tok


def build_pairing_uri(host: str, port: int, spki_sha256: str, token: str) -> str:
    """Build the QR/clipboard pairing URI consumed by Chaos VR Android."""
    params = urllib.parse.urlencode({
        "host": host,
        "port": str(port),
        "pin": spki_sha256,
        "token": token,
    })
    return f"chaosvr://pair?{params}"


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


class CompanionState:
    def __init__(self, movies_dir: Path, experiences_dir: Path, spki_sha256: str, token: str) -> None:
        self.movies_dir = movies_dir.expanduser().resolve()
        self.experiences_dir = experiences_dir.expanduser().resolve()
        self.movies_dir.mkdir(parents=True, exist_ok=True)
        self.experiences_dir.mkdir(parents=True, exist_ok=True)
        self.spki_sha256 = spki_sha256
        self.token = token
        self._lock = threading.Lock()
        self._sha_cache: dict[tuple[str, int, int], str] = {}
        self._enhance_jobs: dict[str, dict[str, object]] = {}

    def folder_for(self, kind: str) -> Path | None:
        if kind == "movies":
            return self.movies_dir
        if kind == "experiences":
            return self.experiences_dir
        return None

    def resolve_safe_file(self, kind: str, filename: str) -> Path | None:
        base = self.folder_for(kind)
        if base is None:
            return None
        decoded = urllib.parse.unquote(filename)
        if not decoded or "/" in decoded or "\\" in decoded or ".." in decoded or "\x00" in decoded:
            return None
        if decoded.startswith(".") or not _SAFE_NAME_RE.match(decoded):
            # Allow simple Unicode filenames only if strictly contained; reject control chars.
            if any(ord(ch) < 32 for ch in decoded):
                return None
        cand = (base / decoded).resolve()
        try:
            cand.relative_to(base)
        except ValueError:
            return None
        if not cand.is_file() or cand.suffix.lower() not in SUPPORTED_VIDEO_EXTS:
            return None
        return cand

    def _cached_sha(self, path: Path) -> str:
        st = path.stat()
        key = (str(path), st.st_mtime_ns, st.st_size)
        with self._lock:
            hit = self._sha_cache.get(key)
        if hit:
            return hit
        digest = _sha256_file(path)
        with self._lock:
            self._sha_cache[key] = digest
        return digest

    def _read_meta(self, path: Path) -> dict[str, object]:
        meta_path = path.with_suffix(".meta.json")
        if meta_path.is_file():
            try:
                return json.loads(meta_path.read_text(encoding="utf-8"))
            except (OSError, json.JSONDecodeError):
                return {}
        return {}

    def _list_dir(self, kind: str) -> list[dict[str, object]]:
        base = self.folder_for(kind)
        if base is None or not base.is_dir():
            return []
        items: list[dict[str, object]] = []
        for path in sorted(base.iterdir(), key=lambda p: p.name.lower()):
            if not path.is_file() or path.name.startswith("."):
                continue
            ext = path.suffix.lower()
            if ext not in SUPPORTED_VIDEO_EXTS:
                continue
            meta = self._read_meta(path)
            st = path.stat()
            stem = path.stem
            clean_title = str(meta.get("title") or stem.replace("_", " ").replace("-", " ").replace(".", " ").strip())
            stereo_mode = str(meta.get("stereo_mode") or detect_stereo_mode(path.name))
            item_id = str(meta.get("id") or stem)
            audio_channels = int(meta.get("audio_channels") or 0)
            enhanced = bool(meta.get("enhanced") or path.with_suffix(".cvr3d").is_file() or ".sbs." in path.name.lower())
            sha_val = str(meta.get("sha256") or "")
            if not sha_val and st.st_size <= 64 * 1024 * 1024:
                sha_val = self._cached_sha(path)
            encoded_name = urllib.parse.quote(path.name, safe="")
            items.append({
                "id": item_id,
                "filename": path.name,
                "title": clean_title,
                "kind": kind,
                "extension": ext.lstrip("."),
                "size_bytes": st.st_size,
                "stereo_mode": stereo_mode,
                "enhanced": enhanced,
                "audio_channels": audio_channels,
                "stream_path": f"/api/v1/media/{kind}/{encoded_name}",
                "download_path": f"/api/v1/media/{kind}/{encoded_name}",
                "sha256": sha_val,
            })
        return items

    def catalog(self) -> dict[str, object]:
        return {
            "movies": self._list_dir("movies"),
            "experiences": self._list_dir("experiences"),
        }

    def enqueue_enhance(self, kind: str, target: Path) -> dict[str, object]:
        job_key = f"{kind}/{target.name}"
        with self._lock:
            existing = self._enhance_jobs.get(job_key)
            if existing and existing.get("status") == "running":
                return dict(existing)
            job = {
                "job": job_key,
                "status": "running",
                "model_id": DEFAULT_MODEL_ID,
            }
            self._enhance_jobs[job_key] = job

        def _worker() -> None:
            sbs_out = target.with_name(f"{target.stem}.sbs.mp4")
            try:
                bake_video_gpu(
                    input_path=target,
                    sbs_out_path=sbs_out,
                    parallax_deg=1.0,
                    backend="auto",
                    upscale="sgsr",
                    interpolate_fps=60.0,
                    device="auto",
                    preserve_surround=True,
                )
                with self._lock:
                    self._enhance_jobs[job_key] = {
                        "job": job_key,
                        "status": "done",
                        "output": sbs_out.name,
                    }
            except Exception as exc:
                with self._lock:
                    self._enhance_jobs[job_key] = {
                        "job": job_key,
                        "status": "failed",
                        "error": str(exc),
                    }

        threading.Thread(target=_worker, name=f"enhance-{target.stem}", daemon=True).start()
        return dict(job)


def _make_handler(state: CompanionState) -> type[BaseHTTPRequestHandler]:
    class CompanionRequestHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, format: str, *args: object) -> None:
            return

        def _is_authorized(self, query: dict[str, list[str]]) -> bool:
            header_tok = self.headers.get("X-ChaosVR-Token", "").strip()
            query_tok = (query.get("token") or [""])[0].strip()
            candidate = header_tok or query_tok
            return bool(candidate) and hmac.compare_digest(candidate, state.token)

        def _send_json(self, code: int, payload: dict[str, object]) -> None:
            raw = json.dumps(payload).encode("utf-8")
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            if self.command != "HEAD":
                self.wfile.write(raw)

        def _handle_media(self, kind: str, filename: str) -> None:
            if ".." in urllib.parse.unquote(filename):
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "forbidden_path"})
                return
            target = state.resolve_safe_file(kind, filename)
            if target is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "media_not_found"})
                return
            file_size = target.stat().st_size
            ctype = CONTENT_TYPES.get(target.suffix.lower(), "application/octet-stream")
            range_hdr = self.headers.get("Range")
            start = 0
            end = max(0, file_size - 1)
            status = HTTPStatus.OK

            if range_hdr and range_hdr.startswith("bytes="):
                spec = range_hdr[len("bytes="):].split(",", 1)[0].strip()
                if "-" not in spec:
                    self._send_json(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE, {"error": "bad_range"})
                    return
                lo_s, hi_s = spec.split("-", 1)
                try:
                    if lo_s == "":
                        suffix_len = int(hi_s)
                        start = max(0, file_size - suffix_len)
                        end = max(0, file_size - 1)
                    else:
                        start = int(lo_s)
                        end = int(hi_s) if hi_s else max(0, file_size - 1)
                except ValueError:
                    self._send_json(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE, {"error": "bad_range"})
                    return
                if start < 0 or start >= file_size or end < start:
                    self.send_response(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                    self.send_header("Content-Range", f"bytes */{file_size}")
                    self.send_header("Content-Length", "0")
                    self.end_headers()
                    return
                end = min(end, file_size - 1)
                status = HTTPStatus.PARTIAL_CONTENT

            length = (end - start + 1) if file_size > 0 else 0
            self.send_response(status)
            self.send_header("Content-Type", ctype)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(length))
            if status == HTTPStatus.PARTIAL_CONTENT:
                self.send_header("Content-Range", f"bytes {start}-{end}/{file_size}")
            self.end_headers()
            if self.command == "HEAD" or length == 0:
                return
            remaining = length
            with target.open("rb") as fh:
                fh.seek(start)
                while remaining > 0:
                    chunk = fh.read(min(STREAM_CHUNK_BYTES, remaining))
                    if not chunk:
                        break
                    try:
                        self.wfile.write(chunk)
                    except (BrokenPipeError, ConnectionResetError):
                        break
                    remaining -= len(chunk)

        def do_HEAD(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            query = urllib.parse.parse_qs(parsed.query)
            if not self._is_authorized(query):
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return
            parts = [p for p in parsed.path.split("/") if p]
            if len(parts) == 5 and parts[:3] == ["api", "v1", "media"]:
                self._handle_media(parts[3], parts[4])
                return
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found"})

        def do_GET(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            query = urllib.parse.parse_qs(parsed.query)
            if not self._is_authorized(query):
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return
            if parsed.path == "/api/v1/health":
                cat = state.catalog()
                self._send_json(HTTPStatus.OK, {
                    "status": "ok",
                    "version": "1.1.0",
                    "spki_sha256": state.spki_sha256,
                    "movies_count": len(cat["movies"]),
                    "experiences_count": len(cat["experiences"]),
                })
                return
            if parsed.path == "/api/v1/catalog":
                self._send_json(HTTPStatus.OK, state.catalog())
                return
            parts = [p for p in parsed.path.split("/") if p]
            if len(parts) == 5 and parts[:3] == ["api", "v1", "media"]:
                self._handle_media(parts[3], parts[4])
                return
            if ".." in urllib.parse.unquote(parsed.path):
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "forbidden_path"})
                return
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found"})

        def do_POST(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            query = urllib.parse.parse_qs(parsed.query)
            if not self._is_authorized(query):
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return
            parts = [p for p in parsed.path.split("/") if p]
            if len(parts) == 5 and parts[:3] == ["api", "v1", "enhance"]:
                target = state.resolve_safe_file(parts[3], parts[4])
                if target is None:
                    self._send_json(HTTPStatus.NOT_FOUND, {"error": "media_not_found"})
                    return
                receipt = state.enqueue_enhance(parts[3], target)
                self._send_json(HTTPStatus.ACCEPTED, receipt)
                return
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found"})

    return CompanionRequestHandler


class CompanionServer:
    """Thread-safe pinned TLSv1.3 HTTP media server for local companion LAN access."""

    def __init__(
        self,
        movies_dir: Path,
        experiences_dir: Path,
        host: str = "0.0.0.0",
        port: int = 8765,
        cert_dir: Path = DEFAULT_CERT_DIR,
    ) -> None:
        self.host = host
        self.cert_dir = cert_dir
        lan_ips = detect_local_lan_ips()
        self.cert_path, self.key_path, self.spki_sha256 = ensure_pinned_tls_cert(cert_dir, san_ips=lan_ips)
        self.token = ensure_auth_token(cert_dir)
        self.state = CompanionState(movies_dir, experiences_dir, self.spki_sha256, self.token)
        self.httpd = ThreadingHTTPServer((host, port), _make_handler(self.state))

        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.load_cert_chain(certfile=str(self.cert_path), keyfile=str(self.key_path))
        self.httpd.socket = ctx.wrap_socket(self.httpd.socket, server_side=True)
        self.port = int(self.httpd.server_address[1])
        self.primary_host = lan_ips[0] if lan_ips else "127.0.0.1"

    def pairing_uri(self, advertise_host: str | None = None) -> str:
        return build_pairing_uri(advertise_host or self.primary_host, self.port, self.spki_sha256, self.token)

    def serve_forever(self) -> None:
        self.httpd.serve_forever()

    def shutdown(self) -> None:
        self.httpd.shutdown()
        self.httpd.server_close()
