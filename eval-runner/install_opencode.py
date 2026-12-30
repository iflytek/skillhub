#!/usr/bin/env python3
"""Build-time installer for multi-arch OpenCode binary with SHA-1 verification."""
import hashlib
import io
import os
import platform
import tarfile
import urllib.request

PACKAGES = {
    "amd64": ("opencode-linux-x64", os.environ["OPENCODE_X64_SHA1"]),
    "arm64": ("opencode-linux-arm64", os.environ["OPENCODE_ARM64_SHA1"]),
}

MACHINE_TO_ARCH = {
    "x86_64": "amd64",
    "amd64": "amd64",
    "aarch64": "arm64",
    "arm64": "arm64",
}


def detect_target_arch() -> str:
    machine = platform.machine().strip().lower()
    if machine:
        return MACHINE_TO_ARCH.get(machine, machine)
    env_arch = (os.environ.get("TARGETARCH") or "").strip().lower()
    return MACHINE_TO_ARCH.get(env_arch, env_arch or "amd64")


def main() -> None:
    arch = detect_target_arch()
    version = os.environ["OPENCODE_VERSION"]
    dest = "/usr/local/bin/opencode"

    if arch in PACKAGES:
        pkg, expected_sha1 = PACKAGES[arch]
        url = f"https://registry.npmjs.org/{pkg}/-/{pkg}-{version}.tgz"
        with urllib.request.urlopen(url, timeout=180) as resp:
            data = resp.read()
        actual_sha1 = hashlib.sha1(data).hexdigest()
        if actual_sha1 != expected_sha1:
            raise RuntimeError(f"OpenCode tarball SHA1 mismatch: {actual_sha1} != {expected_sha1}")
        with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as tar:
            extracted = tar.extractfile("package/bin/opencode")
            if extracted is None:
                raise RuntimeError("package/bin/opencode missing in archive")
            with open(dest, "wb") as out:
                out.write(extracted.read())
        os.chmod(dest, 0o755)
    else:
        with open("/app/opencode_riscv64_shim.py", "rb") as shim_in:
            shim_bytes = shim_in.read().replace(b"\r\n", b"\n")
        with open(dest, "wb") as shim_out:
            shim_out.write(shim_bytes)
        os.chmod(dest, 0o755)


if __name__ == "__main__":
    main()
