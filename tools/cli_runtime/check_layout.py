"""Check Android ARM64 load segments and dynamic dependencies without executing the ELF."""
import hashlib
import json
import struct
import sys
import zipfile


def inspect(data):
    if data[:6] != b"\x7fELF\x02\x01" or int.from_bytes(data[18:20], "little") != 183:
        raise ValueError("Expected AArch64 ELF64 little endian")
    base, = struct.unpack_from("<Q", data, 32)
    stride, count = struct.unpack_from("<HH", data, 54)
    loads, dynamic = [], []
    for index in range(count):
        kind, flags, offset, address, _, size, _, alignment = struct.unpack_from(
            "<IIQQQQQQ", data, base + stride * index)
        if kind == 1:
            loads.append(dict(address=address, offset=offset, alignment=alignment, wx=flags & 3 == 3))
        if kind == 2:
            dynamic = [struct.unpack_from("<QQ", data, pos) for pos in range(offset, offset + size, 16)]
    needs = []
    if dynamic:
        strings = next(value for tag, value in dynamic if tag == 5)
        load = next(row for row in reversed(loads) if row["address"] <= strings)
        pos = strings - load["address"] + load["offset"]
        needs = [data[pos + value:data.index(b"\0", pos + value)].decode()
                 for tag, value in dynamic if tag == 1]
    return loads, needs


def audit(path):
    report = []
    with zipfile.ZipFile(path) as archive, open(path, "rb") as stream:
        for member in archive.infolist():
            if not member.filename.startswith("lib/arm64-v8a/") or member.is_dir():
                continue
            data = archive.read(member)
            stream.seek(member.header_offset + 26)
            offset = member.header_offset + 30 + sum(struct.unpack("<HH", stream.read(4)))
            loads, needs = inspect(data)
            aligned = bool(loads) and all(
                row["alignment"] >= 16384 and not row["alignment"] & (row["alignment"] - 1) and
                (row["address"] - row["offset"]) % row["alignment"] == 0 and not row["wx"]
                for row in loads)
            report.append(dict(file=member.filename, sha256=hashlib.sha256(data).hexdigest(),
                               size=len(data), packed=member.compress_size, zipMethod=member.compress_type,
                               offset=offset, needs=needs, loads=loads, aligned=aligned))
            print(member.filename, len(data), [row["alignment"] for row in loads], aligned, needs)
    return report


if __name__ == "__main__":
    entries = audit(sys.argv[1])
    invalid = [entry["file"] for entry in entries if not entry["aligned"]]
    print(json.dumps({"bad": invalid}))
    if not entries or invalid:
        raise SystemExit(1)
