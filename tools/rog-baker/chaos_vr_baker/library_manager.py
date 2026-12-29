# SPDX-License-Identifier: MIT
"""Desktop library manager for Chaos VR movies and custom VR experiences."""
from __future__ import annotations

import errno
import hashlib
import json
import os
import re
import secrets
import shutil
import stat
import subprocess
from pathlib import Path

from .companion_server import SUPPORTED_VIDEO_EXTS, detect_stereo_mode
from .media_transcoder import find_subtitle_sidecars
from .cvr3d_format import DEFAULT_MODEL_ID, write_cvr3d_sidecar
from .experiences import _enhance_clip, _probe_media, sync_experiences
from .pipeline import bake_video_gpu, transfer_to_phone_adb

_STEREO_FILE_TAGS: dict[str, str] = {
    "VR360_SBS": "360-sbs",
    "VR360_OU": "360-ou",
    "VR360_MONO": "360",
    "VR180_SBS": "vr180-sbs",
    "HALF_SBS": "hsbs",
    "FULL_SBS": "sbs",
    "HALF_OU": "hou",
    "FULL_OU": "ou",
    "ANAGLYPH_RC": "anaglyph",
    "FLAT_2D": "flat-2d",
    "REALTIME_2D_TO_3D": "",
}
_SAFE_SLUG_RE = re.compile(r"[^A-Za-z0-9._-]+")
DEFAULT_KEY_FILE = Path.home() / ".config" / "chaos-vr" / "baker-hmac.key"


def ensure_local_hmac_key(key_file: Path = DEFAULT_KEY_FILE) -> bytes:
    """Return a persistent local HMAC signing key stored with mode 0600."""
    key_file = key_file.expanduser().resolve()
    key_file.parent.mkdir(parents=True, exist_ok=True)
    os.chmod(key_file.parent, 0o700)
    if key_file.is_file():
        raw = key_file.read_text(encoding="utf-8").strip()
        if len(raw) >= 32:
            return raw.encode("utf-8")
    tok = secrets.token_hex(32)
    key_file.write_text(tok + "\n", encoding="utf-8")
    os.chmod(key_file, 0o600)
    return tok.encode("utf-8")


def _sha256_file(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1024 * 1024), b""):
            h.update(chunk)
    return h.hexdigest()


def _slugify(raw: str) -> str:
    cleaned = _SAFE_SLUG_RE.sub("-", raw.strip()).strip("-._")
    return cleaned[:80] if cleaned else "vr-item"


def _atomic_move_no_overwrite(src: Path, dest: Path) -> None:
    """Move src -> dest without overwriting existing files or following destination symlinks."""
    try:
        os.link(str(src), str(dest))
    except FileExistsError:
        raise
    except OSError as exc:
        if exc.errno not in (errno.EXDEV, errno.EPERM, errno.ENOTSUP, errno.EOPNOTSUPP):
            raise
        nofollow = getattr(os, "O_NOFOLLOW", 0)
        src_fd = os.open(str(src), os.O_RDONLY | nofollow)
        dest_fd: int | None = None
        dest_owned = False
        created_dest = False
        try:
            mode = stat.S_IMODE(os.fstat(src_fd).st_mode) & 0o666
            with os.fdopen(src_fd, "rb") as in_fh:
                src_fd = -1
                dest_fd = os.open(str(dest), os.O_WRONLY | os.O_CREAT | os.O_EXCL | nofollow, mode)
                created_dest = True
                with os.fdopen(dest_fd, "wb") as out_fh:
                    dest_owned = True
                    shutil.copyfileobj(in_fh, out_fh, length=1024 * 1024)
                    out_fh.flush()
                    os.fsync(out_fh.fileno())
        except BaseException:
            if src_fd >= 0:
                try:
                    os.close(src_fd)
                except OSError:
                    pass
            if dest_fd is not None and not dest_owned:
                try:
                    os.close(dest_fd)
                except OSError:
                    pass
            if created_dest and (dest.exists() or dest.is_symlink()):
                try:
                    dest.unlink()
                except OSError:
                    pass
            raise
        try:
            src.unlink()
        except BaseException:
            if created_dest:
                try:
                    dest.unlink()
                except OSError:
                    pass
            raise
        return
    try:
        src.unlink()
    except BaseException:
        try:
            dest.unlink()
        except OSError:
            pass
        raise


def _family_dest_name(target: Path, item: Path, suffix_idx: int) -> str:
    if suffix_idx == 0:
        return item.name
    if item == target:
        return f"{target.stem}-{suffix_idx}{target.suffix}"
    if item.name.startswith(target.stem):
        return f"{target.stem}-{suffix_idx}{item.name[len(target.stem):]}"
    return f"{item.stem}-{suffix_idx}{item.suffix}"


def _atomic_copy_file(src: Path, dest: Path) -> None:
    """Copy to a hidden .import.part staging file, fsync, and atomically replace."""
    tmp_dest = dest.parent / f".{dest.name}.{os.getpid()}.{secrets.token_hex(4)}.import.part"
    try:
        shutil.copy2(str(src), str(tmp_dest))
        with tmp_dest.open("rb") as fh:
            os.fsync(fh.fileno())
        os.replace(str(tmp_dest), str(dest))
    except BaseException:
        try:
            if tmp_dest.exists():
                tmp_dest.unlink()
        except OSError:
            pass
        raise


class ChaosVrLibraryManager:
    """Safe, path-traversal-proof manager for movies and VR experiences."""

    def __init__(
        self,
        movies_dir: Path | None = None,
        experiences_dir: Path | None = None,
        archive_dir: Path | None = None,
        key_file: Path = DEFAULT_KEY_FILE,
    ) -> None:
        base = Path.home() / "ChaosVR"
        self.movies_dir = (movies_dir or base / "Movies").expanduser().resolve()
        self.experiences_dir = (experiences_dir or base / "Experiences").expanduser().resolve()
        self._archive_root_raw = (archive_dir or base / "Archive").expanduser()
        self.archive_dir = self._archive_root_raw.resolve()
        self.key_file = key_file
        self.movies_dir.mkdir(parents=True, exist_ok=True)
        self.experiences_dir.mkdir(parents=True, exist_ok=True)

    def _dir_for(self, kind: str) -> Path:
        if kind == "movies":
            return self.movies_dir
        if kind == "experiences":
            return self.experiences_dir
        raise ValueError(f"Unknown library kind: {kind!r}")

    def _resolve_strict(self, kind: str, filename: str) -> Path:
        base = self._dir_for(kind)
        if not filename or "/" in filename or "\\" in filename or ".." in filename or "\x00" in filename:
            raise ValueError(f"Invalid filename rejected: {filename!r}")
        raw_cand = base / filename
        if raw_cand.is_symlink():
            raise ValueError(f"Symlink rejected: {filename!r}")
        cand = raw_cand.resolve()
        try:
            cand.relative_to(base)
        except ValueError as exc:
            raise ValueError(f"Path traversal rejected: {filename!r}") from exc
        if not cand.is_file():
            raise FileNotFoundError(f"Media file not found: {filename}")
        return cand

    def _sidecars_for(self, media_path: Path) -> list[Path]:
        candidates = [
            media_path.with_suffix(".cvr3d"),
            media_path.with_suffix(".meta.json"),
            media_path.with_name(f"{media_path.stem}.cvr3d"),
            *[Path(str(item["path"])) for item in find_subtitle_sidecars(media_path)],
        ]
        seen: set[Path] = set()
        out: list[Path] = []
        for p in candidates:
            if p not in seen and not p.is_symlink() and p.is_file() and p.parent == media_path.parent:
                seen.add(p)
                out.append(p)
        return out

    def list_items(self, kind: str) -> list[dict[str, object]]:
        base = self._dir_for(kind)
        items: list[dict[str, object]] = []
        for path in sorted(base.iterdir(), key=lambda p: p.name.lower()):
            if not path.is_file() or path.name.startswith("."):
                continue
            if path.suffix.lower() not in SUPPORTED_VIDEO_EXTS:
                continue
            sidecars = self._sidecars_for(path)
            meta: dict[str, object] = {}
            meta_file = path.with_suffix(".meta.json")
            if meta_file.is_file():
                try:
                    meta = json.loads(meta_file.read_text(encoding="utf-8"))
                except (OSError, json.JSONDecodeError):
                    meta = {}
            enhanced = bool(meta.get("enhanced")) or any(p.suffix == ".cvr3d" for p in sidecars) or ".sbs." in path.name.lower()
            items.append({
                "filename": path.name,
                "title": str(meta.get("title") or path.stem.replace("_", " ").replace("-", " ").replace(".", " ").strip()),
                "stereo_mode": str(meta.get("stereo_mode") or detect_stereo_mode(path.name)),
                "extension": path.suffix.lower().lstrip("."),
                "size_bytes": path.stat().st_size,
                "enhanced": enhanced,
                "sidecars": [p.name for p in sidecars],
                "path": str(path),
            })
        return items

    def import_movie(self, src_path: Path) -> dict[str, object]:
        src = src_path.expanduser().resolve()
        if not src.is_file():
            raise FileNotFoundError(f"Source movie not found: {src}")
        ext = src.suffix.lower()
        if ext not in SUPPORTED_VIDEO_EXTS:
            raise ValueError(f"Unsupported video extension: {ext}")
        dest_name = src.name
        dest = self.movies_dir / dest_name
        counter = 1
        while dest.exists():
            dest = self.movies_dir / f"{src.stem}-{counter}{ext}"
            counter += 1
        _atomic_copy_file(src, dest)
        return {
            "filename": dest.name,
            "title": dest.stem.replace("_", " ").replace("-", " ").strip(),
            "stereo_mode": detect_stereo_mode(dest.name),
            "extension": ext.lstrip("."),
            "size_bytes": dest.stat().st_size,
            "enhanced": False,
            "sidecars": [],
            "path": str(dest),
        }

    def move_to_archive(self, kind: str, filename: str) -> dict[str, object]:
        """Non-destructively move a media item and its sidecars into ~/ChaosVR/Archive/<kind>/."""
        target = self._resolve_strict(kind, filename)
        if self._archive_root_raw.is_symlink():
            raise ValueError("Archive directory symlink rejected")
        dest_dir = self.archive_dir / kind
        if dest_dir.is_symlink():
            raise ValueError("Archive destination symlink rejected")
        dest_dir.mkdir(parents=True, exist_ok=True)
        resolved_dest_dir = dest_dir.resolve()
        try:
            resolved_dest_dir.relative_to(self.archive_dir)
        except ValueError as exc:
            raise ValueError("Archive path traversal rejected") from exc
        family = [target, *self._sidecars_for(target)]
        for _attempt in range(32):
            suffix_idx = 0
            while any(os.path.lexists(resolved_dest_dir / _family_dest_name(target, p, suffix_idx)) for p in family):
                suffix_idx += 1
            completed: list[tuple[Path, Path]] = []
            try:
                for path in family:
                    dest = resolved_dest_dir / _family_dest_name(target, path, suffix_idx)
                    _atomic_move_no_overwrite(path, dest)
                    completed.append((path, dest))
                return {
                    "action": "removed_to_archive",
                    "kind": kind,
                    "filename": filename,
                    "archived": [str(d) for _, d in completed],
                }
            except BaseException as exc:
                rollback_errors: list[str] = []
                for orig_p, moved_p in reversed(completed):
                    try:
                        _atomic_move_no_overwrite(moved_p, orig_p)
                    except OSError as rb_exc:
                        rollback_errors.append(f"{moved_p.name}->{orig_p.name}: {rb_exc}")
                if rollback_errors:
                    raise RuntimeError(f"Archive rollback failed for {filename}: {'; '.join(rollback_errors)}") from exc
                if not isinstance(exc, FileExistsError):
                    raise
        raise RuntimeError(f"Could not find collision-free archive name for {filename}")

    def remove_from_library(self, kind: str, filename: str) -> dict[str, object]:
        """Safely archive a media item and its sidecars out of the active library folder."""
        return self.move_to_archive(kind, filename)

    def delete_from_disk(self, kind: str, filename: str) -> dict[str, object]:
        """Permanently delete a media item and its sidecars from disk."""
        target = self._resolve_strict(kind, filename)
        deleted: list[str] = []
        for path in [target, *self._sidecars_for(target)]:
            path.unlink()
            deleted.append(path.name)
        return {"action": "deleted_from_disk", "kind": kind, "filename": filename, "deleted": deleted}

    def preprocess_movie(
        self,
        filename: str,
        device: str = "auto",
        upscale: str = "sgsr",
        interpolate_fps: float | None = 60.0,
        parallax_deg: float = 1.0,
        fps: float = 30.0,
    ) -> dict[str, object]:
        """Bake a library movie into 3840x1080 Full-SBS + signed .cvr3d for direct streaming."""
        src = self._resolve_strict("movies", filename)
        sbs_out = src.with_name(f"{src.stem}.sbs.mp4")
        cvr_out = src.with_name(f"{src.stem}.sbs.cvr3d")
        key = ensure_local_hmac_key(self.key_file)
        depth_payload = bake_video_gpu(
            input_path=src,
            sbs_out_path=sbs_out,
            parallax_deg=parallax_deg,
            backend="auto",
            fps=fps,
            upscale=upscale,
            interpolate_fps=interpolate_fps,
            device=device,
            preserve_surround=True,
        )
        manifest = write_cvr3d_sidecar(
            cvr_out,
            src,
            depth_payload,
            key,
            parallax_deg=parallax_deg,
            model_id=DEFAULT_MODEL_ID,
            codec="hevc",
        )
        probe = _probe_media(sbs_out)
        meta_path = sbs_out.with_suffix(".meta.json")
        meta = {
            "id": sbs_out.stem,
            "title": src.stem.replace("_", " ").replace("-", " ").strip(),
            "stereo_mode": "FULL_SBS",
            "filename": sbs_out.name,
            "size_bytes": sbs_out.stat().st_size,
            "sha256": _sha256_file(sbs_out),
            "width": probe["width"],
            "height": probe["height"],
            "fps": probe["fps"],
            "audio_channels": probe["audio_channels"],
            "enhanced": True,
        }
        meta_path.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
        return {"sbs_out": str(sbs_out), "sidecar_out": str(cvr_out), "manifest": manifest, "meta": meta}

    def push_movie_to_phone_adb(self, filename: str, serial: str | None = None) -> dict[str, object]:
        src = self._resolve_strict("movies", filename)
        sidecar = src.with_suffix(".cvr3d")
        if not sidecar.is_file():
            sidecar = src.with_name(f"{src.stem}.cvr3d")
        if not sidecar.is_file():
            raise FileNotFoundError(f"Preprocess movie first to generate sidecar for {filename}")
        return transfer_to_phone_adb(src, sidecar, serial=serial)

    def _tag_for_mode(self, stereo_mode: str, fallback_name: str) -> tuple[str, str]:
        req = stereo_mode.strip().upper()
        if not req or req == "AUTO":
            resolved = detect_stereo_mode(fallback_name)
            if resolved == "REALTIME_2D_TO_3D":
                resolved = "VR360_MONO"
        else:
            resolved = req
        tag = _STEREO_FILE_TAGS.get(resolved, "360")
        return resolved, tag

    def import_experience_file(
        self,
        src_path: Path,
        stereo_mode: str = "auto",
        title: str = "",
        enhance: bool = True,
        max_height: int = 1920,
        target_fps: int = 60,
    ) -> dict[str, object]:
        src = src_path.expanduser().resolve()
        if not src.is_file():
            raise FileNotFoundError(f"Experience file not found: {src}")
        ext = src.suffix.lower()
        if ext not in SUPPORTED_VIDEO_EXTS:
            raise ValueError(f"Unsupported video extension: {ext}")
        resolved_mode, tag = self._tag_for_mode(stereo_mode, src.name)
        base_slug = _slugify(title or src.stem)
        stem = f"{base_slug}.{tag}" if tag else base_slug
        final_path = self.experiences_dir / f"{stem}.mp4" if enhance else self.experiences_dir / f"{stem}{ext}"
        counter = 1
        while final_path.exists():
            final_path = final_path.with_name(f"{stem}-{counter}{final_path.suffix}")
            counter += 1

        did_enhance = False
        if enhance:
            did_enhance = _enhance_clip(src, final_path, max_height=max_height, target_fps=target_fps)
        else:
            _atomic_copy_file(src, final_path)

        probe = _probe_media(final_path)
        meta = {
            "id": final_path.stem,
            "title": (title or src.stem.replace("_", " ").replace("-", " ")).strip(),
            "category": "custom",
            "stereo_mode": resolved_mode,
            "filename": final_path.name,
            "size_bytes": final_path.stat().st_size,
            "sha256": _sha256_file(final_path),
            "width": probe["width"],
            "height": probe["height"],
            "fps": probe["fps"],
            "audio_channels": probe["audio_channels"],
            "enhanced": did_enhance,
        }
        final_path.with_suffix(".meta.json").write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
        return meta

    def import_experience_url(
        self,
        url: str,
        title: str = "",
        stereo_mode: str = "auto",
        max_height: int = 1920,
        target_fps: int = 60,
        enhance: bool = True,
    ) -> dict[str, object]:
        clean_url = url.strip()
        if not (clean_url.startswith("https://") or clean_url.startswith("http://")):
            raise ValueError("Experience URL must start with http:// or https://")
        yt_dlp = shutil.which("yt-dlp")
        if not yt_dlp:
            raise RuntimeError("yt-dlp not found on PATH")
        tmp_dir = self.experiences_dir / ".download_tmp"
        tmp_dir.mkdir(parents=True, exist_ok=True)
        slug = _slugify(title or "custom-vr-experience")
        raw_tpl = str(tmp_dir / f"{slug}.%(ext)s")
        fmt_sel = (
            f"bestvideo[height<={max_height}][ext=mp4]+bestaudio[ext=m4a]"
            f"/bestvideo[height<={max_height}]+bestaudio"
            f"/best[height<={max_height}]/best"
        )
        proc = subprocess.run(
            [
                yt_dlp,
                "--no-overwrites",
                "--no-playlist",
                "--no-warnings",
                "--merge-output-format", "mp4",
                "-f", fmt_sel,
                "-o", raw_tpl,
                clean_url,
            ],
            capture_output=True,
            text=True,
            timeout=360,
            check=False,
        )
        candidates = sorted(
            p for p in tmp_dir.glob(f"{slug}.*")
            if p.is_file() and p.suffix.lower() in SUPPORTED_VIDEO_EXTS
        )
        if proc.returncode != 0 or not candidates:
            err = (proc.stderr or proc.stdout or "yt-dlp download failed").strip().splitlines()[-1:]
            raise RuntimeError(err[0] if err else "yt-dlp download failed")
        raw_file = candidates[0]
        try:
            meta = self.import_experience_file(
                raw_file,
                stereo_mode=stereo_mode,
                title=title or raw_file.stem,
                enhance=enhance,
                max_height=max_height,
                target_fps=target_fps,
            )
            meta["source_url"] = clean_url
            (self.experiences_dir / str(meta["filename"])).with_suffix(".meta.json").write_text(
                json.dumps(meta, indent=2) + "\n", encoding="utf-8"
            )
            return meta
        finally:
            if raw_file.exists():
                try:
                    raw_file.unlink()
                except OSError:
                    pass

    def enhance_existing_experience(self, filename: str, max_height: int = 1920, target_fps: int = 60) -> dict[str, object]:
        src = self._resolve_strict("experiences", filename)
        enhanced = _enhance_clip(src, src, max_height=max_height, target_fps=target_fps)
        probe = _probe_media(src)
        meta_path = src.with_suffix(".meta.json")
        meta: dict[str, object] = {}
        if meta_path.is_file():
            try:
                meta = json.loads(meta_path.read_text(encoding="utf-8"))
            except (OSError, json.JSONDecodeError):
                meta = {}
        meta.update({
            "filename": src.name,
            "size_bytes": src.stat().st_size,
            "sha256": _sha256_file(src),
            "width": probe["width"],
            "height": probe["height"],
            "fps": probe["fps"],
            "audio_channels": probe["audio_channels"],
            "enhanced": enhanced,
        })
        meta_path.write_text(json.dumps(meta, indent=2) + "\n", encoding="utf-8")
        return meta

    def sync_curated_top_10(self, limit: int = 10) -> dict[str, object]:
        return sync_experiences(out_dir=self.experiences_dir, limit=limit, enhance=True)
