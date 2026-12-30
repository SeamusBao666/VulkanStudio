"""Build and verify the source-only Android distribution. Never mint new pins."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import subprocess
import sys
import tempfile


HERE = Path(__file__).resolve().parent
DEFAULT = HERE.parents[1] / "build/codex-android/out"
LOCK = HERE / "distribution-lock.json"
LIBRARY = "libcodex_app_server.so"
MATERIALS = ("LICENSE", "NOTICE", "Cargo.lock", "elf.txt", "dependencies.txt", "notices.zip")
ABIS = ("arm64-v8a", "x86_64")


def pins():
    lock = json.loads(LOCK.read_bytes())
    if lock["version"] != "rust-v0.180.0" or any(
            set(lock[k]) != set(ABIS) for k in ("materials", "libraries")):
        raise ValueError("Review changed Codex version or ABI set")
    for abi in ABIS:
        if set(lock["materials"][abi]) != set(MATERIALS):
            raise ValueError("Unexpected set of license materials")
        yield abi, LIBRARY, lock["libraries"][abi]
        for name in MATERIALS:
            yield abi, name, lock["materials"][abi][name]


def check_digest(stream, expected, label):
    actual = hashlib.file_digest(stream, "sha256").hexdigest()
    if actual != expected:
        raise ValueError(f"Unrecognized {label}: {actual}. Check inputs and the build environment. "
                         "Do not update distribution-lock.json to accept an unreviewed binary.")


def check_path(directory):
    for path in (directory, *(directory / abi for abi in ABIS)):
        if path.is_symlink() or path.is_junction():
            raise ValueError("Use a local Codex directory without links: " + str(path))


def verify(directory):
    check_path(directory)
    for abi, name, expected in pins():
        path = directory / abi / name
        if not path.is_file() or path.is_symlink():
            raise ValueError("Missing or unsafe Codex file: " + str(path))
        with path.open("rb") as stream:
            check_digest(stream, expected, path)


def verify_apk(archive, *, phone=False):
    entries = archive.namelist()
    actual = [n for n in entries if n.endswith("/" + LIBRARY) or n.startswith("assets/codex-licenses/")]
    allowed = {}
    for abi, name, digest in pins():
        # Keep the complete set of documentation in either APK.
        if phone and name == LIBRARY and abi != "arm64-v8a":
            continue
        prefix = "lib" if name == LIBRARY else "assets/codex-licenses"
        allowed[f"{prefix}/{abi}/{name}"] = digest
    if sorted(actual) != sorted(allowed):
        raise ValueError("Unexpected, duplicate or missing Codex APK entries")
    for name, expected in allowed.items():
        with archive.open(name) as stream:
            check_digest(stream, expected, name)


def build(destination, offline):
    script = HERE / "build_linux.py"
    if sys.platform == "win32":
        distro = os.environ.get("VICOFUN_WSL_DISTRO", "Ubuntu-24.04")
        wsl = ["wsl.exe", "--distribution", distro, "--exec"]

        def convert(path):
            return subprocess.check_output([*wsl, "wslpath", "-a", "-u", str(path)],
                                           encoding="utf8").strip()
        cmd = [*wsl, "python3", "-B", convert(script), convert(destination)]
    elif sys.platform == "linux" and platform.machine() == "x86_64":
        cmd = [sys.executable, "-B", script, destination]
    else:
        raise SystemExit("Full builds require Linux x86_64 or Windows with WSL2. "
                         "See docs/BUILD-THREE-DRIVERS.md for the verified cache and -PstudioLite.")
    if offline:
        cmd.append("--offline")
    print("Building Codex for both Android ABIs. See docs/BUILD-THREE-DRIVERS.md.", flush=True)
    subprocess.run(cmd, check=True)


def ensure(out, offline, verify_only):
    check_path(out)
    if out.exists() or verify_only:
        verify(out)
        print("Verified both pinned Codex libraries and 12 accompanying files:", out)
        return
    out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=out.parent, prefix="source-") as root:
        candidate = Path(root) / "candidate"
        build(candidate, offline)
        verify(candidate)
        candidate.rename(out)
    print("Verified and cached the complete Android Codex build:", out)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--output", type=Path, default=DEFAULT)
    parser.add_argument("--verify-only", action="store_true")
    parser.add_argument("--offline", action="store_true")
    options = parser.parse_args()
    ensure(options.output.absolute(), options.offline, options.verify_only)
