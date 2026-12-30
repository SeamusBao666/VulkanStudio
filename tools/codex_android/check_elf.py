"""Check a candidate with NDK llvm-readelf. Passing does not enable packaging."""
import hashlib
import os
from pathlib import Path
import re
import subprocess
import sys


def symbols(path, *, imports):
    output = subprocess.check_output(["llvm-readelf", "-W", "--dyn-syms", path], text=True)
    for line in output.splitlines():
        fields = line.split()
        if len(fields) < 8 or fields[4] not in ("GLOBAL", "WEAK"):
            continue
        # Optional weak imports do not have to be supplied by Bionic.
        if imports and fields[4] == "GLOBAL" and fields[6] == "UND":
            yield fields[7]
        if not imports and fields[6] != "UND":
            yield fields[7].replace("@@", "@")


def check(abi, elf):
    def require(ok, message):
        if not ok:
            raise ValueError(message)

    report = subprocess.check_output(["llvm-readelf", "-W", "-h", "-l", "-d", elf], text=True)
    arch = {"x86_64": "Advanced Micro Devices X86-64", "arm64-v8a": "AArch64"}[abi]
    require(re.search(r"Machine:\s+" + re.escape(arch), report), "Unexpected ABI")
    require(re.search(r"Type:\s+DYN\b", report), "Expected position-independent ELF")
    if elf.name == "libcodex_app_server.so":
        mode = "JNI"
        require("INTERP" not in report, "Unexpected program interpreter")
        exports = set(symbols(elf, imports=False))
        # bzip2-sys 0.1.13+1.0.8, lib.rs exposes this C error callback.
        entry = "Java_dev_vklab_lab_CodexIsolation_start"
        allowed = {entry, "bz_internal_error"}
        if abi == "arm64-v8a":
            # blake3 1.8.2 src/ffi_neon.rs publishes this callback for NEON.
            allowed.add("blake3_compress_in_place_portable")
        require(entry in exports and exports <= allowed, f"Unexpected JNI exports {exports}")
    else:
        mode = "PIE"
        require("[Requesting program interpreter: /system/bin/linker64]" in report, "Expected Android PIE")
    loads = re.findall(r"^\s*LOAD\s+(.+)$", report, re.M)
    require(loads, "No load segments")
    for line in loads:
        fields = line.split()
        offset, address, alignment = (int(fields[i], 16) for i in (0, 1, -1))
        require(alignment >= 16384 and alignment & (alignment - 1) == 0 and
                (address - offset) % alignment == 0, "ELF load alignment")
        require("W" not in line or "E" not in line, "Writable code")
    stack = re.search(r"GNU_STACK\s+(.+)", report)
    require(stack and "E" not in stack[1], "Executable stack")
    require("GNU_RELRO" in report and "BIND_NOW" in report, "Expected RELRO/NOW")
    require(not re.search(r"\((RPATH|RUNPATH|TEXTREL)\)", report), "Unsafe loader dependency")
    libs = set(re.findall(r"\(NEEDED\).*?\[([^]]+)\]", report))
    system = {"libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so", "libandroid.so"}
    require("libc.so" in libs and not libs - system, f"Review native dependencies {libs - system}")
    triple = {"x86_64": "x86_64-linux-android", "arm64-v8a": "aarch64-linux-android"}[abi]
    ndk = Path(os.environ["ANDROID_NDK_HOME"])
    stubs = ndk / "toolchains/llvm/prebuilt/linux-x86_64/sysroot/usr/lib" / triple / "34"
    needed = set(symbols(elf, imports=True))
    available = {s for lib in libs for s in symbols(stubs / lib, imports=False)}
    require(needed and not needed - available, f"Review API 34 imports {needed - available}")
    with elf.open("rb") as stream:
        digest = hashlib.file_digest(stream, "sha256").hexdigest()
    print(abi, elf.stat().st_size, digest, sorted(libs), mode, "RELRO NOW 16KiB API34 imports", len(needed))


if __name__ == "__main__":
    check(sys.argv[1], Path(sys.argv[2]))
