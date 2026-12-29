"""Verify the editor's shared runtime in built APKs and Android App Bundles."""
from zipfile import ZipFile


def check_editor(archive: ZipFile, prefix: str = ""):
    files = {n[len(prefix):] for n in archive.namelist() if n.startswith(prefix)}
    for abi in ("arm64-v8a", "x86_64"):
        if f"lib/{abi}/libstudio_terminal.so" not in files:
            raise ValueError(f"Missing interactive terminal for {abi}")
    if {"assets/aarch64.bin", "assets/x86_64.bin"}.intersection(files):
        raise ValueError("Probe payload in application")
    if any(n.endswith(("/libconscrypt_jni.so", "/libspake2.so"))
           or n.startswith("assets/licenses/local-adb/") for n in files):
        raise ValueError("Retired wireless control dependency")

    # ADB invitation and port forwarding are MCP connectivity, independent
    # of the retired pairing UI and external device control transport.
    required = ("AdbInvitation", "McpRoute", "McpSession", "McpServer", "AndroidShell",
                "BrowserSession", "BrowserPolicy", "WebDock", "PersonalWindow",
                "SharedPageView", "WebBookmarks", "SharedLibraries")
    forbidden = ("AdbClient", "LocalAdb", "DeviceSetup", "AdbControl", "AdbPolicy",
                 "DeviceTarget", "ControlRequest", "ControlProbe")

    def descriptor(name):
        return f"Ldev/vklab/lab/{name};".encode()

    missing = set(required)
    for name in files:
        if not name.endswith(".dex"):
            continue
        dex = archive.read(prefix + name)
        if b"Lio/github/muntashirakon/adb/" in dex or any(descriptor(t) in dex for t in forbidden):
            raise ValueError(f"Retired driver or probe in {name}")
        missing = {t for t in missing if descriptor(t) not in dex}
    if missing:
        raise ValueError("Missing VicoFun components: " + ", ".join(sorted(missing)))
