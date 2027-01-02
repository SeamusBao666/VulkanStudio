"""Build the offline DSH + pi-ai SDK ZIP without running any package code.

Python 3.13, zlib 1.3.1 and cryptography. Use -B and keep assertions enabled.
--r3 points to the reviewed npm cache and Android install plan used by package_lock.py.
--tree points to the unpacked combined SDK. The only output is --out sdk.zip.
"""
import argparse
import hashlib
import io
import json
import os
from pathlib import Path
import re
import stat
import sys
import tempfile
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import package_lock

LOCK_SHA = "6ecfa6506aaf5a9b21906546f2eb552de201252b870dbeb7cbb25ce27bde1b2b"
PI_SHA = "c186736428f4bb0695edb706ef92382ae11b0c798e9a03a8eae2dd051edc4f14"
ZIP_SHA = "94d03e8689625954b75d936bbcf547f8a0ac8d0819aa1417ce94cd7b81c0df6e"
ROOT_JSON = b'{"private":true,"type":"module"}'
MAX_FILE = 1_298_153
MAX_PATH = 138
MAX_DEPTH = 11


def require(condition, message):
    if not condition:
        raise ValueError(message)


def signed_lock(r3):
    # package_lock uses assertions for its reviewed registry, signature and tarball checks.
    require(__debug__, "Python optimization disables signature input checks")
    for path, pin, pi in ((package_lock.MANIFEST, LOCK_SHA, False),
                          (package_lock.PI_MANIFEST, PI_SHA, True)):
        raw = path.read_bytes()
        require(hashlib.sha256(raw).hexdigest() == pin, "Changed " + path.name)
        require(package_lock.generate(r3.resolve(), pi) == raw, "Registry mismatch " + path.name)
    # pi-lock lists only new packages, but its SHA-256 covers all 238 install locations.
    return json.loads(raw)


def checked_stat(path):
    info = path.lstat()
    require(not stat.S_ISLNK(info.st_mode) and not (
        getattr(info, "st_file_attributes", 0) & stat.FILE_ATTRIBUTE_REPARSE_POINT), "Link or reparse point")
    return info


def collect(root, lock):
    root = root.absolute()
    for directory in (*reversed(root.parents), root):
        require(stat.S_ISDIR(checked_stat(directory).st_mode), "Invalid root")
    files = {}
    total = 0

    def visit(folder):
        nonlocal total
        entries = list(folder.iterdir())
        require(entries, "Empty directory")
        for path in entries:
            key = path.relative_to(root).as_posix()
            require(re.fullmatch(r"[a-zA-Z0-9_.$@+-]+", path.name)
                    and len(key) <= MAX_PATH and key.count("/") < MAX_DEPTH
                    and (key == "package.json" or key.split("/")[0] == "node_modules"), "Invalid path")
            info = checked_stat(path)
            if stat.S_ISDIR(info.st_mode):
                visit(path)
                continue
            require(stat.S_ISREG(info.st_mode) and info.st_nlink == 1, "Not a single regular file")
            total += info.st_size
            require(info.st_size <= MAX_FILE and total <= lock["bytes"] + len(ROOT_JSON)
                    and len(files) <= lock["files"] and key not in files, "SDK size or count")
            with path.open("rb") as stream:
                data = stream.read(MAX_FILE + 1)
            require(len(data) == info.st_size, "Changed size")
            require(path.suffix.lower() not in {".so", ".node", ".exe", ".apk", ".dll", ".dex", ".dylib", ".wasm"}
                    and not data.startswith((b"\x7fELF", b"\x00asm", b"dex\n")), "Executable payload")
            files[key] = data

    visit(root)
    require(files.get("package.json") == ROOT_JSON, "Root manifest mismatch")
    require(len(files) == lock["files"] + 1 and total == lock["bytes"] + len(ROOT_JSON), "Incomplete SDK")
    require(tree_sha(files, omit_root=True) == lock["tree"], "SDK tree mismatch")
    return files


def tree_sha(files, omit_root=False):
    tree = hashlib.sha256()
    for name, data in sorted(files.items()):
        if not (omit_root and name == "package.json"):
            tree.update(name.encode("ascii") + b"\0" + hashlib.sha256(data).digest())
    return tree.hexdigest()


def archive(files):
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", allowZip64=False) as z:
        for name, data in sorted(files.items()):
            entry = zipfile.ZipInfo(name, (2000, 1, 1, 0, 0, 0))
            entry.create_system = 3
            entry.external_attr = (stat.S_IFREG | 0o600) << 16
            z.writestr(entry, data, compress_type=zipfile.ZIP_DEFLATED, compresslevel=6)
    with zipfile.ZipFile(buf) as z:
        require(z.namelist() == sorted(files) and all(z.read(k) == v for k, v in files.items()),
                "ZIP round trip mismatch")
    return buf.getvalue()


def publish(output, data):
    require(hashlib.sha256(data).hexdigest() == ZIP_SHA, "ZIP mismatch, check Python and zlib versions")
    output.parent.mkdir(parents=True, exist_ok=True)
    if output.exists():
        info = checked_stat(output)
        require(stat.S_ISREG(info.st_mode) and info.st_size == len(data) and output.read_bytes() == data,
                "Refusing to overwrite a different output")
        return
    # Publish the verified bytes atomically without replacing a concurrently created file.
    with tempfile.TemporaryDirectory(dir=output.parent) as temp:
        staged = Path(temp) / "verified.zip"
        staged.write_bytes(data)
        require(staged.read_bytes() == data, "Staged ZIP mismatch")
        output.hardlink_to(staged)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--r3", type=Path, required=True)
    parser.add_argument("--tree", type=Path, required=True)
    parser.add_argument("--out", type=Path, required=True)
    args = parser.parse_args()
    lock = signed_lock(args.r3)
    files = collect(args.tree, lock)
    data = archive(files)
    publish(args.out, data)
    print(json.dumps(dict(version=lock["version"], files=len(files), bytes=sum(map(len, files.values())),
                          max_bytes=max(map(len, files.values())), max_path=max(map(len, files)),
                          max_segments=max(k.count("/") + 1 for k in files),
                          node_modules_sha256=lock["tree"], tree_sha256=tree_sha(files),
                          zip_bytes=len(data), zip_sha256=ZIP_SHA)))
