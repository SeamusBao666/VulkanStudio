"""Materialize the pinned on-device compiler on first Gradle build."""
import json
from pathlib import Path
import subprocess
import sys

tools = Path(__file__).resolve().parents[1] / "native/Experiment/toolchain"
sys.path.insert(0, str(tools))
import pack

# prepare_native.py verifies every output digest before packaging. Do not
# silently replace an existing modified toolchain or rewrite tracked manifests.
for arch, (abi, _) in pack.abis.items():
    manifest = json.loads((tools / f"manifest-{arch}.json").read_bytes())
    if all((tools / "jniLibs" / abi / name).is_file() for name in manifest):
        continue
    if not (tools / f"lock-{arch}.json").is_file():
        raise FileNotFoundError("Missing package lock for " + arch)
    for script in ("download.py", "extract.py"):
        subprocess.run([sys.executable, "-B", tools / script, arch], check=True)
    pack.pack(arch, verify_only=True)
