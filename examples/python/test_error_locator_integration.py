"""Offline regression tests for the Error Locator replay runner."""
import json
import sys
import tempfile
import unittest
from pathlib import Path
from types import SimpleNamespace
from unittest.mock import patch

import error_locator_integration as runner


class FakeResponse:
    def __init__(self, content):
        self.content = content

    def __enter__(self):
        return self

    def __exit__(self, *exc):
        return False

    def read(self):
        return self.content


def complete_cases():
    return [
        {"case": runner.CASE_NAMES[0], "checks": {"initiating_error": True}},
        {"case": runner.CASE_NAMES[1], "checks": {"frames": True}},
    ]


class RunModelTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="error locator ")
        self.addCleanup(directory.cleanup)
        root = Path(directory.name)
        self.fixtures = root / "fixtures"
        self.fixtures.mkdir()
        self.output = root / "output"
        self.output.mkdir()
        self.model = ("spark-4b", "http://127.0.0.1:8082", "spark-4b", "A" * 64)

    def run_with_evidence(self, content, returncode=0):
        commands = []

        def fake_run(cmd, check=False):
            self.assertFalse(check)
            commands.append(cmd)
            if content is not None:
                output = cmd[cmd.index("--output") + 1]
                Path(output).write_text(content, encoding="utf-8")
            return SimpleNamespace(returncode=returncode)

        with patch.object(runner.subprocess, "run", side_effect=fake_run):
            row = runner.run_model(self.fixtures, self.output, "llama.cpp CPU", self.model)
        return row, commands

    def test_complete_evidence_maps_exit_code_to_result(self):
        content = json.dumps(complete_cases())
        for returncode, expected in ((0, "passed"), (1, "failed")):
            with self.subTest(returncode=returncode):
                row, commands = self.run_with_evidence(content, returncode)
                self.assertEqual(row["result"], expected)
                self.assertEqual(row["evidence"], "spark-4b.json")
                self.assertEqual(row["weights_sha256"], "a" * 64)
                self.assertEqual([case["case"] for case in row["cases"]], runner.CASE_NAMES)
                cmd = commands[0]
                self.assertEqual(cmd[0], sys.executable)
                self.assertEqual(cmd[1], str(self.fixtures / "error_locator_matched.py"))
                self.assertIn("--mode", cmd)
                self.assertEqual(cmd[cmd.index("--mode") + 1], "off")

    def test_missing_coverage_or_unexpected_exit_code_is_incomplete(self):
        cases = complete_cases()
        for content, returncode in (
            (json.dumps(cases[:1]), 0),
            (json.dumps(list(reversed(cases))), 0),
            (json.dumps(cases), 2),
        ):
            with self.subTest(content=content, returncode=returncode):
                row, _ = self.run_with_evidence(content, returncode)
                self.assertEqual(row["result"], "incomplete")
                self.assertEqual(row["evidence"], "spark-4b.json")

    def test_missing_evidence_is_incomplete(self):
        row, _ = self.run_with_evidence(None, returncode=0)
        self.assertEqual(row["result"], "incomplete")
        self.assertIsNone(row["evidence"])
        self.assertEqual(row["cases"], [])

    def test_malformed_json_is_incomplete_without_raising(self):
        for content in ("{not json", "\xff", "{}"):
            with self.subTest(content=content):
                row, _ = self.run_with_evidence(content, returncode=0)
                self.assertEqual(row["result"], "incomplete")
                self.assertEqual(row["evidence"], "spark-4b.json")
                self.assertEqual(row["cases"], [])

    def test_invalid_case_shape_is_incomplete_without_raising(self):
        for cases in (
            [{"case": runner.CASE_NAMES[0]}],
            [{"case": runner.CASE_NAMES[1], "checks": {}}, "not an object"],
            [1, 2],
        ):
            with self.subTest(cases=cases):
                row, _ = self.run_with_evidence(json.dumps(cases), returncode=0)
                self.assertEqual(row["result"], "incomplete")
                self.assertEqual(row["cases"], [])


class DownloadAndMainTests(unittest.TestCase):
    def setUp(self):
        directory = tempfile.TemporaryDirectory(prefix="error locator ")
        self.addCleanup(directory.cleanup)
        self.root = Path(directory.name)
        self.model_args = [
            "--model", "spark-4b", "http://127.0.0.1:8082", "spark-4b", "b" * 64,
        ]

    def main(self, output_dir):
        argv = [
            "error_locator_integration.py", "--runtime", "llama.cpp CPU",
            "--output-dir", str(output_dir), *self.model_args,
        ]
        with patch.object(sys, "argv", argv):
            return runner.main()

    def test_download_fixtures_checks_checksum_before_writing(self):
        with tempfile.TemporaryDirectory() as temp:
            directory = Path(temp)
            with patch.object(runner, "urlopen", return_value=FakeResponse(b"tampered")):
                with self.assertRaises(ValueError):
                    runner.download_fixtures(directory)
            self.assertEqual(list(directory.iterdir()), [])

    def test_download_fixtures_accepts_matching_checksums(self):
        contents = {name: name.encode() for name in runner.FIXTURES}
        with patch.object(
            runner, "urlopen", side_effect=[FakeResponse(contents[name]) for name in runner.FIXTURES]
        ):
            with tempfile.TemporaryDirectory() as temp:
                directory = Path(temp)
                with patch.object(runner, "FIXTURES", {
                    name: runner.hashlib.sha256(content).hexdigest()
                    for name, content in contents.items()
                }):
                    runner.download_fixtures(directory)
                for name in runner.FIXTURES:
                    self.assertEqual((directory / name).read_bytes(), contents[name])

    def test_main_rejects_existing_output_dir_before_downloading(self):
        output = self.root / "existing"
        output.mkdir()
        with patch.object(runner, "download_fixtures") as download:
            with self.assertRaises(SystemExit) as raised:
                self.main(output)
        self.assertEqual(raised.exception.code, 2)
        download.assert_not_called()

    def test_main_writes_summary_and_reports_result(self):
        output = self.root / "new"
        rows = [{"label": "spark-4b", "result": "passed"}]
        with patch.object(runner, "download_fixtures") as download, \
                patch.object(runner, "run_model", side_effect=rows) as run:
            code = self.main(output)
        self.assertEqual(code, 0)
        download.assert_called_once()
        run.assert_called_once()
        summary = json.loads((output / "summary.json").read_text(encoding="utf-8"))
        self.assertEqual(summary["fixture_revision"], runner.SOURCE_REVISION)
        self.assertEqual(summary["models"], rows)

    def test_main_exits_nonzero_for_failed_or_incomplete_model(self):
        rows = [{"label": "spark-4b", "result": "failed"}]
        with patch.object(runner, "download_fixtures"), \
                patch.object(runner, "run_model", side_effect=rows):
            code = self.main(self.root / "failed")
        self.assertEqual(code, 1)
        rows = [{"label": "spark-4b", "result": "incomplete"}]
        with patch.object(runner, "download_fixtures"), \
                patch.object(runner, "run_model", side_effect=rows):
            code = self.main(self.root / "incomplete")
        self.assertEqual(code, 1)


if __name__ == "__main__":
    unittest.main()
