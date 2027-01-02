# SPDX-License-Identifier: MIT
"""Pinned TLSv1.3 LAN companion media server for Chaos VR."""
from __future__ import annotations

import errno
import hashlib
import hmac
import ipaddress
import json
import math
import os
import re
import secrets
import shutil
import socket
import ssl
import stat
import subprocess
import threading
import time
import urllib.parse
from collections import deque
from datetime import datetime, timezone
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path

from .cvr3d_format import DEFAULT_MODEL_ID
from .media_transcoder import (
    CONTENT_TYPES,
    HDR_TONEMAP_FILTER,
    MAX_START_S,
    SUPPORTED_VIDEO_EXTS,
    SubtitleTimeoutError,
    build_stream_ffmpeg_argv,
    extract_subtitle_webvtt,
    find_subtitle_sidecars,
    normalize_rotation_deg,
    plan_playback_strategy,
    probe_media_streams,
)
from .remote_play_relay import (
    MAX_INPUT_PAYLOAD_BYTES,
    MAX_STREAM_FRAMES,
    RemotePlayBridgeSession,
)
from .rendezvous_beacon import (
    BEACON_FAILURE_RETRY_S,
    BEACON_PUBLISH_INTERVAL_S,
    DEFAULT_BEACON_RELAY_URL,
    MAX_BEACON_REFRESH_INTERVAL_S,
    RendezvousBeaconPublisher,
    _validate_positive_timeout_s,
    validate_beacon_interval_s,
    validate_relay_url,
    validate_tunnel_url,
)
from .version_resolver import resolve_baker_version

STREAM_CHUNK_BYTES = 256 * 1024
MAX_CONCURRENT_STREAMS = 4
DEFAULT_CERT_DIR = Path.home() / ".config" / "chaos-vr" / "companion-tls"
DEFAULT_THUMBS_DIR = Path.home() / ".cache" / "chaos-vr" / "thumbs"
MAX_THUMB_BYTES = 512 * 1024
MAX_THUMB_CACHE_FILES = 128
MAX_SPL_DBA = 82.0
MIN_SPL_DBA = 50.0
DEFAULT_SENSITIVITY_DB_PER_MW = 100.0
COPILOT_REST_DURATION_S = 20.0
_MAX_COPILOT_SEQUENCE = (1 << 63) - 1
_MAX_COPILOT_ARG_LEN = 64
COPILOT_ALLOWLIST = frozenset({
    "media.transport",
    "audio.set_volume_cap",
    "safety.trigger_rest",
    "safety.end_session",
    "telemetry.get_status",
})
_COPILOT_ARGLESS_COMMANDS = frozenset({
    "safety.trigger_rest",
    "safety.end_session",
    "telemetry.get_status",
})
_COPILOT_TRANSPORT_ACTIONS = frozenset({"play", "pause", "stop"})


class CopilotConflictError(Exception):
    """Raised when a Dad Co-Pilot command fails replay or rest-sanctuary state checks."""


def _safe_finite_float(val: object) -> float | None:
    if isinstance(val, bool) or not isinstance(val, (int, float)):
        return None
    try:
        fval = float(val)
    except OverflowError:
        return None
    return fval if math.isfinite(fval) else None


def _sanitize_acoustic_bounds(
    sensitivity_db_per_mw: float = DEFAULT_SENSITIVITY_DB_PER_MW,
    max_spl_dba: float = MAX_SPL_DBA,
) -> tuple[float, float]:
    sf = _safe_finite_float(sensitivity_db_per_mw)
    safe_sens = max(70.0, min(125.0, sf)) if sf is not None else DEFAULT_SENSITIVITY_DB_PER_MW
    cf = _safe_finite_float(max_spl_dba)
    clamped_cap = max(MIN_SPL_DBA, min(MAX_SPL_DBA, cf)) if cf is not None else MAX_SPL_DBA
    return safe_sens, clamped_cap


def _overflow_safe_rms(clean: list[float]) -> float:
    if not clean:
        return 0.0
    max_abs = max(abs(v) for v in clean)
    if max_abs <= 0.0:
        return 0.0
    scaled_sq = sum((v / max_abs) ** 2 for v in clean)
    return max_abs * math.sqrt(scaled_sq / len(clean))


def estimate_spl_dba(
    samples: list[float] | tuple[float, ...],
    *,
    sensitivity_db_per_mw: float = DEFAULT_SENSITIVITY_DB_PER_MW,
) -> float:
    """Estimate acoustic output SPL in dBA matching AcousticSafetyBus (KidSafetySuite.kt)."""
    if not samples:
        return 0.0
    safe_sens, _ = _sanitize_acoustic_bounds(sensitivity_db_per_mw, MAX_SPL_DBA)
    clean = [v if (v := _safe_finite_float(s)) is not None else 0.0 for s in samples]
    rms = _overflow_safe_rms(clean)
    if rms <= 1e-9:
        return 0.0
    return max(0.0, safe_sens + 20.0 * math.log10(rms))


def limit_pcm_82_dba(
    samples: list[float] | tuple[float, ...],
    *,
    sensitivity_db_per_mw: float = DEFAULT_SENSITIVITY_DB_PER_MW,
    max_spl_dba: float = MAX_SPL_DBA,
) -> list[float]:
    """Enforce non-bypassable <= 82.0 dBA kid acoustic ceiling on PCM samples."""
    if not samples:
        return []
    safe_sens, clamped_cap = _sanitize_acoustic_bounds(sensitivity_db_per_mw, max_spl_dba)
    attenuation_db = max(0.0, safe_sens - clamped_cap)
    max_allowed = 10.0 ** (-attenuation_db / 20.0)
    clean = [v if (v := _safe_finite_float(s)) is not None else 0.0 for s in samples]
    rms = _overflow_safe_rms(clean)
    gain = (max_allowed / rms) if (rms > max_allowed and rms > 1e-9) else 1.0
    out: list[float] = []
    for val in clean:
        scaled = val * gain
        if not math.isfinite(scaled):
            out.append(0.0)
        elif scaled > max_allowed:
            out.append(max_allowed)
        elif scaled < -max_allowed:
            out.append(-max_allowed)
        else:
            out.append(scaled)
    return out


class DadCopilotSessionState:
    """Thread-safe Dad Co-Pilot control state with monotonic replay protection and <= 82.0 dBA cap."""

    def __init__(
        self,
        *,
        rest_duration_s: float = COPILOT_REST_DURATION_S,
        clock: object | None = None,
    ) -> None:
        self._lock = threading.Lock()
        self._paused = False
        self._transport_state = "playing"
        self._max_spl_dba = MAX_SPL_DBA
        self._rest_break_active = False
        self._rest_until_monotonic = 0.0
        rd = _safe_finite_float(rest_duration_s)
        self._rest_duration_s = rd if (rd is not None and rd >= 0.0) else COPILOT_REST_DURATION_S
        self._clock = clock if callable(clock) else time.monotonic
        self._session_ended = False
        self._last_sequence = 0
        self._last_command = ""

    def _refresh_rest_locked(self) -> None:
        if self._rest_break_active and not self._session_ended:
            if float(self._clock()) >= self._rest_until_monotonic:
                self._rest_break_active = False

    def status(self) -> dict[str, object]:
        with self._lock:
            self._refresh_rest_locked()
            return {
                "paused": self._paused,
                "transport_state": self._transport_state,
                "max_spl_dba": self._max_spl_dba,
                "rest_break_active": self._rest_break_active,
                "session_ended": self._session_ended,
                "sequence": self._last_sequence,
                "last_command": self._last_command,
                "coppa_egress_bytes": 0,
            }

    def apply_command(self, command: object, arg: object, sequence: object) -> dict[str, object]:
        if (
            isinstance(sequence, bool)
            or not isinstance(sequence, int)
            or sequence <= 0
            or sequence > _MAX_COPILOT_SEQUENCE
        ):
            raise ValueError("invalid_sequence")
        if not isinstance(command, str) or command not in COPILOT_ALLOWLIST:
            raise ValueError("command_not_allowlisted")
        if arg is None:
            arg_str = ""
        elif isinstance(arg, bool) or not isinstance(arg, (str, int, float)):
            raise ValueError("invalid_arg")
        else:
            arg_str = str(arg).strip()
        if len(arg_str) > _MAX_COPILOT_ARG_LEN:
            raise ValueError("arg_too_long")
        if command in _COPILOT_ARGLESS_COMMANDS and arg_str != "":
            raise ValueError("unexpected_arg")
        with self._lock:
            self._refresh_rest_locked()
            if sequence <= self._last_sequence:
                raise CopilotConflictError("replay_rejected")
            if command == "media.transport":
                if arg_str not in _COPILOT_TRANSPORT_ACTIONS:
                    raise ValueError("invalid_transport")
                if self._session_ended:
                    raise CopilotConflictError("session_ended")
                if self._rest_break_active:
                    raise CopilotConflictError("rest_sanctuary_locked")
                if arg_str == "pause":
                    self._paused = True
                    self._transport_state = "paused"
                elif arg_str == "play":
                    self._paused = False
                    self._transport_state = "playing"
                elif arg_str == "stop":
                    self._paused = False
                    self._transport_state = "stopped"
            elif command == "audio.set_volume_cap":
                if "_" in arg_str:
                    raise ValueError("invalid_cap")
                try:
                    dba = float(arg_str)
                except (ValueError, OverflowError) as exc:
                    raise ValueError("invalid_cap") from exc
                if not math.isfinite(dba) or dba < MIN_SPL_DBA or dba > MAX_SPL_DBA:
                    raise ValueError("volume_cap_exceeds_82_dba")
                self._max_spl_dba = dba
            elif command == "safety.trigger_rest":
                if self._session_ended:
                    raise CopilotConflictError("session_ended")
                self._rest_break_active = True
                self._rest_until_monotonic = float(self._clock()) + self._rest_duration_s
                self._paused = True
                self._transport_state = "paused"
            elif command == "safety.end_session":
                self._session_ended = True
                self._rest_break_active = False
                self._paused = True
                self._transport_state = "stopped"
            self._last_sequence = sequence
            self._last_command = f"{command}:{arg_str}" if arg_str else command
            return {
                "accepted": True,
                "command": command,
                "arg": arg_str,
                "paused": self._paused,
                "transport_state": self._transport_state,
                "max_spl_dba": self._max_spl_dba,
                "rest_break_active": self._rest_break_active,
                "session_ended": self._session_ended,
                "sequence": self._last_sequence,
                "last_command": self._last_command,
                "coppa_egress_bytes": 0,
            }
THUMB_FAIL_TTL_S = 60.0
MAX_TUNNEL_TOKEN_FILE_BYTES = 16 * 1024
TUNNEL_STATE_FILENAME = "cloudflared-tunnel.json"
TUNNEL_LOG_RING_MAXLEN = 40
ADOPTED_TUNNEL_POLL_INTERVAL_S = 5.0
_SAFE_NAME_RE = re.compile(r"^[A-Za-z0-9._ -]+$")
_TRYCLOUDFLARE_URL_RE = re.compile(
    r"https://(?!api\.)[a-zA-Z0-9]+(?:-[a-zA-Z0-9]+)+\.trycloudflare\.com"
)
_SBS_MODES: frozenset[str] = frozenset({"VR360_SBS", "VR180_SBS", "HALF_SBS", "FULL_SBS"})
_OU_MODES: frozenset[str] = frozenset({"VR360_OU", "HALF_OU", "FULL_OU"})


def thumbnail_crop_filter(
    stereo_mode: str,
    width: int = 480,
    height: int = 270,
    *,
    rotation_deg: int = 0,
    hdr_format: str = "",
) -> str:
    """Build an ffmpeg single-eye 16:9 crop+scale filter handling SBS/OU/rotation/HDR safely."""
    mode = (stereo_mode or "").strip().upper()
    parts: list[str] = []
    rot = normalize_rotation_deg(rotation_deg)
    if rot == 90:
        parts.append("transpose=1")
    elif rot == 270:
        parts.append("transpose=2")
    elif rot == 180:
        parts.append("transpose=2,transpose=2")
    if mode in _SBS_MODES:
        parts.append("crop=iw/2:ih:0:0")
    elif mode in _OU_MODES:
        parts.append("crop=iw:ih/2:0:0")
    if (hdr_format or "").strip().lower() in ("hdr10", "hlg", "dolby_vision"):
        parts.append(HDR_TONEMAP_FILTER)
    parts.append(f"scale={width}:{height}:force_original_aspect_ratio=increase,crop={width}:{height}")
    return ",".join(parts)


def _probe_duration_s(path: Path) -> float:
    ffprobe = shutil.which("ffprobe")
    if not ffprobe:
        return 0.0
    try:
        proc = subprocess.run(
            [
                ffprobe, "-v", "error",
                "-show_entries", "format=duration",
                "-of", "default=noprint_wrappers=1:nokey=1",
                str(path),
            ],
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
        if proc.returncode != 0:
            return 0.0
        val = float((proc.stdout or "").strip() or 0.0)
        return val if val > 0.0 else 0.0
    except (OSError, ValueError, subprocess.TimeoutExpired):
        return 0.0


def _is_live_cloudflared_pid(pid: int, local_port: int) -> bool:
    """Return True iff pid belongs to this UID, is alive, and runs cloudflared targeting local_port."""
    if isinstance(pid, bool) or not isinstance(pid, int) or pid <= 1:
        return False
    proc_dir = Path(f"/proc/{pid}")
    try:
        st = os.stat(proc_dir)
        if st.st_uid != os.getuid():
            return False
        os.kill(pid, 0)
        raw = (proc_dir / "cmdline").read_bytes()
    except OSError:
        return False
    try:
        stat_txt = (proc_dir / "stat").read_text(encoding="utf-8", errors="ignore")
        rparen = stat_txt.rfind(") ")
        proc_state = stat_txt[rparen + 2 : rparen + 3] if rparen >= 0 else ""
        if proc_state in ("", "Z", "X"):
            return False
    except OSError:
        return False
    argv = [part.decode("utf-8", errors="ignore") for part in raw.split(b"\x00") if part]
    if not argv or Path(argv[0]).name.lower() != "cloudflared":
        return False
    target = f"https://127.0.0.1:{local_port}"
    target_eq = f"--url={target}"
    for idx, tok in enumerate(argv):
        if tok == target_eq:
            return True
        if tok == "--url" and idx + 1 < len(argv) and argv[idx + 1] == target:
            return True
    return False
_TUNNEL_SECRET_PATTERNS: tuple[tuple[re.Pattern[str], str], ...] = (
    (
        re.compile(r"(?i)(TUNNEL_TOKEN|CHAOSVR_CLOUDFLARED_TOKEN|token|secret|password|api[_-]?key)\s*[:=]\s*['\"]?([^\s'\";,]+)"),
        r"\1=<REDACTED>",
    ),
    (re.compile(r"(?i)(--token|Bearer)\s+(\S+)"), r"\1 <REDACTED>"),
    (re.compile(r"eyJ[A-Za-z0-9_-]{8,}\.[A-Za-z0-9_.-]+"), "<REDACTED>"),
    (re.compile(r"(?<![A-Za-z0-9_+/-])eyJ[A-Za-z0-9_+/-]{24,}={0,2}(?![A-Za-z0-9_+/=-])"), "<REDACTED>"),
    (re.compile(r"\b[0-9a-fA-F]{32,}\b"), "<REDACTED>"),
)


def redact_tunnel_output(line: str, secret_values: tuple[str, ...] = ()) -> str:
    """Strip control whitespace, redact token/credential substrings, and bound line length."""
    cleaned = " ".join(line.strip().split())
    for sec in secret_values:
        if sec and len(sec) >= 8:
            cleaned = cleaned.replace(sec, "<REDACTED>")
    for pat, repl in _TUNNEL_SECRET_PATTERNS:
        cleaned = pat.sub(repl, cleaned)
    if len(cleaned) > 512:
        cleaned = cleaned[:509] + "..."
    return cleaned


def compute_server_proof(token: str, spki_sha256: str, nonce: str, request_path: str) -> str:
    """Compute constant-time HMAC-SHA256 server identity proof for WAN/tunnel transport."""
    msg = f"chaos-vr-v1|{spki_sha256.strip().lower()}|{nonce}|{request_path}".encode("utf-8")
    return hmac.new(token.encode("utf-8"), msg, hashlib.sha256).hexdigest()


# Python 3.12 omits os.replace from os.supports_dir_fd while supporting src_dir_fd/dst_dir_fd.
_SUPPORTS_DIR_FD = (
    os.name == "posix"
    and os.open in os.supports_dir_fd
    and os.rename in os.supports_dir_fd
    and os.unlink in os.supports_dir_fd
    and os.lstat in os.supports_dir_fd
)


def _open_cert_dir_nofollow(cert_dir: Path, *, create: bool) -> tuple[Path, int]:
    raw_cdir = cert_dir.expanduser()
    if raw_cdir.is_symlink():
        raise OSError(errno.ELOOP, "Refusing symlink cert_dir", str(raw_cdir))
    if create:
        raw_cdir.mkdir(parents=True, exist_ok=True, mode=0o700)
    flags = (
        os.O_RDONLY
        | getattr(os, "O_DIRECTORY", 0)
        | getattr(os, "O_NOFOLLOW", 0)
        | getattr(os, "O_NONBLOCK", 0)
    )
    dir_fd = os.open(str(raw_cdir), flags)
    return raw_cdir, dir_fd


def read_tunnel_state(cert_dir: Path = DEFAULT_CERT_DIR) -> dict[str, object]:
    dir_fd: int | None = None
    fd: int | None = None
    read_flags = (
        os.O_RDONLY
        | getattr(os, "O_NOFOLLOW", 0)
        | getattr(os, "O_NONBLOCK", 0)
    )
    try:
        if _SUPPORTS_DIR_FD:
            _cdir, dir_fd = _open_cert_dir_nofollow(cert_dir, create=False)
            fd = os.open(TUNNEL_STATE_FILENAME, read_flags, dir_fd=dir_fd)
        else:
            raw_cdir = cert_dir.expanduser()
            if raw_cdir.is_symlink():
                return {}
            path = raw_cdir / TUNNEL_STATE_FILENAME
            if path.is_symlink():
                return {}
            fd = os.open(str(path), read_flags)
        if not stat.S_ISREG(os.fstat(fd).st_mode):
            return {}
        with os.fdopen(fd, "r", encoding="utf-8") as fh:
            fd = None
            data = json.load(fh)
        return data if isinstance(data, dict) else {}
    except (OSError, ValueError):
        return {}
    finally:
        if fd is not None:
            try:
                os.close(fd)
            except OSError:
                pass
        if dir_fd is not None:
            try:
                os.close(dir_fd)
            except OSError:
                pass


def _write_temp_fd_fsync(fd: int, raw: bytes) -> None:
    fd_owned = True
    try:
        fh = os.fdopen(fd, "wb")
        fd_owned = False
        with fh:
            if hasattr(os, "fchmod"):
                os.fchmod(fh.fileno(), 0o600)
            fh.write(raw)
            fh.flush()
            os.fsync(fh.fileno())
    finally:
        if fd_owned:
            try:
                os.close(fd)
            except OSError:
                pass


def write_tunnel_state(
    cert_dir: Path,
    tunnel_url: str,
    mode: str,
    *,
    ready: bool | None = None,
    last_event: str = "",
    pid: int | None = None,
) -> Path:
    eff_ready = bool(tunnel_url) if ready is None else bool(ready)
    payload: dict[str, object] = {
        "tunnel_url": tunnel_url,
        "mode": mode,
        "ready": eff_ready,
        "last_event": redact_tunnel_output(last_event) if last_event else "",
        "updated_utc": datetime.now(tz=timezone.utc).strftime("%Y-%m-%dT%H:%M:%SZ"),
    }
    if pid is not None and not isinstance(pid, bool) and pid > 1:
        payload["pid"] = int(pid)
    raw = (json.dumps(payload, indent=2) + "\n").encode("utf-8")
    tmp_name = f".{TUNNEL_STATE_FILENAME}.{os.getpid()}.{secrets.token_hex(4)}.tmp"
    tmp_flags = os.O_WRONLY | os.O_CREAT | os.O_EXCL | getattr(os, "O_NOFOLLOW", 0)

    if _SUPPORTS_DIR_FD:
        cdir, dir_fd = _open_cert_dir_nofollow(cert_dir, create=True)
        try:
            if hasattr(os, "fchmod"):
                os.fchmod(dir_fd, 0o700)
            path = cdir / TUNNEL_STATE_FILENAME
            try:
                target_st = os.lstat(TUNNEL_STATE_FILENAME, dir_fd=dir_fd)
            except FileNotFoundError:
                target_st = None
            if target_st is not None and not stat.S_ISREG(target_st.st_mode):
                err = errno.ELOOP if stat.S_ISLNK(target_st.st_mode) else errno.EINVAL
                raise OSError(err, "Refusing non-regular tunnel state target", str(path))
            fd = os.open(tmp_name, tmp_flags, 0o600, dir_fd=dir_fd)
            try:
                _write_temp_fd_fsync(fd, raw)
                os.replace(tmp_name, TUNNEL_STATE_FILENAME, src_dir_fd=dir_fd, dst_dir_fd=dir_fd)
                os.fsync(dir_fd)
            except BaseException:
                try:
                    os.unlink(tmp_name, dir_fd=dir_fd)
                except OSError:
                    pass
                raise
            return path
        finally:
            os.close(dir_fd)

    raw_cdir = cert_dir.expanduser()
    if raw_cdir.is_symlink():
        raise OSError(errno.ELOOP, "Refusing symlink cert_dir", str(raw_cdir))
    raw_cdir.mkdir(parents=True, exist_ok=True)
    if hasattr(os, "chmod"):
        try:
            os.chmod(raw_cdir, 0o700)
        except OSError:
            pass
    path = raw_cdir / TUNNEL_STATE_FILENAME
    try:
        target_st = os.lstat(path)
    except FileNotFoundError:
        target_st = None
    if target_st is not None and not stat.S_ISREG(target_st.st_mode):
        err = errno.ELOOP if stat.S_ISLNK(target_st.st_mode) else errno.EINVAL
        raise OSError(err, "Refusing non-regular tunnel state target", str(path))
    tmp_path = raw_cdir / tmp_name
    fd = os.open(str(tmp_path), tmp_flags, 0o600)
    try:
        _write_temp_fd_fsync(fd, raw)
        os.replace(str(tmp_path), str(path))
    except BaseException:
        try:
            os.unlink(str(tmp_path))
        except OSError:
            pass
        raise
    return path


def _validate_tunnel_token_value(raw: str, source_desc: str) -> str:
    tok = raw.strip()
    if len(tok) < 16:
        raise ValueError(f"Cloudflared token too short ({source_desc})")
    if any(not (33 <= ord(ch) <= 126) for ch in tok):
        raise ValueError(
            f"Cloudflared token must contain only printable ASCII non-whitespace characters ({source_desc})"
        )
    return tok


def _read_owner_token_file(token_file: Path) -> str:
    """Fail-closed reader for a 0600/0400 owner-only regular Named Tunnel token file (D1-A).

    Trust boundary: enforces leaf non-symlink via lstat + O_NOFOLLOW + post-open fstat
    (regular file, current UID, 0600/0400, <= 16 KiB) while preserving standard OS parent
    path resolution (e.g. /tmp -> /private/tmp on macOS).
    """
    if isinstance(token_file, str) and not token_file.strip():
        raise ValueError("Cloudflared token file path must not be empty")
    raw_path = Path(token_file).expanduser()
    if not str(raw_path).strip():
        raise ValueError("Cloudflared token file path must not be empty")
    try:
        lstat_res = os.lstat(raw_path)
    except FileNotFoundError:
        raise FileNotFoundError(f"Cloudflared token file not found: {raw_path}") from None
    if stat.S_ISLNK(lstat_res.st_mode):
        raise PermissionError(f"Refusing symlink cloudflared token file: {raw_path}")
    if not stat.S_ISREG(lstat_res.st_mode):
        raise PermissionError(f"Cloudflared token file must be a regular file: {raw_path}")
    if os.name == "posix":
        if lstat_res.st_uid != os.getuid():
            raise PermissionError(
                f"Cloudflared token file must be owned by current uid {os.getuid()} (got {lstat_res.st_uid}): {raw_path}"
            )
        mode_bits = stat.S_IMODE(lstat_res.st_mode)
        if mode_bits not in (0o600, 0o400):
            raise PermissionError(
                f"Cloudflared token file permissions too permissive (got {oct(mode_bits)}, require 0o600 or 0o400): {raw_path}"
            )
    open_flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0)
    try:
        fd = os.open(str(raw_path), open_flags)
    except OSError as exc:
        if exc.errno == errno.ELOOP:
            raise PermissionError(f"Refusing symlink cloudflared token file: {raw_path}") from exc
        raise
    try:
        fstat_res = os.fstat(fd)
        if not stat.S_ISREG(fstat_res.st_mode):
            raise PermissionError(f"Cloudflared token file must be a regular file: {raw_path}")
        if os.name == "posix":
            if fstat_res.st_uid != os.getuid():
                raise PermissionError(
                    f"Cloudflared token file must be owned by current uid {os.getuid()} (got {fstat_res.st_uid}): {raw_path}"
                )
            fmode_bits = stat.S_IMODE(fstat_res.st_mode)
            if fmode_bits not in (0o600, 0o400):
                raise PermissionError(
                    f"Cloudflared token file permissions too permissive (got {oct(fmode_bits)}, require 0o600 or 0o400): {raw_path}"
                )
        if fstat_res.st_size > MAX_TUNNEL_TOKEN_FILE_BYTES:
            raise ValueError(
                f"Cloudflared token file exceeds {MAX_TUNNEL_TOKEN_FILE_BYTES} bytes: {raw_path}"
            )
        chunks: list[bytes] = []
        total = 0
        while True:
            chunk = os.read(fd, 4096)
            if not chunk:
                break
            total += len(chunk)
            if total > MAX_TUNNEL_TOKEN_FILE_BYTES:
                raise ValueError(
                    f"Cloudflared token file exceeds {MAX_TUNNEL_TOKEN_FILE_BYTES} bytes: {raw_path}"
                )
            chunks.append(chunk)
    finally:
        os.close(fd)
    raw = b"".join(chunks).decode("utf-8")
    return _validate_tunnel_token_value(raw, str(raw_path))


class CloudflaredTunnelManager:
    """Supervises outbound cloudflared Quick Tunnel or zero-argv Named Tunnel (CWE-214)."""

    def __init__(
        self,
        local_port: int,
        cert_dir: Path = DEFAULT_CERT_DIR,
        *,
        quick_tunnel: bool = False,
        token_file: Path | None = None,
        named_tunnel_url: str = "",
        cloudflared_bin: str | None = None,
        beacon_enabled: bool = True,
        beacon_relay_url: str = DEFAULT_BEACON_RELAY_URL,
        beacon_interval_s: float = BEACON_PUBLISH_INTERVAL_S,
        beacon_failure_retry_s: float = BEACON_FAILURE_RETRY_S,
        beacon_publisher: RendezvousBeaconPublisher | None = None,
        adopted_poll_interval_s: float = ADOPTED_TUNNEL_POLL_INTERVAL_S,
    ) -> None:
        self.local_port = local_port
        self.cert_dir = cert_dir
        self.quick_tunnel = quick_tunnel
        self.token_file = token_file
        self.named_tunnel_url = validate_tunnel_url(named_tunnel_url) if named_tunnel_url else ""
        self.cloudflared_bin = cloudflared_bin or shutil.which("cloudflared") or "cloudflared"
        self.adopted_poll_interval_s = _validate_positive_timeout_s(
            adopted_poll_interval_s,
            "adopted_poll_interval_s",
            max_s=3600.0,
        )
        self.beacon_enabled = bool(beacon_enabled)
        self.beacon_relay_url = validate_relay_url(beacon_relay_url) if self.beacon_enabled else ""
        if self.beacon_enabled:
            self.beacon_interval_s = validate_beacon_interval_s(beacon_interval_s)
            self.beacon_failure_retry_s = _validate_positive_timeout_s(
                beacon_failure_retry_s,
                "beacon_failure_retry_s",
                max_s=float(MAX_BEACON_REFRESH_INTERVAL_S),
            )
        else:
            self.beacon_interval_s = float(BEACON_PUBLISH_INTERVAL_S)
            self.beacon_failure_retry_s = float(BEACON_FAILURE_RETRY_S)
        self._beacon_publisher: RendezvousBeaconPublisher | None = beacon_publisher
        self.tunnel_url = ""
        self.mode = "disabled"
        self._proc: subprocess.Popen[str] | None = None
        self._adopted_tunnel: bool = False
        self._adopted_pid: int | None = None
        self._watchdog_thread: threading.Thread | None = None
        self._stop_event = threading.Event()
        self._lock = threading.Lock()
        self._ready_event = threading.Event()
        self._output_ring: deque[str] = deque(maxlen=TUNNEL_LOG_RING_MAXLEN)
        self._last_event: str = ""
        self._active_token: str = ""

    def attach_beacon_publisher(self, publisher: RendezvousBeaconPublisher | None) -> None:
        with self._lock:
            self._beacon_publisher = publisher

    def _notify_beacon(self, url: str, *, force: bool = False) -> None:
        if not url or self._stop_event.is_set():
            return
        with self._lock:
            if self._stop_event.is_set():
                return
            publisher = self._beacon_publisher
            enabled = self.beacon_enabled
        if enabled and publisher is not None:
            publisher.notify_tunnel_url(url, force=force)

    def _clear_beacon_url(self) -> None:
        with self._lock:
            publisher = self._beacon_publisher
            enabled = self.beacon_enabled
        if enabled and publisher is not None:
            clear_fn = getattr(publisher, "clear_tunnel_url", None)
            if callable(clear_fn):
                clear_fn()

    def record_output_line(self, raw_line: str) -> str:
        with self._lock:
            sec = (self._active_token,) if self._active_token else ()
        redacted = redact_tunnel_output(raw_line, secret_values=sec)
        if redacted:
            with self._lock:
                self._output_ring.append(redacted)
                self._last_event = redacted
        return redacted

    def recent_output(self) -> list[str]:
        with self._lock:
            return list(self._output_ring)

    def diagnostics(self) -> dict[str, object]:
        with self._lock:
            adopted = self._adopted_tunnel
            adopted_pid = self._adopted_pid
        if adopted and adopted_pid is not None and not _is_live_cloudflared_pid(adopted_pid, self.local_port):
            stale_ev = f"adopted cloudflared tunnel pid={adopted_pid} exited"
            cleared = False
            with self._lock:
                if self._adopted_tunnel and self._adopted_pid == adopted_pid:
                    self._adopted_tunnel = False
                    self._adopted_pid = None
                    self.tunnel_url = ""
                    self.mode = "error"
                    self._ready_event.clear()
                    self._last_event = stale_ev
                    self._output_ring.append(stale_ev)
                    cleared = True
                    try:
                        write_tunnel_state(
                            self.cert_dir,
                            "",
                            "error",
                            ready=False,
                            last_event=stale_ev,
                        )
                    except OSError as exc:
                        err_ev = redact_tunnel_output(f"tunnel state write failed: {exc}")
                        self._last_event = err_ev
                        self._output_ring.append(err_ev)
            if cleared:
                self._clear_beacon_url()
        with self._lock:
            url = self.tunnel_url
            mode = self.mode
            last_ev = self._last_event
            ready = bool(self._ready_event.is_set() and url and mode not in ("disabled", "stopped", "error"))
            recent = list(self._output_ring)
        return {
            "tunnel_url": url,
            "tunnel_mode": mode,
            "tunnel_ready": ready,
            "tunnel_last_event": last_ev,
            "recent_events": recent,
        }

    def build_command_and_env(self) -> tuple[list[str], dict[str, str], str]:
        """Return (argv, env, mode) — never places tunnel tokens on argv."""
        env = dict(os.environ)
        env_tok_file = env.get("CHAOSVR_CLOUDFLARED_TOKEN_FILE", "").strip()
        env_tok = env.get("CHAOSVR_CLOUDFLARED_TOKEN", "").strip()
        eff_token_file = self.token_file if self.token_file is not None else (Path(env_tok_file) if env_tok_file else None)
        if eff_token_file is not None or env_tok:
            tok = (
                _read_owner_token_file(eff_token_file)
                if eff_token_file is not None
                else _validate_tunnel_token_value(env_tok, "CHAOSVR_CLOUDFLARED_TOKEN")
            )
            with self._lock:
                self._active_token = tok
            env["TUNNEL_TOKEN"] = tok
            env.pop("CHAOSVR_CLOUDFLARED_TOKEN", None)
            env.pop("CHAOSVR_CLOUDFLARED_TOKEN_FILE", None)
            cmd = [self.cloudflared_bin, "tunnel", "--no-autoupdate", "run"]
            return cmd, env, "named"
        if self.quick_tunnel:
            cmd = [
                self.cloudflared_bin,
                "tunnel",
                "--no-autoupdate",
                "--url",
                f"https://127.0.0.1:{self.local_port}",
                "--no-tls-verify",
            ]
            return cmd, env, "quick"
        if self.named_tunnel_url:
            return [], env, "static"
        return [], env, "disabled"

    def _try_adopt_live_quick_tunnel(self) -> str:
        saved = read_tunnel_state(self.cert_dir)
        saved_url = str(saved.get("tunnel_url", "")).strip()
        saved_pid = saved.get("pid")
        saved_mode = str(saved.get("mode", "")).strip()
        if saved_mode != "quick" or not saved_url or isinstance(saved_pid, bool) or not isinstance(saved_pid, int):
            return ""
        if not _TRYCLOUDFLARE_URL_RE.fullmatch(saved_url):
            return ""
        if not _is_live_cloudflared_pid(saved_pid, self.local_port):
            return ""
        ev = f"adopted live cloudflared tunnel pid={saved_pid}"
        with self._lock:
            if self._stop_event.is_set():
                return ""
            try:
                write_tunnel_state(
                    self.cert_dir,
                    saved_url,
                    "quick",
                    ready=True,
                    last_event=ev,
                    pid=saved_pid,
                )
            except OSError as exc:
                err_ev = redact_tunnel_output(f"tunnel state write failed: {exc}")
                self._last_event = err_ev
                self._output_ring.append(err_ev)
                return ""
            self.mode = "quick"
            self.tunnel_url = saved_url
            self._adopted_tunnel = True
            self._adopted_pid = saved_pid
            self._last_event = ev
            self._output_ring.append(ev)
            self._ready_event.set()
        return saved_url

    def start(self, timeout_s: float = 25.0) -> str:
        cmd, env, mode = self.build_command_and_env()
        if mode == "disabled":
            with self._lock:
                self.mode = "disabled"
                self._last_event = "disabled"
            return ""
        if mode == "static":
            ev = "static public url active"
            with self._lock:
                try:
                    write_tunnel_state(
                        self.cert_dir,
                        self.named_tunnel_url,
                        "static",
                        ready=True,
                        last_event=ev,
                    )
                except OSError as exc:
                    err_ev = redact_tunnel_output(f"tunnel state write failed: {exc}")
                    self.mode = "error"
                    self.tunnel_url = ""
                    self._adopted_tunnel = False
                    self._adopted_pid = None
                    self._last_event = err_ev
                    self._output_ring.append(err_ev)
                    return ""
                self.mode = "static"
                self.tunnel_url = self.named_tunnel_url
                self._adopted_tunnel = False
                self._adopted_pid = None
                self._last_event = ev
                self._output_ring.append(ev)
                self._ready_event.set()
            self._notify_beacon(self.tunnel_url, force=True)
            return self.tunnel_url
        if mode == "quick":
            adopted_url = self._try_adopt_live_quick_tunnel()
            if adopted_url:
                watchdog_to_start: threading.Thread | None = None
                active_url = ""
                stopped = False
                with self._lock:
                    stopped = self._stop_event.is_set()
                    if (
                        not stopped
                        and self._adopted_tunnel
                        and self._adopted_pid is not None
                        and self.tunnel_url == adopted_url
                    ):
                        active_url = adopted_url
                        if self._watchdog_thread is None or not self._watchdog_thread.is_alive():
                            watchdog_to_start = threading.Thread(
                                target=self._watch_adopted_and_supervise,
                                args=(self._adopted_pid, cmd, env, mode),
                                name="cloudflared-adopted-watchdog",
                                daemon=True,
                            )
                            self._watchdog_thread = watchdog_to_start
                if stopped:
                    return ""
                if active_url:
                    if watchdog_to_start is not None:
                        watchdog_to_start.start()
                    self._notify_beacon(active_url, force=True)
                    return active_url
        with self._lock:
            self._adopted_tunnel = False
            self._adopted_pid = None
            if mode == "quick":
                try:
                    write_tunnel_state(
                        self.cert_dir,
                        "",
                        mode,
                        ready=False,
                        last_event="quick tunnel starting",
                    )
                except OSError as exc:
                    err_ev = redact_tunnel_output(f"tunnel state write failed: {exc}")
                    self.mode = "error"
                    self.tunnel_url = ""
                    self._last_event = err_ev
                    self._output_ring.append(err_ev)
                    return ""
                self.mode = mode
                self.tunnel_url = ""
                self._last_event = "quick tunnel starting"
            else:
                self.mode = mode
        if mode == "named":
            with self._lock:
                try:
                    write_tunnel_state(
                        self.cert_dir,
                        self.named_tunnel_url,
                        mode,
                        ready=False,
                        last_event="named tunnel starting",
                    )
                except OSError as exc:
                    err_ev = redact_tunnel_output(f"tunnel state write failed: {exc}")
                    self.mode = "error"
                    self.tunnel_url = ""
                    self._last_event = err_ev
                    self._output_ring.append(err_ev)
                    return ""
                self.tunnel_url = self.named_tunnel_url
                self._last_event = "named tunnel starting"
        threading.Thread(
            target=self._supervise,
            args=(cmd, env, mode),
            name="cloudflared-tunnel",
            daemon=True,
        ).start()
        self._ready_event.wait(timeout=timeout_s)
        return self.tunnel_url

    @staticmethod
    def _terminate_proc(proc: subprocess.Popen[str] | None) -> None:
        if proc is not None and proc.poll() is None:
            proc.terminate()
            try:
                proc.wait(timeout=5)
            except subprocess.TimeoutExpired:
                proc.kill()
                try:
                    proc.wait(timeout=5)
                except subprocess.TimeoutExpired:
                    pass

    def _watch_adopted_and_supervise(
        self,
        adopted_pid: int,
        cmd: list[str],
        env: dict[str, str],
        mode: str,
    ) -> None:
        """Monitor an adopted cloudflared PID and respawn via _supervise if it exits."""
        while not self._stop_event.is_set():
            if self._stop_event.wait(timeout=self.adopted_poll_interval_s):
                return
            if _is_live_cloudflared_pid(adopted_pid, self.local_port):
                continue
            ev = f"adopted cloudflared tunnel pid={adopted_pid} exited; respawning"
            with self._lock:
                if self._stop_event.is_set():
                    return
                self._adopted_tunnel = False
                self._adopted_pid = None
                self.tunnel_url = ""
                self.mode = mode
                self._ready_event.clear()
                self._last_event = ev
                self._output_ring.append(ev)
                try:
                    write_tunnel_state(
                        self.cert_dir,
                        "",
                        mode,
                        ready=False,
                        last_event=ev,
                    )
                except OSError as exc:
                    err_ev = redact_tunnel_output(f"tunnel state write failed: {exc}")
                    self._last_event = err_ev
                    self._output_ring.append(err_ev)
            self._clear_beacon_url()
            self._supervise(cmd, env, mode)
            return

    def _supervise(self, cmd: list[str], env: dict[str, str], mode: str) -> None:
        backoff = 2.0
        while not self._stop_event.is_set():
            try:
                proc = subprocess.Popen(
                    cmd,
                    env=env,
                    stdout=subprocess.PIPE,
                    stderr=subprocess.STDOUT,
                    text=True,
                    bufsize=1,
                )
            except OSError as exc:
                ev = self.record_output_line(f"cloudflared spawn failed: {exc}")
                with self._lock:
                    if not self._stop_event.is_set():
                        self.mode = "error"
                        self.tunnel_url = ""
                        try:
                            write_tunnel_state(self.cert_dir, "", "error", ready=False, last_event=ev)
                        except OSError:
                            pass
                self._clear_beacon_url()
                self._ready_event.set()
                return
            with self._lock:
                if self._stop_event.is_set():
                    already_stopped = True
                else:
                    self._proc = proc
                    already_stopped = False
            if already_stopped:
                close_stdout = getattr(proc.stdout, "close", None)
                if callable(close_stdout):
                    try:
                        close_stdout()
                    except OSError:
                        pass
                self._terminate_proc(proc)
                return
            announced_in_proc = False
            try:
                if proc.stdout is not None:
                    for line in proc.stdout:
                        if self._stop_event.is_set():
                            break
                        redacted = self.record_output_line(line)
                        if mode == "quick":
                            m = _TRYCLOUDFLARE_URL_RE.search(line)
                            if m:
                                found = m.group(0)
                                should_notify = False
                                with self._lock:
                                    if self._stop_event.is_set():
                                        break
                                    changed = found != self.tunnel_url
                                    if changed or not announced_in_proc:
                                        try:
                                            write_tunnel_state(
                                                self.cert_dir,
                                                found,
                                                mode,
                                                ready=True,
                                                last_event=redacted,
                                                pid=proc.pid,
                                            )
                                        except OSError as exc:
                                            err_ev = redact_tunnel_output(f"tunnel state write failed: {exc}")
                                            self._last_event = err_ev
                                            self._output_ring.append(err_ev)
                                        else:
                                            self.tunnel_url = found
                                            self._ready_event.set()
                                            should_notify = True
                                            announced_in_proc = True
                                if should_notify:
                                    self._notify_beacon(found, force=True)
                        elif mode == "named" and "registered tunnel connection" in redacted.lower():
                            named_url = ""
                            should_notify = False
                            with self._lock:
                                if self._stop_event.is_set():
                                    break
                                cand_url = self.tunnel_url
                                try:
                                    write_tunnel_state(
                                        self.cert_dir,
                                        cand_url,
                                        mode,
                                        ready=bool(cand_url),
                                        last_event=redacted,
                                        pid=proc.pid,
                                    )
                                except OSError as exc:
                                    err_ev = redact_tunnel_output(f"tunnel state write failed: {exc}")
                                    self._last_event = err_ev
                                    self._output_ring.append(err_ev)
                                else:
                                    named_url = cand_url
                                    self._ready_event.set()
                                    should_notify = bool(named_url)
                            if should_notify:
                                self._notify_beacon(named_url, force=True)
                        if self._stop_event.is_set():
                            break
            finally:
                close_stdout = getattr(proc.stdout, "close", None)
                if callable(close_stdout):
                    try:
                        close_stdout()
                    except OSError:
                        pass
            rc = proc.wait()
            with self._lock:
                if self._proc is proc:
                    self._proc = None
                if self._stop_event.is_set():
                    break
            ev_exit = self.record_output_line(f"cloudflared exited with code {rc}; restarting")
            with self._lock:
                if self._stop_event.is_set():
                    break
                self._ready_event.clear()
                try:
                    write_tunnel_state(self.cert_dir, self.tunnel_url, mode, ready=False, last_event=ev_exit)
                except OSError:
                    pass
            self._clear_beacon_url()
            if self._stop_event.wait(timeout=min(backoff, 15.0)):
                break
            backoff *= 1.5

    def stop(self) -> None:
        self._stop_event.set()
        with self._lock:
            proc = self._proc
            adopted = self._adopted_tunnel
            beacon = self._beacon_publisher
            watchdog = self._watchdog_thread
            self._proc = None
            self._watchdog_thread = None
        if beacon is not None:
            beacon.stop()
        if adopted and proc is None:
            # Preserve an adopted live tunnel across companion restarts (KillMode=process).
            if watchdog is not None and watchdog.is_alive() and watchdog is not threading.current_thread():
                watchdog.join(timeout=1.0)
            with self._lock:
                self.mode = "detached"
                self._last_event = "detached from adopted tunnel"
                self._active_token = ""
                self._ready_event.clear()
            return
        self._terminate_proc(proc)
        if watchdog is not None and watchdog.is_alive() and watchdog is not threading.current_thread():
            watchdog.join(timeout=1.0)
        with self._lock:
            self.tunnel_url = ""
            self.mode = "stopped"
            self._last_event = "stopped"
            self._active_token = ""
            self._ready_event.clear()
            try:
                write_tunnel_state(self.cert_dir, "", "stopped", ready=False, last_event="stopped")
            except OSError:
                pass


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


def build_pairing_uri(
    host: str,
    port: int,
    spki_sha256: str,
    token: str,
    tunnel_url: str = "",
    relay_url: str = "",
) -> str:
    """Build the QR/clipboard pairing URI consumed by Chaos VR Android."""
    fields = {
        "host": host,
        "port": str(port),
        "pin": spki_sha256,
        "token": token,
    }
    clean_tunnel = validate_tunnel_url(tunnel_url) if tunnel_url else ""
    if clean_tunnel:
        fields["tunnel"] = clean_tunnel
    clean_relay = validate_relay_url(relay_url) if relay_url else ""
    if clean_relay:
        fields["relay"] = clean_relay
    return f"chaosvr://pair?{urllib.parse.urlencode(fields)}"


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


class CompanionState:
    def __init__(
        self,
        movies_dir: Path,
        experiences_dir: Path,
        spki_sha256: str,
        token: str,
        cert_dir: Path = DEFAULT_CERT_DIR,
        tunnel_manager: CloudflaredTunnelManager | None = None,
        thumbs_dir: Path = DEFAULT_THUMBS_DIR,
    ) -> None:
        self.movies_dir = movies_dir.expanduser().resolve()
        self.experiences_dir = experiences_dir.expanduser().resolve()
        self.thumbs_dir = thumbs_dir.expanduser().resolve()
        self.movies_dir.mkdir(parents=True, exist_ok=True)
        self.experiences_dir.mkdir(parents=True, exist_ok=True)
        self.thumbs_dir.mkdir(parents=True, exist_ok=True)
        try:
            os.chmod(self.thumbs_dir, 0o700)
        except OSError:
            pass
        self.spki_sha256 = spki_sha256
        self.token = token
        self.cert_dir = cert_dir
        self.tunnel_manager = tunnel_manager
        self._lock = threading.Lock()
        self._thumb_lock = threading.Lock()
        self._thumb_key_locks: dict[str, list[object]] = {}
        self._thumb_fail_until: dict[str, float] = {}
        self._sha_cache: dict[tuple[str, int, int], str] = {}
        self._enhance_jobs: dict[str, dict[str, object]] = {}
        self._stream_sem = threading.BoundedSemaphore(value=MAX_CONCURRENT_STREAMS)
        self.remote_play = RemotePlayBridgeSession()
        self.copilot = DadCopilotSessionState()

    def tunnel_diagnostics(self) -> dict[str, object]:
        mgr = self.tunnel_manager
        if mgr is not None:
            diag = mgr.diagnostics()
            return {
                "tunnel_url": str(diag.get("tunnel_url", "")),
                "tunnel_mode": str(diag.get("tunnel_mode", "disabled")),
                "tunnel_ready": bool(diag.get("tunnel_ready", False)),
                "tunnel_last_event": str(diag.get("tunnel_last_event", "")),
            }
        saved = read_tunnel_state(self.cert_dir)
        url = str(saved.get("tunnel_url", "")).strip()
        mode = str(saved.get("mode", "disabled")).strip() or "disabled"
        ready_raw = saved.get("ready", bool(url))
        ready = bool(ready_raw) and bool(url) and mode not in ("disabled", "stopped", "error")
        last_ev = str(saved.get("last_event", "")).strip()
        return {
            "tunnel_url": url,
            "tunnel_mode": mode,
            "tunnel_ready": ready,
            "tunnel_last_event": last_ev,
        }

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
        if not decoded or decoded.startswith(".") or "/" in decoded or "\\" in decoded or ".." in decoded or "\x00" in decoded:
            return None
        if not _SAFE_NAME_RE.match(decoded):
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
            if path.is_symlink() or not path.is_file() or path.name.startswith("."):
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
            probe = probe_media_streams(path)
            strategy = plan_playback_strategy(probe, requested_mode="auto")
            audio_tracks = list(probe.get("audio_tracks") or [])
            if audio_channels == 0 and audio_tracks and isinstance(audio_tracks[0], dict):
                audio_channels = int(audio_tracks[0].get("channels") or 0)
            embedded_subs = probe.get("subtitle_tracks") if isinstance(probe.get("subtitle_tracks"), list) else []
            subtitle_tracks: list[dict[str, object]] = []
            for tr in embedded_subs:
                if not isinstance(tr, dict):
                    continue
                tr_idx = int(tr.get("index") or 0)
                subtitle_tracks.append({
                    **tr,
                    "id": str(tr_idx),
                    "fetch_path": f"/api/v1/subtitle/{kind}/{encoded_name}/{tr_idx}",
                })
            for sc in find_subtitle_sidecars(path):
                sc_id = str(sc["id"])
                subtitle_tracks.append({
                    "index": len(subtitle_tracks),
                    "id": sc_id,
                    "filename": sc["filename"],
                    "codec": sc["format"],
                    "language": sc["language"],
                    "title": sc["filename"],
                    "default": False,
                    "source": "sidecar",
                    "fetch_path": f"/api/v1/subtitle/{kind}/{encoded_name}/{sc_id}",
                })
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
                "thumb_path": f"/api/v1/thumb/{kind}/{encoded_name}",
                "sha256": sha_val,
                "video_codec": str(probe.get("video_codec") or ""),
                "rotation_deg": int(probe.get("rotation_deg") or 0),
                "hdr_format": str(probe.get("hdr_format") or ""),
                "audio_tracks": audio_tracks,
                "subtitle_tracks": subtitle_tracks,
                "chapters": list(probe.get("chapters") or []),
                "recommended_mode": str(strategy["mode"]),
                "stream_remux_path": f"/api/v1/stream/{kind}/{encoded_name}?mode=remux",
                "stream_transcode_path": f"/api/v1/stream/{kind}/{encoded_name}?mode=transcode",
            })
        return items

    def _prune_thumb_cache(self) -> None:
        try:
            dated: list[tuple[float, Path]] = []
            for p in self.thumbs_dir.iterdir():
                if p.name.startswith(".") or p.suffix != ".jpg":
                    continue
                try:
                    if p.is_file():
                        dated.append((p.stat().st_mtime, p))
                except OSError:
                    continue
            if len(dated) <= MAX_THUMB_CACHE_FILES:
                return
            dated.sort(key=lambda item: item[0])
            for _, old in dated[: len(dated) - MAX_THUMB_CACHE_FILES]:
                try:
                    old.unlink()
                except OSError:
                    pass
        except OSError:
            pass

    def _record_thumb_failure(self, cache_key: str) -> None:
        now = time.monotonic()
        with self._thumb_lock:
            self._thumb_fail_until[cache_key] = now + THUMB_FAIL_TTL_S
            if len(self._thumb_fail_until) > MAX_THUMB_CACHE_FILES * 2:
                self._thumb_fail_until = {
                    k: v for k, v in self._thumb_fail_until.items() if v > now
                }
                while len(self._thumb_fail_until) > MAX_THUMB_CACHE_FILES * 2:
                    oldest_key = min(self._thumb_fail_until, key=self._thumb_fail_until.get)  # type: ignore[arg-type]
                    self._thumb_fail_until.pop(oldest_key, None)

    def get_or_create_thumbnail(self, kind: str, target: Path) -> Path | None:
        """Return a disk-cached 480x270 single-eye JPEG preview extracted via ffmpeg."""
        try:
            st = target.stat()
        except OSError:
            return None
        meta = self._read_meta(target)
        stereo = str(meta.get("stereo_mode") or detect_stereo_mode(target.name)).upper()
        probe = probe_media_streams(target)
        rot_deg = int(probe.get("rotation_deg") or 0)
        hdr_fmt = str(probe.get("hdr_format") or "")
        cache_key = hashlib.sha256(
            f"{kind}|{target.name}|{st.st_size}|{st.st_mtime_ns}|{stereo}|{rot_deg}|{hdr_fmt}".encode("utf-8")
        ).hexdigest()[:24]
        out_path = self.thumbs_dir / f"{cache_key}.jpg"
        try:
            if out_path.is_file() and 0 < out_path.stat().st_size <= MAX_THUMB_BYTES:
                return out_path
        except OSError:
            pass
        now = time.monotonic()
        with self._thumb_lock:
            fail_until = self._thumb_fail_until.get(cache_key, 0.0)
            if fail_until > now:
                return None
            if fail_until:
                self._thumb_fail_until.pop(cache_key, None)
        ffmpeg = shutil.which("ffmpeg")
        if not ffmpeg:
            self._record_thumb_failure(cache_key)
            return None
        with self._thumb_lock:
            entry = self._thumb_key_locks.get(cache_key)
            if entry is None:
                entry = [threading.Lock(), 0]
                self._thumb_key_locks[cache_key] = entry
            entry[1] = int(entry[1]) + 1  # type: ignore[arg-type]
            key_lock: threading.Lock = entry[0]  # type: ignore[assignment]
        try:
            with key_lock:
                try:
                    if out_path.is_file() and 0 < out_path.stat().st_size <= MAX_THUMB_BYTES:
                        return out_path
                except OSError:
                    pass
                with self._thumb_lock:
                    if self._thumb_fail_until.get(cache_key, 0.0) > time.monotonic():
                        return None
                vf = thumbnail_crop_filter(stereo, 480, 270, rotation_deg=rot_deg, hdr_format=hdr_fmt)
                dur = float(probe.get("duration_s") or 0.0) or _probe_duration_s(target)
                seek_candidates = [max(1.0, dur * 0.15)] if dur > 2.0 else [8.0, 0.0]
                if seek_candidates[0] > 0.0 and 0.0 not in seek_candidates:
                    seek_candidates.append(0.0)
                self.thumbs_dir.mkdir(parents=True, exist_ok=True)
                for seek_s in seek_candidates:
                    tmp_path = self.thumbs_dir / f".{cache_key}.{os.getpid()}.{secrets.token_hex(4)}.tmp.jpg"
                    try:
                        cmd = [
                            ffmpeg, "-y", "-nostdin", "-loglevel", "error",
                            "-ss", f"{seek_s:.2f}",
                        ]
                        if normalize_rotation_deg(rot_deg) in (90, 180, 270):
                            cmd.append("-noautorotate")
                        cmd += [
                            "-i", str(target),
                            "-frames:v", "1",
                            "-vf", vf,
                            "-q:v", "4",
                            str(tmp_path),
                        ]
                        proc = subprocess.run(
                            cmd,
                            capture_output=True,
                            timeout=20,
                            check=False,
                        )
                        if proc.returncode == 0 and tmp_path.is_file() and 0 < tmp_path.stat().st_size <= MAX_THUMB_BYTES:
                            os.replace(str(tmp_path), str(out_path))
                            self._prune_thumb_cache()
                            with self._thumb_lock:
                                self._thumb_fail_until.pop(cache_key, None)
                            return out_path
                    except (OSError, subprocess.TimeoutExpired):
                        pass
                    finally:
                        try:
                            if tmp_path.exists():
                                tmp_path.unlink()
                        except OSError:
                            pass
                self._record_thumb_failure(cache_key)
                return None
        finally:
            with self._thumb_lock:
                cur = self._thumb_key_locks.get(cache_key)
                if cur is not None:
                    cur[1] = int(cur[1]) - 1  # type: ignore[arg-type]
                    if int(cur[1]) <= 0:  # type: ignore[arg-type]
                        self._thumb_key_locks.pop(cache_key, None)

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
            try:
                from .library_manager import ChaosVrLibraryManager, DEFAULT_KEY_FILE

                key_file = (
                    self.cert_dir.expanduser().resolve() / "baker-hmac.key"
                    if self.cert_dir.expanduser().resolve() != DEFAULT_CERT_DIR.expanduser().resolve()
                    else DEFAULT_KEY_FILE
                )
                mgr = ChaosVrLibraryManager(
                    movies_dir=self.movies_dir,
                    experiences_dir=self.experiences_dir,
                    key_file=key_file,
                )
                if kind == "movies":
                    result = mgr.preprocess_movie(target.name)
                    sbs_path = Path(str(result["sbs_out"]))
                    sidecar_path = Path(str(result["sidecar_out"]))
                    with self._lock:
                        self._enhance_jobs[job_key] = {
                            "job": job_key,
                            "status": "done",
                            "output": sbs_path.name,
                            "sidecar": sidecar_path.name,
                            "meta": sbs_path.with_suffix(".meta.json").name,
                        }
                else:
                    meta = mgr.enhance_existing_experience(target.name)
                    with self._lock:
                        self._enhance_jobs[job_key] = {
                            "job": job_key,
                            "status": "done",
                            "output": str(meta.get("filename", target.name)),
                            "meta": target.with_suffix(".meta.json").name,
                        }
            except Exception as exc:
                with self._lock:
                    self._enhance_jobs[job_key] = {
                        "job": job_key,
                        "status": "failed",
                        "error": redact_tunnel_output(str(exc), secret_values=(self.token,)),
                    }

        threading.Thread(target=_worker, name=f"enhance-{target.stem}", daemon=True).start()
        return dict(job)


def _make_handler(state: CompanionState) -> type[BaseHTTPRequestHandler]:
    class CompanionRequestHandler(BaseHTTPRequestHandler):
        protocol_version = "HTTP/1.1"

        def log_message(self, format: str, *args: object) -> None:
            return

        def _is_authorized(self) -> bool:
            # Header-only token authentication (CWE-598: never accept bearer tokens in URL queries).
            header_tok = self.headers.get("X-ChaosVR-Token", "").strip()
            if header_tok and hmac.compare_digest(header_tok, state.token):
                return True
            auth_hdr = self.headers.get("Authorization", "").strip()
            if auth_hdr.lower().startswith("bearer "):
                bearer = auth_hdr[7:].strip()
                if bearer and hmac.compare_digest(bearer, state.token):
                    return True
            return False

        def _attach_server_proof(self, path_only: str) -> None:
            nonce = self.headers.get("X-ChaosVR-Nonce", "").strip()
            if nonce:
                proof = compute_server_proof(state.token, state.spki_sha256, nonce, path_only)
                self.send_header("X-ChaosVR-Server-Proof", proof)
                self.send_header("X-ChaosVR-SPKI", state.spki_sha256)

        def _write_bytes(self, data: bytes) -> bool:
            try:
                self.wfile.write(data)
                return True
            except (BrokenPipeError, ConnectionResetError, ssl.SSLError, OSError):
                self.close_connection = True
                return False

        def _send_json(self, code: int, payload: dict[str, object]) -> None:
            raw = json.dumps(payload).encode("utf-8")
            path_only = urllib.parse.urlsplit(self.path).path
            self.send_response(code)
            self.send_header("Content-Type", "application/json; charset=utf-8")
            self.send_header("Content-Length", str(len(raw)))
            self.send_header("Cache-Control", "no-store")
            if code < 400:
                self._attach_server_proof(path_only)
            self.end_headers()
            if self.command != "HEAD":
                self._write_bytes(raw)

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
            path_only = urllib.parse.urlsplit(self.path).path
            self.send_response(status)
            self.send_header("Content-Type", ctype)
            self.send_header("Accept-Ranges", "bytes")
            self.send_header("Content-Length", str(length))
            self._attach_server_proof(path_only)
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
                    if not self._write_bytes(chunk):
                        break
                    remaining -= len(chunk)

        def _handle_thumb(self, kind: str, filename: str) -> None:
            if ".." in urllib.parse.unquote(filename):
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "forbidden_path"})
                return
            target = state.resolve_safe_file(kind, filename)
            if target is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "media_not_found"})
                return
            thumb_path = state.get_or_create_thumbnail(kind, target)
            if thumb_path is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "thumbnail_unavailable"})
                return
            try:
                data = thumb_path.read_bytes()
            except OSError:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "thumbnail_unavailable"})
                return
            path_only = urllib.parse.urlsplit(self.path).path
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "image/jpeg")
            self.send_header("Cache-Control", "private, max-age=86400")
            self.send_header("Content-Length", str(len(data)))
            self._attach_server_proof(path_only)
            self.end_headers()
            if self.command != "HEAD":
                self._write_bytes(data)

        def _handle_stream(self, kind: str, filename: str, query: str) -> None:
            if ".." in urllib.parse.unquote(filename):
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "forbidden_path"})
                return
            target = state.resolve_safe_file(kind, filename)
            if target is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "media_not_found"})
                return
            params = urllib.parse.parse_qs(query, keep_blank_values=False)
            mode = (params.get("mode", ["auto"])[0] or "auto").strip().lower()
            tonemap = (params.get("tonemap", ["auto"])[0] or "auto").strip().lower()
            audio_index: int | None = None
            if "audio" in params:
                raw_audio = params["audio"][0].strip()
                if not re.fullmatch(r"\d+", raw_audio, flags=re.ASCII):
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_audio_index"})
                    return
                audio_index = int(raw_audio)
            start_s = 0.0
            if "start" in params:
                raw_start = params["start"][0].strip()
                try:
                    start_s = float(raw_start)
                except ValueError:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_start"})
                    return
                if not math.isfinite(start_s) or start_s < 0.0 or start_s > MAX_START_S:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_start"})
                    return
            probe = probe_media_streams(target)
            try:
                strategy = plan_playback_strategy(probe, requested_mode=mode)
            except ValueError as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                return
            if strategy["mode"] == "direct":
                self._handle_media(kind, filename)
                return
            try:
                argv = build_stream_ffmpeg_argv(
                    target,
                    strategy,
                    audio_index=audio_index,
                    tonemap=tonemap,
                    start_s=start_s,
                )
            except ValueError as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                return
            if not shutil.which("ffmpeg"):
                self._send_json(HTTPStatus.SERVICE_UNAVAILABLE, {"error": "ffmpeg_unavailable"})
                return
            path_only = urllib.parse.urlsplit(self.path).path
            if self.command == "HEAD":
                self.send_response(HTTPStatus.OK)
                self.send_header("Content-Type", "video/mp4")
                self.send_header("Cache-Control", "no-store")
                self._attach_server_proof(path_only)
                self.end_headers()
                return
            if not state._stream_sem.acquire(blocking=False):
                raw = json.dumps({"error": "too_many_streams"}).encode("utf-8")
                self.send_response(HTTPStatus.TOO_MANY_REQUESTS)
                self.send_header("Content-Type", "application/json; charset=utf-8")
                self.send_header("Content-Length", str(len(raw)))
                self.send_header("Cache-Control", "no-store")
                self.send_header("Retry-After", "2")
                self.end_headers()
                if self.command != "HEAD":
                    self._write_bytes(raw)
                return
            try:
                try:
                    proc = subprocess.Popen(
                        argv,
                        stdout=subprocess.PIPE,
                        stderr=subprocess.DEVNULL,
                    )
                except OSError:
                    self._send_json(HTTPStatus.SERVICE_UNAVAILABLE, {"error": "ffmpeg_spawn_failed"})
                    return
                try:
                    self.send_response(HTTPStatus.OK)
                    self.send_header("Content-Type", "video/mp4")
                    self.send_header("Cache-Control", "no-store")
                    self.send_header("Transfer-Encoding", "chunked")
                    self._attach_server_proof(path_only)
                    self.end_headers()
                    disconnected = False
                    if proc.stdout is not None:
                        read_fn = getattr(proc.stdout, "read1", proc.stdout.read)
                        while True:
                            chunk = read_fn(STREAM_CHUNK_BYTES)
                            if not chunk:
                                break
                            frame = f"{len(chunk):x}\r\n".encode("ascii") + chunk + b"\r\n"
                            if not self._write_bytes(frame):
                                disconnected = True
                                break
                    if not disconnected:
                        self._write_bytes(b"0\r\n\r\n")
                finally:
                    if proc.stdout is not None:
                        try:
                            proc.stdout.close()
                        except OSError:
                            pass
                    if proc.poll() is None:
                        proc.terminate()
                        try:
                            proc.wait(timeout=3)
                        except subprocess.TimeoutExpired:
                            proc.kill()
                            try:
                                proc.wait(timeout=3)
                            except subprocess.TimeoutExpired:
                                pass
                    else:
                        try:
                            proc.wait(timeout=1)
                        except subprocess.TimeoutExpired:
                            pass
            finally:
                state._stream_sem.release()

        def _handle_subtitle(self, kind: str, filename: str, track_ref: str) -> None:
            decoded_ref = urllib.parse.unquote(track_ref).strip()
            if ".." in urllib.parse.unquote(filename) or ".." in decoded_ref or "/" in decoded_ref or "\\" in decoded_ref:
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "forbidden_path"})
                return
            target = state.resolve_safe_file(kind, filename)
            if target is None:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "media_not_found"})
                return
            try:
                if re.fullmatch(r"\d+", decoded_ref, flags=re.ASCII):
                    idx = int(decoded_ref)
                    vtt_text = extract_subtitle_webvtt(target, track_index=idx)
                elif (m := re.fullmatch(r"sidecar-(\d+)", decoded_ref, flags=re.ASCII)):
                    sc_idx = int(m.group(1))
                    sidecars = find_subtitle_sidecars(target)
                    if sc_idx < 0 or sc_idx >= len(sidecars):
                        self._send_json(HTTPStatus.NOT_FOUND, {"error": "subtitle_not_found"})
                        return
                    sc_path = Path(str(sidecars[sc_idx]["path"]))
                    vtt_text = extract_subtitle_webvtt(target, sidecar_path=sc_path)
                else:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_subtitle_track"})
                    return
            except FileNotFoundError:
                self._send_json(HTTPStatus.NOT_FOUND, {"error": "subtitle_not_found"})
                return
            except ValueError as exc:
                self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                return
            except SubtitleTimeoutError:
                self._send_json(HTTPStatus.GATEWAY_TIMEOUT, {"error": "subtitle_timeout"})
                return
            except RuntimeError as exc:
                if "timed out" in str(exc).lower():
                    self._send_json(HTTPStatus.GATEWAY_TIMEOUT, {"error": "subtitle_timeout"})
                else:
                    self._send_json(HTTPStatus.NOT_FOUND, {"error": "subtitle_unavailable"})
                return
            raw = vtt_text.encode("utf-8")
            path_only = urllib.parse.urlsplit(self.path).path
            self.send_response(HTTPStatus.OK)
            self.send_header("Content-Type", "text/vtt; charset=utf-8")
            self.send_header("Cache-Control", "private, max-age=300")
            self.send_header("Content-Length", str(len(raw)))
            self._attach_server_proof(path_only)
            self.end_headers()
            if self.command != "HEAD":
                self._write_bytes(raw)

        def do_HEAD(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            if not self._is_authorized():
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return
            parts = [p for p in parsed.path.split("/") if p]
            if len(parts) == 5 and parts[:3] == ["api", "v1", "media"]:
                self._handle_media(parts[3], parts[4])
                return
            if len(parts) == 5 and parts[:3] == ["api", "v1", "stream"]:
                self._handle_stream(parts[3], parts[4], parsed.query)
                return
            if len(parts) == 6 and parts[:3] == ["api", "v1", "subtitle"]:
                self._handle_subtitle(parts[3], parts[4], parts[5])
                return
            if len(parts) == 5 and parts[:3] == ["api", "v1", "thumb"]:
                self._handle_thumb(parts[3], parts[4])
                return
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found"})

        def _read_json_body(self, max_bytes: int = MAX_INPUT_PAYLOAD_BYTES, timeout_s: float = 5.0) -> tuple[dict[str, object] | None, int, str]:
            raw_len = self.headers.get("Content-Length", "0").strip()
            try:
                content_len = int(raw_len)
            except ValueError:
                return None, int(HTTPStatus.BAD_REQUEST), "invalid_content_length"
            if content_len < 0:
                return None, int(HTTPStatus.BAD_REQUEST), "invalid_content_length"
            if content_len > max_bytes:
                return None, int(HTTPStatus.REQUEST_ENTITY_TOO_LARGE), "payload_too_large"
            if content_len == 0:
                return {}, 0, ""
            conn = getattr(self, "connection", None)
            prev_timeout: float | None = None
            has_timeout = conn is not None and hasattr(conn, "gettimeout") and hasattr(conn, "settimeout")
            if has_timeout:
                try:
                    prev_timeout = conn.gettimeout()
                    conn.settimeout(timeout_s)
                except OSError:
                    has_timeout = False
            try:
                body = self.rfile.read(content_len)
            except (socket.timeout, TimeoutError):
                self.close_connection = True
                return None, int(HTTPStatus.REQUEST_TIMEOUT), "request_timeout"
            except (OSError, ssl.SSLError):
                self.close_connection = True
                return None, int(HTTPStatus.BAD_REQUEST), "read_error"
            finally:
                if has_timeout:
                    try:
                        conn.settimeout(prev_timeout)
                    except OSError:
                        pass
            if len(body) != content_len:
                return None, int(HTTPStatus.BAD_REQUEST), "truncated_body"
            try:
                parsed = json.loads(body.decode("utf-8"))
            except (UnicodeDecodeError, ValueError):
                return None, int(HTTPStatus.BAD_REQUEST), "invalid_json"
            if not isinstance(parsed, dict):
                return None, int(HTTPStatus.BAD_REQUEST), "expected_json_object"
            return parsed, 0, ""

        def _handle_remoteplay_stream(self, query: str) -> None:
            params = urllib.parse.parse_qs(query, keep_blank_values=False)
            max_frames = 60
            if "max_frames" in params:
                raw_mf = params["max_frames"][0].strip()
                if not re.fullmatch(r"\d+", raw_mf, flags=re.ASCII):
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_max_frames"})
                    return
                max_frames = int(raw_mf)
                if not (1 <= max_frames <= MAX_STREAM_FRAMES):
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": "invalid_max_frames"})
                    return
            synthetic = (params.get("synthetic", ["0"])[0] or "0").strip().lower() in ("1", "true", "yes")
            ok_ready, ready_code, ready_err = state.remote_play.preflight_stream(synthetic=synthetic)
            if not ok_ready:
                self._send_json(ready_code, {"error": ready_err})
                return
            if not state._stream_sem.acquire(blocking=False):
                self._send_json(HTTPStatus.TOO_MANY_REQUESTS, {"error": "too_many_streams"})
                return
            headers_sent = False
            try:
                path_only = urllib.parse.urlsplit(self.path).path
                self.send_response(HTTPStatus.OK)
                self.send_header("Content-Type", "application/octet-stream")
                self.send_header("Cache-Control", "no-store")
                self.send_header("Transfer-Encoding", "chunked")
                self._attach_server_proof(path_only)
                self.end_headers()
                headers_sent = True
                disconnected = False
                for packet in state.remote_play.iter_authenticated_frames(
                    state.token,
                    max_frames=max_frames,
                    synthetic=synthetic,
                ):
                    frame = f"{len(packet):x}\r\n".encode("ascii") + packet + b"\r\n"
                    if not self._write_bytes(frame):
                        disconnected = True
                        break
                if not disconnected:
                    self._write_bytes(b"0\r\n\r\n")
            except RuntimeError as exc:
                if not headers_sent:
                    self._send_json(HTTPStatus.SERVICE_UNAVAILABLE, {"error": str(exc)})
                else:
                    self.close_connection = True
            except ValueError as exc:
                if not headers_sent:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                else:
                    self.close_connection = True
            except (OSError, ssl.SSLError):
                self.close_connection = True
            finally:
                state._stream_sem.release()

        def do_GET(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            if not self._is_authorized():
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return
            if parsed.path == "/api/v1/health":
                cat = state.catalog()
                ver_info = resolve_baker_version(Path(__file__))
                t_diag = state.tunnel_diagnostics()
                cp_status = state.copilot.status()
                self._send_json(HTTPStatus.OK, {
                    "status": "ok",
                    "version": ver_info["version"],
                    "spki_sha256": state.spki_sha256,
                    "movies_count": len(cat["movies"]),
                    "experiences_count": len(cat["experiences"]),
                    "tunnel_url": t_diag["tunnel_url"],
                    "tunnel_mode": t_diag["tunnel_mode"],
                    "tunnel_ready": t_diag["tunnel_ready"],
                    "tunnel_last_event": t_diag["tunnel_last_event"],
                    "remote_play_available": True,
                    "audio_cap_dba": cp_status["max_spl_dba"],
                    "copilot_paused": cp_status["paused"],
                    "coppa_egress_bytes": 0,
                })
                return
            if parsed.path == "/api/v1/copilot/status":
                self._send_json(HTTPStatus.OK, state.copilot.status())
                return
            if parsed.path == "/api/v1/catalog":
                self._send_json(HTTPStatus.OK, state.catalog())
                return
            if parsed.path == "/api/v1/remoteplay/status":
                self._send_json(HTTPStatus.OK, state.remote_play.status())
                return
            if parsed.path == "/api/v1/remoteplay/stream":
                self._handle_remoteplay_stream(parsed.query)
                return
            parts = [p for p in parsed.path.split("/") if p]
            if len(parts) == 5 and parts[:3] == ["api", "v1", "media"]:
                self._handle_media(parts[3], parts[4])
                return
            if len(parts) == 5 and parts[:3] == ["api", "v1", "stream"]:
                self._handle_stream(parts[3], parts[4], parsed.query)
                return
            if len(parts) == 6 and parts[:3] == ["api", "v1", "subtitle"]:
                self._handle_subtitle(parts[3], parts[4], parts[5])
                return
            if len(parts) == 5 and parts[:3] == ["api", "v1", "thumb"]:
                self._handle_thumb(parts[3], parts[4])
                return
            if ".." in urllib.parse.unquote(parsed.path):
                self._send_json(HTTPStatus.FORBIDDEN, {"error": "forbidden_path"})
                return
            self._send_json(HTTPStatus.NOT_FOUND, {"error": "not_found"})

        def do_POST(self) -> None:
            parsed = urllib.parse.urlsplit(self.path)
            if not self._is_authorized():
                self._send_json(HTTPStatus.UNAUTHORIZED, {"error": "unauthorized"})
                return
            if parsed.path == "/api/v1/remoteplay/start":
                body, err_code, err_msg = self._read_json_body()
                if body is None:
                    self._send_json(err_code, {"error": err_msg})
                    return
                try:
                    status = state.remote_play.start(
                        capture_mode=body.get("capture_mode") if "capture_mode" in body else None,  # type: ignore[arg-type]
                        source_label=body.get("source_label") if "source_label" in body else None,  # type: ignore[arg-type]
                        width=body.get("width") if "width" in body else None,  # type: ignore[arg-type]
                        height=body.get("height") if "height" in body else None,  # type: ignore[arg-type]
                        fps=body.get("fps") if "fps" in body else None,  # type: ignore[arg-type]
                        codec=body.get("codec") if "codec" in body else None,  # type: ignore[arg-type]
                        audio_channels=body.get("audio_channels") if "audio_channels" in body else None,  # type: ignore[arg-type]
                        depth_enabled=body.get("depth_enabled") if "depth_enabled" in body else None,  # type: ignore[arg-type]
                        depth_model_id=body.get("depth_model_id") if "depth_model_id" in body else None,  # type: ignore[arg-type]
                        depth_spdx_license=body.get("depth_spdx_license") if "depth_spdx_license" in body else None,  # type: ignore[arg-type]
                        target=body.get("target") if "target" in body else None,  # type: ignore[arg-type]
                        mode=body.get("mode") if "mode" in body else None,  # type: ignore[arg-type]
                        upscale=body.get("upscale") if "upscale" in body else None,  # type: ignore[arg-type]
                        surround71=body.get("surround71") if "surround71" in body else None,  # type: ignore[arg-type]
                        panini_d=body.get("panini_d") if "panini_d" in body else None,  # type: ignore[arg-type]
                        fov_deg=body.get("fov_deg") if "fov_deg" in body else None,  # type: ignore[arg-type]
                        parallax_deg=body.get("parallax_deg") if "parallax_deg" in body else None,  # type: ignore[arg-type]
                    )
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                    return
                self._send_json(HTTPStatus.OK, status)
                return
            if parsed.path == "/api/v1/remoteplay/stop":
                self._send_json(HTTPStatus.OK, state.remote_play.stop())
                return
            if parsed.path == "/api/v1/copilot/command":
                body, err_code, err_msg = self._read_json_body()
                if body is None:
                    self._send_json(err_code, {"error": err_msg})
                    return
                try:
                    receipt = state.copilot.apply_command(
                        body.get("command"),
                        body.get("arg", ""),
                        body.get("sequence"),
                    )
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc), "coppa_egress_bytes": 0})
                    return
                except CopilotConflictError as exc:
                    self._send_json(HTTPStatus.CONFLICT, {"error": str(exc), "coppa_egress_bytes": 0})
                    return
                self._send_json(HTTPStatus.OK, receipt)
                return
            if parsed.path == "/api/v1/remoteplay/input":
                body, err_code, err_msg = self._read_json_body()
                if body is None:
                    self._send_json(err_code, {"error": err_msg})
                    return
                try:
                    receipt = state.remote_play.accept_gamepad_input(body)
                except ValueError as exc:
                    self._send_json(HTTPStatus.BAD_REQUEST, {"error": str(exc)})
                    return
                self._send_json(HTTPStatus.OK, receipt)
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
        thumbs_dir: Path = DEFAULT_THUMBS_DIR,
    ) -> None:
        self.host = host
        self.cert_dir = cert_dir
        lan_ips = detect_local_lan_ips()
        self.cert_path, self.key_path, self.spki_sha256 = ensure_pinned_tls_cert(cert_dir, san_ips=lan_ips)
        self.token = ensure_auth_token(cert_dir)
        self.state = CompanionState(
            movies_dir,
            experiences_dir,
            self.spki_sha256,
            self.token,
            cert_dir=cert_dir,
            thumbs_dir=thumbs_dir,
        )
        self.httpd = ThreadingHTTPServer((host, port), _make_handler(self.state))

        ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_SERVER)
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3
        ctx.load_cert_chain(certfile=str(self.cert_path), keyfile=str(self.key_path))
        self.httpd.socket = ctx.wrap_socket(self.httpd.socket, server_side=True)
        self.port = int(self.httpd.server_address[1])
        self.primary_host = lan_ips[0] if lan_ips else "127.0.0.1"

    def attach_tunnel_manager(self, tunnel_manager: CloudflaredTunnelManager | None) -> None:
        self.state.tunnel_manager = tunnel_manager
        if tunnel_manager is None or not tunnel_manager.beacon_enabled:
            return
        with tunnel_manager._lock:
            has_publisher = tunnel_manager._beacon_publisher is not None
            existing_url = tunnel_manager.tunnel_url
        if not has_publisher:
            publisher = RendezvousBeaconPublisher(
                token=self.token,
                spki_pin_hex=self.spki_sha256,
                host=self.primary_host,
                port=self.port,
                relay_url=tunnel_manager.beacon_relay_url,
                interval_s=tunnel_manager.beacon_interval_s,
                failure_retry_s=tunnel_manager.beacon_failure_retry_s,
                on_event=tunnel_manager.record_output_line,
            )
            tunnel_manager.attach_beacon_publisher(publisher)
        if existing_url:
            tunnel_manager._notify_beacon(existing_url, force=True)

    def pairing_uri(
        self,
        advertise_host: str | None = None,
        tunnel_url: str = "",
        relay_url: str = "",
    ) -> str:
        eff_relay = relay_url
        if not eff_relay:
            mgr = self.state.tunnel_manager
            if (
                mgr is not None
                and mgr.beacon_enabled
                and mgr.beacon_relay_url
                and mgr.beacon_relay_url != DEFAULT_BEACON_RELAY_URL
            ):
                eff_relay = mgr.beacon_relay_url
        return build_pairing_uri(
            advertise_host or self.primary_host,
            self.port,
            self.spki_sha256,
            self.token,
            tunnel_url=tunnel_url,
            relay_url=eff_relay,
        )

    def serve_forever(self) -> None:
        self.httpd.serve_forever()

    def shutdown(self) -> None:
        self.state.remote_play.stop()
        self.httpd.shutdown()
        self.httpd.server_close()
