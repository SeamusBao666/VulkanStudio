"""Build the optional ARM64 runtime from verified, pre-existing archives. No network or private signing."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import tarfile
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
PEER = ROOT / "app/src/main/java/dev/vklab/lab/RuntimePeer.java"
PROTOCOL = int(re.search(r"static final int VERSION=(\d+);", PEER.read_text(encoding="utf8")).group(1))
DEFAULT = "dev.vklab.lab"
PREFIX = "data/data/com.termux/files/usr/"
REV = "a388fb4a9aa7c97e8cdef802f4ef769503266aa8"
HOST_OS = {"nt": "windows-x86_64", "posix": "linux-x86_64"}[os.name]
EXT = ".exe" if os.name == "nt" else ""
ARCHIVES = {
    "codex.deb": (
        "60c1bb82bde444d4e8cc6ba1acc260ef70cffc6be76b83d32c3741a5907ba9c0",
        {
            "bin/codex-code-mode-host": ("libcodexmodehost0.so", "4122682b3d0606e3136163fdd2afeaaddb61141ac6f8104a08013a27d5470d73"),
            "bin/codex": ("libcodex.so", "2c5e94f359e57b3de00b7a0c5d20fcd2060dfbbd7d007e80927e08248dda2505"),
            "share/doc/codex/LICENSE": ("LICENSE", "d17f227e4df5da1600391338865ce0f3055211760a36688f816941d58232d8dc"),
            "share/doc/codex/NOTICE": ("NOTICE", "9d71575ecfd9a843fc1677b0efb08053c6ba9fd686a0de1a6f5382fd3c220915"),
        },
    ),
    "openssl.deb": (
        "7fc9cc8ce4e8212cabb70d782dbfdebffab1a42a5f9aee15b706be19e51a5368",
        {
            "lib/libssl.so.4": ("libssl.so.4", "a0ec81f7b318a2713c9fc6ea90e23e58e1d18c79423a6a9f70cfc0f1eacb2c7a"),
            "lib/libcrypto.so.4": ("libcrypto.so.4", "27a9916ac89b8dc5c1971d77a79675089571c3376db468f99c031b55d0293c69"),
        },
    ),
}


def run(*args):
    subprocess.run([str(a) for a in args], check=True)


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def check(condition, message):
    if not condition:
        raise ValueError(message)


def extract(folder, output):
    """Only extract fixed regular files. Never execute package scripts or follow package links."""
    for filename, (pin, members) in ARCHIVES.items():
        package = folder / filename
        check(digest(package) == pin, f"Bad archive {filename}")
        wanted = {PREFIX + name: pair for name, pair in members.items()}
        with package.open("rb") as stream:
            check(stream.read(8) == b"!<arch>\n", "ar header")
            while header := stream.read(60):
                check(len(header) == 60 and header[58:] == b"\x60\n", "ar member")
                size = int(header[48:58].strip())
                if header[:16].strip().rstrip(b"/") == b"data.tar.xz":
                    break
                stream.seek(size + size % 2, 1)
            else:
                raise ValueError("Missing package data")
            with tarfile.open(fileobj=stream, mode="r|xz", bufsize=512 * 1024) as tar:
                for entry in tar:
                    name = entry.name.removeprefix("./")
                    if name not in wanted:
                        continue
                    dest, expected = wanted.pop(name)
                    check(entry.isfile() and 0 < entry.size < 350_000_000, name)
                    with tar.extractfile(entry) as src, (output / dest).open("xb") as out:
                        shutil.copyfileobj(src, out, 1024 * 1024)
                    check(digest(output / dest) == expected, f"Bad file {name}")
                    if not wanted:
                        break
            check(not wanted, f"Archive missing {list(wanted)}")


def android_resource(elf):
    """Private 0.180.0 path experiment, before packaging/signing. No instruction edits.
    Replace the single resolver basename in .rodata. Fail closed on any upstream drift.
    An upstream source option for a signed sibling is required for a maintainable release.
    """
    check(digest(elf) == ARCHIVES["codex.deb"][1]["bin/codex"][1], "Unreviewed engine")
    original, packaged = b"codex-code-mode-host", b"libcodexmodehost0.so"
    start = 0x31aca9c
    with elf.open("r+b") as f:
        head = f.read(64)
        check(head[:6] == b"\x7fELF\x02\x01" and head[18:20] == b"\xb7\x00", "ARM64")
        f.seek(struct.unpack_from("<Q", head, 40)[0])
        size, count, strings = struct.unpack_from("<HHH", head, 58)
        sections = [struct.unpack("<IIQQQQIIQQ", f.read(size)) for _ in range(count)]
        section, = [s for s in sections if s[1] == 1 and s[4] <= start and start+len(original) <= s[4]+s[5]]
        f.seek(sections[strings][4]+section[0])
        check(f.read(8) == b".rodata\0" and not section[2] & 5, "Read-only data section")
        f.seek(start)
        check(len(original)==len(packaged) and f.read(len(original))==original, "Resolver string")
        f.seek(start)
        f.write(packaged)
    check(digest(elf) == "f39045aa3bce66e4cd36d8b8484a29ac1bd17194362ef466a3bcd49dcd3693b1", "Unexpected output")


def build(options, temp):
    sdk = Path(os.environ["ANDROID_HOME"])
    java = Path(os.environ["JAVA_HOME"]) / "bin"
    bt = sdk / "build-tools/36.0.0"
    android = sdk / "platforms/android-36/android.jar"
    llvm = sdk / "ndk/27.2.12479018/toolchains/llvm/prebuilt" / HOST_OS / "bin"
    generated = temp / "RuntimePackage.java"
    generated.write_text('package dev.vklab.lab;\nfinal class RuntimePackage {static final String HOST="'
                         + options.host + '";}\n', encoding="utf8")
    classes = temp / "classes"
    classes.mkdir()
    run(java / ("javac" + EXT), "-encoding", "UTF-8", "--release", "17", "-cp", android,
        "-d", classes, generated, PEER, HERE / "RuntimeEndpoint.java", HERE / "OpenRuntime.java",
        HERE / "WorkspaceFiles.java")
    run(java / ("java" + EXT), "-cp", bt / "lib/d8.jar", "com.android.tools.r8.D8",
        "--lib", android, "--min-api", "34", "--output", classes, *sorted(classes.rglob("*.class")))
    run(llvm / ("clang" + EXT), "--target=aarch64-linux-android34", "-Os", "-Wall", "-Wextra",
        "-Werror", "-fPIE", "-pie", "-Wl,-z,relro,-z,now,-z,max-page-size=16384", "-s",
        HERE / "supervisor.c", "-o", temp / "libvfrun.so")
    manifest = temp / "AndroidManifest.xml"
    manifest.write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="{options.package}" android:versionCode="{options.version}" android:versionName="0.180.0.{options.version}">
    <uses-sdk android:minSdkVersion="34" android:targetSdkVersion="36"/>
    <permission android:name="{options.package}.BIND" android:protectionLevel="signature"/>
    <uses-permission android:name="android.permission.INTERNET"/>
    <queries><package android:name="{options.host}"/></queries>
    <application android:label="VicoFun · Codex" android:extractNativeLibs="true"
                 android:allowBackup="false" android:debuggable="false">
        <activity android:name="dev.vklab.lab.OpenRuntime" android:exported="true"
                  android:excludeFromRecents="true" android:permission="{options.package}.BIND">
            <meta-data android:name="runtimeProtocol" android:value="{PROTOCOL}"/>
        </activity>
    </application>
</manifest>\n""", encoding="utf8")
    raw = temp / "base.apk"
    run(bt / ("aapt2" + EXT), "link", "--manifest", manifest, "-I", android, "-o", raw)
    extract(options.input, temp)
    android_resource(temp / "libcodex.so")
    native = {}
    with zipfile.ZipFile(raw, "a", zipfile.ZIP_DEFLATED, compresslevel=6) as apk:
        apk.write(classes / "classes.dex", "classes.dex")
        for name in ("libcodex.so", "libcodexmodehost0.so", "libssl.so.4", "libcrypto.so.4", "libvfrun.so"):
            source = temp / name
            dest = "lib/arm64-v8a/" + name
            apk.write(source, dest)
            native[dest] = dict(sha256=digest(source), bytes=source.stat().st_size,
                                compressed=apk.getinfo(dest).compress_size)
        for name in ("LICENSE", "NOTICE"):
            apk.write(temp / name, "assets/runtime/" + name)
        apk.writestr("assets/runtime/MODIFICATIONS.txt", "VicoFun private QA: changed the Codex helper lookup basename from codex-code-mode-host to libcodexmodehost0.so before signing. Only this pinned Android build. Not cleared for redistribution.")
        apk.write(ROOT / "LICENSE", "assets/runtime/Apache-2.0.txt")
        record = dict(package=options.package, host=options.host, version=options.version, protocol=PROTOCOL,
                      codex="0.180.0", termuxRecipe=REV, openssl="1:4.1.1 (Apache-2.0)",
                      note="Modified Codex 0.180.0. Android QA helper basename only in libcodex.so. Helper and OpenSSL unchanged. No distribution.",
                      shell="/system/bin/sh", tools={"git": False, "rg": False, "codeModeHost": True},
                      archives={k: v[0] for k, v in ARCHIVES.items()}, native=native)
        apk.writestr("assets/runtime/MANIFEST.json", json.dumps(record, indent=2))
    aligned = temp / "aligned.apk"
    run(bt / ("zipalign" + EXT), "-P", "16", "4", raw, aligned)
    artifact = aligned
    if options.debug_keystore:
        artifact = temp / "test.apk"
        signer = [java / ("java" + EXT), "-jar", bt / "lib/apksigner.jar"]
        run(*signer, "sign", "--ks", options.debug_keystore, "--ks-pass", "pass:android",
            "--ks-key-alias", "androiddebugkey", "--v4-signing-enabled", "false", "--out", artifact, aligned)
        run(*signer, "verify", "--print-certs", artifact)
    run(bt / ("zipalign" + EXT), "-c", "-P", "16", "4", artifact)
    with zipfile.ZipFile(artifact) as apk:
        for item, meta in native.items():
            with apk.open(item) as stream:
                check(hashlib.file_digest(stream, "sha256").hexdigest() == meta["sha256"], item)
    record.update(sha256=digest(artifact), apkBytes=artifact.stat().st_size, signedForTest=bool(options.debug_keystore))
    artifact.replace(options.out)
    options.out.with_suffix(".json").write_text(json.dumps(record, indent=2) + "\n", encoding="utf8")
    print(options.out, record["apkBytes"], record["sha256"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default=DEFAULT)
    parser.add_argument("--package")
    parser.add_argument("--input", required=True, type=Path, help="Folder containing codex.deb and openssl.deb")
    parser.add_argument("--out", required=True, type=Path, help="New APK filename, with adjacent .json")
    parser.add_argument("--version", type=int, default=9)
    parser.add_argument("--debug-keystore", type=Path, help="For separate test package names only")
    opt = parser.parse_args()
    check(opt.host=="dev.vklab.lab.cliproof" and opt.debug_keystore and opt.version>=9, "Private QA only")
    opt.package = opt.package or opt.host + ".runtime"
    check(re.fullmatch(r"dev\.vklab\.lab(?:\.[a-z][a-z0-9_]*)*", opt.host), "Unexpected editor package")
    check(opt.package == opt.host + ".runtime" and 0 < opt.version <= 2_100_000_000, "Unexpected package or version")
    check(not opt.debug_keystore or (opt.host != DEFAULT and opt.debug_keystore.name == "debug.keystore"),
          "Debug signing requires a separate test identity")
    check(opt.out.suffix == ".apk" and not opt.out.exists() and not opt.out.with_suffix(".json").exists(),
          "Choose a fresh output APK and .json")
    opt.out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=opt.out.parent) as td:
        build(opt, Path(td))


if __name__ == "__main__":
    main()
