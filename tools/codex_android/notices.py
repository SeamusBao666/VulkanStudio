"""Collect local audit evidence from the locked dependency graph, not legal clearance."""
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys
import tarfile
import tomllib
import zipfile

import license_inputs as pins
import embedded_notices


# The unfilled Apache-2.0 standard form with its appendix, as supplied in
# annotate-snippets 0.9.2. Refer to it only when present in the verified graph.
APACHE = "c71d239df91726fc519c6eb72d318ec65820627232b2f796219e87dcf35d0ab4"
APACHE_OPTIONS = {"Apache-2.0", "MIT OR Apache-2.0", "Apache-2.0 OR MIT",
                  "MIT/Apache-2.0", "Apache-2.0/MIT"}
MIT_SIBLINGS = {
    "schemafy_core": "schemafy",
    "schemafy_lib": "schemafy",
    "tonic-prost": "tonic",
    "tonic-prost-build": "tonic-build",
}
VSIMD = "2f733a5088c45054ebcdd54c59d406e095be8fe989d65f4eb696025868f6f3af"


def is_notice(path):
    name = path.name
    if path.parent.name.lower() in {"licenses", "license-third-party"}:
        return path.suffix.lower() in {"", ".txt", ".md"}
    if name.lower().endswith((".star", ".pm")):
        return False
    return re.fullmatch(r"(?:licen[sc]e|copying|copyright|notice|unlicense)s?(?:[._-].+)?",
                        name, re.IGNORECASE) is not None


def verified_crate(cargo, package):
    filename = f"{package['name']}-{package['version']}.crate"
    archive, = (cargo / "registry/cache").glob(f"*/{filename}")
    with archive.open("rb") as file:
        if hashlib.file_digest(file, "sha256").hexdigest() != package["checksum"]:
            raise ValueError(f"Crate checksum mismatch for {filename}")
    return tarfile.open(archive, "r:gz")


def manifest(cargo, package):
    prefix = f"{package['name']}-{package['version']}"
    with verified_crate(cargo, package) as crate:
        data = tomllib.loads(crate.extractfile(prefix + "/Cargo.toml").read().decode())["package"]
        if (data["name"], data["version"]) != (package["name"], package["version"]):
            raise ValueError("Crate identity mismatch")
        try:
            git = json.load(crate.extractfile(prefix + "/.cargo_vcs_info.json")).get("git", {})
        except KeyError:
            git = {}
        return data, None if git.get("dirty") else git.get("sha1")


def documents(cargo, package, headers=None):
    source = package["source"]
    if source.startswith("registry+"):
        with verified_crate(cargo, package) as crate:
            for member in crate:
                if member.isfile() and is_notice(Path(member.name)):
                    yield member.name, crate.extractfile(member).read()
                elif headers and member.isfile() and member.name.lower().endswith(embedded_notices.SOURCE):
                    headers.inspect(member.name, crate.extractfile(member).read())
    elif source.startswith("git+"):
        rev = source.split("#")[-1]
        repo, = (cargo / "git/checkouts").glob(f"*/{rev[:7]}")
        git = ["git", "-C", str(repo)]
        names = subprocess.check_output(git + ["ls-tree", "-r", "--name-only", rev], text=True)
        for name in names.splitlines():
            if is_notice(Path(name)):
                yield name, subprocess.check_output(git + ["show", f"{rev}:{name}"])
    else:
        raise ValueError(f"Review new source {source}")


def supplements(cargo, missing, graph, texts):
    """Keep direct documents distinct from evidence inferred from the registry."""
    for key, line in missing.items():
        package = graph[key]
        record = {"package": key, "source": package["source"], "basis": "unresolved"}
        if package["source"].startswith("registry+"):
            info, commit = manifest(cargo, package)
            license_id = info.get("license")
            record.update(license=license_id, repository=info.get("repository"),
                          commit=commit, crate_sha256=package["checksum"])
            if license_id != line.split("|")[1]:
                raise ValueError(f"License declaration mismatch for {key}")
            if license_id in APACHE_OPTIONS and APACHE in texts.values():
                record.update(basis="standard-form", text_sha256=APACHE)
            elif (key == "vsimd v0.8.0" and license_id == "MIT"
                  and info.get("repository") == "https://github.com/Nugine/simd"
                  and commit == "d74c030d9dc4f3cae02146d1f497ff62726ef09a"
                  and texts.get(("faster-hex v2.1.0", "faster-hex-2.1.0/LICENSE-THIRD-PARTY/vsimd")) == VSIMD):
                record.update(basis="embedded-attribution", text_sha256=VSIMD)
            elif license_id == "MIT" and info["name"] in MIT_SIBLINGS:
                sibling = MIT_SIBLINGS[info["name"]]
                sibling_key = f"{sibling} v{info['version']}"
                path = f"{sibling}-{info['version']}/LICENSE"
                if (sibling_key, path) in texts and commit and info.get("repository"):
                    other, other_commit = manifest(cargo, graph[sibling_key])
                    if commit == other_commit and other.get("license") == license_id and (
                            info["repository"] == other.get("repository")):
                        record.update(sibling=sibling_key, sibling_text_sha256=texts[sibling_key, path])
                        if info.get("authors") and info["authors"] == other.get("authors"):
                            record.update(basis="same-commit-sibling", text_sha256=texts[sibling_key, path])
                        else:
                            record["reason"] = "different author lists"
        yield record


def upstream(cargo, cache, evidence, graph, add):
    def read(digest):
        add(pins.checked((cache / digest).read_bytes(), digest))
        return digest

    for record in evidence:
        rev = record.get("commit")
        if rev in pins.PINS:
            repo, path, digest = pins.PINS[rev]
            origin = (record.get("repository") or "").rstrip("/").split("/tree/")[0].removesuffix(".git")
            # pagable_derive has no repository field. Keep the standard-form
            # fallback rather than guessing based on the shared commit.
            if not origin:
                continue
            if origin != f"https://github.com/{repo}":
                raise ValueError(f"Unexpected repository for {rev}")
            record.pop("reason", None)
            record.update(basis="upstream-revision", url=pins.raw_url(repo, rev, path),
                          text_sha256=read(digest))
        if record["package"] == "debugserver-types v0.5.0":
            sha = "60b8cb58487d1198e70c2bda40f191ae4eebb812925c0f4270d1df01c2818ab9"
            with verified_crate(cargo, graph[record["package"]]) as crate:
                schema = crate.extractfile("debugserver-types-0.5.0/src/schema.json").read()
                pins.checked(schema.replace(b"\r\n", b"\n"), sha)
            repo, commit, _, _ = pins.DAP_TERMS
            record.update(author="Markus Westerlind", schema_lf_sha256=sha,
                          schema_crate_sha256=hashlib.sha256(schema).hexdigest(),
                          schema_source=pins.raw_url(repo, commit, "debugAdapterProtocol.json"),
                          reason="MIT declaration only for the Rust wrapper. Review the separate Microsoft DAP attribution.",
                          schema_licenses=[{"url": pins.raw_url(r, c, p), "text_sha256": read(h)}
                                           for r, c, p, h in (pins.DAP_TERMS, pins.DAP_MIT)])
    return {"component": "Ratatui 0.30.2 referenced by OpenAI NOTICE",
            "source": pins.RATATUI_URL, "crate_sha256": pins.RATATUI_CRATE,
            "text_sha256": read(pins.RATATUI)}


def mpl_sources(cargo, graph, inventory, write):
    sources = {}
    for line in inventory:
        label, declared, _ = line.split("|")
        if declared != "MPL-2.0":
            continue
        key = label.split(" (")[0]
        p = graph[key]
        if p["source"].startswith("registry+"):
            name = f"{p['name']}-{p['version']}.crate"
            path, = (cargo / "registry/cache").glob(f"*/{name}")
            raw = pins.checked(path.read_bytes(), p["checksum"])
            url = f"https://static.crates.io/crates/{p['name']}/{name}"
        elif p["source"].startswith("git+https://github.com/helix-editor/nucleo.git?"):
            rev = p["source"].split("#")[-1]
            repo, = (cargo / "git/checkouts").glob(f"*/{rev[:7]}")
            name = f"nucleo-{rev}.tar"
            raw = subprocess.check_output(["git", "-C", str(repo), "archive", "--format=tar", rev])
            url = f"https://github.com/helix-editor/nucleo/tree/{rev}"
        else:
            raise ValueError(f"Review MPL source for {key}")
        if name not in sources:
            write("sources/" + name, raw)
            sources[name] = {"sha256": hashlib.sha256(raw).hexdigest(), "url": url, "packages": []}
        sources[name]["packages"].append(key)
    return sources


def attribution(cargo, records, graph):
    lines = [f"Apache-2.0 selected for the following packages. See texts/{APACHE}.\n"]
    for r in records:
        if r["basis"] != "standard-form":
            continue
        p = graph[r["package"]]
        prefix = f"{p['name']}-{p['version']}"
        lines.append(f"\n{prefix}   {p['checksum']}\nCargo.toml license = {r['license']}\n")
        if p["name"] in ("eventsource-stream", "io_tee"):
            continue
        with verified_crate(cargo, p) as crate:
            path = prefix + ("/lib.rs" if p["name"] == "fxhash" else "/src/lib.rs")
            header = crate.extractfile(path).read().split(b"\n\n", 1)[0].decode()
            if "Copyright" not in header or "Apache" not in header:
                raise ValueError("Review attribution for " + path)
            lines.append(f"{path}\n{header}\n")
    return "".join(lines).encode()


def add_review_material(write):
    from prepare_review import CRATE, MESSAGE, JNI, JNI_CRATE, JNI_CHANGE
    from runtime_evidence import documents as runtime_documents
    for name, data in runtime_documents(Path(os.environ["CODEX_RUNTIME_INPUTS"])).items():
        write("runtime/" + name, data)
    write("CHANGES.txt", f"""{MESSAGE}
codex-rs/Cargo.toml selects the locally modified starlark 0.14.2.
starlark-0.14.2/Cargo.toml removes the debugserver-types dependency.
starlark-0.14.2/src/debug.rs removes the adapter module and its re-export.
Original crate SHA-256 {CRATE}
Starlark attribution in supplements.json applies to that original crate.
{JNI}/src/types.rs (host build tool). {JNI_CHANGE}
Original crate SHA-256 {JNI_CRATE}
See runtime/CHANGES.txt for the Codex changes, runtime notices and patches.
""")
    write("SOURCE-CODE.txt", """本包包含 Mozilla Public License 2.0 许可的组件。
从 APK 中解压 assets/codex-licenses/<ABI>/notices.zip 后，可在 sources/ 免费获取
这些组件的完整对应源码。sources.json 列出组件、校验值与上游地址。
各组件的许可见 index.tsv 指向的 texts/ 文件。应用的其他条款不会限制这些源码的 MPL 权利。

This product includes components under the Mozilla Public License 2.0.
Open the APK as a ZIP and extract assets/codex-licenses/<ABI>/notices.zip.
Complete corresponding source is included at no charge in sources/.
See sources.json for names, hashes and URLs. Extract .crate as tar.gz and
.tar as tar. See index.tsv and texts/ for license copies. Other application
terms do not limit rights in these sources under https://mozilla.org/MPL/2.0/.
The nucleo source archive also includes MIT notices in src/boxcar.rs and
src/par_sort.rs. Its matcher/LICENSE link points to the root MPL license.
For rmcp and rmcp-macros, read the repository root LICENSE for both the
MIT and Apache terms. The two crate-specific links point to that file.
""")


def collect(dest, review=False):
    cargo = Path(os.environ["CARGO_HOME"])
    packages = tomllib.loads((dest / "Cargo.lock").read_text())["package"]
    if review:
        from prepare_review import LOCK, restore_origin
        pins.checked((dest / "Cargo.lock").read_bytes(), LOCK)
        restore_origin(packages)
    headers = embedded_notices.Headers() if review else None
    inventory = (dest / "dependencies.txt").read_text().splitlines()
    index = []
    missing = {}
    graph = {}
    texts = {}
    seen = set()
    draft = dest / "notices.zip.partial"
    with zipfile.ZipFile(draft, "w") as output:
        def write(name, data):
            output.writestr(zipfile.ZipInfo(name), data, compress_type=zipfile.ZIP_DEFLATED)

        def add(data):
            digest = hashlib.sha256(data).hexdigest()
            if digest not in seen:
                write("texts/" + digest, data)
                seen.add(digest)
            return digest

        for line in inventory:
            key = line.split("|")[0].split(" (")[0]
            name, version = key.split(" v")
            match, = (p for p in packages if p["name"] == name and p["version"] == version)
            if "source" not in match:
                # Local workspace packages share the top-level LICENSE and NOTICE.
                if review and not name.startswith("codex-"):
                    raise ValueError(f"Review additional local package {key}")
                continue
            graph[key] = match
            found = False
            for path, data in documents(cargo, match, headers):
                digest = add(data)
                index.append(f"{key}\t{path}\t{digest}")
                texts[key, path] = digest
                found = True
            if not found:
                missing[key] = line
        evidence = list(supplements(cargo, missing, graph, texts))
        cache = os.environ.get("CODEX_LICENSE_CACHE")
        if cache:
            ratatui = upstream(cargo, Path(cache), evidence, graph, add)
            write("ratatui.json", json.dumps(ratatui, indent=2, sort_keys=True) + "\n")
        sources = mpl_sources(cargo, graph, inventory, write)
        write("sources.json", json.dumps(sources, indent=2, sort_keys=True) + "\n")
        unresolved = [missing[r["package"]] for r in evidence if r["basis"] == "unresolved"]
        if review:
            if not cache or unresolved:
                raise ValueError(f"Missing pinned license material: {unresolved}")
            extra = embedded_notices.root_notices(Path(cache), graph, add, manifest, cargo)
            write("root-notices.json", json.dumps(extra, sort_keys=True, indent=2) + "\n")
            headers.write(write)
            write("APACHE-ATTRIBUTION.txt", attribution(cargo, evidence, graph))
            add_review_material(write)
        write("index.tsv", "\n".join(index) + "\n")
        write("missing-originals.txt", "".join(line + "\n" for line in missing.values()))
        write("supplements.json", json.dumps(evidence, indent=2, sort_keys=True) + "\n")
        write("review-needed.txt", "".join(line + "\n" for line in unresolved))
        readme = """index.tsv maps original documents to texts/<sha256>.
missing-originals.txt lists every dependency without a matching document.
supplements.json records declarations from checksum-verified registry packages.
upstream-revision points to an original text at the crate's own commit.
When supplied, ratatui.json identifies the MIT text corresponding to the
Ratatui attribution in the adjacent OpenAI NOTICE. Microsoft DAP schema
terms apply separately from the MIT declaration of debugserver-types.
The schema matches Microsoft DAP v1.34.0, copyright Microsoft Corporation.
Documentation attribution: https://creativecommons.org/licenses/by/3.0/us/
sources.json maps MPL-2.0 dependencies to their unmodified source archives
under sources/. Open .crate as tar.gz and .tar as tar. Preserve all notices.
standard-form refers to a common Apache-2.0 text for that declared option.
same-commit-sibling refers to a license in another locked crate with matching
repository, release, revision, authors and MIT declaration.
embedded-attribution refers to a bundled notice naming the exact package,
version, repository and commit. Check its applicability to the full package.
review-needed.txt lists unresolved gaps after these supplemental references.
Review original copyright, NOTICE, bundled code and distribution requirements
for every dependency. References do not establish legal clearance.
"""
        if review:
            readme = (readme.split(" Microsoft DAP schema")[0] +
                      "\nSee CHANGES.txt and SOURCE-CODE.txt for modified files and MPL sources.\n"
                      "See APACHE-ATTRIBUTION.txt for the standard-form selections. Additional\n"
                      "root notices are in root-notices.json. headers.tsv maps crate source\n"
                      "comments to headers/<sha256>. Keep all applicable embedded terms.\n"
                      "For self_cell and siphasher use the Apache option. For zstd-sys retain\n"
                      "the BSD terms for both the wrapper and the bundled implementation.\n" +
                      readme[readme.index("sources.json"):])
        write("README.txt", readme)
    draft.replace(dest / "notices.zip")
    print("License and notice files:", len(index), "unique:", len(seen),
          "packages without matching documents:", len(missing), "unresolved:", len(unresolved))


if __name__ == "__main__":
    if len(sys.argv) not in (2, 3) or len(sys.argv) == 3 and sys.argv[2] != "--review":
        raise SystemExit("notices.py ABI_OUTPUT_DIRECTORY [--review]")
    collect(Path(sys.argv[1]), len(sys.argv) == 3)
