"""Package a source-built ARM64 runtime for QA or unsigned private preview. Never access release keys."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import tempfile
import zipfile

import source_cli
import toolpack
from check_layout import audit

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
PEER = ROOT / "app/src/main/java/dev/vklab/lab/RuntimePeer.java"
DEFAULT = "dev.vklab.lab"
PREFIX = "data/data/com.termux/files/usr/"
REV = source_cli.REV
HOST_OS = {"nt": "windows-x86_64", "posix": "linux-x86_64"}[os.name]
EXT = ".exe" if os.name == "nt" else ""
ARCHIVES = {
    "codex.deb": (
        "60c1bb82bde444d4e8cc6ba1acc260ef70cffc6be76b83d32c3741a5907ba9c0",
        {
            "bin/codex-code-mode-host": ("libcodexmodehost0.so", "4122682b3d0606e3136163fdd2afeaaddb61141ac6f8104a08013a27d5470d73"),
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


digest = source_cli.digest
check = source_cli.require


def extract(folder, output, archives=ARCHIVES):
    """Only extract fixed regular files. Never execute package scripts or follow package links."""
    for filename, (pin, members) in archives.items():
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


def stage_native(options, temp, readelf):
    provenance = source_cli.verify(options.source, options.reviewed_provenance_sha256, readelf)
    extract(options.input, temp)
    cli = temp / "libcodex.so"
    shutil.copyfile(options.source / "codex", cli)
    check(source_cli.elf(cli, readelf) == provenance["engine"], "Engine changed while staging")
    # The exact helper and OpenSSL hashes were checked during extraction.
    for name in source_cli.FIXED:
        source_cli.elf(temp / name, readelf)
    return provenance


def align_and_sign(raw, debug_keystore, bt, java):
    temp = raw.parent
    aligned = temp / "aligned.apk"
    run(bt / ("zipalign" + EXT), "-P", "16", "4", raw, aligned)
    artifact = aligned
    if debug_keystore:
        artifact = temp / "test.apk"
        signer = [java / ("java" + EXT), "-jar", bt / "lib/apksigner.jar"]
        run(*signer, "sign", "--ks", debug_keystore, "--ks-pass", "pass:android",
            "--ks-key-alias", "androiddebugkey", "--v4-signing-enabled", "false", "--out", artifact, aligned)
        run(*signer, "verify", "--print-certs", artifact)
    run(bt / ("zipalign" + EXT), "-c", "-P", "16", "4", artifact)
    return artifact


def build(options, temp):
    qa = options.host == "dev.vklab.lab.cliproof" and options.debug_keystore and not options.personal_preview
    preview = options.host == DEFAULT and options.personal_preview and not options.debug_keystore
    check((qa or preview) and options.package == options.host + ".runtime" and options.version >= 15,
          "Expected dedicated QA or unsigned personal preview")
    check(re.fullmatch("[a-f0-9]{64}", options.reviewed_notices_sha256), "Pin the reviewed notices archive")
    source_cli.pin(options.notices, options.reviewed_notices_sha256)
    with zipfile.ZipFile(options.notices) as notices:
        members = notices.infolist()
        names = {m.filename for m in members}
        check(len(members) == len(names) <= 2048 and
              sum(m.file_size for m in members) <= 16 * 1024 * 1024 and
              all(m.file_size <= 2 * 1024 * 1024 and len(m.filename) <= 512 and
                  not m.filename.startswith("/") and ".." not in Path(m.filename).parts for m in members),
              "Unexpected notices layout")
        check({"README.txt", "NOTICE", "SHA256SUMS", "CHANGES.txt", "rust/sources.json", "rust/index.tsv"} <= names
              and notices.testzip() is None, "Missing or corrupt notices")
    source_cli.pin(options.source / "provenance.json", options.reviewed_provenance_sha256)
    protocol = int(re.search(r"static final int VERSION=(\d+);", PEER.read_text(encoding="utf8")).group(1))
    sdk = Path(os.environ["ANDROID_HOME"])
    java = Path(os.environ["JAVA_HOME"]) / "bin"
    bt = sdk / "build-tools/36.0.0"
    android = sdk / "platforms/android-36/android.jar"
    llvm = sdk / f"ndk/{source_cli.NDK}/toolchains/llvm/prebuilt" / HOST_OS / "bin"
    generated = temp / "RuntimePackage.java"
    generated.write_text('package dev.vklab.lab;\nfinal class RuntimePackage {static final String HOST="'
                         + options.host + '";}\n', encoding="utf8")
    classes = temp / "classes"
    classes.mkdir()
    run(java / ("javac" + EXT), "-encoding", "UTF-8", "--release", "17", "-cp", android,
        "-d", classes, generated, PEER, HERE / "RuntimeEndpoint.java", HERE / "OpenRuntime.java",
        HERE / "WorkspaceFiles.java", HERE / "RuntimeLease.java", HERE / "RuntimeTools.java")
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
            <meta-data android:name="runtimeProtocol" android:value="{protocol}"/>
        </activity>
        <service android:name="dev.vklab.lab.RuntimeLease" android:exported="true" android:permission="{options.package}.BIND"/>
    </application>
</manifest>\n""", encoding="utf8")
    raw = temp / "base.apk"
    run(bt / ("aapt2" + EXT), "link", "--manifest", manifest, "-I", android, "-o", raw)
    provenance = stage_native(options, temp, llvm / ("llvm-readelf" + EXT))
    extract(options.tools_cache, temp, toolpack.ARCHIVES)
    credits = toolpack.credits(options.tools_cache, options.notices, temp)
    native = {}
    with zipfile.ZipFile(raw, "a", zipfile.ZIP_DEFLATED, compresslevel=6) as apk:
        apk.write(classes / "classes.dex", "classes.dex")
        for name in ("libcodex.so", "libcodexmodehost0.so", "libssl.so.4", "libcrypto.so.4", "libvfrun.so",
                     *toolpack.NEEDS):
            source = temp / name
            dest = "lib/arm64-v8a/" + name
            apk.write(source, dest)
            native[dest] = dict(sha256=digest(source), bytes=source.stat().st_size,
                                compressed=apk.getinfo(dest).compress_size)
        apk.writestr("assets/tools/NOTICE.txt", credits)
        for name in ("LICENSE", "NOTICE"):
            apk.write(temp / name, "assets/runtime/" + name)
        apk.write(options.notices, "assets/runtime/runtime-notices.zip", compress_type=zipfile.ZIP_STORED)
        apk.writestr("assets/runtime/MODIFICATIONS.txt", "VicoFun private preview. Codex CLI 0.180.0 built with Android source patches for resolver, daemon, MXC, TLS and updates. Code Mode helper and OpenSSL from pinned original archives. For license texts and corresponding source see runtime-notices.zip.")
        apk.write(ROOT / "LICENSE", "assets/runtime/Apache-2.0.txt")
        record = dict(package=options.package, host=options.host, version=options.version, protocol=protocol,
                      codex="0.180.0", termuxRecipe=REV, openssl="1:4.1.1 (Apache-2.0)",
                      note="Private preview. This build is not a public release.",
                      noticesSha256=options.reviewed_notices_sha256,
                      sourceProvenance=provenance, provenanceSha256=options.reviewed_provenance_sha256,
                      shell="/system/bin/sh", tools={"git": False, "rg": True, "codeModeHost": True},
                      search=dict(ripgrep="16.0.0", pcre2="10.50", noticesSha256=toolpack.CREDITS_SHA256,
                                  ripgrepSource=toolpack.RIPGREP_SOURCE, sljitLicense=toolpack.SLJIT,
                                  cargoLock=toolpack.LOCK, standardLibraryLock=toolpack.STD_LOCK),
                      archives={k: v[0] for k, v in (ARCHIVES | toolpack.ARCHIVES).items()}, native=native)
        apk.writestr("assets/runtime/MANIFEST.json", json.dumps(record, indent=2))
    artifact = align_and_sign(raw, options.debug_keystore, bt, java)
    for row in audit(artifact):
        name = Path(row["file"]).name
        check(row["aligned"] and (name not in toolpack.NEEDS or row["needs"] == toolpack.NEEDS[name]),
              "Unexpected runtime ELF layout or dependency: " + name)
    with zipfile.ZipFile(artifact) as apk:
        check(apk.read("assets/tools/NOTICE.txt") == credits, "Search tool notices changed")
        check(hashlib.sha256(apk.read("assets/runtime/runtime-notices.zip")).hexdigest() ==
              options.reviewed_notices_sha256, "Notices changed while packaging")
        for item, meta in native.items():
            with apk.open(item) as stream:
                check(hashlib.file_digest(stream, "sha256").hexdigest() == meta["sha256"], item)
    record.update(sha256=digest(artifact), apkBytes=artifact.stat().st_size, signedForTest=bool(options.debug_keystore))
    with options.out.open("xb") as out, artifact.open("rb") as src:
        shutil.copyfileobj(src, out)
    source_cli.pin(options.out, record["sha256"])
    with options.out.with_suffix(".json").open("x", encoding="utf8") as out:
        out.write(json.dumps(record, indent=2) + "\n")
    print(options.out, record["apkBytes"], record["sha256"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--host", default=DEFAULT)
    parser.add_argument("--package")
    parser.add_argument("--input", required=True, type=Path, help="Folder containing codex.deb and openssl.deb")
    parser.add_argument("--out", required=True, type=Path, help="New APK filename, with adjacent .json")
    parser.add_argument("--source", required=True, type=Path, help="Output directory of source_cli.py")
    parser.add_argument("--reviewed-provenance-sha256", required=True, help="Independent SHA-256 pin for provenance.json")
    parser.add_argument("--tools-cache", required=True, type=Path, help="Pinned ripgrep, PCRE2 and license inputs")
    parser.add_argument("--version", type=int, default=15)
    parser.add_argument("--debug-keystore", type=Path, help="For separate test package names only")
    parser.add_argument("--personal-preview", action="store_true", help="Only produce unsigned dev.vklab.lab.runtime")
    parser.add_argument("--notices", type=Path, required=True)
    parser.add_argument("--reviewed-notices-sha256", required=True)
    opt = parser.parse_args()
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
