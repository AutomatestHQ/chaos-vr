# SPDX-License-Identifier: MIT
"""ROG thermal/VRAM guard hook wrapper (rog-spawn-guard.py / gpu-watch / rog-fan-control)."""
from __future__ import annotations

import json
import subprocess
from pathlib import Path


def check_rog_guards(allow_cpu_test: bool = False) -> tuple[bool, dict]:
    if allow_cpu_test:
        return True, {"status": "CPU_TEST_BYPASS"}
    guard = Path.home() / ".local/bin/rog-spawn-guard.py"
    if not guard.is_file():
        return False, {"status": "MISSING_GUARD", "path": str(guard)}
    try:
        proc = subprocess.run(
            ["python3", str(guard), "--json"],
            capture_output=True,
            text=True,
            timeout=10,
            check=False,
        )
        data = json.loads(proc.stdout) if proc.stdout.strip() else {}
    except (OSError, subprocess.SubprocessError, json.JSONDecodeError) as exc:
        return False, {"status": "GUARD_ERROR", "error": str(exc)}
    status = data.get("status", "UNKNOWN")
    return status in ("OK", "THROTTLE"), data
