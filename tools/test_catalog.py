"""Validate the merged Studio catalog and ensure no legacy runtime gets packaged."""
import argparse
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


def check(apk, results=None):
    rows = [s.split('\t') for s in index.read_text(encoding='utf8').splitlines()]
    assert len(rows) == 26
    names, stems, descriptions = zip(*rows)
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
        for name in stems:
            prefix = 'assets/ondevice/' + name + '/'
            sources = {n[len(prefix):]: z.read(n) for n in files if n.startswith(prefix)}
            assert 'main.cpp' in sources and len(sources) <= 32, name
            assert sum(len(v) for k, v in sources.items() if not k.endswith('.png')) <= 256 * 1024
            cpp = sources['main.cpp'].decode('utf8')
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
            shader_dir = 'shaders/' if name == 'cube' else ''
            assert all(shader_dir + 'main.' + stage in sources for stage in ['vert', 'frag']), name
        for abi in ('arm64-v8a','x86_64'):
            for lib in ('studio','native_runner','clang-tool','lld-tool'):
                assert z.read(f'lib/{abi}/lib{lib}.so')[:4] == b'\x7fELF'
    print(f'PASS: {len(rows)} C++ projects, direct Vulkan and editable GLSL for all graphics samples')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('apk', nargs='?', type=Path)
    parser.add_argument('--results', type=Path, help='UTF-8 am instrument output for -e exercise true')
    args = parser.parse_args()
    check(args.apk, args.results)
