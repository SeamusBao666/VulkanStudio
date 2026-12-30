"""Check this release's local evidence set. One Rust wrapper still needs review."""
from collections import Counter
import hashlib
import io
import json
from pathlib import Path
import sys
import tarfile
import tomllib
import zipfile

import license_inputs as pins


MATERIALS = json.loads(Path(__file__).with_name("android-lock.json").read_text())["materials"]


def require(ok, what):
    if not ok:
        raise ValueError(f"Unexpected {what}")


def verify(dest):
    for name in ("Cargo.lock", "LICENSE", "NOTICE", "dependencies.txt", "notices.zip", "elf.txt"):
        pins.checked((dest / name).read_bytes(), MATERIALS[dest.name][name])
    packages = tomllib.loads((dest / "Cargo.lock").read_text())["package"]
    locked = {p["name"] + " v" + p["version"]: p for p in packages}
    lines = (dest / "dependencies.txt").read_text().splitlines()
    inventory = {line.split("|")[0].split(" (")[0]: line for line in lines}
    external = {key for key in inventory if "source" in locked[key]}
    mpl = {key for key in inventory if inventory[key].split("|")[1] == "MPL-2.0"}
    archive = dest / "notices.zip"
    with zipfile.ZipFile(archive) as z:
        require(not z.testzip() and len(z.namelist()) == len(set(z.namelist())), "CRC or duplicate member")
        texts = {n[6:] for n in z.namelist() if n.startswith("texts/")}
        for digest in texts:
            pins.checked(z.read("texts/" + digest), digest)
        found = set()
        for line in z.read("index.tsv").decode().splitlines():
            package, _, digest = line.split("\t")
            require(digest in texts, "original document link")
            found.add(package)
        records = json.loads(z.read("supplements.json"))
        needed = external - found
        require(found <= external and {r["package"] for r in records} == needed, "graph coverage")
        require(set(z.read("missing-originals.txt").decode().splitlines()) ==
                {inventory[key] for key in needed}, "missing originals")
        counts = Counter(r["basis"] for r in records)
        require(counts == {"upstream-revision": 60, "standard-form": 11, "unresolved": 1}, "supplement counts")
        for r in records:
            key = r["package"]
            require(r["crate_sha256"] == locked[key]["checksum"], "supplement source")
            if r["basis"] == "unresolved":
                require(key == "debugserver-types v0.5.0" and
                        z.read("review-needed.txt").decode().splitlines() == [inventory[key]], "review list")
                for doc, (repo, rev, path, digest) in zip(r["schema_licenses"], (pins.DAP_TERMS, pins.DAP_MIT), strict=True):
                    require(doc["url"] == pins.raw_url(repo, rev, path) and
                            doc["text_sha256"] == digest and digest in texts, "DAP terms")
                continue
            require(r["text_sha256"] in texts, "supplement text")
            if r["basis"] == "upstream-revision":
                repo, path, digest = pins.PINS[r["commit"]]
                require(digest == r["text_sha256"] and
                        r["url"] == pins.raw_url(repo, r["commit"], path), "upstream pin")
        ratatui = json.loads(z.read("ratatui.json"))
        require(ratatui["crate_sha256"] == locked["ratatui v0.30.2"]["checksum"] and
                ratatui["text_sha256"] == pins.RATATUI and pins.RATATUI in texts, "Ratatui NOTICE")
        covered = set()
        for name, entry in json.loads(z.read("sources.json")).items():
            raw = pins.checked(z.read("sources/" + name), entry["sha256"])
            with tarfile.open(fileobj=io.BytesIO(raw)) as source:
                require(any(n.endswith("Cargo.toml") for n in source.getnames()), "MPL source archive")
                for package in entry["packages"]:
                    p = locked[package]
                    if "checksum" in p:
                        require(p["checksum"] == entry["sha256"], "MPL crate")
                    else:
                        require(source.pax_headers.get("comment") == p["source"].split("#")[-1], "MPL revision")
                    covered.add(package)
        require(covered == mpl, "MPL coverage")
    print(dest.name, len(texts), "texts,", len(mpl), "MPL packages, 1 open review,",
          hashlib.sha256(archive.read_bytes()).hexdigest())


if __name__ == "__main__":
    for abi in ("x86_64", "arm64-v8a"):
        verify(Path(sys.argv[1]) / abi)
