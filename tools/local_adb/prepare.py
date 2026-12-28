"""Resolve only the pinned wireless ADB sources and two supported Android ABIs."""
import hashlib, os, shutil, sys, tempfile, urllib.request, zipfile
from pathlib import Path
from upstream import prepare

out = Path(sys.argv[1])
deps = Path(os.environ.get("STUDIO_ADB_DEPS", sys.argv[2]))
deps.mkdir(parents=True, exist_ok=True)
out.mkdir(parents=True, exist_ok=True)
mc = 'https://repo.maven.apache.org/maven2/'
bc = mc + 'org/bouncycastle/'
jp = 'https://jitpack.io/com/github/MuntashirAkon/'
files = {
    'adb-source.jar': (jp+'libadb-android/3.1.1/libadb-android-3.1.1-sources.jar', 'db7a5ace384ea64d44be01fe28574f1aaccde97f1336e67e35f56fa7ad998b9c'),
    'conscrypt.aar': (mc+'org/conscrypt/conscrypt-android/2.5.3/conscrypt-android-2.5.3.aar', '551ae4e301c571760d1791e647db6ed1dcb10d34dcae7aa12b67f220f2ce98d1'),
    'spake.aar': (jp+'spake2-java/spake2-android/2.2.1/spake2-android-2.2.1.aar', '8798fb6c04b5d53a6307ed9481e9afe563227abd4e8b9e917c8514fa850071bb'),
    'bc.jar': (bc+'bcprov-jdk15to18/1.81/bcprov-jdk15to18-1.81.jar', '0ef9c4d9536719aaa1c92a7c694d87981fa9d4d64dd9479cc322a08aebbc651e'),
    'bcpkix.jar': (bc+'bcpkix-jdk15to18/1.81/bcpkix-jdk15to18-1.81.jar', 'aa204a0c8b5f5564bf2b1a055e2550534b24217b23f63ea4cb762c908ff811d9'),
    'bcutil.jar': (bc+'bcutil-jdk15to18/1.81/bcutil-jdk15to18-1.81.jar', '82fc2c3bc17c06a6fc4e28b73adf1601a01b91a97f7b72c0cfbabaf8bf1f3fe7'),
}


def fetch(name):
    url, digest = files[name]
    f = deps / name
    if not f.exists() and sys.argv[3] != "offline":
        with urllib.request.urlopen(url,timeout=60) as resp:
            data = resp.read()
        if hashlib.sha256(data).hexdigest() != digest:
            raise ValueError('Unexpected download '+name)
        with tempfile.NamedTemporaryFile(dir=deps,delete=False) as tmp:
            tmp.write(data)
        Path(tmp.name).replace(f)
    if not f.is_file():
        raise FileNotFoundError(f"Missing {f}. Build online once or set STUDIO_ADB_DEPS.")
    if hashlib.sha256(f.read_bytes()).hexdigest() != digest:
        raise ValueError('Unexpected dependency '+name)
    return f


prepare(fetch('adb-source.jar'), out/'upstream')
for name in ('bc', 'bcpkix', 'bcutil'):
    shutil.copyfile(fetch(name+'.jar'), out/(name+'.jar'))
for name in ('conscrypt','spake'):
    with zipfile.ZipFile(fetch(name+'.aar')) as z:
        (out/(name+'.jar')).write_bytes(z.read('classes.jar'))
        for abi in ('arm64-v8a','x86_64'):
            lib, = [i for i in z.namelist() if i.startswith('jni/'+abi+'/') and i.endswith('.so')]
            dest = out/'jni'/abi/Path(lib).name
            dest.parent.mkdir(parents=True, exist_ok=True)
            dest.write_bytes(z.read(lib))
