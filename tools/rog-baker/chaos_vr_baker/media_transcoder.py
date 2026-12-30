# SPDX-License-Identifier: MIT
"""Universal format registry, stream probe, LGPL-2.1+ transcoder planner & WebVTT subtitle extractor."""
from __future__ import annotations

import copy
import errno
import json
import math
import os
import re
import selectors
import shutil
import stat
import subprocess
import sys
import threading
import time
from collections import OrderedDict
from pathlib import Path

SUPPORTED_VIDEO_EXTS: frozenset[str] = frozenset({
    ".mp4", ".m4v", ".mkv", ".mk3d", ".webm", ".mov",
    ".3gp", ".3g2", ".3gpp",
    ".avi", ".divx", ".xvid",
    ".ts", ".m2ts", ".mts", ".m2t", ".vob", ".mpg", ".mpeg", ".m2v",
    ".flv", ".f4v", ".wmv", ".asf",
    ".ogv", ".ogg",
    ".rm", ".rmvb",
    ".mxf", ".dv",
    ".insv", ".360", ".lrv",
})

SUPPORTED_SUBTITLE_EXTS: frozenset[str] = frozenset({
    ".srt", ".ass", ".ssa", ".vtt", ".sub", ".idx",
})
_TEXT_SUBTITLE_EXTS: frozenset[str] = frozenset({".srt", ".ass", ".ssa", ".vtt"})

CONTENT_TYPES: dict[str, str] = {
    ".mp4": "video/mp4",
    ".m4v": "video/mp4",
    ".lrv": "video/mp4",
    ".insv": "video/mp4",
    ".360": "video/mp4",
    ".f4v": "video/mp4",
    ".mkv": "video/x-matroska",
    ".mk3d": "video/x-matroska",
    ".webm": "video/webm",
    ".mov": "video/quicktime",
    ".3gp": "video/3gpp",
    ".3g2": "video/3gpp2",
    ".3gpp": "video/3gpp",
    ".avi": "video/x-msvideo",
    ".divx": "video/x-msvideo",
    ".xvid": "video/x-msvideo",
    ".ts": "video/mp2t",
    ".m2ts": "video/mp2t",
    ".mts": "video/mp2t",
    ".m2t": "video/mp2t",
    ".vob": "video/mpeg",
    ".mpg": "video/mpeg",
    ".mpeg": "video/mpeg",
    ".m2v": "video/mpeg",
    ".flv": "video/x-flv",
    ".wmv": "video/x-ms-wmv",
    ".asf": "video/x-ms-asf",
    ".ogv": "video/ogg",
    ".ogg": "video/ogg",
    ".rm": "application/vnd.rn-realmedia",
    ".rmvb": "application/vnd.rn-realmedia-vbr",
    ".mxf": "application/mxf",
    ".dv": "video/x-dv",
}

DIRECT_CONTAINERS: frozenset[str] = frozenset({
    ".mp4", ".m4v", ".webm", ".mov", ".3gp", ".3g2", ".3gpp",
})
ANDROID_VIDEO_CODECS: frozenset[str] = frozenset({"h264", "hevc", "vp8", "vp9", "av1"})
ANDROID_AUDIO_CODECS: frozenset[str] = frozenset({"", "aac", "opus", "vorbis", "flac", "mp3"})
HDR_TRANSFERS: frozenset[str] = frozenset({"smpte2084", "pq", "hdr10", "hdr10+", "arib-std-b67", "hlg"})
_DOVI_CODEC_PREFIXES: tuple[str, ...] = ("dvhe", "dvh1", "dav1", "dva1", "dvav")
ALLOWED_LGPL_ENCODERS: tuple[str, ...] = ("h264_nvenc", "hevc_nvenc", "libopenh264", "libvpx-vp9")
_ALLOWED_MODES: frozenset[str] = frozenset({"auto", "direct", "remux", "transcode"})
_ALLOWED_TONEMAP: frozenset[str] = frozenset({"auto", "on", "off"})

HDR_TONEMAP_FILTER = (
    "zscale=t=linear:npl=100,format=gbrpf32le,zscale=p=bt709,"
    "tonemap=tonemap=hable:desat=0,zscale=t=bt709:m=bt709:r=tv,format=yuv420p"
)
MAX_SUBTITLE_BYTES = 8 * 1024 * 1024
MAX_SUBTITLE_CUES = 50_000
_SUBTITLE_TIMEOUT_S = 30.0
MAX_START_S = 604800.0
MAX_PROBE_CACHE_ENTRIES = 256
_MAX_AUDIO_TRACK_INDEX = 63


class SubtitleTimeoutError(RuntimeError):
    """Raised when embedded subtitle extraction exceeds _SUBTITLE_TIMEOUT_S."""

_URI_SCHEME_RE = re.compile(r"^[a-zA-Z][a-zA-Z0-9+.-]*:")
_ASS_OVERRIDE_RE = re.compile(r"\{[^{}]*\}")
_SRT_TIME_RE = re.compile(
    r"^\s*(\d+):(\d{2}):(\d{2})[,.](\d{3})\s*-->\s*(\d+):(\d{2}):(\d{2})[,.](\d{3})(?:\s.*)?$",
    re.ASCII,
)
_VTT_TIME_RE = re.compile(
    r"^\s*(?:(\d+):)?(\d{2}):(\d{2})\.(\d{3})\s*-->\s*(?:(\d+):)?(\d{2}):(\d{2})\.(\d{3})(?:\s.*)?$",
    re.ASCII,
)
_ASS_TIME_RE = re.compile(r"^\s*(\d+):(\d{2}):(\d{2})\.(\d{1,3})\s*$", re.ASCII)
_LANG_TAG_RE = re.compile(r"^[A-Za-z]{2,3}(?:-[A-Za-z0-9]{2,8})?$")
_DEFAULT_ASS_COLS = ("Layer", "Start", "End", "Style", "Name", "MarginL", "MarginR", "MarginV", "Effect", "Text")

_probe_cache_lock = threading.Lock()
_probe_cache: OrderedDict[tuple[str, int, int], dict[str, object]] = OrderedDict()
_encoder_cache_lock = threading.Lock()
_encoder_cache: dict[str, frozenset[str]] = {}


def _validate_local_path(path: Path | str) -> str:
    raw = str(path)
    if not raw or raw.startswith("-") or _URI_SCHEME_RE.match(raw) or "\x00" in raw:
        raise ValueError(f"Invalid local media path: {raw!r}")
    return raw


def normalize_rotation_deg(deg: int | float | str | None) -> int:
    """Normalize rotation angle to 0, 90, 180, or 270 degrees."""
    if deg is None or isinstance(deg, bool):
        return 0
    try:
        val = int(round(float(deg)))
    except (ValueError, TypeError, OverflowError):
        return 0
    mod = ((val % 360) + 360) % 360
    return (((mod + 45) // 90) * 90) % 360


def effective_display_size(width: int, height: int, rotation_deg: int) -> tuple[int, int]:
    if width <= 0 or height <= 0:
        return (0, 0)
    if normalize_rotation_deg(rotation_deg) in (90, 270):
        return (height, width)
    return (width, height)


def _detect_hdr_format(color_transfer: str, codec_tag: str, codec_name: str, side_data: list[dict[str, object]]) -> str:
    tag_low = codec_tag.strip().lower()
    codec_low = codec_name.strip().lower()
    for item in side_data:
        sd_type = str(item.get("side_data_type") or "").strip().lower()
        if "dovi" in sd_type or "dolby vision" in sd_type:
            return "dolby_vision"
    if any(tag_low.startswith(p) or codec_low.startswith(p) for p in _DOVI_CODEC_PREFIXES):
        return "dolby_vision"
    if "dolbyvision" in codec_low or "dovi" in codec_low:
        return "dolby_vision"
    transfer_low = color_transfer.strip().lower()
    if transfer_low in ("smpte2084", "pq", "hdr10", "hdr10+"):
        return "hdr10"
    if transfer_low in ("arib-std-b67", "hlg"):
        return "hlg"
    return ""


def _infer_bit_depth(stream: dict[str, object]) -> int:
    raw = stream.get("bits_per_raw_sample")
    if raw is not None:
        try:
            bits = int(raw)
            if bits > 0:
                return bits
        except (ValueError, TypeError):
            pass
    pix_fmt = str(stream.get("pix_fmt") or "").strip().lower()
    if "12le" in pix_fmt or "12be" in pix_fmt or "p012" in pix_fmt:
        return 12
    if "10le" in pix_fmt or "10be" in pix_fmt or "p010" in pix_fmt:
        return 10
    return 8


def _parse_fps(rate_str: str) -> float:
    raw = (rate_str or "").strip()
    if "/" in raw:
        num_s, den_s = raw.split("/", 1)
        try:
            den = float(den_s)
            val = float(num_s) / den if den > 0 else 0.0
            return round(val, 2) if math.isfinite(val) and val > 0 else 0.0
        except ValueError:
            return 0.0
    try:
        val = float(raw)
        return round(val, 2) if math.isfinite(val) and val > 0 else 0.0
    except ValueError:
        return 0.0


def _empty_probe(path: Path) -> dict[str, object]:
    return {
        "extension": path.suffix.lower(),
        "container": "",
        "duration_s": 0.0,
        "video_codec": "",
        "codec_tag": "",
        "bit_depth": 8,
        "color_transfer": "",
        "color_primaries": "",
        "hdr_format": "",
        "rotation_deg": 0,
        "fps": 0.0,
        "width": 0,
        "height": 0,
        "effective_width": 0,
        "effective_height": 0,
        "stereo_mode_meta": "",
        "audio_tracks": [],
        "subtitle_tracks": [],
        "chapters": [],
    }


def _extract_stereo_mode_meta(
    vstream: dict[str, object],
    fmt_tags: dict[str, object],
    side_data: list[dict[str, object]],
) -> str:
    stream_tags = vstream.get("tags") if isinstance(vstream.get("tags"), dict) else {}
    for src in (stream_tags, fmt_tags):
        if not isinstance(src, dict):
            continue
        for key, val in src.items():
            if str(key).strip().lower() == "stereo_mode" and str(val).strip():
                return str(val).strip().lower()
    st3d_type = ""
    proj_type = ""
    for item in side_data:
        sd_type = str(item.get("side_data_type") or "").strip().lower()
        if sd_type == "stereo 3d" and item.get("type"):
            st3d_type = str(item.get("type")).strip().lower()
        elif "spherical" in sd_type and item.get("projection"):
            proj_type = str(item.get("projection")).strip().lower()
    if proj_type and st3d_type:
        return f"{proj_type}:{st3d_type}"
    return st3d_type or proj_type


def _extract_rotation_deg(vstream: dict[str, object], side_data: list[dict[str, object]]) -> int:
    for item in side_data:
        rot = item.get("rotation")
        if rot is not None:
            # FFmpeg Display Matrix rotation is CCW-positive (-90 = rotate 90 deg CW to display upright).
            try:
                return normalize_rotation_deg(-float(rot))  # type: ignore[arg-type]
            except (ValueError, TypeError, OverflowError):
                return 0
    tags = vstream.get("tags")
    if isinstance(tags, dict):
        for key, val in tags.items():
            if str(key).strip().lower() == "rotate":
                return normalize_rotation_deg(val)  # type: ignore[arg-type]
    return 0


def parse_ffprobe_json(payload: dict[str, object], path: Path) -> dict[str, object]:
    """Parse raw ffprobe JSON dict into normalized media metadata."""
    result = _empty_probe(path)
    fmt = payload.get("format") if isinstance(payload.get("format"), dict) else {}
    fmt_tags = fmt.get("tags") if isinstance(fmt.get("tags"), dict) else {}
    result["container"] = str(fmt.get("format_name") or "").strip().lower()
    try:
        dur = float(fmt.get("duration") or 0.0)
        result["duration_s"] = round(dur, 3) if math.isfinite(dur) and dur > 0 else 0.0
    except (ValueError, TypeError):
        result["duration_s"] = 0.0

    streams = payload.get("streams") if isinstance(payload.get("streams"), list) else []
    audio_tracks: list[dict[str, object]] = []
    subtitle_tracks: list[dict[str, object]] = []
    got_video = False
    for raw_st in streams:
        if not isinstance(raw_st, dict):
            continue
        codec_type = str(raw_st.get("codec_type") or "").strip().lower()
        tags = raw_st.get("tags") if isinstance(raw_st.get("tags"), dict) else {}
        disp = raw_st.get("disposition") if isinstance(raw_st.get("disposition"), dict) else {}
        is_default = bool(disp.get("default"))
        lang = str(tags.get("language") or tags.get("LANGUAGE") or "").strip().lower()
        title = str(tags.get("title") or tags.get("TITLE") or "").strip()

        if codec_type == "video" and not got_video and not disp.get("attached_pic"):
            got_video = True
            side_data_raw = raw_st.get("side_data_list")
            side_data = [x for x in side_data_raw if isinstance(x, dict)] if isinstance(side_data_raw, list) else []
            vcodec = str(raw_st.get("codec_name") or "").strip().lower()
            codec_tag = str(raw_st.get("codec_tag_string") or "").strip().lower()
            color_transfer = str(raw_st.get("color_transfer") or "").strip().lower()
            color_primaries = str(raw_st.get("color_primaries") or "").strip().lower()
            width = int(raw_st.get("width") or 0)
            height = int(raw_st.get("height") or 0)
            rot_deg = _extract_rotation_deg(raw_st, side_data)
            eff_w, eff_h = effective_display_size(width, height, rot_deg)
            result.update({
                "video_codec": vcodec,
                "codec_tag": codec_tag,
                "bit_depth": _infer_bit_depth(raw_st),
                "color_transfer": color_transfer,
                "color_primaries": color_primaries,
                "hdr_format": _detect_hdr_format(color_transfer, codec_tag, vcodec, side_data),
                "rotation_deg": rot_deg,
                "fps": _parse_fps(str(raw_st.get("r_frame_rate") or raw_st.get("avg_frame_rate") or "")),
                "width": width,
                "height": height,
                "effective_width": eff_w,
                "effective_height": eff_h,
                "stereo_mode_meta": _extract_stereo_mode_meta(raw_st, fmt_tags, side_data),
            })
        elif codec_type == "audio":
            audio_tracks.append({
                "index": len(audio_tracks),
                "stream_index": int(raw_st.get("index") or 0),
                "codec": str(raw_st.get("codec_name") or "").strip().lower(),
                "channels": int(raw_st.get("channels") or 0),
                "language": lang,
                "title": title,
                "default": is_default,
            })
        elif codec_type == "subtitle":
            subtitle_tracks.append({
                "index": len(subtitle_tracks),
                "stream_index": int(raw_st.get("index") or 0),
                "codec": str(raw_st.get("codec_name") or "").strip().lower(),
                "language": lang,
                "title": title,
                "default": is_default,
                "source": "embedded",
            })

    chapters: list[dict[str, object]] = []
    raw_chapters = payload.get("chapters") if isinstance(payload.get("chapters"), list) else []
    for idx, ch in enumerate(raw_chapters):
        if not isinstance(ch, dict):
            continue
        ch_tags = ch.get("tags") if isinstance(ch.get("tags"), dict) else {}
        try:
            start_s = round(float(ch.get("start_time") or 0.0), 3)
            end_s = round(float(ch.get("end_time") or 0.0), 3)
        except (ValueError, TypeError):
            continue
        chapters.append({
            "id": int(ch.get("id") if ch.get("id") is not None else idx),
            "title": str(ch_tags.get("title") or f"Chapter {idx + 1}").strip(),
            "start_s": max(0.0, start_s),
            "end_s": max(0.0, end_s),
        })

    result["audio_tracks"] = audio_tracks
    result["subtitle_tracks"] = subtitle_tracks
    result["chapters"] = chapters
    return result


def probe_media_streams(path: Path) -> dict[str, object]:
    """Probe media streams via ffprobe JSON with bounded (path, mtime_ns, size) cache."""
    resolved = path.expanduser().resolve()
    try:
        st = resolved.stat()
    except OSError:
        return _empty_probe(resolved)

    cache_key = (str(resolved), st.st_mtime_ns, st.st_size)
    with _probe_cache_lock:
        cached = _probe_cache.get(cache_key)
        if cached is not None:
            _probe_cache.move_to_end(cache_key)
            return copy.deepcopy(cached)

    ffprobe = shutil.which("ffprobe")
    if not ffprobe:
        parsed = _empty_probe(resolved)
    else:
        try:
            safe_in = _validate_local_path(resolved)
            proc = subprocess.run(
                [
                    ffprobe, "-v", "error",
                    "-print_format", "json",
                    "-show_format", "-show_streams", "-show_chapters",
                    safe_in,
                ],
                capture_output=True,
                text=True,
                timeout=10,
                check=False,
            )
            if proc.returncode != 0 or not (proc.stdout or "").strip():
                parsed = _empty_probe(resolved)
            else:
                data = json.loads(proc.stdout)
                parsed = parse_ffprobe_json(data, resolved) if isinstance(data, dict) else _empty_probe(resolved)
        except (OSError, ValueError, json.JSONDecodeError, subprocess.TimeoutExpired):
            parsed = _empty_probe(resolved)

    with _probe_cache_lock:
        _probe_cache[cache_key] = parsed
        _probe_cache.move_to_end(cache_key)
        while len(_probe_cache) > MAX_PROBE_CACHE_ENTRIES:
            _probe_cache.popitem(last=False)
    return copy.deepcopy(parsed)


def clear_probe_cache() -> None:
    with _probe_cache_lock:
        _probe_cache.clear()


def _probe_hw_encoder_usable(ffmpeg: str, encoder: str) -> bool:
    """Verify hardware encoders (e.g. h264_nvenc) actually initialize on this host (not just compiled in)."""
    try:
        proc = subprocess.run(
            [
                ffmpeg, "-hide_banner", "-loglevel", "error",
                "-f", "lavfi", "-i", "color=c=black:s=64x64:r=1:d=0.05",
                "-frames:v", "1", "-c:v", encoder, "-f", "null", "-",
            ],
            capture_output=True,
            timeout=10,
            check=False,
        )
        return proc.returncode == 0
    except (OSError, subprocess.TimeoutExpired):
        return False


def _available_lgpl_encoders() -> frozenset[str]:
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        return frozenset()
    with _encoder_cache_lock:
        cached = _encoder_cache.get(ffmpeg)
        if cached is not None:
            return cached
    found: set[str] = set()
    try:
        proc = subprocess.run(
            [ffmpeg, "-hide_banner", "-encoders"],
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
        if proc.returncode == 0:
            for line in (proc.stdout or "").splitlines():
                parts = line.split()
                if len(parts) >= 2 and parts[1] in ALLOWED_LGPL_ENCODERS:
                    enc = parts[1]
                    if enc.endswith("_nvenc") and not _probe_hw_encoder_usable(ffmpeg, enc):
                        continue
                    found.add(enc)
    except (OSError, subprocess.TimeoutExpired):
        pass
    result = frozenset(found)
    with _encoder_cache_lock:
        _encoder_cache[ffmpeg] = result
    return result


def select_lgpl_encoder(encoder: str = "auto") -> str:
    req = (encoder or "auto").strip().lower()
    if req != "auto":
        if req not in ALLOWED_LGPL_ENCODERS:
            raise ValueError(f"Unsupported or disallowed encoder: {encoder!r}")
        return req
    avail = _available_lgpl_encoders()
    for cand in ALLOWED_LGPL_ENCODERS:
        if cand in avail:
            return cand
    return "libopenh264"


def plan_playback_strategy(
    probe: dict[str, object],
    requested_mode: str = "auto",
    *,
    encoder: str = "auto",
) -> dict[str, object]:
    """Select direct, remux, or LGPL-safe transcode playback strategy from probe metadata."""
    req = (requested_mode or "auto").strip().lower()
    if req not in _ALLOWED_MODES:
        raise ValueError(f"Invalid playback mode: {requested_mode!r}")

    ext = str(probe.get("extension") or "").strip().lower()
    vcodec = str(probe.get("video_codec") or "").strip().lower()
    bit_depth = int(probe.get("bit_depth") or 8)
    hdr_format = str(probe.get("hdr_format") or "").strip().lower()
    rotation_deg = normalize_rotation_deg(probe.get("rotation_deg"))  # type: ignore[arg-type]
    width = int(probe.get("width") or 0)
    height = int(probe.get("height") or 0)
    eff_w = int(probe.get("effective_width") or 0) or effective_display_size(width, height, rotation_deg)[0]
    eff_h = int(probe.get("effective_height") or 0) or effective_display_size(width, height, rotation_deg)[1]

    audio_tracks = probe.get("audio_tracks") if isinstance(probe.get("audio_tracks"), list) else []
    primary_audio = audio_tracks[0] if audio_tracks and isinstance(audio_tracks[0], dict) else {}
    acodec = str(primary_audio.get("codec") or "").strip().lower()
    achannels = int(primary_audio.get("channels") or 0)

    needs_hdr_tonemap = hdr_format in ("hdr10", "hlg", "dolby_vision")
    needs_downscale = eff_w > 3840 or eff_h > 2160
    needs_transcode = (
        (bool(vcodec) and vcodec not in ANDROID_VIDEO_CODECS)
        or needs_hdr_tonemap
        or needs_downscale
        or (vcodec == "h264" and bit_depth > 8)
    )
    needs_remux = (
        (bool(ext) and ext not in DIRECT_CONTAINERS)
        or (acodec not in ANDROID_AUDIO_CODECS)
    )

    if req == "auto":
        mode = "transcode" if needs_transcode else ("remux" if needs_remux else "direct")
    else:
        mode = req

    chosen_encoder = select_lgpl_encoder(encoder) if mode == "transcode" else "copy"
    target_audio_channels = 6 if achannels >= 6 else 2
    return {
        "mode": mode,
        "encoder": chosen_encoder,
        "needs_hdr_tonemap": needs_hdr_tonemap,
        "needs_downscale": needs_downscale,
        "rotation_deg": rotation_deg,
        "audio_channels": target_audio_channels,
        "hdr_format": hdr_format,
    }


def _validate_start_s(start_s: float | int) -> float:
    if isinstance(start_s, bool) or not isinstance(start_s, (int, float)):
        raise ValueError(f"Invalid start_s: {start_s!r}")
    val = float(start_s)
    if not math.isfinite(val) or val < 0.0 or val > MAX_START_S:
        raise ValueError(f"start_s must be finite and in [0, {MAX_START_S}]: {start_s!r}")
    return val


def _validate_audio_index(audio_index: int | None) -> int | None:
    if audio_index is None:
        return None
    if isinstance(audio_index, bool) or not isinstance(audio_index, int):
        raise ValueError(f"Invalid audio_index: {audio_index!r}")
    if audio_index < 0 or audio_index > _MAX_AUDIO_TRACK_INDEX:
        raise ValueError(f"audio_index out of range: {audio_index}")
    return audio_index


def build_stream_ffmpeg_argv(
    path: Path | str,
    strategy: str | dict[str, object],
    *,
    audio_index: int | None = None,
    tonemap: str = "auto",
    start_s: float = 0.0,
    encoder: str = "auto",
) -> list[str]:
    """Build strict zero-shell LGPL-safe fragmented-MP4 ffmpeg argv for remux or transcode."""
    safe_in = _validate_local_path(path)
    safe_start = _validate_start_s(start_s)
    safe_audio = _validate_audio_index(audio_index)
    tm = (tonemap or "auto").strip().lower()
    if tm not in _ALLOWED_TONEMAP:
        raise ValueError(f"Invalid tonemap option: {tonemap!r}")

    if isinstance(strategy, dict):
        mode = str(strategy.get("mode") or "").strip().lower()
        enc_req = str(strategy.get("encoder") or encoder) if encoder == "auto" else encoder
        needs_tm = bool(strategy.get("needs_hdr_tonemap"))
        needs_scale = bool(strategy.get("needs_downscale"))
        rot_deg = normalize_rotation_deg(strategy.get("rotation_deg"))  # type: ignore[arg-type]
        audio_ch = 6 if int(strategy.get("audio_channels") or 2) >= 6 else 2
    else:
        mode = str(strategy).strip().lower()
        enc_req = encoder
        needs_tm = False
        needs_scale = False
        rot_deg = 0
        audio_ch = 2

    if mode not in ("remux", "transcode"):
        raise ValueError(f"Streaming ffmpeg argv requires 'remux' or 'transcode', got {mode!r}")

    audio_map = f"0:a:{safe_audio}?" if safe_audio is not None else "0:a:0?"
    argv = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin"]
    if safe_start > 0.0:
        argv += ["-ss", f"{safe_start:.3f}"]

    if mode == "transcode" and rot_deg in (90, 180, 270):
        # Clear source Display Matrix so FFmpeg does not propagate stale rotation side data after transpose.
        argv += ["-noautorotate", "-display_rotation", "0"]
    argv += ["-i", safe_in, "-map", "0:v:0", "-map", audio_map]

    audio_bitrate = "384k" if audio_ch >= 6 else "192k"
    if mode == "remux":
        argv += [
            "-c:v", "copy",
            "-c:a", "aac", "-ac", str(audio_ch), "-b:a", audio_bitrate,
            "-movflags", "frag_keyframe+empty_moov+default_base_moof",
            "-f", "mp4", "pipe:1",
        ]
        return argv

    chosen_enc = select_lgpl_encoder(enc_req)
    vf_parts: list[str] = []
    if rot_deg == 90:
        vf_parts.append("transpose=1")
    elif rot_deg == 270:
        vf_parts.append("transpose=2")
    elif rot_deg == 180:
        vf_parts.append("transpose=2,transpose=2")

    apply_tonemap = (tm == "on") or (tm == "auto" and needs_tm)
    if apply_tonemap:
        vf_parts.append(HDR_TONEMAP_FILTER)
    if needs_scale:
        vf_parts.append("scale='min(3840,iw)':'min(2160,ih)':force_original_aspect_ratio=decrease:force_divisible_by=2")
    if not apply_tonemap:
        vf_parts.append("format=yuv420p")

    argv += ["-vf", ",".join(vf_parts)]
    if rot_deg in (90, 180, 270):
        argv += ["-metadata:s:v:0", "rotate=0"]

    if chosen_enc == "h264_nvenc":
        argv += ["-c:v", "h264_nvenc", "-preset", "p4", "-cq", "23"]
    elif chosen_enc == "hevc_nvenc":
        argv += ["-c:v", "hevc_nvenc", "-preset", "p4", "-cq", "23", "-tag:v", "hvc1"]
    elif chosen_enc == "libopenh264":
        argv += ["-c:v", "libopenh264", "-b:v", "6M"]
    else:
        argv += ["-c:v", "libvpx-vp9", "-deadline", "realtime", "-cpu-used", "4", "-b:v", "6M"]

    argv += [
        "-c:a", "aac", "-ac", str(audio_ch), "-b:a", audio_bitrate,
        "-movflags", "frag_keyframe+empty_moov+default_base_moof",
        "-f", "mp4", "pipe:1",
    ]
    return argv


def find_subtitle_sidecars(media_path: Path) -> list[dict[str, object]]:
    """Find non-symlink sibling subtitle sidecars matching <stem>.<ext> or <stem>.<lang>.<ext>."""
    parent = media_path.parent
    if not parent.is_dir():
        return []
    stem = media_path.stem
    prefix = f"{stem}."
    found: list[dict[str, object]] = []
    for entry in sorted(parent.iterdir(), key=lambda p: p.name.lower()):
        if entry.name.startswith(".") or entry.is_symlink() or not entry.is_file():
            continue
        ext = entry.suffix.lower()
        if ext not in SUPPORTED_SUBTITLE_EXTS:
            continue
        if not entry.name.startswith(prefix):
            continue
        mid = entry.name[len(stem):-len(ext)]
        if mid == "":
            lang = ""
        elif mid.startswith(".") and _LANG_TAG_RE.fullmatch(mid[1:]):
            lang = mid[1:].lower()
        else:
            continue
        idx = len(found)
        found.append({
            "id": f"sidecar-{idx}",
            "filename": entry.name,
            "path": str(entry),
            "format": ext.lstrip("."),
            "language": lang,
            "source": "sidecar",
        })
    return found


def _format_vtt_ms(total_ms: int) -> str:
    hrs, rem = divmod(total_ms, 3_600_000)
    mins, rem = divmod(rem, 60_000)
    secs, ms = divmod(rem, 1000)
    return f"{hrs:02d}:{mins:02d}:{secs:02d}.{ms:03d}"


def _to_ms(h_s: str, m_s: str, s_s: str, ms_s: str) -> int | None:
    try:
        h, m, s, ms = int(h_s), int(m_s), int(s_s), int(ms_s)
    except ValueError:
        return None
    if h < 0 or not (0 <= m <= 59) or not (0 <= s <= 59) or not (0 <= ms <= 999):
        return None
    return ((h * 3600) + (m * 60) + s) * 1000 + ms


def _parse_ass_ms(raw: str) -> int | None:
    m = _ASS_TIME_RE.fullmatch(raw.strip())
    if not m:
        return None
    frac = m.group(4)
    ms_s = (frac + "00")[:3] if len(frac) < 3 else frac[:3]
    return _to_ms(m.group(1), m.group(2), m.group(3), ms_s)


def _clean_sub_text(raw: str) -> str:
    cleaned = _ASS_OVERRIDE_RE.sub("", raw)
    lines = [line.strip() for line in cleaned.split("\n")]
    return "\n".join(line for line in lines if line)


def _convert_text_subtitle_to_webvtt(raw: str, ext: str) -> str:
    text = raw.lstrip("\ufeff").replace("\r\n", "\n").replace("\r", "\n")
    if ext == ".vtt":
        stripped = text.strip()
        base = stripped if stripped.startswith("WEBVTT") else f"WEBVTT\n\n{stripped}"
        out_blocks: list[str] = []
        cue_count = 0
        for block in re.split(r"\n{2,}", base):
            if "-->" in block:
                if cue_count >= MAX_SUBTITLE_CUES:
                    break
                cue_count += 1
            out_blocks.append(block)
        return "\n\n".join(out_blocks) + "\n"

    cues: list[tuple[int, int, str]] = []
    if ext == ".srt":
        for block in re.split(r"\n{2,}", text.strip()):
            if len(cues) >= MAX_SUBTITLE_CUES:
                break
            lines = block.split("\n")
            if not lines:
                continue
            t_idx = 1 if len(lines) > 1 and lines[0].strip().isascii() and lines[0].strip().isdigit() else 0
            m = _SRT_TIME_RE.fullmatch(lines[t_idx])
            if not m:
                continue
            start_ms = _to_ms(m.group(1), m.group(2), m.group(3), m.group(4))
            end_ms = _to_ms(m.group(5), m.group(6), m.group(7), m.group(8))
            if start_ms is None or end_ms is None or end_ms <= start_ms:
                continue
            body = _clean_sub_text("\n".join(lines[t_idx + 1 :]))
            if body:
                cues.append((start_ms, end_ms, body))
    elif ext in (".ass", ".ssa"):
        in_events = False
        saw_section = False
        cols = _DEFAULT_ASS_COLS
        for raw_line in text.split("\n"):
            if len(cues) >= MAX_SUBTITLE_CUES:
                break
            line = raw_line.strip()
            if line.startswith("[") and line.endswith("]"):
                saw_section = True
                in_events = line.lower() == "[events]"
                continue
            if saw_section and not in_events:
                continue
            if line.lower().startswith("format:"):
                parsed = tuple(p.strip() for p in line.split(":", 1)[1].split(",") if p.strip())
                if parsed:
                    cols = parsed
                continue
            if not line.lower().startswith("dialogue:"):
                continue
            lower_cols = [c.lower() for c in cols]
            if "start" not in lower_cols or "end" not in lower_cols or "text" not in lower_cols:
                continue
            s_idx, e_idx, t_idx = lower_cols.index("start"), lower_cols.index("end"), lower_cols.index("text")
            fields = line.split(":", 1)[1].lstrip().split(",", len(cols) - 1)
            if len(fields) <= max(s_idx, e_idx, t_idx):
                continue
            start_ms = _parse_ass_ms(fields[s_idx])
            end_ms = _parse_ass_ms(fields[e_idx])
            if start_ms is None or end_ms is None or end_ms <= start_ms:
                continue
            body = _clean_sub_text(fields[t_idx].replace("\\N", "\n").replace("\\n", "\n").replace("\\h", " "))
            if body:
                cues.append((start_ms, end_ms, body))
    else:
        raise ValueError(f"Unsupported text subtitle extension: {ext!r}")

    cues.sort(key=lambda item: (item[0], item[1]))
    out = ["WEBVTT"]
    for start_ms, end_ms, body in cues:
        out.append(f"\n{_format_vtt_ms(start_ms)} --> {_format_vtt_ms(end_ms)}\n{body}")
    return "\n".join(out) + "\n"


def extract_subtitle_webvtt(
    path: Path,
    track_index: int = 0,
    sidecar_path: Path | None = None,
) -> str:
    """Convert a sibling text subtitle sidecar or extract an embedded subtitle track to WebVTT."""
    if sidecar_path is not None:
        if sidecar_path.parent.resolve() != path.parent.resolve():
            raise ValueError("Subtitle sidecar must reside in the same directory as media")
        if sidecar_path.is_symlink() or not sidecar_path.is_file():
            raise FileNotFoundError(f"Subtitle sidecar not found: {sidecar_path.name}")
        ext = sidecar_path.suffix.lower()
        if ext not in _TEXT_SUBTITLE_EXTS:
            raise ValueError(f"Subtitle sidecar format cannot convert to WebVTT: {ext!r}")
        open_flags = os.O_RDONLY | getattr(os, "O_NOFOLLOW", 0) | getattr(os, "O_NONBLOCK", 0)
        try:
            fd = os.open(str(sidecar_path), open_flags)
        except OSError as exc:
            if exc.errno == errno.ELOOP:
                raise FileNotFoundError(f"Subtitle sidecar symlink rejected: {sidecar_path.name}") from exc
            raise FileNotFoundError(f"Subtitle sidecar not found: {sidecar_path.name}") from exc
        with os.fdopen(fd, "rb") as fh:
            st = os.fstat(fh.fileno())
            if not stat.S_ISREG(st.st_mode):
                raise FileNotFoundError(f"Subtitle sidecar not a regular file: {sidecar_path.name}")
            if st.st_size > MAX_SUBTITLE_BYTES:
                raise ValueError("Subtitle sidecar exceeds maximum allowed size")
            raw_bytes = fh.read(MAX_SUBTITLE_BYTES + 1)
        if len(raw_bytes) > MAX_SUBTITLE_BYTES:
            raise ValueError("Subtitle sidecar exceeds maximum allowed size")
        text = raw_bytes.decode("utf-8-sig", errors="replace")
        return _convert_text_subtitle_to_webvtt(text, ext)

    if isinstance(track_index, bool) or not isinstance(track_index, int) or track_index < 0 or track_index > _MAX_AUDIO_TRACK_INDEX:
        raise ValueError(f"Invalid subtitle track_index: {track_index!r}")
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        raise RuntimeError("ffmpeg not found on PATH")
    safe_in = _validate_local_path(path.expanduser().resolve())
    proc = subprocess.Popen(
        [
            ffmpeg, "-hide_banner", "-loglevel", "error", "-nostdin",
            "-i", safe_in,
            "-map", f"0:s:{track_index}",
            "-f", "webvtt",
            "pipe:1",
        ],
        stdout=subprocess.PIPE,
        stderr=subprocess.DEVNULL,
    )
    buf = bytearray()
    exceeded = False
    timed_out = False
    read_failed = False
    completed_read = False
    deadline = time.monotonic() + _SUBTITLE_TIMEOUT_S
    selector: selectors.BaseSelector | None = None
    try:
        if proc.stdout is not None:
            read_fn = getattr(proc.stdout, "read1", proc.stdout.read)
            stdout_fd: int | None = None
            if sys.platform != "win32":
                try:
                    raw_fd = proc.stdout.fileno()
                except (AttributeError, OSError, ValueError):
                    raw_fd = None
                if isinstance(raw_fd, int) and not isinstance(raw_fd, bool) and raw_fd >= 0:
                    stdout_fd = raw_fd
                    selector = selectors.DefaultSelector()
                    selector.register(stdout_fd, selectors.EVENT_READ)
            while True:
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    timed_out = True
                    break
                if selector is not None:
                    try:
                        events = selector.select(timeout=remaining)
                    except InterruptedError:
                        continue
                    except (OSError, ValueError):
                        read_failed = True
                        break
                    if not events:
                        timed_out = True
                        break
                want = min(65536, (MAX_SUBTITLE_BYTES + 1) - len(buf))
                chunk = read_fn(want)
                if not chunk:
                    break
                buf.extend(chunk)
                if len(buf) > MAX_SUBTITLE_BYTES:
                    exceeded = True
                    break
        completed_read = not exceeded and not timed_out and not read_failed
    finally:
        if selector is not None:
            try:
                selector.close()
            except OSError:
                pass
        if proc.stdout is not None:
            try:
                proc.stdout.close()
            except OSError:
                pass
        if completed_read:
            remaining = max(0.1, deadline - time.monotonic())
            try:
                proc.wait(timeout=remaining)
            except subprocess.TimeoutExpired:
                timed_out = True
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
        elif proc.poll() is None:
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
    if exceeded:
        raise ValueError("subtitle exceeds size limit")
    if timed_out:
        raise SubtitleTimeoutError("Embedded subtitle extraction timed out")
    if read_failed or proc.returncode != 0:
        raise RuntimeError("Embedded subtitle extraction failed")
    if buf.count(b"-->") > MAX_SUBTITLE_CUES:
        raise ValueError("subtitle exceeds cue limit")
    return buf.decode("utf-8", errors="replace")
