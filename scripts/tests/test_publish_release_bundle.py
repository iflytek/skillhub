#!/usr/bin/env python3
"""Tests for release bundle publication dry-run validation."""

from __future__ import annotations

import json
import subprocess
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
RENDER = ROOT / "scripts" / "render-release-bundle.sh"
PUBLISH = ROOT / "scripts" / "publish-release-bundle.py"


class ReleaseBundlePublishTest(unittest.TestCase):
    def render_bundle(self) -> Path:
        directory = Path(self._tmp.name) / "bundle"
        subprocess.run(["sh", str(RENDER), "v9.9.9", str(directory)], check=True,
                       stdout=subprocess.DEVNULL)
        return directory

    def setUp(self) -> None:
        self._tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self._tmp.cleanup)

    def test_dry_run_accepts_matching_manifest(self) -> None:
        bundle = self.render_bundle()
        result = subprocess.run(
            ["python3", str(PUBLISH), "--dry-run", str(bundle), "v9.9.9"],
            capture_output=True, text=True, check=True,
        )
        self.assertIn("validated compose.release.yml sha256:", result.stdout)
        self.assertIn("validated .env.release.example sha256:", result.stdout)
        self.assertIn("validated runtime.sh sha256:", result.stdout)

    def test_dry_run_rejects_tampered_bundle(self) -> None:
        bundle = self.render_bundle()
        target = bundle / "compose.release.yml"
        target.write_text(target.read_text(encoding="utf-8") + "\n# tampered\n", encoding="utf-8")
        result = subprocess.run(
            ["python3", str(PUBLISH), "--dry-run", str(bundle), "v9.9.9"],
            capture_output=True, text=True,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("bundle digest mismatch for compose.release.yml", result.stderr)

    def test_dry_run_rejects_wrong_tag(self) -> None:
        bundle = self.render_bundle()
        result = subprocess.run(
            ["python3", str(PUBLISH), "--dry-run", str(bundle), "v9.9.8"],
            capture_output=True, text=True,
        )
        self.assertNotEqual(result.returncode, 0)
        self.assertIn("does not match", result.stderr)


if __name__ == "__main__":
    unittest.main()
