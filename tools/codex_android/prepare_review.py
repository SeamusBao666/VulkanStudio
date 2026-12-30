"""Prepare a separate, offline Android review tree. Leave registry sources intact."""
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tarfile

from prepare import CODEX, replace, verify
from runtime_evidence import mark_lock, mark_modified, verify_marked


STAR = "starlark-0.14.2"
CRATE = "9062e866918dc4c9701c98ac99f7f4fa9e4b3b4edce306e147393bc75458c4fc"
LOCK = "9e4f624f88f09af2e7dd943b58cb96cf050b613251f4ee631afc65c0a87a708c"
MESSAGE = "VicoFun Android: omit the unused Starlark debug adapter and its DAP dependency."
EXCLUDED = {"Inflector", "schemafy", "schemafy_core", "schemafy_lib", "debugserver-types"}


JNI = "jni-macros-0.22.4"
JNI_CRATE = "a00109accc170f0bdb141fed3e393c565b6f5e072365c3bd58f5b062591560a3"
JNI_CHANGE = "Modified by VicoFun: emit JNI type checks in Rust path order for reproducible builds."


def ordered_bindings(work, dest):
    # This host proc-macro enumerates a randomized HashMap. Preserve all
    # assertions, sorting their expansion only. No runtime JNI API changes.
    archive, = (work / "cargo/registry/cache").glob("*/" + JNI + ".crate")
    verify(archive, JNI_CRATE)
    with tarfile.open(archive, "r:gz") as crate:
        crate.extractall(dest, filter="data")
    source = dest / JNI / "src/types.rs"
    verify(source, "855ef4321e7bfd57c4b1c872bacd5004b171f416af6eeab341b74d300e774175")
    text = replace(source.read_text(), "        self.rust_to_java.iter()\n",
                   "        let mut entries: Vec<_> = self.rust_to_java.iter().collect();\n"
                   "        entries.sort_by(|a, b| a.0.path().cmp(b.0.path()));\n"
                   "        entries.into_iter()\n")
    text = replace(text, "        self.rust_types.iter()\n",
                   "        let mut entries: Vec<_> = self.rust_types.iter().collect();\n"
                   "        entries.sort_by(|a, b| a.path().cmp(b.path()));\n"
                   "        entries.into_iter()\n")
    source.write_text("// " + JNI_CHANGE + "\n" + text)
    # Cargo path overrides require an unchanged dependency graph. The
    # original registry checksum remains in Cargo.lock and in our notices.
    config = work / "cargo/config.toml"
    config.write_text(f'paths = ["{dest / JNI}"]\n' + config.read_text())


def restore_origin(packages):
    """Treat the patched Starlark path as third-party for the notice audit."""
    if any(p["name"] in EXCLUDED for p in packages):
        raise ValueError("DAP dependency found in review lock")
    package, = (p for p in packages if p["name"] == "starlark")
    if package["version"] != "0.14.2" or "source" in package:
        raise ValueError("Review changed Starlark source")
    package.update(source="registry+https://github.com/rust-lang/crates.io-index", checksum=CRATE)


def change(path, before, after, prefix="#"):
    path.write_text(prefix + " " + MESSAGE + "\n" + replace(path.read_text(), before, after))


def check(root):
    verify(root / "Cargo.lock", LOCK)
    verify(root.parents[1] / JNI / "src/types.rs",
           "9c56ec519de2b3dd94a76aad3cafc1a94670e7ff7024597580ed31a7cf20af58")
    verify_marked(root)
    verify(root / "Cargo.toml", "77edbd4d0b99c860245cdd755fc946696bd5de5894d553dc46bd5d89b823e588")
    starlark = root.parents[1] / STAR
    verify(starlark / "Cargo.toml", "7a0580349ada32d2bd1bfd401fcfcd08b4358130c6a59c5d9c79f8b224c40c31")
    verify(starlark / "src/debug.rs", "124fe17ced0085a2020b5261496499e56b43469a9f7a05aa164df5ba14b7ee01")


def prepare(work):
    dest = work / "review/isolated"
    archive, = (work / "cargo/registry/cache").glob("*/" + STAR + ".crate")
    verify(archive, CRATE)
    shutil.copytree(work / "isolated", dest)
    root = dest / f"codex-{CODEX}/codex-rs"
    mark_modified(root)
    # Cargo preserves a leading custom comment while regenerating its own
    # header. Add the modification notice once, after resolving the patch.
    shutil.copyfile(work / f"isolated/codex-{CODEX}/codex-rs/Cargo.lock", root / "Cargo.lock")
    verify(root / "Cargo.toml", "6bcb973b2585803921e71dfc6440a547709d2c247bcd737e2d852af3399c8bbb")
    with tarfile.open(archive, "r:gz") as crate:
        crate.extractall(dest, filter="data")
    change(dest / STAR / "Cargo.toml", '[dependencies.debugserver-types]\nversion = "0.5.0"\n\n', "")
    change(dest / STAR / "src/debug.rs",
           "mod adapter;\n\nmod evaluate;\nmod inspect;\n\npub use adapter::*;\n",
           "mod evaluate;\nmod inspect;\n", "//")
    change(root / "Cargo.toml", "[patch.crates-io]\n",
           f'[patch.crates-io]\nstarlark = {{ path = "../../{STAR}" }}\n')
    # Let Cargo prune unreachable packages, then require the exact reviewed resolution.
    subprocess.run(["cargo", "tree", "--offline", "--target", "x86_64-linux-android",
                    "-p", "codex-app-server", "--edges", "normal,build"], cwd=root,
                   env={**os.environ, "CARGO_HOME": str(work / "cargo"), "RUSTUP_TOOLCHAIN": "1.99.1"},
                   stdout=subprocess.DEVNULL, check=True)
    mark_lock(root)
    ordered_bindings(work, dest)
    check(root)


if __name__ == "__main__":
    if len(sys.argv) == 3 and sys.argv[1] == "--check":
        check(Path(sys.argv[2]).resolve())
    elif len(sys.argv) == 2:
        prepare(Path(sys.argv[1]).resolve())
    else:
        raise SystemExit("prepare_review.py WORK | --check CODEX_RS")
