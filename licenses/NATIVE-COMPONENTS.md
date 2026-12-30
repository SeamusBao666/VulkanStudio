# Native components for VicoFun

The app bundles Android Clang/LLVM/LLD 21.1.8-3 and dynamically linked support libraries from Termux. The manifests and lock files in native/Experiment/toolchain preserve exact binary versions and SHA-256 hashes. pack.py documents filename, SONAME, dependency and RUNPATH relocation; it does not change compiled instructions. prebuilt/inventory.json records the included binary hashes.

- LLVM/Clang/LLD: Apache 2.0 with LLVM exceptions; actual 21.1.8 notices are included.
- libc++ runtime: LLVM notices are included.
- libffi and libxml2: copyright notices extracted from the exact Debian packages are included.
- zlib: copyright notice extracted from the exact Debian package is included.
- libiconv runtime: LGPL notice and exact upstream source archive are included in prebuilt/sources. The standalone GPL iconv command-line program is not included in the executable libraries.
- libzstd runtime: distributed using its BSD license choice; upstream LICENSE and exact source archive are included in prebuilt/sources. The zstd command-line programs are not bundled.
- NDK shaderc, SPIRV-Tools, glslang, headers and static runtime inputs: notices in shaderc-ndk.txt and the LLVM runtime notice files are included.

The editor APK contains the original libiconv-1.19.1.tgz source archive and the relocation
script under assets/licenses/sources/. See the [Termux build recipe](https://github.com/termux/termux-packages/blob/a388fb4a9aa7c97e8cdef802f4ef769503266aa8/packages/libiconv/build.sh)
for the same source digest and --enable-extra-encodings. The editor packages
the shared library as libtconv.so. To replace it, build a compatible shared
library for each ABI, apply the SONAME relocation documented in pack.py.txt,
replace the corresponding files in an unsigned copy and align and sign it
with your own key. Keep a separate test installation and back up your data.
The project license does not restrict modification for your own use or
reverse engineering for debugging such modifications under LGPL 2.1.

Upstream build recipes and patches: https://github.com/termux/termux-packages
LLVM source: https://github.com/llvm/llvm-project/releases/tag/llvmorg-21.1.8
NDK source and license notices: https://developer.android.com/ndk/downloads

This record describes collected components and provenance; it is not a legal clearance or a claim of PICO acceptance.
