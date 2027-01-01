"""Historical v9 evidence only. Never generate or approve a new runtime with this comparison."""
from pathlib import Path
from check_layout import audit
import hashlib
import json
import re
import struct
import sys
import zipfile

def sha(raw):
    return hashlib.sha256(raw).hexdigest()

def verify(candidate, upstream):
    report = {}
    with zipfile.ZipFile(upstream) as src, zipfile.ZipFile(candidate) as qa:
        names = ("lib/arm64-v8a/libcodex.so", "lib/arm64-v8a/libcodexmodehost0.so")
        original = src.read(names[0])
        adapted = qa.read(names[0])
        assert sha(original) == "2c5e94f359e57b3de00b7a0c5d20fcd2060dfbbd7d007e80927e08248dda2505"
        assert sha(adapted) == "f39045aa3bce66e4cd36d8b8484a29ac1bd17194362ef466a3bcd49dcd3693b1"
        start = 0x31aca9c
        assert original[start:start+20] == b"codex-code-mode-host"
        assert adapted == original[:start] + b"libcodexmodehost0.so" + original[start+20:]
        tab = struct.unpack_from("<Q", original, 40)[0]
        n, idx = struct.unpack_from("<HH", original, 60)
        sections = [struct.unpack_from("<IIQQQQIIQQ", original, tab+64*i) for i in range(n)]
        for name, typ, flags, addr, offset, size, *_ in sections:
            if flags & 4 and typ == 1:
                assert original[offset:offset+size] == adapted[offset:offset+size]
                at = sections[idx][4]+name
                section = original[at:original.find(b"\0",at)].decode()
                report.setdefault("unchangedCode", {})[section] = sha(adapted[offset:offset+size])
        assert ".text" in report["unchangedCode"]
        report["sourceEngine"] = sha(original)
        report["qaEngine"] = sha(adapted)
        del original, adapted
        helper = qa.read(names[1])
        assert sha(helper) == "4122682b3d0606e3136163fdd2afeaaddb61141ac6f8104a08013a27d5470d73"
        assert helper == src.read("lib/arm64-v8a/libcodexmode.so")
        report["helper"] = sha(helper)
        report["thirdPartyMarkers"] = {x:x.encode() in helper for x in
            ("vendor/v8/src", "v8/src/heap", "icudt78l", "third_party/abseil-cpp/absl")}
        crates = sorted({m.decode() for m in re.findall(rb"/registry/src/[^/\\\0]{1,90}/([A-Za-z0-9_.+-]+-[0-9][0-9A-Za-z.+-]*)/",helper)})
        report["visibleCratesLowerBound"] = crates
        report["apkBytes"] = candidate.stat().st_size
        report["apkHash"] = sha(candidate.read_bytes())
        report["elf"] = audit(candidate)
        assert len(report["elf"]) == 5 and all(m["aligned"] for m in report["elf"])
    return report

if __name__ == "__main__":
    if not __debug__:
        raise SystemExit("Verification requires assertions")
    apk, reference, out = map(Path,sys.argv[1:])
    result = verify(apk, reference)
    out.write_text(json.dumps(result,indent=2),encoding="utf8")
    print("Unchanged code",sorted(result["unchangedCode"]),len(result["visibleCratesLowerBound"]),result["thirdPartyMarkers"])
