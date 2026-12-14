import json
import tempfile
import unittest
from pathlib import Path

from trivy_advisory_gate import scan_report, affected, ADVISORIES


class TestGate(unittest.TestCase):
    def test_detects_actual_bff_versions(self):
        report = {"Results": [{"Target": "gradle.lockfile", "Type": "gradle", "Packages": [
            {"Name": "com.aayushatharva.brotli4j:brotli4j", "Version": "1.23.0"},
            {"Name": "com.fasterxml.jackson.core:jackson-databind", "Version": "2.21.7"},
            {"Name": "io.netty:netty-handler", "Version": "4.1.138.Final"},
            {"Name": "io.netty:netty-buffer", "Version": "4.1.138.Final"},
        ]}]}
        with tempfile.TemporaryDirectory() as td:
            path = Path(td) / "trivy.json"
            path.write_text(json.dumps(report), encoding="utf-8")
            findings, count = scan_report(path)
        self.assertEqual(count, 4)
        self.assertEqual(len(findings), 4)

    def test_patched_versions_do_not_match(self):
        self.assertFalse(affected("1.24.0", ADVISORIES[0]["affected"]))
        self.assertFalse(affected("2.21.8", ADVISORIES[1]["affected"]))
        self.assertFalse(affected("4.1.140.Final", ADVISORIES[2]["affected"]))
        self.assertFalse(affected("4.1.139.Final", ADVISORIES[3]["affected"]))

    def test_no_gradle_inventory_is_failure(self):
        with tempfile.TemporaryDirectory() as td:
            path = Path(td) / "trivy.json"
            path.write_text('{"Results":[]}', encoding="utf-8")
            with self.assertRaisesRegex(ValueError, "did not inspect"):
                scan_report(path)


if __name__ == "__main__":
    unittest.main()
