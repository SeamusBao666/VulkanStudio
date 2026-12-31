"""Compare clean, same-source ARM64 pairs. Does not install or sign any APK."""
from pathlib import Path
import hashlib, json, os, subprocess, zipfile
root=Path(__file__).resolve().parents[3]
sdk=Path(os.environ["ANDROID_HOME"])
aapt=next(iter(sorted((sdk/"build-tools").glob("*/aapt2.exe"),reverse=True)))
so="lib/arm64-v8a/libvicollm.so"
notice="assets/LocalLlama-NOTICES.txt"
def digest(data):
    return hashlib.sha256(data).hexdigest()
def inspect(stem,baseline=False):
    file=root/"apks"/(stem+".apk")
    offline=stem=="local4b-no-network"
    lab=stem=="local4b" or offline
    info=subprocess.check_output([str(aapt),"dump","badging",str(file)],encoding="utf-8",errors="replace")
    pkg="dev.vklab.lab"+(".local4br2" if lab else "")
    if "package: name='"+pkg+"'" not in info or ("android.permission.INTERNET" in info)==offline or "application-debuggable" in info:
        raise ValueError("wrong identity or permissions: "+file.name)
    with file.open("rb") as f:
        row=dict(bytes=file.stat().st_size,sha256=hashlib.file_digest(f,"sha256").hexdigest(),package=pkg,
                 internet=not offline,debuggable="application-debuggable" in info)
    with zipfile.ZipFile(file) as z:
        if z.testzip() is not None:raise ValueError("invalid APK")
        entries={i.filename:(i.CRC,i.file_size,i.compress_size) for i in z.infolist() if not i.filename.startswith("META-INF/")}
        if any(n.endswith((".gguf",".safetensors",".litertlm")) or "mmproj" in n for n in entries):
            raise ValueError("Unexpected model artifact")
        abis={n.split("/")[1] for n in entries if n.startswith("lib/") and n.endswith(".so")}
        if abis!={"arm64-v8a"} or "lib/arm64-v8a/libcodex_app_server.so" not in entries:
            raise ValueError("Missing personal native dependencies or unexpected ABI")
        if not lab and any("导入已传入文件".encode("utf-8") in z.read(n) for n in entries if n.endswith(".dex")):
            raise ValueError("Test-only staging label in personal release")
        if baseline:
            if notice in entries or so in entries: raise ValueError("contaminated baseline")
        else:
            for entry,expected,tag in [(so,root/"jniLibs"/"arm64-v8a"/"libvicollm.so","native"),
                    (notice,Path(__file__).parent/"notices"/"LocalLlama-NOTICES.txt","notice")]:
                data=z.read(entry)
                if data!=expected.read_bytes():raise ValueError("wrong content for "+entry)
                row[tag]=dict(bytes=len(data),compressed=z.getinfo(entry).compress_size,sha256=digest(data))
    return row,entries
lab,online=inspect("local4b")
offline,blocked=inspect("local4b-no-network")
if {n for n in set(online)|set(blocked) if online.get(n)!=blocked.get(n)}!={"AndroidManifest.xml"}:
    raise ValueError("Offline lab differs beyond manifest")

a,first=inspect("personal-noengine",True)
b,second=inspect("personal-unsigned")
changes=sorted(n for n in set(first)|set(second) if first.get(n)!=second.get(n))
if set(changes)!={so,notice}:
    raise ValueError("Review non-identical build inputs: "+repr(changes[:10]))
if lab["native"]["sha256"]!=b["native"]["sha256"]:
    raise ValueError("Lab and personal engine differ")
out=dict(lab=lab,noInternet=offline,personal=dict(without=a,withEngine=b,delta=b["bytes"]-a["bytes"],changedEntries=changes))
print(json.dumps(out,indent=2))
(root/"results"/"packages.json").write_text(json.dumps(out,indent=2)+"\n",encoding="utf-8")
