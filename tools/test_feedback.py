"""Compile and exercise the Android feedback transport offline, without Gradle."""
import os
from pathlib import Path
import subprocess
import tempfile


ROOT = Path(__file__).resolve().parents[1]


def classpath():
    override = os.environ.get("STUDIO_FEEDBACK_CLASSPATH")
    if override:
        return override
    cache = Path(os.getenv("GRADLE_USER_HOME", Path.home() / ".gradle")) / "caches/modules-2/files-2.1"
    jars = []
    for group, module, version in (
        ("com.squareup.okhttp3", "okhttp", "4.12.1"),
        ("com.squareup.okio", "okio-jvm", "3.18.2"),
        ("org.jetbrains.kotlin", "kotlin-stdlib", "2.4.21"),
    ):
        matches = list((cache / group / module / version).glob(f"*/{module}-{version}.jar"))
        if len(matches) != 1:
            raise SystemExit(f"Expected cached {module} {version} or STUDIO_FEEDBACK_CLASSPATH")
        jars.append(str(matches[0]))
    return os.pathsep.join(jars)


def main():
    java = Path(os.environ["JAVA_HOME"]) / "bin"
    cp = classpath()
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run([java / "javac", "-encoding", "UTF-8", "--release", "17",
                        "-cp", cp, "-d", tmp,
                        ROOT / "app/src/main/java/dev/vklab/lab/FeedbackClient.java",
                        ROOT / "tools/FeedbackClientChecks.java"], check=True, timeout=30)
        subprocess.run([java / "java", "-cp", os.pathsep.join((tmp, cp)),
                        "dev.vklab.lab.FeedbackClientChecks"], check=True, timeout=30)


if __name__ == "__main__":
    main()
