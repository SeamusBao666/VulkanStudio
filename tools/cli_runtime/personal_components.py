"""Offline personal ARM64 Codex Runtime. Build only unsigned APKs. Verify before and after separate signing.

Python 3.11+, JAVA_HOME, ANDROID_HOME with build-tools 36.0.0, platform 36 and NDK r27c.
  python -B tools/cli_runtime/personal_components.py build --input CLI_DEBS --source SOURCE_OUT \
      --tools-cache TOOLS_INPUT --notices runtime-notices.zip --out NEW_OUTPUT_DIR
  python -B tools/cli_runtime/personal_components.py verify RUNTIME.apk [--signed]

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
from toolpack import CREDITS_SHA256, NEEDS

CERT = "211ecb751f783e8928a21ea3c1e07b1efbbe6ede53530bb5268dbef46db6d67c"
PROVENANCE = "51e58262c0a7a443cc5cf326e3ebda92cb9b2559f354b4d3c80f19ce3af30b31"
NOTICES = "83e9f436504b44716501818d27f11d54ad66a9046fb493c6c9f51688600bfc23"
VERSION = 15
PROTOCOL = 3
PAYLOAD = "4eb70e8befe9f168fe601947ec9af5421025e6f25320ef15e54bd8129c8409ff"


def verify(path, signed):
    package = DEFAULT + ".runtime"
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
        check(payload.hexdigest() == PAYLOAD, "Different runtime APK content")
        record = json.loads(apk.read("assets/runtime/MANIFEST.json"))
        check((record["package"], record["version"], record["protocol"]) == (package, VERSION, PROTOCOL),
              "Package identity mismatch")
        check(record["host"] == DEFAULT and record["provenanceSha256"] == PROVENANCE
              and record["tools"]["rg"] is True and "optionalTools" not in record,
              "Runtime contract mismatch")
        check(hashlib.sha256(apk.read("assets/runtime/runtime-notices.zip")).hexdigest()
              == record["noticesSha256"] == NOTICES, "Runtime notices mismatch")
        check(hashlib.sha256(apk.read("assets/tools/NOTICE.txt")).hexdigest()
              == record["search"]["noticesSha256"] == CREDITS_SHA256, "Search tool notices mismatch")
    rows = audit(path)
    check({r["file"] for r in rows} == set(record["native"]) and
          all(r["aligned"] and r["sha256"] == record["native"][r["file"]]["sha256"] for r in rows),
          "ELF mismatch")
    needs = {Path(r["file"]).name: r["needs"] for r in rows}
    check(all(needs.get(k) == expected for k, expected in NEEDS.items()), "Missing or invalid search tools")
    print(package, VERSION, PROTOCOL, "signed" if signed else "unsigned", path.stat().st_size, digest(path))


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    commands = parser.add_subparsers(dest="action", required=True)
    build = commands.add_parser("build")
    for name in ("input", "source", "tools-cache", "notices", "out"):
        build.add_argument("--" + name, type=Path, required=True)
    verify_cmd = commands.add_parser("verify")
    verify_cmd.add_argument("runtime", type=Path)
    verify_cmd.add_argument("--signed", action="store_true", help="Require the public personal certificate")
    args = parser.parse_args()
    if args.action == "build":
        runtime = args.out / f"VicoFun-Runtime-{VERSION}-ARM64.apk"
        check(not runtime.exists() and not runtime.with_suffix(".json").exists(), "Choose fresh output paths")
        run(sys.executable, "-B", HERE / "pack.py", "--host", DEFAULT, "--package", DEFAULT + ".runtime",
            "--version", str(VERSION), "--personal-preview", "--source", args.source, "--input", args.input,
            "--tools-cache", args.tools_cache, "--reviewed-provenance-sha256", PROVENANCE,
            "--notices", args.notices, "--reviewed-notices-sha256", NOTICES, "--out", runtime)
        verify(runtime, False)
    else:
        verify(args.runtime, args.signed)


if __name__ == "__main__":
    main()
