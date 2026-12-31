"""Check the actual Play bundle. Usage: python tools/verify_play.py FILE.aab [--preview]."""
import argparse
from pathlib import Path
import os
import re
import shutil
import struct
import subprocess
import tempfile
from zipfile import ZipFile

if __package__:
    from .verify_editor import check_editor
else:
    from verify_editor import check_editor

ROOT = Path(__file__).resolve().parents[1]
ABIS = {'arm64-v8a': 183, 'x86_64': 62}
BRAND = 'VicoFun'
SLOGAN = '体验 Vibe Coding 的乐趣'


def require(ok, message):
    if not ok:
        raise ValueError(message)


def aapt2():
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    if sdk:
        exe = 'aapt2.exe' if os.name == 'nt' else 'aapt2'
        for tool in sorted((Path(sdk)/'build-tools').glob('*/' + exe), reverse=True):
            if tool.is_file():
                return tool
    tool = shutil.which('aapt2')
    require(tool, 'Set ANDROID_HOME to an SDK with Android Build Tools or add aapt2 to PATH')
    return tool


def check_branding(apk):
    """Check the shipping identity only. Isolated preview packages have their own labels."""
    tool = aapt2()
    badging = subprocess.check_output([tool, 'dump', 'badging', apk], encoding='utf8')
    require(badging.startswith("package: name='dev.vklab.lab' "), 'Wrong application ID')
    labels = dict(re.findall(r"^application-label([^:\n]*):'([^'\n]*)'$", badging, re.M))
    require({'', '-zh'} <= labels.keys() and set(labels.values()) == {BRAND},
            'Expected the VicoFun application label in default English, Chinese and all fallbacks')
    launcher = re.findall(r"^launchable-activity: name='([^']+)'\s+label='([^']*)'", badging, re.M)
    require(len(launcher) == 1 and launcher[0][0] == 'dev.vklab.lab.StudioActivity'
            and launcher[0][1] in ('', BRAND), 'Unexpected launcher activity or label')

    # Inspect display resources. DEX, SDK headers and model metadata also contain historical
    # names (MCP IDs, the legacy project reader, asset descriptors, original GLB generators).
    resources = subprocess.check_output([tool, 'dump', 'resources', apk], encoding='utf8')
    blocks = re.split(r'(?m)^\s*resource 0x\w+ ', resources)
    strings = {block.partition('\n')[0]: block for block in blocks if block.startswith('string/')}
    for key in ('ui_about_app', 'ui_describe_task', 'play_report_notice', 'cli_intro', 'api_saved', 'ui_about_intro'):
        for locale in ('', 'zh'):
            expected = (SLOGAN if locale else 'Vibe Coding') if key == 'ui_about_intro' else BRAND
            require(re.search(r'(?m)^\s*\(' + locale + r'\) "[^\n]*' + re.escape(expected),
                              strings.get('string/' + key, '')), f'Wrong {locale or "default"} text for {key}')
    print('PASS VicoFun launcher, application ID and English/Chinese resources')


def check_listing(archive, prefix=''):
    play = ROOT/'distribution/play'
    packaged = prefix == 'base/' or any(n.startswith('assets/play/') for n in archive.namelist())
    for lang, locale in [('en', 'en-US'), ('zh', 'zh-CN')]:
        folder = play/'listing'/locale
        title, short, full = [(folder/(key + '.txt')).read_text(encoding='utf8').strip()
                              for key in ('title', 'short_description', 'full_description')]
        policy_file = f'privacy-{lang}.txt'
        policy = (play/policy_file).read_text(encoding='utf8')
        if packaged:
            content = archive.read(prefix + 'assets/play/' + policy_file).decode('utf8')
            require(content.splitlines() == policy.splitlines(), f'Stale {lang} policy')
        require(title == BRAND and policy.startswith(BRAND + ' '), f'Wrong {locale} Play title or policy')
        require(short and full and (lang != 'zh' or SLOGAN in full), f'Incomplete {locale} Play listing')
        for text in (short, full, policy):
            require(not re.search(r'Vulkan[ -]Studio\b|VicoFun', text.replace(BRAND, ''), re.I),
                    f'Old or incorrectly capitalized brand in {locale} Play text')
    print('PASS Play listing and privacy text' + (' including packaged copies' if packaged else ''))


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


def check_abis(archive, prefix=''):
    libs = {abi: set() for abi in ABIS}
    for name in archive.namelist():
        if name.startswith(prefix + 'lib/') and name.endswith('.so'):
            _, abi, leaf = name[len(prefix):].split('/')
            require(abi in libs, 'Unexpected ABI ' + abi)
            require(leaf not in libs[abi], 'Duplicate library ' + name)
            with archive.open(name) as f:
                check_elf(f, abi, name)
            libs[abi].add(leaf)
    required = {'libstudio_terminal.so', 'libstudio.so', 'libnative_runner.so', 'libclang-tool.so',
                'liblld-tool.so', 'libopenxr_loader.so'}
    require(required <= libs['arm64-v8a'] == libs['x86_64'], 'Compiler, runtime or ABI mismatch')
    print(f'{sum(map(len, libs.values()))} aligned ELF libraries, both ABIs')
    return libs['arm64-v8a']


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
        for name in names:
            if name.endswith(".dex"):
                dex = bundle.read(name)
                require(not any(marker in dex for marker in (
                    b"Ldev/vklab/lab/GithubRelease;", b"Ldev/vklab/lab/UpdateApk;",
                    b"Ldev/vklab/lab/UpdateSource;", b"vicofun-update.json")),
                    "Direct updater found in Play bundle")
        manifest = bundle.read('base/manifest/AndroidManifest.xml')
        # AAPT2 can inspect the base module's compiled protobuf files without converting
        # the bundle or generating a signed APK. No code or assets are extracted.
        with tempfile.TemporaryDirectory() as folder:
            base = Path(folder)/'base.apk'
            with ZipFile(base, 'w') as apk:
                apk.writestr('AndroidManifest.xml', manifest)
                apk.writestr('resources.pb', bundle.read('base/resources.pb'))
            check_branding(base)
        check_listing(bundle, 'base/')
        require(b'REQUEST_INSTALL_PACKAGES' not in manifest and b'ApkInstaller' not in manifest,
                'Direct installation must stay out of the Play manifest')
        require((b'-play-preview' in manifest) == preview, 'Wrong build for this verification mode')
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
        libs = check_abis(bundle, 'base/')
        require(('spatial' in projects) == ('libspatial_pack_loader.so' in libs), 'Spatial mismatch')
        print(f'{len(projects)} examples')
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
