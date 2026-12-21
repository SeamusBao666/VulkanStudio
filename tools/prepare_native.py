"""Pack only the NDK headers and link inputs. Verify all binaries before Gradle merges JNI libraries."""
import hashlib
import json
from pathlib import Path
import os
from zipfile import ZipFile, ZIP_DEFLATED

root = Path(__file__).resolve().parents[1]
experiment = root / 'native' / 'Experiment'
ndk=Path(os.environ["ANDROID_HOME"])/"ndk"/"27.2.12479018"
llvm=ndk/"toolchains/llvm/prebuilt/windows-x86_64"
sysroot=llvm/"sysroot"
res=llvm/"lib/clang/18"

abis={"x86_64":"x86_64","arm64-v8a":"aarch64"}

def includes(f):
    return f.is_file() and not any(d in ('i686-linux-android','arm-linux-androideabi','riscv64-linux-android') for d in f.parts)
def headers(chosen,dest):
    with ZipFile(dest,'w',compression=ZIP_DEFLATED,compresslevel=2) as z:
        xr = root/'app/build/generated/openxr/openxr'
        for name in ('openxr.h','openxr_platform.h','openxr_platform_defines.h'):
            z.write(xr/name,'include/openxr/'+name)
        api=root/'app/src/main/assets/toolchain'
        for name in ('studio_vr.hpp','studio_xr.hpp'):
            z.write(api/name,'include/'+name)
        for rel,folder in [('include',sysroot/'usr/include'),('builtin',res/'include')]:
            for f in sorted(folder.rglob('*')):
                if includes(f): z.write(f,rel+'/'+f.relative_to(folder).as_posix())
        for abi in chosen:
            arch=abis[abi]
            folder=sysroot/f'usr/lib/{arch}-linux-android'
            prefix='lib/'+abi+'/'
            for f in ['libc++_static.a','libc++abi.a','libcompiler_rt-extras.a']:
                z.write(folder/f,prefix+f)
            for f in sorted((folder/'35').glob('*')):
                if f.name.startswith('libc++'): continue
                if f.suffix=='.so' or f.name in ('crtbegin_so.o','crtend_so.o'):z.write(f,prefix+f.name)
            z.write(res/f'lib/linux/{arch}/libunwind.a',prefix+'libunwind.a')
            z.write(res/f'lib/linux/{arch}/libatomic.a',prefix+'libatomic.a')
            z.write(res/f'lib/linux/libclang_rt.builtins-{arch}-android.a',prefix+'builtins.a')
    print('sysroot',dest.stat().st_size)

for abi, arch in abis.items():
    tools = experiment / 'toolchain'
    lib = tools / 'jniLibs' / abi
    manifest = json.loads((tools / f'manifest-{arch}.json').read_text(encoding='utf-8'))
    if {f.name for f in lib.glob('*.so')} != set(manifest):
        raise RuntimeError(f'Restore toolchain for {abi} before building')
    for name, info in manifest.items():
        if hashlib.sha256((lib / name).read_bytes()).hexdigest() != info['sha256']:
            raise RuntimeError(f'Toolchain mismatch: {abi}/{name}')

dest = root / 'app' / 'build' / 'generated' / 'device'
dest.mkdir(exist_ok=True, parents=True)
archive = dest / 'sdk.zip'
headers(list(abis),archive)
(dest / 'sdk.version').write_text(hashlib.sha256(archive.read_bytes()).hexdigest(), encoding='ascii')
