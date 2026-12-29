"""Check an isolated Studio Agent APK without installing it or consulting any account."""
import argparse
from pathlib import Path
import os
import re
import subprocess
import tempfile
from zipfile import ZipFile

from verify_play import ABIS, check_elf, require
from verify_studio import package_check

PACKAGE = "dev.vklab.lab.agent.preview"
PREVIOUS_PACKAGES = {"dev.vklab.lab.koog": "Vulkan Studio Koog Test",
                     "dev.vklab.lab.koog.protest": "Vulkan Studio Koog 4"}
WEB61 = "dev.vklab.lab.web.preview"
WEB = "dev.vklab.lab.web.media"
LABELS = {**PREVIOUS_PACKAGES, PACKAGE: "VicoFun Agent 5", WEB61: "Vulkan Studio Web", WEB: "VicoFun Web 62"}
DRIVER = "dev.vklab.lab.agent.KoogDriver"


def identity(tools, apk, *, previous=False):
    signer = ["java", "-jar", tools / "lib/apksigner.jar"] if os.name == "nt" else [tools / "apksigner"]
    report = subprocess.check_output([*signer, "verify", "--verbose", "--print-certs", apk], text=True)
    certificates = re.findall(r"^Signer #\d+ certificate SHA-256 digest: ([0-9a-f]{64})$", report, re.M)
    require(len(certificates) == 1, "Expected one verified signer")
    badging = subprocess.check_output([tools / "aapt", "dump", "badging", apk], text=True)
    match = re.match(r"package: name='([^']+)' versionCode='(\d+)' versionName='([^']+)'", badging)
    require(match and match[1] in LABELS and re.fullmatch(
                r"[\d.]+-preview-" + {PACKAGE: "agent", WEB61: "web", WEB: "web"}.get(match[1], "koog") + r"\.\d+", match[3]),
            "Incorrect application ID or preview version")
    package = match[1]
    labels = {LABELS[package]}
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
    if package == WEB:
        require(match[3].endswith("-preview-web.2"), "Wrong Web 62 version")
        services = re.findall(r"(?m)^ +E: service\b.*\n(?: +A:.*\n)*", application.group())
        for suffix, detail in (("", r"isolatedProcess\([^)]*\)=\(type 0x12\)0xffffffff\b"),
                               ("$Frames", r'process\([^)]*\)=":webFrames"')):
            decoded = [s for s in services if f'"dev.vklab.lab.WebPreviewService{suffix}"' in s]
            require(len(decoded) == 1 and re.search(r"exported\([^)]*\)=\(type 0x12\)0x0\b", decoded[0])
                    and re.search(detail, decoded[0]), "Decoder boundary changed")
        print("PASS non-exported PDF/image service (isolated UID) and video service (:webFrames)")
    print(package, match[3], match[2], "certificate SHA-256", certificates[0])
    print("Providers", *sorted(authorities))
    return package, int(match[2]), certificates[0]


def check_classes(tools, apk, package):
    # Check constants in the delivered DEX, independent of the builder's current Gradle variant.
    expected = {
        f"L{DRIVER.replace('.', '/')};", "Ldev/vklab/lab/agent/StudioResponsesClient;",
        "Ldev/vklab/lab/agent/GeminiClient;", "Ldev/vklab/lab/agent/StudioChatClient;",
        "Ldev/vklab/lab/agent/StudioTool;", "Lai/koog/agents/core/agent/AIAgent;",
        "Lai/koog/prompt/executor/clients/anthropic/AnthropicLLMClient;",
        "Ldev/vklab/lab/ChatGptProvider;", "Ldev/vklab/lab/ApiProvider;", "Ldev/vklab/lab/TaskActions;",
        "Ldev/vklab/lab/McpServer;", "Ldev/vklab/lab/StudioFunctions;", "Ldev/vklab/lab/RunOutput;"
    }
    if package == WEB:
        expected.update({"Ldev/vklab/lab/web/PublicWeb;", "Ldev/vklab/lab/web/ExaSearch;",
                         "Ldev/vklab/lab/WebResearch;", "Ldev/vklab/lab/SourceLibrary;", "Ldev/vklab/lab/LibraryPanel;",
                         "Ldev/vklab/lab/WebPreviewService;", "Ldev/vklab/lab/WebPreviewService$Frames;",
                         "Ldev/vklab/lab/WebVideo;", "Ldev/vklab/lab/web/DocumentReader;",
                         "Lio/modelcontextprotocol/kotlin/sdk/client/Client;", "Lorg/jsoup/Jsoup;",
                         "Ldev/vklab/lab/GitStore;", "Lorg/eclipse/jgit/lib/Repository;"})
    fields = {}
    # Windows build-tools 36 dexdump cannot mmap compressed entries inside
    # an APK. Check each DEX in the signed archive as an ordinary file.
    with tempfile.TemporaryDirectory() as work, ZipFile(apk) as archive:
        files = [archive.extract(entry, work) for entry in archive.infolist()
                 if re.fullmatch(r"classes[0-9]*\.dex", entry.filename)]
        require(files and len(set(files)) == len(files), "Missing or duplicate DEX")
        inspect_dex(tools, files, fields, expected)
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
                                               "/HostMedia;", "/WebMediaChecks;", "/WebProjectChecks;")),
                        "Test or obsolete implementation in APK")
            elif config and line.startswith("name "):
                key = line.split("'")[1]
            elif config and line.startswith("value "):
                fields[key] = line.partition(":")[2].strip()
        require(dex.wait() == 0, "dexdump failed")
        require(not expected, f"Missing production classes {sorted(expected)}")


def check(tools, apk, previous, alongside=None, web=False):
    package, version, cert = identity(tools, apk)
    require(package == (WEB if web else PACKAGE), "Unexpected preview identity")
    if web:
        require(version == 62, "Expected the Web 62 identity")
    if previous:
        old, before, signer = identity(tools, previous, previous=True)
        require(old == package and signer == cert and before < version,
                "The update must keep the package and signer and increase versionCode")
    if alongside:
        old, _, _ = identity(tools, alongside, previous=True)
        require((old in PREVIOUS_PACKAGES or web and old in (PACKAGE, WEB61)) and old != package, "Expected the original preview alongside Agent")
        if web and old == WEB61:
            def permissions(path):
                raw = subprocess.check_output([tools / "aapt", "dump", "permissions", path], text=True)
                return {line for line in raw.splitlines() if line.startswith("uses-permission")}
            require(permissions(apk) == permissions(alongside), "Android permissions changed from Web 61")
            print("PASS unchanged Android permissions", len(permissions(apk)))
        print("PASS distinct package names, labels and provider authorities")
    subprocess.check_call([tools / "zipalign", "-c", "-P", "16", "4", apk])
    with ZipFile(apk) as archive:
        require(archive.read("META-INF/services/dev.vklab.lab.AgentDriver").decode().strip() == DRIVER,
                "Missing Koog service")
        require(archive.read("assets/app_functions.xml") ==
                (Path(__file__).resolve().parents[1] / "app/src/main/assets/app_functions.xml").read_bytes(),
                "Stale Android App Functions index")
        if web:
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
        libs = {abi: set() for abi in ABIS}
        for name in archive.namelist():
            require(not re.search(r"(?i)^(\.git|shared_prefs|data|files|cache)/|\.(jks|keystore|pem|key|log|p12|db|env)$"
                                  r"|/(accounts|credentials|secrets|history)\.json$", name), "Unexpected data in APK")
            if name.startswith("lib/") and name.endswith(".so"):
                _, abi, leaf = name.split("/")
                require(abi in ABIS, "Unexpected ABI")
                with archive.open(name) as f:
                    check_elf(f, abi, name)
                libs[abi].add(leaf)
        require(libs["arm64-v8a"] == libs["x86_64"], "ABI mismatch")
        print("PASS 16 KiB ELF loads and APK alignment", {k: len(v) for k, v in libs.items()})
    check_classes(tools, apk, package)
    package_check(apk)
    print("PASS isolated preview. Device, login and model interaction require separate checks.")


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("apk", type=Path)
    cli.add_argument("--web", action="store_true", help="Verify the web and source library experiment")
    compare = cli.add_mutually_exclusive_group()
    compare.add_argument("--upgrade-from", type=Path)
    compare.add_argument("--alongside", type=Path, help="Previous preview APK to keep installed")
    cli.add_argument("--tools", type=Path, default=Path(os.getenv("ANDROID_HOME", "")) / "build-tools/36.0.0")
    args = cli.parse_args()
    check(args.tools, args.apk, args.upgrade_from, args.alongside, args.web)
