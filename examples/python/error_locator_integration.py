"""Replay the two Error Locator integration cases on local Spark endpoints."""

import argparse
import hashlib
import json
import re
from pathlib import Path
import subprocess
import sys
from tempfile import TemporaryDirectory
from urllib.parse import urlsplit
from urllib.request import urlopen


SOURCE_REVISION = "5a93ded38a6d1d1be7ee87761ca096131dd3a4b3"
SOURCE = f"https://huggingface.co/XHToken/Spark-X2.6-4B-GGUF/raw/{SOURCE_REVISION}/examples"
FIXTURES = {
    "error_locator_matched.py": "dd19b30ef3917983711696a95c8f8afc8877c17576079e3101501409d39c1596",
    "error_locator_regression.py": "3363926f85aefed308555188be4a0840f4098646e715fa6738101779edfeba09",
}
CASE_NAMES = ["source-only", "attached-chain-and-bearer"]


def download_fixtures(directory):
    for name, expected in FIXTURES.items():
        with urlopen(f"{SOURCE}/{name}", timeout=30) as response:
            contents = response.read()
        if hashlib.sha256(contents).hexdigest() != expected:
            raise ValueError(f"Fixture checksum mismatch for {name}")
        (directory / name).write_bytes(contents)


def load_cases(evidence):
    if not evidence.is_file():
        return []
    try:
        cases = json.loads(evidence.read_text(encoding="utf-8"))
    except (OSError, ValueError):
        return []
    if not isinstance(cases, list) or not all(
        isinstance(case, dict) and "case" in case and "checks" in case for case in cases
    ):
        return []
    return cases


def run_model(fixture_dir, output_dir, runtime, model):
    label, url, alias, checksum = model
    evidence = output_dir / f"{label}.json"
    completed = subprocess.run(
        [
            sys.executable, str(fixture_dir / "error_locator_matched.py"),
            "--url", url, "--model", alias, "--mode", "off",
            "--max-tokens", "256", "--output", str(evidence),
        ],
        check=False,
    )
    cases = load_cases(evidence)
    coverage = [case["case"] for case in cases] == CASE_NAMES
    if coverage and completed.returncode in (0, 1):
        status = "passed" if completed.returncode == 0 else "failed"
    else:
        status = "incomplete"
    return {
        "label": label, "alias": alias, "runtime": runtime, "weights_sha256": checksum.lower(),
        "result": status, "evidence": evidence.name if evidence.exists() else None,
        "cases": [{"case": case["case"], "checks": case["checks"]} for case in cases],
    }


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument(
        "--model", nargs=4, action="append", required=True,
        metavar=("LABEL", "LOCAL_URL", "SERVED_ALIAS", "WEIGHTS_SHA256"),
        help="repeat once for each loaded checkpoint",
    )
    parser.add_argument("--runtime", required=True, help="runtime build and device")
    parser.add_argument("--output-dir", type=Path, required=True, help="new directory for replay evidence")
    args = parser.parse_args()

    labels = set()
    for label, url, _, checksum in args.model:
        try:
            endpoint = urlsplit(url)
            local = (
                endpoint.scheme in ("http", "https")
                and endpoint.hostname in ("127.0.0.1", "::1", "localhost")
                and endpoint.username is None
                and endpoint.port is not None
                and endpoint.path in ("", "/")
                and not (endpoint.query or endpoint.fragment)
            )
        except ValueError:
            local = False
        if not local:
            parser.error("LOCAL_URL must be a loopback runtime URL with an explicit port")
        if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9_-]*", label) or label.casefold() in labels:
            parser.error("each model must have a distinct alphanumeric label (hyphens and underscores allowed)")
        if not re.fullmatch(r"[0-9a-fA-F]{64}", checksum):
            parser.error("WEIGHTS_SHA256 must be the SHA-256 of the loaded weights")
        labels.add(label.casefold())

    if args.output_dir.exists():
        parser.error(f"--output-dir must be a new directory: {args.output_dir}")

    with TemporaryDirectory() as temp:
        fixtures = Path(temp)
        download_fixtures(fixtures)
        args.output_dir.mkdir(parents=True)
        results = [run_model(fixtures, args.output_dir, args.runtime, model) for model in args.model]
    summary = {"fixture_revision": SOURCE_REVISION, "models": results}
    (args.output_dir / "summary.json").write_text(json.dumps(summary, indent=2) + "\n", encoding="utf-8")
    return int(any(row["result"] != "passed" for row in results))


if __name__ == "__main__":
    raise SystemExit(main())
