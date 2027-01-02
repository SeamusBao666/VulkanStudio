"""Build the DSH notice archive from reviewed local inputs. No network or package execution."""
import argparse
import hashlib
import io
from html import unescape
import re
import json
from pathlib import Path
from zipfile import ZipFile, ZipInfo, ZIP_DEFLATED

HERE = Path(__file__).resolve().parent
ASSETS = HERE.parents[3] / "app/src/cliProduct/assets/dsh"
LOCKS = {
    "lock.json": "6ecfa6506aaf5a9b21906546f2eb552de201252b870dbeb7cbb25ce27bde1b2b",
    "pi-lock.json": "c186736428f4bb0695edb706ef92382ae11b0c798e9a03a8eae2dd051edc4f14",
}
ABI = {
    "arm64-v8a": ("3d51ceef427e2752b713c7f48f17d1d1113d590fe4f648cea8a8588587423624",
                  "packages-arm64.json", "137a40e0ec3892e114fbb1e7b9f92759efaec7b7d489d82a4185b2be32359f7e"),
    "x86_64": ("df4572695fc7183a254f6b09ebadfdbda16a24857c82f6be34551eae6e5a2032",
               "packages-x86.json", "ef77e566edbf0d88e2c69b63b5c8bbc72aa3ecbcc1e8c952ae91e957cfd9eb7b"),
}
# Three packages in each monorepo use its common license. The AWS core package
# carries the exact upstream bytes. Do not mutate the reviewed npm install tree.
EXTRA = {
    "pi": (["@earendil-works/pi-" + part for part in ("ai", "schema", "telemetry")],
           "upstream/pi-1.12.0.txt", "4780a6e9d4b2213784027092b8f305d49059728495fab1ddb93f3c6fb8b283c7",
           "earendil-works/pi/v1.12.0/LICENSE"),
    "aws": (["@aws-sdk/" + part for part in ("credential-provider-http", "credential-provider-login", "nested-clients")],
            "node_modules/@aws-sdk/core/LICENSE", "edea91454b811f127fbdea3d86f378f6719bd372ed440abf82b232f6fca06c3d",
            "aws/aws-sdk-js-v3/v3.1200.0/LICENSE"),
    "data-uri": (["data-uri-to-buffer"], "node_modules/data-uri-to-buffer/README.md",
                 "a7cc4332acfa1f9b6530e01aac77fefe74f2efa32579215fddaa473013f9a25c",
                 "TooTallNate/node-data-uri-to-buffer/85cd8c854aefbf1bb636789d80364cfac8ea1583/README.md"),
    "negotiate": (["proxy-agent-negotiate"], "upstream/proxy-agent-negotiate-1.1.0.txt",
                  "626a58132caeca2cf0e9352eafbf5d3be47434fe86e2c3eb469d9780899b5052",
                  "TooTallNate/proxy-agents/1428e2994ed1b8344290732a1a22b088dae7169b/packages/negotiate/LICENSE"),
}


def check(ok, reason):
    if not ok:
        raise ValueError(reason)


def digest(data):
    return hashlib.sha256(data).hexdigest()


def pinned(path, expected):
    data = path.read_bytes()
    check(digest(data) == expected, f"Unreviewed input: {path.name}")
    return data


def document(texts, data, source):
    check(data.strip() and b"\0" not in data, f"Invalid text: {source}")
    data.decode("utf-8")
    key = "texts/" + digest(data) + ".txt"
    texts[key] = data
    return {"source": source, "file": key}


def javascript(root, texts):
    base, extension = [json.loads(pinned(ASSETS / name, pin)) for name, pin in LOCKS.items()]
    check((root / "package.json").read_bytes() == b'{"private":true,"type":"module"}', "SDK root")
    packages = {}
    for path, version, license_id, size, integrity in base["packages"] + extension["packages"]:
        key = "node_modules/" + path
        check(key not in packages, f"Duplicate package: {key}")
        packages[key] = dict(name=path.split("/node_modules/")[-1], version=version, license=license_id,
                             archive_bytes=size, integrity="sha512-" + integrity, notices=[])
    tree = hashlib.sha256()
    files = total = 0
    manifests = set()
    root_notices = set()
    modules = root / "node_modules"
    check(modules.is_dir() and not modules.is_symlink() and not modules.is_junction(), "SDK modules")
    for p in sorted(modules.rglob("*"), key=lambda p: p.relative_to(root).as_posix()):
        rel = p.relative_to(root).as_posix()
        check(not p.is_symlink() and not p.is_junction(), rel)
        if p.is_dir():
            continue
        check(p.is_file() and p.stat().st_size <= extension["bytes"], rel)
        data = p.read_bytes()
        tree.update(rel.encode() + b"\0" + hashlib.sha256(data).digest())
        files += 1
        total += len(data)
        # Always use the innermost locked package. A nested LICENSE does not
        # substitute for a missing parent license.
        owner = p.parent.relative_to(root).as_posix()
        sub = owner
        while sub not in packages:
            check("/" in sub, "Unowned file: " + rel)
            sub = sub.rsplit("/", 1)[0]
        item = packages[sub]
        if p.name == "package.json" and owner == sub:
            manifest = json.loads(data)
            check(all(manifest[k] == item[k] for k in ("name", "version", "license")), rel)
            manifests.add(sub)
        if any(word in p.name.lower() for word in ("license", "licence", "copyright", "copying", "notice")):
            item["notices"].append(document(texts, data, rel))
            if owner == sub:
                root_notices.add(sub)
    check((tree.hexdigest(), files, total) == (extension["tree"], extension["files"], extension["bytes"]),
          "SDK file set, size or digest changed")
    check(manifests == packages.keys() and len(packages) == 238, "Missing package manifest")
    missing = packages.keys() - root_notices
    check(missing == {"node_modules/" + name for names, *_ in EXTRA.values() for name in names},
          "Recheck upstream supplements")
    for names, file, sha, ref in EXTRA.values():
        path = (root if file.startswith("node_modules/") else HERE) / file
        entry = document(texts, pinned(path, sha), "https://raw.githubusercontent.com/" + ref)
        for name in names:
            packages["node_modules/" + name]["notices"].append(entry)
    return {"tree_sha256": extension["tree"], "files": files, "bytes": total, "packages": packages,
            "lock_sha256": LOCKS}


def native(root, abi, runtime, texts):
    pin, name, packages_pin = ABI[abi]
    spec = json.loads(pinned(root / (abi + ".json"), pin))
    # The two signed repository extracts use different outer key conventions.
    debs = {m["Package"] + ".deb": m for m in json.loads(pinned(root / name, packages_pin)).values()}
    elfs = spec["elf"]
    folder = root / abi
    check(spec["abi"] == abi and len(elfs) == 10 and set(elfs) == {p.name for p in folder.iterdir()},
          "Unexpected ELF file set")
    external = set()
    for lib, item in elfs.items():
        f = folder / lib
        check(f.is_file() and not f.is_symlink() and f.stat().st_size == item["bytes"], lib)
        with f.open("rb") as stream:
            check(hashlib.file_digest(stream, "sha256").hexdigest() == item["sha256"], lib)
        external.update(item["needs"])
    check(external - elfs.keys() == {"libc.so", "libdl.so", "libm.so"}, "Native dependency closure")
    check({e["archive"] for e in elfs.values()} == debs.keys() == spec["archives"].keys(), "Debian package set")

    def local(key, sha):
        return document(texts, pinned(root / "notices" / key / (sha + ".txt"), sha), key + " Debian archive")

    def upstream(filename, sha, link):
        return document(texts, pinned(root / "upstream" / filename, sha), link)

    # SQLite's upstream declaration was captured as an HTML page. Keep the
    # complete body as inert plain text, omitting web navigation and scripts.
    sqlite_sha = "44ca9f793055c8e32fc65f65a4f5bcf813a33f5bdaaa084067dd617a4ed3cc70"
    html = pinned(root / "upstream/sqlite.txt", sqlite_sha).decode()
    body = html[html.index("<h2>SQLite Is Public Domain"):]
    sqlite = unescape(re.sub(r"<[^>]*>", "", body)).strip() + "\n"

    # The local reviewed Codex archive already contains the exact Google
    # NDK documents. Copy their contents so DSH has no Codex install dependency.
    with ZipFile(runtime) as z:
        def reuse(name, sha):
            data = z.read("notices/" + name)
            check(digest(data) == sha, "Unreviewed upstream notice: " + name)
            return document(texts, data, name)

        patches = reuse("Termux/LICENSE.md", "e86f899e394c692ce10dff53614f93ce473f02cddb4d88c5d49cb0c728ba5f68")
        ndk = [
            reuse("Android-NDK-r30/NOTICE", "a3c12eee897f63991da71464b690433a15d0d74a508ce0e275436279bdcaff58"),
            reuse("Android-NDK-r30/NOTICE.toolchain", "6b8633011d874b75629180e60de13ebfd546a10e56dc7d0380a35f6609f30617"),
            reuse("Android-NDK-r30/source.properties", "e73b7dc557cea2da9212c09ee1795434957d62e63b7550eef69fd1887a355d94"),
        ]
    notices = {
        "nodejs-lts": [local("nodejs-lts", "0d3371e921ea91519c5fb046f169eb2fb3ac3a9cee53d06a7e87604425dc491b")],
        "c-ares": [local("c-ares", "460f5e768fda3752ca2169a95df062578a10fb126bfd65f3b9b1a1bed2f84807")],
        "zlib": [local("zlib", "e32ff4e00d9d94930537635291da39e7e612703334bf6fde8c7f1686fe8a45a2")],
        "libsqlite": [document(texts, sqlite.encode(), "https://www.sqlite.org/copyright.html")],
        "libicu": [upstream("icu79.txt", "e09827667e0bb3c808b2a463548ba814a5e6249b67353234d70c8dfc2bcc417d",
                            "https://raw.githubusercontent.com/unicode-org/icu/release-79.1/LICENSE")],
        "openssl": [upstream("openssl411.txt", "7d5450cb2d142651b8afa315b5f238efc805dad827d91ba367d8516bc9d49e7a",
                             "https://raw.githubusercontent.com/openssl/openssl/openssl-4.1.1/LICENSE.txt")],
        "libc++": ndk,
    }
    packages = {}
    for archive, meta in debs.items():
        sha, paths = spec["archives"][archive]
        check(sha == meta["SHA256"], archive)
        for src, (filename, expected) in paths.items():
            entry = elfs[filename]
            check((entry["archive"], entry["source"], entry["sha256"]) == (archive, src, expected), filename)
        packages[archive] = dict(name=meta["Package"], version=meta["Version"], sha256=sha,
                                 url="https://packages.termux.dev/apt/termux-main/" + meta["Filename"],
                                 notices=notices[meta["Package"]])
    return dict(abi=abi, packages=packages, elf=elfs, patches=patches, manifest_sha256=pin,
                ndk="https://dl.google.com/android/repository/android-ndk-r30-linux.zip")


README = """VicoFun · DeepSeek Harness SDK 0.4.0-rc.2 + pi-ai 1.12.0

从 index.json 的 javascript.packages 按模块路径检索，或从 native.elf 按库名查找其来源包。
每份声明的 file 指向 texts 下的 UTF-8 全文。原生包补丁条款见 native.patches。
部分模块另有嵌套声明。相同内容共用一份文本。

Look up npm installation paths in javascript.packages. For native binaries,
use native.elf to find the archive name and native.packages for attribution.
Every notices entry points to texts/<SHA-256>.txt. For package patches see
native.patches. The NDK r30 documents include the LLVM exceptions. Some
notices also cover build tools or components outside this installation.
The Node.js Android build comes from the Termux package repository.
The additional MIT text for proxy-agent-negotiate 1.1.0 was supplied by
upstream change 1428e2994ed1b8344290732a1a22b088dae7169b. Its src tree
matches b7e5f7ccce1a3ac5b339cc4c587974e8989cbc16.
"""


def build(args):
    texts = {}
    index = {"schema": 1, "javascript": javascript(args.sdk, texts),
             "native": native(args.native, args.abi, args.runtime_notices, texts)}
    files = {**texts, "README.txt": README.encode(),
             "index.json": (json.dumps(index, sort_keys=True, ensure_ascii=False, indent=2) + "\n").encode()}
    output = io.BytesIO()
    with ZipFile(output, "w") as z:
        for key, value in sorted(files.items()):
            info = ZipInfo(key, (2000, 1, 1, 0, 0, 0))
            info.create_system = 3
            info.external_attr = 0o100644 << 16
            z.writestr(info, value, compress_type=ZIP_DEFLATED, compresslevel=9)
    return output.getvalue(), files


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--sdk", type=Path, required=True)
    cli.add_argument("--native", type=Path, required=True)
    cli.add_argument("--runtime-notices", type=Path, required=True)
    cli.add_argument("--abi", choices=ABI, default="arm64-v8a")
    cli.add_argument("--output", required=True, type=Path)
    cli.add_argument("--verify", action="store_true", help="Compare each ZIP entry without writing")
    args = cli.parse_args()
    data, files = build(args)
    check(args.output.suffix == ".zip", "Expected a .zip output")
    if not args.verify:
        args.output.parent.mkdir(parents=True, exist_ok=True)
        if not args.output.exists():
            with args.output.open("xb") as stream:
                stream.write(data)
    with ZipFile(args.output) as z:
        check(z.namelist() == sorted(files), "Unexpected archive contents")
        for key, value in files.items():
            check(z.read(key) == value, f"Notice mismatch: {key}")
    print(f"{args.abi} verified 238 npm packages, 7 native packages, 10 ELF files, {len(files)-2} unique texts")
    print(args.output.name, args.output.stat().st_size, digest(args.output.read_bytes()))


if __name__ == "__main__":
    main()
