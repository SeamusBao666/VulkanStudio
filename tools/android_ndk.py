"""Locate the host executables in a side-by-side Android NDK."""
import os
from pathlib import Path
import platform

NDK_VERSION = '27.2.12479018'


def ndk_path():
    sdk = os.environ.get('ANDROID_HOME') or os.environ.get('ANDROID_SDK_ROOT')
    if not sdk:
        raise SystemExit('Set ANDROID_HOME to the Android SDK directory or pass --ndk.')
    return Path(sdk) / 'ndk' / NDK_VERSION


def host_tag(ndk):
    system = platform.system()
    cpu = platform.machine().lower()
    prefixes = {'Windows': 'windows', 'Linux': 'linux', 'Darwin': 'darwin'}
    if system not in prefixes:
        raise SystemExit(f'Unsupported NDK host: {system} {cpu}')
    arch = 'arm64' if cpu in ('arm64', 'aarch64') else 'x86_64'
    candidates = [f'{prefixes[system]}-{arch}']
    # The macOS r27c distribution uses the darwin-x86_64 directory on Apple Silicon too.
    if system in ('Darwin', 'Windows') and arch == 'arm64':
        candidates.append(f'{prefixes[system]}-x86_64')
    prebuilt = ndk / 'toolchains/llvm/prebuilt'
    for tag in candidates:
        if (prebuilt / tag / 'bin' / executable('clang')).is_file():
            return tag
    raise SystemExit(f'No host NDK toolchain in {prebuilt} for {system} {cpu}; tried {candidates}.')


def executable(name):
    return name + ('.exe' if os.name == 'nt' else '')
