# SPDX-License-Identifier: MIT
"""Universal 15-modality VR-glasses catalog, Top-10 open showcase & EAC/Fisheye/MV-HEVC pre-conform."""
from __future__ import annotations

from dataclasses import dataclass
import re

MAX_KID_PARALLAX_DEG = 1.5
MAX_WCAG_FLASHES_PER_SEC = 3
FORBIDDEN_ANDROID_PERMISSIONS: frozenset[str] = frozenset({
    "android.permission.CAMERA",
    "android.permission.RECORD_AUDIO",
    "android.permission.QUERY_ALL_PACKAGES",
})

ALL_15_VR_MODALITIES: tuple[str, ...] = (
    "01_imax_2d_ambient",
    "02_sbs_3d_stereo",
    "03_ou_3d_stereo",
    "04_vr180_equirect_sbs",
    "05_vr180_fisheye_sbs",
    "06_vr360_equirect",
    "07_vr360_eac_cubemap",
    "08_mv_hevc_spatial_window",
    "09_rgbd_6dof_depth_cinema",
    "10_offline_cas_9_worlds",
    "11_planetarium_iss_tour",
    "12_foa_binaural_hotspot_safari",
    "13_comfort_cockpit_coaster",
    "14_rog_and_console_vr_stream",
    "15_dad_copilot_spectator_director",
)


@dataclass(frozen=True)
class OpenShowcaseEntry:
    rank: int
    slug: str
    title: str
    modality: str
    projection_mode: str
    creator: str
    spdx_license: str
    source_url: str
    strip_licensed_music: bool = False


VERIFIED_TOP_10_SHOWCASE: tuple[OpenShowcaseEntry, ...] = (
    OpenShowcaseEntry(
        1, "01-nasa-svs14576-black-hole-360", "NASA Beyond the Brink Black Hole 360",
        "11_planetarium_iss_tour", "VR360_MONO", "NASA SVS #14576", "CC0-1.0",
        "https://science.nasa.gov/svs/nasa-black-hole-visualization-takes-viewers-beyond-the-brink/",
    ),
    OpenShowcaseEntry(
        2, "02-nasa-jpl-curiosity-gediz-360", "Curiosity Rover Gediz Vallis Mars 360",
        "06_vr360_equirect", "VR360_MONO", "NASA / JPL-Caltech", "CC0-1.0",
        "https://www.jpl.nasa.gov/videos/curiosity-rover-leaves-gediz-vallis-channel-360-view/",
    ),
    OpenShowcaseEntry(
        3, "03-noaa-florida-keys-coral-360", "NOAA Explore the Blue Coral Restoration 360",
        "12_foa_binaural_hotspot_safari", "VR360_MONO", "NOAA Sanctuaries", "CC0-1.0",
        "https://sanctuaries.noaa.gov/vr/florida-keys/coral-restoration/",
    ),
    OpenShowcaseEntry(
        4, "04-nasa-svs13733-bennu-tag-360", "NASA OSIRIS-REx Asteroid Bennu TAG 360 (Audio Scrubbed)",
        "11_planetarium_iss_tour", "VR360_MONO", "NASA SVS #13733", "CC0-1.0",
        "https://science.nasa.gov/svs/sample-asteroid-bennu-in-360/",
        strip_licensed_music=True,
    ),
    OpenShowcaseEntry(
        5, "05-esa-iss-columbus-360", "ESA ISS Columbus Science Lab 360",
        "07_vr360_eac_cubemap", "VR360_EAC", "European Space Agency", "CC-BY-SA-3.0-IGO",
        "https://www.youtube.com/watch?v=ZCLHDt4UQoI",
    ),
    OpenShowcaseEntry(
        6, "06-blender-spring-rgbd-6dof", "Spring (Blender Open Movie RGB-D 6DoF Cinema)",
        "09_rgbd_6dof_depth_cinema", "RGBD_6DOF_PARALLAX", "Blender Studio", "CC-BY-4.0",
        "https://commons.wikimedia.org/wiki/Category:Blender_movies",
    ),
    OpenShowcaseEntry(
        7, "07-blender-wing-it-imax-2d", "Wing It! (Blender Open Movie Virtual IMAX)",
        "01_imax_2d_ambient", "FLAT_2D", "Blender Studio", "CC-BY-4.0",
        "https://commons.wikimedia.org/wiki/Category:Blender_movies",
    ),
    OpenShowcaseEntry(
        8, "08-blender-big-buck-bunny-3d-sbs", "Big Buck Bunny Stereoscopic 3D Full-SBS",
        "02_sbs_3d_stereo", "FULL_SBS", "Blender Foundation", "CC-BY-3.0",
        "https://commons.wikimedia.org/wiki/Category:Blender_movies",
    ),
    OpenShowcaseEntry(
        9, "09-blender-charge-contrast-ca", "Charge (Myopia & Lateral CA Calibration Cinema)",
        "08_mv_hevc_spatial_window", "MV_HEVC_SPATIAL", "Blender Studio", "CC-BY-4.0",
        "https://commons.wikimedia.org/wiki/Category:Blender_movies",
    ),
    OpenShowcaseEntry(
        10, "10-emerald-sky-coaster-and-planetarium", "Built-In Emerald Sky Coaster & Comfort Cockpit",
        "13_comfort_cockpit_coaster", "PROCEDURAL_COASTER", "Chaos VR Built-In", "CC0-1.0",
        "chaosvr://builtin/10-emerald-sky-coaster",
    ),
)

_URI_SCHEME_RE = re.compile(r"^[a-zA-Z][a-zA-Z0-9+.-]*:")
_OU_STEREO_TOKENS = frozenset({"TB", "OU", "TOP_BOTTOM", "OVER_UNDER", "VR360_OU", "FULL_OU", "HALF_OU"})
_KNOWN_STEREO_MODES = frozenset({
    "VR360_SBS", "VR360_OU", "VR360_MONO", "VR180_SBS",
    "FULL_SBS", "HALF_SBS", "FULL_OU", "HALF_OU",
})


def _validate_media_path(raw: str, label: str) -> str:
    if not raw or raw.startswith("-") or _URI_SCHEME_RE.match(raw):
        raise ValueError(f"Invalid {label}: must be a plain local filesystem path")
    return raw


def classify_stream_projection(ffprobe_meta: dict[str, object]) -> str:
    """Detects EAC, Dual-Fisheye VR180, MV-HEVC multi-view, or standard stereo layouts."""
    side_data = str(ffprobe_meta.get("spherical_projection") or "").strip().lower()
    codec_tag = str(ffprobe_meta.get("codec_tag_string") or "").strip().lower()
    try:
        view_count = int(ffprobe_meta.get("view_count") or 1)
    except (ValueError, TypeError, OverflowError):
        view_count = 1
    stereo_hint = str(ffprobe_meta.get("stereo_mode") or "").strip().upper()

    if view_count >= 2 or ffprobe_meta.get("has_vexu_box") is True:
        return "MV_HEVC_SPATIAL"
    if (
        re.search(r"\beac\b", side_data) is not None
        or "equi-angular" in side_data
        or "equiangular" in side_data
        or codec_tag == "eac3_mesh"
        or ffprobe_meta.get("youtube_eac") is True
    ):
        return "VR360_EAC_OU" if stereo_hint in _OU_STEREO_TOKENS else "VR360_EAC"
    if "fisheye" in side_data or "equidistant" in side_data:
        return "VR180_FISHEYE_SBS"
    if stereo_hint in _KNOWN_STEREO_MODES:
        return stereo_hint
    return "FLAT_2D"


def build_preconform_ffmpeg_argv(
    input_path: str,
    output_path: str,
    detected_projection: str,
    *,
    strip_audio: bool = False,
    use_nvenc: bool = True,
) -> list[str]:
    """Builds LGPL-clean FFmpeg 7.1+ pre-conform argv converting EAC/Fisheye/MV-HEVC to Android-ready hvc1."""
    safe_in = _validate_media_path(input_path, "input_path")
    safe_out = _validate_media_path(output_path, "output_path")
    # Strict LGPL-2.1+ encoder choice: NVENC or VAAPI HEVC (no GPL encoders).
    hw_prefix = [] if use_nvenc else ["-vaapi_device", "/dev/dri/renderD128"]
    vcodec = ["hevc_nvenc", "-preset", "p4", "-cq", "22"] if use_nvenc else ["hevc_vaapi", "-qp", "22"]
    audio_args = ["-an"] if strip_audio else ["-c:a", "aac", "-b:a", "192k"]

    if detected_projection == "MV_HEVC_SPATIAL":
        fc = "[0:v:view:0][0:v:view:1]hstack=inputs=2[vout]" if use_nvenc else "[0:v:view:0][0:v:view:1]hstack=inputs=2,format=nv12,hwupload[vout]"
        return [
            "ffmpeg", "-y", "-hide_banner", "-loglevel", "warning",
            *hw_prefix,
            "-i", safe_in,
            "-filter_complex", fc,
            "-map", "[vout]",
            *([] if strip_audio else ["-map", "0:a?"]),
            "-c:v", *vcodec, "-tag:v", "hvc1",
            *audio_args, "-movflags", "+faststart", safe_out,
        ]

    vf_chain: list[str] = []
    if detected_projection == "VR360_EAC":
        vf_chain.append("v360=eac:equirect:interp=lanczos")
    elif detected_projection == "VR360_EAC_OU":
        vf_chain.append("v360=eac:equirect:in_stereo=tb:out_stereo=tb:interp=lanczos")
    elif detected_projection == "VR180_FISHEYE_SBS":
        vf_chain.append("v360=dfisheye:equirect:ih_fov=180:iv_fov=180:h_fov=180:in_stereo=sbs:out_stereo=sbs:interp=lanczos")
    if not use_nvenc:
        vf_chain.extend(["format=nv12", "hwupload"])

    argv = ["ffmpeg", "-y", "-hide_banner", "-loglevel", "warning", *hw_prefix, "-i", safe_in]
    if vf_chain:
        argv += ["-vf", ",".join(vf_chain)]
    argv += ["-c:v", *vcodec, "-tag:v", "hvc1", *audio_args, "-movflags", "+faststart", safe_out]
    return argv


def compute_spectator_mirror_budget(thermal_tier: str) -> dict[str, int | bool]:
    """Throttles Dad Co-Pilot mono spectator mirror under ADPF thermal pressure (fails closed)."""
    tier = (thermal_tier or "").strip().upper()
    if tier in ("NOMINAL", "LIGHT"):
        return {"enabled": True, "width": 854, "height": 480, "fps": 15, "max_kbps": 1200}
    if tier == "MODERATE":
        return {"enabled": True, "width": 640, "height": 360, "fps": 5, "max_kbps": 450}
    return {"enabled": False, "width": 0, "height": 0, "fps": 0, "max_kbps": 0}
