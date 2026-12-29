# SPDX-License-Identifier: MIT
"""Pure-stdlib 256x256 RGBA scanline rasterizer for the Chaos VR Green Lantern + Voxel Emerald crest."""
from __future__ import annotations

import math
import re
import struct
import zlib
from pathlib import Path

CANVAS_DP = 108.0
DEFAULT_SIZE = 256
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
        "M39.938,33.75L68.062,33.75L72,37.688L72,40.5L64.969,40.5L63,38.531L45,38.531L43.031,40.5L36,40.5L36,37.688Z",
    ),
    (
        DEEP_NAVY_HEX,
        "M72,70.312L72,67.5L64.969,67.5L63,69.469L45,69.469L43.031,67.5L36,67.5L36,70.312L39.938,74.25L68.062,74.25Z",
    ),
    (
        EMERALD_PRIMARY_HEX,
        "M45,43.875L63,43.875L68.062,48.938L68.062,59.062L63,64.125L45,64.125L39.938,59.062L39.938,48.938Z "
        "M43.875,51.188L43.875,56.812L47.25,60.188L60.75,60.188L64.125,56.812L64.125,51.188L60.75,47.812L47.25,47.812Z",
    ),
    (
        EMERALD_PRIMARY_HEX,
        "M50.625,51.188L57.375,51.188L59.062,52.875L59.062,55.125L57.375,56.812L50.625,56.812L48.938,55.125L48.938,52.875Z",
    ),
    (
        EMERALD_LUMINOUS_HEX,
        "M51.75,52.312L56.25,52.312L57.375,53.438L57.375,54.562L56.25,55.688L51.75,55.688L50.625,54.562L50.625,53.438Z",
    ),
)

_NUM_RE = re.compile(r"[-+]?\d*\.?\d+")


def _hex_to_rgba(color_hex: str) -> bytes:
    clean = color_hex.lstrip("#")
    if len(clean) != 6:
        raise ValueError(f"Expected 6-digit hex color, got {color_hex!r}")
    return bytes((int(clean[0:2], 16), int(clean[2:4], 16), int(clean[4:6], 16), 255))


def _parse_subpaths(path_data: str) -> list[list[tuple[float, float]]]:
    polys: list[list[tuple[float, float]]] = []
    for chunk in path_data.split("M"):
        chunk = chunk.strip()
        if not chunk:
            continue
        nums = [float(tok) for tok in _NUM_RE.findall(chunk)]
        if len(nums) >= 6 and len(nums) % 2 == 0:
            polys.append([(nums[i], nums[i + 1]) for i in range(0, len(nums), 2)])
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
    """Rasterize the Green Lantern + Voxel Emerald crest via even-odd scanline spans."""
    if size <= 0:
        raise ValueError(f"size must be positive, got {size}")
    if viewport_max <= viewport_min:
        raise ValueError("viewport_max must exceed viewport_min")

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
    blobs: list[tuple[int, bytes]] = []
    for sz in sizes:
        if sz <= 0 or sz > 256:
            raise ValueError(f"ICO size must be in 1..256, got {sz}")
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
