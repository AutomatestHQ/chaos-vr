# SPDX-License-Identifier: MIT
"""One-click desktop icon & launcher installer for Chaos VR Companion."""
from __future__ import annotations

import os
import struct
import zlib
from pathlib import Path


def _write_png_stdlib(dest: Path, size: int = 256) -> None:
    """Write a crisp Caliber v2.0 + Voxel Emerald VR visor icon PNG using stdlib zlib."""
    bg = (15, 23, 42, 255)         # Stealth Obsidian
    emerald_dark = (60, 133, 39, 255)   # Voxel Emerald base
    emerald_hi = (74, 222, 50, 255)     # Voxel Emerald highlight
    slate = (100, 116, 139, 255)   # WCAG Slate frame
    white = (255, 255, 255, 255)

    rows = bytearray()
    pad = size // 8
    visor_l = size // 6
    visor_r = size - visor_l
    visor_t = int(size * 0.30)
    visor_b = int(size * 0.72)
    lens_y = int(size * 0.51)
    lens_lx = int(size * 0.35)
    lens_rx = int(size * 0.65)
    lens_r = int(size * 0.115)
    notch_l = int(size * 0.44)
    notch_r = int(size * 0.56)
    notch_t = int(size * 0.60)

    for y in range(size):
        rows.append(0)
        for x in range(size):
            px = bg
            # Outer subtle slate frame
            if pad <= x < size - pad and pad <= y < size - pad:
                border = (x < pad + 4 or x >= size - pad - 4 or y < pad + 4 or y >= size - pad - 4)
                if border:
                    px = slate
            # VR headset silhouette
            if visor_l <= x < visor_r and visor_t <= y < visor_b:
                if x >= notch_l and x < notch_r and y >= notch_t:
                    px = bg
                elif x < visor_l + 6 or x >= visor_r - 6 or y < visor_t + 6 or y >= visor_b - 6:
                    px = emerald_hi
                else:
                    px = emerald_dark
                    dl = (x - lens_lx) ** 2 + (y - lens_y) ** 2
                    dr = (x - lens_rx) ** 2 + (y - lens_y) ** 2
                    if dl <= lens_r * lens_r or dr <= lens_r * lens_r:
                        px = bg
                        if dl <= (lens_r * 0.45) ** 2 or dr <= (lens_r * 0.45) ** 2:
                            px = emerald_hi
                    elif y < visor_t + 18:
                        px = white if (x % 32 < 10) else emerald_dark
            rows.extend(px)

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
