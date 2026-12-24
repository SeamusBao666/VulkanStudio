import gzip, re, sys, hashlib, json, subprocess, concurrent.futures, os, shutil
from pathlib import Path
repo="https://packages.termux.dev/apt/termux-main/"
names="clang libllvm lld libc++ libxml2 libffi ncurses zstd libandroid-glob libiconv zlib".split()
HERE=Path(__file__).resolve().parent
VENDOR=Path(os.environ.get('VULKAN_STUDIO_DEB_CACHE', HERE.parents[2]/'prebuilt'/'toolchain-debs')).resolve()
def get(src,dest):
    subprocess.run(["curl.exe" if os.name=="nt" else "curl","-fsSL","--proto","=https","--max-time","300","--connect-timeout","12","--retry","3","-o",str(dest),repo+src],check=True)
def sha(path):
    with path.open("rb") as f: return hashlib.file_digest(f,'sha256').hexdigest()
def acquire(info):
    out=HERE/"downloads"/Path(info["Filename"]).name
    out.parent.mkdir(exist_ok=True)
    if out.exists() and sha(out)==info["SHA256"]:
        print("SHA-256 OK",out,out.stat().st_size,flush=True)
        return
    vendored=VENDOR/out.name
    if vendored.exists():
        if sha(vendored)!=info["SHA256"]:
            raise RuntimeError("Vendored package checksum mismatch: "+str(vendored))
        shutil.copyfile(vendored,out)
        print("Vendored SHA-256 OK",out,out.stat().st_size,flush=True)
        return
    part=out.with_suffix(".partial")
    get(info['Filename'],part)
    if sha(part)!=info["SHA256"]: raise RuntimeError("Checksum mismatch "+str(out))
    part.replace(out)
    print("SHA-256 OK",out,out.stat().st_size,flush=True)
def acquire_all(arch):
    lock=HERE/("lock-"+arch+".json")
    if lock.exists():
        spec=json.loads(lock.read_text())
    else:
        index=HERE/("Packages-"+arch+".gz")
        if not index.exists(): get("dists/stable/main/binary-"+arch+"/Packages.gz",index)
        specs={}
        for section in gzip.open(index,"rt",encoding="utf-8").read().split("\n\n"):
            fields=dict(l.split(": ",1) for l in section.splitlines() if ": " in l)
            if fields.get('Package') in names:
                specs[fields['Package']]={k:fields[k] for k in ("Package","Filename","SHA256","Version","Size")}
        spec=[specs[name] for name in names]
        lock.write_text(json.dumps(spec,indent=2))
    (HERE/"downloads").mkdir(exist_ok=True)
    with concurrent.futures.ThreadPoolExecutor(8) as pool:
        list(pool.map(acquire,spec))
if __name__=="__main__":
    for arch in sys.argv[1:] or ["x86_64","aarch64"]: acquire_all(arch)
