#!/usr/bin/env python3
"""Publish one rendered release bundle to OSS and verify the read-back digests.

The Aliyun one-click deployment downloads compose.release.yml, .env.release.example
and runtime.sh from the object store. Publish the three files rendered for a single
release tag, then read each object back and compare its SHA-256 with the manifest.
"""

from __future__ import annotations

import argparse
import hashlib
import json
import os
import sys
from pathlib import Path

FILES = ("compose.release.yml", ".env.release.example", "runtime.sh")


def sha256_bytes(data: bytes) -> str:
    return "sha256:" + hashlib.sha256(data).hexdigest()


def load_bundle(bundle: Path, tag: str) -> dict[str, str]:
    manifest_path = bundle / "release-bundle.json"
    if not manifest_path.is_file():
        raise ValueError(f"release-bundle.json not found in {bundle}")
    manifest = json.loads(manifest_path.read_text(encoding="utf-8"))
    if manifest.get("tag") != tag:
        raise ValueError(f"bundle tag {manifest.get('tag')!r} does not match {tag!r}")
    expected = manifest.get("files", {})
    digests: dict[str, str] = {}
    for name in FILES:
        path = bundle / name
        if not path.is_file():
            raise ValueError(f"missing bundle file: {path}")
        actual = sha256_bytes(path.read_bytes())
        if expected.get(name) != actual:
            raise ValueError(f"bundle digest mismatch for {name}: expected {expected.get(name)}, got {actual}")
        digests[name] = actual
    return digests


def publish(bundle: Path, tag: str, endpoint: str, bucket_name: str,
            access_key_id: str, access_key_secret: str) -> None:
    try:
        import oss2  # type: ignore[import-not-found]
    except ImportError as exc:
        raise RuntimeError("oss2 is required for OSS publication (pip install oss2)") from exc

    bucket = oss2.Bucket(oss2.Auth(access_key_id, access_key_secret), endpoint, bucket_name)
    digests = load_bundle(bundle, tag)
    for name in FILES:
        payload = (bundle / name).read_bytes()
        digest = digests[name]
        keys = (f"{tag}/{name}", name)
        for key in keys:
            bucket.put_object(key, payload)
            remote = bucket.get_object(key).read()
            remote_digest = sha256_bytes(remote)
            if remote_digest != digest:
                raise RuntimeError(f"read-back digest mismatch for oss://{bucket_name}/{key}: "
                                   f"expected {digest}, got {remote_digest}")
            print(f"verified oss://{bucket_name}/{key} {remote_digest}")


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("bundle", type=Path)
    parser.add_argument("tag")
    parser.add_argument("--dry-run", action="store_true", help="validate the local bundle without uploading")
    args = parser.parse_args(argv)
    try:
        if args.dry_run:
            digests = load_bundle(args.bundle, args.tag)
            for name, digest in digests.items():
                print(f"validated {name} {digest}")
            return 0
        required = {
            "OSS_ENDPOINT": os.environ.get("OSS_ENDPOINT", ""),
            "OSS_BUCKET": os.environ.get("OSS_BUCKET", ""),
            "OSS_ACCESS_KEY_ID": os.environ.get("OSS_ACCESS_KEY_ID", ""),
            "OSS_ACCESS_KEY_SECRET": os.environ.get("OSS_ACCESS_KEY_SECRET", ""),
        }
        missing = [name for name, value in required.items() if not value]
        if missing:
            raise RuntimeError("missing OSS settings: " + ", ".join(missing))
        publish(args.bundle, args.tag, required["OSS_ENDPOINT"], required["OSS_BUCKET"],
                required["OSS_ACCESS_KEY_ID"], required["OSS_ACCESS_KEY_SECRET"])
        print(f"published release bundle {args.tag}")
        return 0
    except Exception as exc:
        print(f"ERROR: {exc}", file=sys.stderr)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
