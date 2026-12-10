#!/usr/bin/env python3
"""Tests for scripts/check-release-env-parity.py."""

from __future__ import annotations

import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

REPO_ROOT = Path(__file__).resolve().parents[2]
SCRIPT = REPO_ROOT / "scripts" / "check-release-env-parity.py"


class ReleaseEnvParityTest(unittest.TestCase):
    def run_check(self, compose: str, template: str) -> subprocess.CompletedProcess[str]:
        with tempfile.TemporaryDirectory() as tmp:
            compose_path = Path(tmp) / "compose.release.yml"
            template_path = Path(tmp) / ".env.release.example"
            compose_path.write_text(compose, encoding="utf-8")
            template_path.write_text(template, encoding="utf-8")
            return subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT),
                    "--compose",
                    str(compose_path),
                    "--template",
                    str(template_path),
                ],
                capture_output=True,
                text=True,
                check=False,
            )

    def test_repository_manifests_are_in_sync(self) -> None:
        result = subprocess.run(
            [sys.executable, str(SCRIPT)],
            cwd=REPO_ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_reports_every_undocumented_reference(self) -> None:
        result = self.run_check(
            "services:\n  server:\n    environment:\n"
            "      A: ${KNOWN:-x}\n      B: ${MISSING_ONE:-x}\n"
            "      C: ${MISSING_TWO}\n",
            "KNOWN=1\n",
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("MISSING_ONE", result.stderr)
        self.assertIn("MISSING_TWO", result.stderr)
        self.assertNotIn("KNOWN", result.stderr.replace("KNOWN:-", ""))

    def test_nested_default_documents_both_names(self) -> None:
        result = self.run_check(
            "services:\n  server:\n    environment:\n"
            "      A: ${OUTER:-${INNER:-false}}\n",
            "OUTER=false\n",
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("INNER", result.stderr)
        self.assertNotIn("OUTER", result.stderr)

    def test_commented_assignment_counts_as_documentation(self) -> None:
        result = self.run_check(
            "services:\n  server:\n    environment:\n      A: ${SECRET_OPTION:-}\n",
            "# SECRET_OPTION=\n",
        )
        self.assertEqual(result.returncode, 0, result.stderr)

    def test_bare_name_without_assignment_does_not_count(self) -> None:
        result = self.run_check(
            "services:\n  server:\n    environment:\n      A: ${NAME_ONLY:-}\n",
            "# NAME_ONLY is described here but never assigned\n",
        )
        self.assertEqual(result.returncode, 1)
        self.assertIn("NAME_ONLY", result.stderr)

    def test_missing_files_fail_closed(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            result = subprocess.run(
                [
                    sys.executable,
                    str(SCRIPT),
                    "--compose",
                    str(Path(tmp) / "absent.yml"),
                    "--template",
                    str(Path(tmp) / "absent.env"),
                ],
                capture_output=True,
                text=True,
                check=False,
            )
        self.assertEqual(result.returncode, 2)
        self.assertIn("file not found", result.stderr)


if __name__ == "__main__":
    unittest.main()