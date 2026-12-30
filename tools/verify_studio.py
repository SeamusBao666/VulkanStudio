"""Verify a VicoFun APK or exercise the API 36 emulator with a separate file-sharing app."""
import base64
import hashlib
import io
import json
from pathlib import Path
import re
import subprocess as sp
import sys
import xml.etree.ElementTree as ET
from zipfile import ZIP_STORED, ZipFile
from PIL import Image

if __package__:
    from .verify_play import check_abis, check_branding, check_listing
else:
    from verify_play import check_abis, check_branding, check_listing

root = Path(__file__).resolve().parents[1]
version = re.search(r"versionName\s+'([\d.]+)'", (root/'app/build.gradle').read_text(encoding='utf8'))
dest = root / 'dist' / ('VicoFun-' + version.group(1) if version else 'VicoFun')
qa = dest / 'qa'
lab = 'dev.vklab.lab'
helper = 'dev.vklab.sharetest'
device = 'emulator-5566'


def adb(*args, data=None):
    return sp.check_output(['adb', '-s', device, *args], input=data, timeout=55)


def shell(command):
    return adb('shell', command).decode('utf8', 'replace').replace('\r', '').strip()


def verify():
    assert adb('emu', 'avd', 'name').splitlines()[0].strip() == b'VulkanStudio_API36'
    for key, value in [('getprop ro.build.version.sdk', '36'), ('getprop ro.product.cpu.abi', 'x86_64'),
                       ('getenforce', 'Enforcing'), ('settings get global airplane_mode_on', '1')]:
        assert shell(key) == value, key


def project():
    folder = root / 'native/OnDevice/cube'
    files = {name: (folder / name).read_text(encoding='utf8')
             for name in ['main.cpp', 'src/mesh.hpp', 'src/mesh.cpp', 'shaders/main.vert', 'shaders/main.frag']}
    files['assets/images/texture.png'] = base64.b64encode((folder / 'assets/images/texture.png').read_bytes()).decode()
    return dict(format='vkstudio', version=1, name='Studio Cube', mode='cpp', files=files)


def share(name, data):
    assert re.fullmatch(r'[A-Za-z0-9_-]+\.vkstudio', name)
    shell(f'run-as {helper} mkdir -p files')
    adb('shell', '-T', f"run-as {helper} sh -c 'cat > files/{name}'", data=data)
    assert hashlib.sha256(data).hexdigest() in shell(f'run-as {helper} sha256sum files/{name}')
    shell(f'am start -n {helper}/.Send --es file {name}')


def export():
    data = adb('exec-out', 'run-as', helper, 'cat', 'files/received.vkstudio')
    (qa / 'received.vkstudio').write_bytes(data)
    p = json.loads(data)
    assert p['mode'] == 'cpp'
    edited = json.loads(adb('exec-out', 'run-as', lab, 'cat', 'files/work.json'))
    assert p['files'] == edited['files'], 'share must preserve every character in the editor'
    expect = project()['files']
    assert expect.keys() == p['files'].keys()
    for name, text in expect.items():
        got = p['files'][name]
        if name == 'shaders/main.frag':
            # Gboard may add one space when confirming the replacement from its suggestions.
            assert text.replace('vec4(rgb, 1)', 'vec4(rgb.bgr, 1)') == got.replace('rgb.bgr ,', 'rgb.bgr,')
            (qa / 'received.frag').write_text(got, encoding='utf8')
        else:
            assert text == got, name
    print('PASS · six files including byte-identical texture, edited fragment')
    return data


def dump():
    out = adb('exec-out', 'uiautomator', 'dump', '/dev/tty')
    root = ET.fromstring(out[out.index(b'<?xml'):out.index(b'</hierarchy>') + 12])
    rows = []
    for v in root.iter('node'):
        a = v.attrib
        bounds = list(map(int, re.findall(r'\d+', a['bounds'])))
        text = a.get('text') or a.get('content-desc')
        if text:
            x1, y1, x2, y2 = bounds
            rows.append((text, (x1+x2)//2, (y1+y2)//2))
    return rows


def record(name):
    png = adb('exec-out', 'screencap', '-p')
    (qa / (name+'.png')).write_bytes(png)
    screen = Image.open(io.BytesIO(png))
    screen.thumbnail((450, 950))
    screen.save(qa / 'latest.png')
    rows = dump()
    (qa / (name+'.txt')).write_text('\n'.join(str(x)+' '+str(y)+' '+s for s,x,y in rows), encoding='utf8')
    for s,x,y in rows:
        print(x, y, s[:48].replace('\n',' '), '…'+s[-160:] if len(s)>48 and 'Clang ' in s else '')


def package_check(apk, *, phone=False):
    with ZipFile(apk) as z:
        for abi, arch in [('x86_64', 'x86_64'), ('arm64-v8a', 'aarch64')]:
            if phone and abi != "arm64-v8a":
                if any(n.startswith(f"lib/{abi}/") for n in z.namelist()):
                    raise ValueError("Unexpected phone ABI")
                continue
            meta = root / 'native/Experiment/toolchain' / f'manifest-{arch}.json'
            for name, item in json.loads(meta.read_text(encoding='utf8')).items():
                assert hashlib.sha256(z.read(f'lib/{abi}/{name}')).hexdigest() == item['sha256'], name
            for name in ('native_runner', 'studio', 'openxr_loader'):
                assert z.getinfo(f'lib/{abi}/lib{name}.so').file_size > 0
            print(abi, 'checked', len(json.loads(meta.read_text(encoding='utf8'))), 'tool binaries')
        for header in ('studio_input.hpp', 'studio_window.hpp', 'studio_mapped.hpp'):
            assert z.read('assets/toolchain/'+header) == (root/'app/src/main/assets/toolchain'/header).read_bytes()
        assert z.getinfo('assets/sdk.zip').compress_type == ZIP_STORED
        archive = z.read('assets/sdk.zip')
        assert z.read('assets/sdk.version').decode() == hashlib.sha256(archive).hexdigest()
        with ZipFile(io.BytesIO(archive)) as sdk:
            for header in ('openxr.h','openxr_platform.h','openxr_platform_defines.h'):
                assert sdk.getinfo('include/openxr/'+header).file_size > 0
            for header in ('studio_xr.hpp','studio_vr.hpp','studio_spatial.hpp','studio_permissions.hpp', 'studio_files.hpp'):
                assert sdk.read('include/'+header) == (root/'app/src/main/assets/toolchain'/header).read_bytes()
            assert not any(name.endswith('xr_exit.o') for name in sdk.namelist())
        assert z.getinfo('assets/licenses/OpenXR.txt').file_size > 0
        for number in range(1, 14):
            assert z.getinfo(f'assets/ondevice/lesson{number:02}/main.cpp').file_size > 0
        for name in project()['files']:
            assert z.read('assets/ondevice/cube/'+name) == (root/'native/OnDevice/cube'/name).read_bytes()
    print(apk.name, apk.stat().st_size, hashlib.sha256(apk.read_bytes()).hexdigest())


if __name__ == '__main__':
    task = sys.argv[1]
    if task == 'apk':
        apk = Path(sys.argv[2])
        # package_check is also used by verify_agent_preview with a separate package identity.
        check_branding(apk)
        with ZipFile(apk) as archive:
            check_listing(archive)
            check_abis(archive)
        package_check(apk)
        sys.exit()
    verify()
    qa.mkdir(exist_ok=True, parents=True)
    if task == 'cube':
        source = project()
        data = json.dumps(source, ensure_ascii=False).encode()
        (dest/'Studio-Cube.vkstudio').write_bytes(data)
        share('Cube.vkstudio', data)
    elif task == 'roundtrip':
        share('Edited.vkstudio', export())
    elif task == 'record':
        record(sys.argv[2])
    elif task == 'fps':
        data = project()
        data['name'] = 'FPS Check'
        src = data['files']['main.cpp']
        anchor = '            double rest = 1.0 / studio::target_fps()'
        assert src.count(anchor) == 1
        data['files']['main.cpp'] = src.replace(anchor, """
            static unsigned target = 0, first = 0;
            static double since = 0;
            static bool sampled = false;
            if (target != studio::target_fps()) {
                target = studio::target_fps(); first = frames; since = now(); sampled = false;
                printf("target=%u frame=%u\\n", target, frames);
            } else if (!sampled && now() - since >= 2) {
                printf("target=%u loop=%.1f FPS\\n", target, (frames-first)/(now()-since));
                sampled = true;
            }
""" + anchor)
        share('Rate.vkstudio', json.dumps(data).encode())
    elif task == 'flood':
        code = '#include <cstdio>\n#include <unistd.h>\nint main(){for(int i=0;i<700;i++) printf("%099d\\n",i);for(int i=1;;++i){printf("NEXT %d\\n",i);usleep(500000);}}\n'
        share('Flood.vkstudio', json.dumps(dict(version=1, name='Log reset', mode='cpp', files={'main.cpp':code})).encode())
    elif task == 'timer':
        code = '#include <cstdio>\n#include <unistd.h>\nint main(){for(int i=1;;++i){printf("TICK %d\\n",i);usleep(500000);}}\n'
        share('Counter.vkstudio', json.dumps(dict(version=1, name='Timer', mode='cpp', files={'main.cpp':code})).encode())
    elif task == 'cpp':
        code = '#include <iostream>\nint main(){ int a=0,b=0; std::cin >> a >> b; std::cout<<"STUDIO "<< a+b <<std::endl; }\n'
        share('Cpp.vkstudio', json.dumps(dict(version=1, name='Native IO', mode='cpp', files={'main.cpp':code})).encode())
    elif task == 'error':
        source = project()
        source['files']['shaders/main.frag'] = source['files']['shaders/main.frag'].replace('vec4(rgb, 1)', 'vec4(bad, 1)')
        share('Error.vkstudio', json.dumps(source).encode())
    else:
        raise ValueError(task)
