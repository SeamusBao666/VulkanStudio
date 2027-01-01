"""Offline JDK 17 protocol and real loopback TLS checks. Never opens a provider account."""
import argparse
from contextlib import nullcontext
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from test_agent import JVMTests


def probe(exe, runtime, vendor, model, effort="high", images=False, compact=False, mislabeled=False):
    import test_stdio
    with exe.open("rb") as f:
        if hashlib.file_digest(f, "sha256").hexdigest() != test_stdio.SHA256:
            raise SystemExit("Expected the pinned, Authenticode-verified Windows binary")
    with subprocess.Popen([JVMTests.java / "java", "-Dfile.encoding=UTF-8", "-Dprobe.compact="+str(compact), "-cp", runtime,
                           "dev.vklab.lab.CodexTransportChecks", vendor, model, effort, str(images)], text=True,
                          encoding="utf-8", stdout=subprocess.PIPE, stdin=subprocess.PIPE) as pipe:
        class Transport(test_stdio.Synthetic):
            def validated(self, data, frames):
                # DeepSeek has no encrypted_content field. The JDK validator restores
                # private reasoning on its wire only, never in an upstream event.
                if self.server.posts == 0 and vendor == "DEEPSEEK":
                    reasoning = frames[-1]["response"]["output"][0]
                    del reasoning["encrypted_content"]
                    reasoning["content"] = [dict(type="reasoning_text", text="fixture-private-thinking")]
                if mislabeled:
                    # Simulate the SIWC transport boundary, not a change to
                    # the local verified stream delivered to the app-server.
                    response = frames[-1]["response"]
                    response["end_turn"] = response["output"][-1]["type"] == "message"
                pipe.stdin.write(json.dumps(dict(request=data, frames=frames, mislabeled=mislabeled)) + "\n")
                pipe.stdin.flush()
                verified = json.loads(pipe.stdout.readline())
                if mislabeled:
                    assert verified[-1]["response"]["end_turn"] is response["end_turn"]
                    assert all("metadata" not in f["type"] for f in verified)
                return "".join("event: "+f["type"]+"\ndata: "+json.dumps(f)+"\n\n" for f in verified).encode()

        with (test_stdio.wire(runtime) if vendor == "CHATGPT" else nullcontext()) as normalize:
            test_stdio.check(exe, vendor, model, runtime, Transport, effort, images, compact, wire=normalize)
        pipe.stdin.close()
        if pipe.wait(10) != 0:
            raise AssertionError("Transport validation failed")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--codex", type=Path, help="Also verify the pinned Windows 0.180.0 CLI")
    parser.add_argument("--cli-plan-only", action="store_true", help="Only the CLI subscription fixture, with no sockets")
    args = parser.parse_args()
    if args.cli_plan_only and args.codex:
        parser.error("--cli-plan-only cannot start an external CLI")
    JVMTests.setUpClass()
    try:
        with tempfile.TemporaryDirectory() as tmp:
            android = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
            runtime = os.pathsep.join((tmp, JVMTests.cp, str(android)))
            src = HERE.parents[1] / "app/src/main/java/dev/vklab/lab"
            sources = ["AgentProvider", "ModelProvider", "ApiReply", "ApiVendor", "ApiCatalog",
                       "ApiProvider", "CliMcpBindings", "CodexResponses", "CodexWire", "ChatGptProvider", "ChatGptResponses"]
            subprocess.run([JVMTests.java / "javac", "-encoding", "UTF-8", "-cp", runtime, "-d", tmp,
                            *(src / (name + ".java") for name in sources),
                            HERE / "CodexTransportChecks.java", HERE / "CodexCliPlanChecks.java"], check=True)
            for flash in ("false", "true"):
                subprocess.run([JVMTests.java / "java", "-Dprobe.cli=true", "-Dprobe.flash=" + flash,
                                "-Dfile.encoding=UTF-8", "-cp", runtime,
                                "dev.vklab.lab.CodexCliPlanChecks"], timeout=30, check=True)
            if args.cli_plan_only:
                return
            store = Path(tmp) / "loopback.p12"
            subprocess.run([JVMTests.java / "keytool", "-genkeypair", "-alias", "loopback",
                            "-keyalg", "EC", "-groupname", "secp256r1", "-dname", "CN=127.0.0.1",
                            "-ext", "SAN=ip:127.0.0.1", "-validity", "1", "-storetype", "PKCS12",
                            "-storepass", "fixture-only", "-keystore", store], check=True)
            subprocess.run([JVMTests.java / "java", "-Djava.net.preferIPv4Stack=true", "-cp", runtime,
                            "dev.vklab.lab.CodexTransportChecks", store], timeout=60, check=True)
            if args.codex:
                exe = args.codex.resolve(strict=True)
                subprocess.run([JVMTests.java / "javac", "-encoding", "UTF-8", "-cp", runtime, "-d", tmp,
                                src / "CodexStdio.java", HERE / "CodexProbe.java", HERE / "CodexRpcChecks.java"], check=True)
                probe(exe, runtime, "CHATGPT", "gpt-6.3-astra", "", compact=True)
                probe(exe, runtime, "CHATGPT", "gpt-6.3-astra", "", mislabeled=True)
                print("PASS pinned CLI + SIWC AUTO gpt-6.3-astra: missing/JSON/plain SSE, metadata, end_turn", flush=True)
                probe(exe, runtime, "CHATGPT", "gpt-6.2-sol", "", images=True)
                probe(exe, runtime, "OPENAI", "gpt-5.4-mini", images=True)
                probe(exe, runtime, "OPENAI", "gpt-5.4", "none")
                probe(exe, runtime, "CHATGPT", "gpt-5.4-mini")
                probe(exe, runtime, "CHATGPT", "gpt-5.4-mini", "", images=True)
                probe(exe, runtime, "DEEPSEEK", "deepseek-v4-pro")
                probe(exe, runtime, "DEEPSEEK", "deepseek-flash", "max", images=True)
                probe(exe, runtime, "OPENAI", "gpt-5.4-mini", compact=True)
                probe(exe, runtime, "DEEPSEEK", "deepseek-v4-pro", compact=True)
    finally:
        JVMTests.doClassCleanups()


if __name__ == "__main__":
    main()
