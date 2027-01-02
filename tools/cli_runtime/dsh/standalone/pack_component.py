"""Internal offline QA92 DSH Runtime. Two pinned ABIs, a fixed service and a debug signer only."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
TOOLS = HERE.parents[1]
LAB = TOOLS.parents[2] / "qa92-check"
sys.path.insert(0, str(TOOLS))
from pack import EXT, HOST_OS, align_and_sign, check, digest, run

HOST = "dev.vklab.lab.cliproof"
PKG = HOST + ".dsh"
CERT = "5d14d1c99bd518656859b142942bc1e5ce20c033353b3806682ea501cd092b75"
# Original Bionic library names, SHA-256 values and package provenance are pinned together.
NATIVE = {
    "arm64-v8a": ("aarch64", "aarch64", "3d51ceef427e2752b713c7f48f17d1d1113d590fe4f648cea8a8588587423624"),
    "x86_64": ("x86_64", "x86-64", "df4572695fc7183a254f6b09ebadfdbda16a24857c82f6be34551eae6e5a2032"),
}
ASSETS = {
    "sdk.zip": "0b7a19539e6cff8d91fd136bd4fbb816b0a77decaebdc984fa3bfad9a6d5f7de",
    "sdk.mjs": "c5b2e0e7aba9a04081cc5295667e0fb265f2ec7fae77954847961b78d1ecb6b6",
}
MANIFEST = f"""<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="{PKG}" android:versionCode="1" android:versionName="0.4.0-rc.2-qa1">
    <uses-sdk android:minSdkVersion="34" android:targetSdkVersion="36"/>
    <permission android:name="{PKG}.BIND" android:protectionLevel="signature"/>
    <uses-permission android:name="android.permission.INTERNET"/>
    <queries><package android:name="{HOST}"/></queries>
    <application android:label="VicoFun · DSH QA" android:extractNativeLibs="true"
                 android:allowBackup="false" android:debuggable="false">
        <activity android:name=".DshService$Open" android:exported="true" android:permission="{PKG}.BIND"/>
        <service android:name=".DshService" android:exported="true" android:permission="{PKG}.BIND"/>
    </application>
</manifest>
"""


def build(abi, temp, out):
    target, machine, pin = NATIVE[abi]
    native = LAB / "native" / abi
    manifest = native.with_suffix(".json")
    check(digest(manifest) == pin, "Unknown Bionic library manifest")
    provenance = json.loads(manifest.read_bytes())
    hashes = {name: meta["sha256"] for name, meta in provenance["elf"].items()}
    check(provenance["abi"] == abi and len(hashes) == 10 and "libvfnode.so" in hashes and
          set(hashes) == {p.name for p in native.iterdir()}, "Unexpected Node package")
    for name, expected in hashes.items():
        check(digest(native / name) == expected, name)
    for name, expected in ASSETS.items():
        check(digest(LAB / "sdk" / name) == expected, name)

    sdk = Path(os.environ["ANDROID_HOME"])
    java = Path(os.environ["JAVA_HOME"]) / "bin"
    bt = sdk / "build-tools/36.0.0"
    android = sdk / "platforms/android-36/android.jar"
    llvm = sdk / "ndk/27.2.12479018/toolchains/llvm/prebuilt" / HOST_OS / "bin"
    keystore = LAB.parents[1] / "Experiments/CodeMode-f866e58/test-home/debug.keystore"
    source = HERE / "DshService.java"
    supervisor = TOOLS / "supervisor.c"
    check("VF_DSH" in supervisor.read_text(encoding="utf8"), "Missing DSH supervisor mode")
    classes = temp / "classes"
    classes.mkdir()
    run(java / ("javac" + EXT), "--release", "17", "-encoding", "UTF-8", "-proc:none",
        "-cp", android, "-d", classes, source)
    run(java / ("java" + EXT), "-cp", bt / "lib/d8.jar", "com.android.tools.r8.D8",
        "--lib", android, "--min-api", "34", "--output", classes, *sorted(classes.rglob("*.class")))
    runner = temp / "libvfrun.so"
    run(llvm / ("clang" + EXT), f"--target={target}-linux-android34", "-DVF_DSH=1", "-Os",
        "-Wall", "-Wextra", "-Werror", "-fPIE", "-pie", "-Wl,-z,relro,-z,now,-z,max-page-size=16384",
        "-s", supervisor, "-o", runner)
    xml = temp / "AndroidManifest.xml"
    xml.write_text(MANIFEST, encoding="utf8")
    raw = temp / "base.apk"
    run(bt / ("aapt2" + EXT), "link", "--manifest", xml, "-I", android, "-o", raw)
    hashes[runner.name] = digest(runner)
    entries = {"assets/" + k: v for k, v in ASSETS.items()}
    entries["classes.dex"] = digest(classes / "classes.dex")
    with zipfile.ZipFile(raw, "a", zipfile.ZIP_DEFLATED, compresslevel=6) as apk:
        apk.write(classes / "classes.dex", "classes.dex")
        for name in ASSETS:
            apk.write(LAB / "sdk" / name, "assets/" + name, compress_type=zipfile.ZIP_STORED)
        for name, expected in sorted(hashes.items()):
            path = runner if name == runner.name else native / name
            info = subprocess.check_output([llvm / ("llvm-readelf" + EXT), "-hlW", path], text=True)
            loads = [line.split() for line in info.splitlines() if line.lstrip().startswith("LOAD ")]
            check(machine in info.lower() and loads and all(
                int(row[-1], 16) >= 16384 and (int(row[1], 16) - int(row[2], 16)) % 16384 == 0
                for row in loads), "Unexpected ABI or ELF alignment for " + name)
            key = f"lib/{abi}/{name}"
            apk.write(path, key)
            entries[key] = expected

    artifact = align_and_sign(raw, keystore, bt, java)
    result = subprocess.check_output([java / ("java" + EXT), "-jar", bt / "lib/apksigner.jar",
                                      "verify", "--verbose", "--print-certs", artifact], text=True)
    schemes = [line for line in result.splitlines() if
               line.startswith(("Verified using v2 scheme", "Verified using v3 scheme")) and line.endswith(": true")]
    check("Number of signers: 1" in result and "certificate SHA-256 digest: " + CERT in result and
          schemes, "QA identity mismatch: " + result)
    with zipfile.ZipFile(artifact) as apk:
        check(len(apk.namelist()) == len(set(apk.namelist())), "Duplicate APK entry")
        for name, expected in entries.items():
            with apk.open(name) as f:
                check(hashlib.file_digest(f, "sha256").hexdigest() == expected, name)
    report = dict(package=PKG, versionCode=1, minSdk=34, targetSdk=36, abi=abi, certificate=CERT, schemes=schemes,
                  bytes=artifact.stat().st_size, sha256=digest(artifact), entries=entries,
                  nativeManifest=pin, sources={p.name: digest(p) for p in (source, supervisor, Path(__file__))})
    receipt = out.with_suffix(".json")
    if out.exists() or receipt.exists():
        check(out.is_file() and receipt.is_file() and not receipt.is_symlink() and
              json.loads(receipt.read_bytes())["sha256"] == digest(out), "Not a previous QA92 build")
    record = temp / "report.json"
    record.write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")
    artifact.replace(out)
    record.replace(receipt)
    print(out, report["bytes"], report["sha256"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--abi", choices=NATIVE, required=True)
    args = parser.parse_args()
    folder = LAB / "component"
    folder.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=folder) as stage:
        build(args.abi, Path(stage), folder / (args.abi + ".apk"))
