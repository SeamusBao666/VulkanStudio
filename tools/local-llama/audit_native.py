"""Read-only Android native audit for the VicoFun local profile (Python 3.11+).

Set ANDROID_HOME or pass --sdk. Run with -I -B on one APK/AAB or on a
same-build pair. No signing, extraction, bundle generation or device access.
A bundle's ZIP offsets are not those of the APKs later produced from it.
"""
import argparse
import hashlib
import json
import os
import re
import struct
import subprocess
import sys
import zipfile
from pathlib import Path

HERE = Path(__file__).resolve().parent
PAGE = 16 * 1024
ENGINE = "libvicollm.so"
NOTICE = "LocalLlama-NOTICES.txt"
SYSTEM = {"libandroid.so", "libc.so", "libdl.so", "liblog.so", "libm.so", "libvulkan.so"}
JNI = {"Open", "Load", "Phase", "Complete", "Cancel", "Close"}
MACHINES = {"arm64-v8a": 183, "x86_64": 62}
NDK = "27.2.12479018"


def require(condition, message):
    if not condition:
        raise ValueError(message)


def digest(stream):
    return hashlib.file_digest(stream, "sha256").hexdigest()


def tool(args, data=None):
    result = subprocess.run(args, input=data, stdout=subprocess.PIPE, stderr=subprocess.PIPE)
    require(result.returncode == 0, f"{Path(args[0]).name} failed: {result.stderr[:300]!r}")
    return result.stdout.decode("utf-8", "replace")


def sdk_tool(sdk, name):
    suffix = ".exe" if os.name == "nt" else ""
    if name == "llvm-readelf":
        host = {"win32": "windows-x86_64", "linux": "linux-x86_64", "darwin": "darwin-x86_64"}[sys.platform]
        path = sdk / "ndk" / NDK / "toolchains/llvm/prebuilt" / host / "bin" / (name + suffix)
        require(path.is_file(), f"Install NDK {NDK} or set --sdk")
        return path
    paths = [p for p in (sdk / "build-tools").glob("*/" + name + suffix)
             if re.fullmatch(r"\d+\.\d+\.\d+", p.parent.name)]
    require(paths, "Set --sdk or ANDROID_HOME to an Android SDK with build-tools >= 35")
    return max(paths, key=lambda p: tuple(map(int, p.parent.name.split("."))))


def fields(data):
    # Read only the wire types in bundletool config.proto and AAPT2 Resources.proto.
    i = 0

    def varint():
        nonlocal i
        value = 0
        for shift in range(0, 70, 7):
            require(i < len(data), "Truncated protobuf")
            byte = data[i]
            i += 1
            value |= (byte & 127) << shift
            if byte < 128:
                return value
        raise ValueError("Invalid protobuf varint")

    result = {}
    while i < len(data):
        key = varint()
        n, wire = key >> 3, key & 7
        require(n and wire in (0, 1, 2, 5), "Unknown protobuf field type")
        if wire == 0:
            value = varint()
        else:
            size = varint() if wire == 2 else (8 if wire == 1 else 4)
            require(i + size <= len(data), "Truncated protobuf field")
            value = data[i:i + size]
            i += size
        result.setdefault(n, []).append(value)
    return result


def one(message, number, default=b""):
    items = message.get(number, [default])
    require(len(items) == 1, f"Ambiguous protobuf field {number}")
    return items[0]


def bundle_info(z):
    # https://github.com/google/bundletool/blob/master/src/main/proto/config.proto
    config = fields(z.read("BundleConfig.pb"))
    optimizations = fields(one(config, 2))
    require(2 in optimizations, "Bundle does not declare its native packaging policy")
    policy = fields(one(optimizations, 2))
    alignment = {0: "UNSPECIFIED", 1: "4K", 2: "16K", 3: "64K"}.get(one(policy, 2, 0), "UNKNOWN")

    def element(node):
        return fields(one(fields(node), 1))

    def value(attribute):
        # AAPT2 can omit the raw spelling when it emits a compiled primitive.
        primitive = fields(one(fields(one(attribute, 6)), 7))
        if 8 in primitive:
            return "true" if one(primitive, 8) else "false"
        for tag in (6, 7):
            if tag in primitive:
                return str(one(primitive, tag))
        return one(attribute, 3).decode()

    def attributes(elem):
        attrs = (fields(a) for a in elem.get(4, []))
        return {one(a, 2).decode(): value(a) for a in attrs}

    manifest = element(z.read("base/manifest/AndroidManifest.xml"))
    nodes = [element(child) for child in manifest.get(5, [])]
    app = attributes(next(node for node in nodes if one(node, 3) == b"application"))
    versions = attributes(next(node for node in nodes if one(node, 3) == b"uses-sdk"))
    return dict(package=attributes(manifest)["package"], min_sdk=versions["minSdkVersion"],
                target_sdk=versions["targetSdkVersion"], extract=app.get("extractNativeLibs", "default"),
                bundletool=one(fields(one(config, 1)), 2).decode(),
                uncompress_native=bool(one(policy, 1, 0)), alignment=alignment)


def apk_info(path, sdk):
    zipalign = sdk_tool(sdk, "zipalign")
    tool([zipalign, "-c", "-P", "16", "4", path])
    xml = tool([sdk_tool(sdk, "aapt2"), "dump", "xmltree", path, "--file", "AndroidManifest.xml"])

    def attr(name, default=None):
        match = re.search(r'(?:\s|:)' + name + r'(?:\(0x[0-9a-f]+\))?="?([^"\s]+)', xml)
        require(match or default is not None, f"Missing {name} in manifest")
        return match[1] if match else default

    return dict(package=attr("package"), min_sdk=attr("minSdkVersion"), target_sdk=attr("targetSdkVersion"),
                extract=attr("extractNativeLibs", "default"), zipalign_16k=zipalign.parent.name)


def data_offset(raw, entry):
    raw.seek(entry.header_offset)
    header = raw.read(30)
    require(header[:4] == b"PK\x03\x04", "Missing ZIP local file header")
    return entry.header_offset + 30 + sum(struct.unpack_from("<HH", header, 26))


def read_at(stream, position, size):
    stream.seek(position)
    data = stream.read(size)
    require(len(data) == size, "Truncated ELF section")
    return data


def elf(stream, entry, abi):
    header = read_at(stream, 0, 64)
    require(header[:6] == b"\x7fELF\x02\x01", "Expected ELF64 little endian")
    kind, machine = struct.unpack_from("<HH", header, 16)
    require(kind == 3 and machine == MACHINES[abi], f"Expected ET_DYN for {abi}, got {kind}/{machine}")
    start = struct.unpack_from("<Q", header, 32)[0]
    stride, count = struct.unpack_from("<HH", header, 54)
    require(stride == 56 and 0 < count < 1024, "Invalid program headers")
    headers = list(struct.iter_unpack("<IIQQQQQQ", read_at(stream, start, stride * count)))
    loads = [h for h in headers if h[0] == 1]
    require(loads, "No PT_LOAD")
    for _, _, offset, vaddr, _, size, memory, align in loads:
        require(align >= PAGE and align & (align - 1) == 0 and (offset - vaddr) % align == 0,
                f"PT_LOAD offset={offset:#x}, VA={vaddr:#x}, alignment={align:#x}")
        require(size <= memory and offset + size <= entry.file_size, "PT_LOAD extends outside the file")
    dynamic = next(h for h in headers if h[0] == 2)
    require(dynamic[5] <= 1 << 20, "Oversized PT_DYNAMIC")
    tags = []
    for tag, value in struct.iter_unpack("<QQ", read_at(stream, dynamic[2], dynamic[5])):
        if tag == 0:
            break
        tags.append((tag, value))
    addresses = dict(tags)
    table, length = addresses[5], addresses[10]
    segment = next(h for h in loads if h[3] <= table and table + length <= h[3] + h[5])
    base = segment[2] + table - segment[3]
    strings = {}
    for key, value in sorted(tags, key=lambda row: row[1]):
        if key not in (1, 14, 15, 29):
            continue
        require(value < length, "Invalid dynamic string offset")
        raw = read_at(stream, base + value, min(512, length - value))
        require(b"\0" in raw, "Missing dynamic string terminator")
        strings.setdefault(key, []).append(raw.split(b"\0", 1)[0].decode())
    return dict(machine=machine, loads=len(loads), min_align=min(h[7] for h in loads),
                needed=sorted(strings.get(1, [])), soname=strings.get(14, [None])[0],
                runpath=strings.get(15, []) + strings.get(29, []))


def check_notices(z, prefix, abi, names, with_engine):
    root = prefix + "assets/"
    required = ["licenses/" + p for p in (
        "NATIVE-COMPONENTS.md", "LLVM.txt", "OpenXR.txt", "libffi.txt", "libxml2.txt",
        "libcxx.txt", "libiconv-COPYING.LIB.txt", "zlib.txt", "zstd-LICENSE.txt",
        "sources/libiconv-1.19.1.tgz", "sources/pack.py.txt", "Android-NDK-NOTICE.toolchain.txt")]
    if "libcodex_app_server.so" in names:
        required.extend(f"codex-licenses/{abi}/{item}" for item in ("LICENSE", "NOTICE", "notices.zip"))
    for item in required:
        require(z.getinfo(root + item).file_size > 0, f"Empty notice: {item}")
    require((root + NOTICE in z.namelist()) == with_engine,
            f"Missing {root + NOTICE}" if with_engine else "Unexpected engine notice in control build")
    if with_engine:
        text = z.read(root + NOTICE)
        require(text == (HERE / "notices" / NOTICE).read_bytes(), "Local notices differ from the source copy")
        return hashlib.sha256(text).hexdigest()
    return None


def inspect(path, args):
    bundle = path.suffix.lower() == ".aab"
    require(bundle or path.suffix.lower() == ".apk", "Expected .apk or .aab")
    prefix = "base/" if bundle else ""
    with path.open("rb") as raw, zipfile.ZipFile(path) as z:
        meta = bundle_info(z) if bundle else apk_info(path, args.sdk)
        items = z.infolist()
        require(len(items) == len(set(z.namelist())), "Duplicate ZIP entry")
        require(not any(i.filename.lower().endswith((".gguf", ".safetensors", ".litertlm"))
                        for i in items), "Unexpected packaged model")
        issues = []
        if meta["extract"] not in ("true", "default"):
            issues.append("Editor tools need extracted files in nativeLibraryDir")
        if bundle and meta["uncompress_native"]:
            if meta["alignment"] not in ("16K", "64K"):
                issues.append("Bundle requests uncompressed native libraries without >=16 KiB alignment")
            issues.append("Check generated APK extraction: VicoFun launches tools from nativeLibraryDir")
        libraries = {}
        entries = [i for i in items if i.filename.endswith(".so")]
        require(entries, "No native libraries")
        for entry in entries:
            location = entry.filename
            require(location.startswith(prefix + "lib/" + args.abi + "/"),
                    f"Unexpected ABI or module: {location}")
            name = location.split("/")[-1]
            require(location == f"{prefix}lib/{args.abi}/{name}", f"Invalid library path: {location}")
            require(name not in libraries, f"Duplicate native library: {name}")
            with z.open(entry) as stream:
                try:
                    row = elf(stream, entry, args.abi)
                except (KeyError, StopIteration, ValueError, struct.error) as exc:
                    raise ValueError(f"{location}: {exc or 'invalid ELF dynamic table'}") from exc
            with z.open(entry) as stream:
                row["sha256"] = digest(stream)
            row.update(bytes=entry.file_size, packed=entry.compress_size,
                       stored=entry.compress_type == zipfile.ZIP_STORED)
            if not bundle and row["stored"]:
                row["offset"] = data_offset(raw, entry)
                if row["offset"] % PAGE:
                    issues.append(f"{location}: ZIP payload is not aligned to 16 KiB")
            libraries[name] = row
        for name, row in libraries.items():
            missing = set(row["needed"]) - SYSTEM - set(libraries)
            if missing:
                issues.append(f"{name}: missing or unreviewed dependencies {sorted(missing)}")
        with_engine = not args.without_engine
        require((ENGINE in libraries) == with_engine,
                f"Missing {ENGINE}" if with_engine else "Unexpected engine in control build")
        if with_engine:
            require(args.abi == "arm64-v8a", "This engine requires ARM64")
            row = libraries[ENGINE]
            with args.engine.open("rb") as reference:
                require(digest(reference) == row["sha256"], "Engine differs from the reference library")
            require(not row["runpath"] and row["soname"] == ENGINE, "Unexpected engine search path or SONAME")
            require(set(row["needed"]) <= SYSTEM - {"libvulkan.so"}, "Unexpected CPU engine dependency")
            symbols = tool([sdk_tool(args.sdk, "llvm-readelf"), "--dyn-syms", "-W", "-"],
                           z.read(prefix + "lib/" + args.abi + "/" + ENGINE))
            exported = set(re.findall(r"FUNC\s+GLOBAL\s+DEFAULT\s+\d+\s+"
                                      r"Java_dev_vklab_lab_LocalLlama_native(\w+)", symbols))
            require(exported == JNI, f"Unexpected engine JNI exports: {sorted(exported)}")
            row["jni"] = sorted(exported)
        notice = check_notices(z, prefix, args.abi, libraries, with_engine)
        raw.seek(0)
        return dict(file=path.name, bytes=path.stat().st_size, sha256=digest(raw), abi=args.abi,
                    manifest=meta, notice_sha256=notice, libraries=libraries, issues=issues)


def summary(row):
    libs = row["libraries"]
    meta = row["manifest"]
    print(f'{row["file"]} {row["sha256"]} {row["bytes"]} bytes')
    print(f'  {meta["package"]} SDK {meta["min_sdk"]}/{meta["target_sdk"]} '
          f'extractNativeLibs={meta["extract"]}, {row["abi"]}, {len(libs)} ELF, '
          f'{sum(x["loads"] for x in libs.values())} PT_LOAD >= 16 KiB')
    if "bundletool" in meta:
        print(f'  BundleConfig {meta["bundletool"]}: uncompressNativeLibraries={meta["uncompress_native"]} '
              f'alignment={meta["alignment"]}; derived split APKs not checked')
    else:
        print(f'  zipalign {meta["zipalign_16k"]} -c -P 16 4 passed, '
              f'{sum(x["stored"] for x in libs.values())} stored native entries')
    if ENGINE in libs:
        print(f'  {ENGINE} {libs[ENGINE]["sha256"]}, {len(libs[ENGINE]["jni"])} JNI methods')
        print('  DT_NEEDED:', ", ".join(libs[ENGINE]["needed"]))
        print('  Engine notice:', row["notice_sha256"])
    for issue in row["issues"]:
        print("  FAIL:", issue)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("packages", type=Path, nargs="+")
    parser.add_argument("--sdk", type=Path, default=os.environ.get("ANDROID_HOME"))
    parser.add_argument("--engine", type=Path, default=HERE.parents[2] / "jniLibs/arm64-v8a" / ENGINE)
    parser.add_argument("--without-engine", action="store_true", help="Check a control build")
    parser.add_argument("--abi", choices=MACHINES, default="arm64-v8a")
    parser.add_argument("--json", action="store_true", help="Include every ELF digest and dependency")
    args = parser.parse_args()
    if not args.sdk:
        parser.error("Set ANDROID_HOME or pass --sdk")
    rows = []
    for package in args.packages:
        try:
            rows.append(inspect(package, args))
        except (OSError, ValueError, KeyError, TypeError, StopIteration, zipfile.BadZipFile, struct.error) as exc:
            print(f"FAIL: {package.name}: {exc or 'unexpected package structure'}", file=sys.stderr)
            return 1
    for row in rows[1:]:
        if any(row["manifest"][k] != rows[0]["manifest"][k] for k in ("package", "min_sdk", "target_sdk")):
            row["issues"].append("Manifest differs from first package")
        if {k: v["sha256"] for k, v in row["libraries"].items()} != {
                k: v["sha256"] for k, v in rows[0]["libraries"].items()}:
            row["issues"].append("Native files differ from first package")
    if args.json:
        print(json.dumps(rows, indent=2))
    else:
        for row in rows:
            summary(row)
    return int(any(row["issues"] for row in rows))


if __name__ == "__main__":
    sys.exit(main())
