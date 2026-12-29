"""Check the actual Play bundle. Usage: python tools/verify_play.py FILE.aab [--preview]."""
import argparse
from pathlib import Path
import os
import re
import struct
import subprocess
from zipfile import ZipFile

if __package__:
    from .verify_editor import check_editor
else:
    from verify_editor import check_editor

ROOT = Path(__file__).resolve().parents[1]
ABIS = {'arm64-v8a': 183, 'x86_64': 62}


def require(ok, message):
    if not ok:
        raise ValueError(message)


def check_elf(f, abi, name):
    header = f.read(64)
    require(header.startswith(b'\x7fELF\x02\x01') and
            struct.unpack_from('<H', header, 18)[0] == ABIS[abi], f'Wrong ABI for {name}')
    offset, = struct.unpack_from('<Q', header, 32)
    size, count = struct.unpack_from('<HH', header, 54)
    require(size >= 56 and count > 0, f'Bad ELF headers in {name}')
    f.seek(offset)
    loads = 0
    for _ in range(count):
        kind, _, pos, vaddr, _, _, _, alignment = struct.unpack_from('<IIQQQQQQ', f.read(size))
        if kind == 1:
            loads += 1
            require(alignment >= 16384 and (vaddr-pos) % 16384 == 0, f'Not 16 KB aligned: {name}')
    require(loads, f'Missing load segments in {name}')


def check_signature(file):
    # Only public certificates in the bundle are inspected. Do not access a signing keystore.
    java = Path(os.environ['JAVA_HOME']) / 'bin'
    flags = ['-J-Duser.language=en', '-J-Duser.country=US']
    verified = subprocess.check_output([str(java/'jarsigner'), *flags, '-verify', str(file)])
    require(b'jar verified.' in verified and b'unsigned entries' not in verified,
            'Missing signature or unsigned entries')
    cert = subprocess.check_output([str(java/'keytool'), *flags, '-printcert', '-jarfile', str(file)])
    require(b'Android Debug' not in cert, 'Debug certificate detected')
    for line in cert.splitlines():
        if b'SHA256:' in line:
            print('Compare with your Play upload certificate:', line.strip().decode('ascii'))


def check(file, preview):
    with ZipFile(file) as bundle:
        names = set(bundle.namelist())
        require(not bundle.testzip() and len(names) == len(bundle.infolist()), 'Invalid bundle ZIP')
        require('BundleConfig.pb' in names, 'Expected an AAB')
        check_editor(bundle, "base/")
        manifest = bundle.read('base/manifest/AndroidManifest.xml')
        # AAPT2 XmlAttribute encodes the unqualified package name and its length-prefixed value.
        require(b'\x12\x07package\x1a\x0ddev.vklab.lab' in manifest, 'Package mismatch')
        require(b'REQUEST_INSTALL_PACKAGES' not in manifest and b'ApkInstaller' not in manifest,
                'Direct installation must stay out of the Play manifest')
        require((b'-play-preview' in manifest) == preview, 'Wrong build for this verification mode')
        for lang in ('en', 'zh'):
            policy = 'privacy-' + lang + '.txt'
            packaged = bundle.read('base/assets/play/' + policy).decode('utf8')
            require(packaged.splitlines() == (ROOT/'distribution/play'/policy).read_text(encoding='utf8').splitlines(),
                    f'Stale {lang} policy')
        require(not any('mario' in n.lower() for n in names), 'Excluded example found')
        catalogs = []
        for suffix in ('', '_en'):
            text = bundle.read(f'base/assets/examples{suffix}.tsv').decode('utf8')
            require('mario' not in text.lower() and '超级玛丽' not in text, 'Excluded title found')
            catalogs.append([s.split('\t')[1] for s in text.splitlines()])
        projects = {n.split('/')[3] for n in names if n.startswith('base/assets/ondevice/')}
        require(catalogs[0] == catalogs[1] and len(projects) == len(catalogs[0]) and
                set(catalogs[0]) == projects, 'Catalog and project tree disagree')
        require({'glb','hello','triangle','gltf'} <= projects, 'Missing core examples')
        require({'base/assets/sdk.zip', 'base/assets/licenses/NOTICE', 'base/assets/licenses/LICENSE'} <= names,
                'Missing SDK or notices')
        libs = {abi: set() for abi in ABIS}
        for name in sorted(names):
            if name.startswith('base/lib/') and name.endswith('.so'):
                _, _, abi, leaf = name.split('/')
                require(abi in libs, 'Unexpected ABI ' + abi)
                with bundle.open(name) as f:
                    check_elf(f, abi, name)
                libs[abi].add(leaf)
        required = {'libstudio_terminal.so', 'libstudio.so', 'libnative_runner.so', 'libclang-tool.so', 'liblld-tool.so', 'libopenxr_loader.so'}
        require(required <= libs['arm64-v8a'] == libs['x86_64'], 'Compiler, runtime or ABI mismatch')
        require(('spatial' in projects) == ('libspatial_pack_loader.so' in libs['arm64-v8a']), 'Spatial mismatch')
        print(f'{len(projects)} examples, {sum(map(len,libs.values()))} aligned ELF libraries, both ABIs')
        if not preview:
            require(any(re.fullmatch(r'META-INF/[^/]+\.(RSA|EC|DSA)', n) for n in names),
                    'Sign the AAB with the upload key first')
            check_signature(file)
    print('PASS: local preview only, do not upload' if preview else 'PASS: local bundle checks')


if __name__ == '__main__':
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument('bundle', type=Path)
    cli.add_argument('--preview', action='store_true', help='Check the offline preview without signing')
    args = cli.parse_args()
    check(args.bundle, args.preview)
