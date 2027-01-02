"""Reproduce the DSH lock from reviewed R3 npm metadata, without network or package execution."""
import argparse
import base64
from collections import Counter
import hashlib
import json
from pathlib import Path, PurePosixPath
import re
import tarfile

from cryptography.hazmat.primitives import hashes, serialization
from cryptography.hazmat.primitives.asymmetric import ec

# npm registry verification keys, also pinned by Node.js Corepack 0.34.6. These are public.
# https://registry.npmjs.org/-/npm/v1/keys
KEYS = {
    'SHA256:DhQ8wR5APBvFHLF/+Tc+AYvPOdTpcIDqOhxsBHRwC7U':
        'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEY6Ya7W++7aUPzvMTrezH6Ycx3c+HOKYCcNGybJZSCJq/fd7Qa8uuAKtdIkUQtQiEKERhAmE5lMMJhP8OkDOa2g==',
    'SHA256:jl3bwswu80PjjokCgh0o2w5c2U4LhQAE57gj9cz1kzA':
        'MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAE1Olb3zMAFFxXKHiIkQO5cJ3Yhl5i6UPp+IhuteBJbuHcA5UogKo0EWtlWwW6KSaKoTNEYL7JlCQiVnkhBktUgg==',
}
ROOTS = ('app-boot sdk-jsonrpc-server deepseek-auth llm-deepseek-api-key session-projection llm '
         'session-store system-prompt tools tool-registry-native agent agent-loop session-data-persisted mcp-client')
VERSION = '0.4.0-rc.2'
MANIFEST = Path(__file__).resolve().parents[3]/'app/src/cliProduct/assets/dsh/lock.json'
LOCK_SHA = '96adc7b70d8ef7fc06980b23e45a1218861cc9575c407169b55a70e59ce037ee'


def content(cache, integrity):
    alg, b64 = integrity.split('-', 1)
    pin = base64.b64decode(b64, validate=True).hex()
    path = cache/'content-v2'/alg/pin[:2]/pin[2:4]/pin[4:]
    assert hashlib.new(alg, path.read_bytes()).hexdigest() == pin
    return path


def check_registry(cache, name, entry):
    version = entry['version']
    integrity = entry['integrity']
    prefix = 'https://registry.npmjs.org/'
    assert entry['resolved'] == f"{prefix}{name}/-/{name.split('/')[-1]}-{version}.tgz"
    key = 'make-fetch-happen:request-cache:' + prefix + name.replace('/', '%2f')
    pin = hashlib.sha256(key.encode()).hexdigest()
    index = cache/'index-v5'/pin[:2]/pin[2:4]/pin[4:]
    record = json.loads(index.read_bytes().splitlines()[-1].split(b'\t')[-1])
    assert record['key'] == key
    metadata = json.loads(content(cache, record['integrity']).read_bytes())
    dist = metadata['versions'][version]['dist']
    assert dist['integrity'] == integrity and dist['tarball'] == entry['resolved']
    signed = f'{name}@{version}:{integrity}'.encode()
    assert dist['signatures']
    for item in dist['signatures']:
        keyid = item['keyid']
        if keyid.startswith('SHA256:jl3b'):
            # Historical signatures only. Registry publication times are metadata, not signed timestamps.
            assert metadata['time'][version] < '2025-01-29T00:00:00.000Z'
        public_key = serialization.load_der_public_key(base64.b64decode(KEYS[keyid]))
        public_key.verify(base64.b64decode(item['sig'], validate=True), signed, ec.ECDSA(hashes.SHA256()))
    return dist['signatures'][0]['keyid']


def closure(old):
    raw = (old/'android-arm64/package-lock.json').read_bytes()
    assert hashlib.sha256(raw).hexdigest() == LOCK_SHA
    lock = json.loads(raw)['packages']
    plan = (old/'android-arm64/dry-run.json').read_text('utf-8-sig')
    android = {Path(i['path']).relative_to(old/'android-arm64').as_posix() for i in json.loads(plan[plan.index('{'):])['add']}
    todo = ['node_modules/@deepseek-ai/dsh-' + p for p in ROOTS.split()]
    assert all(lock[key]['version'] == VERSION for key in todo)
    picked = {}
    while todo:
        key = todo.pop()
        if key in picked:
            continue
        assert key in android
        entry = picked[key] = lock[key]
        assert not entry.get('hasInstallScript')
        for kind in ('dependencies', 'optionalDependencies', 'peerDependencies'):
            for dep in entry.get(kind, {}):
                root = key
                while True:
                    target = (root + '/' if root else '') + 'node_modules/' + dep
                    if target in android:
                        todo.append(target)
                        break
                    if not root:
                        assert (kind == 'optionalDependencies' or dep in entry.get('optionalDependencies', {})
                                or entry.get('peerDependenciesMeta', {}).get(dep, {}).get('optional')), dep
                        break
                    root = root.rsplit('/node_modules/', 1)[0] if '/node_modules/' in root else ''
    assert len(picked) == 151
    return picked


def generate(old):
    cache = old/'npm-cache/_cacache'
    rows, files = [], {}
    keys, licenses = Counter(), Counter()
    notices = []
    for key, entry in sorted(closure(old).items()):
        name = key.split('node_modules/')[-1]
        keys[check_registry(cache, name, entry)] += 1
        archive = content(cache, entry['integrity'])
        license_id = entry['license']
        assert license_id in ('MIT', 'ISC', 'BSD-3-Clause', 'Apache-2.0', '0BSD')
        licenses[license_id] += 1
        assert entry['integrity'].startswith('sha512-')
        rows.append([key.removeprefix('node_modules/'), entry['version'], license_id,
                     archive.stat().st_size, entry['integrity'][7:]])
        manifest = None
        licensed = False
        with tarfile.open(archive, 'r|gz') as tar:
            for m in tar:
                if m.isdir():
                    continue
                assert m.isfile() and m.name.startswith('package/') and re.fullmatch(r'[a-zA-Z0-9_.$@+/-]+', m.name)
                path = PurePosixPath(key, *PurePosixPath(m.name).parts[1:])
                assert '..' not in path.parts and path.suffix not in ('.node', '.so', '.wasm', '.exe')
                data = tar.extractfile(m).read()
                if m.name == 'package/package.json':
                    manifest = json.loads(data)
                if path.name.lower().startswith(('license', 'licence', 'copyright', 'copying', 'notice')):
                    assert data.strip()
                    notices.append(path)
                    licensed |= path.parent == PurePosixPath(key)
                assert path.as_posix() not in files
                files[path.as_posix()] = len(data), hashlib.sha256(data).digest()
        assert licensed and manifest and manifest['name'] == name and manifest['version'] == entry['version']
        assert manifest['license'] == license_id
        assert not set(manifest.get('scripts', {})).intersection(('preinstall', 'install', 'postinstall'))
    assert len(files) == 6106 and sum(n for n, _ in files.values()) == 48507354
    assert sum(p[3] for p in rows) == 10982723
    assert len(notices) == 154
    tree = hashlib.sha256()
    for path, (_, digest) in sorted(files.items()):
        tree.update(path.encode() + b'\0' + digest)
    result = dict(version=VERSION, files=len(files), bytes=sum(n for n, _ in files.values()),
                  tree=tree.hexdigest(), packages=rows)
    print('npm registry signatures by package', dict(keys))
    print('licenses', dict(licenses), 'notice files', len(notices))
    print('packages', len(rows), 'files', result['files'], 'bytes', result['bytes'], 'tree', result['tree'])
    return (json.dumps(result, separators=(',', ':')) + '\n').encode()


if __name__ == '__main__':
    if not __debug__:
        raise RuntimeError('Do not use -O')
    parser = argparse.ArgumentParser()
    parser.add_argument('r3', type=Path, help='R3 lab with Android plan, npm lock and cached tarballs')
    parser.add_argument('--write', action='store_true', help='regenerate the reviewed lock file')
    args = parser.parse_args()
    payload = generate(args.r3.resolve())
    print('lock.json bytes', len(payload), 'sha256', hashlib.sha256(payload).hexdigest())
    if args.write:
        MANIFEST.write_bytes(payload)
    else:
        assert payload == MANIFEST.read_bytes()
