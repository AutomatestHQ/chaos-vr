# SPDX-License-Identifier: MIT
"""Real FFmpeg decode -> CUDA Depth-Anything-V2-Small -> EMA DIBR Full-SBS -> hevc_nvenc pipeline."""
from __future__ import annotations

import hashlib
import math
import subprocess
from pathlib import Path
from typing import Protocol

from .cvr3d_format import DEFAULT_MODEL_ID, MAX_PARALLAX_DEG

DEFAULT_EYE_WIDTH = 1920
DEFAULT_EYE_HEIGHT = 1080
DEFAULT_SBS_WIDTH = DEFAULT_EYE_WIDTH * 2
DEFAULT_SBS_HEIGHT = DEFAULT_EYE_HEIGHT
HF_MODEL_REPO = "depth-anything/Depth-Anything-V2-Small-hf"


def compute_max_disparity_px(width_px: int, parallax_deg: float, hfov_deg: float = 90.0) -> float:
    """Converts kid-safe angular parallax [0.0, 1.5 deg] into maximum eye-shift pixels."""
    if not (0.0 <= parallax_deg <= MAX_PARALLAX_DEG):
        raise ValueError(f"parallax_deg {parallax_deg} outside safe range [0.0, {MAX_PARALLAX_DEG}]")
    if width_px <= 0 or hfov_deg <= 0.0:
        raise ValueError("width_px and hfov_deg must be positive")
    half_fov_tan = math.tan(math.radians(hfov_deg * 0.5))
    shift_frac = math.tan(math.radians(parallax_deg)) / (2.0 * half_fov_tan)
    return float(width_px * shift_frac)


class TemporalDepthSmoother:
    """Exponential moving average smoother over normalized [0, 1] depth frames with hard-cut reset."""

    def __init__(self, alpha: float = 0.25, cut_threshold: float = 0.18) -> None:
        if not (0.0 < alpha <= 1.0):
            raise ValueError("alpha must be in (0.0, 1.0]")
        if not (0.0 < cut_threshold <= 1.0):
            raise ValueError("cut_threshold must be in (0.0, 1.0]")
        self.alpha = alpha
        self.cut_threshold = cut_threshold
        self._prev: list[float] | None = None
        self.cut_resets = 0

    def reset(self) -> None:
        self._prev = None

    def smooth(self, depth_flat: list[float]) -> list[float]:
        """Returns smoothed depth values in [0, 1], resetting immediately on hard scene cuts."""
        clamped = [0.0 if v < 0.0 else (1.0 if v > 1.0 else float(v)) for v in depth_flat]
        if self._prev is None or len(self._prev) != len(clamped):
            self._prev = clamped
            return list(clamped)
        mean_abs_diff = sum(abs(a - b) for a, b in zip(clamped, self._prev)) / max(1, len(clamped))
        if mean_abs_diff >= self.cut_threshold:
            self.cut_resets += 1
            self._prev = clamped
            return list(clamped)
        a = self.alpha
        out = [a * cur + (1.0 - a) * old for cur, old in zip(clamped, self._prev)]
        self._prev = out
        return list(out)


def warp_dibr_full_sbs_rgb(
    rgb_bytes: bytes,
    depth_norm: list[float],
    width: int,
    height: int,
    parallax_deg: float = 1.0,
    hfov_deg: float = 90.0,
) -> bytes:
    """Synthesizes Full-SBS (2*width x height) RGB24 frame via symmetric <=1.5 deg DIBR warp."""
    expected = width * height * 3
    if len(rgb_bytes) != expected:
        raise ValueError(f"expected {expected} rgb24 bytes, got {len(rgb_bytes)}")
    if len(depth_norm) != width * height:
        raise ValueError(f"expected {width * height} depth samples, got {len(depth_norm)}")
    max_shift = compute_max_disparity_px(width, parallax_deg, hfov_deg=hfov_deg)
    half_shift = max_shift * 0.5

    # Fast NumPy vectorized path when installed on workstation GPU host
    try:
        import numpy as np  # type: ignore[import-not-found]

        frame = np.frombuffer(rgb_bytes, dtype=np.uint8).reshape((height, width, 3))
        depth = np.asarray(depth_norm, dtype=np.float32).reshape((height, width))
        xs = np.arange(width, dtype=np.float32)[None, :]
        disp = (depth - 0.5) * (2.0 * half_shift)
        left_x = np.clip(np.rint(xs - disp).astype(np.int32), 0, width - 1)
        right_x = np.clip(np.rint(xs + disp).astype(np.int32), 0, width - 1)
        rows = np.arange(height, dtype=np.int32)[:, None]
        left_eye = frame[rows, left_x]
        right_eye = frame[rows, right_x]
        sbs = np.concatenate([left_eye, right_eye], axis=1)
        return sbs.tobytes()
    except ImportError:
        pass

    # Pure-Python deterministic fallback for lightweight CI host tests
    out = bytearray(width * 2 * height * 3)
    sbs_stride = width * 2 * 3
    for y in range(height):
        row_in = y * width * 3
        row_d = y * width
        row_out = y * sbs_stride
        for x in range(width):
            disp = (depth_norm[row_d + x] - 0.5) * (2.0 * half_shift)
            lx = int(round(x - disp))
            rx = int(round(x + disp))
            if lx < 0:
                lx = 0
            elif lx >= width:
                lx = width - 1
            if rx < 0:
                rx = 0
            elif rx >= width:
                rx = width - 1
            l_src = row_in + lx * 3
            r_src = row_in + rx * 3
            l_dst = row_out + x * 3
            r_dst = row_out + (width + x) * 3
            out[l_dst:l_dst + 3] = rgb_bytes[l_src:l_src + 3]
            out[r_dst:r_dst + 3] = rgb_bytes[r_src:r_src + 3]
    return bytes(out)


def build_decode_cmd(
    input_path: Path,
    width: int = DEFAULT_EYE_WIDTH,
    height: int = DEFAULT_EYE_HEIGHT,
) -> list[str]:
    return [
        "ffmpeg", "-hide_banner", "-loglevel", "error",
        "-i", str(input_path),
        "-vf", f"scale={width}:{height}:flags=lanczos",
        "-f", "rawvideo",
        "-pix_fmt", "rgb24",
        "pipe:1",
    ]


def build_hevc_nvenc_cmd(
    sbs_out_path: Path,
    fps: float = 30.0,
    width: int = DEFAULT_SBS_WIDTH,
    height: int = DEFAULT_SBS_HEIGHT,
) -> list[str]:
    return [
        "ffmpeg", "-hide_banner", "-loglevel", "error", "-y",
        "-f", "rawvideo",
        "-pix_fmt", "rgb24",
        "-s", f"{width}x{height}",
        "-r", f"{fps:.3f}",
        "-i", "pipe:0",
        "-c:v", "hevc_nvenc",
        "-preset", "p4",
        "-cq", "20",
        "-pix_fmt", "yuv420p",
        "-movflags", "+faststart",
        str(sbs_out_path),
    ]


class DepthEstimator(Protocol):
    backend_name: str

    def predict_normalized_depth(self, rgb_bytes: bytes, width: int, height: int) -> list[float]:
        ...


class _TorchDepthBackend:
    backend_name = f"torch-cuda:{DEFAULT_MODEL_ID}"

    def __init__(self) -> None:
        import torch  # type: ignore[import-not-found]
        from transformers import AutoImageProcessor, AutoModelForDepthEstimation  # type: ignore[import-not-found]

        if not torch.cuda.is_available():
            raise RuntimeError("CUDA is required for PyTorch Depth-Anything-V2-Small baking")
        self._torch = torch
        self._device = "cuda"
        self._processor = AutoImageProcessor.from_pretrained(HF_MODEL_REPO)
        self._model = AutoModelForDepthEstimation.from_pretrained(HF_MODEL_REPO).to(self._device).eval()

    def predict_normalized_depth(self, rgb_bytes: bytes, width: int, height: int) -> list[float]:
        import numpy as np  # type: ignore[import-not-found]
        from PIL import Image  # type: ignore[import-not-found]

        img = Image.frombytes("RGB", (width, height), rgb_bytes)
        inputs = self._processor(images=img, return_tensors="pt").to(self._device)
        with self._torch.no_grad():
            pred = self._model(**inputs).predicted_depth
        resized = self._torch.nn.functional.interpolate(
            pred.unsqueeze(1), size=(height, width), mode="bicubic", align_corners=False
        ).squeeze().cpu().numpy().astype(np.float32)
        lo = float(resized.min())
        hi = float(resized.max())
        norm = (resized - lo) / max(hi - lo, 1e-6)
        return norm.reshape(-1).tolist()


class _OnnxDepthBackend:
    backend_name = f"onnx-cuda:{DEFAULT_MODEL_ID}"

    def __init__(self, model_path: Path) -> None:
        import onnxruntime as ort  # type: ignore[import-not-found]

        if not model_path.is_file():
            raise FileNotFoundError(f"missing ONNX depth model: {model_path}")
        providers = ["CUDAExecutionProvider", "CPUExecutionProvider"]
        self._session = ort.InferenceSession(str(model_path), providers=providers)
        if "CUDAExecutionProvider" not in self._session.get_providers():
            raise RuntimeError("onnxruntime CUDAExecutionProvider is unavailable on this host")
        self._input_name = self._session.get_inputs()[0].name

    def predict_normalized_depth(self, rgb_bytes: bytes, width: int, height: int) -> list[float]:
        import numpy as np  # type: ignore[import-not-found]
        from PIL import Image  # type: ignore[import-not-found]

        img = Image.frombytes("RGB", (width, height), rgb_bytes).resize((518, 518))
        arr = np.asarray(img, dtype=np.float32) / 255.0
        mean = np.array([0.485, 0.456, 0.406], dtype=np.float32)
        std = np.array([0.229, 0.224, 0.225], dtype=np.float32)
        chw = ((arr - mean) / std).transpose(2, 0, 1)[None, ...]
        raw = self._session.run(None, {self._input_name: chw})[0].squeeze()
        depth_img = Image.fromarray(raw.astype(np.float32), mode="F").resize((width, height))
        out = np.asarray(depth_img, dtype=np.float32)
        lo = float(out.min())
        hi = float(out.max())
        norm = (out - lo) / max(hi - lo, 1e-6)
        return norm.reshape(-1).tolist()


def load_depth_backend(backend: str = "auto", onnx_model_path: Path | None = None) -> DepthEstimator:
    """Loads Apache-2.0 Depth-Anything-V2-Small CUDA backend (PyTorch or ONNX Runtime)."""
    errors: list[str] = []
    if backend in ("auto", "torch"):
        try:
            return _TorchDepthBackend()
        except Exception as exc:  # noqa: BLE001
            errors.append(f"torch: {exc}")
            if backend == "torch":
                raise RuntimeError(
                    "PyTorch CUDA Depth-Anything-V2-Small backend unavailable. "
                    "Install torch+transformers with CUDA or pass --allow-cpu-test for CI."
                ) from exc
    if backend in ("auto", "onnx"):
        if onnx_model_path is None:
            errors.append("onnx: pass --onnx-model <path-to-depth-anything-v2-small.onnx>")
        else:
            try:
                return _OnnxDepthBackend(onnx_model_path)
            except Exception as exc:  # noqa: BLE001
                errors.append(f"onnx: {exc}")
                if backend == "onnx":
                    raise RuntimeError(
                        "ONNX Runtime CUDA Depth-Anything-V2-Small backend unavailable."
                    ) from exc
    raise RuntimeError(
        "No GPU Depth-Anything-V2-Small backend available (" + "; ".join(errors) + "). "
        "Install torch+transformers (CUDA) or onnxruntime-gpu + --onnx-model, "
        "or pass --allow-cpu-test solely for deterministic CI tests."
    )


def bake_video_gpu(
    input_path: Path,
    sbs_out_path: Path,
    parallax_deg: float = 1.0,
    backend: str = "auto",
    onnx_model_path: Path | None = None,
    fps: float = 30.0,
    eye_width: int = DEFAULT_EYE_WIDTH,
    eye_height: int = DEFAULT_EYE_HEIGHT,
) -> bytes:
    """Streams input video through FFmpeg -> CUDA Depth-Anything-V2-Small -> EMA DIBR -> hevc_nvenc SBS."""
    if not input_path.is_file():
        raise FileNotFoundError(f"missing input video: {input_path}")
    compute_max_disparity_px(eye_width, parallax_deg)
    estimator = load_depth_backend(backend=backend, onnx_model_path=onnx_model_path)
    smoother = TemporalDepthSmoother()
    frame_bytes = eye_width * eye_height * 3
    sbs_out_path.parent.mkdir(parents=True, exist_ok=True)

    decode_proc = subprocess.Popen(
        build_decode_cmd(input_path, width=eye_width, height=eye_height),
        stdout=subprocess.PIPE,
    )
    encode_proc = subprocess.Popen(
        build_hevc_nvenc_cmd(
            sbs_out_path,
            fps=fps,
            width=eye_width * 2,
            height=eye_height,
        ),
        stdin=subprocess.PIPE,
    )
    digest = hashlib.sha256()
    frames = 0
    try:
        assert decode_proc.stdout is not None and encode_proc.stdin is not None
        while True:
            raw = decode_proc.stdout.read(frame_bytes)
            if len(raw) < frame_bytes:
                break
            depth = estimator.predict_normalized_depth(raw, eye_width, eye_height)
            smooth_depth = smoother.smooth(depth)
            sbs_rgb = warp_dibr_full_sbs_rgb(raw, smooth_depth, eye_width, eye_height, parallax_deg=parallax_deg)
            encode_proc.stdin.write(sbs_rgb)
            # Hash quantized frame depth stream for compact .cvr3d verification descriptor.
            quantized = bytes(int(round(v * 255.0)) for v in smooth_depth[::64])
            digest.update(quantized)
            frames += 1
        encode_proc.stdin.close()
        dec_rc = decode_proc.wait()
        enc_rc = encode_proc.wait()
        if dec_rc != 0 or enc_rc != 0:
            raise RuntimeError(f"FFmpeg pipeline failed (decode={dec_rc}, encode={enc_rc})")
    finally:
        if decode_proc.poll() is None:
            decode_proc.kill()
        if encode_proc.poll() is None:
            encode_proc.kill()

    meta = f"CVR3D-RGBD-V1:model={DEFAULT_MODEL_ID}:frames={frames}:cuts={smoother.cut_resets}:sha="
    return meta.encode("ascii") + digest.digest()
