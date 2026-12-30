"""Account for Android-specific source changes and notices outside Cargo.lock.

Use mark_modified(root) after isolate(), then mark_lock(root) again if Cargo
regenerates the lockfile. Here root is the new isolated tree's codex-rs/
directory. Absolute paths and local account details never enter the notices.

Seed an empty input directory (pinned notices and dependency archives):
    python3 -B runtime_evidence.py seed INPUTS RUST_SYSROOT NDK_ROOT TERMUX_ZIP
Check the cached runtime material and source annotations separately, offline:
    python3 -B runtime_evidence.py check INPUTS
    python3 -B runtime_evidence.py check-markers ROOT
"""
import argparse
import hashlib
import json
from pathlib import Path
import re
import tarfile
import tomllib
import zipfile

from license_inputs import checked, download, raw_url
from prepare import CODEX, TERMUX, RELEASE_LOCK, verify


PATCHES = {
    "android-daemon-auto-start": ("features/src/lib.rs",),
    "android-managed-daemon": (
        "app-server-daemon/src/backend/pid.rs",
        "app-server-daemon/src/backend/pid_identity.rs",
        "app-server-daemon/src/backend/pid_start.rs",
        "app-server-daemon/src/lib.rs",
        "app-server-daemon/src/managed_install.rs",
        "app-server-daemon/src/prepare_install.rs",
        "uds/src/daemon_directory.rs",
    ),
    "android-mxc-sdk-unsupported": ("mxc-sandbox/Cargo.toml",),
    "core-config-disable-update-check": ("core/src/config/mod.rs",),
}
CHANGES = {
    **{name: f"Applied Termux {patch}.patch (adapted where needed)"
       for patch, names in PATCHES.items() for name in names},
    "Cargo.lock": "Updated workspace release versions and Android dependency resolution",
    "network-proxy/src/native_certs.rs": "Removed the Termux certificate path",
    "app-server-transport/Cargo.toml": "Selected vendored OpenSSL on Android",
    "app-server/Cargo.toml": "Built App Server as an Android shared library",
    "app-server/src/lib.rs": "Registered the Android JNI entry point",
    "http-client/src/lib.rs": "Registered the Android pipe adapter",
    "http-client/src/transport.rs": "Routed streaming requests through the editor",
    "utils/home-dir/src/lib.rs": "Selected a read-only Android runtime home",
    "runtime-agent-instance/src/installation_id.rs": "Kept the installation ID in memory",
    "state/src/sqlite.rs": "Used in-memory SQLite on Android",
}


def marker(name):
    prefix = "//" if name.endswith(".rs") else "#"
    return f"{prefix} Modified by VicoFun for Android. {CHANGES[name]}.\n".encode()


def _mark(root, names):
    root = Path(root).resolve(strict=True)
    pending = {}
    for name in names:
        path = root / name
        if path.resolve(strict=True) != path or not path.is_file():
            raise ValueError(f"Expected a regular source file: {name}")
        body = path.read_bytes()
        header = marker(name)
        if not body.startswith(header):
            pending[path] = header + body
    for path, data in pending.items():
        path.write_bytes(data)


def mark_modified(root):
    """Mark all upstream files changed by prepare.py and isolate.py before building."""
    root = Path(root)
    if root.parts[-3:] != ("isolated", f"codex-{CODEX}", "codex-rs"):
        raise ValueError("Expected a newly isolated codex-rs directory")
    for path in ("app-server/src/studio_jni.rs", "http-client/src/studio_pipe.rs"):
        if not (root / path).is_file():
            raise ValueError("Run isolate.py before annotating the source")
    verify(root / "Cargo.lock", RELEASE_LOCK)
    _mark(root, CHANGES)


def mark_lock(root):
    """Restore the notice if an intentional Cargo update rewrote the lockfile."""
    _mark(root, ["Cargo.lock"])


def verify_marked(root):
    for name in CHANGES:
        with (Path(root) / name).open("rb") as source:
            if source.readline() != marker(name):
                raise ValueError(f"Missing Android modification notice on {name}")


RUST = "58cf8f9c35b355199727627d07ae34a4e2846d67"
LLVM = "3c92011b600bdf70424e2547594dd461fe411a41"  # r27c clang_source_info.md
TERMUX_ZIP = "6cea51c29b2bdfb6d30ebb0e8ba27646ed6bbe849dbf751b8e290ffbf2dead8f"
RUST_DOC = {
    "COPYRIGHT-library.html": "5647be074c8edf7339fd863055923a8fc80bc5610a8d4661ec3b767b9d392c27",
    "licenses/Unicode-3.0.txt": "f5062c9a188d81dfe66b56db4182dcf9e4b17c0d9b0d311a8e20b3a1b075c443",
    "licenses/BSD-2-Clause.txt": "f32fb3b417a194167cfad068223fc975ba96c5960513a10f66a3c28720aec1df",
}
NDK_DOC = {
    "NOTICE.llvm": "f96f763beb66a7ba7a667647fc64c0226ace875e590c831fdd9579ec1c1d91e1",
    # The root NOTICE includes the complete sysroot/NOTICE. Host build tools
    # (and their unrelated NOTICE.toolchain entries) are not bundled here.
    "NOTICE": "4d5224d1c0b54ffa88b0dc0088191638fdbb7227835095dfb98f7f66b416a323",
}
BUILTINS = {
    "libclang_rt.builtins-aarch64-android.a": "5f47ac8575739ab247c4e2f18baa337ede12e9ea0fa634dd2d1496a18f3af510",
    "libclang_rt.builtins-x86_64-android.a": "d944d66e5ffa0041b0dcf46de8459646c5185fb3b706f579c3d70dd421ad279a",
}
UNWIND = {
    "aarch64": "e18ac802388d5bbf5b0f7b348c38051c8b05ac7f50010bc6fa4f199a5c37618a",
    "x86_64": "f0faeec5191af58c435f9978d1cb9b38a6deeb3cdbf0c385949055dccc969040",
}
STD_LOCK = "53d9ccff0c906de434b65af90d5c30063894b940fc839261f1fb06ef2e69e3d3"
STD_URL = raw_url("rust-lang/rust", RUST, "library/Cargo.lock")
# Intersection of the two link maps' union with the Android sysroot rlibs.
# The compiler's license report alone omits some of these versions.
STD = {"addr2line", "adler2", "gimli", "hashbrown", "memchr", "miniz_oxide", "object", "rustc-demangle"}


def std_sources(inputs):
    lock = checked((inputs / "rust-upstream/library.lock").read_bytes(), STD_LOCK)
    packages = [p for p in tomllib.loads(lock.decode())["package"] if p["name"] in STD]
    if len(packages) != len(STD) or {p["name"] for p in packages} != STD:
        raise ValueError("Review Rust sysroot dependencies")
    for p in packages:
        name = f"{p['name']}-{p['version']}.crate"
        yield name, f"https://static.crates.io/crates/{p['name']}/{name}", p["checksum"]


UPSTREAM = {
    "COPYRIGHT": "172020dbfd5b53a226dfde77616190a48dcff519b0bc0e6deb91a8450782c4af",
    "LICENSE-APACHE": "62c7a1e35f56406896d7aa7ca52d0cc0d272ac022b5d2796e7d6905db8a3636a",
    "LICENSE-MIT": "b71bd43a069ca0641a9ecfe585ca7b3c53b5cc1608f8b68321168698e28b5ea1",
    "library/compiler-builtins/LICENSE.txt": "ab6eec6caf0fa5775e411c7a8bc6a45c4ef2956b0980b157ab74fc5cd62a928b",
    "library/compiler-builtins/libm/LICENSE.txt": "3823dda7cf046602f4b4e77ec8e227863dc4736037cc85bb33d9f19febe16bb7",
    "compiler-rt/CREDITS.TXT": "a9901f47a089da41e4690682d00ce4cedaa2baf41fedbe79beee366d43ac2461",
}


def upstream_texts():
    for path, digest in UPSTREAM.items():
        is_llvm = path.startswith("compiler-rt/")
        repo, revision = ("llvm/llvm-project", LLVM) if is_llvm else ("rust-lang/rust", RUST)
        name = "-".join(path.split("/")[-2:])
        yield name, raw_url(repo, revision, path), digest


def seed(inputs, sysroot, ndk, recipe):
    """Copy the inputs supplied with the pinned toolchains and fetch original notices."""
    def supply(name, digest, read):
        path = inputs / name
        if not path.exists():
            data = checked(read(), digest)
            path.parent.mkdir(parents=True, exist_ok=True)
            with path.open("xb") as f:
                f.write(data)
        verify(path, digest)

    prebuilt = ndk / "toolchains/llvm/prebuilt/linux-x86_64"
    for name, digest in RUST_DOC.items():
        supply(name, digest, (sysroot / "share/doc/rust" / name).read_bytes)
    supply("NOTICE", NDK_DOC["NOTICE"], (ndk / "NOTICE").read_bytes)
    supply("NOTICE.llvm", NDK_DOC["NOTICE.llvm"], (prebuilt / "NOTICE").read_bytes)
    for name, digest in BUILTINS.items():
        supply(name, digest, (prebuilt / "lib/clang/18/lib/linux" / name).read_bytes)
    for arch, digest in UNWIND.items():
        supply(f"libunwind-{arch}.a", digest, (prebuilt / "lib/clang/18/lib/linux" / arch / "libunwind.a").read_bytes)
    supply("rust-upstream/library.lock", STD_LOCK, lambda: download(STD_URL))
    for name, url, digest in std_sources(inputs):
        supply("rust-upstream/" + name, digest, lambda url=url: download(url))
    supply("termux.zip", TERMUX_ZIP, recipe.read_bytes)
    for name, url, digest in upstream_texts():
        supply("rust-upstream/" + name, digest, lambda url=url: download(url))


def documents(inputs):
    """Return package-ready files. No toolchain executables or static libraries."""
    inputs = Path(inputs)
    docs = {}
    urls = {}
    for name, digest in RUST_DOC.items():
        docs["rust/" + name] = checked((inputs / name).read_bytes(), digest)
    for name, digest in NDK_DOC.items():
        docs["ndk/" + name] = checked((inputs / name).read_bytes(), digest)
    for name, digest in BUILTINS.items():
        verify(inputs / name, digest)
    for arch, digest in UNWIND.items():
        verify(inputs / f"libunwind-{arch}.a", digest)
    for name, url, digest in std_sources(inputs):
        source = inputs / "rust-upstream" / name
        verify(source, digest)
        with tarfile.open(source, "r:gz") as crate:
            for item in crate:
                if item.isfile() and Path(item.name).name.startswith(("LICENSE", "UNLICENSE", "NOTICE", "COPYRIGHT")):
                    docs["rust/std/" + item.name] = crate.extractfile(item).read()
                    urls["rust/std/" + item.name] = url
    for name, url, digest in upstream_texts():
        key = ("ndk/" if name.startswith("compiler-rt") else "rust/") + name
        docs[key] = checked((inputs / "rust-upstream" / name).read_bytes(), digest)
        urls[key] = url
    recipe = inputs / "termux.zip"
    verify(recipe, TERMUX_ZIP)
    with zipfile.ZipFile(recipe) as z:
        if z.comment.decode() != TERMUX:
            raise ValueError("Unexpected Termux revision")
        for path in ["LICENSE.md", *(f"packages/codex/{p}.patch" for p in PATCHES)]:
            data = z.read(f"termux-packages-{TERMUX}/{path}")
            if path.endswith(".patch"):
                changed = re.findall(r"^\+\+\+ b/codex-rs/(.*)$", data.decode(), re.M)
                if tuple(changed) != PATCHES[Path(path).stem]:
                    raise ValueError(f"Review changed patch targets for {path}")
            key = "termux/" + Path(path).name
            docs[key] = data
            urls[key] = raw_url("termux/termux-packages", TERMUX, path)
    changes = "".join(f"codex-rs/{name}  {description}.\n" for name, description in CHANGES.items())
    docs["CHANGES.txt"] = f"""VicoFun Android adaptations of OpenAI Codex {CODEX}
https://github.com/openai/codex/tree/{CODEX}

The App Server in this build was modified by VicoFun. The original Codex
LICENSE and NOTICE accompany the ABI's dependency notices. The following
changes come from prepare.py and isolate.py. VicoFun also supplied the
Android-only modules app-server/src/studio_jni.rs and http-client/src/studio_pipe.rs.

{changes}
The termux/ directory contains the unmodified upstream patches and the
package license policy from termux/termux-packages at {TERMUX}.
VicoFun adjusted the daemon patches for the pinned release, disabled the
managed socket path and changed the update message for Android.

Rust 1.99.1 ({RUST})
See rust/COPYRIGHT-library.html, rust/licenses/ and the original Rust,
compiler-builtins and libm license files in rust/. The rust/std/ directory
contains additional original notices from the Rust library's Cargo.lock.
The standard-library
report covers other platforms as well as Android.

Android NDK r27c (27.2.12479018)
The ndk/ directory includes the NDK and LLVM notices, including compiler-rt.
The LLVM base revision is {LLVM}.
Toolchain notices are broader than the set of linked objects. Entries for
other platforms, tools or optional libraries do not establish linkage.
""".encode()
    manifest = {
        "sha256": {name: hashlib.sha256(data).hexdigest() for name, data in docs.items()},
        "urls": urls,
        "termux_zip_sha256": TERMUX_ZIP,
        "ndk_input_archives_sha256": {**BUILTINS, **{f"libunwind-{a}.a": h for a, h in UNWIND.items()}},
        "std_lock": {"url": STD_URL, "sha256": STD_LOCK},
        "std_archives_sha256": {name: h for name, _, h in std_sources(inputs)},
    }
    docs["manifest.json"] = (json.dumps(manifest, sort_keys=True, indent=2) + "\n").encode()
    return docs


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    subs = parser.add_subparsers(dest="action", required=True)
    prepare = subs.add_parser("seed")
    for key in ("inputs", "sysroot", "ndk", "recipe"):
        prepare.add_argument(key, type=Path)
    subs.add_parser("check").add_argument("inputs", type=Path)
    subs.add_parser("check-markers").add_argument("root", type=Path)
    args = parser.parse_args()
    if args.action == "check-markers":
        verify_marked(args.root)
        print("Verified modification headers:", len(CHANGES))
        return
    if args.action == "seed":
        seed(args.inputs, args.sysroot, args.ndk, args.recipe)
    results = documents(args.inputs)
    print("Runtime documents:", len(results), "manifest SHA-256:",
          hashlib.sha256(results["manifest.json"]).hexdigest())


if __name__ == "__main__":
    main()
