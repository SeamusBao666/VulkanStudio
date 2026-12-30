"""Install the Android SDK packages CI needs using the preinstalled sdkmanager.

GitHub-hosted Windows runners install the SDK below Program Files, whose spaces break
some NDK Make recipes. Passing --target installs the required packages into a clean
path and lets later workflow steps point ANDROID_HOME there.
"""
import argparse
import os
from pathlib import Path
import shutil
import subprocess
import sys

parser = argparse.ArgumentParser(description=__doc__)
parser.add_argument('--source-sdk', type=Path, default=None)
parser.add_argument('--target', type=Path, default=None)
args = parser.parse_args()

source = args.source_sdk or Path(os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT') or os.environ.get('ANDROID_SDK_HOME', ''))
if not source.is_dir():
    raise SystemExit('ANDROID_HOME / ANDROID_SDK_ROOT is not set to an Android SDK directory')
candidates = sorted((source / 'cmdline-tools').glob('*/bin/sdkmanager*'))
tools = [p for p in candidates if p.is_file() and p.suffix in ('', '.bat', '.cmd')]
if not tools:
    raise SystemExit(f'No sdkmanager found under {source / "cmdline-tools"}')
sdkmanager = tools[0]
target = args.target.resolve() if args.target else source
if target != source:
    target.mkdir(parents=True, exist_ok=True)
    # The preinstalled SDK already accepted the standard licenses. Carry that
    # acceptance over instead of prompting on a non-interactive CI runner.
    source_licenses = source / 'licenses'
    if source_licenses.is_dir():
        shutil.copytree(source_licenses, target / 'licenses', dirs_exist_ok=True)


def run(extra):
    sdk_root = f'--sdk_root={target}'
    if os.name == 'nt':
        command = ['cmd', '/c', str(sdkmanager), *extra, sdk_root]
    else:
        command = [str(sdkmanager), *extra, sdk_root]
    return subprocess.run(command, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.STDOUT)


# AGP 8.13 uses 35.0.0. Installing it on demand switches SDK loaders
# during configuration and fails to resolve platforms;android-37.0.
# The packaging verifiers independently use 36.0.0.
# Android's JSON sources allow offline JVM tests of OAuth and Responses.
packages = ['sources;android-29', 'platforms;android-36', 'platforms;android-37.0', 'build-tools;35.0.0', 'build-tools;36.0.0',
            'platform-tools', 'ndk;27.2.12479018', 'cmake;3.22.1']
result = run(['--install', *packages])
sys.stdout.buffer.write(result.stdout)
if result.returncode:
    raise SystemExit(result.returncode)
if str(target) != str(source):
    print(f'Android SDK ready at {target}')
