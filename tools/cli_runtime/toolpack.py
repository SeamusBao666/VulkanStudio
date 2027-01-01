"""Build the no-code, no-service ARM64 shell add-on offline. No CLI, shell or project data here."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tarfile
import tempfile
import tomllib
import zipfile

import check_layout
from pack import DEFAULT, EXT, align_and_sign, check, digest, extract, run
from source_cli import pin

# Termux aarch64 index 2d70beec134ffd6ce187dd59e322745d005c6ad67c23d42e60f7a4cac02b0471
ARCHIVES = {
    "ripgrep_16.0.0_aarch64.deb": (
        "b24d44fd66baf62aeee78c12fabe9dcac6424add0daa271645312d4276be9f59",
        {
            "bin/rg": ("libvfrg.so", "d558c8cda5bfe962bae234024e4f2be48f26b357b56dcdc813421251da24a0d5"),
            "share/doc/ripgrep/copyright": ("COPYING", "01c266bced4a434da0051174d6bee16a4c82cf634e2679b6155d40d75012390f"),
            "share/doc/ripgrep/copyright.1": ("LICENSE-MIT", "0f96a83840e146e43c0ec96a22ec1f392e0680e6c1226e6f3ba87e0740af850f"),
        },
    ),
    "pcre2_10.50_aarch64.deb": (
        "969ac071b689f7b18aff3443270be8ad87d10c55378de7d0acae86399fb292ee",
        {
            "lib/libpcre2-8.so": ("libpcre2-8.so", "11777fde1b145c9efaa9302fcee088694794026673967cf1080b50e26de3fa84"),
            "share/doc/pcre2/LICENCE.md": ("LICENCE.md", "197d8a73ffee0d6b09adba2f9c677b5f5aede24edf89258a68e48248d010d811"),
            "share/doc/pcre2/AUTHORS.md": ("AUTHORS.md", "7b0b90bdb0749635d9c8a32288e5a754677d06aeaa4be2398beef6fb17fdead0"),
        },
    ),
}
NEEDS = {"libvfrg.so": ["libpcre2-8.so", "libdl.so", "libc.so"], "libpcre2-8.so": ["libc.so"]}
NOTICES = "83e9f436504b44716501818d27f11d54ad66a9046fb493c6c9f51688600bfc23"
RIPGREP_SOURCE = "17e7a1a0db80ed9618a0963c7ae4aecb8fce25c70cf7ebed514daf2b38a0d153"
SLJIT = "5f216505c0f6ea3273caec89e766eef93cdeb7bbb0c429f9360116d7c938feeb"
LOCK = "4216c9689e2f80812a51abde30731dbbf5f36d404fda3945bb50f10973336361"
STD_LOCK = "45e36114b9fbeb1a778c470ea4e3a6e31b9ac2029de0d9a7077abac757ec0b29"


def credits(cache, prior, temp):
    """Preserve attribution for the full upstream lock except mutually exclusive target packages."""
    source = cache / "rg-src.tar.gz"
    pin(source, RIPGREP_SOURCE)
    with tarfile.open(source, "r:gz") as tar:
        lock = tar.extractfile("ripgrep-16.0.0/Cargo.lock").read()
        check(hashlib.sha256(lock).hexdigest() == LOCK, "Unexpected Cargo.lock")
        for member in tar:
            if member.name.endswith("/LICENSE-MIT"):
                check(tar.extractfile(member).read() == (temp / "LICENSE-MIT").read_bytes(), member.name)
    pin(prior, NOTICES)
    pin(cache / "sljit-LICENSE", SLJIT)
    files = {"PCRE2/deps/sljit/LICENSE": (cache / "sljit-LICENSE").read_bytes()}
    for name in ("COPYING", "LICENSE-MIT", "LICENCE.md", "AUTHORS.md"):
        path = ("ripgrep/" if name in ("COPYING", "LICENSE-MIT") else "PCRE2/") + name
        files[path] = (temp / name).read_bytes()
    with zipfile.ZipFile(prior) as z:
        # rg's rustc commit identifies 1.100.0. Both releases have the same std dependency lock.
        for v in ("1.100.0", "1.100.1"):
            pin(cache / f"std-{v}-library-Cargo.lock", STD_LOCK)
        for name in ("COPYRIGHT", "LICENSE-MIT", "LICENSE-APACHE"):
            data = z.read("notices/Rust/1.100.1/" + name)
            check(data == (cache / ("std-1.100.0-" + name)).read_bytes(), name)
            files["Rust/" + name] = data
        files["Rust/1.100.1/COPYRIGHT-library.html"] = z.read("notices/Rust/1.100.1/COPYRIGHT-library.html")
        for name in ("NOTICE", "NOTICE.toolchain", "source.properties"):
            files["NDK-r30/" + name] = z.read("notices/Android-NDK-r30/" + name)
        rows = [line.split("\t") for line in z.read("rust/index.tsv").decode().splitlines()]
        packages = tomllib.loads(lock.decode("utf8"))["package"]
        for item in packages:
            key = item["name"] + "-" + item["version"]
            # ripgrep workspace falls under the supplied root MIT notice. jemalloc is musl-only.
            if "checksum" not in item or item["name"] in {
                "tikv-jemallocator", "tikv-jemalloc-sys", "windows-link", "windows-sys", "winapi-util", "r-efi"
            }:
                continue
            if item["name"] in {"same-file", "scopeguard", "simdutf8", "termcolor"}:
                for _, path, sha in rows:
                    if path.startswith(key + "/"):
                        files[path] = z.read("rust/texts/" + sha)
            else:
                archive = cache / (key + ".crate")
                pin(archive, item["checksum"])
                with tarfile.open(archive, mode="r:gz") as source:
                    for entry in source:
                        if entry.isfile() and re.search(r"/(?:LICEN[CS]E|COPYING|COPYRIGHT|NOTICE|UNLICENSE)", entry.name, re.I):
                            check(entry.name.startswith(key + "/") and entry.size <= 512000, key)
                            files[entry.name] = source.extractfile(entry).read()
            check(any(k.startswith(key + "/") for k in files), "Missing credits: " + key)

    # Deduplicate identical license texts, retaining every original attribution path.
    grouped = {}
    for name, data in sorted(files.items()):
        check(data.decode("utf8").strip() and b"\0" not in data, name)
        grouped.setdefault(data, []).append(name)
    intro = b"""VicoFun Tools 1, ARM64. Unmodified Termux ripgrep 16.0.0 (MIT), PCRE2 10.50 (BSD-3-Clause with PCRE2 exception).
https://github.com/BurntSushi/ripgrep/tree/16.0.0
https://github.com/PCRE2Project/pcre2/tree/pcre2-10.50
https://github.com/zherczeg/sljit/tree/23d64b71b8f5fa51d774a01459770f7e1b68d371
Includes notices for prospective build dependencies, not a statement of linkage.
Rust 1.100.0, with supplemental standard library notices from 1.100.1 (identical library/Cargo.lock).
"""
    return intro + b"".join(b"\n\n--- " + ", ".join(names).encode() + b" ---\n" + data
                            for data, names in grouped.items())


def build(opt, temp):
    package = ("dev.vklab.lab.cliproof" if opt.debug_keystore else DEFAULT) + ".tools"
    sdk = Path(os.environ["ANDROID_HOME"])
    bt = sdk / "build-tools/36.0.0"
    manifest = temp / "AndroidManifest.xml"
    manifest.write_text(f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="{package}" android:versionCode="1" android:versionName="1">
    <uses-sdk android:minSdkVersion="34" android:targetSdkVersion="36"/>
    <application android:label="VicoFun · Tools" android:hasCode="false" android:allowBackup="false"
                 android:debuggable="false" android:extractNativeLibs="true">
        <meta-data android:name="toolsProtocol" android:value="1"/>
    </application>
</manifest>
""", encoding="utf8")
    extract(opt.input, temp, ARCHIVES)
    notices = credits(opt.input, opt.runtime_notices, temp)
    raw = temp / "base.apk"
    run(bt / ("aapt2" + EXT), "link", "--manifest", manifest, "-I", sdk / "platforms/android-36/android.jar", "-o", raw)
    meta = dict(package=package, version=1, protocol=1, rg="16.0.0", pcre2="10.50", abi="arm64-v8a",
                ripgrepSource=RIPGREP_SOURCE, sljitLicense=SLJIT,
                archives={k: v[0] for k, v in ARCHIVES.items()}, cargoLock=LOCK, standardLibraryLock=STD_LOCK,
                noticesSha256=hashlib.sha256(notices).hexdigest(), native={})
    with zipfile.ZipFile(raw, "a", zipfile.ZIP_DEFLATED, compresslevel=6) as apk:
        for name, needs in NEEDS.items():
            path = "lib/arm64-v8a/" + name
            apk.write(temp / name, path)
            entry = apk.getinfo(path)
            meta["native"][path] = dict(bytes=entry.file_size, compressed=entry.compress_size,
                                        sha256=digest(temp / name), needs=needs)
        apk.writestr("assets/tools/NOTICE.txt", notices)
        apk.writestr("assets/tools/MANIFEST.json", json.dumps(meta, indent=2))
    artifact = align_and_sign(raw, opt.debug_keystore, bt, Path(os.environ["JAVA_HOME"]) / "bin")
    audit = check_layout.audit(artifact)
    check(len(audit) == len(NEEDS), "Unexpected executable count")
    for row in audit:
        expected = meta["native"][row["file"]]
        check(row["aligned"] and row["needs"] == expected["needs"] and row["sha256"] == expected["sha256"],
              "Unexpected tool ELF")
    with zipfile.ZipFile(artifact) as apk:
        check(apk.testzip() is None and apk.read("assets/tools/NOTICE.txt") == notices, "Invalid notices")
    meta.update(sha256=digest(artifact), apkBytes=artifact.stat().st_size, signedForTest=bool(opt.debug_keystore))
    with opt.out.open("xb") as output, artifact.open("rb") as src:
        shutil.copyfileobj(src, output)
    pin(opt.out, meta["sha256"])
    with opt.out.with_suffix(".json").open("x", encoding="utf8") as report:
        report.write(json.dumps(meta, indent=2) + "\n")
    print(opt.out, meta["apkBytes"], meta["sha256"])


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--input", required=True, type=Path)
    parser.add_argument("--runtime-notices", required=True, type=Path)
    parser.add_argument("--out", required=True, type=Path)
    group = parser.add_mutually_exclusive_group(required=True)
    group.add_argument("--debug-keystore", type=Path, help="Dedicated QA only")
    group.add_argument("--personal-preview", action="store_true", help="Unsigned preview only")
    opt = parser.parse_args()
    check(not opt.debug_keystore or opt.debug_keystore.name == "debug.keystore", "QA keystore only")
    check(opt.out.suffix == ".apk" and not opt.out.exists() and not opt.out.with_suffix(".json").exists(),
          "Choose a fresh APK and JSON output path")
    opt.out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=opt.out.parent) as td:
        build(opt, Path(td))


if __name__ == "__main__":
    main()
