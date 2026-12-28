# SPDX-License-Identifier: MIT
"""Local-only BYOA Official Minecraft .jar asset validator & 0600 HMAC-signed .cvrmc pack baker.

Zero Mojang assets are bundled in source control or public releases. This utility runs strictly
on the licensed owner's workstation to repackage their locally installed Minecraft Java .jar
into an authenticated local .cvrmc bundle for personal Chaos VR Survival play.
"""
from __future__ import annotations

import errno
import hashlib
import hmac
import json
import os
import re
import stat
import tempfile
import zipfile
import zlib
from pathlib import Path

CVRMC_SCHEMA = "cvrmc-byoa/v1"
MOJANG_NON_AFFILIATION_NOTICE = (
    "NOT AN OFFICIAL MINECRAFT PRODUCT. NOT APPROVED BY OR ASSOCIATED WITH MOJANG OR MICROSOFT."
)
MAX_TEXTURE_BYTES = 16 * 1024 * 1024
MAX_TOTAL_BYOA_BYTES = 64 * 1024 * 1024
MAX_MANIFEST_BYTES = 1 * 1024 * 1024
PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
_SHA256_HEX_RE = re.compile(r"^[0-9a-f]{64}$")
_REMOTE_URI_OR_SCP_RE = re.compile(r"^(?:[A-Za-z][A-Za-z0-9+.-]+:/|//|[^/\\:@]+@[^/\\:]+:)")

CANONICAL_16_ENTITY_TEXTURES: dict[str, tuple[str, ...]] = {
    "steve": (
        "assets/minecraft/textures/entity/player/wide/steve.png",
        "assets/minecraft/textures/entity/steve.png",
    ),
    "alex": (
        "assets/minecraft/textures/entity/player/slim/alex.png",
        "assets/minecraft/textures/entity/alex.png",
    ),
    "creeper": ("assets/minecraft/textures/entity/creeper/creeper.png",),
    "zombie": ("assets/minecraft/textures/entity/zombie/zombie.png",),
    "skeleton": ("assets/minecraft/textures/entity/skeleton/skeleton.png",),
    "spider": ("assets/minecraft/textures/entity/spider/spider.png",),
    "enderman": ("assets/minecraft/textures/entity/enderman/enderman.png",),
    "villager": ("assets/minecraft/textures/entity/villager/villager.png",),
    "iron_golem": ("assets/minecraft/textures/entity/iron_golem/iron_golem.png",),
    "wolf_tamed": ("assets/minecraft/textures/entity/wolf/wolf_tame.png",),
    "pig": ("assets/minecraft/textures/entity/pig/pig.png",),
    "cow": ("assets/minecraft/textures/entity/cow/cow.png",),
    "sheep": ("assets/minecraft/textures/entity/sheep/sheep.png",),
    "chicken": ("assets/minecraft/textures/entity/chicken.png",),
    "piglin": ("assets/minecraft/textures/entity/piglin/piglin.png",),
    "ender_dragon": ("assets/minecraft/textures/entity/enderdragon/dragon.png",),
}

CORE_SURVIVAL_BLOCK_TEXTURES: tuple[str, ...] = (
    "assets/minecraft/textures/block/grass_block_side.png",
    "assets/minecraft/textures/block/dirt.png",
    "assets/minecraft/textures/block/stone.png",
    "assets/minecraft/textures/block/cobblestone.png",
    "assets/minecraft/textures/block/oak_log.png",
    "assets/minecraft/textures/block/oak_planks.png",
    "assets/minecraft/textures/block/crafting_table_top.png",
    "assets/minecraft/textures/block/furnace_front.png",
    "assets/minecraft/textures/block/coal_ore.png",
    "assets/minecraft/textures/block/iron_ore.png",
    "assets/minecraft/textures/block/diamond_ore.png",
    "assets/minecraft/textures/block/emerald_ore.png",
)

_CORE_BLOCK_SET: frozenset[str] = frozenset(CORE_SURVIVAL_BLOCK_TEXTURES)


def _entry_exists(path: Path) -> bool:
    try:
        os.lstat(path)
        return True
    except OSError as exc:
        if exc.errno in (errno.ENOENT, errno.ENOTDIR):
            return False
        raise PermissionError(f"Cannot inspect git marker path ({path}): {exc}") from exc


def _has_git_marker(directory: Path) -> bool:
    if _entry_exists(directory / ".git"):
        return True
    return (
        _entry_exists(directory / "HEAD")
        and _entry_exists(directory / "objects")
        and (_entry_exists(directory / "refs") or _entry_exists(directory / "reftable"))
    )


def _is_inside_git_worktree(dest_path: Path) -> bool:
    expanded = dest_path.expanduser()
    resolved = expanded.resolve()
    if ".git" in expanded.parts or ".git" in resolved.parts:
        return True
    for base in (expanded.parent, resolved.parent):
        for candidate in (base, *base.parents):
            if _has_git_marker(candidate):
                return True
    return False


def _canonical_json(data: dict[str, object]) -> bytes:
    return json.dumps(data, sort_keys=True, separators=(",", ":")).encode("utf-8")


def _sha256_file_stream(path: Path) -> str:
    h = hashlib.sha256()
    with path.open("rb") as fh:
        while chunk := fh.read(1024 * 1024):
            h.update(chunk)
    return h.hexdigest()


def _read_bounded_member(zf: zipfile.ZipFile, name: str, limit: int) -> bytes:
    info = zf.getinfo(name)
    if info.flag_bits & 0x1:
        raise ValueError(f"ZIP member {name!r} is encrypted")
    if stat.S_ISLNK(info.external_attr >> 16):
        raise ValueError(f"ZIP member {name!r} is a symlink")
    if info.file_size > limit:
        raise ValueError(f"ZIP member {name!r} exceeds size cap ({info.file_size} > {limit})")
    with zf.open(info, "r") as fh:
        raw = fh.read(limit + 1)
    if len(raw) > limit:
        raise ValueError(f"ZIP member {name!r} decompressed past size cap {limit}")
    return raw


def _read_validated_png(zf: zipfile.ZipFile, name: str) -> bytes:
    blob = _read_bounded_member(zf, name, MAX_TEXTURE_BYTES)
    if not blob.startswith(PNG_MAGIC):
        raise ValueError(f"ZIP member {name!r} is not a valid PNG texture")
    return blob


def bake_local_byoa_cvrmc(
    official_jar_path: Path,
    out_cvrmc_path: Path,
    signing_key: bytes,
    *,
    forbid_git_tree: bool = True,
) -> dict[str, object]:
    """Extracts verified official character/mob & survival block textures into a local 0600 .cvrmc pack."""
    if not isinstance(signing_key, (bytes, bytearray)) or len(signing_key) < 16:
        raise ValueError("signing_key must be >= 16 bytes")
    raw_out = str(out_cvrmc_path)
    if "://" in raw_out or _REMOTE_URI_OR_SCP_RE.match(raw_out):
        raise PermissionError(f"Refusing remote URI output path for BYOA archive: {out_cvrmc_path}")
    jar_path = official_jar_path.expanduser().resolve()
    out_path = out_cvrmc_path.expanduser().resolve()
    if jar_path == out_path:
        raise ValueError("out_cvrmc_path must not overwrite official_jar_path")
    if not jar_path.is_file():
        raise FileNotFoundError(f"Official Minecraft client .jar not found: {jar_path}")
    if forbid_git_tree and _is_inside_git_worktree(out_cvrmc_path):
        raise PermissionError(
            f"Refusing to write BYOA .cvrmc archive inside git worktree ({out_path}); "
            "Mojang EULA forbids committing or redistributing official game assets."
        )

    matched_entities: dict[str, str] = {}
    matched_blocks: list[str] = []
    extracted_blobs: dict[str, bytes] = {}
    total_bytes = 0

    with zipfile.ZipFile(jar_path, "r") as zf:
        raw_names = zf.namelist()
        if len(raw_names) != len(set(raw_names)):
            raise ValueError("Input archive contains duplicate member names")
        names = set(raw_names)
        if "version.json" not in names:
            raise ValueError("Input archive is missing Mojang version.json metadata")
        ver_doc = json.loads(_read_bounded_member(zf, "version.json", MAX_MANIFEST_BYTES).decode("utf-8"))
        if not isinstance(ver_doc, dict):
            raise ValueError("version.json root must be a JSON object")
        mc_version = str(ver_doc.get("id") or ver_doc.get("name") or "unknown")

        for mob_slug, candidates in CANONICAL_16_ENTITY_TEXTURES.items():
            found = next((c for c in candidates if c in names), None)
            if found is None:
                raise ValueError(f"Official .jar missing canonical character/mob texture for {mob_slug!r}")
            blob = _read_validated_png(zf, found)
            total_bytes += len(blob)
            if total_bytes > MAX_TOTAL_BYOA_BYTES:
                raise ValueError("Extracted BYOA textures exceed total size budget")
            matched_entities[mob_slug] = found
            extracted_blobs[found] = blob

        for blk in CORE_SURVIVAL_BLOCK_TEXTURES:
            if blk in names:
                blob = _read_validated_png(zf, blk)
                total_bytes += len(blob)
                if total_bytes > MAX_TOTAL_BYOA_BYTES:
                    raise ValueError("Extracted BYOA textures exceed total size budget")
                matched_blocks.append(blk)
                extracted_blobs[blk] = blob

    asset_digests = {
        rel: hashlib.sha256(raw).hexdigest()
        for rel, raw in sorted(extracted_blobs.items())
    }
    manifest: dict[str, object] = {
        "schema": CVRMC_SCHEMA,
        "minecraft_version": mc_version,
        "source_jar_sha256": _sha256_file_stream(jar_path),
        "entity_count": len(matched_entities),
        "entities": matched_entities,
        "block_count": len(matched_blocks),
        "asset_digests": asset_digests,
        "local_personal_use_only": True,
        "redistribution_forbidden": True,
        "disclaimer": MOJANG_NON_AFFILIATION_NOTICE,
    }
    manifest_bytes = _canonical_json(manifest)
    sig_hex = hmac.new(bytes(signing_key), manifest_bytes, hashlib.sha256).hexdigest()

    out_path.parent.mkdir(parents=True, exist_ok=True)
    fd, tmp_name = tempfile.mkstemp(prefix=".cvrmc-", suffix=".tmp", dir=out_path.parent)
    tmp_path = Path(tmp_name)
    fd_owned = False
    try:
        os.fchmod(fd, 0o600)
        fh = os.fdopen(fd, "wb")
        fd_owned = True
        with fh:
            with zipfile.ZipFile(fh, "w", compression=zipfile.ZIP_DEFLATED) as out_zf:
                out_zf.writestr("manifest.json", manifest_bytes)
                out_zf.writestr("signature.hmac", sig_hex.encode("ascii"))
                for rel, raw in sorted(extracted_blobs.items()):
                    out_zf.writestr(rel, raw)
        os.replace(tmp_path, out_path)
    except BaseException:
        if not fd_owned:
            os.close(fd)
        tmp_path.unlink(missing_ok=True)
        raise
    return manifest


def verify_local_byoa_cvrmc(cvrmc_path: Path, signing_key: bytes) -> tuple[bool, str]:
    if not isinstance(signing_key, (bytes, bytearray)) or len(signing_key) < 16 or not cvrmc_path.is_file():
        return False, "missing file or invalid signing key"
    try:
        with zipfile.ZipFile(cvrmc_path, "r") as zf:
            names = zf.namelist()
            if len(names) != len(set(names)):
                return False, "duplicate ZIP member names"
            manifest_bytes = _read_bounded_member(zf, "manifest.json", MAX_MANIFEST_BYTES)
            sig_hex = _read_bounded_member(zf, "signature.hmac", 256).decode("ascii").strip()
            expected_sig = hmac.new(bytes(signing_key), manifest_bytes, hashlib.sha256).hexdigest()
            if not hmac.compare_digest(sig_hex, expected_sig):
                return False, "HMAC signature mismatch"
            doc = json.loads(manifest_bytes.decode("utf-8"))
            if not isinstance(doc, dict):
                return False, "manifest root must be an object"
            src_sha = doc.get("source_jar_sha256")
            if (
                doc.get("schema") != CVRMC_SCHEMA
                or doc.get("local_personal_use_only") is not True
                or doc.get("redistribution_forbidden") is not True
                or doc.get("disclaimer") != MOJANG_NON_AFFILIATION_NOTICE
                or not isinstance(src_sha, str)
                or not _SHA256_HEX_RE.fullmatch(src_sha)
            ):
                return False, "invalid BYOA manifest schema or redistribution guard"
            entity_count = doc.get("entity_count")
            block_count = doc.get("block_count")
            entities = doc.get("entities")
            asset_digests = doc.get("asset_digests")
            if (
                type(entity_count) is not int
                or entity_count != len(CANONICAL_16_ENTITY_TEXTURES)
                or not isinstance(entities, dict)
                or set(entities.keys()) != set(CANONICAL_16_ENTITY_TEXTURES.keys())
                or not isinstance(asset_digests, dict)
            ):
                return False, "incomplete canonical 16-character set"
            for slug, rel in entities.items():
                if not isinstance(rel, str) or rel not in CANONICAL_16_ENTITY_TEXTURES[slug]:
                    return False, f"unexpected entity path for {slug}"
                if rel not in asset_digests:
                    return False, f"missing digest for entity {slug}"
            entity_paths = set(entities.values())
            if (
                type(block_count) is not int
                or block_count < 0
                or block_count != len(asset_digests) - len(entity_paths)
            ):
                return False, "invalid block_count in BYOA manifest"
            expected_members = {"manifest.json", "signature.hmac"} | set(asset_digests.keys())
            if set(names) != expected_members:
                return False, "unexpected extra or missing ZIP member"
            total_bytes = 0
            for rel, digest in asset_digests.items():
                allowed = rel in entity_paths or rel in _CORE_BLOCK_SET
                if not isinstance(rel, str) or not allowed or not isinstance(digest, str):
                    return False, f"disallowed asset entry: {rel!r}"
                blob = _read_validated_png(zf, rel)
                total_bytes += len(blob)
                if total_bytes > MAX_TOTAL_BYOA_BYTES:
                    return False, "archive exceeds total BYOA size cap"
                if not hmac.compare_digest(hashlib.sha256(blob).hexdigest(), digest):
                    return False, f"asset SHA-256 mismatch: {rel}"
    except (
        OSError,
        KeyError,
        ValueError,
        zipfile.BadZipFile,
        UnicodeDecodeError,
        RuntimeError,
        NotImplementedError,
        zlib.error,
    ) as exc:
        return False, f"corrupt .cvrmc: {exc}"
    return True, "OK"
