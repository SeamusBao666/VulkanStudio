from archive import archive
from pathlib import Path
import re,sys
HERE=Path(__file__).resolve().parent
arch=sys.argv[1]
out=HERE/'raw'/arch
out.mkdir(exist_ok=True,parents=True)
for deb in (HERE/'downloads').glob('*_'+arch+'.deb'):
    with archive(deb) as package:
        for item in package:
            name=item.name.removeprefix('./data/data/com.termux/files/usr/')
            if not item.isfile(): continue
            if re.match(r'bin/(clang-21|lld)$|lib/(libclang-cpp|libLLVM.*|libc\+\+_shared|libzstd|libandroid-glob|libiconv|libz|libffi|libncursesw|libxml2)\.so[.0-9]*$',name):
                f=out/Path(name).name
                f.write_bytes(package.extractfile(item).read())
                print(f,item.size)
