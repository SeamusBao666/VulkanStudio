"""Relocate selected Android-hosted tools to a flat nativeLibraryDir.
Only dynamic strings are changed; ELF headers, segment offsets and executable
code remain unchanged. All renamed strings fit the previous dynamic slots.
"""
import collections, json, re, sys, struct, hashlib
from pathlib import Path

abis={'x86_64':('x86_64',62),'aarch64':('arm64-v8a',183)}
renames={
 'libLLVM.so':'libtvm.so', 'libc++_shared.so':'libtcxx.so',
 'libz.so.1':'libtz.so', 'libzstd.so.1':'libtzstd.so', 'libxml2.so.16':'libtxml2.so',
 'libffi.so':'libtf.so', 'libiconv.so':'libtconv.so',
}
tools={'clang-21':'libclang-tool.so','lld':'liblld-tool.so'}
system={'libc.so','libdl.so','libm.so','liblog.so'}

def info(raw,arch,relocate):
    if raw[:6] != b'\x7fELF\x02\x01' or struct.unpack_from('<H',raw,18)[0] != abis[arch][1]:
        raise ValueError('expected '+arch+' ELF64')
    off=struct.unpack_from('<Q',raw,32)[0]
    step,count=struct.unpack_from('<HH',raw,54)
    loads=[]
    for i in range(count):
        kind,_,offset,vaddr,_,size,_,align=struct.unpack_from('<IIQQQQQQ',raw,off+i*step)
        if kind==2: dyn=offset
        if kind==1: loads.append((offset,vaddr,size,align))
    entries=[]
    while True:
        tag,val=struct.unpack_from('<QQ',raw,dyn)
        if not tag: break
        dyn+=16
        if tag==5: base=val
        if tag==10: length=val
        if tag in (1,14,15,29):entries.append((tag,val))
    start=next(o+(base-v) for o,v,size,_ in loads if v<=base<v+size)
    needed=[]
    soname=None
    for tag,offset in entries:
        ptr=start+offset
        end=raw.index(0,ptr,start+length)
        name=raw[ptr:end].decode('ascii')
        if relocate:
            dest='$ORIGIN' if tag in (15,29) else renames.get(name,name)
            if len(dest)>len(name): raise ValueError('name expansion')
            raw[ptr:end]=dest.encode('ascii').ljust(end-ptr,b'\0')
            name=dest
        if tag==1:needed.append(name)
        if tag==14:soname=name
    return dict(soname=soname,needed=needed,align=min(a for _,_,_,a in loads),
                aligned16k=all(a>=16384 and (o-v)%16384==0 for o,v,_,a in loads))

HERE=Path(__file__).resolve().parent

def pack(arch, *, verify_only=False):
    folder=HERE/'jniLibs'/abis[arch][0]
    folder.mkdir(parents=True,exist_ok=True)
    manifest={}
    for src in sorted((HERE/'raw'/arch).iterdir(), key=lambda p: p.name):
        if src.name.startswith(('libncurses','libandroid-glob')):continue
        raw=bytearray(src.read_bytes())
        before=info(raw,arch,True)
        entry=info(raw,arch,False)
        if before!=entry:raise ValueError('dynamic strings inconsistent')
        name=tools.get(src.name,entry['soname'])
        if not re.fullmatch(r'lib[0-9a-zA-Z+_-]+\.so',name):raise ValueError(name)
        entry.update(original=src.name,size=len(raw),sha256=hashlib.sha256(raw).hexdigest())
        manifest[name]=entry
        (folder/name).write_bytes(raw)
        print(name,entry['align'],entry['needed'])
    seen=set()
    def require(lib):
        if lib in system or lib in seen: return
        seen.add(lib)
        for dep in manifest[lib]['needed']:require(dep)
    for lib in tools.values():require(lib)
    if seen!=set(manifest):raise ValueError('unused: '+str(set(manifest)-seen))
    path=HERE/('manifest-'+arch+'.json')
    if verify_only:
        if json.loads(path.read_bytes())!=manifest:raise ValueError('unexpected toolchain for '+arch)
    else:
        path.write_text(json.dumps(manifest,indent=2))
    print('Ready:',folder,'bytes',sum(f['size'] for f in manifest.values()),'16KiB',all(f['aligned16k'] for f in manifest.values()))
if __name__=='__main__':
    for arch in sys.argv[1:] or abis:pack(arch)
