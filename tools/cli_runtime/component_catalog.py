"""Build the private host's offline component inventory from *already signed* APKs.

Use --runtime/--dsh for ARM64. A QA host may pass just --dsh for x86_64.
No keystore, signing, publishing, asset URL or network is involved.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile
import zipfile

# Minimum reviewed component version, wire protocol, native entry point.
SPECS = {"runtime": (15, 3, "libcodex.so"),
         "dsh": (2, 1, "libvfnode.so")}
MACHINE = {"arm64-v8a": 183, "x86_64": 62}


def require(value, message):
    if not value:
        raise ValueError(message)


def output(*argv):
    return subprocess.check_output(argv, timeout=120, encoding="utf8", errors="replace")


def read_apk(kind, apk, args):
    minimum, protocol, runner = SPECS[kind]
    size = apk.stat().st_size
    require(apk.is_file() and 0 < size <= 2_000_000_000, "Invalid size")
    before = apk.stat().st_mtime_ns
    java = Path(os.environ["JAVA_HOME"]) / "bin/java"
    report = output(java, "-jar", args.build_tools / "lib/apksigner.jar",
                    "verify", "--verbose", "--print-certs", apk)
    certs = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([a-f0-9]{64})$", report, re.M)
    require(certs == [args.signer] and re.search(r"^Number of signers: 1$", report, re.M)
            and re.search(r"^Verified using v[23] scheme .*: true$", report, re.M), "Wrong signer or scheme")
    aapt = args.build_tools / ("aapt2.exe" if os.name == "nt" else "aapt2")
    manifest = output(aapt, "dump", "badging", apk)
    info = re.search(r"^package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", manifest, re.M)
    target = re.search(r"^targetSdkVersion:'(\d+)'", manifest, re.M)
    require(info and target and int(target[1]) >= 36 and "application-debuggable" not in manifest,
            "Missing release manifest or unsupported target")
    package, code, version = info[1], int(info[2]), info[3]
    require(package == args.host + "." + kind and minimum <= code <= 2_100_000_000
            and re.fullmatch(r"[0-9A-Za-z][0-9A-Za-z._+-]{0,63}", version), "Unexpected package or version")
    require(kind != "dsh" or code == 2, "Only the reviewed DSH v2 protocol is supported by this host")
    require(kind == "dsh" or args.abi == "arm64-v8a", "Only DSH has a QA x86_64 build")
    with zipfile.ZipFile(apk) as archive:
        names = archive.namelist()
        require(len(names) == len(set(names)) and "lib/" + args.abi + "/" + runner in names,
                "Duplicate entry or missing runner")
        if kind == "runtime":
            for file in ("lib/arm64-v8a/libvfrg.so", "lib/arm64-v8a/libpcre2-8.so", "assets/tools/NOTICE.txt"):
                require(file in names and archive.getinfo(file).file_size > 0, "Missing runtime entry: " + file)
        for entry in archive.infolist():
            if entry.is_dir() or not entry.filename.startswith("lib/"):
                continue
            parts = entry.filename.split("/")
            require(len(parts) == 3 and parts[1] == args.abi, "Unexpected ABI directory")
            with archive.open(entry) as native:
                header = native.read(20)
            require(len(header) == 20 and header.startswith(b"\x7fELF\x02\x01")
                    and int.from_bytes(header[18:20], "little") == MACHINE[args.abi], "Wrong ELF")
    with apk.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    require(apk.stat().st_size == size and apk.stat().st_mtime_ns == before, "APK changed during verification")
    return dict(id=kind, packageName=package, versionCode=code, versionName=version,
                signerSha256=certs[0], abi=args.abi, size=size, sha256=digest, protocol=protocol)


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--host", required=True)
    cli.add_argument("--abi", choices=MACHINE, required=True)
    cli.add_argument("--signer", required=True, type=str.lower, help="Expected host certificate SHA-256 (hex)")
    cli.add_argument("--build-tools", type=Path)
    for kind in SPECS:
        cli.add_argument("--" + kind, type=Path)
    cli.add_argument("--out", type=Path, required=True)
    args = cli.parse_args()
    if not args.build_tools:
        sdk = os.getenv("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"]
        args.build_tools = Path(sdk) / "build-tools/36.0.0"
    require(re.fullmatch(r"[a-zA-Z]\w*(?:\.[a-zA-Z]\w*)+", args.host, re.ASCII)
            and re.fullmatch(r"[a-f0-9]{64}", args.signer), "Invalid host or certificate digest")
    require(args.out.name == "vicofun-components.json", "Use a dedicated vicofun-components.json asset")
    rows = [read_apk(k, getattr(args, k), args) for k in SPECS if getattr(args, k)]
    require(rows and (args.host != "dev.vklab.lab" or len(rows) == len(SPECS)),
            "Supply both runtime and DSH for a personal build, or at least one APK for QA")
    data = dict(schema=1, hostPackage=args.host, components=rows)
    args.out.parent.mkdir(parents=True, exist_ok=True)
    with tempfile.TemporaryDirectory(dir=args.out.parent) as temp:
        catalog = Path(temp) / args.out.name
        catalog.write_text(json.dumps(data, indent=2) + "\n", encoding="utf8")
        catalog.replace(args.out)
    print("Verified:", ", ".join(f"{r['id']} v{r['versionCode']} {r['abi']} {r['size']} B" for r in rows))


if __name__ == "__main__":
    main()
