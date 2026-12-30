"""Retain distinct source comment notices as well as named license files.

A conservative inventory across the locked targets, including build tools.
This does not claim every comment was linked or find all possible material.
"""
from collections import defaultdict
import hashlib
import re

import license_inputs as pins


SOURCE = (".rs", ".c", ".cc", ".cpp", ".h", ".hpp", ".inc", ".s", ".asm", ".inl")
COMMENTS = re.compile(rb"/\*.*?\*/|(?:(?:^|\n)[ \t]*//[^\n]*)+", re.S)
TERMS = re.compile(rb"copyright|SPDX-License-Identifier|permission (?:is hereby|to use)|"
                   rb"redistribution and use|licensed under|all rights reserved", re.I)
# Explicit checks for embedded material not identified by the main LICENSE.
WITNESSES = {
    "tree-sitter-powershell-0.26.4/src/scanner.c": b"Microsoft Corporation",
    "ring-0.17.14/crypto/fipsmodule/aes/aes_nohw.c": b"Google Inc.",
    "openssl-src-300.6.1+3.6.3/openssl/crypto/seed/seed.c": b"Redistribution and use",
    "zstd-sys-2.2.0+zstd.1.6.0/zstd/lib/dictBuilder/divsufsort.c": b"Yuta Mori",
}


class Headers:
    def __init__(self):
        self.notices = defaultdict(list)
        self.seen = set()

    def inspect(self, name, data):
        if not name.lower().endswith(SOURCE) or not TERMS.search(data):
            return
        for match in COMMENTS.finditer(data):
            raw = match.group().strip()
            if not TERMS.search(raw):
                continue
            self.notices[raw].append(name)
            if name in WITNESSES and WITNESSES[name] in raw:
                self.seen.add(name)

    def write(self, write):
        if self.seen != set(WITNESSES):
            raise ValueError(f"Review embedded notices: {set(WITNESSES) - self.seen}")
        index = []
        for raw, paths in sorted(self.notices.items()):
            digest = hashlib.sha256(raw).hexdigest()
            write("headers/" + digest, raw)
            index.extend(f"{name}\t{digest}" for name in sorted(set(paths)))
        write("headers.tsv", "\n".join(sorted(index)) + "\n")


def root_notices(cache, graph, add, manifest, cargo):
    result = {}
    for key, (repo, rev, path, digest) in pins.REVIEW_TEXTS.items():
        package = graph[key]
        info, commit = manifest(cargo, package)
        if info["repository"].removesuffix(".git").rstrip("/") != "https://github.com/" + repo:
            raise ValueError(f"Review repository for {key}")
        if key.startswith("tree-sitter ") and commit != rev:
            raise ValueError("Review Tree-sitter revision")
        result[key] = dict(url=pins.raw_url(repo, rev, path), crate_sha256=package["checksum"],
                           text_sha256=add(pins.checked((cache / digest).read_bytes(), digest)),
                           basis="crate revision" if commit == rev else "matching Cargo.toml.orig and src/lib.rs")
    return result
