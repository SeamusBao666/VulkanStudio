"""Pack a fixed DSH SDK v2 service. The personal path only emits an unsigned arm64 APK."""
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
SCRIPT = TOOLS.parents[1] / "app/src/cliProduct/assets/dsh/sdk.mjs"
sys.path.insert(0, str(TOOLS))
from pack import EXT, HOST_OS, align_and_sign, check, digest, run

HOST = "dev.vklab.lab"
QA_HOST = HOST + ".cliproof"
QA_CERT = "5d14d1c99bd518656859b142942bc1e5ce20c033353b3806682ea501cd092b75"
# Original Bionic library names, SHA-256 values and package provenance are pinned together.
NATIVE = {
    "arm64-v8a": ("aarch64", "aarch64", "3d51ceef427e2752b713c7f48f17d1d1113d590fe4f648cea8a8588587423624"),
    "x86_64": ("x86_64", "x86-64", "df4572695fc7183a254f6b09ebadfdbda16a24857c82f6be34551eae6e5a2032"),
}
PAYLOAD = "94d03e8689625954b75d936bbcf547f8a0ac8d0819aa1417ce94cd7b81c0df6e"
BOOT = "c5b2e0e7aba9a04081cc5295667e0fb265f2ec7fae77954847961b78d1ecb6b6"
NOTICES = {
    "arm64-v8a": ("dsh-notices.zip", "ded1135760d3ce70d8bb769b352c9e315260f58341e606d0e3f7937d773a7575"),
    "x86_64": ("dsh-notices-x86_64.zip", "089669ffcab173a6cbcb642812d7ef69cd7881fefc5d12500bcf7b2de5267f8d"),
}
MANIFEST = """<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="{pkg}" android:versionCode="2" android:versionName="0.4.0-rc.2.2">
    <uses-sdk android:minSdkVersion="34" android:targetSdkVersion="36"/>
    <permission android:name="{pkg}.BIND" android:protectionLevel="signature"/>
    <uses-permission android:name="android.permission.INTERNET"/>
    <queries><package android:name="{host}"/></queries>
    <application android:label="VicoFun · DeepSeek Harness{label}" android:extractNativeLibs="true"
                 android:allowBackup="false" android:debuggable="false">
        <activity android:name=".DshService$Open" android:exported="true" android:permission="{pkg}.BIND"/>
        <service android:name=".DshService" android:exported="true" android:permission="{pkg}.BIND"/>
    </application>
</manifest>
"""


def render_service(source, host, temp):
    text = source.read_text(encoding="utf8")
    for anchor in ("package " + HOST + ".dsh;", 'HOST="' + HOST + '"'):
        check(text.count(anchor) == 1, "Unexpected DSH host anchor")
        text = text.replace(anchor, anchor.replace(HOST, host))
    target = temp / "DshService.java"
    target.write_text(text, encoding="utf8", newline="\n")
    return target


def build(options, temp):
    abi, out = options.abi, options.out
    qa = options.variant == "qa"
    host = QA_HOST if qa else HOST
    pkg = host + ".dsh"
    target, machine, pin = NATIVE[abi]
    native = options.native / abi
    manifest = native.with_suffix(".json")
    check(digest(manifest) == pin, "Unknown Bionic library manifest")
    provenance = json.loads(manifest.read_bytes())
    hashes = {name: meta["sha256"] for name, meta in provenance["elf"].items()}
    check(provenance["abi"] == abi and len(hashes) == 10 and "libvfnode.so" in hashes and
          set(hashes) == {p.name for p in native.iterdir()}, "Unexpected Node package")
    for name, expected in hashes.items():
        check(digest(native / name) == expected, name)
    notice, notice_pin = NOTICES[abi]
    assets = {"sdk.zip": (options.assets / "sdk.zip", PAYLOAD), "sdk.mjs": (SCRIPT, BOOT),
              "dsh-notices.zip": (options.assets / notice, notice_pin)}
    for path, expected in assets.values():
        check(digest(path) == expected, "Unreviewed " + path.name)
    with zipfile.ZipFile(options.assets / notice) as z:
        index = json.loads(z.read("index.json"))
        check(index["native"]["abi"] == abi and index["native"]["elf"] == provenance["elf"] and
              len(index["javascript"]["packages"]) == 238, "Notices do not match the runtime")
    sdk = Path(os.environ["ANDROID_HOME"])
    java = Path(os.environ["JAVA_HOME"]) / "bin"
    bt = sdk / "build-tools/36.0.0"
    android = sdk / "platforms/android-36/android.jar"
    llvm = sdk / "ndk/27.2.12479018/toolchains/llvm/prebuilt" / HOST_OS / "bin"
    source = HERE / "DshService.java"
    generated = render_service(source, host, temp)
    bundle = HERE / "SdkBundle.java"
    check(PAYLOAD in bundle.read_text(encoding="utf8"), "SDK extractor pin mismatch")
    supervisor = TOOLS / "supervisor.c"
    check("VF_DSH" in supervisor.read_text(encoding="utf8"), "Missing DSH supervisor mode")
    classes = temp / "classes"
    classes.mkdir()
    run(java / ("javac" + EXT), "--release", "17", "-encoding", "UTF-8", "-proc:none",
        "-cp", android, "-d", classes, generated, bundle)
    run(java / ("java" + EXT), "-cp", bt / "lib/d8.jar", "com.android.tools.r8.D8",
        "--lib", android, "--min-api", "34", "--output", classes, *sorted(classes.rglob("*.class")))
    runner = temp / "libvfrun.so"
    run(llvm / ("clang" + EXT), f"--target={target}-linux-android34", "-DVF_DSH=1", "-Os",
        "-Wall", "-Wextra", "-Werror", "-fPIE", "-pie", "-Wl,-z,relro,-z,now,-z,max-page-size=16384",
        "-s", supervisor, "-o", runner)
    xml = temp / "AndroidManifest.xml"
    xml.write_text(MANIFEST.format(host=host, pkg=pkg, label=" QA" if qa else ""), encoding="utf8")
    raw = temp / "base.apk"
    run(bt / ("aapt2" + EXT), "link", "--manifest", xml, "-I", android, "-o", raw)
    hashes[runner.name] = digest(runner)
    entries = {"assets/" + k: v for k, (_, v) in assets.items()}
    entries["classes.dex"] = digest(classes / "classes.dex")
    with zipfile.ZipFile(raw, "a", zipfile.ZIP_DEFLATED, compresslevel=6) as apk:
        apk.write(classes / "classes.dex", "classes.dex")
        for name, (path, _) in assets.items():
            apk.write(path, "assets/" + name, compress_type=zipfile.ZIP_STORED)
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

    # Only the test package may pass a debug key. A production signing path is not accepted.
    artifact = align_and_sign(raw, options.debug_keystore if qa else None, bt, java)
    schemes = []
    if qa:
        result = subprocess.check_output([java / ("java" + EXT), "-jar", bt / "lib/apksigner.jar",
                                          "verify", "--verbose", "--print-certs", artifact], text=True)
        schemes = [line for line in result.splitlines() if
                   line.startswith(("Verified using v2 scheme", "Verified using v3 scheme")) and line.endswith(": true")]
        check("Number of signers: 1" in result and "certificate SHA-256 digest: " + QA_CERT in result and
              schemes, "Unexpected debug certificate")
    with zipfile.ZipFile(artifact) as apk:
        names = set(apk.namelist())
        check(len(apk.namelist()) == len(names), "Duplicate APK entry")
        extra = names - entries.keys() - {"AndroidManifest.xml", "resources.arsc"}
        check(all(qa and name.startswith("META-INF/") for name in extra), "Unexpected APK content")
        dex = apk.read("classes.dex")
        check(("L" + pkg.replace(".", "/") + "/DshService;").encode() in dex and
              (pkg + ".v1").encode() in dex and (pkg + ".BIND").encode() in dex, "Binder identity mismatch")
        if not qa:
            check(b"cliproof" not in dex and "cliproof".encode("utf-16le") not in apk.read("AndroidManifest.xml"),
                  "Test identity in personal APK")
        for name, expected in entries.items():
            with apk.open(name) as f:
                check(hashlib.file_digest(f, "sha256").hexdigest() == expected, name)
    report = dict(package=pkg, host=host, versionCode=2, minSdk=34, targetSdk=36, abi=abi,
                  certificate=QA_CERT if qa else None, schemes=schemes,
                  bytes=artifact.stat().st_size, sha256=digest(artifact), entries=entries,
                  manifest=digest(xml), renderedService=digest(generated),
                  nativeManifest=pin, sources={p.name: digest(p) for p in (source, bundle, supervisor, Path(__file__))})
    record = temp / "report.json"
    record.write_text(json.dumps(report, indent=2) + "\n", encoding="utf8")
    # Both staged files live on the output filesystem. Do not replace existing builds.
    out.hardlink_to(artifact)
    out.with_suffix(".json").hardlink_to(record)
    print(out, report["bytes"], report["sha256"], flush=True)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__, allow_abbrev=False)
    parser.add_argument("--variant", choices=["personal", "qa"], required=True)
    parser.add_argument("--abi", choices=NATIVE, required=True)
    parser.add_argument("--native", type=Path, required=True)
    parser.add_argument("--assets", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    parser.add_argument("--debug-keystore", type=Path)
    args = parser.parse_args()
    if args.variant == "personal":
        check(args.abi == "arm64-v8a" and args.debug_keystore is None, "Personal builds are unsigned ARM64 only")
    else:
        check(args.debug_keystore and args.debug_keystore.name == "debug.keystore",
              "The QA variant requires its existing debug.keystore")
    check(args.out.suffix == ".apk" and not args.out.exists() and not args.out.with_suffix(".json").exists(),
          "Provide an unused .apk output path")
    args.out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.out.parent) as stage:
        build(args, Path(stage))
