"""Offline debug build, no adb and no Gradle. JDK 17+, SDK 36 or 35, any host OS."""
import os
from pathlib import Path
from shutil import copyfile
from subprocess import run
from tempfile import TemporaryDirectory
from zipfile import ZipFile

here = Path(__file__).resolve().parent
jdk = Path(os.environ["JAVA_HOME"]) / "bin"
sdk = Path(os.environ.get("ANDROID_HOME") or os.environ["ANDROID_SDK_ROOT"])
exe = ".exe" if os.name == "nt" else ""
android = next((p for p in (sdk / "platforms/android-36/android.jar", sdk / "platforms/android-35/android.jar") if p.is_file()), sdk / "platforms/android-36/android.jar")
bt = sdk / "build-tools/36.0.0"
key = Path.home() / ".android/debug.keystore"
out = here.parents[1] / "dist/sharetest/sharetest.apk"
out.parent.mkdir(parents=True, exist_ok=True)

with TemporaryDirectory(dir=out.parent) as tmp:
    work = Path(tmp)
    def invoke(*args):
        run(args, cwd=work, check=True)

    java = [jdk / ("java" + exe), "-Djava.io.tmpdir=" + tmp]
    invoke(bt / ("aapt2" + exe), "link", "--manifest", here / "AndroidManifest.xml",
           "-I", android, "-o", "unsigned.apk")
    invoke(jdk / ("javac" + exe), "-J-Djava.io.tmpdir=" + tmp, "--release", "11", "-encoding", "UTF-8",
           "-classpath", android, "-d", ".", here / "Send.java", here / "Share.java", here / "Receive.java")
    invoke(*java, "-cp", bt / "lib/d8.jar", "com.android.tools.r8.D8", "--min-api", "33",
           "--lib", android, "--output", ".", *sorted(work.rglob("*.class")))
    with ZipFile(work / "unsigned.apk", "a") as apk:
        apk.write(work / "classes.dex", "classes.dex")
    invoke(bt / ("zipalign" + exe), "-f", "4", "unsigned.apk", "aligned.apk")
    signer = java + ["-jar", bt / "lib/apksigner.jar"]
    invoke(*signer, "sign", "--ks", key, "--ks-key-alias", "androiddebugkey",
           "--ks-pass", "pass:android", "--key-pass", "pass:android",
           "--v4-signing-enabled", "false", "--out", "signed.apk", "aligned.apk")
    invoke(*signer, "verify", "--verbose", "signed.apk")
    invoke(bt / ("zipalign" + exe), "-c", "4", "signed.apk")
    invoke(bt / ("aapt2" + exe), "dump", "permissions", "signed.apk")
    copyfile(work / "signed.apk", out)
    print(out, out.stat().st_size)
