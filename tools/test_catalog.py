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
    rows = [s.split('\t') for s in index.read_text(encoding='utf8').splitlines()]
    assert len(rows) == 30
    names, stems, descriptions = zip(*rows)
    assert stems[:3] == ('glb', 'openxr', 'comic'), 'The default ship must lead the catalog'
    assert len(set(names)) == len(set(stems)) == len(rows)
    assert all(descriptions)
    if results:
        check_results(results, stems)
    if not apk:
        print(f'{len(rows)} source entries')
        return
    with ZipFile(apk) as z:
        assert not z.testzip()
        assert z.read('assets/examples.tsv') == index.read_bytes()
        files = z.namelist()
        assert not any(n.endswith(('.wasm','/studio.hpp','/libhello_preview.so','/libcourse.so'))
                       or n.startswith(('assets/api/', 'assets/compiler/', 'assets/legacy/')) for n in files)
        programs = {n.split('/')[2] for n in files if n.startswith('assets/ondevice/')}
        assert programs == set(stems), programs.symmetric_difference(stems)
        audio = {'openxr','glb','comic','fullscreen','neon','vk_run','arcade','touch','target','mario'}
        assert {n.split('/')[2] for n in files if n.endswith('/sound.hpp')} == audio
        assert [n for n in files if n.endswith('.wav')] == ['assets/ondevice/target/assets/click.wav']
        with wave.open(io.BytesIO(z.read('assets/ondevice/target/assets/click.wav'))) as clip:
            assert clip.getnchannels() == 1 and clip.getsampwidth() == 2
            assert 0 < clip.getnframes() < clip.getframerate() // 4
        with ZipFile(io.BytesIO(z.read('assets/sdk.zip'))) as sdk:
            assert 'include/aaudio/AAudio.h' in sdk.namelist()
            assert b'vr_frame_presented()' in sdk.read('include/studio_vr.hpp')
            for abi in ('arm64-v8a', 'x86_64'):
                assert 'lib/' + abi + '/libaaudio.so' in sdk.namelist()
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
            if name in ('openxr', 'comic', 'glb', 'mario'):
                check_shaders(name, sources)
            if name == 'comic':
                assert {'src/mesh.cpp','src/mesh.hpp','assets/images/texture.png'} <= sources.keys()
                assert 'studio::touches()' in cpp
            if name == 'glb':
                assert {'pinch.hpp', 'rings.frag'} <= sources.keys() and 'grab.update(' in cpp
                assert sources['assets/dawn.glb'][:8] == b'glTF\x02\x00\x00\x00'
                assert b'vkCmdDrawIndexed' in sources['mesh.hpp']
                assert b'studio::assets_dawn_glb' in sources['mesh.hpp']
            if name in ('openxr', 'glb'):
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
            if name in ('input','score','hello','probes'):
                assert 'int main(' in cpp
                continue
            for symbol in ('studio_main(', 'vkCreateInstance(', 'vkCreateAndroidSurfaceKHR(',
                           'vkCreateDevice(', 'vkCreateSwapchainKHR(', 'vkCreateGraphicsPipelines(',
                           'vkAllocateCommandBuffers(', 'vkQueueSubmit(', 'vkQueuePresentKHR('):
                assert symbol in cpp, (name,symbol)
            assert 'studio::window_size()' in cpp and 'studio::frame_presented()' in cpp, name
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
    print(f'PASS: {len(rows)} C++ projects, direct Vulkan and editable GLSL for all graphics samples')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', nargs='?', type=Path)
    parser.add_argument('--results', type=Path, help='UTF-8 am instrument output for -e exercise true')
    args = parser.parse_args()
    check(args.apk, args.results)
