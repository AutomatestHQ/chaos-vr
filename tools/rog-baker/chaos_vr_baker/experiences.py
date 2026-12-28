# SPDX-License-Identifier: MIT
"""Top-10 curated VR 360/180 experience downloader and LGPL-compliant enhancer."""
from __future__ import annotations

import hashlib
import json
import shutil
import subprocess
from dataclasses import dataclass
from pathlib import Path


@dataclass(frozen=True)
class ExperienceSpec:
    id: str
    youtube_id: str
    title: str
    category: str
    stereo_mode: str
    file_tag: str


TOP_10_EXPERIENCES: tuple[ExperienceSpec, ...] = (
    ExperienceSpec("01-hyper-rollercoaster", "TJ5WOsZuwvQ", "Hyper VR Roller Coaster", "rollercoaster", "VR360_SBS", "360-sbs"),
    ExperienceSpec("02-tropical-jungle-waterslide", "tiXwxfMiHaI", "Tropical Jungle Waterslide", "jungle", "VR360_MONO", "360"),
    ExperienceSpec("03-superhero-city-rescue", "zVxJdd4c8oc", "Superhero City Rescue 360", "superhero", "VR360_MONO", "360"),
    ExperienceSpec("04-red-sea-marsa-alam-dive", "eKumVFvGHFA", "Marsa Alam Coral Reef 8K", "ocean", "VR360_MONO", "360"),
    ExperienceSpec("05-jurassic-dino-coaster", "kKgt_azwT0M", "Jurassic Dinosaur Coaster", "dino", "VR360_MONO", "360"),
    ExperienceSpec("06-faster-than-light-space", "gT946e-hZoY", "Faster-Than-Light Space Journey", "space", "VR360_MONO", "360"),
    ExperienceSpec("07-skydiving-cloud-flight", "rTM8vXtdIUA", "3D Skydiving Flight", "flight", "VR360_SBS", "360-sbs"),
    ExperienceSpec("08-dragon-castle-flight", "1_TfKTC77W0", "Dragon Castle Flight VR180", "fantasy", "VR180_SBS", "vr180-sbs"),
    ExperienceSpec("09-giant-whale-encounter", "MOU2hcziXVk", "Giant Whale Encounter 3D", "ocean", "VR360_SBS", "360-sbs"),
    ExperienceSpec("10-forest-canopy-coaster", "W1L3qikv04Y", "Forest Canopy Roller Coaster", "jungle", "VR360_MONO", "360"),
)


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _probe_media(path: Path) -> dict[str, int | float | str]:
    ffprobe = shutil.which("ffprobe")
    if not ffprobe:
        return {"width": 0, "height": 0, "fps": 0.0, "vcodec": "", "audio_channels": 0}
    proc = subprocess.run(
        [
            ffprobe,
            "-v", "error",
            "-show_entries", "stream=codec_type,codec_name,width,height,r_frame_rate,channels",
            "-of", "json",
            str(path),
        ],
        capture_output=True,
        text=True,
        timeout=30,
        check=False,
    )
    if proc.returncode != 0:
        return {"width": 0, "height": 0, "fps": 0.0, "vcodec": "", "audio_channels": 0}
    try:
        data = json.loads(proc.stdout)
    except json.JSONDecodeError:
        return {"width": 0, "height": 0, "fps": 0.0, "vcodec": "", "audio_channels": 0}
    width = 0
    height = 0
    fps = 0.0
    vcodec = ""
    audio_channels = 0
    for st in data.get("streams", []):
        if st.get("codec_type") == "video" and width == 0:
            width = int(st.get("width") or 0)
            height = int(st.get("height") or 0)
            vcodec = str(st.get("codec_name") or "")
            rate = str(st.get("r_frame_rate") or "0/1")
            if "/" in rate:
                num_s, den_s = rate.split("/", 1)
                try:
                    den = float(den_s)
                    fps = float(num_s) / den if den > 0 else 0.0
                except ValueError:
                    fps = 0.0
        elif st.get("codec_type") == "audio" and audio_channels == 0:
            audio_channels = int(st.get("channels") or 0)
    return {
        "width": width,
        "height": height,
        "fps": round(fps, 2),
        "vcodec": vcodec,
        "audio_channels": audio_channels,
    }


def _gpu_free_vram_mib() -> int:
    nvidia_smi = shutil.which("nvidia-smi")
    if not nvidia_smi:
        return 0
    try:
        proc = subprocess.run(
            [nvidia_smi, "--query-gpu=memory.free", "--format=csv,noheader,nounits"],
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
        if proc.returncode != 0:
            return 0
        first = proc.stdout.strip().splitlines()[0].strip()
        return int(float(first))
    except (OSError, ValueError, IndexError, subprocess.TimeoutExpired):
        return 0


def _enhance_clip(raw_path: Path, final_path: Path, max_height: int, target_fps: int) -> bool:
    ffmpeg = shutil.which("ffmpeg")
    if not ffmpeg:
        shutil.move(str(raw_path), str(final_path))
        return False
    probe = _probe_media(raw_path)
    src_h = int(probe["height"])
    src_fps = float(probe["fps"])
    vcodec = str(probe["vcodec"]).lower()
    tmp_out = final_path.with_suffix(".tmp.mp4")

    android_friendly = vcodec in {"h264", "hevc", "vp9", "av1"}
    if android_friendly and src_fps >= 50.0 and (src_h == 0 or src_h <= max_height):
        cmd = [
            ffmpeg, "-y", "-hide_banner", "-loglevel", "warning",
            "-i", str(raw_path),
            "-c:v", "copy",
            "-c:a", "aac", "-b:a", "192k",
            "-movflags", "+faststart",
            str(tmp_out),
        ]
        enhanced = False
    elif _gpu_free_vram_mib() >= 1200:
        vf_parts = []
        if src_h > max_height:
            vf_parts.append(f"scale=-2:{max_height}:flags=lanczos")
        if src_fps > 0 and src_fps < target_fps - 2:
            vf_parts.append(f"minterpolate=fps={target_fps}:mi_mode=mci:mc_mode=aobmc:vsbmc=1")
        cmd = [
            ffmpeg, "-y", "-hide_banner", "-loglevel", "warning",
            "-i", str(raw_path),
        ]
        if vf_parts:
            cmd += ["-vf", ",".join(vf_parts)]
        cmd += [
            "-c:v", "hevc_nvenc", "-preset", "p4", "-cq", "23", "-tag:v", "hvc1",
            "-c:a", "aac", "-b:a", "192k",
            "-movflags", "+faststart",
            str(tmp_out),
        ]
        enhanced = True
    else:
        # Fast LGPL-safe stream remux when VRAM is held by another workstation service.
        cmd = [
            ffmpeg, "-y", "-hide_banner", "-loglevel", "warning",
            "-i", str(raw_path),
            "-c:v", "copy",
            "-c:a", "aac", "-b:a", "192k",
            "-movflags", "+faststart",
            str(tmp_out),
        ]
        enhanced = False

    proc = subprocess.run(cmd, capture_output=True, text=True, timeout=300, check=False)
    if proc.returncode != 0 or not tmp_out.is_file() or tmp_out.stat().st_size == 0:
        if tmp_out.exists():
            tmp_out.unlink()
        if raw_path != final_path:
            # Fallback to VP9-in-WebM or raw move without touching GPL codecs.
            shutil.copy2(str(raw_path), str(final_path))
        return False
    tmp_out.replace(final_path)
    return enhanced


def sync_experiences(
    out_dir: Path,
    max_height: int = 1920,
    target_fps: int = 60,
    limit: int = 10,
    enhance: bool = True,
    dry_run: bool = False,
) -> dict[str, object]:
    """Download and preprocess up to ``limit`` curated VR rides into ``out_dir``."""
    out_dir = out_dir.expanduser().resolve()
    specs = list(TOP_10_EXPERIENCES[: max(0, min(limit, len(TOP_10_EXPERIENCES)))])
    if dry_run:
        return {
            "dry_run": True,
            "out_dir": str(out_dir),
            "planned": [
                {
                    "id": s.id,
                    "youtube_id": s.youtube_id,
                    "title": s.title,
                    "category": s.category,
                    "stereo_mode": s.stereo_mode,
                    "filename": f"{s.id}.{s.file_tag}.mp4",
                }
                for s in specs
            ],
        }

    yt_dlp = shutil.which("yt-dlp")
    if not yt_dlp:
        raise RuntimeError("yt-dlp not found on PATH")
    out_dir.mkdir(parents=True, exist_ok=True)
    tmp_dir = out_dir / ".download_tmp"
    tmp_dir.mkdir(parents=True, exist_ok=True)

    results: list[dict[str, object]] = []
    skipped = 0
    failed = 0

    for spec in specs:
        stem = f"{spec.id}.{spec.file_tag}"
        final_mp4 = out_dir / f"{stem}.mp4"
        meta_json = out_dir / f"{stem}.meta.json"
        if final_mp4.is_file() and final_mp4.stat().st_size > 0 and meta_json.is_file():
            skipped += 1
            results.append({"id": spec.id, "status": "skipped_existing", "file": str(final_mp4)})
            continue

        raw_tpl = str(tmp_dir / f"{spec.id}.%(ext)s")
        fmt_sel = (
            f"bestvideo[height<={max_height}][ext=mp4]+bestaudio[ext=m4a]"
            f"/bestvideo[height<={max_height}]+bestaudio"
            f"/best[height<={max_height}]/best"
        )
        url = f"https://youtu.be/{spec.youtube_id}"
        try:
            proc = subprocess.run(
                [
                    yt_dlp,
                    "--no-overwrites",
                    "--no-playlist",
                    "--no-warnings",
                    "--merge-output-format", "mp4",
                    "-f", fmt_sel,
                    "-o", raw_tpl,
                    url,
                ],
                capture_output=True,
                text=True,
                timeout=360,
                check=False,
            )
        except subprocess.TimeoutExpired:
            failed += 1
            results.append({"id": spec.id, "status": "failed", "error": "download_timeout"})
            continue

        raw_candidates = sorted(
            p for p in tmp_dir.glob(f"{spec.id}.*")
            if p.is_file() and p.suffix.lower() in {".mp4", ".mkv", ".webm", ".m4v", ".mov"}
        )
        if proc.returncode != 0 or not raw_candidates:
            failed += 1
            err_tail = (proc.stderr or proc.stdout or "download_failed").strip().splitlines()[-1:]
            results.append({"id": spec.id, "status": "failed", "error": err_tail[0] if err_tail else "unknown"})
            continue

        raw_file = raw_candidates[0]
        did_enhance = False
        try:
            if enhance:
                did_enhance = _enhance_clip(raw_file, final_mp4, max_height=max_height, target_fps=target_fps)
            else:
                shutil.move(str(raw_file), str(final_mp4))
        except (OSError, subprocess.TimeoutExpired) as exc:
            failed += 1
            results.append({"id": spec.id, "status": "failed", "error": f"enhance_error: {exc}"})
            continue
        finally:
            if raw_file.exists():
                try:
                    raw_file.unlink()
                except OSError:
                    pass

        probe = _probe_media(final_mp4)
        meta = {
            "id": spec.id,
            "youtube_id": spec.youtube_id,
            "title": spec.title,
            "category": spec.category,
            "stereo_mode": spec.stereo_mode,
            "filename": final_mp4.name,
            "size_bytes": final_mp4.stat().st_size,
            "sha256": _sha256_file(final_mp4),
            "width": probe["width"],
            "height": probe["height"],
            "fps": probe["fps"],
            "audio_channels": probe["audio_channels"],
            "enhanced": did_enhance,
        }
        meta_json.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
        results.append({"id": spec.id, "status": "synced", "file": str(final_mp4), "enhanced": did_enhance})

    try:
        if tmp_dir.is_dir() and not any(tmp_dir.iterdir()):
            tmp_dir.rmdir()
    except OSError:
        pass

    return {
        "out_dir": str(out_dir),
        "total": len(specs),
        "synced": sum(1 for r in results if r["status"] == "synced"),
        "skipped": skipped,
        "failed": failed,
        "results": results,
    }
