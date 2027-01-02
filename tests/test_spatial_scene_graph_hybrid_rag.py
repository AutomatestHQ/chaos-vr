# SPDX-License-Identifier: MIT
"""Unit tests for incremental spatial scene graph and hybrid RAG retriever (RGA-CVR-E1)."""

from __future__ import annotations

import math
import pathlib
import sys
import unittest

_BAKER_ROOT = str(pathlib.Path(__file__).resolve().parents[1] / "tools" / "rog-baker")
if _BAKER_ROOT not in sys.path:
    sys.path.insert(0, _BAKER_ROOT)

from chaos_vr_baker import spatial_scene_graph_hybrid_rag as mod  # noqa: E402


class TestSpatialSceneGraphHybridRag(unittest.TestCase):
    def _sample_assets(self) -> list[mod.SceneAsset]:
        return [
            mod.SceneAsset(
                asset_id="emerald_hall",
                kind="scene_node",
                description="emerald voxel hall lighting shader",
                target_hz=90,
                frame_ms=8.5,
                edges=("sky_dome",),
            ),
            mod.SceneAsset(
                asset_id="voxel_collider",
                kind="collider",
                description="static floor box collider",
                target_hz=90,
                frame_ms=4.2,
                edges=("emerald_hall",),
            ),
            mod.SceneAsset(
                asset_id="heavy_shader",
                kind="shader",
                description="emerald raymarch shader exceeds budget",
                target_hz=90,
                frame_ms=14.0,
            ),
            mod.SceneAsset(
                asset_id="quest_120_node",
                kind="scene_node",
                description="emerald hall optimized for 120hz",
                target_hz=120,
                frame_ms=6.5,
            ),
        ]

    def test_constants(self) -> None:
        self.assertEqual(mod.RRF_K, 60)
        self.assertEqual(mod.QUEST3_REFRESH_HZ, frozenset({72, 90, 120}))
        self.assertEqual(mod.ROG_VRAM_CAP_MIB, 4740)
        self.assertEqual(mod.VOXEL_EMERALD_PRIMARY, "#3C8527")
        self.assertEqual(mod.VOXEL_EMERALD_ACCENT, "#4ADE32")
        self.assertEqual(mod.VALID_ASSET_KINDS, frozenset({"scene_node", "shader", "collider"}))
        self.assertEqual(mod.MAX_NEIGHBORS_PER_NODE, 256)
        self.assertEqual(mod.MAX_MULTIHOP_DEPTH, 4)

    def test_incremental_graph_delta_and_symmetric_diff(self) -> None:
        graph = mod.IncrementalSpatialSceneGraph()
        first = graph.apply_delta({"a": ["b", "c"], "b": ["c"]})
        self.assertEqual(
            first,
            {
                "complexity": "O(delta_E)",
                "dirty_nodes": 2,
                "delta_edges": 3,
                "total_nodes": 2,
            },
        )
        # Replacing {"b", "c"} with {"c", "d"} flips 2 edges ("b" removed, "d" added).
        second = graph.apply_delta({"a": ["c", "d"]})
        self.assertEqual(second["delta_edges"], 2)
        self.assertEqual(second["dirty_nodes"], 1)
        self.assertEqual(second["total_nodes"], 2)
        self.assertEqual(graph.edges["a"], {"c", "d"})

    def test_apply_delta_rejects_bad_inputs_atomically(self) -> None:
        graph = mod.IncrementalSpatialSceneGraph()
        graph.apply_delta({"root": ["child"]})

        for bad in (
            [("root", ["x"])],
            {"root": "abc"},
            {"root": b"abc"},
            {"root": bytearray(b"abc")},
            {"root": {"x": 1}},
            {"root": [f"n{i}" for i in range(mod.MAX_NEIGHBORS_PER_NODE + 1)]},
            {"root": ["ok"], "bad\x00": ["x"]},
            {"root": ["ok\n"]},
        ):
            with self.assertRaises(ValueError, msg=f"expected ValueError for {bad!r}"):
                graph.apply_delta(bad)  # type: ignore[arg-type]

        # Original graph remains intact on failure.
        self.assertEqual(graph.edges, {"root": {"child"}})

    def test_neighbors_within_hops_cycle_safe_and_depth_capped(self) -> None:
        graph = mod.IncrementalSpatialSceneGraph()
        graph.apply_delta(
            {
                "n0": ["n1"],
                "n1": ["n0", "n2"],
                "n2": ["n3"],
                "n3": ["n4"],
                "n4": ["n5"],
                "n5": ["n0"],
            }
        )
        self.assertEqual(graph.neighbors_within_hops("n0", max_hops=1), ("n1",))
        self.assertEqual(graph.neighbors_within_hops("n0", max_hops=2), ("n1", "n2"))
        self.assertEqual(
            graph.neighbors_within_hops("n0", max_hops=4),
            ("n1", "n2", "n3", "n4"),
        )
        self.assertEqual(graph.neighbors_within_hops("missing", max_hops=2), ())

        for bad_hop in (0, 5, -1, True, 2.0):
            with self.assertRaises(ValueError):
                graph.neighbors_within_hops("n0", max_hops=bad_hop)  # type: ignore[arg-type]

    def test_select_retrieval_backend(self) -> None:
        self.assertEqual(mod.select_retrieval_backend(4739, False), "HYBRID_GPU_ASSISTED")
        self.assertEqual(mod.select_retrieval_backend(4740, False), "CPU_ZERO_VRAM")
        self.assertEqual(mod.select_retrieval_backend(100, True), "CPU_ZERO_VRAM")

        for bad_vram, bad_flag in (
            (-1, False),
            (True, False),
            (10**400, False),
            (100, 1),
            (100, "false"),
        ):
            with self.assertRaises(ValueError):
                mod.select_retrieval_backend(bad_vram, bad_flag)  # type: ignore[arg-type]

    def test_retrieve_hybrid_and_cpu_modes(self) -> None:
        assets = self._sample_assets()
        gpu_res = mod.retrieve_quest3_assets(
            query="emerald voxel shader",
            assets=assets,
            target_hz=90,
            vram_used_mib=3200,
            baker_holding_gpu=False,
        )
        self.assertEqual(gpu_res.mode, "HYBRID_GPU_ASSISTED")
        self.assertEqual(gpu_res.vram_mib_observed, 3200)
        self.assertEqual(gpu_res.quality_gate_color, mod.VOXEL_EMERALD_ACCENT)
        self.assertEqual(gpu_res.ranked_ids, ("emerald_hall", "voxel_collider"))

        cpu_res = mod.retrieve_quest3_assets(
            query="emerald voxel shader",
            assets=assets,
            target_hz=90,
            vram_used_mib=4800,
            baker_holding_gpu=False,
        )
        self.assertEqual(cpu_res.mode, "CPU_ZERO_VRAM")
        self.assertEqual(cpu_res.quality_gate_color, mod.VOXEL_EMERALD_PRIMARY)
        self.assertEqual(cpu_res.ranked_ids, ("emerald_hall", "voxel_collider"))

    def test_retrieve_empty_eligible_uses_primary_color(self) -> None:
        res = mod.retrieve_quest3_assets(
            query="emerald",
            assets=self._sample_assets(),
            target_hz=72,
            vram_used_mib=1024,
        )
        self.assertEqual(res.mode, "HYBRID_GPU_ASSISTED")
        self.assertEqual(res.ranked_ids, ())
        self.assertEqual(res.quality_gate_color, mod.VOXEL_EMERALD_PRIMARY)

    def test_retrieve_enforces_truncated_quest3_budget_ceiling(self) -> None:
        assets = (
            mod.SceneAsset("edge_90_ok", "shader", "emerald", 90, 11.11),
            mod.SceneAsset("edge_90_over", "shader", "emerald", 90, 11.111),
            mod.SceneAsset("edge_120_ok", "shader", "emerald", 120, 8.33),
            mod.SceneAsset("edge_120_over", "shader", "emerald", 120, 8.333),
        )
        res_90 = mod.retrieve_quest3_assets(query="emerald", assets=assets, target_hz=90, vram_used_mib=1000)
        self.assertEqual(res_90.ranked_ids, ("edge_90_ok",))
        res_120 = mod.retrieve_quest3_assets(query="emerald", assets=assets, target_hz=120, vram_used_mib=1000)
        self.assertEqual(res_120.ranked_ids, ("edge_120_ok",))

    def test_duplicate_asset_id_deduplicated_first_wins(self) -> None:
        dup_assets = (
            mod.SceneAsset(
                asset_id="dup_node",
                kind="scene_node",
                description="floor concrete wall",
                target_hz=90,
                frame_ms=5.0,
            ),
            mod.SceneAsset(
                asset_id="dup_node",
                kind="scene_node",
                description="emerald emerald emerald emerald",
                target_hz=90,
                frame_ms=5.0,
            ),
            mod.SceneAsset(
                asset_id="real_emerald",
                kind="shader",
                description="emerald voxel shader",
                target_hz=90,
                frame_ms=5.0,
            ),
        )
        res = mod.retrieve_quest3_assets(
            query="emerald",
            assets=dup_assets,
            target_hz=90,
            vram_used_mib=1000,
        )
        self.assertEqual(res.ranked_ids, ("real_emerald", "dup_node"))

    def test_retrieve_adversarial_validation(self) -> None:
        valid = self._sample_assets()[:1]
        with self.assertRaises(ValueError):
            mod.retrieve_quest3_assets(query="ok", assets=valid, target_hz=60, vram_used_mib=0)
        with self.assertRaises(ValueError):
            mod.retrieve_quest3_assets(query="ok", assets=valid, target_hz=True, vram_used_mib=0)
        with self.assertRaises(ValueError):
            mod.retrieve_quest3_assets(query="bad\x00", assets=valid, target_hz=90, vram_used_mib=0)

        for bad_assets in ("not_list", b"bytes", bytearray(b"x"), {"a": valid[0]}, ["wrong"]):
            with self.assertRaises(ValueError):
                mod.retrieve_quest3_assets(
                    query="ok",
                    assets=bad_assets,  # type: ignore[arg-type]
                    target_hz=90,
                    vram_used_mib=0,
                )

        bad_asset_cases = (
            mod.SceneAsset("bad_kind", "texture", "desc", 90, 5.0),
            mod.SceneAsset("nan_ms", "shader", "desc", 90, math.nan),
            mod.SceneAsset("inf_ms", "shader", "desc", 90, math.inf),
            mod.SceneAsset("huge_ms", "shader", "desc", 90, 10**400),  # type: ignore[arg-type]
            mod.SceneAsset("neg_ms", "shader", "desc", 90, -0.1),
            mod.SceneAsset("bool_ms", "shader", "desc", 90, True),  # type: ignore[arg-type]
            mod.SceneAsset("bool_hz", "shader", "desc", True, 5.0),  # type: ignore[arg-type]
            mod.SceneAsset("bad\n", "shader", "desc", 90, 5.0),
            mod.SceneAsset("bad_edges", "shader", "desc", 90, 5.0, edges="ab"),  # type: ignore[arg-type]
        )
        for bad_asset in bad_asset_cases:
            with self.assertRaises(ValueError, msg=f"expected rejection for {bad_asset!r}"):
                mod.retrieve_quest3_assets(
                    query="ok",
                    assets=(bad_asset,),
                    target_hz=90,
                    vram_used_mib=0,
                )


if __name__ == "__main__":
    unittest.main()
