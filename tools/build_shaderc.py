#!/usr/bin/env python3
"""Build the NDK r27c shaderc and SPIRV-Tools in the app's private build tree."""
import argparse
import os
from pathlib import Path
import subprocess

from android_ndk import executable, host_tag

ABIS = ("x86_64", "arm64-v8a")
LIBS = ("glslang", "OGLCompiler", "OSDependent", "shaderc", "shaderc_util",
        "SPIRV", "HLSL", "SPIRV-Tools", "SPIRV-Tools-opt")
BUILD = Path(__file__).resolve().parents[1] / "app" / "build" / "shaderc"


def build(ndk, jobs):
    mk = ndk / "sources/third_party/shaderc/Android.mk"
    if not mk.is_file():
        raise SystemExit("Select the Android NDK 27.2.12479018 with shaderc sources")
    windows = os.name == "nt"
    ndk_build = ndk / ("ndk-build.cmd" if windows else "ndk-build")
    tools = ndk / "toolchains/llvm/prebuilt" / host_tag(ndk) / "bin"
    ar = tools / executable("llvm-ar")
    strip = tools / executable("llvm-strip")
    BUILD.mkdir(parents=True, exist_ok=True)
    # Use relative output names to avoid long paths in the Windows toolchain.
    targets = [f"obj/local/{abi}/lib{lib}.a" for abi in ABIS for lib in LIBS]
    subprocess.run([
        ndk_build, f"-j{jobs}", "NDK_PROJECT_PATH=.", f"APP_BUILD_SCRIPT={mk}",
        "APP_ABI=" + " ".join(ABIS), "APP_STL=c++_static", "APP_PLATFORM=android-35",
        "APP_SUPPORT_FLEXIBLE_PAGE_SIZES=true", "APP_SHORT_COMMANDS=true",
        "APP_CPPFLAGS=-Wno-error -Wno-deprecated-declarations -Wno-unused-but-set-variable "
        "-Wno-unused-but-set-parameter -Wno-deprecated-copy -Wno-implicit-int-float-conversion",
        *targets
    ], cwd=BUILD, check=True)
    # Windows echo in r27c's libshaderc_combined recipe leaves literal quotes
    # in MRI commands. Feed the same archive operations to llvm-ar directly.
    for abi in ABIS:
        folder = BUILD / "obj/local" / abi
        target = BUILD / "libs/c++_static" / abi / "libshaderc.a"
        target.parent.mkdir(parents=True, exist_ok=True)
        archive = "libshaderc_combined.a"
        lines = ["create " + archive] + [f"addlib lib{x}.a" for x in LIBS] + ["save", "end", ""]
        subprocess.run([ar, "-M"], cwd=folder, input="\n".join(lines).encode("ascii"), check=True)
        subprocess.run([strip, "--strip-debug", archive], cwd=folder, check=True)
        (folder / archive).replace(target)
        print(f"shaderc {abi}: {target.stat().st_size} bytes")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", type=Path, required=True)
    parser.add_argument("--jobs", type=int, default=max(1, min(os.cpu_count() or 4, 16)))
    args = parser.parse_args()
    build(args.ndk.resolve(), args.jobs)
