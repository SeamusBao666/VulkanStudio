from pathlib import Path
import tarfile, re, io, sys, hashlib
def archive(path):
    with path.open('rb') as ar:
        assert ar.read(8)==b"!<arch>\n"
        while header:=ar.read(60):
            assert header[58:60]==b"`\n"
            length=int(header[48:58])
            if header[:16].startswith(b'data.tar.'):
                return tarfile.open(fileobj=io.BytesIO(ar.read(length)),mode='r|*')
            ar.seek(length+(length%2),1)
if __name__=='__main__':
    for deb in Path('downloads').glob('*_x86_64.deb'):
        print(deb.name)
        with archive(deb) as package:
            for member in package:
                if re.match(r'^\.?/?data/data/com.termux/files/usr/(?:lib/[^/]+\.so[.0-9]*|bin/(?:clang.*|.*lld.*)|share/doc/.*/copyright)$',member.name):
                    print(member.size,member.name,member.linkname)
