"""Check an isolated Studio Agent APK without installing it or consulting any account."""
import argparse
import hashlib
from pathlib import Path
import os
import re
import subprocess
import tempfile
from zipfile import ZipFile

from verify_play import ABIS, check_elf, require
from verify_studio import package_check
from codex_android.distribution import verify_apk

PACKAGE = "dev.vklab.lab.agent.preview"
PREVIOUS_PACKAGES = {"dev.vklab.lab.koog": "Vulkan Studio Koog Test",
                     "dev.vklab.lab.koog.protest": "Vulkan Studio Koog 4"}
WEB61 = "dev.vklab.lab.web.preview"
WEB = "dev.vklab.lab.web.media"
DRIVERS = "dev.vklab.lab.drivers.lab29"
CODEX = "dev.vklab.lab.drivers.lab30"
LOCAL = "dev.vklab.lab"
LABELS = {LOCAL: "VicoFun", CODEX: "VicoFun Codex", **PREVIOUS_PACKAGES, PACKAGE: "VicoFun Agent 5", WEB61: "Vulkan Studio Web", WEB: "VicoFun Web 62",
          DRIVERS: "VicoFun Drivers"}
DRIVER = "dev.vklab.lab.agent.KoogDriver"


def certificate(tools, apk):
    signer = ["java", "-jar", tools / "lib/apksigner.jar"] if os.name == "nt" else [tools / "apksigner"]
    report = subprocess.check_output([*signer, "verify", "--verbose", "--print-certs", apk], text=True)
    certificates = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", report, re.M)
    require(len(certificates) == 1, "Expected one verified signer")
    return certificates[0]


def identity(tools, apk, *, previous=False):
    digest = certificate(tools, apk)
    badging = subprocess.check_output([tools / "aapt", "dump", "badging", apk], text=True)
    match = re.match(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging)
    require(match and match[1] in LABELS, "Unknown application ID")
    package, code, version = match.groups()
    current = package in (LOCAL, CODEX) and ((code, version) == ("72", "0.19.1")
                                                or previous and (code, version) == ("70", "0.19.0"))
    if not current:
        names = {PACKAGE: "agent", WEB61: "web", WEB: "web", DRIVERS: "drivers", CODEX: "codex"}
        require(package != LOCAL and re.fullmatch(r"[\d.]+-preview-" + names.get(package, "koog") + r"\.\d+", version),
                "Incorrect preview version")
        suffix = {WEB: "-preview-web.2", CODEX: "-preview-codex.3", DRIVERS: "-preview-drivers.1"}
        require(version.endswith(suffix.get(package, "")), "Wrong preview revision")
    labels = {"VicoFun" if current else LABELS[package]}
    if previous:
        labels.add(LABELS[package].replace("VicoFun", "Vulkan Studio"))
    require(any(f"application-label:'{label}'" in badging for label in labels) and "application-debuggable" not in badging
            and "launchable-activity: name='dev.vklab.lab.StudioActivity'" in badging, "Wrong label, activity or flags")
    manifest = subprocess.check_output([tools / "aapt", "dump", "xmltree", apk, "AndroidManifest.xml"], text=True)
    require(re.search(r"android:allowBackup\([^)]*\)=\(type 0x12\)0x0\b", manifest) and
            "android:testOnly" not in manifest and "android:debuggable" not in manifest and
            "android:sharedUserId" not in manifest, "Require private data, backup off, non-debug and direct install")
    # Only providers declared by our application own names. OpenXR also lists
    # broker providers under <queries> which are owned by the runtime.
    application = re.search(r"(?ms)^( *)E: application\b.*?(?=^\1E: |\Z)", manifest)
    require(application, "Missing application")
    authorities = re.findall(r'android:authorities\([^)]*\)="([^"]+)"', application.group())
    require(sorted(authorities) == [f"{package}.{name}" for name in ("adb", "runfiles", "share")],
            "Check provider isolation")
    if package in (LOCAL, WEB, DRIVERS, CODEX):
        services = re.findall(r"(?m)^ +E: service\b.*\n(?: +A:.*\n)*", application.group())
        if package in (CODEX, LOCAL):
            isolated = [s for s in services if '"dev.vklab.lab.CodexIsolation"' in s]
            require(len(isolated) == 1 and all(re.search(pattern, isolated[0]) for pattern in (
                r'exported\([^)]*\)=\(type 0x12\)0x0\b', r'enabled\([^)]*\)=\(type 0x12\)0xffffffff\b',
                r'isolatedProcess\([^)]*\)=\(type 0x12\)0xffffffff\b', r'process\([^)]*\)=":codex"')),
                "Missing or unsafe Codex service")
        for suffix, detail in (("", r"isolatedProcess\([^)]*\)=\(type 0x12\)0xffffffff\b"),
                               ("$Frames", r'process\([^)]*\)=":webFrames"')):
            decoded = [s for s in services if f'"dev.vklab.lab.WebPreviewService{suffix}"' in s]
            require(len(decoded) == 1 and re.search(r"exported\([^)]*\)=\(type 0x12\)0x0\b", decoded[0])
                    and re.search(detail, decoded[0]), "Decoder boundary changed")
        print("PASS non-exported PDF/image service (isolated UID) and video service (:webFrames)")
    print(package, match[3], match[2], "certificate SHA-256", digest)
    print("Providers", *sorted(authorities))
    return package, int(match[2]), digest


def check_codex(editor, *, phone=False):
    with ZipFile(editor) as archive:
        verify_apk(archive, phone=phone)
        abis = ("arm64-v8a",) if phone else ABIS
        libs = sorted(n for n in archive.namelist() if n.endswith("/libcodex_app_server.so"))
        require(libs == sorted(f"lib/{abi}/libcodex_app_server.so" for abi in abis), "JNI ABI mismatch")
        for path in libs:
            abi = path.split("/")[1]
            with archive.open(path) as stream:
                check_elf(stream, abi, path)
            with archive.open(path) as stream:
                digest = hashlib.file_digest(stream, "sha256").hexdigest()
                require(digest == archive.read(f"assets/codex-licenses/{abi}/elf.txt").decode().split()[2],
                        f"Server mismatch for {abi}")
                print("PASS isolated app-server JNI", abi, archive.getinfo(path).file_size, digest)


def check_classes(tools, apk, package, *, personal=False, phone=False):
    # Check constants in the delivered DEX, independent of the builder's current Gradle variant.
    expected = {
        f"L{DRIVER.replace('.', '/')};", "Ldev/vklab/lab/agent/StudioResponsesClient;",
        "Ldev/vklab/lab/agent/GeminiClient;", "Ldev/vklab/lab/agent/StudioChatClient;",
        "Ldev/vklab/lab/agent/StudioTool;", "Lai/koog/agents/core/agent/AIAgent;",
        "Lai/koog/prompt/executor/clients/anthropic/AnthropicLLMClient;",
        "Ldev/vklab/lab/ChatGptProvider;", "Ldev/vklab/lab/ApiProvider;", "Ldev/vklab/lab/TaskActions;",
        "Ldev/vklab/lab/McpServer;", "Ldev/vklab/lab/StudioFunctions;", "Ldev/vklab/lab/RunOutput;"
    }
    if package in (CODEX, LOCAL):
        expected.update("Ldev/vklab/lab/" + name + ";" for name in
                        ("CodexDriver", "CodexIsolation", "CodexStdio", "CodexResponses", "CodexImages", "CodexWire",
                         "CodexLicenses", "CodexNotices"))
    if package in (DRIVERS, CODEX, LOCAL):
        expected.update({"Ldev/vklab/lab/agent/AdkDriver;", "Lcom/google/adk/kt/agents/LlmAgent;",
                         "Lcom/google/adk/kt/runners/InMemoryRunner;", "Ldev/vklab/lab/agent/AdkTool;"})
    if package in (WEB, DRIVERS, CODEX, LOCAL):
        expected.update({"Ldev/vklab/lab/web/PublicWeb;", "Ldev/vklab/lab/web/ExaSearch;",
                         "Ldev/vklab/lab/WebResearch;", "Ldev/vklab/lab/SourceLibrary;", "Ldev/vklab/lab/LibraryPanel;",
                         "Ldev/vklab/lab/WebPreviewService;", "Ldev/vklab/lab/WebPreviewService$Frames;",
                         "Ldev/vklab/lab/WebVideo;", "Ldev/vklab/lab/web/DocumentReader;",
                         "Lio/modelcontextprotocol/kotlin/sdk/client/Client;", "Lorg/jsoup/Jsoup;",
                         "Ldev/vklab/lab/GitStore;", "Lorg/eclipse/jgit/lib/Repository;"})
    if personal and phone:
        expected.update("Ldev/vklab/lab/" + name + ";" for name in
                        ("AppUpdates", "GithubRelease", "UpdateApk", "UpdateSource", "UpdateSchedule"))
    fields = {}
    # Windows build-tools 36 dexdump cannot mmap compressed entries inside
    # an APK. Check each DEX in the signed archive as an ordinary file.
    with tempfile.TemporaryDirectory() as work, ZipFile(apk) as archive:
        files = [archive.extract(entry, work) for entry in archive.infolist()
                 if re.fullmatch(r"classes[0-9]*\.dex", entry.filename)]
        require(files and len(set(files)) == len(files), "Missing or duplicate DEX")
        inspect_dex(tools, files, fields, expected)
    if personal and phone:
        require(fields.get("CHECK_UPDATES") == "true", "Missing direct updater")
    if package in (LOCAL, CODEX):
        require(fields.get("CODEX_ISOLATED") == "true" and
                fields.get("CHATGPT_PLAN") == str(personal).lower(), "Incorrect Codex or plan flags")
    require("AGENT_PILOT" not in fields and fields.get("APPLICATION_ID") == f'"{package}"'
            and fields.get("PLAY") == fields.get("DEBUG") == "false", "Incorrect Agent flags")


def inspect_dex(tools, files, fields, expected):
    config = False
    key = ""
    with subprocess.Popen([tools / "dexdump", *files], stdout=subprocess.PIPE, text=True, errors="replace") as dex:
        for line in dex.stdout:
            line = line.lstrip()
            if line.startswith("Class descriptor"):
                name = line.split("'")[1]
                expected.discard(name)
                config = name == "Ldev/vklab/lab/BuildConfig;"
                require(not name.startswith(("Lio/ktor/client/engine/mock/", "Lio/modelcontextprotocol/kotlin/sdk/server/",
                                             "Ldev/vklab/lab/pilot/", "Ldev/vklab/lab/StudioOperator$ChatPlanner"))
                        and name not in {"Ldev/vklab/lab/TaskMcp;", "Ldev/vklab/lab/OperatorContext;"} and
                        not name.endswith(("/FixtureApi;", "/TaskProbe;", "/StudioAiChecks;", "/ProviderContract;", "/PublicReads;", "/LibraryChecks;", "/ComposerFlow;",
                                               "/DriverChecks;", "/CodexLicenseChecks;", "/CodexUiChecks;", "/CodexPlanUiChecks;", "/CodexTlsChecks;", "/CodexProbe;", "/NativeCodexProbe;",
                                               "/HostMedia;", "/WebMediaChecks;", "/WebProjectChecks;")),
                        "Test or obsolete implementation in APK")
            elif config and line.startswith("name "):
                key = line.split("'")[1]
            elif config and line.startswith("value "):
                fields[key] = line.partition(":")[2].strip()
        require(dex.wait() == 0, "dexdump failed")
        require(not expected, f"Missing production classes {sorted(expected)}")


def check(tools, apk, previous, alongside=None, web=False, drivers=False, codex=False, local=False, personal=False, phone=False):
    codex = codex or local
    package, version, cert = identity(tools, apk)
    require(package == (LOCAL if local else CODEX if codex else DRIVERS if drivers else WEB if web else PACKAGE), "Unexpected preview identity")
    if codex:
        require(version == 72, "Wrong Codex preview version")
        check_codex(apk, phone=phone)
    if drivers:
        require(version == 66, "Wrong drivers preview version")
    if web:
        require(version == 62, "Expected the Web 62 identity")
    if previous:
        old, before, signer = identity(tools, previous, previous=True)
        require(old == package and signer == cert and before < version and (not codex or before in (69, 70)),
                "The update must keep the package and signer and increase versionCode")
    if alongside:
        old, _, _ = identity(tools, alongside, previous=True)
        require((old in PREVIOUS_PACKAGES or local and old == CODEX or codex and old == DRIVERS or web and old in (PACKAGE, WEB61) or drivers and old in (PACKAGE, WEB61, WEB))
                and old != package, "Expected a distinct preview alongside Agent")
        if (web and old == WEB61) or (codex and old == DRIVERS):
            def permissions(path):
                raw = subprocess.check_output([tools / "aapt", "dump", "permissions", path], text=True)
                return {line for line in raw.splitlines() if line.startswith("uses-permission")}
            require(permissions(apk) == permissions(alongside), "Android permissions changed from previous preview")
            print("PASS unchanged Android permissions", len(permissions(apk)))
        print("PASS distinct package names, labels and provider authorities")
    subprocess.check_call([tools / "zipalign", "-c", "-P", "16", "4", apk])
    with ZipFile(apk) as archive:
        require(archive.read("META-INF/services/dev.vklab.lab.AgentDriver").decode().strip() == DRIVER,
                "Missing Koog service")
        require(archive.read("assets/app_functions.xml") ==
                (Path(__file__).resolve().parents[1] / "app/src/main/assets/app_functions.xml").read_bytes(),
                "Stale Android App Functions index")
        if drivers or codex:
            require(archive.read("META-INF/services/dev.vklab.lab.AgentDriver$Adk").decode().strip() ==
                    "dev.vklab.lab.agent.AdkDriver", "Missing ADK service")
            require("assets/licenses/ADK.txt" in archive.namelist(), "Missing ADK notice")
        if drivers:
            require(not any(name.endswith("/libcodex_app_server.so") or name.startswith("assets/codex-licenses/")
                            for name in archive.namelist()), "Codex test server in editor APK")
        if web or drivers or codex:
            logging = archive.read("simplelogger.properties").decode().splitlines()
            for prefix in ("ai.koog", "io.modelcontextprotocol", "io.ktor"):
                require(f"org.slf4j.simpleLogger.log.{prefix}=off" in logging, "Check tool-argument logging")
            for name in ("earcut.json", "tinyxml2.json"):
                require(archive.read("assets/libraries/" + name) ==
                        (Path(__file__).resolve().parents[1] / "app/src/main/assets/libraries" / name).read_bytes(),
                        "Stale source manifest")
            require(not any(name.endswith(("earcut.hpp", "tinyxml2.cpp", "tinyxml2.h"))
                            for name in archive.namelist()), "Unexpected source bundled in Studio APK")
            require(not any(name.endswith(("aperture.png", "aperture.mp4", "aperture.pdf", "aperture.comp",
                                            "aperture.vtt", "pages.pdf")) for name in archive.namelist()),
                    "Test fixture in product APK")
        libs = {abi: set() for abi in (("arm64-v8a",) if phone else ABIS)}
        for name in archive.namelist():
            require(not re.search(r"(?i)^(\.git|shared_prefs|data|files|cache)/|\.(jks|keystore|pem|key|log|p12|db|env)$"
                                  r"|/(accounts|credentials|secrets|history)\.json$", name), "Unexpected data in APK")
            if name.startswith("lib/") and name.endswith(".so"):
                _, abi, leaf = name.split("/")
                require(abi in libs and leaf not in libs[abi], "Unexpected ABI")
                with archive.open(name) as f:
                    check_elf(f, abi, name)
                libs[abi].add(leaf)
        require("libstudio_terminal.so" in libs["arm64-v8a"], "Missing terminal")
        if not phone:
            require(libs["arm64-v8a"] == libs["x86_64"], "ABI mismatch")
        print("PASS 16 KiB ELF loads and APK alignment", {k: len(v) for k, v in libs.items()})
    check_classes(tools, apk, package, personal=personal, phone=phone)
    package_check(apk, phone=phone)
    print("PASS isolated build. Device, login and model interaction require separate checks.")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("apk", type=Path)
    variant = cli.add_mutually_exclusive_group()
    variant.add_argument("--web", action="store_true", help="Verify the web and source library experiment")
    variant.add_argument("--drivers", action="store_true", help="Verify the isolated multi-driver preview")
    variant.add_argument("--complete", action="store_true", help="Verify a full direct-install APK with plan access off")
    variant.add_argument("--driver-test", action="store_true", help="Verify a signed-out direct test APK")
    variant.add_argument("--codex", action="store_true", help="Verify the personal test APK")
    variant.add_argument("--local-codex", action="store_true", help="Verify the personal build with the standard identity")
    cli.add_argument("--phone-arm64", action="store_true", help="Check the direct phone APK with ARM64 only")
    compare = cli.add_argument_group("install compatibility")
    compare.add_argument("--upgrade-from", type=Path)
    compare.add_argument("--alongside", type=Path, help="Previous preview APK to keep installed")
    cli.add_argument("--tools", type=Path, default=Path(os.getenv("ANDROID_HOME", "")) / "build-tools/36.0.0")
    args = cli.parse_args()
    if args.phone_arm64 and not (args.complete or args.local_codex):
        cli.error("--phone-arm64 requires --complete or --local-codex")
    check(args.tools, args.apk, args.upgrade_from, args.alongside, args.web, args.drivers,
          args.codex or args.driver_test, args.local_codex or args.complete, args.codex or args.local_codex, args.phone_arm64)
