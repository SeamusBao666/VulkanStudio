"""Compare a VicoFun APK and an unsigned Play preview AAB without extracting files.

Run from the checkout root with Android SDK Build Tools and a JDK. Only use
local build outputs and trusted locks. No package code is executed.
"""
import argparse
import hashlib
import os
from pathlib import Path
import re
import shutil
import struct
import subprocess
import sys
from zipfile import ZipFile

sys.dont_write_bytecode = True
if __package__:
    from .verify_editor import check_editor
    from .verify_play import check_abis, aapt2
else:
    from verify_editor import check_editor
    from verify_play import check_abis, aapt2

APP = "dev.vklab.lab"


def check(ok, why):
    if not ok:
        raise ValueError(why)


def digest(stream):
    h = hashlib.sha256()
    for block in iter(lambda: stream.read(1024 * 1024), b""):
        h.update(block)
    return h.hexdigest()


def varint(raw, offset):
    value = 0
    for shift in range(0, 64, 7):
        b = raw[offset]
        offset += 1
        value |= (b & 127) << shift
        if b < 128:
            return value, offset
    raise ValueError("Invalid varint")


def build_config(data):
    """Read BuildConfig static values from the actual DEX. Fail on unsupported layouts.

    https://source.android.com/docs/core/runtime/dex-format
    """
    check(data[:4] == b"dex\n" and data[4:8] in (b"035\0", b"037\0", b"038\0", b"039\0", b"040\0"),
          "Review new DEX format")
    _, strings, _, types, _, _, _, fields, _, _, count, classes = struct.unpack_from("<12I", data, 56)

    def word(pos):
        return struct.unpack_from("<I", data, pos)[0]

    def string(idx):
        _, start = varint(data, word(strings + 4 * idx))
        return data[start:data.index(0, start)]

    for pos in range(classes, classes + count * 32, 32):
        if string(word(types + 4 * word(pos))) != b"Ldev/vklab/lab/BuildConfig;":
            continue
        class_data, static_values = struct.unpack_from("<II", data, pos + 24)
        check(class_data and static_values, "Missing static BuildConfig")
        n, p = varint(data, class_data)
        for _ in range(3):
            _, p = varint(data, p)
        values, q = varint(data, static_values)
        check(0 < values <= n <= 128, "Unexpected static field count")
        result = {}
        idx = 0
        for i in range(n):
            delta, p = varint(data, p)
            flags, p = varint(data, p)
            idx += delta
            name = string(word(fields + 8 * idx + 4)).decode("ascii")
            check(flags & 0x18 == 0x18 and name not in result, "Expected static final fields")
            if i >= values:
                continue
            kind, arg = data[q] & 31, data[q] >> 5
            q += 1
            if kind == 31 and arg <= 1:
                result[name] = bool(arg)
            else:
                check(kind in (4, 23) and arg <= 3, "Review BuildConfig encoded value")
                value = int.from_bytes(data[q:q + arg + 1], "little")
                q += arg + 1
                result[name] = value if kind == 4 else string(value).decode("utf-8")
        yield result


def proto(data):
    # Limited to the messages traversed below in AOSP tools/aapt2/Resources.proto.
    fields = {}
    p = 0
    while p < len(data):
        tag, p = varint(data, p)
        check(tag & 7 in (0, 2), "Review manifest protobuf wire type")
        value, p = varint(data, p)
        if tag & 7 == 2:
            end = p + value
            check(end <= len(data), "Truncated manifest field")
            value, p = data[p:end], end
        fields.setdefault(tag >> 3, []).append(value)
    return fields


def preview_elements(node):
    # XmlNode.element -> XmlElement.name / attribute / child. Reject conflicting
    # compiled integer or boolean values even when the raw value looks correct.
    for element in proto(node).get(1, []):
        el = proto(element)
        attrs = {}
        for raw in el.get(4, []):
            attr = proto(raw)
            key = attr[2][0].decode()
            value = attr.get(3, [b""])[0].decode()
            check(key not in attrs, "Duplicate attribute")
            if not value.startswith("@") and key in ("targetSdkVersion", "minSdkVersion", "versionCode", "enabled",
                       "exported", "isolatedProcess", "debuggable"):
                for item in attr.get(6, []):
                    primitive = proto(proto(item)[7][0])
                    check(primitive == ({8: [int(value == "true")]} if value in ("true", "false")
                                        else {6: [int(value)]}), "Conflicting compiled attribute " + key)
            attrs[key] = value
        yield el[3][0].decode(), attrs
        for child in el.get(5, []):
            yield from preview_elements(child)


def apk_elements(path):
    dump = subprocess.check_output([aapt2(), "dump", "xmltree", "--file", "AndroidManifest.xml",
                                    path.resolve()], encoding="utf-8", timeout=60)
    for tag in re.split(r"(?m)^\s*E: ", dump)[1:]:
        attrs = re.findall(r'(?m)^\s*A: (?:\S+:)?(\w+)(?:\(0x\w+\))?=(\S+)', tag)
        yield tag.split()[0], {k: v.strip('"') for k, v in attrs}


def manifest(items, expected, preview):
    def one(tag, name=None):
        matches = [attrs for kind, attrs in items if kind == tag and
                   (name is None or attrs.get("name") == APP + "." + name)]
        check(len(matches) == 1, "Expected one " + (name or tag))
        return matches[0]

    meta = one("manifest")
    sdk = one("uses-sdk")
    check(meta["package"] == APP and meta["versionCode"] == str(expected["VERSION_CODE"])
          and meta["versionName"] == expected["VERSION_NAME"], "Manifest identity/version")
    check(sdk["minSdkVersion"] == "34" and sdk["targetSdkVersion"] == "36", "Review SDK levels")
    service = one("service", "CodexIsolation")
    check(service["exported"] == "false" and service["isolatedProcess"] == "true"
          and service["process"] == ":codex" and service["enabled"] == str(not preview).lower(),
          "CodexIsolation enabled/exported/isolation mismatch")
    check(one("application").get("debuggable", "false") == "false", "Debuggable application")
    check(one("application").get("testOnly", "false") == "false", "Test-only build")
    if preview:
        check(not any(a.get("name", "").endswith(("REQUEST_INSTALL_PACKAGES", ".ApkInstaller"))
                      for _, a in items), "Direct installer in Play preview")
    print("manifest:", APP, meta["versionCode"], meta["versionName"], "min=34 target=36",
          "debuggable=" + one("application").get("debuggable", "false"),
          "CodexIsolation.enabled=" + service["enabled"])


def payload(bundle, names, preview):
    check_editor(bundle, "base/" if preview else "", codex=not preview)
    packaged = {n for n in names if "codex" in n.lower()}
    if preview:
        check(not packaged, "Codex payload in Play preview")
        check(not any(n.endswith("/manifest/AndroidManifest.xml") and not n.startswith("base/")
                      for n in names), "Review additional Play modules")
        check(not any(re.fullmatch(r"META-INF/[^/]+\.(RSA|EC|DSA)", n) for n in names),
              "Expected an unsigned offline preview")
        print("preview: no Codex-named entries or JAR signature blocks")
        return
    check(len(packaged) == 14, "Unexpected Codex entries")
    print("Matched both libraries and 12 materials against distribution-lock.json")


def verify_apk_signature(path, args):
    tools = Path(aapt2()).parent
    align = tools / ("zipalign.exe" if os.name == "nt" else "zipalign")
    subprocess.run([align, "-c", "-P", "16", "4", path.resolve()], check=True, timeout=120)
    jar = tools / "lib/apksigner.jar"
    java = (Path(os.environ["JAVA_HOME"]) / "bin" / ("java.exe" if os.name == "nt" else "java")
            if os.environ.get("JAVA_HOME") else shutil.which("java"))
    check(java and jar.is_file(), "Set JAVA_HOME and ANDROID_HOME for apksigner")
    # Avoid launcher configuration adding output or changing verifier behavior.
    env = {k: v for k, v in os.environ.items()
           if k.upper() not in {"JAVA_TOOL_OPTIONS", "_JAVA_OPTIONS", "JDK_JAVA_OPTIONS"}}
    result = subprocess.run([java, "-Duser.language=en", "-jar", jar, "verify", "--verbose",
                             "--print-certs", path.resolve()], env=env, capture_output=True, timeout=120)
    if args.unsigned_apk:
        check(result.returncode == 1 and
              result.stderr.splitlines() == [b"DOES NOT VERIFY", b"ERROR: Missing META-INF/MANIFEST.MF"],
              "Expected an unsigned APK from assembleRelease")
        print("UNSIGNED APK, contents only")
        return
    check(result.returncode == 0, "apksigner verification failed")
    certs = re.findall(rb"(?m)^Signer #\d+ certificate SHA-256 digest: ([0-9a-fA-F]{64})\s*$",
                       result.stdout)
    check(len(certs) == 1, "Expected one APK signer")
    sha = certs[0].decode().lower()
    print("APK signer certificate SHA-256", sha)
    if args.apk_cert_sha256 is not None:
        check(sha == args.apk_cert_sha256.replace(":", "").lower(), "APK certificate mismatch")
        print("PASS APK certificate pin")
    else:
        print("APK signature verified, signer identity not pinned")


def inspect(path, preview, args):
    label = "PLAY_PREVIEW_AAB" if preview else "FULL_APK"
    print("\n" + label, path.name)
    with path.open("rb") as stream:
        print("file_bytes", path.stat().st_size, "sha256", digest(stream))
    prefix = "base/" if preview else ""
    expected = dict(APPLICATION_ID=APP, VERSION_CODE=args.preview_code if preview else args.apk_code,
                    VERSION_NAME=args.version + ("-play-preview" if preview else ""),
                    CODEX_ISOLATED=not preview, CHATGPT_PLAN=False, DEBUG=False, PLAY=preview, CONTROL_LAB=False)
    if preview:
        expected.update(BUILD_TYPE="release", PLAY_ORIGIN="", PLAY_CONTACT="")
    elif args.unsigned_apk:
        expected["BUILD_TYPE"] = "release"
    with ZipFile(path) as bundle:
        names = set(bundle.namelist())
        check(len(names) == len(bundle.infolist()) and not bundle.testzip(), "Duplicate/corrupt ZIP")
        check(("BundleConfig.pb" in names) == preview, "Wrong artifact kind")
        items = (preview_elements(bundle.read("base/manifest/AndroidManifest.xml")) if preview
                 else apk_elements(path))
        manifest(list(items), expected, preview)
        dex = r"base/dex/classes\d*\.dex" if preview else r"classes\d*\.dex"
        configs = [cfg for n in names if re.fullmatch(dex, n) for cfg in build_config(bundle.read(n))]
        check(len(configs) == 1, "Review missing or duplicate DEX BuildConfig")
        cfg = configs[0]
        print("DEX:", {k: cfg.get(k) for k in ("BUILD_TYPE", "PLAY", "CODEX_ISOLATED", "CHATGPT_PLAN")})
        issues = [key for key, value in expected.items()
                  if type(cfg.get(key)) is not type(value) or cfg[key] != value]
        check(not issues, "Unexpected DEX BuildConfig: " + ", ".join(issues))
        for suffix, driver in (("", "KoogDriver"), ("$Adk", "AdkDriver")):
            service = ("base/root/" if preview else "") + "META-INF/services/dev.vklab.lab.AgentDriver"
            check(bundle.read(service + suffix).decode().strip() == "dev.vklab.lab.agent." + driver,
                  "Missing driver " + driver)
        check_abis(bundle, prefix)
        payload(bundle, names, preview)
    if not preview:
        verify_apk_signature(path, args)
    print("PASS", label, "local checks only")


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("--apk", type=Path, required=True, help="Full dual-ABI APK")
    cli.add_argument("--preview", type=Path, required=True, help="Offline Play preview AAB")
    cli.add_argument("--version", default="0.19.0")
    cli.add_argument("--apk-code", type=int, default=70)
    cli.add_argument("--preview-code", type=int, default=71)
    signatures = cli.add_mutually_exclusive_group()
    signatures.add_argument("--apk-cert-sha256", help="Pin the expected public APK certificate SHA-256")
    signatures.add_argument("--unsigned-apk", action="store_true",
                            help="Expect an unsigned assembleRelease APK, check contents only")
    args = cli.parse_args()
    failed = False
    for path, preview in ((args.apk, False), (args.preview, True)):
        try:
            inspect(path, preview, args)
        except Exception as exc:
            failed = True
            print("FAIL", "PLAY_PREVIEW_AAB" if preview else "FULL_APK", type(exc).__name__, exc)
    print("\nARTIFACT_CHECKS", "FAIL" if failed else "PASS")
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
