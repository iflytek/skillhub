#!/usr/bin/env python3
"""Assert that compose.release.yml only references variables the release template documents.

The Aliyun one-click deployment downloads compose.release.yml and .env.release.example
from object storage. Nothing in the repository used to compare them, so the two files
drifted by several releases and operators could not inject documented settings. Keep
that comparison in CI so the next drift fails before publishing.
"""

from __future__ import annotations

import argparse
import re
import sys
from pathlib import Path

# Matches every ${NAME reference, including the inner reference of a nested
# default such as ${OUTER:-${INNER:-false}}.
REFERENCE = re.compile(r"\$\{([A-Za-z_][A-Za-z0-9_]*)")
# A variable is documented when the template assigns it, active or commented out.
DOCUMENTED = re.compile(r"^\s*#?\s*([A-Za-z_][A-Za-z0-9_]*)=", re.MULTILINE)


def referenced(text: str) -> set[str]:
    return set(REFERENCE.findall(text))


def documented(text: str) -> set[str]:
    return set(DOCUMENTED.findall(text))


def check(compose: Path, template: Path) -> list[str]:
    references = referenced(compose.read_text(encoding="utf-8"))
    definitions = documented(template.read_text(encoding="utf-8"))
    return sorted(references - definitions)


def main(argv: list[str] | None = None) -> int:
    repo_root = Path(__file__).resolve().parents[1]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--compose", type=Path, default=repo_root / "compose.release.yml")
    parser.add_argument("--template", type=Path, default=repo_root / ".env.release.example")
    args = parser.parse_args(argv)

    for path in (args.compose, args.template):
        if not path.is_file():
            print(f"ERROR: file not found: {path}", file=sys.stderr)
            return 2
    missing = check(args.compose, args.template)
    if missing:
        print(
            "ERROR: compose.release.yml references variables missing from "
            ".env.release.example:",
            file=sys.stderr,
        )
        for name in missing:
            print(f"  {name}", file=sys.stderr)
        print(
            "Document each variable (a commented assignment counts) so operators can "
            "set it through .env.release.",
            file=sys.stderr,
        )
        return 1
    references = referenced(args.compose.read_text(encoding="utf-8"))
    print(f"release env parity ok: {len(references)} referenced variables documented")
    return 0


if __name__ == "__main__":
    sys.exit(main())