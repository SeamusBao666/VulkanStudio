"""Install the Android SDK packages CI needs using whichever sdkmanager is preinstalled."""
import os
from pathlib import Path
import subprocess
import sys

sdk = Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or os.environ.get('ANDROID_SDK_HOME', ''))
if not sdk.is_dir():
    raise SystemExit('ANDROID_HOME / ANDROID_SDK_ROOT is not set to an Android SDK directory')
candidates = sorted((sdk / 'cmdline-tools').glob('*/bin/sdkmanager*'))
tools = [p for p in candidates if p.is_file() and p.suffix in ('', '.bat', '.cmd')]
if not tools:
    raise SystemExit(f'No sdkmanager found under {sdk / "cmdline-tools"}')
sdkmanager = tools[0]


def run(args):
    command = ['cmd', '/c', str(sdkmanager), *args] if os.name == 'nt' else [str(sdkmanager), *args]
    return subprocess.run(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


# GitHub-hosted Android SDK images already provide the standard SDK licenses.
packages = ['platforms;android-36', 'build-tools;36.0.0', 'platform-tools', 'ndk;27.2.12479018', 'cmake;3.22.1']
result = run(['--install', *packages])
sys.stdout.buffer.write(result.stdout)
raise SystemExit(result.returncode)
