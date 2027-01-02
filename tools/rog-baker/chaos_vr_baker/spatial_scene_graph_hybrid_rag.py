# SPDX-License-Identifier: MIT
"""Incremental spatial scene graph and VRAM-aware hybrid RAG retriever (RGA-CVR-E1)."""

from __future__ import annotations

from collections import deque
from collections.abc import Iterable, Mapping, Sequence
from dataclasses import dataclass
import math
import re

try:
    from ._cvr4_hardening import (
        QUEST3_REFRESH_BUDGET_MS,
        ROG_MAX_VRAM_MIB,
        VOXEL_EMERALD_BRIGHT,
        VOXEL_EMERALD_PRIMARY as _VOXEL_EMERALD_PRIMARY,
        require_bool,
        require_bounded_int,
        require_clean_str,
        require_finite_real,
        require_string_iterable,
    )
except ImportError:
    from _cvr4_hardening import (  # type: ignore[no-redef]
        QUEST3_REFRESH_BUDGET_MS,
        ROG_MAX_VRAM_MIB,
        VOXEL_EMERALD_BRIGHT,
        VOXEL_EMERALD_PRIMARY as _VOXEL_EMERALD_PRIMARY,
        require_bool,
        require_bounded_int,
        require_clean_str,
        require_finite_real,
        require_string_iterable,
    )

RRF_K = 60
QUEST3_REFRESH_HZ = frozenset({72, 90, 120})
ROG_VRAM_CAP_MIB = ROG_MAX_VRAM_MIB
VOXEL_EMERALD_PRIMARY = _VOXEL_EMERALD_PRIMARY
VOXEL_EMERALD_ACCENT = VOXEL_EMERALD_BRIGHT
VALID_ASSET_KINDS = frozenset({"scene_node", "shader", "collider"})
MAX_NEIGHBORS_PER_NODE = 256
MAX_MULTIHOP_DEPTH = 4

_TOKEN_RE = re.compile(r"[a-z0-9_]+")
_BM25_K1 = 1.5
_BM25_B = 0.75


@dataclass(frozen=True)
class SceneAsset:
    """Validated Quest 3 scene asset candidate for hybrid retrieval."""

    asset_id: str
    kind: str
    description: str
    target_hz: int
    frame_ms: float
    edges: tuple[str, ...] = ()


@dataclass(frozen=True)
class SpatialRetrievalResult:
    """Ranked spatial asset retrieval response with VRAM routing metadata."""

    mode: str
    vram_mib_observed: int
    ranked_ids: tuple[str, ...]
    quality_gate_color: str


class IncrementalSpatialSceneGraph:
    """Adjacency graph supporting O(delta_E) dirty updates and cycle-safe BFS."""

    def __init__(self) -> None:
        self.edges: dict[str, set[str]] = {}

    def apply_delta(self, dirty_updates: Mapping[str, Sequence[str]]) -> dict[str, object]:
        """Apply dirty neighbor replacements in O(delta_E) using symmetric difference."""
        if not isinstance(dirty_updates, Mapping):
            raise ValueError("dirty_updates must be a Mapping")

        staged: list[tuple[str, set[str]]] = []
        for raw_node_id, raw_neighbors in dirty_updates.items():
            node_id = require_clean_str(raw_node_id, "node_id")
            neighbors = require_string_iterable(
                raw_neighbors,
                f"neighbors[{node_id}]",
                max_items=MAX_NEIGHBORS_PER_NODE,
            )
            validated_set = {
                require_clean_str(neighbor, f"neighbor[{node_id}]")
                for neighbor in neighbors
            }
            staged.append((node_id, validated_set))

        updated_edges = 0
        for node_id, new_set in staged:
            old = self.edges.get(node_id, set())
            updated_edges += len(old ^ new_set)
            self.edges[node_id] = new_set

        return {
            "complexity": "O(delta_E)",
            "dirty_nodes": len(dirty_updates),
            "delta_edges": updated_edges,
            "total_nodes": len(self.edges),
        }

    def neighbors_within_hops(self, start_node: str, max_hops: int = 4) -> tuple[str, ...]:
        """Return sorted reachable node IDs within [1, MAX_MULTIHOP_DEPTH] hops."""
        start = require_clean_str(start_node, "start_node")
        hops = require_bounded_int(max_hops, "max_hops", lo=1, hi=MAX_MULTIHOP_DEPTH)
        if start not in self.edges:
            return ()

        visited: set[str] = {start}
        queue: deque[tuple[str, int]] = deque([(start, 0)])
        while queue:
            current, depth = queue.popleft()
            if depth >= hops:
                continue
            for neighbor in self.edges.get(current, ()):
                if neighbor not in visited:
                    visited.add(neighbor)
                    queue.append((neighbor, depth + 1))

        visited.discard(start)
        return tuple(sorted(visited))


def select_retrieval_backend(vram_used_mib: int, baker_holding_gpu: bool) -> str:
    """Route retrieval to CPU zero-VRAM fallback when baker holds GPU or VRAM >= cap."""
    vram = require_bounded_int(vram_used_mib, "vram_used_mib", lo=0)
    holding = require_bool(baker_holding_gpu, "baker_holding_gpu")
    if holding or vram >= ROG_VRAM_CAP_MIB:
        return "CPU_ZERO_VRAM"
    return "HYBRID_GPU_ASSISTED"


def _tokenize(text: str) -> list[str]:
    return _TOKEN_RE.findall(text.lower())


def _bm25_scores(query_tokens: list[str], docs: dict[str, list[str]]) -> dict[str, float]:
    n_docs = len(docs)
    if n_docs == 0 or not query_tokens:
        return {doc_id: 0.0 for doc_id in docs}

    avg_dl = sum(len(toks) for toks in docs.values()) / float(n_docs)
    unique_query = set(query_tokens)
    doc_freq: dict[str, int] = {term: 0 for term in unique_query}
    term_freqs: dict[str, dict[str, int]] = {}

    for doc_id, tokens in docs.items():
        tf: dict[str, int] = {}
        for tok in tokens:
            tf[tok] = tf.get(tok, 0) + 1
        term_freqs[doc_id] = tf
        for term in unique_query:
            if term in tf:
                doc_freq[term] += 1

    scores: dict[str, float] = {}
    for doc_id, tokens in docs.items():
        dl = float(len(tokens))
        tf = term_freqs[doc_id]
        denom_norm = _BM25_K1 * (1.0 - _BM25_B + _BM25_B * (dl / avg_dl if avg_dl > 0.0 else 0.0))
        score = 0.0
        for term in query_tokens:
            freq = tf.get(term, 0)
            if freq == 0:
                continue
            df = doc_freq[term]
            idf = math.log(1.0 + (n_docs - df + 0.5) / (df + 0.5))
            score += idf * ((freq * (_BM25_K1 + 1.0)) / (freq + denom_norm))
        scores[doc_id] = score
    return scores


def _rank_map(scores: dict[str, float]) -> dict[str, int]:
    ordered = sorted(scores.keys(), key=lambda aid: (-scores[aid], aid))
    return {aid: rank for rank, aid in enumerate(ordered, start=1)}


def retrieve_quest3_assets(
    *,
    query: str,
    assets: Sequence[SceneAsset],
    target_hz: int,
    vram_used_mib: int,
    baker_holding_gpu: bool = False,
) -> SpatialRetrievalResult:
    """Retrieve and rank Quest 3 budget-compliant scene assets with RRF fusion."""
    hz = require_bounded_int(target_hz, "target_hz")
    if hz not in QUEST3_REFRESH_HZ:
        raise ValueError(f"UNSUPPORTED_QUEST3_HZ:{hz}")
    clean_query = require_clean_str(query, "query", allow_empty=True)
    mode = select_retrieval_backend(vram_used_mib, baker_holding_gpu)

    if isinstance(assets, (str, bytes, bytearray, Mapping)) or not isinstance(assets, Iterable):
        raise ValueError("assets must be a non-mapping iterable of SceneAsset")

    budget_ms = QUEST3_REFRESH_BUDGET_MS[hz]
    seen_ids: set[str] = set()
    eligible: list[tuple[str, str, str]] = []

    for idx, asset in enumerate(assets):
        if not isinstance(asset, SceneAsset):
            raise ValueError(f"assets[{idx}] must be a SceneAsset")
        asset_id = require_clean_str(asset.asset_id, f"assets[{idx}].asset_id")
        kind = require_clean_str(asset.kind, f"assets[{idx}].kind")
        if kind not in VALID_ASSET_KINDS:
            raise ValueError(f"INVALID_ASSET_KIND:{kind}")
        description = require_clean_str(
            asset.description,
            f"assets[{idx}].description",
            allow_empty=True,
        )
        asset_hz = require_bounded_int(asset.target_hz, f"assets[{idx}].target_hz")
        frame_ms = require_finite_real(asset.frame_ms, f"assets[{idx}].frame_ms", lo=0.0)
        edges = require_string_iterable(
            asset.edges,
            f"assets[{idx}].edges",
            max_items=MAX_NEIGHBORS_PER_NODE,
        )
        for edge in edges:
            require_clean_str(edge, f"assets[{idx}].edge")

        # First occurrence wins to prevent duplicate-passage RRF score inflation.
        if asset_id in seen_ids:
            continue
        seen_ids.add(asset_id)

        if asset_hz == hz and frame_ms <= budget_ms:
            eligible.append((asset_id, kind, description))

    if not eligible:
        return SpatialRetrievalResult(
            mode=mode,
            vram_mib_observed=vram_used_mib,
            ranked_ids=(),
            quality_gate_color=VOXEL_EMERALD_PRIMARY,
        )

    query_tokens = _tokenize(clean_query)
    query_set = set(query_tokens)
    docs = {
        asset_id: _tokenize(f"{asset_id} {kind} {description}")
        for asset_id, kind, description in eligible
    }

    bm25 = _bm25_scores(query_tokens, docs)
    bm25_ranks = _rank_map(bm25)

    if mode == "CPU_ZERO_VRAM":
        rrf_scores = {aid: 1.0 / (RRF_K + bm25_ranks[aid]) for aid in docs}
        gate_color = VOXEL_EMERALD_PRIMARY
    else:
        overlap_scores = {
            aid: (len(query_set & set(tokens)) / float(len(query_set)) if query_set else 0.0)
            for aid, tokens in docs.items()
        }
        overlap_ranks = _rank_map(overlap_scores)
        rrf_scores = {
            aid: (1.0 / (RRF_K + bm25_ranks[aid])) + (1.0 / (RRF_K + overlap_ranks[aid]))
            for aid in docs
        }
        gate_color = VOXEL_EMERALD_ACCENT

    ranked_ids = tuple(sorted(rrf_scores.keys(), key=lambda aid: (-rrf_scores[aid], aid)))
    return SpatialRetrievalResult(
        mode=mode,
        vram_mib_observed=vram_used_mib,
        ranked_ids=ranked_ids,
        quality_gate_color=gate_color,
    )
