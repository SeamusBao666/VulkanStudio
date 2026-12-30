"""Stage the pinned Linux toolchains for a single build, without installers."""
from contextlib import ExitStack, contextmanager
import os
from pathlib import Path
import shutil
import subprocess
import tarfile
import tempfile
import urllib.request

from prepare import verify


# Rust's 2026-10-15 stable channel manifest, xz_hash for each component.
DIST = "https://static.rust-lang.org/dist/2026-10-15/"
RUST = {
    "rustc-1.99.1-x86_64-unknown-linux-gnu": "2ff05ff9c08a90861e7f6e4065b40a8b87463b4576186fd613871c3e37f2091f",
    "cargo-1.99.1-x86_64-unknown-linux-gnu": "53f3521949404d595efb06a55c12c5658d4ed1c75566f33d3d514eaebe70bd8a",
    "rust-std-1.99.1-x86_64-unknown-linux-gnu": "109b074225bf5b9ea3820890876bfdf4ed161adbfaf94b2b4b5984c85ee5d958",
    "rust-std-1.99.1-aarch64-linux-android": "7463b06bb5f734c02d3bac967538b4de4da910fb90668398bc21b10b5620e35d",
    "rust-std-1.99.1-x86_64-linux-android": "48132cd1f40a8112345ead45e8483495ab48285f152100f3ae1b1190bed4d8d4",
}
NDK = "https://dl.google.com/android/repository/android-ndk-r27c-linux.zip"
NDK_SHA256 = "59c2f6dc96743b5daf5d1626684640b20a6bd2b1d85b13156b90333741bad5cc"


def archive(cache, url, digest, offline):
    path = cache / url.rsplit("/", 1)[1]
    if path.is_symlink():
        raise ValueError(f"Unexpected toolchain archive symlink: {path}")
    if path.exists():
        verify(path, digest)
    else:
        if offline:
            raise ValueError(f"Missing offline toolchain archive: {path}")
        print("Downloading", url, flush=True)
        with tempfile.TemporaryDirectory(dir=cache) as d:
            tmp = Path(d) / path.name
            with urllib.request.urlopen(url, timeout=120) as response, tmp.open("xb") as dst:
                shutil.copyfileobj(response, dst, 1024 * 1024)
            verify(tmp, digest)
            tmp.rename(path)
    return path


def rust_prefix(dest, cache, offline):
    # Only copy the component payloads, including the rustc copyright report.
    # No install.sh, rustup or profile changes.
    for name, digest in RUST.items():
        package = archive(cache, DIST + name + ".tar.xz", digest, offline)
        with tempfile.TemporaryDirectory(dir=dest.parent) as d:
            with tarfile.open(package, "r:xz") as src:
                src.extractall(d, filter=tarfile.data_filter)
            root = Path(d) / name
            component, = (root / "components").read_text().splitlines()
            tool, target = name.split("-1.99.1-")
            expected = "rust-std-" + target if tool == "rust-std" else tool
            if component != expected:
                raise ValueError(f"Unexpected Rust component in {package}")
            shutil.copytree(root / component, dest, dirs_exist_ok=True, symlinks=True,
                            ignore=shutil.ignore_patterns("manifest.in"))


@contextmanager
def toolchains(root, cache, offline, rust=None, ndk=None):
    # Cache authenticated archives only. A pre-existing executable directory
    # must be explicitly selected by the caller, never implicitly trusted.
    with ExitStack() as stack:
        for path, override in ((root / "rust", rust), (root / "android-ndk-r27c", ndk)):
            if override is None and os.path.lexists(path):
                raise ValueError(f"Existing tools at {path}. Use CODEX_RUST_HOME or ANDROID_NDK_HOME "
                                 "to select trusted local tools explicitly.")
        if rust is None:
            rust = root / "rust"
            rust.mkdir()
            stack.callback(shutil.rmtree, rust)
            rust_prefix(rust, cache, offline)
        if ndk is None:
            ndk = root / "android-ndk-r27c"
            package = archive(cache, NDK, NDK_SHA256, offline)
            with tempfile.TemporaryDirectory(dir=root) as d:
                subprocess.run(["unzip", "-q", package, "-d", d], check=True)
                (Path(d) / ndk.name).rename(ndk)
            stack.callback(shutil.rmtree, ndk)
        yield rust, ndk
