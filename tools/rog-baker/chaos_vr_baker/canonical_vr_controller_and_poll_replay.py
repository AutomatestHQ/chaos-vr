# SPDX-License-Identifier: MIT
"""6-Profile spatial controller remapper, DS2 0x73 packer, Back chord & poll-frame replay (CSK-CVR-S1)."""
from __future__ import annotations

import math
import struct
from dataclasses import dataclass
from typing import Iterable, Mapping

CONTROLLER_PROFILES = (
    "PLAYSTATION",
    "XBOX",
    "SWITCH_POSITIONAL",
    "SWITCH_LABELS",
    "VR_GAZE_TOUCH",
    "KEYBOARD",
)
VALID_INVERT_Y = frozenset({"none", "left", "right", "both"})
MAX_REPLAY_ENTRIES = 1_000_000

# DualShock 2 active-low 16-bit button bit positions
DS2_BUTTON_BITS = {
    "SELECT": 0,
    "L3": 1,
    "R3": 2,
    "START": 3,
    "UP": 4,
    "RIGHT": 5,
    "DOWN": 6,
    "LEFT": 7,
    "L2": 8,
    "R2": 9,
    "L1": 10,
    "R1": 11,
    "TRIANGLE": 12,
    "CIRCLE": 13,
    "CROSS": 14,
    "SQUARE": 15,
}


def _is_strict_int(value: object) -> bool:
    return isinstance(value, int) and not isinstance(value, bool)


def _require_finite_real(name: str, value: object) -> float:
    if not isinstance(value, (int, float)) or isinstance(value, bool) or not math.isfinite(float(value)):
        raise ValueError(f"{name} must be a finite real number")
    return float(value)


def apply_radial_deadzone(x: float, y: float, dz: float = 0.15) -> tuple[float, float]:
    """Rescale analog stick vector with radial deadzone dz in [0.0, 1.0)."""
    fx = _require_finite_real("x", x)
    fy = _require_finite_real("y", y)
    fdz = _require_finite_real("dz", dz)
    if fdz < 0.0 or fdz >= 1.0:
        raise ValueError(f"deadzone dz must be in [0.0, 1.0), got {dz}")
    mag = math.hypot(fx, fy)
    if mag <= fdz or mag == 0.0:
        return (0.0, 0.0)
    scale = (min(mag, 1.0) - fdz) / (1.0 - fdz) / mag
    return (fx * scale, fy * scale)


@dataclass(frozen=True)
class RemapOptions:
    profile: str = "PLAYSTATION"
    deadzone: float = 0.15
    stick_swap: bool = False
    invert_y: str = "none"
    trigger_threshold: float = 0.50


def remap_stick_pair(
    lx: float,
    ly: float,
    rx: float,
    ry: float,
    opts: RemapOptions,
) -> tuple[float, float, float, float]:
    """Apply radial deadzone, stick swap, and per-stick invert_y."""
    if not isinstance(opts, RemapOptions):
        raise TypeError("opts must be a RemapOptions instance")
    if opts.profile not in CONTROLLER_PROFILES:
        raise ValueError(f"unsupported profile: {opts.profile}")
    if opts.invert_y not in VALID_INVERT_Y:
        raise ValueError(f"invalid invert_y: {opts.invert_y}")
    if not isinstance(opts.stick_swap, bool):
        raise ValueError("stick_swap must be bool")
    tt = _require_finite_real("trigger_threshold", opts.trigger_threshold)
    if not (0.0 <= tt <= 1.0):
        raise ValueError(f"trigger_threshold must be in [0.0, 1.0], got {opts.trigger_threshold}")

    dlx, dly = apply_radial_deadzone(lx, ly, opts.deadzone)
    drx, dry = apply_radial_deadzone(rx, ry, opts.deadzone)

    if opts.stick_swap:
        dlx, dly, drx, dry = drx, dry, dlx, dly

    if opts.invert_y in ("left", "both"):
        dly = -dly
    if opts.invert_y in ("right", "both"):
        dry = -dry

    return (dlx, dly, drx, dry)


def analog_to_pressure_byte(value: float) -> int:
    """Bridge normalized [0.0, 1.0] DualSense analog value to DS2 0x00..0xFF pressure byte."""
    fval = _require_finite_real("value", value)
    clamped = max(0.0, min(1.0, fval))
    return int(round(clamped * 0xFF))


def _axis_to_byte(axis: float) -> int:
    faxis = _require_finite_real("axis", axis)
    clamped = max(-1.0, min(1.0, faxis))
    return int(round((clamped + 1.0) * 127.5))


def pack_ds2_0x73_report(
    port: int,
    pressed_buttons: Iterable[str],
    lx: float,
    ly: float,
    rx: float,
    ry: float,
    *,
    analog_triggers: Mapping[str, float] | None = None,
    trigger_threshold: float = 0.50,
) -> bytes:
    """Pack a DualShock 2 0x73 analog active-low 16-bit report isolated by port (0 or 1)."""
    if not _is_strict_int(port) or port not in (0, 1):
        raise ValueError(f"DS2 port must be 0 or 1, got {port!r}")
    if isinstance(pressed_buttons, (str, bytes, bytearray)):
        raise ValueError("pressed_buttons must be an iterable of button names, not a raw string")
    thresh = _require_finite_real("trigger_threshold", trigger_threshold)
    if not (0.0 <= thresh <= 1.0):
        raise ValueError(f"trigger_threshold must be in [0.0, 1.0], got {trigger_threshold}")

    active: set[str] = set()
    for btn in pressed_buttons:
        if not isinstance(btn, str) or btn not in DS2_BUTTON_BITS:
            raise ValueError(f"unknown DS2 button: {btn!r}")
        active.add(btn)

    triggers: Mapping[str, float] = {} if analog_triggers is None else analog_triggers
    if not isinstance(triggers, Mapping):
        raise ValueError("analog_triggers must be a mapping")
    for name in ("L2", "R2"):
        if name in triggers:
            tval = _require_finite_real(name, triggers[name])
            if tval >= thresh:
                active.add(name)

    mask = 0xFFFF
    for btn in active:
        mask &= ~(1 << DS2_BUTTON_BITS[btn])

    b_lo = mask & 0xFF
    b_hi = (mask >> 8) & 0xFF
    # Header: port byte, mode 0x73, 0x5A sync, 2 button bytes (active-low), 4 stick bytes, L2/R2 pressures
    l2_p = analog_to_pressure_byte(triggers["L2"] if "L2" in triggers else (1.0 if "L2" in active else 0.0))
    r2_p = analog_to_pressure_byte(triggers["R2"] if "R2" in triggers else (1.0 if "R2" in active else 0.0))
    return bytes([
        port,
        0x73,
        0x5A,
        b_lo,
        b_hi,
        _axis_to_byte(rx),
        _axis_to_byte(ry),
        _axis_to_byte(lx),
        _axis_to_byte(ly),
        l2_p,
        r2_p,
    ])


class ChaosVrBackNavigationEngine:
    """Wave-CVX back/escape chord interceptor with 180 ms dedup & 2,200 ms exit toast."""

    DEDUP_WINDOW_MS = 180
    EXIT_TOAST_WINDOW_MS = 2200

    def __init__(self) -> None:
        self._last_event_ms: int | None = None
        self._last_toast_ms: int | None = None

    def handle_back_chord(self, now_ms: int, at_root: bool) -> str:
        """Return 'IGNORE_DEDUP', 'POP_ROUTE', 'SHOW_EXIT_TOAST', or 'EXIT_APP'."""
        if not _is_strict_int(now_ms) or now_ms < 0:
            raise ValueError(f"now_ms must be a non-negative integer, got {now_ms!r}")
        if not isinstance(at_root, bool):
            raise ValueError("at_root must be bool")
        if self._last_event_ms is not None and now_ms < self._last_event_ms:
            raise ValueError(f"now_ms moved backwards: {now_ms} < {self._last_event_ms}")

        if self._last_event_ms is not None and (now_ms - self._last_event_ms) < self.DEDUP_WINDOW_MS:
            return "IGNORE_DEDUP"
        self._last_event_ms = now_ms

        if not at_root:
            self._last_toast_ms = None
            return "POP_ROUTE"

        if self._last_toast_ms is not None and (now_ms - self._last_toast_ms) <= self.EXIT_TOAST_WINDOW_MS:
            return "EXIT_APP"

        self._last_toast_ms = now_ms
        return "SHOW_EXIT_TOAST"


@dataclass(frozen=True)
class PollReplayEntry:
    poll_frame: int
    port: int
    buttons_mask: int
    lx: int
    ly: int
    rx: int
    ry: int


class PadPollReplayCodec:
    """PS2X_INPUT_SCRIPT monotonic uint32 poll-frame record/replay binary codec."""

    MAGIC = b"PS2X_INPUT_SCRIPT\x00"
    ENTRY_STRUCT = struct.Struct("<IBHBBBB")

    @classmethod
    def encode(cls, entries: list[PollReplayEntry]) -> bytes:
        if len(entries) > MAX_REPLAY_ENTRIES:
            raise ValueError(f"entry count {len(entries)} exceeds cap {MAX_REPLAY_ENTRIES}")
        prev_frame = -1
        buf = bytearray(cls.MAGIC)
        buf.extend(struct.pack("<I", len(entries)))
        for entry in entries:
            if not isinstance(entry, PollReplayEntry):
                raise ValueError("entries must contain PollReplayEntry instances")
            for field_name, val, lo, hi in (
                ("poll_frame", entry.poll_frame, 0, 0xFFFFFFFF),
                ("port", entry.port, 0, 1),
                ("buttons_mask", entry.buttons_mask, 0, 0xFFFF),
                ("lx", entry.lx, 0, 0xFF),
                ("ly", entry.ly, 0, 0xFF),
                ("rx", entry.rx, 0, 0xFF),
                ("ry", entry.ry, 0, 0xFF),
            ):
                if not _is_strict_int(val) or not (lo <= val <= hi):
                    raise ValueError(f"{field_name} out of range [{lo}, {hi}]: {val!r}")
            if entry.poll_frame <= prev_frame:
                raise ValueError(
                    f"poll_frame must be strictly monotonic: {entry.poll_frame} <= {prev_frame}"
                )
            prev_frame = entry.poll_frame
            buf.extend(cls.ENTRY_STRUCT.pack(
                entry.poll_frame,
                entry.port,
                entry.buttons_mask,
                entry.lx,
                entry.ly,
                entry.rx,
                entry.ry,
            ))
        return bytes(buf)

    @classmethod
    def decode(cls, blob: bytes) -> list[PollReplayEntry]:
        if not isinstance(blob, (bytes, bytearray, memoryview)):
            raise ValueError("blob must be bytes-like")
        raw = bytes(blob)
        if not raw.startswith(cls.MAGIC):
            raise ValueError("invalid PS2X_INPUT_SCRIPT magic")
        offset = len(cls.MAGIC)
        if len(raw) < offset + 4:
            raise ValueError("truncated entry count")
        (count,) = struct.unpack_from("<I", raw, offset)
        offset += 4
        if count > MAX_REPLAY_ENTRIES:
            raise ValueError(f"decoded entry count {count} exceeds cap {MAX_REPLAY_ENTRIES}")
        expected_len = offset + count * cls.ENTRY_STRUCT.size
        if len(raw) < expected_len:
            raise ValueError("truncated poll replay entry")
        if len(raw) > expected_len:
            raise ValueError("unexpected trailing bytes in poll replay payload")

        entries: list[PollReplayEntry] = []
        prev_frame = -1
        for _ in range(count):
            pf, port, mask, lx, ly, rx, ry = cls.ENTRY_STRUCT.unpack_from(raw, offset)
            offset += cls.ENTRY_STRUCT.size
            if port not in (0, 1):
                raise ValueError(f"decoded port out of range (0..1): {port}")
            if pf <= prev_frame:
                raise ValueError("decoded poll_frame is not strictly monotonic")
            prev_frame = pf
            entries.append(PollReplayEntry(pf, port, mask, lx, ly, rx, ry))
        return entries
