# SPDX-License-Identifier: MIT
"""One-click desktop icon & launcher installer for Chaos VR Companion (Caliber v2.0 caliber-v1)."""
from __future__ import annotations

import math
import os
import struct
import zlib
from pathlib import Path

# Master 1024x1024 Caliber v2.0 (caliber-v1) polygon contours for Chaos VR
_BROW_LEFT: tuple[tuple[float, float], ...] = ((340, 246), (484, 246), (484, 322), (264, 322))
_BROW_RIGHT: tuple[tuple[float, float], ...] = ((540, 246), (684, 246), (760, 322), (540, 322))
_VISOR_OUTER: tuple[tuple[float, float], ...] = (
    (264, 368), (760, 368), (840, 448), (840, 644), (736, 748), (592, 748),
    (532, 688), (492, 688), (432, 748), (288, 748), (184, 644), (184, 448),
)
_VISOR_INNER: tuple[tuple[float, float], ...] = (
    (280, 436), (744, 436), (772, 464), (772, 616), (708, 680), (582, 680),
    (534, 632), (490, 632), (442, 680), (316, 680), (252, 616), (252, 464),
)


def _point_in_poly(px: float, py: float, poly: tuple[tuple[float, float], ...]) -> bool:
    inside = False
    n = len(poly)
    j = n - 1
    for i in range(n):
        xi, yi = poly[i]
        xj, yj = poly[j]
        if ((yi > py) != (yj > py)) and (px < (xj - xi) * (py - yi) / (yj - yi) + xi):
            inside = not inside
        j = i
    return inside


def _in_squircle(px: float, py: float, lo: float, hi: float, r: float) -> bool:
    if px < lo or px > hi or py < lo or py > hi:
        return False
    cx = lo + r if px < lo + r else (hi - r if px > hi - r else px)
    cy = lo + r if py < lo + r else (hi - r if py > hi - r else py)
    return (px - cx) ** 2 + (py - cy) ** 2 <= r * r


def _sample_caliber_rgba(gx: float, gy: float) -> tuple[int, int, int, int]:
    if not _in_squircle(gx, gy, 16.0, 1008.0, 220.0):
        return (0, 0, 0, 0)
    if not _in_squircle(gx, gy, 34.0, 990.0, 202.0):
        return (203, 213, 225, 255)  # Light Keyline #CBD5E1
    if (334.0 <= gx < 390.0 or 590.0 <= gx < 646.0) and 502.0 <= gy < 558.0:
        return (74, 222, 50, 255)    # Voxel Emerald Luminous #4ADE32
    if (314.0 <= gx < 454.0 or 570.0 <= gx < 710.0) and 482.0 <= gy < 622.0:
        return (60, 133, 39, 255)    # Voxel Emerald Primary #3C8527
    if _point_in_poly(gx, gy, _BROW_LEFT) or _point_in_poly(gx, gy, _BROW_RIGHT):
        return (82, 99, 120, 255)    # Anodized Titanium #526378
    if _point_in_poly(gx, gy, _VISOR_OUTER) and not _point_in_poly(gx, gy, _VISOR_INNER):
        return (0, 51, 92, 255)       # Deep Navy #00335C
    return (255, 255, 255, 255)      # Calm Canvas #FFFFFF


def _write_png_stdlib(dest: Path, size: int = 256) -> None:
    """Write a 2x2-supersampled Caliber v2.0 + Voxel Emerald Chaos VR squircle PNG using stdlib zlib."""
    rows = bytearray()
    scale = 1024.0 / float(size)
    offs = (0.25, 0.75)
    for y in range(size):
        rows.append(0)
        for x in range(size):
            r_sum = g_sum = b_sum = a_sum = 0
            for oy in offs:
                gy = (y + oy) * scale
                for ox in offs:
                    gx = (x + ox) * scale
                    cr, cg, cb, ca = _sample_caliber_rgba(gx, gy)
                    r_sum += cr * ca
                    g_sum += cg * ca
                    b_sum += cb * ca
                    a_sum += ca
            if a_sum == 0:
                rows.extend((0, 0, 0, 0))
            else:
                rows.extend((
                    min(255, round(r_sum / a_sum)),
                    min(255, round(g_sum / a_sum)),
                    min(255, round(b_sum / a_sum)),
                    min(255, a_sum // 4),
                ))

    def _chunk(ctype: bytes, data: bytes) -> bytes:
        crc = zlib.crc32(ctype + data) & 0xFFFFFFFF
        return struct.pack(">I", len(data)) + ctype + data + struct.pack(">I", crc)

    ihdr = struct.pack(">IIBBBBB", size, size, 8, 6, 0, 0, 0)
    idat = zlib.compress(bytes(rows), level=6)
    dest.write_bytes(b"\x89PNG\r\n\x1a\n" + _chunk(b"IHDR", ihdr) + _chunk(b"IDAT", idat) + _chunk(b"IEND", b""))


def install_desktop_launcher(
    bin_gui_path: Path | None = None,
    icon_source_path: Path | None = None,
    applications_dir: Path | None = None,
    desktop_dir: Path | None = None,
    icon_dir: Path | None = None,
) -> dict[str, str]:
    """Install Chaos VR Companion icon PNG and clickable .desktop launcher."""
    gui_bin = (bin_gui_path or Path.home() / ".local" / "bin" / "chaos-vr-companion-gui").expanduser().resolve()
    app_dir = (applications_dir or Path.home() / ".local" / "share" / "applications").expanduser().resolve()
    desk_dir = (desktop_dir if desktop_dir is not None else Path.home() / "Desktop").expanduser().resolve()
    icons_dir = (icon_dir or Path.home() / ".local" / "share" / "icons" / "hicolor" / "256x256" / "apps").expanduser().resolve()

    icons_dir.mkdir(parents=True, exist_ok=True)
    app_dir.mkdir(parents=True, exist_ok=True)
    icon_dest = icons_dir / "chaos-vr-companion.png"

    if icon_source_path and icon_source_path.is_file():
        icon_dest.write_bytes(icon_source_path.read_bytes())
    else:
        _write_png_stdlib(icon_dest, size=256)

    desktop_entry = "\n".join([
        "[Desktop Entry]",
        "Type=Application",
        "Version=1.0",
        "Name=Chaos VR Companion",
        "GenericName=VR Media & Experience Manager",
        "Comment=Manage VR movies, preprocess 3D 60fps streams, and import VR experiences",
        f"Exec={gui_bin}",
        f"Icon={icon_dest}",
        "Terminal=false",
        "Categories=AudioVideo;Video;Utility;",
        "StartupNotify=true",
        "",
    ])

    app_desktop = app_dir / "chaos-vr-companion.desktop"
    app_desktop.write_text(desktop_entry, encoding="utf-8")
    os.chmod(app_desktop, 0o755)

    result = {
        "icon_path": str(icon_dest),
        "applications_desktop": str(app_desktop),
        "desktop_shortcut": "",
    }
    if desk_dir.is_dir():
        desk_file = desk_dir / "chaos-vr-companion.desktop"
        desk_file.write_text(desktop_entry, encoding="utf-8")
        os.chmod(desk_file, 0o755)
        result["desktop_shortcut"] = str(desk_file)
    return result
