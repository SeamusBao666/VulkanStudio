"""Pack only the NDK headers and link inputs. Verify all binaries before Gradle merges JNI libraries."""
import argparse
import hashlib
import json
from pathlib import Path
import subprocess
from tempfile import TemporaryDirectory
from zipfile import ZipFile, ZIP_DEFLATED

from android_ndk import executable, host_tag, ndk_path

root = Path(__file__).resolve().parents[1]
experiment = root / 'native' / 'Experiment'
tinygltf = root / 'native' / 'TinyGLTF'

abis={"x86_64":"x86_64","arm64-v8a":"aarch64"}

def includes(f):
    return f.is_file() and not any(d in ('i686-linux-android','arm-linux-androideabi','riscv64-linux-android') for d in f.parts)

def gltf_library(arch):
    # Use the upstream memory/callback API. No default filesystem or image loader.
    with TemporaryDirectory() as tmp:
        obj = Path(tmp) / 'tiny_gltf_v3.o'
        archive = Path(tmp) / 'libtinygltf.a'
        subprocess.run([llvm/'bin'/executable('clang'), '--target='+arch+'-linux-android35',
                        '-std=c11', '-O2', '-fPIC', '-fvisibility=hidden',
                        '-c', tinygltf/'tiny_gltf_v3.c', '-o', obj], check=True)
        subprocess.run([llvm/'bin'/executable('llvm-ar'), 'rcsD', archive, obj], check=True)
        return archive.read_bytes()

def file_bridge(arch):
    with TemporaryDirectory() as tmp:
        obj = Path(tmp) / 'project_files.o'
        subprocess.run([llvm/'bin'/executable('clang++'), '--target='+arch+'-linux-android35',
                        '-std=c++17', '-O2', '-fPIC', '-fvisibility=hidden',
                        '-c', root/'app/src/main/cpp/project_files.cpp', '-o', obj], check=True)
        return obj.read_bytes()

def headers(chosen,dest,xr,spatial_headers):
    with ZipFile(dest,'w',compression=ZIP_DEFLATED,compresslevel=2) as z:
        for name in ('openxr.h','openxr_platform.h','openxr_platform_defines.h'):
            z.write(xr/name,'include/openxr/'+name)
        api=root/'app/src/main/assets/toolchain'
        for name in ('studio_permissions.hpp', 'studio_files.hpp','studio_vr.hpp','studio_xr.hpp','studio_spatial.hpp'):
            z.write(api/name,'include/'+name)
        z.write(tinygltf/'tiny_gltf_v3.h', 'include/tiny_gltf_v3.h')
        if spatial_headers is not None:
            for name in ('SpatialPack.h', 'SpatialPackLoader.h', 'SpatialPackValidator.h'):
                z.write(spatial_headers/name, 'include/'+name)
        for rel,folder in [('include',sysroot/'usr/include'),('builtin',res/'include')]:
            for f in sorted(folder.rglob('*'), key=lambda p: p.as_posix()):
                if includes(f): z.write(f,rel+'/'+f.relative_to(folder).as_posix())
        for abi in chosen:
            arch=abis[abi]
            folder=sysroot/f'usr/lib/{arch}-linux-android'
            prefix='lib/'+abi+'/'
            z.writestr(prefix+'project_files.o', file_bridge(arch))
            z.writestr(prefix+'libtinygltf.a', gltf_library(arch))
            for f in ['libc++_static.a','libc++abi.a','libcompiler_rt-extras.a']:
                z.write(folder/f,prefix+f)
            for f in sorted((folder/'35').glob('*'), key=lambda p: p.name):
                if f.name.startswith('libc++'): continue
                if f.suffix=='.so' or f.name in ('crtbegin_so.o','crtend_so.o'):z.write(f,prefix+f.name)
            z.write(res/f'lib/linux/{arch}/libunwind.a',prefix+'libunwind.a')
            z.write(res/f'lib/linux/{arch}/libatomic.a',prefix+'libatomic.a')
            z.write(res/f'lib/linux/libclang_rt.builtins-{arch}-android.a',prefix+'builtins.a')
    print('sysroot',dest.stat().st_size)

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--generated-dir', type=Path, default=root/'app/build/generated')
parser.add_argument('--ndk', type=Path)
parser.add_argument('spatial_headers', type=Path, nargs='?')
args = parser.parse_args()
ndk = (args.ndk or ndk_path()).resolve()
llvm = ndk/'toolchains/llvm/prebuilt'/host_tag(ndk)
sysroot = llvm/'sysroot'
res = llvm/'lib/clang/18'
for abi, arch in abis.items():
    tools = experiment / 'toolchain'
    lib = tools / 'jniLibs' / abi
    manifest = json.loads((tools / f'manifest-{arch}.json').read_text(encoding='utf-8'))
    if {f.name for f in lib.glob('*.so')} != set(manifest):
        raise RuntimeError(f'Restore toolchain for {abi} before building')
    for name, info in manifest.items():
        if hashlib.sha256((lib / name).read_bytes()).hexdigest() != info['sha256']:
            raise RuntimeError(f'Toolchain mismatch: {abi}/{name}')

dest = args.generated_dir / 'device'
dest.mkdir(exist_ok=True, parents=True)
archive = dest / 'sdk.zip'
headers(list(abis),archive,args.generated_dir/'openxr/openxr',args.spatial_headers)
# Member offsets let the Agent seek straight to one header in the uncompressed
# APK asset. The index contains no source text, native libraries or host paths.
with ZipFile(archive) as sdk, (dest / 'sdk.headers').open('w', encoding='utf-8', newline='\n') as index:
    for entry in sdk.infolist():
        path = Path(entry.filename)
        if path.parts[0] in ('include', 'builtin') and not path.name.startswith('.') and \
                path.suffix in ('', '.h', '.hpp', '.inc', '.tcc'):
            index.write(f'{entry.header_offset}\t{entry.filename}\n')
(dest / 'sdk.version').write_text(hashlib.sha256(archive.read_bytes()).hexdigest(), encoding='ascii')
