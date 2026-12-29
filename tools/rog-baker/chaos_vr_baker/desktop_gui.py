# SPDX-License-Identifier: MIT
"""Native tkinter GUI for managing Chaos VR Companion movies, rides, and server status."""
from __future__ import annotations

import base64
import hashlib
import hmac
import http.client
import json
import math
import os
import secrets
import shutil
import socket
import ssl
import subprocess
import sys
import threading
import time
import tkinter as tk
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from tkinter import filedialog, messagebox, ttk

from . import caliber_baker_theme, cvr_green_lantern_icon_rasterizer
from .companion_server import (
    DEFAULT_CERT_DIR,
    DEFAULT_THUMBS_DIR,
    _probe_duration_s,
    build_pairing_uri,
    compute_server_proof,
    detect_local_lan_ips,
    ensure_auth_token,
    ensure_pinned_tls_cert,
    read_tunnel_state,
    redact_tunnel_output,
    thumbnail_crop_filter,
    validate_tunnel_url,
)
from .library_manager import ChaosVrLibraryManager
from .remote_play_relay import (
    SPDX_FIREWALL_POLICY,
    RemotePlayBridgeSession,
    detect_capture_sources,
)
from .version_resolver import resolve_baker_version

# Caliber v2.1 + Voxel Emerald 60/30/10 palette (zero legacy sapphire hexes).
BG_DARK = caliber_baker_theme.DARK_BG_L0
CARD_BG = caliber_baker_theme.DARK_SURFACE_L1
SURFACE_RAISED = caliber_baker_theme.DARK_SURFACE_L2
HAIRLINE_SUBTLE = "#293548"  # matches caliber_baker_theme.DARK_HAIRLINE_SUBTLE
BORDER_SLATE = caliber_baker_theme.BORDER_INTERACTIVE
EMERALD_BG = caliber_baker_theme.VOXEL_EMERALD_LIGHT
EMERALD_HI = caliber_baker_theme.VOXEL_EMERALD_DARK
GARNET_DEL = caliber_baker_theme.GARNET_ERROR
TEXT_WHITE = caliber_baker_theme.DARK_TEXT_PRIMARY
TEXT_MUTED = caliber_baker_theme.DARK_TEXT_MUTED

PAD_OUTER = 12
PAD_SECTION = 8
PAD_GAP = 4


def resolve_ui_font_family(platform_name: str | None = None) -> str:
    """Return a cross-platform Tk font family instead of Linux-only 'Sans'."""
    plat = (platform_name if platform_name is not None else sys.platform).lower()
    if plat.startswith("win"):
        return "Segoe UI"
    if plat == "darwin":
        return "Helvetica Neue"
    return "TkDefaultFont"


def ui_font(size: int, weight: str = "normal", platform_name: str | None = None) -> tuple[str, ...]:
    """Build a cross-platform Tk font tuple."""
    family = resolve_ui_font_family(platform_name)
    return (family, size, weight) if weight != "normal" else (family, size)


def button_palette(role: str = "secondary") -> dict[str, str]:
    """Return Caliber v2.1 60/30/10 button colors sourced from caliber_baker_theme."""
    spec = caliber_baker_theme.resolve_widget_spec("CaliberActionButton", dark_mode=True)
    if role == "primary":
        return {"bg": EMERALD_BG, "fg": TEXT_WHITE, "border": BORDER_SLATE, "active_bg": EMERALD_BG}
    if role == "destructive":
        err = spec.states["error"]
        return {"bg": err.container_hex, "fg": err.content_hex, "border": err.border_hex, "active_bg": err.container_hex}
    if role == "secondary":
        default_st = spec.states["default"]
        hover_st = spec.states["hover"]
        return {
            "bg": default_st.container_hex,
            "fg": default_st.content_hex,
            "border": default_st.border_hex,
            "active_bg": hover_st.container_hex,
        }
    raise ValueError(f"Unsupported button role: {role}")


def button_interaction_styles(role: str = "secondary") -> dict[str, dict[str, object]]:
    """Return default, hover, and focus_visible styles for Caliber v2.1 buttons."""
    pal = button_palette(role)
    spec = caliber_baker_theme.resolve_widget_spec("CaliberActionButton", dark_mode=True)
    focus_st = spec.states["focus_visible"]
    hover_bg = pal["active_bg"]
    hover_border = pal["border"]
    focus_bg = pal["bg"] if role != "secondary" else focus_st.container_hex
    return {
        "default": {"bg": pal["bg"], "fg": pal["fg"], "border": pal["border"], "ring_px": 1},
        "hover": {"bg": hover_bg, "fg": pal["fg"], "border": hover_border, "ring_px": 1},
        "focus_visible": {
            "bg": focus_bg,
            "fg": pal["fg"],
            "border": focus_st.border_hex,
            "ring_px": max(1, focus_st.focus_ring_px),
        },
    }


def bind_button_hover(btn: tk.Widget, role: str = "secondary") -> None:
    """Attach subtle Caliber v2.1 hover and focus-visible feedback safely."""
    styles = button_interaction_styles(role)
    state_flags = {"hovered": False, "focused": False}

    def _sync() -> None:
        state = "focus_visible" if state_flags["focused"] else ("hover" if state_flags["hovered"] else "default")
        st = styles[state]
        try:
            btn.configure(
                bg=st["bg"],
                highlightbackground=st["border"],
                highlightcolor=st["border"],
                highlightthickness=st["ring_px"],
            )
        except (tk.TclError, AttributeError):
            pass

    def _set_flag(name: str, val: bool) -> None:
        state_flags[name] = val
        _sync()

    try:
        btn.bind("<Enter>", lambda _e: _set_flag("hovered", True), add="+")
        btn.bind("<Leave>", lambda _e: _set_flag("hovered", False), add="+")
        btn.bind("<FocusIn>", lambda _e: _set_flag("focused", True), add="+")
        btn.bind("<FocusOut>", lambda _e: _set_flag("focused", False), add="+")
    except (tk.TclError, AttributeError):
        pass


def load_window_icon_png_b64(size: int = 64) -> str:
    """Rasterize the Green Lantern + Voxel Emerald icon as a base64 PNG string."""
    rgba = cvr_green_lantern_icon_rasterizer.rasterize_rgba(size)
    png_bytes = cvr_green_lantern_icon_rasterizer.encode_png_bytes(rgba, size)
    return base64.b64encode(png_bytes).decode("ascii")


def apply_window_icon(root: tk.Misc, *, size: int = 64) -> tk.PhotoImage | None:
    """Set the Tk window icon safely, returning None in headless environments."""
    try:
        photo = tk.PhotoImage(data=load_window_icon_png_b64(size=size))
        root._chaos_vr_icon = photo  # type: ignore[attr-defined]
        root.iconphoto(True, photo)  # type: ignore[attr-defined]
        return photo
    except (tk.TclError, RuntimeError, ValueError):
        return None

SERVICE_NAME = "chaos-vr-companion.service"
_MAX_GUI_PREVIEW_BYTES = 512 * 1024
_MAX_GUI_CACHE_FILES = 64


def _safe_int(value: object) -> int:
    if isinstance(value, bool) or value in (None, ""):
        return 0
    try:
        return int(value)  # type: ignore[arg-type]
    except (ValueError, TypeError):
        return 0


def _safe_float(value: object) -> float:
    if isinstance(value, bool) or value in (None, ""):
        return 0.0
    try:
        val = float(value)  # type: ignore[arg-type]
        return val if math.isfinite(val) else 0.0
    except (ValueError, TypeError):
        return 0.0


def build_media_preview_info(item: dict[str, object]) -> dict[str, str]:
    """Build display strings for the Desktop GUI preview poster panel."""
    path = Path(str(item.get("path", "")))
    meta: dict[str, object] = {}
    meta_file = path.with_suffix(".meta.json") if path.name else None
    if meta_file is not None and meta_file.is_file():
        try:
            loaded = json.loads(meta_file.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                meta = loaded
        except (OSError, json.JSONDecodeError):
            meta = {}
    title = str(meta.get("title") or item.get("title") or item.get("filename") or "Untitled")
    stereo = str(meta.get("stereo_mode") or item.get("stereo_mode") or "UNKNOWN")
    width = _safe_int(meta.get("width"))
    height = _safe_int(meta.get("height"))
    fps = _safe_float(meta.get("fps"))
    res_part = f"{width}x{height}" if width > 0 and height > 0 else "Unknown res"
    fps_part = f"{fps:.0f} fps" if fps > 0.0 else "Unknown fps"
    specs = f"{res_part} • {fps_part} • {stereo}"
    yt_id = str(meta.get("youtube_id") or "").strip()
    source_url = str(meta.get("source_url") or "").strip()
    if yt_id:
        source = f"YouTube ID: {yt_id}"
    elif source_url:
        source = f"Source: {source_url}"
    else:
        source = f"Local: {path.name or item.get('filename', '')}"
    return {
        "title": title,
        "specs": specs,
        "source": source,
        "stereo_mode": stereo,
    }


def render_preview_png_bytes(
    video_path: Path,
    stereo_mode: str,
    *,
    width: int = 320,
    height: int = 180,
    cache_dir: Path = DEFAULT_THUMBS_DIR,
) -> bytes | None:
    """Extract a single-eye PNG preview frame cached on disk (zero required pip deps)."""
    try:
        if not video_path.is_file():
            return None
        st = video_path.stat()
    except OSError:
        return None
    mode = (stereo_mode or "").upper()
    key = hashlib.sha256(
        f"gui|{video_path.name}|{st.st_size}|{st.st_mtime_ns}|{mode}|{width}x{height}".encode("utf-8")
    ).hexdigest()[:24]
    cdir = cache_dir.expanduser().resolve()
    cdir.mkdir(parents=True, exist_ok=True)
    try:
        os.chmod(cdir, 0o700)
    except OSError:
        pass
    out_png = cdir / f"gui-{key}.png"
    try:
        if out_png.is_file() and 0 < out_png.stat().st_size <= _MAX_GUI_PREVIEW_BYTES:
            return out_png.read_bytes()
    except OSError:
        pass
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        return None
    vf = thumbnail_crop_filter(mode, width, height)
    dur = _probe_duration_s(video_path)
    seek_candidates = [max(1.0, dur * 0.15)] if dur > 2.0 else [8.0, 0.0]
    if seek_candidates[0] > 0.0 and 0.0 not in seek_candidates:
        seek_candidates.append(0.0)
    for seek_s in seek_candidates:
        tmp_png = cdir / f".gui-{key}.{os.getpid()}.{secrets.token_hex(4)}.tmp.png"
        try:
            proc = subprocess.run(
                [
                    ffmpeg, "-y", "-nostdin", "-loglevel", "error",
                    "-ss", f"{seek_s:.2f}",
                    "-i", str(video_path),
                    "-frames:v", "1",
                    "-vf", vf,
                    str(tmp_png),
                ],
                capture_output=True,
                timeout=20,
                check=False,
            )
            if proc.returncode == 0 and tmp_png.is_file() and 0 < tmp_png.stat().st_size <= _MAX_GUI_PREVIEW_BYTES:
                os.replace(str(tmp_png), str(out_png))
                dated: list[tuple[float, Path]] = []
                for p in cdir.iterdir():
                    if not p.name.startswith("gui-") or p.suffix != ".png":
                        continue
                    try:
                        if p.is_file():
                            dated.append((p.stat().st_mtime, p))
                    except OSError:
                        continue
                if len(dated) > _MAX_GUI_CACHE_FILES:
                    dated.sort(key=lambda item: item[0])
                    for _, old in dated[: len(dated) - _MAX_GUI_CACHE_FILES]:
                        try:
                            old.unlink()
                        except OSError:
                            pass
                return out_png.read_bytes()
        except (OSError, subprocess.TimeoutExpired):
            pass
        finally:
            try:
                if tmp_png.exists():
                    tmp_png.unlink()
            except OSError:
                pass
    return None


def _fmt_size(num_bytes: int) -> str:
    mb = num_bytes / (1024 * 1024)
    if mb >= 1024:
        return f"{mb / 1024:.2f} GB"
    if mb >= 1:
        return f"{mb:.1f} MB"
    return f"{num_bytes / 1024:.0f} KB"


def _service_is_active() -> bool:
    try:
        proc = subprocess.run(
            ["systemctl", "--user", "is-active", SERVICE_NAME],
            capture_output=True,
            text=True,
            timeout=5,
            check=False,
        )
        return proc.stdout.strip() == "active"
    except (OSError, subprocess.TimeoutExpired):
        return False


def format_action_error(action: str, exc: BaseException) -> dict[str, str]:
    """Classify an import/preprocess/server error into a redacted structured diagnostic."""
    raw_msg = redact_tunnel_output(str(exc) or exc.__class__.__name__)
    lower = raw_msg.lower()
    if isinstance(exc, FileNotFoundError):
        category = "MISSING_FILE"
        remediation = "Verify the file still exists and preprocess the movie first if pushing via ADB."
    elif isinstance(exc, PermissionError):
        category = "PERMISSION_DENIED"
        remediation = "Check read/write permissions for ~/ChaosVR and ~/.config/chaos-vr."
    elif isinstance(exc, ValueError):
        category = "INVALID_INPUT"
        remediation = "Verify the video format, filename, or URL (http/https) and retry."
    elif isinstance(exc, (TimeoutError, subprocess.TimeoutExpired)):
        category = "TIMEOUT"
        remediation = "Retry when workstation load is lower or reduce target resolution/FPS."
    elif any(tok in lower for tok in ("ffmpeg", "ffprobe", "yt-dlp", "nvenc", "cuda", "vram", "gpu")):
        category = "PIPELINE_ERROR"
        remediation = "Run `chaos-vr-baker --check-guards` and confirm ffmpeg/GPU tools are available."
    else:
        category = "OPERATION_FAILED"
        remediation = "Check the companion service status and retry."
    display = f"[{category}] {action}: {raw_msg} — {remediation}"
    return {
        "category": category,
        "action": action,
        "summary": raw_msg,
        "remediation": remediation,
        "display": display,
    }


class _NoRedirectHandler(urllib.request.HTTPRedirectHandler):
    """Fail closed on 3xx responses so X-ChaosVR-Token is never forwarded across redirects."""

    def redirect_request(self, req, fp, code, msg, headers, newurl):  # type: ignore[override]
        raise urllib.error.HTTPError(
            req.full_url,
            code,
            "Redirects disallowed for authenticated health probe",
            headers,
            fp,
        )


def verify_tunnel_health(
    cert_dir: Path = DEFAULT_CERT_DIR,
    *,
    timeout_s: float = 5.0,
    ssl_context: ssl.SSLContext | None = None,
) -> dict[str, object]:
    """Perform live DNS + authenticated HTTPS /api/v1/health verification of the active tunnel."""
    cdir = cert_dir.expanduser().resolve()
    t_state = read_tunnel_state(cdir)
    raw_url = str(t_state.get("tunnel_url", "")).strip()
    if not raw_url:
        return {
            "ok": False,
            "state": "OFF",
            "dns_ok": False,
            "https_ok": False,
            "tunnel_url": "",
            "detail": "No active tunnel URL configured.",
        }
    try:
        tunnel_url = validate_tunnel_url(raw_url)
    except ValueError as exc:
        return {
            "ok": False,
            "state": "INVALID_URL",
            "dns_ok": False,
            "https_ok": False,
            "tunnel_url": "",
            "detail": redact_tunnel_output(str(exc)),
        }

    parsed = urllib.parse.urlsplit(tunnel_url)
    hostname = parsed.hostname or ""
    port = parsed.port or 443
    try:
        socket.getaddrinfo(hostname, port, type=socket.SOCK_STREAM)
    except OSError as exc:
        return {
            "ok": False,
            "state": "DNS_ERROR",
            "dns_ok": False,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": redact_tunnel_output(f"DNS lookup failed for {hostname}: {exc}"),
        }

    token_file = cdir / "token.hex"
    pin_file = cdir / "spki.sha256"
    try:
        token = token_file.read_text(encoding="utf-8").strip() if token_file.is_file() else ""
        expected_pin = pin_file.read_text(encoding="utf-8").strip().lower() if pin_file.is_file() else ""
    except OSError as exc:
        return {
            "ok": False,
            "state": "CREDENTIAL_ERROR",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": redact_tunnel_output(f"Failed reading companion credentials: {exc}"),
        }
    if len(token) < 32:
        return {
            "ok": False,
            "state": "MISSING_TOKEN",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": "Companion auth token missing; start the companion server first.",
        }
    if len(expected_pin) != 64:
        return {
            "ok": False,
            "state": "MISSING_PIN",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": "Companion SPKI pin missing; start the companion server first.",
        }

    nonce = secrets.token_hex(16)
    ctx = ssl_context
    if ctx is None:
        ctx = ssl.create_default_context()
        ctx.minimum_version = ssl.TLSVersion.TLSv1_3

    health_path = "/api/v1/health"
    req = urllib.request.Request(
        f"{tunnel_url}{health_path}",
        headers={
            "X-ChaosVR-Token": token,
            "X-ChaosVR-Nonce": nonce,
        },
        method="GET",
    )
    opener = urllib.request.build_opener(
        urllib.request.HTTPSHandler(context=ctx),
        _NoRedirectHandler(),
    )
    t0 = time.monotonic()
    try:
        with opener.open(req, timeout=timeout_s) as resp:
            status = getattr(resp, "status", 200)
            body = resp.read(65536).decode("utf-8", errors="replace")
            resp_proof = (resp.headers.get("X-ChaosVR-Server-Proof") or "").strip().lower()
    except (
        urllib.error.HTTPError,
        urllib.error.URLError,
        http.client.HTTPException,
        ssl.SSLError,
        TimeoutError,
        OSError,
    ) as exc:
        return {
            "ok": False,
            "state": "UNREACHABLE",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": redact_tunnel_output(f"HTTPS health failed for {hostname}: {exc}", secret_values=(token,)),
        }

    latency_ms = int((time.monotonic() - t0) * 1000.0)
    if status != 200:
        return {
            "ok": False,
            "state": "HTTP_ERROR",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": redact_tunnel_output(f"Unexpected HTTP {status} from {hostname}", secret_values=(token,)),
        }

    if not resp_proof:
        return {
            "ok": False,
            "state": "PROOF_MISSING",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": "Server identity proof header missing.",
        }
    expected_proof = compute_server_proof(token, expected_pin, nonce, health_path)
    if not hmac.compare_digest(resp_proof.encode("utf-8"), expected_proof.encode("utf-8")):
        return {
            "ok": False,
            "state": "PROOF_MISMATCH",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": "Server identity proof mismatch.",
        }

    try:
        payload = json.loads(body)
    except ValueError:
        return {
            "ok": False,
            "state": "BAD_RESPONSE",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": f"Invalid JSON health response from {hostname}.",
        }
    if not isinstance(payload, dict) or payload.get("status") != "ok":
        return {
            "ok": False,
            "state": "UNHEALTHY",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": f"Health status not ok on {hostname}.",
        }

    try:
        movies = int(payload.get("movies_count") or 0)
        rides = int(payload.get("experiences_count") or 0)
    except (ValueError, TypeError):
        return {
            "ok": False,
            "state": "BAD_RESPONSE",
            "dns_ok": True,
            "https_ok": False,
            "tunnel_url": tunnel_url,
            "detail": f"Invalid catalog counts in health response from {hostname}.",
        }
    return {
        "ok": True,
        "state": "HEALTHY",
        "dns_ok": True,
        "https_ok": True,
        "tunnel_url": tunnel_url,
        "latency_ms": latency_ms,
        "detail": redact_tunnel_output(
            f"Tunnel OK ({hostname}, {latency_ms} ms — {movies} movies, {rides} rides)",
            secret_values=(token,),
        ),
    }


def console_capture_options() -> tuple[tuple[str, str], ...]:
    """Return labeled clean-room capture mode options for the Console / PlayStation tab."""
    return (
        ("auto", "Auto Detect (HDMI UVC / Window)"),
        ("hdmi_uvc", "HDMI UVC Capture Card (/dev/video*)"),
        ("window", "External Window Capture (OS Layer)"),
        ("synthetic_test", "Test Stream (Synthetic Annex-B + PCM)"),
    )


def build_console_start_payload(
    capture_mode: str,
    codec: str,
    source_label: str = "",
    *,
    depth_enabled: bool = False,
) -> dict[str, object]:
    """Build a validated RemotePlayBridgeSession start configuration dict."""
    eff_mode = (capture_mode or "auto").strip().lower()
    if eff_mode not in {m for m, _ in console_capture_options()}:
        raise ValueError(f"Unsupported console capture mode: {capture_mode!r}")
    eff_codec = (codec or "hevc_nvenc").strip().lower()
    if eff_codec not in ("hevc_nvenc", "h264_nvenc"):
        raise ValueError(f"Unsupported console video codec: {codec!r}")
    return {
        "capture_mode": eff_mode,
        "codec": eff_codec,
        "source_label": str(source_label or "").strip()[:128],
        "depth_enabled": bool(depth_enabled),
        "depth_model_id": "depth-anything-v2-small-fp16",
        "depth_spdx_license": "Apache-2.0",
    }


def console_bridge_status_summary(status: dict[str, object]) -> str:
    """Format a compact single-line status readout for the Console / PlayStation tab."""
    state = "ACTIVE" if status.get("active") else "STOPPED"
    mode = str(status.get("capture_mode", "auto"))
    codec = str(status.get("codec", "hevc_nvenc"))
    frames = _safe_int(status.get("frames_sent"))
    clients = _safe_int(status.get("clients_connected"))
    depth_tag = "2D->3D ON (Apache-2.0)" if status.get("depth_enabled") else "2D->3D OFF"
    return f"Bridge: {state}  |  {mode}  |  {codec}  |  {depth_tag}  |  Frames: {frames}  |  Clients: {clients}"


class ChaosVrCompanionApp:
    def __init__(self, root: tk.Tk) -> None:
        self.root = root
        ver = resolve_baker_version(Path(__file__))["version"]
        self.root.title(f"Chaos VR Companion v{ver}")
        self.root.geometry("980x660")
        self.root.minsize(820, 540)
        self.root.configure(bg=BG_DARK)
        self.manager = ChaosVrLibraryManager()
        self.remote_play_bridge = RemotePlayBridgeSession()
        self._busy = False
        self._verifying_tunnel = False
        self._preview_photos: dict[str, tk.PhotoImage] = {}
        self._window_icon_photo: tk.PhotoImage | None = apply_window_icon(self.root)
        self._preview_tokens: dict[str, int] = {"movies": 0, "experiences": 0}
        self._rows_by_kind: dict[str, dict[str, dict[str, object]]] = {"movies": {}, "experiences": {}}
        self._preview_widgets: dict[str, tuple[tk.Label, tk.StringVar, tk.StringVar, tk.StringVar]] = {}

        self.status_var = tk.StringVar(value="Ready.")
        self.srv_var = tk.StringVar(value="CHECKING...")
        self.tunnel_indicator_var = tk.StringVar(value="Tunnel Health: NOT VERIFIED")
        self.url_var = tk.StringVar(value="")
        self.stereo_var = tk.StringVar(value="AUTO")
        self.title_var = tk.StringVar(value="")
        self.console_source_var = tk.StringVar(value="auto")
        self.console_device_var = tk.StringVar(value="")
        self.console_codec_var = tk.StringVar(value="hevc_nvenc")
        self.console_depth_var = tk.BooleanVar(value=False)
        self.console_status_var = tk.StringVar(value=console_bridge_status_summary(self.remote_play_bridge.status()))
        self.console_sources_var = tk.StringVar(value="Sources: not scanned")

        self._configure_styles()
        self._build_header()
        self._build_tabs()
        self._build_footer()
        self.root.protocol("WM_DELETE_WINDOW", self._on_close)
        self.refresh_all()

    def _on_close(self) -> None:
        bridge = getattr(self, "remote_play_bridge", None)
        if bridge is not None:
            try:
                bridge.stop()
            except Exception:  # noqa: BLE001
                pass
        try:
            self.root.destroy()
        except (tk.TclError, RuntimeError):
            pass

    def _configure_styles(self) -> None:
        style = ttk.Style(self.root)
        try:
            style.theme_use("clam")
        except tk.TclError:
            pass
        row_h = caliber_baker_theme.enforce_desktop_hit_target_px(28)
        style.configure("TNotebook", background=BG_DARK, borderwidth=0)
        style.configure("TNotebook.Tab", background=CARD_BG, foreground=TEXT_MUTED, font=ui_font(10, "bold"), padding=(16, 10))
        style.map("TNotebook.Tab", background=[("selected", SURFACE_RAISED)], foreground=[("selected", TEXT_WHITE)])
        style.configure("Treeview", background=CARD_BG, foreground=TEXT_WHITE, fieldbackground=CARD_BG, font=ui_font(10), rowheight=row_h)
        style.configure("Treeview.Heading", background=BG_DARK, foreground=TEXT_MUTED, font=ui_font(9, "bold"), relief="flat")

    def _btn(
        self,
        parent: tk.Widget,
        text: str,
        cmd: object,
        role: str = "secondary",
    ) -> tk.Button:
        pal = button_palette(role)
        btn = tk.Button(
            parent,
            text=text,
            command=cmd,  # type: ignore[arg-type]
            bg=pal["bg"],
            fg=pal["fg"],
            activebackground=pal["active_bg"],
            activeforeground=TEXT_WHITE,
            font=ui_font(10, "bold"),
            relief="flat",
            highlightthickness=1,
            highlightbackground=pal["border"],
            padx=PAD_OUTER,
            pady=PAD_SECTION,
            cursor="hand2",
        )
        bind_button_hover(btn, role)
        return btn

    def _build_header(self) -> None:
        hdr = tk.Frame(self.root, bg=CARD_BG, highlightthickness=1, highlightbackground=HAIRLINE_SUBTLE, padx=14, pady=10)
        hdr.pack(fill="x", padx=PAD_OUTER, pady=(PAD_OUTER, PAD_GAP))

        left = tk.Frame(hdr, bg=CARD_BG)
        left.pack(side="left")
        tk.Label(left, text="Chaos VR Companion", bg=CARD_BG, fg=TEXT_WHITE, font=ui_font(15, "bold")).pack(anchor="w")
        self.srv_lbl = tk.Label(left, textvariable=self.srv_var, bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(10, "bold"))
        self.srv_lbl.pack(anchor="w")
        self.tunnel_indicator_lbl = tk.Label(
            left,
            textvariable=self.tunnel_indicator_var,
            bg=CARD_BG,
            fg=TEXT_MUTED,
            font=ui_font(9, "bold"),
        )
        self.tunnel_indicator_lbl.pack(anchor="w")

        right = tk.Frame(hdr, bg=CARD_BG)
        right.pack(side="right")
        self._btn(right, "Start / Stop Server", self._toggle_server, role="primary").pack(side="left", padx=PAD_GAP)
        self._btn(right, "Verify Tunnel", self._verify_tunnel).pack(side="left", padx=PAD_GAP)
        self._btn(right, "Copy Pairing URI (LAN + Internet)", self._copy_pairing_uri).pack(side="left", padx=PAD_GAP)
        self._btn(right, "Refresh", self.refresh_all).pack(side="left", padx=PAD_GAP)

    def _build_tabs(self) -> None:
        nb = ttk.Notebook(self.root)
        nb.pack(fill="both", expand=True, padx=PAD_OUTER, pady=PAD_GAP)

        movies_tab = tk.Frame(nb, bg=BG_DARK)
        exp_tab = tk.Frame(nb, bg=BG_DARK)
        console_tab = tk.Frame(nb, bg=BG_DARK)
        nb.add(movies_tab, text="Movies Library")
        nb.add(exp_tab, text="VR Experiences")
        nb.add(console_tab, text="Console / PlayStation")

        # Movies Tree + live preview poster panel
        m_body = tk.Frame(movies_tab, bg=BG_DARK)
        m_body.pack(fill="both", expand=True, padx=PAD_SECTION, pady=PAD_SECTION)
        self.movies_tree = self._make_tree(m_body, ("filename", "stereo", "size", "status"))
        self.movies_tree.pack(side="left", fill="both", expand=True)
        self._build_preview_panel(m_body, "movies").pack(side="right", fill="y", padx=(PAD_SECTION, 0))
        self.movies_tree.bind("<<TreeviewSelect>>", lambda _e: self._on_select_media("movies"))

        m_btns = tk.Frame(movies_tab, bg=BG_DARK)
        m_btns.pack(fill="x", padx=PAD_SECTION, pady=(0, PAD_SECTION))
        self._btn(m_btns, "Import Movie...", self._import_movie, role="primary").pack(side="left", padx=PAD_GAP)
        self._btn(m_btns, "Preprocess for Direct VR Stream (3D + 60fps)", self._preprocess_selected_movie).pack(side="left", padx=PAD_GAP)
        self._btn(m_btns, "Push to Phone (ADB)", self._push_selected_movie).pack(side="left", padx=PAD_GAP)
        self._btn(m_btns, "Move to Archive", lambda: self._archive_selected("movies")).pack(side="right", padx=PAD_GAP)
        self._btn(m_btns, "Delete from Disk", lambda: self._delete_selected("movies"), role="destructive").pack(side="right", padx=PAD_GAP)

        # Experiences URL import bar
        imp = tk.Frame(exp_tab, bg=CARD_BG, highlightthickness=1, highlightbackground=HAIRLINE_SUBTLE, padx=10, pady=PAD_SECTION)
        imp.pack(fill="x", padx=PAD_SECTION, pady=(PAD_SECTION, PAD_GAP))
        tk.Label(imp, text="URL:", bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9, "bold")).pack(side="left")
        tk.Entry(imp, textvariable=self.url_var, bg=BG_DARK, fg=TEXT_WHITE, insertbackground=TEXT_WHITE, font=ui_font(10), width=38).pack(side="left", padx=6, pady=2)
        tk.Label(imp, text="Title:", bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9, "bold")).pack(side="left")
        tk.Entry(imp, textvariable=self.title_var, bg=BG_DARK, fg=TEXT_WHITE, insertbackground=TEXT_WHITE, font=ui_font(10), width=18).pack(side="left", padx=6, pady=2)
        tk.Label(imp, text="Format:", bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9, "bold")).pack(side="left")
        fmt = ttk.Combobox(imp, textvariable=self.stereo_var, values=("AUTO", "VR360_MONO", "VR360_SBS", "VR360_OU", "VR180_SBS"), font=ui_font(10), width=12, state="readonly")
        fmt.pack(side="left", padx=6, pady=2)
        self._btn(imp, "Import URL & Enhance", self._import_exp_url, role="primary").pack(side="left", padx=PAD_GAP)

        e_body = tk.Frame(exp_tab, bg=BG_DARK)
        e_body.pack(fill="both", expand=True, padx=PAD_SECTION, pady=PAD_GAP)
        self.exp_tree = self._make_tree(e_body, ("filename", "stereo", "size", "status"))
        self.exp_tree.pack(side="left", fill="both", expand=True)
        self._build_preview_panel(e_body, "experiences").pack(side="right", fill="y", padx=(PAD_SECTION, 0))
        self.exp_tree.bind("<<TreeviewSelect>>", lambda _e: self._on_select_media("experiences"))

        e_btns = tk.Frame(exp_tab, bg=BG_DARK)
        e_btns.pack(fill="x", padx=PAD_SECTION, pady=(0, PAD_SECTION))
        self._btn(e_btns, "Import Local Experience...", self._import_exp_file).pack(side="left", padx=PAD_GAP)
        self._btn(e_btns, "Polish / Enhance Selected", self._enhance_selected_exp).pack(side="left", padx=PAD_GAP)
        self._btn(e_btns, "Sync Top 10 Curated Rides", self._sync_top_10).pack(side="left", padx=PAD_GAP)
        self._btn(e_btns, "Move to Archive", lambda: self._archive_selected("experiences")).pack(side="right", padx=PAD_GAP)
        self._btn(e_btns, "Delete from Disk", lambda: self._delete_selected("experiences"), role="destructive").pack(side="right", padx=PAD_GAP)

        # Console / PlayStation live HDMI & external window capture bridge tab
        self._build_console_tab(console_tab)

    def _build_console_tab(self, console_tab: tk.Frame) -> None:
        cfg_card = tk.Frame(
            console_tab,
            bg=CARD_BG,
            highlightthickness=1,
            highlightbackground=HAIRLINE_SUBTLE,
            padx=14,
            pady=12,
        )
        cfg_card.pack(fill="x", padx=PAD_SECTION, pady=(PAD_SECTION, PAD_GAP))
        tk.Label(
            cfg_card,
            text="Live Console / HDMI Bridge (Clean-Room External Capture)",
            bg=CARD_BG,
            fg=TEXT_WHITE,
            font=ui_font(12, "bold"),
        ).grid(row=0, column=0, columnspan=4, sticky="w", pady=(0, PAD_SECTION))

        tk.Label(cfg_card, text="Capture Source:", bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9, "bold")).grid(
            row=1, column=0, sticky="w", padx=(0, 6), pady=4,
        )
        mode_combo = ttk.Combobox(
            cfg_card,
            textvariable=self.console_source_var,
            values=tuple(mode for mode, _ in console_capture_options()),
            font=ui_font(10),
            width=20,
            state="readonly",
        )
        mode_combo.grid(row=1, column=1, sticky="w", padx=(0, 14), pady=4)

        tk.Label(cfg_card, text="Video Codec:", bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9, "bold")).grid(
            row=1, column=2, sticky="w", padx=(0, 6), pady=4,
        )
        codec_combo = ttk.Combobox(
            cfg_card,
            textvariable=self.console_codec_var,
            values=("hevc_nvenc", "h264_nvenc"),
            font=ui_font(10),
            width=16,
            state="readonly",
        )
        codec_combo.grid(row=1, column=3, sticky="w", pady=4)

        tk.Label(cfg_card, text="HDMI Device / Label:", bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9, "bold")).grid(
            row=2, column=0, sticky="w", padx=(0, 6), pady=4,
        )
        tk.Entry(
            cfg_card,
            textvariable=self.console_device_var,
            bg=BG_DARK,
            fg=TEXT_WHITE,
            insertbackground=TEXT_WHITE,
            font=ui_font(10),
            width=24,
        ).grid(row=2, column=1, sticky="w", padx=(0, 14), pady=4)

        tk.Checkbutton(
            cfg_card,
            text="Enable 2D->3D Depth (Depth-Anything-V2-Small, Apache-2.0)",
            variable=self.console_depth_var,
            bg=CARD_BG,
            fg=TEXT_WHITE,
            activebackground=CARD_BG,
            activeforeground=TEXT_WHITE,
            selectcolor=BG_DARK,
            font=ui_font(10),
            highlightthickness=0,
        ).grid(row=2, column=2, columnspan=2, sticky="w", pady=4)

        c_btns = tk.Frame(console_tab, bg=BG_DARK)
        c_btns.pack(fill="x", padx=PAD_SECTION, pady=PAD_GAP)
        self._btn(c_btns, "Start / Stop Console Bridge", self._toggle_console_bridge, role="primary").pack(side="left", padx=PAD_GAP)
        self._btn(c_btns, "Detect Sources", self._refresh_console_sources).pack(side="left", padx=PAD_GAP)

        stat_card = tk.Frame(
            console_tab,
            bg=CARD_BG,
            highlightthickness=1,
            highlightbackground=HAIRLINE_SUBTLE,
            padx=14,
            pady=12,
        )
        stat_card.pack(fill="x", padx=PAD_SECTION, pady=PAD_GAP)
        self.console_status_lbl = tk.Label(
            stat_card,
            textvariable=self.console_status_var,
            bg=CARD_BG,
            fg=TEXT_WHITE,
            font=ui_font(10, "bold"),
            anchor="w",
        )
        self.console_status_lbl.pack(fill="x", pady=(0, 4))
        tk.Label(
            stat_card,
            textvariable=self.console_sources_var,
            bg=CARD_BG,
            fg=TEXT_MUTED,
            font=ui_font(9),
            anchor="w",
        ).pack(fill="x", pady=(0, 6))
        tk.Label(
            stat_card,
            text=(
                f"SPDX Firewall ({SPDX_FIREWALL_POLICY}): Captures USB-C HDMI UVC (/dev/video*) or "
                "user-installed external Remote Play windows at the OS layer only. Zero non-permissive client code bundled or linked. "
                "(Local preview controller; paired phones stream via chaos-vr-companion.service /api/v1/remoteplay/*.)"
            ),
            bg=CARD_BG,
            fg=TEXT_MUTED,
            font=ui_font(9),
            wraplength=880,
            justify="left",
            anchor="w",
        ).pack(fill="x")

    def _update_console_status(self, status: dict[str, object]) -> None:
        self.console_status_var.set(console_bridge_status_summary(status))
        lbl = getattr(self, "console_status_lbl", None)
        if lbl is not None:
            lbl.configure(fg=EMERALD_HI if status.get("active") else TEXT_MUTED)

    def _refresh_console_sources(self) -> None:
        sources = detect_capture_sources()
        devs = sources.get("v4l2_devices") or []
        dev_str = ", ".join(str(d) for d in devs) if devs else "none"
        backend = str(sources.get("display_backend", "headless"))
        ff_str = "ready" if sources.get("ffmpeg_available") else "missing"
        self.console_sources_var.set(
            f"Sources: HDMI UVC [{dev_str}]  |  Display: {backend}  |  FFmpeg: {ff_str}"
        )
        if devs and not self.console_device_var.get().strip():
            self.console_device_var.set(str(devs[0]))
        self._update_console_status(self.remote_play_bridge.status())

    def _toggle_console_bridge(self) -> None:
        cur = self.remote_play_bridge.status()
        if cur.get("active"):
            stopped = self.remote_play_bridge.stop()
            self._update_console_status(stopped)
            self.status_var.set("Console bridge stopped.")
            return
        try:
            cfg = build_console_start_payload(
                self.console_source_var.get(),
                self.console_codec_var.get(),
                self.console_device_var.get(),
                depth_enabled=bool(self.console_depth_var.get()),
            )
            started = self.remote_play_bridge.start(**cfg)  # type: ignore[arg-type]
        except (ValueError, RuntimeError) as exc:
            err = format_action_error("start console bridge", exc)
            self.status_var.set(err["display"])
            messagebox.showerror("Chaos VR Companion", err["display"])
            return
        self._update_console_status(started)
        self.status_var.set(f"Console bridge active ({started['capture_mode']} / {started['codec']}).")

    def _build_preview_panel(self, parent: tk.Widget, kind: str) -> tk.Frame:
        panel = tk.Frame(
            parent,
            bg=CARD_BG,
            highlightthickness=1,
            highlightbackground=HAIRLINE_SUBTLE,
            padx=10,
            pady=10,
            width=344,
        )
        panel.pack_propagate(False)
        tk.Label(panel, text="LIVE PREVIEW (SINGLE EYE 16:9)", bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9, "bold")).pack(anchor="w")
        img_lbl = tk.Label(
            panel,
            text="Select an item to preview",
            bg=BG_DARK,
            fg=TEXT_MUTED,
            font=ui_font(9),
            width=40,
            height=10,
            highlightthickness=1,
            highlightbackground=HAIRLINE_SUBTLE,
        )
        img_lbl.pack(fill="x", pady=(PAD_SECTION, 10))
        title_var = tk.StringVar(value="No selection")
        specs_var = tk.StringVar(value="-")
        source_var = tk.StringVar(value="-")
        tk.Label(panel, textvariable=title_var, bg=CARD_BG, fg=TEXT_WHITE, font=ui_font(11, "bold"), wraplength=316, justify="left").pack(anchor="w")
        tk.Label(panel, textvariable=specs_var, bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9, "bold"), wraplength=316, justify="left").pack(anchor="w", pady=(PAD_GAP, 2))
        tk.Label(panel, textvariable=source_var, bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9), wraplength=316, justify="left").pack(anchor="w")
        self._preview_widgets[kind] = (img_lbl, title_var, specs_var, source_var)
        return panel

    def _on_select_media(self, kind: str) -> None:
        tree = self.movies_tree if kind == "movies" else self.exp_tree
        sel = tree.selection()
        if not sel:
            return
        vals = tree.item(sel[0], "values")
        fname = str(vals[0]) if vals else None
        if not fname:
            return
        row = self._rows_by_kind.get(kind, {}).get(fname)
        if row is None:
            return
        widgets = self._preview_widgets.get(kind)
        if widgets is None:
            return
        img_lbl, title_var, specs_var, source_var = widgets
        info = build_media_preview_info(row)
        title_var.set(info["title"])
        specs_var.set(info["specs"])
        source_var.set(info["source"])
        img_lbl.configure(image="", text="Loading preview...")
        self._preview_photos.pop(kind, None)

        token = self._preview_tokens.get(kind, 0) + 1
        self._preview_tokens[kind] = token
        video_path = Path(str(row.get("path", "")))
        stereo = info["stereo_mode"]

        def _worker() -> None:
            png_bytes = render_preview_png_bytes(video_path, stereo, width=320, height=180)
            try:
                self.root.after(0, lambda data=png_bytes, tok=token: self._apply_preview_bytes(kind, tok, data))
            except (tk.TclError, RuntimeError):
                pass

        threading.Thread(target=_worker, name=f"preview-{kind}", daemon=True).start()

    def _apply_preview_bytes(self, kind: str, token: int, png_bytes: bytes | None) -> None:
        if self._preview_tokens.get(kind) != token:
            return
        widgets = self._preview_widgets.get(kind)
        if widgets is None:
            return
        img_lbl = widgets[0]
        if not png_bytes:
            img_lbl.configure(image="", text="Preview unavailable (ffmpeg missing or unreadable)")
            return
        try:
            photo = tk.PhotoImage(data=png_bytes)
            self._preview_photos[kind] = photo
            img_lbl.configure(image=photo, text="")
        except tk.TclError:
            img_lbl.configure(image="", text="Preview decode failed")

    def _make_tree(self, parent: tk.Widget, cols: tuple[str, ...]) -> ttk.Treeview:
        tree = ttk.Treeview(parent, columns=cols, show="headings", selectmode="browse")
        tree.heading("filename", text="Filename")
        tree.heading("stereo", text="Format")
        tree.heading("size", text="Size")
        tree.heading("status", text="Status")
        tree.column("filename", width=440, anchor="w")
        tree.column("stereo", width=150, anchor="center")
        tree.column("size", width=100, anchor="e")
        tree.column("status", width=140, anchor="center")
        return tree

    def _build_footer(self) -> None:
        ftr = tk.Frame(self.root, bg=CARD_BG, highlightthickness=1, highlightbackground=HAIRLINE_SUBTLE, padx=PAD_OUTER, pady=PAD_SECTION)
        ftr.pack(fill="x", padx=PAD_OUTER, pady=(PAD_GAP, PAD_OUTER))
        tk.Label(ftr, textvariable=self.status_var, bg=CARD_BG, fg=TEXT_MUTED, font=ui_font(9), anchor="w").pack(fill="x")

    def _run_bg(self, label: str, fn: object) -> None:
        if self._busy:
            self.status_var.set("Another task is already running — please wait.")
            return
        self._busy = True
        self.status_var.set(f"Working: {label}...")

        def _worker() -> None:
            try:
                msg = fn()  # type: ignore[operator]
                self.root.after(0, lambda: self._finish_bg(True, str(msg)))
            except Exception as exc:
                err = format_action_error(label, exc)
                self.root.after(0, lambda msg=err["display"]: self._finish_bg(False, msg))

        threading.Thread(target=_worker, daemon=True).start()

    def _verify_tunnel(self) -> None:
        if self._verifying_tunnel:
            self.status_var.set("Tunnel verification already in progress...")
            return
        self._verifying_tunnel = True
        self.tunnel_indicator_var.set("Tunnel Health: CHECKING DNS & HTTPS...")
        self.status_var.set("Verifying tunnel DNS and HTTPS health...")

        def _worker() -> None:
            try:
                result = verify_tunnel_health(DEFAULT_CERT_DIR)
            except Exception as exc:
                err = format_action_error("verify tunnel", exc)
                result = {
                    "ok": False,
                    "state": "ERROR",
                    "dns_ok": False,
                    "https_ok": False,
                    "tunnel_url": "",
                    "detail": err["display"],
                }
            self.root.after(0, lambda res=result: self._finish_verify_tunnel(res))

        threading.Thread(target=_worker, name="verify-tunnel", daemon=True).start()

    def _finish_verify_tunnel(self, result: dict[str, object]) -> None:
        self._verifying_tunnel = False
        ok = bool(result.get("ok"))
        state = str(result.get("state", "UNKNOWN"))
        detail = str(result.get("detail", ""))
        self.tunnel_indicator_var.set(f"Tunnel Health: {state} — {detail}")
        lbl = getattr(self, "tunnel_indicator_lbl", None)
        if lbl is not None:
            if ok:
                lbl.configure(bg=CARD_BG, fg=EMERALD_HI)
            elif state == "OFF":
                lbl.configure(bg=CARD_BG, fg=TEXT_MUTED)
            else:
                lbl.configure(bg=GARNET_DEL, fg=TEXT_WHITE)
        self.status_var.set(detail)

    def _finish_bg(self, ok: bool, msg: str) -> None:
        self._busy = False
        self.status_var.set(msg)
        self.refresh_all()
        if not ok:
            messagebox.showerror("Chaos VR Companion", msg)

    def refresh_all(self) -> None:
        active = _service_is_active()
        t_state = read_tunnel_state(DEFAULT_CERT_DIR)
        t_url = str(t_state.get("tunnel_url", "")).strip()
        net_label = f"Internet: {t_url}" if t_url else "Internet: OFF"
        self.srv_var.set(f"Server: {'RUNNING' if active else 'STOPPED'}  |  {net_label}  |  Movies: {self.manager.movies_dir}  |  Rides: {self.manager.experiences_dir}")
        srv_lbl = getattr(self, "srv_lbl", None)
        if srv_lbl is not None:
            srv_lbl.configure(fg=EMERALD_HI if active else TEXT_MUTED)
        self._reload_tree(self.movies_tree, "movies", self.manager.list_items("movies"))
        self._reload_tree(self.exp_tree, "experiences", self.manager.list_items("experiences"))

    def _reload_tree(self, tree: ttk.Treeview, kind: str, rows: list[dict[str, object]]) -> None:
        for iid in tree.get_children():
            tree.delete(iid)
        mapping: dict[str, dict[str, object]] = {}
        for row in rows:
            fname = str(row["filename"])
            mapping[fname] = row
            status = "3D+ Enhanced" if row["enhanced"] else "Ready"
            tree.insert("", "end", values=(fname, row["stereo_mode"], _fmt_size(int(row["size_bytes"])), status))
        self._rows_by_kind[kind] = mapping

    def _selected_filename(self, kind: str) -> str | None:
        tree = self.movies_tree if kind == "movies" else self.exp_tree
        sel = tree.selection()
        if not sel:
            messagebox.showinfo("Chaos VR Companion", f"Select a file in {kind} first.")
            return None
        vals = tree.item(sel[0], "values")
        return str(vals[0]) if vals else None

    def _toggle_server(self) -> None:
        action = "stop" if _service_is_active() else "start"
        self._run_bg(f"{action} server", lambda: self._do_systemctl(action))

    def _do_systemctl(self, action: str) -> str:
        proc = subprocess.run(
            ["systemctl", "--user", action, SERVICE_NAME],
            capture_output=True,
            text=True,
            timeout=15,
            check=False,
        )
        if proc.returncode != 0:
            raise RuntimeError(proc.stderr.strip() or f"systemctl {action} failed")
        return f"Companion server {action}ed."

    def _copy_pairing_uri(self) -> None:
        ips = detect_local_lan_ips()
        host = ips[0] if ips else "127.0.0.1"
        _, _, pin = ensure_pinned_tls_cert(DEFAULT_CERT_DIR, san_ips=ips)
        token = ensure_auth_token(DEFAULT_CERT_DIR)
        tunnel_url = str(read_tunnel_state(DEFAULT_CERT_DIR).get("tunnel_url", "")).strip()
        uri = build_pairing_uri(host, 8765, pin, token, tunnel_url=tunnel_url)
        self.root.clipboard_clear()
        self.root.clipboard_append(uri)
        scope = "LAN + Internet tunnel" if tunnel_url else "LAN only"
        self.status_var.set(f"Copied pairing URI ({scope}) to clipboard.")

    def _import_movie(self) -> None:
        path = filedialog.askopenfilename(title="Import Movie into Chaos VR Library")
        if not path:
            return
        self._run_bg("import movie", lambda: f"Imported {self.manager.import_movie(Path(path))['filename']}")

    def _preprocess_selected_movie(self) -> None:
        fname = self._selected_filename("movies")
        if not fname:
            return
        self._run_bg(
            f"preprocess {fname}",
            lambda: f"Baked Full-SBS 60fps: {Path(str(self.manager.preprocess_movie(fname)['sbs_out'])).name}",
        )

    def _push_selected_movie(self) -> None:
        fname = self._selected_filename("movies")
        if not fname:
            return

        def _do_push() -> str:
            res = self.manager.push_movie_to_phone_adb(fname)
            remote_dir = str(res.get("remote_dir", "phone"))
            return f"Pushed {fname} to {remote_dir} over ADB."

        self._run_bg(f"push {fname}", _do_push)

    def _import_exp_url(self) -> None:
        url = self.url_var.get().strip()
        if not url:
            messagebox.showinfo("Chaos VR Companion", "Enter a video URL first.")
            return
        title = self.title_var.get().strip()
        mode = self.stereo_var.get()
        self._run_bg(
            "import VR experience URL",
            lambda: f"Imported & enhanced: {self.manager.import_experience_url(url, title=title, stereo_mode=mode)['filename']}",
        )

    def _import_exp_file(self) -> None:
        path = filedialog.askopenfilename(title="Import Local VR Experience")
        if not path:
            return
        title = self.title_var.get().strip()
        mode = self.stereo_var.get()
        self._run_bg(
            "import VR experience file",
            lambda: f"Imported experience: {self.manager.import_experience_file(Path(path), stereo_mode=mode, title=title)['filename']}",
        )

    def _enhance_selected_exp(self) -> None:
        fname = self._selected_filename("experiences")
        if not fname:
            return
        self._run_bg(f"enhance {fname}", lambda: f"Polished {self.manager.enhance_existing_experience(fname)['filename']}")

    def _sync_top_10(self) -> None:
        self._run_bg("sync Top 10 curated rides", lambda: f"Top 10 sync: {self.manager.sync_curated_top_10()['synced']} synced.")

    def _archive_selected(self, kind: str) -> None:
        fname = self._selected_filename(kind)
        if not fname:
            return
        try:
            res = self.manager.move_to_archive(kind, fname)
        except (OSError, ValueError, RuntimeError) as exc:
            err = format_action_error("move to archive", exc)
            self.status_var.set(err["display"])
            messagebox.showerror("Move to Archive Failed", err["display"])
            if isinstance(exc, FileNotFoundError):
                self.refresh_all()
            return
        count = len(res.get("archived", []))
        self.status_var.set(f"Moved '{fname}' ({count} file(s)) to {self.manager.archive_dir / kind}.")
        self.refresh_all()

    def _remove_selected(self, kind: str) -> None:
        self._archive_selected(kind)

    def _delete_selected(self, kind: str) -> None:
        fname = self._selected_filename(kind)
        if not fname:
            return
        if not messagebox.askyesno("Confirm Delete", f"Permanently delete '{fname}' and its sidecars from disk?"):
            return
        self.manager.delete_from_disk(kind, fname)
        self.status_var.set(f"Deleted '{fname}' from disk.")
        self.refresh_all()


def main() -> int:
    root = tk.Tk()
    ChaosVrCompanionApp(root)
    root.mainloop()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
