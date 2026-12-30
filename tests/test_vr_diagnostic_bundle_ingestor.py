# SPDX-License-Identifier: MIT
"""Unit tests for chaos_vr_baker.vr_diagnostic_bundle_ingestor."""

from __future__ import annotations

import json
import sys
import unittest
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "tools" / "rog-baker"))
from chaos_vr_baker.vr_diagnostic_bundle_ingestor import MAX_BUNDLE_BYTES, summarize_vr_diagnostic_jsonl


class VrDiagnosticBundleIngestorTest(unittest.TestCase):
    def test_summarizes_fingerprints_and_reclaimed_codecs_cleanly(self) -> None:
        sample = "\n".join([
            json.dumps({"sev": "ERROR", "sub": "CODEC", "code": "ERROR_RECLAIMED", "fp": "aa11bb22cc33dd44", "msg": "[REDACTED_PATH]"}),
            json.dumps({"sev": "INFO", "sub": "NAV", "code": "BACK_POP", "fp": "1122334455667788", "msg": "popped cinema"}),
        ])
        res = summarize_vr_diagnostic_jsonl(sample)
        self.assertEqual(res.total_records, 2)
        self.assertEqual(res.fatal_or_error_records, 1)
        self.assertEqual(res.codec_reclaimed_events, 1)
        self.assertTrue(res.passed_zero_pii_check)

    def test_detects_pii_leaks_and_rejects_oversize_or_non_dict(self) -> None:
        for leaky in (
            json.dumps({"sev": "ERROR", "msg": "pin=deadbeef&token=secret"}),
            json.dumps({"sev": "ERROR", "msg": "url?password=hunter2"}),
            json.dumps({"sev": "ERROR", "msg": "Authorization: CustomTok123"}),
            json.dumps({"sev": "ERROR", "msg": "user@example.org failed"}),
            json.dumps({"sev": "ERROR", "msg": "host 192.168.1.9:8765"}),
            json.dumps({"sev": "ERROR", "msg": "ipv6 ::ffff:192.0.2.1"}),
            json.dumps({"sev": "ERROR", "msg": "ipv6 2001:db8::1:2:3"}),
            json.dumps({"sev": "ERROR", "msg": "/data/user/0/org.automatest.chaosvr/x"}),
        ):
            res = summarize_vr_diagnostic_jsonl(leaky)
            self.assertFalse(res.passed_zero_pii_check, f"Expected PII flag for {leaky}")

        with self.assertRaises(ValueError):
            summarize_vr_diagnostic_jsonl("a" * (MAX_BUNDLE_BYTES + 1))

        with self.assertRaises(ValueError):
            summarize_vr_diagnostic_jsonl("[1, 2, 3]")


if __name__ == "__main__":
    unittest.main()
