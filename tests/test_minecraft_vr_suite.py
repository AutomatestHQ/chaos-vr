# SPDX-License-Identifier: MIT
from __future__ import annotations

import hashlib
import hmac
import json
import math
import stat
import struct
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))

from chaos_vr_baker.minecraft_byoa_baker import (
    CANONICAL_16_ENTITY_TEXTURES,
    CORE_SURVIVAL_BLOCK_TEXTURES,
    MOJANG_NON_AFFILIATION_NOTICE,
    bake_local_byoa_cvrmc,
    verify_local_byoa_cvrmc,
)
from chaos_vr_baker.vivecraft_rog_streamer import (
    HOST_THERMAL_GATE_TRIPPED,
    HOST_THERMAL_MAX_C,
    HOST_VRAM_CEILING_MIB,
    OPENTRACK_UDP_STRUCT,
    ImuHeadQuat,
    generate_opentrack_udp_profile_ini,
    pack_opentrack_udp_packet,
    plan_rog_vivecraft_gpu_session,
    probe_rog_vivecraft_readiness,
    render_rollback_trapped_vivecraft_script,
    unpack_opentrack_udp_packet,
)


def _write_synthetic_cc0_mock_jar(jar_path: Path, omit_mob: str = "") -> None:
    """Creates a tiny CC0 synthetic test archive mimicking Mojang path layout (0 Mojang bytes)."""
    tiny_png = b"\x89PNG\r\n\x1a\nCC0_SYNTHETIC_FIXTURE"
    with zipfile.ZipFile(jar_path, "w") as zf:
        zf.writestr("version.json", json.dumps({"id": "1.21.4-synthetic-test"}))
        for mob_slug, paths in CANONICAL_16_ENTITY_TEXTURES.items():
            if mob_slug == omit_mob:
                continue
            zf.writestr(paths[0], tiny_png + mob_slug.encode("ascii"))
        for blk in CORE_SURVIVAL_BLOCK_TEXTURES:
            zf.writestr(blk, tiny_png + blk.encode("ascii"))


class MinecraftVrSuiteTests(unittest.TestCase):
    def test_all_16_main_characters_and_mobs_mapped(self) -> None:
        self.assertEqual(len(CANONICAL_16_ENTITY_TEXTURES), 16)
        for key in ("steve", "alex", "creeper", "enderman", "villager", "wolf_tamed", "ender_dragon"):
            self.assertIn(key, CANONICAL_16_ENTITY_TEXTURES)

    def test_bake_and_verify_local_byoa_cvrmc_pack(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            jar = Path(td) / "mock-1.21.4.jar"
            out = Path(td) / "official-mc.cvrmc"
            key = b"0123456789abcdef0123456789abcdef"
            _write_synthetic_cc0_mock_jar(jar)
            manifest = bake_local_byoa_cvrmc(jar, out, key, forbid_git_tree=True)
            self.assertEqual(manifest["entity_count"], 16)
            self.assertTrue(manifest["redistribution_forbidden"])
            self.assertEqual(manifest["disclaimer"], MOJANG_NON_AFFILIATION_NOTICE)
            self.assertEqual(stat.S_IMODE(out.stat().st_mode), 0o600)
            ok, msg = verify_local_byoa_cvrmc(out, key)
            self.assertTrue(ok, msg)

    def test_tampered_byoa_pack_fails_hmac_verification(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            jar = Path(td) / "mock.jar"
            out = Path(td) / "pack.cvrmc"
            _write_synthetic_cc0_mock_jar(jar)
            bake_local_byoa_cvrmc(jar, out, b"secret_key_alpha_12345", forbid_git_tree=False)
            ok, _ = verify_local_byoa_cvrmc(out, b"wrong_key_beta_6789012")
            self.assertFalse(ok)

    def test_byoa_refuses_output_inside_git_worktree(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            repo = Path(td) / "git_repo"
            (repo / ".git").mkdir(parents=True)
            jar = Path(td) / "mock.jar"
            _write_synthetic_cc0_mock_jar(jar)
            with self.assertRaises(PermissionError):
                bake_local_byoa_cvrmc(jar, repo / "assets" / "leak.cvrmc", b"0123456789abcdef0123", forbid_git_tree=True)

    def test_incomplete_jar_missing_creeper_fails_closed(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            jar = Path(td) / "knockoff.jar"
            _write_synthetic_cc0_mock_jar(jar, omit_mob="creeper")
            with self.assertRaises(ValueError):
                bake_local_byoa_cvrmc(jar, Path(td) / "out.cvrmc", b"0123456789abcdef0123", forbid_git_tree=False)

    def test_verify_rejects_missing_digest_extra_member_symlink_and_bad_bake_args(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            out = Path(td) / "missing.cvrmc"
            key = b"0123456789abcdef0123456789abcdef"
            entities = {k: v[0] for k, v in CANONICAL_16_ENTITY_TEXTURES.items()}
            manifest = {
                "schema": "cvrmc-byoa/v1",
                "source_jar_sha256": "a" * 64,
                "entity_count": 16,
                "block_count": 0,
                "entities": entities,
                "asset_digests": {},
                "local_personal_use_only": True,
                "redistribution_forbidden": True,
                "disclaimer": MOJANG_NON_AFFILIATION_NOTICE,
            }
            m_bytes = json.dumps(manifest, sort_keys=True, separators=(",", ":")).encode("utf-8")
            sig = hmac.new(key, m_bytes, hashlib.sha256).hexdigest().encode("ascii")
            with zipfile.ZipFile(out, "w") as zf:
                zf.writestr("manifest.json", m_bytes)
                zf.writestr("signature.hmac", sig)
            ok, msg = verify_local_byoa_cvrmc(out, key)
            self.assertFalse(ok)
            self.assertIn("missing digest", msg)

            dup = Path(td) / "dup.cvrmc"
            with zipfile.ZipFile(dup, "w") as zf:
                zf.writestr("manifest.json", m_bytes)
                zf.writestr("manifest.json", b"{}")
                zf.writestr("signature.hmac", sig)
            ok, msg = verify_local_byoa_cvrmc(dup, key)
            self.assertFalse(ok)
            self.assertIn("duplicate", msg)

            jar = Path(td) / "mock.jar"
            valid_out = Path(td) / "valid.cvrmc"
            _write_synthetic_cc0_mock_jar(jar)
            bake_local_byoa_cvrmc(jar, valid_out, key, forbid_git_tree=True)
            with zipfile.ZipFile(valid_out, "a") as zf:
                zf.writestr("evil_extra.bin", b"inject")
            ok, msg = verify_local_byoa_cvrmc(valid_out, key)
            self.assertFalse(ok)
            self.assertIn("unexpected extra", msg)

            with self.assertRaises(ValueError):
                bake_local_byoa_cvrmc(jar, jar, key, forbid_git_tree=True)
            for bad_out in (
                Path("https://example.com/leak.cvrmc"),
                Path("s3://bucket/leak.cvrmc"),
                Path("file:///tmp/leak.cvrmc"),
                Path("user@host:leak.cvrmc"),
            ):
                with self.assertRaisesRegex(PermissionError, "remote URI"):
                    bake_local_byoa_cvrmc(jar, bad_out, key, forbid_git_tree=True)

            # Symlink ZIP member rejected
            sym_jar = Path(td) / "sym.jar"
            with zipfile.ZipFile(sym_jar, "w") as zf:
                zf.writestr("version.json", json.dumps({"id": "1.21.4-sym"}))
                zi = zipfile.ZipInfo(CANONICAL_16_ENTITY_TEXTURES["steve"][0])
                zi.external_attr = (stat.S_IFLNK | 0o777) << 16
                zf.writestr(zi, b"assets/minecraft/textures/entity/steve.png")
            with self.assertRaisesRegex(ValueError, "symlink"):
                bake_local_byoa_cvrmc(sym_jar, Path(td) / "sym.cvrmc", key, forbid_git_tree=True)

    def test_opentrack_udp_packet_is_48_bytes_little_endian(self) -> None:
        pkt = pack_opentrack_udp_packet(ImuHeadQuat(0.0, 0.0, 0.0, 1.0))
        self.assertEqual(len(pkt), 48)
        self.assertEqual(OPENTRACK_UDP_STRUCT.size, 48)
        pose = unpack_opentrack_udp_packet(pkt)
        self.assertAlmostEqual(pose["yaw_deg"], 0.0, places=5)
        self.assertAlmostEqual(pose["pitch_deg"], 0.0, places=5)

    def test_opentrack_90_deg_yaw_rotation_and_recenter(self) -> None:
        s = math.sqrt(0.5)
        pkt = pack_opentrack_udp_packet(ImuHeadQuat(0.0, s, 0.0, s), yaw_zero_deg=0.0)
        self.assertAlmostEqual(unpack_opentrack_udp_packet(pkt)["yaw_deg"], 90.0, places=3)
        recentered = pack_opentrack_udp_packet(ImuHeadQuat(0.0, s, 0.0, s), yaw_zero_deg=90.0)
        self.assertAlmostEqual(unpack_opentrack_udp_packet(recentered)["yaw_deg"], 0.0, places=3)

    def test_unpack_rejects_malformed_and_nonfinite_opentrack_packet(self) -> None:
        with self.assertRaises(ValueError):
            unpack_opentrack_udp_packet(b"short")
        nan_pkt = struct.pack("<6d", 0.0, 0.0, 0.0, float("nan"), 0.0, 0.0)
        with self.assertRaises(ValueError):
            unpack_opentrack_udp_packet(nan_pkt)
        with self.assertRaises(ValueError):
            pack_opentrack_udp_packet(ImuHeadQuat(0.0, 0.0, 0.0, 0.0))

    def test_rog_gpu_session_sets_prefer_gpusched_false_when_pausing_llama(self) -> None:
        plan = plan_rog_vivecraft_gpu_session(pauses_llama_coder=True)
        self.assertEqual(plan["cmd"], "vr.launch_host_vivecraft")
        self.assertEqual(plan["control_validator"], "validate_host_vr_gpu_job")
        self.assertEqual(plan["vram_ceiling_mib"], HOST_VRAM_CEILING_MIB)
        self.assertEqual(plan["thermal_max_c"], HOST_THERMAL_MAX_C)
        self.assertEqual(plan["thermal_gate_error"], HOST_THERMAL_GATE_TRIPPED)
        self.assertFalse(plan["prefer_gpusched"])
        self.assertEqual(plan["pauses_service"], "llama-coder.service")
        self.assertLessEqual(int(plan["projected_vram_mib"]), HOST_VRAM_CEILING_MIB)

    def test_rog_gpu_session_rejects_vram_overflow_and_invalid_types(self) -> None:
        with self.assertRaises(ValueError):
            plan_rog_vivecraft_gpu_session(estimated_mc_vivecraft_vram_mib=4600, nvenc_sbs_vram_mib=500)
        with self.assertRaises(ValueError):
            plan_rog_vivecraft_gpu_session(estimated_mc_vivecraft_vram_mib=-100, nvenc_sbs_vram_mib=500)
        with self.assertRaises(ValueError):
            plan_rog_vivecraft_gpu_session(estimated_mc_vivecraft_vram_mib=True, nvenc_sbs_vram_mib=100)  # type: ignore[arg-type]

    def test_dualsense_controller_ids_included(self) -> None:
        plan = plan_rog_vivecraft_gpu_session()
        self.assertIn("054C:0CE6", plan["supported_controllers"])

    def test_mojang_disclaimer_matches_guidelines(self) -> None:
        self.assertIn("NOT AN OFFICIAL MINECRAFT PRODUCT", MOJANG_NON_AFFILIATION_NOTICE)
        self.assertIn("MOJANG OR MICROSOFT", MOJANG_NON_AFFILIATION_NOTICE)

    def test_opentrack_profile_ini_binds_udp_4242(self) -> None:
        ini = generate_opentrack_udp_profile_ini(4242)
        self.assertIn("tracker-dll=opentrack-tracker-udp", ini)
        self.assertIn("port=4242", ini)
        with self.assertRaises(ValueError):
            generate_opentrack_udp_profile_ini(True)  # type: ignore[arg-type]

    def test_rog_vivecraft_readiness_doctor_detects_mods_and_jar(self) -> None:
        with tempfile.TemporaryDirectory() as td:
            mc = Path(td) / ".minecraft"
            (mc / "versions" / "1.21.4").mkdir(parents=True)
            (mc / "versions" / "1.21.4" / "1.21.4.jar").write_bytes(b"jar")
            (mc / "mods").mkdir(parents=True)
            for mod in ("vivecraft-1.21.4.jar", "controlify-2.0.jar", "sodium-0.6.jar"):
                (mc / "mods" / mod).write_bytes(b"mod")
            rep = probe_rog_vivecraft_readiness(mc, target_mc_version="1.21.4")
            self.assertTrue(rep["checks"]["vivecraft_mod_present"])
            self.assertTrue(rep["checks"]["controlify_dualsense_mod_present"])
            with self.assertRaises(ValueError):
                probe_rog_vivecraft_readiness(mc, target_mc_version="../escape")

    def test_opentrack_gimbal_lock_and_large_quat_norm(self) -> None:
        c = math.sqrt(0.5)
        for pitch_sign in (1.0, -1.0):
            for yaw_deg in (0.0, 30.0, 45.0, -60.0):
                cy, sy = math.cos(math.radians(yaw_deg) / 2.0), math.sin(math.radians(yaw_deg) / 2.0)
                q_pole = ImuHeadQuat(pitch_sign * c * cy, c * sy, -pitch_sign * c * sy, c * cy)
                pose = unpack_opentrack_udp_packet(pack_opentrack_udp_packet(q_pole))
                self.assertAlmostEqual(pose["pitch_deg"], pitch_sign * 90.0, places=4)
                self.assertAlmostEqual(pose["yaw_deg"], yaw_deg, places=3)
                self.assertAlmostEqual(pose["roll_deg"], 0.0, places=4)
        big = unpack_opentrack_udp_packet(pack_opentrack_udp_packet(ImuHeadQuat(0.0, 1e200, 0.0, 1e200)))
        self.assertAlmostEqual(big["yaw_deg"], 90.0, places=3)
        for extreme_yaw in (1e308, -1e308, 360.1, -360.1):
            with self.assertRaises(ValueError):
                pack_opentrack_udp_packet(ImuHeadQuat(0.0, 0.0, 0.0, 1.0), yaw_zero_deg=extreme_yaw)

    def test_rollback_trapped_launcher_restores_llama_coder_on_exit(self) -> None:
        script = render_rollback_trapped_vivecraft_script(4242)
        self.assertIn("trap restore_llama EXIT", script)
        self.assertIn("systemctl --user is-active --quiet llama-coder.service", script)
        self.assertIn("systemctl --user start llama-coder.service", script)


if __name__ == "__main__":
    unittest.main()
