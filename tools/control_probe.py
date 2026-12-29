"""Run isolated standard or Review instrumentation on the project’s signed-out Git36 emulator."""
import argparse
import os
from pathlib import Path
import re
import subprocess

ROOT = Path(__file__).resolve().parents[1]
PACKAGE = "dev.vklab.lab.atomtrial18"
SERIAL = "emulator-5574"


def adb(*args, timeout=120):
    return subprocess.check_output(["adb", "-s", SERIAL, *args], cwd=ROOT, timeout=timeout).decode("utf-8").replace("\r", "")


def check_device():
    if (adb("emu", "avd", "name").splitlines()[0] != "VulkanStudio_Git36"
            or adb("shell", "getprop", "ro.boot.qemu").strip() != "1"
            or adb("shell", "getprop", "ro.build.version.sdk").strip() != "36"
            or adb("shell", "getprop", "ro.product.cpu.abi").strip() != "x86_64"
            or adb("shell", "dumpsys account | grep -E '^ *Accounts: [0-9]+'").strip() != "Accounts: 0"):
        raise SystemExit("Expected signed-out VulkanStudio_Git36 API 36 x86_64 on " + SERIAL)


def install():
    if adb("shell", "pm", "list", "packages", PACKAGE).strip():
        raise SystemExit("Probe package name already in use. Preserve that installation.")
    exe = "aapt.exe" if os.name == "nt" else "aapt"
    aapt = Path(os.environ["ANDROID_HOME"]) / "build-tools/36.0.0" / exe
    apks = [(ROOT / "app/build/outputs/apk" / sub, PACKAGE + suffix) for sub, suffix in (
        ("debug/app-debug.apk", ""), ("androidTest/debug/app-debug-androidTest.apk", ".test"))]
    for file, package in apks:
        info = subprocess.check_output([aapt, "dump", "badging", file]).decode("utf-8")
        if not info.startswith(f"package: name='{package}'"):
            raise SystemExit("Build with -PcontrolProbe first")
    for file, _ in apks:
        if "Success" not in adb("install", "-t", str(file)):
            raise SystemExit("Probe install failed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--install", action="store_true")
    parser.add_argument("--evidence", type=Path)
    parser.add_argument("--expect-variant", choices=("standard", "review"), default="standard")
    parser.add_argument("scenarios", nargs="*")
    args = parser.parse_args()
    check_device()
    if args.install:
        install()
    failed = []
    for mode in args.scenarios or ["shell", "terminal", "settings", "sdk", "rename", "round", "managed", "switch", "pending", "manual", "local", "search", "browser",
                                   "git", "flow", "files", "budget", "deny", "source"]:
        if not re.fullmatch("[a-z]+", mode):
            raise SystemExit("Invalid mode")
        check_device()
        result = adb("shell", "am", "instrument", "-w", "-e", "probe", mode,
                     PACKAGE + ".test/dev.vklab.lab.ControlProbe", timeout=180)
        print(mode, result, flush=True)
        if args.evidence:
            args.evidence.mkdir(exist_ok=True, parents=True)
            (args.evidence / (mode + ".txt")).write_text(result, encoding="utf-8")
        lines = result.splitlines()
        if f"INSTRUMENTATION_RESULT: variant={args.expect_variant}" not in lines:
            raise SystemExit(f"Expected {args.expect_variant} instrumentation for {mode}")
        if "INSTRUMENTATION_CODE: -1" not in lines or f"INSTRUMENTATION_RESULT: passed={mode}" not in lines:
            failed.append(mode)
    if failed:
        raise SystemExit("Failed: " + ", ".join(failed))


if __name__ == "__main__":
    main()
