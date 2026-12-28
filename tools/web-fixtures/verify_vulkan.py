"""Rebuild only the reviewed Aperture sample from a Studio ZIP and compare actual Vulkan readback.
Requires a compiler, Vulkan ICD/loader/headers, glslc, spirv-val and ffmpeg. Never invokes the APK.
"""
import argparse
from hashlib import sha256
from pathlib import Path
import subprocess
import tempfile
from zipfile import ZipFile

ROOT=Path(__file__).resolve().parents[2]

def checked(test,what):
    if not test:
        raise ValueError(what)

def digest(data):
    return sha256(data).hexdigest()

def run(cmd,cwd,**kw):
    return subprocess.run([str(x) for x in cmd],cwd=cwd,check=True,timeout=40,**kw)

def verify(args,work):
    sample=ROOT/"samples/research"
    preset=(ROOT/"app/src/main/assets/libraries/earcut.json").read_bytes()
    header="include/earcut/earcut.hpp"
    license_path="third_party/earcut/LICENSE.txt"
    receipt="third_party/earcut/library.json"
    expected={p:digest((sample/p).read_bytes()) for p in ("main.cpp","palette.hpp","aperture.comp")}
    expected.update({header:"3b838bc3f643d34ced850b6d53b19e2d9abdf6c2c067425b02868d131379b3cc",
        license_path:"828f2aed51b6526881a236758ec9b08cd69928fbfc70346d9d44a0b3a3444fe1",receipt:digest(preset)})
    with ZipFile(args.project) as z:
        names=[f.filename for f in z.infolist() if not f.is_dir()]
        checked(len(set(names))==len(names) and set(names)==set(expected)|{"project.json"},"unexpected project contents")
        for key,pin in expected.items():
            checked(z.getinfo(key).file_size<=32768,key)
            source=z.read(key)
            checked(digest(source)==pin,"unreviewed source "+key)
            dest=work/key
            dest.parent.mkdir(exist_ok=True,parents=True)
            dest.write_bytes(source)
            print("Verified",key,pin,flush=True)
    run(["glslc","--target-env=vulkan1.1","aperture.comp","-o","shader.spv"],work)
    run(["spirv-val","--target-env","vulkan1.1","shader.spv"],work)
    spv=(work/"shader.spv").read_bytes()
    print("Compiled SPIR-V",digest(spv),flush=True)
    if args.studio_shader:
        checked(args.studio_shader.stat().st_size==len(spv) and args.studio_shader.read_bytes()==spv,
                "shader differs from Studio build (use the same shaderc version)")
        print("Byte match with Studio shader from cold reimport",flush=True)
    words=",".join(hex(int.from_bytes(spv[i:i+4],"little")) for i in range(0,len(spv),4))
    (work/"studio_assets.hpp").write_text(
        "#include <stdint.h>\nnamespace studio { constexpr uint32_t aperture_comp[]={"+words+"}; }\n")
    run(["g++","-std=c++17","-O2","-Wall","-Wextra","-Wno-missing-field-initializers",
        "-Iinclude","-I"+str(args.vulkan_include.resolve()),"main.cpp","-l:libvulkan.so.1","-o","render"],work)
    run(["./render"],work)
    raw=(work/"aperture.rgba").read_bytes()
    checked(len(raw)==320*240*4,"readback length")
    expected_bytes=run(["ffmpeg","-v","error","-nostdin","-i",args.reference.resolve(),
        "-frames:v","1","-f","rawvideo","-pix_fmt","rgba","-threads","1","pipe:1"],work,stdout=subprocess.PIPE).stdout
    checked(len(expected_bytes)==len(raw),"reference dimensions")
    mismatches=sum(raw[i:i+4]!=expected_bytes[i:i+4] for i in range(0,len(raw),4))
    print("Reference SHA256",digest(expected_bytes),"Vulkan SHA256",digest(raw))
    print("Readback pixels",len(raw)//4,"mismatches",mismatches)
    checked(not mismatches,"unexpected pixels")
    run(["ffmpeg","-v","error","-nostdin","-y","-f","rawvideo","-s","320x240","-pix_fmt","rgba",
        "-i","aperture.rgba","-frames:v","1","-threads","1",args.output.resolve()],work)
    print("Saved verified Vulkan readback",args.output.name)

if __name__=="__main__":
    cli=argparse.ArgumentParser(description=__doc__)
    cli.add_argument("project",type=Path)
    cli.add_argument("reference",type=Path)
    cli.add_argument("output",type=Path)
    cli.add_argument("--vulkan-include",type=Path,default=Path("/usr/include"))
    cli.add_argument("--studio-shader",type=Path,help="Require equality with the cold build, never execute an unverified blob")
    args=cli.parse_args()
    with tempfile.TemporaryDirectory() as temp:
        verify(args,Path(temp))
