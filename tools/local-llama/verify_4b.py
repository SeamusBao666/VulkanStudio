"""Verify or obtain the single pinned, text-only Unsloth Qwen3.5-4B GGUF.

Windows, Python 3.10+ and curl.exe. No packages, credentials or model execution.
    python.exe -I -B verify_4b.py               # fully offline, read only
    python.exe -I -B verify_4b.py --download    # provision missing files, resume .part
The download mode rechecks pinned Hub metadata first and never replaces an
existing final file. Put this script in an empty private directory to reproduce.
If verification fails, inspect the affected file before retrying.
"""
import argparse
import hashlib
import json
import shutil
import struct
import subprocess
from pathlib import Path

ROOT = Path(__file__).resolve().parent
REPO = "unsloth/Qwen3.5-4B-GGUF"
REV = "e87f176479d0855a907a41277aca2f8ee7a09523"
BASE = "Qwen/Qwen3.5-4B"
# This is the independently checked reference snapshot, not a claim about
# the exact upstream commit used for the quantization.
BASE_REV = "851bf6e806efd8d0a36b00ddf55e13ccb7b8cd0a"
NAME = "Qwen3.5-4B-Q4_K_M.gguf"
SIZE = 2740937888
DIGEST = "00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4"
LICENSE_SHA = "bbedc3fda3305820b977265f01b8619d87570a6739de3a5582c3464840f1e57a"
TEMPLATE_SHA = "7f0e529032c25183bcd66c7f238da2d377f43be754a94e2725a58c4e16d2ed67"
HUB = "https://huggingface.co"
MODEL_URL = f"{HUB}/{REPO}/resolve/{REV}/{NAME}"
LICENSE_URL = f"{HUB}/{BASE}/resolve/{BASE_REV}/LICENSE"
CURL = ["curl.exe", "--disable", "--fail", "--silent", "--show-error",
        "--location", "--proto", "=https", "--proto-redir", "=https",
        "--max-redirs", "8", "--connect-timeout", "20", "--speed-limit",
        "1024", "--speed-time", "60", "--retry", "4", "--retry-delay", "5"]


def check(condition, message):
    if not condition:
        raise ValueError(message)


def api(repo, rev):
    return f"{HUB}/api/models/{repo}/revision/{rev}?blobs=true"


def small(url):
    return subprocess.check_output(CURL + ["--max-time", "60", "--max-filesize", "4194304", url])


def check_hub():
    for repo, rev, filename, size in [(REPO, REV, NAME, SIZE), (BASE, BASE_REV, "LICENSE", 11544)]:
        info = json.loads(small(api(repo, rev)))
        check((info["id"], info["sha"]) == (repo, rev), "Unexpected Hub revision")
        check(info["cardData"]["license"] == "apache-2.0", "Unexpected license")
        entries = {entry["rfilename"]: entry for entry in info["siblings"]}
        item = entries[filename]
        check(item["size"] == size, "File size differs from pinned metadata")
        check("NOTICE" not in entries, "Review the new upstream NOTICE before distribution")
        if repo == REPO:
            check(info["cardData"]["base_model"] in (BASE, [BASE]), "Wrong base model")
            check(item["lfs"]["sha256"] == DIGEST and item["lfs"]["size"] == SIZE,
                  "Hub digest or LFS size differs from pin")
        else:
            check(item["blobId"] == "f938136e3adacfd92be087f6e113b5d6d97f678f", "Wrong license blob")


def sidecar(path, data, provision):
    if provision and not path.exists():
        with path.open("xb") as out:
            out.write(data)
    check(path.read_bytes() == data, f"{path.name} differs from verified value")


def get_model(provision):
    target = ROOT / NAME
    part = ROOT / (NAME + ".part")
    source = target
    if provision and not target.exists():
        source = part
        have = part.stat().st_size if part.exists() else 0
        check(have <= SIZE, "Oversized partial download")
        if have < SIZE:
            check(shutil.disk_usage(ROOT).free >= SIZE - have + 128*1024**2, "Insufficient space")
            subprocess.run(CURL + ["--continue-at", "-", "--output", str(part), MODEL_URL], check=True)
    check(source.stat().st_size == SIZE, "Size mismatch")
    digest = hashlib.sha256()
    with source.open("rb") as f:
        for block in iter(lambda: f.read(4*1024**2), b""):
            digest.update(block)
    check(digest.hexdigest() == DIGEST, "SHA-256 mismatch")
    if source == part:
        part.rename(target)  # On Windows, fails if a final file appeared.
    return target


def parse_metadata(path):
    """Read GGUF v3 metadata directly, without loading weights or executing templates."""
    formats = {0:'B', 1:'b', 2:'H', 3:'h', 4:'I', 5:'i', 6:'f', 7:'?', 10:'Q', 11:'q', 12:'d'}
    with path.open('rb') as stream:
        def read(n):
            if n > 64 * 1024 * 1024:
                raise ValueError("Oversized header field")
            b = stream.read(n)
            if len(b) != n:
                raise ValueError("Truncated GGUF")
            return b
        def scalar(t):
            fmt = '<' + formats[t]
            return struct.unpack(fmt, read(struct.calcsize(fmt)))[0]
        def string():
            return read(scalar(10)).decode('utf-8')
        def field(t):
            if t == 8:
                return string()
            if t == 9:
                subtype, n = scalar(4), scalar(10)
                if subtype == 9 or n > 1000000:
                    raise ValueError("Unexpected GGUF array")
                if n <= 64:
                    return [field(subtype) for _ in range(n)]
                if subtype == 8:
                    for _ in range(n):
                        read(scalar(10))
                else:
                    read(n * struct.calcsize('<' + formats[subtype]))
                return {'array_length': n, 'element_type': subtype}
            return scalar(t)
        if read(4) != b'GGUF' or scalar(4) != 3:
            raise ValueError("Expected GGUF v3")
        tensors, count = scalar(10), scalar(10)
        if count > 10000:
            raise ValueError("Unexpected header count")
        metadata = {}
        for _ in range(count):
            k = string()
            if k in metadata:
                raise ValueError("Duplicate metadata key")
            metadata[k] = field(scalar(4))
        return tensors, metadata


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("--download", action="store_true", help="Check Hub and provision missing files")
    provision = parser.parse_args().download
    license_file = ROOT / "LICENSE.Qwen3.5-4B.txt"
    template_file = ROOT / "Qwen3.5-4B.embedded.jinja"
    manifest_file = ROOT / "Qwen3.5-4B-Q4_K_M.json"
    for path in [license_file, template_file, manifest_file, ROOT / NAME, ROOT / (NAME + ".part")]:
        check(not path.is_symlink(), f"Refusing linked file: {path}")
    if provision:
        check_hub()
    doc = small(LICENSE_URL) if provision and not license_file.exists() else license_file.read_bytes()
    check(hashlib.sha256(doc).hexdigest() == LICENSE_SHA, "License SHA-256 mismatch")
    sidecar(license_file, doc, provision)
    path = get_model(provision)
    count, meta = parse_metadata(path)
    for key, value in {"general.name": "Qwen3.5-4B", "general.architecture": "qwen35",
                       "general.quantized_by": "Unsloth", "general.license": "apache-2.0",
                       "general.base_model.0.repo_url": f"{HUB}/{BASE}", "general.file_type": 15,
                       "qwen35.block_count": 32, "qwen35.full_attention_interval": 4,
                       "tokenizer.ggml.eos_token_id": 248046}.items():
        check(meta[key] == value, f"Unexpected {key}")
    template = meta.pop("tokenizer.chat_template")
    check(hashlib.sha256(template.encode()).hexdigest() == TEMPLATE_SHA, "Wrong template")
    tail = template.split("{%- if add_generation_prompt %}")[-1]
    check("enable_thinking is defined and enable_thinking is true" in tail and
          r"'<think>\n\n</think>\n\n'" in tail.split("{%- else %}")[-1], "Non-thinking branch changed")
    check("tool_call.arguments is mapping" in template and "<function=" in template and
          "<parameter=" in template, "Tool template changed")
    sidecar(template_file, template.encode(), provision)
    manifest = {
        "model_id": BASE, "quantized_repo": REPO, "revision": REV, "model_url": MODEL_URL,
        "metadata_url": api(REPO, REV), "filename": NAME, "bytes": SIZE, "sha256": DIGEST,
        "quantization": "Q4_K_M", "license": "apache-2.0", "license_file": license_file.name,
        "license_sha256": LICENSE_SHA, "license_url": LICENSE_URL,
        "upstream_reference_revision": BASE_REV, "upstream_metadata_url": api(BASE, BASE_REV),
        "upstream_conversion_revision": None, "vision_projector_included": False,
        "embedded_chat_template": {"file": template_file.name, "sha256": TEMPLATE_SHA,
            "enable_thinking": False, "add_generation_prompt": True,
            "expected_non_thinking_suffix": "<|im_start|>assistant\n<think>\n\n</think>\n\n",
            "notes": "Static checks only. Explicitly set false in the runtime. Tool arguments must be mappings."},
        "gguf_version": 3, "tensor_count": count, "metadata_without_large_arrays": meta,
    }
    sidecar(manifest_file, (json.dumps(manifest, indent=2, sort_keys=True) + "\n").encode(), provision)
    print("Verified", path, SIZE, "bytes", DIGEST)
    print("Verified apache-2.0, qwen35, template SHA-256 and non-thinking branch (static)")

if __name__ == "__main__":
    main()
