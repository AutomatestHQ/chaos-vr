# SPDX-License-Identifier: MIT
"""Host Companion Tier-1 Official Minecraft Java 1.21.4 + Vivecraft Seated/DualSense VR Streamer & Doctor."""
from __future__ import annotations

import math
import re
import shutil
import struct
from dataclasses import dataclass
from pathlib import Path

OPENTRACK_UDP_STRUCT = struct.Struct("<6d")
HOST_VRAM_CEILING_MIB = 4740
HOST_THERMAL_MAX_C = 90.0
HOST_THERMAL_GATE_TRIPPED = "HOST_THERMAL_GATE_TRIPPED"
DUALSENSE_USB_BT_IDS: tuple[str, ...] = ("054C:0CE6", "054C:0DF2", "054C:09CC")
_SAFE_MC_VERSION_RE = re.compile(r"^[0-9A-Za-z._-]+$")


@dataclass(frozen=True)
class ImuHeadQuat:
    qx: float
    qy: float
    qz: float
    qw: float


def _require_valid_port(udp_port: int) -> int:
    if type(udp_port) is not int or not (1024 <= udp_port <= 65535):
        raise ValueError(f"Invalid UDP port: {udp_port!r}")
    return udp_port


def quat_to_opentrack_euler_deg(q: ImuHeadQuat, yaw_zero_deg: float = 0.0) -> tuple[float, float, float]:
    vals = (q.qx, q.qy, q.qz, q.qw, yaw_zero_deg)
    if not all(isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v) for v in vals):
        raise ValueError("Quaternion and yaw_zero_deg must be finite numbers")
    if abs(yaw_zero_deg) > 360.0:
        raise ValueError("yaw_zero_deg must be within [-360, 360] degrees")
    norm = math.hypot(q.qx, q.qy, q.qz, q.qw)
    if not math.isfinite(norm) or norm < 1e-6:
        raise ValueError("Quaternion norm must be finite and non-zero")
    x, y, z, w = q.qx / norm, q.qy / norm, q.qz / norm, q.qw / norm
    sinp = max(-1.0, min(1.0, 2.0 * (w * x - z * y)))
    if abs(sinp) >= 1.0 - 1e-6:
        pitch = math.copysign(90.0, sinp)
        yaw = math.degrees(2.0 * math.atan2(y, w)) - yaw_zero_deg
        roll = 0.0
    else:
        pitch = math.degrees(math.asin(sinp))
        yaw = math.degrees(math.atan2(2.0 * (w * y + x * z), 1.0 - 2.0 * (x * x + y * y))) - yaw_zero_deg
        roll = math.degrees(math.atan2(2.0 * (w * z + x * y), 1.0 - 2.0 * (x * x + z * z)))
    yaw = (yaw + 180.0) % 360.0 - 180.0
    return (yaw, pitch, roll)


def pack_opentrack_udp_packet(
    q: ImuHeadQuat, *, yaw_zero_deg: float = 0.0, x_cm: float = 0.0, y_cm: float = 0.0, z_cm: float = 0.0
) -> bytes:
    if not all(isinstance(v, (int, float)) and not isinstance(v, bool) and math.isfinite(v) for v in (x_cm, y_cm, z_cm)):
        raise ValueError("Translation values must be finite numbers")
    yaw, pitch, roll = quat_to_opentrack_euler_deg(q, yaw_zero_deg=yaw_zero_deg)
    return OPENTRACK_UDP_STRUCT.pack(float(x_cm), float(y_cm), float(z_cm), yaw, pitch, roll)


def unpack_opentrack_udp_packet(packet: bytes) -> dict[str, float]:
    if len(packet) != OPENTRACK_UDP_STRUCT.size:
        raise ValueError(f"OpenTrack UDP packet must be {OPENTRACK_UDP_STRUCT.size} bytes, got {len(packet)}")
    vals = OPENTRACK_UDP_STRUCT.unpack(packet)
    if not all(math.isfinite(v) for v in vals):
        raise ValueError("OpenTrack UDP packet contains non-finite float values")
    x_cm, y_cm, z_cm, yaw, pitch, roll = vals
    return {"x_cm": x_cm, "y_cm": y_cm, "z_cm": z_cm, "yaw_deg": yaw, "pitch_deg": pitch, "roll_deg": roll}


def generate_opentrack_udp_profile_ini(udp_port: int = 4242) -> str:
    port = _require_valid_port(udp_port)
    return "\n".join([
        "[modules]",
        "tracker-dll=opentrack-tracker-udp",
        "filter-dll=opentrack-filter-accela",
        "protocol-dll=opentrack-proto-freetrack",
        "",
        "[tracker-udp]",
        f"port={port}",
        "",
    ])


def probe_rog_vivecraft_readiness(minecraft_dir: Path | None = None, *, target_mc_version: str = "1.21.4") -> dict[str, object]:
    if type(target_mc_version) is not str or target_mc_version in (".", "..") or not _SAFE_MC_VERSION_RE.fullmatch(target_mc_version):
        raise ValueError(f"Invalid target_mc_version: {target_mc_version!r}")
    mc_root = (minecraft_dir or (Path.home() / ".minecraft")).expanduser()
    mc_root_resolved = mc_root.resolve()
    mods_dir = mc_root / "mods"
    jar_path = mc_root / "versions" / target_mc_version / f"{target_mc_version}.jar"
    jar_present = (
        jar_path.is_file()
        and not jar_path.is_symlink()
        and jar_path.resolve().is_relative_to(mc_root_resolved)
    )
    mod_names = (
        [p.name.lower() for p in mods_dir.glob("*.jar") if p.is_file() and not p.is_symlink()]
        if mods_dir.is_dir() and not mods_dir.is_symlink()
        else []
    )
    checks = {
        "official_mc_jar_present": jar_present,
        "vivecraft_mod_present": any("vivecraft" in m for m in mod_names),
        "controlify_dualsense_mod_present": any("controlify" in m for m in mod_names),
        "sodium_mod_present": any("sodium" in m for m in mod_names),
        "opentrack_installed": bool(shutil.which("opentrack")),
        "sunshine_or_ffmpeg_installed": bool(shutil.which("sunshine") or shutil.which("ffmpeg")),
    }
    missing = [k for k, ok in checks.items() if not ok]
    return {"ready": len(missing) == 0, "minecraft_dir": str(mc_root), "checks": checks, "missing": missing}


def render_rollback_trapped_vivecraft_script(udp_port: int = 4242) -> str:
    port = _require_valid_port(udp_port)
    return "\n".join([
        "#!/usr/bin/env bash",
        "set -euo pipefail",
        "was_active=0",
        "restored=0",
        "restore_llama() {",
        "  if [[ $was_active -eq 1 && $restored -eq 0 ]]; then",
        "    restored=1",
        "    systemctl --user start llama-coder.service >/dev/null 2>&1 || true",
        "  fi",
        "}",
        "trap restore_llama EXIT",
        "trap 'exit 130' INT",
        "trap 'exit 143' TERM",
        "if systemctl --user is-active --quiet llama-coder.service; then",
        "  was_active=1",
        "  systemctl --user stop llama-coder.service",
        "fi",
        f'echo "Chaos VR Vivecraft Tier-1 Streamer active on OpenTrack UDP {port}"',
        "",
    ])


def plan_rog_vivecraft_gpu_session(
    *,
    estimated_mc_vivecraft_vram_mib: int = 2650,
    nvenc_sbs_vram_mib: int = 420,
    pauses_llama_coder: bool = True,
) -> dict[str, object]:
    if type(estimated_mc_vivecraft_vram_mib) is not int or type(nvenc_sbs_vram_mib) is not int:
        raise ValueError("VRAM estimates must be strict integers")
    if estimated_mc_vivecraft_vram_mib < 0 or nvenc_sbs_vram_mib < 0:
        raise ValueError("VRAM estimates must be non-negative")
    if type(pauses_llama_coder) is not bool:
        raise ValueError("pauses_llama_coder must be a bool")
    total_vram = estimated_mc_vivecraft_vram_mib + nvenc_sbs_vram_mib
    if total_vram <= 0 or total_vram > HOST_VRAM_CEILING_MIB:
        raise ValueError(f"Projected VRAM {total_vram} MiB exceeds host ceiling {HOST_VRAM_CEILING_MIB} MiB")
    return {
        "cmd": "vr.launch_host_vivecraft",
        "control_validator": "validate_host_vr_gpu_job",
        "prefer_gpusched": not pauses_llama_coder,
        "pauses_service": "llama-coder.service" if pauses_llama_coder else None,
        "rollback_trapped": True,
        "projected_vram_mib": total_vram,
        "vram_ceiling_mib": HOST_VRAM_CEILING_MIB,
        "thermal_max_c": HOST_THERMAL_MAX_C,
        "thermal_gate_error": HOST_THERMAL_GATE_TRIPPED,
        "minecraft_edition": "Official Java Edition 1.21.4",
        "required_external_mods": ["fabric-loader", "vivecraft-seated", "sodium", "controlify-dualsense"],
        "sbs_encoder": {"codec": "hevc_nvenc", "resolution": "3840x1080", "fps": 60, "bf": 0, "preset": "p1"},
        "head_tracker": {"protocol": "opentrack-udp-6d", "port": 4242, "rate_hz": 200},
        "supported_controllers": list(DUALSENSE_USB_BT_IDS),
    }
