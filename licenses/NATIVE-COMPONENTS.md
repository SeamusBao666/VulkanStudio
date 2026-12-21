# Native components for the Vibe Lab submission

The app bundles Android Clang/LLVM/LLD 21.1.8-3 and dynamically linked support libraries from Termux. The manifests and lock files in native/Experiment/toolchain preserve exact binary versions and SHA-256 hashes. pack.py documents filename, SONAME, dependency and RUNPATH relocation; it does not change compiled instructions. prebuilt/inventory.json records the included binary hashes.

- LLVM/Clang/LLD: Apache 2.0 with LLVM exceptions; actual 21.1.8 notices are included.
- libc++ runtime: LLVM notices are included.
- libffi and libxml2: copyright notices extracted from the exact Debian packages are included.
- zlib: copyright notice extracted from the exact Debian package is included.
- libiconv runtime: LGPL notice and exact upstream source archive are included in prebuilt/sources. The standalone GPL iconv command-line program is not bundled.
- libzstd runtime: distributed using its BSD license choice; upstream LICENSE and exact source archive are included in prebuilt/sources. The zstd command-line programs are not bundled.
- NDK shaderc, SPIRV-Tools, glslang, headers and static runtime inputs: notices in shaderc-ndk.txt and the LLVM runtime notice files are included.

Upstream build recipes and patches: https://github.com/termux/termux-packages
LLVM source: https://github.com/llvm/llvm-project/releases/tag/llvmorg-21.1.8
NDK source and license notices: https://developer.android.com/ndk/downloads

This record describes collected components and provenance; it is not a legal clearance or a claim of PICO acceptance.
