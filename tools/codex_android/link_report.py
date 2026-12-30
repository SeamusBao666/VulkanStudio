"""Summarize LLD's --no-demangle map and --why-extract. Run with NDK bin on PATH.

Keep the two large input files next to the exact ELF. Input sections include
unwind data even for functions removed by section GC. Do not equate mapped
bytes with executed code or infer copyright from a symbol name.
"""
from collections import Counter
import hashlib
import json
from pathlib import Path
import re
import subprocess
import sys


def digest(path):
    with path.open("rb") as f:
        return hashlib.file_digest(f, "sha256").hexdigest()


def inspect(dest, review):
    so = dest / "libcodex_app_server.so"
    sections = subprocess.check_output(["llvm-readelf", "-SW", so], text=True)
    match = re.search(r"\.gcc_except_table\s+PROGBITS\s+(\w+)\s+(\w+)\s+(\w+)", sections)
    base, offset, length = (int(x, 16) for x in match.groups())
    objects, mapped = Counter(), Counter()
    why_dap = 0
    with (dest / "why.tsv").open("rb") as stream:
        if next(stream) != b"reference\textracted\tsymbol\n":
            raise ValueError("Expected LLD extraction log")
        for line in stream:
            _, extracted, _ = line.split(b"\t", 2)
            objects[extracted.split(b"(", 1)[0].split(b"/")[-1].decode()] += 1
            why_dap += b"debugserver" in line
    hits = []
    adapter = 0
    with (dest / "link.map").open("rb") as stream, so.open("rb") as binary:
        for line in stream:
            if b"5debug7adapter" in line and b"libstarlark-" in line:
                adapter += 1
            if b"debugserver" in line:
                address, _, size, _, name = line.split(None, 4)
                address, size = int(address, 16), int(size, 16)
                if (b"libstarlark-" not in name or b":(.gcc_except_table." not in name
                        or not base <= address < address + size <= base + length):
                    raise ValueError("Review unexpected debugserver mapping")
                pos = offset + address - base
                binary.seek(pos)
                chunk = binary.read(size)
                if len(chunk) != size:
                    raise ValueError("Truncated ELF")
                hits.append([pos, size, hashlib.sha256(chunk).hexdigest(), name.split(b"/")[-1].decode().strip()])
            if b"):(" in line:
                archive = line.split(b"(", 1)[0].split(b"/")[-1]
                if archive.endswith((b".rlib", b".a")):
                    mapped[archive.decode()] += 1
    for prefix in ("libstarlark-", "libcodex_execpolicy-", "libcodex_core-"):
        if not any(name.startswith(prefix) and objects[name] for name in mapped):
            raise ValueError("Missing link evidence for " + prefix)
    graph = (dest / "dependencies.txt").read_text()
    removed = re.findall(r"^(?:Inflector|debugserver-types|schemafy\w*) v[\w.]+", graph, re.M)
    if review and (adapter or hits or why_dap or removed):
        raise ValueError("Unexpected DAP dependency")
    if not review and (not hits or not adapter or not removed):
        raise ValueError("Baseline does not reproduce the original finding")
    result = dict(abi=dest.name, review=review, dependencies=removed, adapter_lines=adapter,
                  debugserver_extract_lines=why_dap, debugserver_map_lines=len(hits),
                  exception_bytes=sum(h[1] for h in hits), extracted_objects=objects,
                  mapped_input_sections=mapped, exception_rows=hits,
                  sha256={n: digest(dest / n) for n in (so.name, "why.tsv", "link.map", "dependencies.txt")})
    (dest / "link.json").write_text(json.dumps(result, sort_keys=True, indent=2) + "\n")
    print(dest.name, len(objects), len(mapped), why_dap, len(hits), result["exception_bytes"], adapter)


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[2] not in ("--baseline", "--review"):
        raise SystemExit("link_report.py ABI_OUTPUT_DIRECTORY --baseline|--review")
    inspect(Path(sys.argv[1]), sys.argv[2] == "--review")
