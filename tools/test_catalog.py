"""Validate the merged Studio catalog and ensure no legacy runtime gets packaged."""
import argparse
import io
import wave
import shutil
import subprocess
from collections import Counter
from pathlib import Path
from zipfile import ZipFile

root = Path(__file__).resolve().parents[1]
index = root / 'app/src/main/assets/examples.tsv'


def check_results(path, stems):
    # adb shell may exit successfully even when Android reports a failed instrument.
    lines = path.read_text(encoding='utf-8-sig').splitlines()
    if not lines or lines[-1].strip() != 'INSTRUMENTATION_CODE: -1':
        raise ValueError('Incomplete or failed instrumentation run')
    prefix = 'INSTRUMENTATION_STATUS: sample='
    samples = [line[len(prefix):].split() for line in lines if line.startswith(prefix)]
    if any(len(row) < 3 or row[1] != 'PASS' for row in samples):
        raise ValueError('Failed or malformed sample result')
    expected = Counter([*stems, 'tree'])
    actual = Counter(row[0] for row in samples)
    if actual != expected:
        raise ValueError(f'Missing {expected - actual}, unexpected {actual - expected}')
    for suite in ('saves', 'window', 'session'):
        if not any(line.startswith(f'INSTRUMENTATION_STATUS: {suite}=PASS') for line in lines):
            raise ValueError(f'Missing {suite} checks')
    print(f'PASS: {len(samples)} unique runs, saves, window and session checks')


def check_shaders(project, sources):
    """Compile the exact shader bytes shipped to the device, including overlays."""
    compiler, validator = shutil.which('glslc'), shutil.which('spirv-val')
    if not compiler or not validator:
        print(f'SKIP: {project} shader compilation needs glslc and spirv-val on PATH')
        return
    for name, code in sources.items():
        stage = Path(name).suffix[1:]
        if stage not in ('vert', 'frag'):
            continue
        print(f'Checking {project}/{name}', flush=True)
        spv = subprocess.run([compiler, '--target-env=vulkan1.1', f'-fshader-stage={stage}',
                              '-o', '-', '-'], input=code, stdout=subprocess.PIPE, check=True).stdout
        subprocess.run([validator, '--target-env', 'vulkan1.1', '-'], input=spv, check=True)


def check(apk, results=None):
    catalog = index.read_text(encoding='utf8').splitlines()
    assert len(catalog) == 34
    spatial = True
    play = False
    if apk:
        with ZipFile(apk) as z:
            spatial = any(n.endswith('/libspatial_pack_loader.so') for n in z.namelist())
            play = 'assets/play/privacy-en.txt' in z.namelist()
            if play:
                catalog = [s for s in catalog if '\tmario\t' not in s]
            if not spatial:
                catalog = [s for s in catalog if '\tspatial' not in s]
            assert z.read('assets/examples.tsv').decode('utf8').splitlines() == catalog
            english = [line.split('\t') for line in z.read('assets/examples_en.tsv').decode('utf8').splitlines()]
            assert all(name and desc and len(name + ' · Copy 99') <= 40
                       and '/' not in name and '\\' not in name for name, stem, desc in english)
            assert [row[1] for row in english] == [row.split('\t')[1] for row in catalog]
    rows = [s.split('\t') for s in catalog]
    names, stems, descriptions = zip(*rows)
    first = ('glb',) + (('spatial_ui',) if spatial else ()) + ('comic',) + (() if play else ('mario',)) + ('gltf', 'triangle', 'hello')
    assert stems[:len(first)] == first, 'Featured examples out of order'
    spatial_stems = {'spatial', 'spatial_ui', 'spatial_xr'}
    assert {s for s in stems if s.startswith('spatial')} == (spatial_stems if spatial else set())
    assert len(set(names)) == len(set(stems)) == len(rows)
    assert all(descriptions)
    if results:
        check_results(results, stems)
    if not apk:
        print(f'{len(rows)} source entries')
        return
    with ZipFile(apk) as z:
        assert not z.testzip()
        files = z.namelist()
        assert not any(n.endswith(('.wasm','/studio.hpp','/libhello_preview.so','/libcourse.so'))
                       or n.startswith(('assets/api/', 'assets/compiler/', 'assets/legacy/')) for n in files)
        programs = {n.split('/')[2] for n in files if n.startswith('assets/ondevice/')}
        assert programs == set(stems), programs.symmetric_difference(stems)
        audio = {'openxr','glb','comic','fullscreen','neon','vk_run','arcade','touch','target','mario'}
        if play:
            audio.remove('mario')
        if spatial:
            audio.update(('spatial_ui', 'spatial_xr'))
        assert {n.split('/')[2] for n in files if n.endswith('/sound.hpp')} == audio
        assert [n for n in files if n.endswith('.wav')] == ['assets/ondevice/target/assets/click.wav']
        with wave.open(io.BytesIO(z.read('assets/ondevice/target/assets/click.wav'))) as clip:
            assert clip.getnchannels() == 1 and clip.getsampwidth() == 2
            assert 0 < clip.getnframes() < clip.getframerate() // 4
        with ZipFile(io.BytesIO(z.read('assets/sdk.zip'))) as sdk:
            assert not any('symbols/' in n or n.endswith('.aar') for n in files + sdk.namelist())
            headers = {}
            for row in z.read('assets/sdk.headers').decode('utf8').splitlines():
                offset, member = row.split('\t')
                assert member.startswith(('include/', 'builtin/')) and member not in headers
                assert int(offset) == sdk.getinfo(member).header_offset
                headers[member] = int(offset)
            assert list(headers.values()) == sorted(headers.values())
            assert {'include/c++/v1/vector', 'include/vulkan/vulkan_core.h', 'include/openxr/openxr.h',
                    'include/studio_spatial.hpp', 'include/studio_permissions.hpp', 'include/studio_files.hpp', 'include/android/bitmap.h',
                    'include/android/imagedecoder.h', 'include/media/NdkMediaCodec.h', 'include/media/NdkMediaMuxer.h',
                    'include/tiny_gltf_v3.h', 'builtin/stddef.h'} <= headers.keys()
            assert sdk.read('include/tiny_gltf_v3.h') == (root/'native/TinyGLTF/tiny_gltf_v3.h').read_bytes()
            notices = [root/'LICENSE', root/'NOTICE', root/'licenses/NATIVE-COMPONENTS.md']
            notices.extend(root/'licenses'/name for name in (
                'LLVM.txt', 'libcxx.txt', 'libcxxabi.txt', 'compiler-rt.txt', 'shaderc-ndk.txt',
                'OpenXR.txt', 'TinyGLTF.txt', 'SnakeYAML.txt', 'JGit.txt', 'libffi.txt', 'libxml2.txt',
                'libiconv-COPYING.LIB.txt', 'libiconv-COPYING.txt', 'zlib.txt', 'zstd-LICENSE.txt'))
            # Wireless ADB has been retired in all variants. Keep the desktop
            # MCP connection and in-app browser separate from that transport.
            assert not any(n.endswith(("/libconscrypt_jni.so", "/libspake2.so"))
                           or n.startswith("assets/licenses/local-adb/") for n in files)
            drivers = (b"Ldev/vklab/lab/AdbClient;", b"Ldev/vklab/lab/LocalAdb;",
                       b"Ldev/vklab/lab/DeviceSetup;", b"Lio/github/muntashirakon/adb/")
            for name in files:
                if name.endswith(".dex"):
                    code = z.read(name)
                    assert not any(driver in code for driver in drivers), name
            for notice in notices:
                assert z.read('assets/licenses/' + notice.name) == notice.read_bytes(), notice.name
            assert 'include/aaudio/AAudio.h' in sdk.namelist()
            assert b'vr_frame_presented()' in sdk.read('include/studio_vr.hpp')
            assert b'studio_spatial_main(' in sdk.read('include/studio_spatial.hpp')
            for header in ('SpatialPackLoader.h', 'SpatialPack.h', 'SpatialPackValidator.h'):
                assert ('include/' + header in sdk.namelist()) == spatial
                assert ('include/' + header in headers) == spatial
                if spatial:
                    assert sdk.read('include/' + header) == (root/'native/Spatial/include'/header).read_bytes()
            for abi in ('arm64-v8a', 'x86_64'):
                assert sdk.read(f'lib/{abi}/libtinygltf.a').startswith(b'!<arch>\n')
                for lib in ('libaaudio.so','libmediandk.so','libjnigraphics.so'):
                    assert f'lib/{abi}/{lib}' in sdk.namelist() and f'lib/{abi}/{lib}' not in files
                assert sdk.read(f'lib/{abi}/project_files.o')[:4] == b'\x7fELF'
                if spatial:
                    loader = z.read(f'lib/{abi}/libspatial_pack_loader.so')
                    assert loader == (root/'native/Spatial/libs/release'/abi/'libspatial_pack_loader.so').read_bytes()
                    assert loader[:4] == b'\x7fELF'
                    assert int.from_bytes(loader[18:20], 'little') == (183 if abi == 'arm64-v8a' else 62)
        for name in stems:
            prefix = 'assets/ondevice/' + name + '/'
            sources = {n[len(prefix):]: z.read(n) for n in files if n.startswith(prefix)}
            assert 'main.cpp' in sources and len(sources) <= 4096, name
            assert sum(len(v) for k, v in sources.items() if not k.endswith(('.png','.glb','.wav'))) <= 16 * 1024 * 1024
            cpp = sources['main.cpp'].decode('utf8')
            if name in audio:
                assert sources['sound.hpp'] == (root / 'native/Audio/sound.hpp').read_bytes()
                assert b'audio::Player' in sources.get('preview.cpp', sources['main.cpp'])
            if name == 'mario':
                assert b'music::play' in sources['main.cpp'] and 'music.hpp' in sources
            if name in ('openxr', 'comic', 'glb', 'gltf', 'mario', 'spatial_ui', 'spatial_xr'):
                check_shaders(name, sources)
            if name == 'comic':
                assert {'src/mesh.cpp','src/mesh.hpp','assets/images/texture.png'} <= sources.keys()
                assert 'studio::touches()' in cpp
            if name == 'glb':
                assert b'tg3_parse_glb(' in sources['glb.hpp']
                assert {'pinch.hpp', 'rings.frag'} <= sources.keys() and 'grab.update(' in cpp
                assert sources['assets/dawn.glb'][:8] == b'glTF\x02\x00\x00\x00'
                assert b'vkCmdDrawIndexed' in sources['mesh.hpp']
                assert b'studio::assets_dawn_glb' in sources['mesh.hpp']
            if name in ('openxr', 'glb', 'spatial_xr'):
                assert cpp.count('studio::vr_frame_presented()') == 1
                assert cpp.index('xrEndFrame(') < cpp.index('studio::vr_frame_presented()')
                assert 'studio::target_fps()' not in cpp
                assert b'const unsigned fps=studio::target_fps();' in sources['preview.cpp']
                for symbol in ('studio_vr_enter(', 'studio_vr_exit(', 'xrWaitFrame(', 'xrLocateViews(', 'xrEndFrame('):
                    assert symbol in cpp
                assert {'exit.png','exit_panel.hpp'} <= sources.keys()
                assert b'studio_xr.hpp' not in sources['main.cpp']
                for symbol in (b'xrInitializeLoaderKHR', b'xrCreateInstance(', b'XR_EXT_HAND_TRACKING_EXTENSION_NAME', b'supportsHandTracking'):
                    assert symbol in sources['xr_device.hpp'], symbol
                assert b'xrLocateHandJointsEXT' in sources['hands.hpp']
                for symbol in (b'studio::touches()', b'studio::enter_vr()', b'studio::exit_vr()', b'studio::vr_active()'):
                    assert symbol in sources['preview.cpp'], symbol
                assert {'joystick.frag', 'hands.vert', 'hands.frag', 'movement.hpp', 'vr_button.frag'} <= sources.keys()
                assert 'XR_SESSION_STATE_STOPPING' in cpp and 'xrEndSession(' in cpp
                assert 'XR_SESSION_STATE_READY' in cpp and 'xrBeginSession(' in cpp
                cpp += sources['preview.cpp'].decode('utf8') + sources['scene.hpp'].decode('utf8')
            for forbidden in ('studio.hpp', 'studioVk.', 'drawRect(', 'drawCircle(', 'android_main(', '__wasm32__'):
                assert forbidden not in cpp, (name, forbidden)
            if name == 'gltf':
                assert set(sources) == {'main.cpp','balloon.hpp','model.hpp','main.vert','main.frag'}
                assert 'files::request_save(' in cpp and 'balloon::build()' in cpp
                cpp += sources['model.hpp'].decode('utf8')
                for call in ('<studio_files.hpp>', 'files::output(', 'files::input()', '<tiny_gltf_v3.h>', 'tg3_write_to_memory(', 'tinygltf3::parse(', 'tg3_write_free('):
                    assert call in cpp
            if name in ('input','score','hello','probes'):
                assert 'int main(' in cpp
                continue
            if name in spatial_stems:
                spatial_code = '\n'.join(s.decode('utf8') for k, s in sources.items() if k.endswith(('.cpp','.hpp')))
                assert ('StageCreateArgs' in spatial_code) == (name == 'spatial')
                assert ('studio_vr_enter(' in spatial_code) == (name == 'spatial_xr')
                assert b'studio::spatial_context()' in sources['main.cpp' if name == 'spatial' else 'volume.cpp']
                for token in ('SpatialPackLoader::load(', 'WindowContainerCreateArgs',
                              'scene->create(', 'AppForm::bindEntity(', 'loadFromMemoryNoExternalDependencies(',
                              'WindowContainer::setOnResizeCallback(', 'MeasureUtility::getPixelToMeterFactor(',
                              'studio::assets_dawn_glb', 'host->stop_requested()'):
                    assert token in spatial_code, token
                assert 'scene->bind(' not in spatial_code
                assert ('assets/rhea.glb' in sources) == (name == 'spatial')
            if name == 'spatial':
                assert 'int main(' in cpp and 'studio_main(' not in cpp and 'vkCreateInstance' not in cpp
                models = [sources[f'assets/{model}.glb'] for model in ('dawn','rhea')]
                assert models[0] != models[1] and all(m[:8] == b'glTF\x02\0\0\0' for m in models)
                continue
            for symbol in ('studio_main(', 'vkCreateInstance(', 'vkCreateAndroidSurfaceKHR(',
                           'vkCreateDevice(', 'vkCreateSwapchainKHR(', 'vkCreateGraphicsPipelines(',
                           'vkAllocateCommandBuffers(', 'vkQueueSubmit(', 'vkQueuePresentKHR('):
                assert symbol in cpp, (name,symbol)
            assert 'studio::frame_presented()' in cpp, name
            if name in ('cube','gltf'):
                assert 'studio::window_info()' in cpp and 'studio::poll_motion(' in cpp
            else:
                assert 'studio::window_size()' in cpp, name
            if name == 'touch':
                assert 'studio::touches()' in cpp
            if name != 'triangle':
                assert 'studio::target_fps()' in cpp, name
                assert 'studio::resume_count()' in cpp, name
            shader_dir = 'shaders/' if name in ('cube', 'comic') else ''
            assert all(shader_dir + 'main.' + stage in sources for stage in ['vert', 'frag']), name
        for abi in ('arm64-v8a','x86_64'):
            for lib in ('studio','native_runner','clang-tool','lld-tool','openxr_loader'):
                assert z.read(f'lib/{abi}/lib{lib}.so')[:4] == b'\x7fELF'
    print(f'PASS: {len(rows)} C++ projects, direct Vulkan and editable GLSL, PICO Spatial={spatial}')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', nargs='?', type=Path)
    parser.add_argument('--results', type=Path, help='UTF-8 am instrument output for -e exercise true')
    args = parser.parse_args()
    check(args.apk, args.results)
