"""Offline Codex CLI-only build and independent QA input verification. No APK signing or downloads."""
import argparse
import contextlib
import hashlib
import importlib.util
import json
import mmap
import os
from pathlib import Path
import platform
import re
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
SUPPORT = HERE.parent / "codex_android"
REV = "a388fb4a9aa7c97e8cdef802f4ef769503266aa8"
TARGET = "aarch64-linux-android"
NDK = "27.2.12479018"
RUST = "58cf8f9c35b355199727627d07ae34a4e2846d67"
CARGO = "cargo 1.99.1 (5f94df478 2026-08-27)"
RESOLVER = "codex-rs/install-context/src/lib.rs"
PATCH = HERE / "android-apk-helper.patch"
TERMUX_PATCH = "android-termux-exec-proc-self-exe.patch"
ARCHIVES = {
    "codex.tar.gz": "fe7c2c5b7f594c902a23098c88529020372ad0f48227b2a01c16a15c7a6d115d",
    "termux.zip": "6cea51c29b2bdfb6d30ebb0e8ba27646ed6bbe849dbf751b8e290ffbf2dead8f",
    "v8-metadata.tar.gz": "b0b188d1f1d851abd78337818a28a15e84f143b082ce966976e9206617684373",
}
SOURCES = {
    "Cargo.lock": "7c5ca6be121cd2e6001b89aa8dcdd4d49ff589f340ac97823bbf0f8e33a8eb60",
    "upstream.rs": "d6e5b59ea003a8f035cde7b8092f17033290963f5e13d94fa6b449483581b3a5",
    "termux.rs": "3c7a51ba891e3b464afc1316ab43590128f85156b02de804d4f2c4d86323ef41",
    "lib.rs": "7ac0144a88098cd06c113b10070c6ff4331a1647e8719fc396448c02d6ea3b6f",
    TERMUX_PATCH: "dcf32e321ca96b462b0f02efca0bbcd222615fef4bf4e3059887682f0dcfe14b",
}
RECIPE = {
    "upstream": "rust-v0.180.0", "commit": "cc8ab2ea5654c15673ca3095fee461c88429a0c3",
    "termux": REV, "archives": ARCHIVES, "sources": SOURCES,
    "patch": "8e082f6e3ea3b4aa117b97e3d33a9142896860d028c5a7291f322445f92dec99",
    "prepare.py": "f214e4d10afd161f54387faa33df3ffd82d0ac9e4cd3d09804bde71ab355aca6",
    "check_elf.py": "22e02269be497449d0da49cabe6fff8f095e4482256c20a0ea97b3ec58db6f57",
    "ndk": NDK, "rust": RUST, "cargo": CARGO, "target": TARGET, "api": 34,
    "package": "codex-cli", "binary": "codex", "helperBuilt": False,
}
LEGACY = {
    "2c5e94f359e57b3de00b7a0c5d20fcd2060dfbbd7d007e80927e08248dda2505",
    "f39045aa3bce66e4cd36d8b8484a29ac1bd17194362ef466a3bcd49dcd3693b1",
}
TERMLIB = "/data/data/com.termux/files/usr/lib"
SYSTEM = {"libc.so", "libdl.so", "libm.so", "liblog.so", "libandroid.so", "libz.so"}
FIXED = {
    "libcodexmodehost0.so": {"libssl.so.4", "libcrypto.so.4", "libdl.so", "liblog.so", "libm.so", "libc.so"},
    "libssl.so.4": {"libcrypto.so.4", "libc.so"},
    "libcrypto.so.4": {"libdl.so", "libc.so"},
    "libvfrun.so": {"libdl.so", "libc.so"},
}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def digest(path):
    require(not path.is_symlink() and path.is_file(), f"Expected regular file {path.name}")
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def pin(path, expected):
    require(digest(path) == expected, f"Unexpected SHA-256 for {path.name}")


def elf(path, readelf):
    """Use the SDK inspector on disk. Never execute the input."""
    name = path.name
    engine = name in {"codex", "libcodex.so"}
    require(engine or name in FIXED, "Unrecognized runtime input")
    sha = digest(path)
    require(sha not in LEGACY, "Unmodified Termux CLI and old v9 QA engine are forbidden")
    report = subprocess.run([readelf, "-W", "-h", "-l", "-d", path], capture_output=True,
                            text=True, check=True)
    require(not report.stderr.strip(), "ELF inspection warning")
    text = report.stdout
    require(all(re.search(k + r":\s+" + v, text) for k, v in (
        ("Class", "ELF64"), ("Data", "2's complement, little endian"),
        ("Machine", "AArch64"), ("Type", r"DYN\b"))), "Expected ARM64 ELF64 ET_DYN")
    program = engine or name in {"libvfrun.so", "libcodexmodehost0.so"}
    require(re.findall(r"Requesting program interpreter: ([^\]]+)", text)
            == (["/system/bin/linker64"] if program else []), "Unexpected Android interpreter")
    loads = re.findall(r"^\s*LOAD\s+(.+)$", text, re.M)
    require(loads and any("E" in row for row in loads), "No executable load")
    for row in loads:
        fields = row.split()
        offset, address, size, memory, alignment = (int(fields[i], 16) for i in (0, 1, 3, 4, -1))
        require(0 <= size <= memory and offset + size <= path.stat().st_size and
                alignment >= 16384 and alignment & (alignment - 1) == 0 and
                (address - offset) % alignment == 0 and not ("E" in row and "W" in row),
                "Invalid load segment, W+X or incompatible 16 KiB alignment")
    stack = re.search(r"GNU_STACK\s+(.+)", text)
    require(stack and "E" not in stack[1] and "GNU_RELRO" in text and "BIND_NOW" in text,
            "Expected non-executable stack and full RELRO")
    require(not re.search(r"\((RPATH|TEXTREL)\)", text), "Unsupported ELF tag")
    runpath = re.findall(r"\(RUNPATH\).*?\[([^]]*)\]", text)
    # Only the SHA-pinned prebuilt helper and its two dependencies have this legacy search path.
    require(runpath == ([TERMLIB] if name in FIXED and name != "libvfrun.so" else []),
            "Unexpected runpath")
    libs = re.findall(r"\(NEEDED\).*?\[([^]]+)\]", text)
    require(len(set(libs)) == len(libs) and "libc.so" in libs, "Invalid ELF dependencies")
    if engine:
        require(set(libs) <= SYSTEM, "Rebuilt CLI must use only reviewed Android system libraries")
        with path.open("rb") as f, mmap.mmap(f.fileno(), 0, access=mmap.ACCESS_READ) as m:
            require(m.find(b"libcodexmodehost0.so") != -1, "No Android helper name in CLI")
    else:
        require(set(libs) == FIXED[name], f"Unexpected dependencies for {name}")
    return {"sha256": sha, "bytes": path.stat().st_size, "needs": sorted(libs), "runpath": runpath}


def provenance(directory, reader):
    pin(PATCH, RECIPE["patch"])
    for name, expected in SOURCES.items():
        pin(directory / name, expected)
    engine = elf(directory / "codex", reader)
    deps = directory / "dependencies.txt"
    require(deps.stat().st_size < 2_000_000, "Dependency report too large")
    lines = set(deps.read_text(encoding="utf8").splitlines())
    require({"codex-cli v0.180.0", "codex-install-context v0.180.0", "codex-code-mode v0.180.0"} <= lines
            and not any(x.split()[0] in {"v8", "codex-code-mode-host", "codex-code-mode-runtime",
                                         "deno_core_icudata"} for x in lines), "Review CLI dependencies")
    return {"recipe": RECIPE, "engine": engine, "dependencies": digest(deps),
            "builder": digest(Path(__file__).resolve()), "distribution": "not-cleared"}


def verify(directory, trusted, reader):
    # Pin supplied independently of the candidate directory. Never trust its own claimed SHA.
    manifest = directory / "provenance.json"
    require(re.fullmatch("[0-9a-f]{64}", trusted or ""), "Independent provenance digest required")
    pin(manifest, trusted)
    require(manifest.stat().st_size < 32768, "Unbounded provenance")
    record = provenance(directory, reader)
    require(manifest.read_bytes() == encode(record), "Source, toolchain or artifact mismatch")
    return record


def encode(record):
    return (json.dumps(record, indent=2, sort_keys=True) + "\n").encode()


def patch_source(root, termux_patch, out):
    resolver = root / RESOLVER
    pin(PATCH, RECIPE["patch"])
    pin(termux_patch, SOURCES[TERMUX_PATCH])
    for name, patch in (("upstream.rs", None), ("termux.rs", termux_patch), ("lib.rs", PATCH)):
        if patch:
            subprocess.run(["git", "-c", "core.autocrlf=false", "apply", "--no-index",
                            "--whitespace=error", str(patch.resolve())], cwd=root, check=True)
        pin(resolver, SOURCES[name])
        shutil.copyfile(resolver, out / name)


def prepare(cache, work, out):
    # Share only the existing fixed source preparation, never JNI isolation or any downloader.
    script = SUPPORT / "prepare.py"
    pin(script, RECIPE[script.name])
    spec = importlib.util.spec_from_file_location("codex_pinned_prepare", script)
    prep = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(prep)

    def offline(folder, name, url, expected):
        require(ARCHIVES[name] == expected, "Unexpected archive")
        pin(folder / name, expected)
        return folder / name

    prep.fetch = offline
    prep.main(cache / "archives", work)
    root = work / "upstream" / ("codex-" + RECIPE["upstream"])
    with zipfile.ZipFile(cache / "archives/termux.zip") as z:
        name = f"termux-packages-{REV}/packages/codex/{TERMUX_PATCH}"
        (out / TERMUX_PATCH).write_bytes(z.read(name))
    patch_source(root, out / TERMUX_PATCH, out)
    lock = root / "codex-rs/Cargo.lock"
    pin(lock, SOURCES["Cargo.lock"])
    shutil.copyfile(lock, out / "Cargo.lock")
    return root / "codex-rs"


def cross_build(args):
    cache, output = args.cache.resolve(), args.output.absolute()
    require(not output.exists() and not output.is_symlink(), "Choose a fresh private output")
    require(sys.platform == "linux" and platform.machine() == "x86_64" and sys.version_info >= (3, 12),
            "Existing native Linux x86_64 build environment, Python 3.12+, Rust 1.99.1 and NDK r27c required")
    rust = Path(os.environ["CODEX_RUST_HOME"]).resolve(strict=True)
    ndk = Path(os.environ["ANDROID_NDK_HOME"]).resolve(strict=True)
    llvm = ndk / "toolchains/llvm/prebuilt/linux-x86_64"
    compiler = llvm / "bin/aarch64-linux-android34-clang"
    cargo = rust / "bin/cargo"
    require(("Pkg.Revision = " + NDK) in (ndk / "source.properties").read_text().splitlines(),
            "Expected NDK r27c")
    pin(llvm / "lib/clang/18/lib/linux/libclang_rt.builtins-aarch64-android.a",
        "5f47ac8575739ab247c4e2f18baa337ede12e9ea0fa634dd2d1496a18f3af510")
    pin(llvm / "lib/clang/18/lib/linux/aarch64/libunwind.a",
        "e18ac802388d5bbf5b0f7b348c38051c8b05ac7f50010bc6fa4f199a5c37618a")
    for name, expected in ARCHIVES.items():
        pin(cache / "archives" / name, expected)
    check = SUPPORT / "check_elf.py"
    pin(check, RECIPE[check.name])
    os.umask(0o077)
    output.parent.mkdir(exist_ok=True, parents=True)
    require(output == output.resolve() and not any(c.isspace() for c in str(output)), "Use a canonical output path without spaces")
    for parent in output.parents:
        require(not any((parent / ".cargo" / n).exists() for n in ("config", "config.toml")),
                "Inherited Cargo configuration")
    temporary = tempfile.TemporaryDirectory(dir=output.parent, prefix=".cli-") if not args.audit else None
    if args.audit:
        audit = args.audit.resolve()
        require(audit.parent == output.parent and not audit.exists(), "Use a fresh audit directory beside output")
        audit.mkdir(mode=0o700)
    jobs = str(max(1,min(16,args.jobs)))
    with (temporary or contextlib.nullcontext(audit)) as temp:
        tmp = Path(temp)
        out, work = tmp / "result", tmp / "work"
        out.mkdir()
        home = work / "cargo"
        # Never give a dependency build script the user's Cargo config, tokens or shared Git setup.
        os.environ.clear()
        os.environ.update(PATH=f"{rust}/bin:{llvm}/bin:/usr/bin:/bin", HOME=str(tmp / "home"),
                          TMPDIR=str(tmp), LC_ALL="C.UTF-8", SOURCE_DATE_EPOCH="1797984339",
                          GIT_CONFIG_GLOBAL="/dev/null", GIT_CONFIG_NOSYSTEM="1", GIT_TERMINAL_PROMPT="0",
                          GIT_NO_REPLACE_OBJECTS="1", RUSTUP_AUTO_INSTALL="0",
                          CARGO_HOME=str(home), CARGO_NET_OFFLINE="true", CARGO_TARGET_DIR=str(work / "target"),
                          CARGO_PROFILE_RELEASE_LTO="off", CARGO_PROFILE_RELEASE_DEBUG="0",
                          CARGO_PROFILE_RELEASE_STRIP="symbols", CARGO_INCREMENTAL="0",
                          ANDROID_NDK_HOME=str(ndk), ANDROID_NDK_ROOT=str(ndk))
        (tmp / "home").mkdir()
        rustc = rust / "bin/rustc"
        def query(*cmd):
            return subprocess.check_output(cmd, cwd=tmp, text=True).strip()
        require({"commit-hash: " + RUST, "release: 1.99.1", "host: x86_64-unknown-linux-gnu"} <=
                set(query(rustc, "-vV").splitlines()) and query(cargo, "--version") == CARGO,
                "Expected pinned Rust/Cargo")
        require(any(Path(query(rustc, "--print", "target-libdir", "--target", TARGET)).glob("libstd-*.rlib")),
                "Missing Android standard library")
        root = prepare(cache, work, out)
        for sub in ("registry/cache", "registry/index", "git/db"):
            store = cache / "cargo" / sub
            require(store.is_dir(), "Missing offline Cargo downloads: " + sub)
            (home / sub).parent.mkdir(exist_ok=True)
            (home / sub).symlink_to(store, target_is_directory=True)
        builtin = query(compiler, "-print-libgcc-file-name")
        require(Path(builtin).resolve() == (llvm / "lib/clang/18/lib/linux/libclang_rt.builtins-aarch64-android.a").resolve(),
                "Unexpected compiler runtime")
        flags = (f"--remap-path-prefix={tmp}=/build -C link-arg=-Wl,-z,max-page-size=16384"
                 f" -C link-arg=-Wl,-z,now,-z,relro -C link-arg={builtin}")
        os.environ.update(CC_aarch64_linux_android=str(compiler), CXX_aarch64_linux_android=str(compiler)+"++",
                          AR_aarch64_linux_android="llvm-ar",
                          CFLAGS_aarch64_linux_android="-DCURL_ENABLE_NTLM -DSQLITE_DEFAULT_AUTOVACUUM=2",
                          BINDGEN_EXTRA_CLANG_ARGS_aarch64_linux_android=f"--target={TARGET}34 --sysroot={llvm}/sysroot",
                          CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=str(compiler),
                          CARGO_TARGET_AARCH64_LINUX_ANDROID_RUSTFLAGS=flags)
        args = ["--frozen", "--target", TARGET, "-p", "codex-cli"]
        tree = subprocess.check_output([cargo, "tree", *args, "--edges", "normal,build",
                                        "--prefix", "none", "--format", "{p}"], cwd=root, text=True)
        deps = sorted({line.split(" (")[0] for line in tree.splitlines() if line.strip()})
        require(not any(x.split()[0] in {"v8", "codex-code-mode-host", "codex-code-mode-runtime"}
                        for x in deps), "Unexpected Code Mode build dependency")
        (out / "dependencies.txt").write_text("\n".join(deps) + "\n")
        protoc, = (home / "registry/src").glob("*/protoc-bin-vendored-linux-x86_64-3.2.0/bin/protoc")
        pin(protoc, "caaf8517e57c57d34a7d6f0544172d9051abf58556aa35c70d3fb0d824b8cfbb")
        with (tmp / "metadata.json").open("wb") as stream:
            subprocess.run([cargo, "metadata", "--frozen", "--format-version=1", "--filter-platform", TARGET],
                           cwd=root, check=True, stdout=stream)
        with (tmp / "cargo.jsonl").open("wb") as stream:
            subprocess.run([cargo, "rustc", *args, "--bin", "codex", "--release", "-j", jobs,
                            "--message-format=json-render-diagnostics", "--",
                            "-C", f"link-arg=-Wl,-Map={tmp}/link.map,--why-extract={tmp}/why.tsv,--no-demangle"],
                           cwd=root, check=True, stdout=stream)
        pin(root / "Cargo.lock", SOURCES["Cargo.lock"])
        pin(root / "install-context/src/lib.rs", SOURCES["lib.rs"])
        shutil.copyfile(work / "target" / TARGET / "release/codex", out / "codex")
        subprocess.run([sys.executable, "-B", check, "arm64-v8a", out / "codex"], cwd=root, check=True)
        record = provenance(out, llvm / "bin/llvm-readelf")
        (out / "provenance.json").write_bytes(encode(record))
        out.rename(output)
    print("Private candidate only. Review independently:", digest(output / "provenance.json"))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    parser.add_argument("--cache", type=Path, required=True, help="Existing archives/ and cargo/ download stores")
    parser.add_argument("--audit", type=Path, help="Preserve private build and link evidence in a new sibling directory")
    parser.add_argument("--jobs", type=int, default=2)
    options = parser.parse_args()
    try:
        cross_build(options)
    except (ValueError, KeyError, OSError, subprocess.CalledProcessError) as problem:
        parser.error(str(problem))
