# SPDX-License-Identifier: MIT
"""Pure-stdlib RGBA scanline rasterizer for the Chaos VR Green Lantern + Voxel Emerald crest.

Uses 1-sample center-point even-odd scanline fill intended for crisp icon fidelity at >= 32px.
"""
from __future__ import annotations

import math
import re
import struct
import zlib
from pathlib import Path

CANVAS_DP = 108.0
DEFAULT_SIZE = 256
MAX_SIZE = 2048
SAFE_VIEWPORT_MIN_DP = 18.0
SAFE_VIEWPORT_MAX_DP = 90.0

BG_HEX = "#FFFFFF"
TITANIUM_HEX = "#526378"
DEEP_NAVY_HEX = "#00335C"
EMERALD_PRIMARY_HEX = "#3C8527"
EMERALD_LUMINOUS_HEX = "#4ADE32"

GREEN_LANTERN_PATHS: tuple[tuple[str, str], ...] = (
    (
        TITANIUM_HEX,
        "M34.875,32.625L73.125,32.625L77.625,37.125L77.625,40.5L69.75,40.5L67.5,38.25L40.5,38.25L38.25,40.5L30.375,40.5L30.375,37.125Z",
    ),
    (
        DEEP_NAVY_HEX,
        "M34.875,75.375L73.125,75.375L77.625,70.875L77.625,67.5L69.75,67.5L67.5,69.75L40.5,69.75L38.25,67.5L30.375,67.5L30.375,70.875Z",
    ),
    (
        EMERALD_PRIMARY_HEX,
        "M42.1875,42.1875L65.8125,42.1875L72,48.375L72,59.625L65.8125,65.8125L42.1875,65.8125L36,59.625L36,48.375Z "
        "M44.4375,47.25L63.5625,47.25L66.9375,50.625L66.9375,57.375L63.5625,60.75L44.4375,60.75L41.0625,57.375L41.0625,50.625Z",
    ),
    (
        EMERALD_PRIMARY_HEX,
        "M48.375,50.625L59.625,50.625L61.3125,52.3125L61.3125,55.6875L59.625,57.375L48.375,57.375L46.6875,55.6875L46.6875,52.3125Z",
    ),
    (
        EMERALD_LUMINOUS_HEX,
        "M49.5,51.75L58.5,51.75L59.625,52.875L59.625,55.125L58.5,56.25L49.5,56.25L48.375,55.125L48.375,52.875Z",
    ),
)

_TOKEN_RE = re.compile(r"[A-Za-z]|[-+]?(?:\d*\.\d+|\d+)(?:[eE][-+]?\d+)?")


def _hex_to_rgba(color_hex: str) -> bytes:
    clean = color_hex.lstrip("#")
    if len(clean) != 6:
        raise ValueError(f"Expected 6-digit hex color, got {color_hex!r}")
    return bytes((int(clean[0:2], 16), int(clean[2:4], 16), int(clean[4:6], 16), 255))


def _parse_subpaths(path_data: str) -> list[list[tuple[float, float]]]:
    tokens = _TOKEN_RE.findall(path_data)
    if not tokens:
        raise ValueError("empty SVG path data")
    polys: list[list[tuple[float, float]]] = []
    current: list[tuple[float, float]] = []
    cmd = ""
    i = 0
    while i < len(tokens):
        tok = tokens[i]
        if tok.isalpha():
            if tok not in ("M", "L", "Z"):
                raise ValueError(f"unsupported SVG path command: {tok!r}")
            cmd = tok
            i += 1
            if cmd == "Z":
                if len(current) < 3:
                    raise ValueError("subpath has fewer than 3 vertices")
                polys.append(current)
                current = []
                cmd = ""
            elif cmd == "M" and current:
                if len(current) < 3:
                    raise ValueError("subpath has fewer than 3 vertices")
                polys.append(current)
                current = []
            continue
        if cmd not in ("M", "L"):
            raise ValueError(f"unexpected coordinate under command {cmd!r}")
        if i + 1 >= len(tokens) or tokens[i + 1].isalpha():
            raise ValueError(f"odd-length coordinate tuple for command {cmd!r}")
        current.append((float(tokens[i]), float(tokens[i + 1])))
        cmd = "L"
        i += 2
    if current:
        if len(current) < 3:
            raise ValueError("subpath has fewer than 3 vertices")
        polys.append(current)
    return polys


def max_vertex_radius_dp() -> float:
    """Return maximum distance of any emblem vertex from (54, 54) in dp."""
    cx = CANVAS_DP / 2.0
    cy = CANVAS_DP / 2.0
    max_r = 0.0
    for _, d_attr in GREEN_LANTERN_PATHS:
        for poly in _parse_subpaths(d_attr):
            for x, y in poly:
                max_r = max(max_r, math.hypot(x - cx, y - cy))
    return max_r


def rasterize_rgba(
    size: int = DEFAULT_SIZE,
    *,
    viewport_min: float = SAFE_VIEWPORT_MIN_DP,
    viewport_max: float = SAFE_VIEWPORT_MAX_DP,
) -> bytes:
    """Rasterize the crest via 1-sample center-point even-odd scanlines (fidelity target >= 32px)."""
    if isinstance(size, bool) or not isinstance(size, int) or size <= 0 or size > MAX_SIZE:
        raise ValueError(f"size must be an int in 1..{MAX_SIZE}, got {size!r}")
    if (
        not math.isfinite(viewport_min)
        or not math.isfinite(viewport_max)
        or viewport_max <= viewport_min
    ):
        raise ValueError("viewport bounds must be finite and viewport_max must exceed viewport_min")

    bg_rgba = _hex_to_rgba(BG_HEX)
    buf = bytearray(bg_rgba * (size * size))
    span = viewport_max - viewport_min
    inv_size = span / float(size)
    row_stride = size * 4

    layers: list[tuple[bytes, list[tuple[float, float, float, float]]]] = []
    for color_hex, d_attr in GREEN_LANTERN_PATHS:
        edges: list[tuple[float, float, float, float]] = []
        for poly in _parse_subpaths(d_attr):
            count = len(poly)
            for idx in range(count):
                x1, y1 = poly[idx]
                x2, y2 = poly[(idx + 1) % count]
                if y1 != y2:
                    edges.append((x1, y1, x2, y2))
        layers.append((_hex_to_rgba(color_hex), edges))

    for py in range(size):
        y = viewport_min + (py + 0.5) * inv_size
        row_offset = py * row_stride
        for rgba, edges in layers:
            xs: list[float] = []
            for x1, y1, x2, y2 in edges:
                if (y1 > y) != (y2 > y):
                    xs.append(x1 + (y - y1) * (x2 - x1) / (y2 - y1))
            if not xs:
                continue
            xs.sort()
            for i in range(0, len(xs) - 1, 2):
                x_lo = xs[i]
                x_hi = xs[i + 1]
                px_start = max(0, math.ceil((x_lo - viewport_min) / inv_size - 0.5))
                px_end = min(size, math.ceil((x_hi - viewport_min) / inv_size - 0.5))
                if px_end > px_start:
                    start_b = row_offset + px_start * 4
                    end_b = row_offset + px_end * 4
                    buf[start_b:end_b] = rgba * (px_end - px_start)
    return bytes(buf)


def color_distribution(rgba: bytes, size: int = DEFAULT_SIZE) -> dict[str, float]:
    """Return exact percentage share for every RGBA hex color in the image."""
    expected = size * size * 4
    if len(rgba) != expected:
        raise ValueError(f"Expected {expected} RGBA bytes, got {len(rgba)}")
    counts: dict[str, int] = {}
    mv = memoryview(rgba)
    for offset in range(0, expected, 4):
        key = f"#{mv[offset]:02X}{mv[offset + 1]:02X}{mv[offset + 2]:02X}"
        counts[key] = counts.get(key, 0) + 1
    total = float(size * size)
    return {k: (100.0 * v / total) for k, v in sorted(counts.items())}


def _png_chunk(chunk_type: bytes, data: bytes) -> bytes:
    crc = zlib.crc32(chunk_type + data) & 0xFFFFFFFF
    return struct.pack(">I", len(data)) + chunk_type + data + struct.pack(">I", crc)


def encode_rgb_png_bytes(rgba: bytes, size: int = DEFAULT_SIZE) -> bytes:
    """Encode a square RGBA buffer into an opaque 24-bit RGB PNG (color_type=2, ITMS-90717 safe)."""
    row_stride = size * 4
    if len(rgba) != size * row_stride:
        raise ValueError("RGBA buffer length does not match size")
    raw = bytearray()
    for py in range(size):
        raw.append(0)
        row = rgba[py * row_stride:(py + 1) * row_stride]
        for x in range(0, row_stride, 4):
            raw.extend(row[x:x + 3])
    ihdr = struct.pack(">IIBBBBB", size, size, 8, 2, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + _png_chunk(b"IHDR", ihdr)
        + _png_chunk(b"IDAT", zlib.compress(bytes(raw), level=6))
        + _png_chunk(b"IEND", b"")
    )


def encode_png_bytes(rgba: bytes, size: int = DEFAULT_SIZE) -> bytes:
    """Encode a square RGBA buffer into a valid PNG byte stream (pure stdlib)."""
    row_stride = size * 4
    if len(rgba) != size * row_stride:
        raise ValueError("RGBA buffer length does not match size")
    raw = bytearray()
    for py in range(size):
        raw.append(0)
        start = py * row_stride
        raw.extend(rgba[start:start + row_stride])
    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    return (
        b"\x89PNG\r\n\x1a\n"
        + _png_chunk(b"IHDR", ihdr)
        + _png_chunk(b"IDAT", zlib.compress(bytes(raw), level=6))
        + _png_chunk(b"IEND", b"")
    )


def encode_ico_bytes(sizes: tuple[int, ...] = (16, 32, 48, 256)) -> bytes:
    """Encode multi-resolution PNG-backed Windows .ico bytes (pure stdlib)."""
    if not sizes:
        raise ValueError("sizes must be non-empty")
    seen: set[int] = set()
    blobs: list[tuple[int, bytes]] = []
    for sz in sizes:
        if isinstance(sz, bool) or not isinstance(sz, int) or sz <= 0 or sz > 256:
            raise ValueError(f"ICO size must be an int in 1..256, got {sz!r}")
        if sz in seen:
            raise ValueError(f"duplicate ICO size: {sz}")
        seen.add(sz)
        blobs.append((sz, encode_png_bytes(rasterize_rgba(sz), sz)))
    header = struct.pack("<HHH", 0, 1, len(blobs))
    offset = 6 + 16 * len(blobs)
    entries = bytearray()
    for sz, blob in blobs:
        dim_byte = 0 if sz == 256 else sz
        entries.extend(struct.pack("<BBBBHHII", dim_byte, dim_byte, 0, 0, 1, 32, len(blob), offset))
        offset += len(blob)
    return header + bytes(entries) + b"".join(blob for _, blob in blobs)


def write_desktop_icon_bundle(out_dir: Path) -> dict[str, Path]:
    """Write Linux PNG (256x256) and Windows multi-size ICO assets to out_dir."""
    out_dir.mkdir(parents=True, exist_ok=True)
    png_path = out_dir / "chaos-vr.png"
    ico_path = out_dir / "chaos-vr.ico"
    png_path.write_bytes(encode_png_bytes(rasterize_rgba(DEFAULT_SIZE), DEFAULT_SIZE))
    ico_path.write_bytes(encode_ico_bytes())
    return {"png": png_path, "ico": ico_path}
