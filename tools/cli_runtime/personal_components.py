"""Offline personal ARM64 pair. Build only unsigned APKs. Verify before and after separate signing.

Python 3.11+, JAVA_HOME, ANDROID_HOME with build-tools 36.0.0, platform 36 and NDK r27c.
  python -B tools/cli_runtime/personal_components.py build --input CLI_DEBS --source SOURCE_OUT \
      --tools-cache TOOLS_INPUT --notices runtime-notices.zip --out NEW_OUTPUT_DIR
  python -B tools/cli_runtime/personal_components.py verify RUNTIME.apk TOOLS.apk [--signed]

Use the inputs in README.md and TOOLS.md. No signing stores, QA APKs or network are used.
The payload pins cover every member including the compiled Android manifests, classes.dex,
the provenance, ELF files and all notices. They exclude ZIP timestamps and APK signatures.
Review any change to code, compiler or dependency inputs before updating these release pins.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import zipfile

from pack import DEFAULT, EXT, HERE, check, digest, run
from check_layout import audit

CERT = "211ecb751f783e8928a21ea3c1e07b1efbbe6ede53530bb5268dbef46db6d67c"
PROVENANCE = "51e58262c0a7a443cc5cf326e3ebda92cb9b2559f354b4d3c80f19ce3af30b31"
NOTICES = "83e9f436504b44716501818d27f11d54ad66a9046fb493c6c9f51688600bfc23"
TOOLS_NOTICE = "8d862b0ba791c876c1170be84e6e49d2d93c04b5ee2298504d93575b2c029b75"
PAYLOAD = {
    "runtime": (14, 3, "6154361793bf2b90206ff4b46497aa69f5ed2f3c8bfe029b35ff7477e9b41741"),
    "tools": (1, 1, "bdef9ea866aa25b494f6c65aaa23e91c9433b5a6c6d154fdc55dc9f8a11d3a24"),
}


def verify(path, component, signed):
    version, protocol, pin = PAYLOAD[component]
    package = DEFAULT + "." + component
    runtime = component == "runtime"
    bt = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0"
    java = Path(os.environ["JAVA_HOME"]) / "bin" / ("java" + EXT)
    run(bt / ("zipalign" + EXT), "-c", "-P", "16", "4", path)
    signer = subprocess.run([java, "-jar", bt / "lib/apksigner.jar", "verify", "--print-certs", path],
                            capture_output=True)
    if signed:
        certs = re.findall(rb"Signer #\d+ certificate SHA-256 digest: ([a-f0-9]+)", signer.stdout)
        check(signer.returncode == 0 and certs == [CERT.encode()], "Expected only the personal certificate")
    else:
        check(signer.returncode != 0 and b"Missing META-INF/MANIFEST.MF" in signer.stdout + signer.stderr,
              "Expected an unsigned APK")

    with zipfile.ZipFile(path) as apk:
        keys = apk.namelist()
        check(len(keys) == len(set(keys)) and len(keys) <= 20, "Unexpected member list")
        payload = hashlib.sha256()
        for name in sorted(keys):
            if signed and re.fullmatch(r"META-INF/(?:MANIFEST\.MF|[\w-]+\.(?:SF|RSA|EC|DSA))", name):
                continue
            with apk.open(name) as stream:
                payload.update(name.encode() + b"\0" + hashlib.file_digest(stream, "sha256").digest())
        check(payload.hexdigest() == pin, "Different " + component + " APK content")
        base = "assets/" + component + "/"
        record = json.loads(apk.read(base + "MANIFEST.json"))
        check((record["package"], record["version"], record["protocol"]) == (package, version, protocol),
              "Package identity mismatch")
        if runtime:
            check(record["host"] == DEFAULT and record["provenanceSha256"] == PROVENANCE
                  and record["optionalTools"] == dict(package=DEFAULT + ".tools", minVersion=1,
                                                      protocol=1, commands=["rg"]), "Runtime contract mismatch")
            label, notice = "runtime-notices.zip", NOTICES
        else:
            label, notice = "NOTICE.txt", TOOLS_NOTICE
        check(hashlib.sha256(apk.read(base + label)).hexdigest() == record["noticesSha256"] == notice,
              "Notices mismatch")
    rows = audit(path)
    check({r["file"] for r in rows} == set(record["native"]) and
          all(r["aligned"] and r["sha256"] == record["native"][r["file"]]["sha256"] for r in rows),
          "ELF mismatch")
    print(package, version, protocol, "signed" if signed else "unsigned", path.stat().st_size, digest(path))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="action", required=True)
    build = commands.add_parser("build")
    for name in ("input", "source", "tools-cache", "notices", "out"):
        build.add_argument("--" + name, type=Path, required=True)
    verify_cmd = commands.add_parser("verify")
    verify_cmd.add_argument("runtime", type=Path)
    verify_cmd.add_argument("tools", type=Path)
    verify_cmd.add_argument("--signed", action="store_true", help="Require the public personal certificate")
    args = parser.parse_args()
    if args.action == "build":
        runtime = args.out / "VicoFun-Runtime-14-ARM64.apk"
        tools = args.out / "VicoFun-Tools-1-ARM64.apk"
        check(not any(p.exists() for apk in (runtime, tools) for p in (apk, apk.with_suffix(".json"))),
              "Choose fresh output paths")
        run(sys.executable, "-B", HERE / "toolpack.py", "--input", args.tools_cache, "--runtime-notices",
            args.notices, "--personal-preview", "--out", tools)
        run(sys.executable, "-B", HERE / "pack.py", "--host", DEFAULT, "--package", DEFAULT + ".runtime",
            "--version", "14", "--personal-preview", "--source", args.source, "--input", args.input,
            "--reviewed-provenance-sha256", PROVENANCE, "--notices", args.notices,
            "--reviewed-notices-sha256", NOTICES, "--out", runtime)
        signed = False
    else:
        runtime, tools, signed = args.runtime, args.tools, args.signed
    verify(runtime, "runtime", signed)
    verify(tools, "tools", signed)


if __name__ == "__main__":
    main()
