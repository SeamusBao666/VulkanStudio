"""Compare public Spatial files with a checkout, Git history, SDK ZIP or Studio APK."""
import argparse
from collections import Counter
from hashlib import sha256
from io import BytesIO
import json
from pathlib import Path
import subprocess
from zipfile import BadZipFile, ZipFile

ROOT = Path(__file__).resolve().parents[1]
PREFIX = 'native/Spatial/'
HEADERS = {'include/' + name for name in ('SpatialPack.h', 'SpatialPackLoader.h', 'SpatialPackValidator.h')}
LOADERS = {f'lib/{abi}/libspatial_pack_loader.so': f'libs/release/{abi}/libspatial_pack_loader.so'
           for abi in ('arm64-v8a', 'x86_64')}
FILES = HEADERS | set(LOADERS.values())
HASHES = json.loads((ROOT / 'native/spatial-public.json').read_text(encoding='utf-8'))


def verify(data, key, origin):
    if sha256(data).hexdigest() != HASHES[key]:
        raise ValueError(f'{origin}: public SDK checksum mismatch for {key}')


def candidate(path):
    """Catch misplaced headers, loader binaries, archives and test packages."""
    path = path.lower().replace('\\', '/')
    name = path.rsplit('/', 1)[-1]
    return ((name.startswith('spatialpack') and name.endswith(('.h', '.hpp'))) or
            (name.startswith('libspatial_pack') and name.endswith('.so')) or
            name.endswith(('.aar', '.apk', '.aab', '-header.zip')) or
            name == 'public_loader.zip' or path.startswith(PREFIX.lower()))


def check_members(archive, required, origin):
    actual = Counter(n for n in archive.namelist() if candidate(n) and not n.endswith('/'))
    if actual != Counter(required.keys()):
        raise ValueError(f'{origin}: unexpected, missing or duplicate Spatial files: {dict(actual)}')
    for name, key in required.items():
        verify(archive.read(name), key, origin)


def check_sdk(data, origin, enabled):
    with ZipFile(BytesIO(data)) as sdk:
        check_members(sdk, {n: n for n in HEADERS} if enabled else {}, origin)


def check_apk(path, enabled):
    with ZipFile(path) as apk:
        check_members(apk, LOADERS if enabled else {}, path)
        if apk.namelist().count('assets/sdk.zip') != 1:
            raise ValueError(f'{path}: expected one assets/sdk.zip')
        check_sdk(apk.read('assets/sdk.zip'), f'{path}!assets/sdk.zip', enabled)
    print(f'PASS {path}: Spatial {"public" if enabled else "absent"}')


def git(*args):
    return subprocess.check_output(['git', *args], cwd=ROOT)


def check_history(refs):
    if git('rev-parse', '--is-shallow-repository').strip() == b'true':
        raise ValueError('History checks require a full clone')
    commits = git('rev-list', '--end-of-options', *refs, '--').decode().splitlines()
    checked = set()
    with_sdk = 0
    for commit in commits:
        found = {}
        sdk = None
        for row in git('ls-tree', '-rz', commit).split(b'\0'):
            if not row:
                continue
            meta, raw = row.split(b'\t', 1)
            path = raw.decode('utf-8', 'surrogateescape')
            oid = meta.split()[-1].decode()
            if path == 'app/src/main/assets/sdk.zip':
                sdk = oid
            elif candidate(path):
                if not path.startswith(PREFIX) or path[len(PREFIX):] not in FILES:
                    raise ValueError(f'{commit}: unexpected SDK or package path {path}')
                found[path[len(PREFIX):]] = oid
        if found and found.keys() != FILES:
            raise ValueError(f'{commit}: incomplete Spatial file set')
        with_sdk += bool(found)
        for key, oid in found.items():
            if (key, oid) not in checked:
                verify(git('cat-file', 'blob', oid), key, commit)
                checked.add((key, oid))
        # The Vibe Lab branch also carries prebuilt Android SDK assets.
        if sdk and (bool(found), sdk) not in checked:
            check_sdk(git('cat-file', 'blob', sdk), f'{commit}:sdk.zip', bool(found))
            checked.add((bool(found), sdk))
    print(f'PASS {len(commits)} commits, {with_sdk} with the public SDK')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--public-zip', type=Path, help='Original public_loader.zip, read locally')
    parser.add_argument('--apk', type=Path, help='Require the public SDK in a Studio APK')
    parser.add_argument('--without-spatial', action='store_true', help='Require an APK without Spatial SDK files')
    parser.add_argument('--history', nargs='+', metavar='REF', help='Check ancestors of Git refs')
    args = parser.parse_args()
    if args.without_spatial and not args.apk:
        parser.error('--without-spatial needs --apk')
    if HASHES.keys() != FILES:
        raise ValueError('Expected three public headers and two release loaders in spatial-public.json')
    for key in FILES:
        verify((ROOT / PREFIX / key).read_bytes(), key, 'checkout')
    print('PASS checkout: 3 headers and 2 release loaders')
    if args.public_zip:
        with ZipFile(args.public_zip) as archive:
            # The vendor archive also contains unshipped debug symbols.
            for key in FILES:
                if archive.namelist().count(key) != 1:
                    raise ValueError(f'{args.public_zip}: missing or duplicate {key}')
                verify(archive.read(key), key, args.public_zip)
        print(f'PASS {args.public_zip}: all five release files match')
    if args.apk:
        check_apk(args.apk, not args.without_spatial)
    if args.history:
        check_history(args.history)


if __name__ == '__main__':
    try:
        main()
    except (OSError, BadZipFile, ValueError, subprocess.CalledProcessError) as exc:
        raise SystemExit(f'Spatial check failed: {exc}')
