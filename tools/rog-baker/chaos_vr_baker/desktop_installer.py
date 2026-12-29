# SPDX-License-Identifier: MIT
"""One-click desktop icon & launcher installer for Chaos VR Companion (Caliber v2.1 caliber-v1)."""
from __future__ import annotations

import os
from pathlib import Path

from .cvr_green_lantern_icon_rasterizer import DEFAULT_SIZE, encode_png_bytes, rasterize_rgba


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
        icon_dest.write_bytes(encode_png_bytes(rasterize_rgba(DEFAULT_SIZE), DEFAULT_SIZE))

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
