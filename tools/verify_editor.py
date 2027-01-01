"""Verify the editor's shared runtime in built APKs and Android App Bundles."""
import hashlib
from pathlib import Path
from zipfile import ZipFile

if __package__:
    from .codex_android.distribution import verify_apk
else:
    from codex_android.distribution import verify_apk


def check_editor(archive: ZipFile, prefix: str = "", *, codex=False, abis=("arm64-v8a", "x86_64")):
    files = {n[len(prefix):] for n in archive.namelist() if n.startswith(prefix)}
    for abi in abis:
        if f"lib/{abi}/libstudio_terminal.so" not in files:
            raise ValueError(f"Missing interactive terminal for {abi}")
    service = ("root/" if prefix else "") + "META-INF/services/dev.vklab.lab.AgentDriver"
    if service in files or archive.read(prefix + service + "$Adk").decode().strip() != "dev.vklab.lab.agent.AdkDriver":
        raise ValueError("Unexpected or missing built-in Agent service")
    if "assets/licenses/ADK.txt" not in files:
        raise ValueError("Missing ADK license")
    for name in ("NOTICE", "NOTICE.toolchain"):
        if not archive.read(prefix + f"assets/licenses/Android-NDK-{name}.txt").strip():
            raise ValueError(f"Empty NDK {name}")
    root = Path(__file__).resolve().parents[1]
    for name in ("LICENSE", "NOTICE"):
        text = archive.read(prefix + "assets/licenses/" + name)
        if text != (root / name).read_bytes():
            raise ValueError("Stale VicoFun " + name)
        if name == "LICENSE" and hashlib.sha256(text).hexdigest() != (
                "cfc7749b96f63bd31c3c42b5c471bf756814053e847c10f3eb003417bc523d30"):
            raise ValueError("Expected the original Apache License 2.0")
    source = "assets/licenses/sources/libiconv-1.19.1.tgz"
    if source not in files or "assets/licenses/sources/pack.py.txt" not in files:
        raise ValueError("Missing libiconv source or relocation script")
    with archive.open(prefix + source) as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != "9a06844846d664d7122161700c10a64480d7c7bcead3091925a785b38c91edab":
            raise ValueError("Changed libiconv source")
    if codex and not prefix:
        verify_apk(archive)
    elif any(n.endswith("/libcodex_app_server.so") or n.startswith("assets/codex-licenses/") for n in files):
        raise ValueError("Codex artifacts in Lite or Play output")
    if {"assets/aarch64.bin", "assets/x86_64.bin"}.intersection(files):
        raise ValueError("Probe payload in application")
    if any(n.endswith(("/libconscrypt_jni.so", "/libspake2.so"))
           or n.startswith("assets/licenses/local-adb/") for n in files):
        raise ValueError("Retired wireless control dependency")

    # ADB invitation and port forwarding are MCP connectivity, independent
    # of the retired pairing UI and external device control transport.
    required = ("AdbInvitation", "McpRoute", "McpSession", "McpServer", "AndroidShell",
                "BrowserSession", "BrowserPolicy", "WebDock", "PersonalWindow",
                "SharedPageView", "WebBookmarks", "SharedLibraries", "FeedbackPanel", "FeedbackClient",
                "FeedbackData")
    forbidden = ("AdbClient", "LocalAdb", "DeviceSetup", "AdbControl", "AdbPolicy",
                 "DeviceTarget", "ControlRequest", "ControlProbe", "StudioAiChecks", "DriverChecks",
                "CodexPlanUiChecks", "CodexLicenseChecks", "CodexUiChecks", "CodexTlsChecks", "ProviderContract", "DraftUndoChecks",
                 "FeedbackChecks", "FeedbackFrameChecks", "FeedbackDataChecks")

    def descriptor(name):
        return f"Ldev/vklab/lab/{name};".encode()

    missing = set(required)
    for name in files:
        if not name.endswith(".dex"):
            continue
        dex = archive.read(prefix + name)
        if (b"Lio/github/muntashirakon/adb/" in dex or b"Lai/koog/" in dex
                or descriptor("agent/KoogDriver") in dex or any(descriptor(t) in dex for t in forbidden)):
            raise ValueError(f"Retired driver or probe in {name}")
        missing = {t for t in missing if descriptor(t) not in dex}
    if missing:
        raise ValueError("Missing VicoFun components: " + ", ".join(sorted(missing)))
