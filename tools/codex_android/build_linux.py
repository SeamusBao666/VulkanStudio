"""Build both reviewed JNI libraries from a clean Linux x86_64 workspace.

Requires Python 3.12+, unzip and the host build tools in CODEX-ISOLATED-BUILD.md.
The default downloads pinned public Linux Rust and NDK archives into the private
cache. To use existing tools set CODEX_RUST_HOME (prefix with bin/rustc, cargo,
both Android std targets and copyright reports) and/or ANDROID_NDK_HOME (r27c).

    python3 -B tools/codex_android/build_linux.py OUTPUT [--cache CACHE] [--offline]

CACHE stores public archives, Cargo downloads, runtime notices and local link
evidence. The caller must compare OUTPUT to its reviewed hashes before use.
This command never updates those hashes or accepts a prebuilt library.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import platform
import shutil
import subprocess
import sys
import tempfile
import tomllib

import isolate
import license_inputs
import linux_toolchain
import prepare
import prepare_review
import runtime_evidence


HERE = Path(__file__).resolve().parent
ROOT = Path("/tmp/vicofun-codex-0.180.0")
WORK = ROOT / "work"  # rustc file!() and C __FILE__ can embed absolute paths.
TARGETS = {"x86_64": "x86_64-linux-android", "arm64-v8a": "aarch64-linux-android"}
PRODUCTS = ("libcodex_app_server.so", "LICENSE", "NOTICE", "Cargo.lock",
            "dependencies.txt", "elf.txt", "notices.zip")


def private_directory(path):
    if path.resolve() != path:
        raise ValueError(f"Use a canonical directory without symlinks: {path}")
    path.mkdir(parents=True, exist_ok=True, mode=0o700)
    status = path.lstat()
    if path.resolve() != path or status.st_uid != os.getuid() or status.st_mode & 0o022:
        raise ValueError(f"Use a user-owned directory without symlinks or shared write access: {path}")


def environment(cache, offline):
    def explicit(name):
        return Path(os.environ[name]).resolve(strict=True) if os.environ.get(name) else None

    rust, ndk = explicit("CODEX_RUST_HOME"), explicit("ANDROID_NDK_HOME")
    # Don't pass tokens, signing variables, developer Git configuration, custom
    # Rust wrappers, or the user's Cargo configuration to dependency scripts.
    keep = {k: os.environ[k] for k in ("PATH", "JOBS", "LIBCLANG_PATH") if k in os.environ}
    keep.update(RUSTUP_TOOLCHAIN="1.99.1", RUSTUP_AUTO_INSTALL="0",
                RUSTUP_HOME=str(Path(os.environ.get("RUSTUP_HOME", Path.home() / ".rustup")).resolve()),
                HOME=str(WORK / "home"), TMPDIR=str(WORK / "tmp"), CARGO_HOME=str(WORK / "cargo"),
                CODEX_LICENSE_CACHE=str(cache / "licenses"), CODEX_RUNTIME_INPUTS=str(cache / "runtime"),
                GIT_CONFIG_NOSYSTEM="1", GIT_CONFIG_GLOBAL="/dev/null", GIT_TERMINAL_PROMPT="0",
                GIT_NO_REPLACE_OBJECTS="1", LC_ALL="C.UTF-8")
    os.environ.clear()
    os.environ.update(keep)
    if offline:
        os.environ["CARGO_NET_OFFLINE"] = "true"

        def no_download(event, args):
            if event == "urllib.Request":
                raise ValueError(f"Missing cached input in offline mode: {args[0]}")
        sys.addaudithook(no_download)
    return linux_toolchain.toolchains(ROOT, cache / "archives", offline, rust, ndk)


def toolchain(rust, ndk):
    if "Pkg.Revision = 27.2.12479018" not in (ndk / "source.properties").read_text().splitlines():
        raise ValueError("Expected Android NDK r27c")
    for name in ("cargo", "rustc"):
        if not shutil.which(name, path=str(rust / "bin")):
            raise ValueError(f"Missing executable {name} in {rust / 'bin'}")
    os.environ["PATH"] = str(rust / "bin") + os.pathsep + os.environ["PATH"]
    os.environ["ANDROID_NDK_HOME"] = str(ndk)

    def rustc(*args):
        return subprocess.check_output(["rustc", *args], text=True).strip()

    version = rustc("-vV").splitlines()
    if not {"commit-hash: " + runtime_evidence.RUST, "release: 1.99.1",
            "host: x86_64-unknown-linux-gnu"} <= set(version):
        raise ValueError("Use rustc 1.99.1 for x86_64-unknown-linux-gnu")
    cargo = subprocess.check_output(["cargo", "--version"], text=True).strip()
    if cargo != "cargo 1.99.1 (5f94df478 2026-08-27)":
        raise ValueError("Use the Cargo supplied with Rust 1.99.1")
    for target in TARGETS.values():
        if not any(Path(rustc("--print", "target-libdir", "--target", target)).glob("libstd-*.rlib")):
            raise ValueError("Install rust-std for " + target)
    sysroot = Path(rustc("--print", "sysroot"))
    # Validate the actual installed archives even when runtime evidence is cached.
    llvm = ndk / "toolchains/llvm/prebuilt/linux-x86_64"
    for name, digest in runtime_evidence.RUST_DOC.items():
        prepare.verify(sysroot / "share/doc/rust" / name, digest)
    for name, digest in runtime_evidence.BUILTINS.items():
        prepare.verify(llvm / "lib/clang/18/lib/linux" / name, digest)
    for arch, digest in runtime_evidence.UNWIND.items():
        prepare.verify(llvm / "lib/clang/18/lib/linux" / arch / "libunwind.a", digest)
    return sysroot, cargo


def resolve(cache):
    # Keep only download stores. Every invocation gets new unpacked sources,
    # Git checkouts, Cargo configuration and target artifacts.
    home = WORK / "cargo"
    for subdir in ("registry/cache", "registry/index", "git/db"):
        source = cache / "cargo" / subdir
        private_directory(source)
        target = home / subdir
        target.parent.mkdir(exist_ok=True)
        target.symlink_to(source, target_is_directory=True)
    root = WORK / "isolated" / ("codex-" + prepare.CODEX) / "codex-rs"
    prepare.verify(root / "Cargo.lock", prepare.RELEASE_LOCK)
    for target in TARGETS.values():
        subprocess.run(["cargo", "tree", "--locked", "--target", target, "-p", "codex-app-server",
                        "--edges", "normal,build"], cwd=root, stdout=subprocess.DEVNULL, check=True)
    os.environ["CARGO_NET_OFFLINE"] = "true"
    packages = tomllib.loads((root / "Cargo.lock").read_text())["package"]
    archives = {p["name"] + "-" + p["version"] + ".crate": p["checksum"]
                for p in packages if p.get("source", "").startswith("registry+")}
    for archive in (home / "registry/cache").glob("*/*.crate"):
        if archive.name in archives:
            prepare.verify(archive, archives[archive.name])
    revisions = {p["source"].split("#")[-1] for p in packages if p.get("source", "").startswith("git+")}
    for checkout in (home / "git/checkouts").glob("*/*"):
        git = ["git", "-C", checkout]
        if subprocess.check_output(git + ["rev-parse", "HEAD"], text=True).strip() not in revisions:
            raise ValueError(f"Unexpected Git checkout: {checkout}")
        subprocess.run(git + ["diff", "--exit-code", "--quiet", "HEAD", "--"], check=True)
    prepare_review.prepare(WORK)


def export(out, destination, cargo):
    manifest = {"upstream": prepare.CODEX, "rust": runtime_evidence.RUST, "cargo": cargo,
                "ndk": "27.2.12479018", "sha256": {}}
    destination.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=destination.parent, prefix=".codex-") as d:
        staging = Path(d) / "verified"
        for abi in TARGETS:
            (staging / abi).mkdir(parents=True)
            report = json.loads((out / abi / "link.json").read_text())
            if report["abi"] != abi or not report["review"]:
                raise ValueError(f"Missing link evidence for {abi}")
            for name in PRODUCTS:
                target = staging / abi / name
                shutil.copyfile(out / abi / name, target)
                with target.open("rb") as f:
                    digest = hashlib.file_digest(f, "sha256").hexdigest()
                if name in ("libcodex_app_server.so", "dependencies.txt") and report["sha256"][name] != digest:
                    raise ValueError(f"Link output changed: {target}")
                manifest["sha256"][abi + "/" + name] = digest
        (staging / "provenance.json").write_text(json.dumps(manifest, sort_keys=True, indent=2) + "\n")
        staging.rename(destination)


def build(args):
    import fcntl

    os.umask(0o077)
    cache = args.cache.absolute()
    destination = args.output.absolute()
    if destination.is_symlink() or destination.exists() and any(destination.iterdir()):
        raise ValueError("Choose a fresh output directory")
    for path in (cache, destination):
        if any(path.resolve().is_relative_to(temp) for temp in (WORK, ROOT / "rust", ROOT / "android-ndk-r27c")):
            raise ValueError("Do not place persistent files under temporary work or toolchain directories")
    private_directory(ROOT)
    lock = os.open(ROOT, os.O_DIRECTORY | os.O_RDONLY | os.O_NOFOLLOW)
    try:
        fcntl.flock(lock, fcntl.LOCK_EX | fcntl.LOCK_NB)
        if os.path.lexists(WORK):
            raise ValueError(f"Existing build at {WORK}. Check it and move it aside before retrying.")
        for parent in (ROOT, *ROOT.parents):
            if any((parent / ".cargo" / name).exists() for name in ("config", "config.toml")):
                raise ValueError(f"Unexpected inherited Cargo configuration in {parent}")
        private_directory(cache)
        for subdir in ("archives", "licenses", "runtime", "evidence"):
            private_directory(cache / subdir)
        with environment(cache, args.offline) as (rust, ndk):
            os.chdir(ROOT)
            sysroot, cargo = toolchain(rust, ndk)
            license_inputs.fetch(cache / "licenses", review=True)
            try:
                prepare.main(cache / "archives", WORK)
                (WORK / "home").mkdir()
                (WORK / "tmp").mkdir()
                isolate.isolate(WORK)
                runtime_evidence.seed(cache / "runtime", sysroot, ndk, cache / "archives/termux.zip")
                runtime_evidence.documents(cache / "runtime")
                resolve(cache)
                out = Path(tempfile.mkdtemp(dir=cache / "evidence", prefix="build-"))
                print("Keeping native link evidence under", out, flush=True)
                subprocess.run(["bash", HERE / "build.sh", WORK, out, "--review"], check=True)
                subprocess.run([sys.executable, "-B", HERE / "verify_notices.py", out, "--review"], check=True)
                export(out, destination, cargo)
            finally:
                if WORK.exists():
                    shutil.rmtree(WORK)
    finally:
        os.close(lock)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--cache", type=Path, default=ROOT)
    parser.add_argument("--offline", action="store_true")
    options = parser.parse_args()
    if sys.platform != "linux" or platform.machine() != "x86_64" or sys.version_info < (3, 12):
        parser.error("Run on Linux x86_64 with Python 3.12+")
    build(options)
