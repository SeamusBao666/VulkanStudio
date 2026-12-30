"""JDK 17 + signed Codex 0.180.0 Windows probe, with loopback-only synthetic Responses."""
import argparse
from contextlib import contextmanager
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import threading
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent))
from test_agent import JVMTests

SHA256 = "1ced3037c27ab68bd7e53e7ef5801293fea743ec7474b6318d2788c8d0bbf9a2"
CATALOG_SHA256 = "46a084eb29fd60c0c70794695f30cf0a427f02622e5c5888001bd010de64d8cb"
CODE = "int main(){return 17;}"
OPAQUE = "opaque-test-continuation"
STEPS = [("read", {}), ("write", {"text": CODE}), ("read", {}),
         ("edit", {"old": "17", "text": "42"}), ("read", {})]


class Synthetic(BaseHTTPRequestHandler):
    def log_message(self, *args):
        pass

    def do_POST(self):
        try:
            self.reply()
        except Exception as error:
            self.server.error = error
            self.send_error(400)

    def reply(self):
        assert self.path == "/v1/responses"
        assert self.headers.get("Authorization") == "Bearer offline-synthetic"
        raw = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
        post = self.server.posts
        data = self.server.wire(raw, post) if self.server.wire else raw
        summary = self.server.compact and post == 1
        resumed = self.server.compact and post >= 2
        n = post - int(resumed)
        assert data["model"] == self.server.model
        assert data["stream"] and not data.get("store")
        if self.server.effort:
            assert data["reasoning"]["effort"] == self.server.effort
        if self.server.images and post < 2:
            urls = []
            for item in data["input"]:
                parts = item.get("output", item.get("content"))
                if isinstance(parts, list):
                    urls.extend(p["image_url"] for p in parts if p["type"] == "input_image")
            assert len(urls) == post + 2 and urls[0] != urls[1]
            assert all(url.startswith("data:image/png;base64,") for url in urls)
            if post:
                assert urls[2] == urls[1]
        assert all(t["type"] == "function" for t in data["tools"])
        names = {t["name"] for t in data["tools"]}
        expected = {"state", "read", "find", "edit", "write", "build", "run", "log", "tools",
                    "sdk_read", "sdk_search", "web_fetch", "web_search", "ask_user",
                    "git", "terminal", "workspace", "editor", "runtime"}
        if summary:
            assert data["tools"] == [] and data["tool_choice"] == "auto" and data["parallel_tool_calls"] is False
        else:
            assert names == expected and len(names) == len(data["tools"]), names ^ expected
            assert self.server.names in (None, names)
            self.server.names = names
        if resumed:
            assert "SUMMARY-CHECK" in json.dumps(data["input"])
            assert not any(e.get("call_id") == "t1" or e["type"] == "reasoning" for e in data["input"])
        if n and not (resumed and n == 1):
            opaque = [e for e in data["input"] if e["type"] == "reasoning"]
            if not resumed and not (hasattr(self, "validated") and self.server.model.startswith("deepseek-")):
                assert len(opaque) == 1 and opaque[0]["encrypted_content"] == OPAQUE
            outputs = [e for e in data["input"] if e["type"] == "function_call_output"]
            assert outputs[-1]["call_id"] == f"t{n}"
            result = outputs[-1]["output"]
            if isinstance(result, list):
                result = result[0]["text"]
            if n % 2:
                assert json.loads(result)["text"] == {1: "", 3: CODE, 5: CODE.replace("17", "42")}[n]
            else:
                assert json.loads(result)["changed"]
        if summary:
            item = dict(type="message", role="assistant", id="msg_compact", status="completed",
                        content=[dict(type="output_text", text="SUMMARY-CHECK", annotations=[])])
        elif n < len(STEPS):
            name, params = STEPS[n]
            item = dict(type="function_call", id=f"fc_{n}", call_id=f"t{n+1}", name=name,
                        arguments=json.dumps({"path": "main.cpp", **params}), status="completed")
        else:
            item = dict(type="message", role="assistant", id="msg_done", status="completed",
                        content=[dict(type="output_text", text="CHECKED", annotations=[])])
        output = [item]
        if n == 0:
            output.insert(0, dict(type="reasoning", id="rs_first", summary=[], encrypted_content=OPAQUE))
        tokens = 250000 if self.server.compact and post == 0 else 42
        response = dict(id=f"resp_{post}", model=self.server.model, status="completed", output=output,
                        usage=dict(input_tokens=tokens, output_tokens=8, total_tokens=tokens+8))
        frames = [dict(type="response.created", response=dict(id=response["id"]))]
        if n == len(STEPS):
            frames.append(dict(type="response.output_text.delta", delta="CHECKED"))
        frames.extend(dict(type="response.output_item.done", output_index=i, item=v) for i, v in enumerate(output))
        frames.append(dict(type="response.completed", response=response))
        body = "".join("event: "+f["type"]+"\ndata: "+json.dumps(f)+"\n\n" for f in frames).encode()
        if hasattr(self, "validated"):
            body = self.validated(raw, frames)
        self.server.posts += 1
        self.send_response(200)
        self.send_header("Content-Type", "text/event-stream")
        self.send_header("Content-Length", str(len(body)))
        self.end_headers()
        self.wfile.write(body)


@contextmanager
def wire(runtime):
    """Run the same declaration decoder as the editor. All data is synthetic."""
    with subprocess.Popen([JVMTests.java / "java", "-Dfile.encoding=UTF-8", "-cp", runtime,
                           "dev.vklab.lab.CodexRpcChecks", "--wire"], text=True, encoding="utf-8",
                          stdout=subprocess.PIPE, stdin=subprocess.PIPE) as pipe:
        def normalize(raw, post):
            pipe.stdin.write(("+" if post else "-") + json.dumps(raw) + "\n")
            pipe.stdin.flush()
            standard = json.loads(pipe.stdout.readline())
            if "tools" not in raw:
                meta = json.loads(raw["client_metadata"]["x-codex-turn-metadata"])
                assert "client_metadata" not in standard
                assert not any(i["type"] == "additional_tools" for i in standard["input"])
                if meta["request_kind"] == "compaction":
                    assert post > 0 and standard["tools"] == []
                else:
                    assert meta["request_kind"] == "turn"
                    first = raw["input"][0]
                    assert first["type"] == "additional_tools" and first["role"] == "developer"
                    assert first["tools"][0]["tools"] == standard["tools"]
                    assert raw["input"][1:] == standard["input"]
            return standard
        try:
            yield normalize
        finally:
            pipe.stdin.close()
            if pipe.wait(10) != 0:
                raise AssertionError("Responses declaration not accepted")


def check(exe, provider, model, runtime, handler=Synthetic, effort="high", images=False, compact=False, wire=None):
    with ThreadingHTTPServer(("127.0.0.1", 0), handler) as server, tempfile.TemporaryDirectory() as home:
        server.posts, server.error, server.names, server.model = 0, None, None, model
        server.effort = effort
        server.compact = compact
        server.images = images
        server.wire = wire
        threading.Thread(target=server.serve_forever, daemon=True).start()
        try:
            run = subprocess.run([JVMTests.java / "java", "-Dfile.encoding=UTF-8",
                                  "-Dprobe.ephemeral="+str(provider == "OPENAI" and effort == "high" and not compact),
                                  "-Dprobe.effort="+effort, "-cp", runtime,
                                  "-Dprobe.images="+str(images),
                                  "-Dprobe.compact="+str(compact),
                                  "dev.vklab.lab.CodexProbe", exe, str(server.server_port), provider, model],
                                 cwd=home, timeout=90)
        finally:
            server.shutdown()
            if server.error:
                raise server.error
        run.check_returncode()
        assert server.posts == (7 if compact else 6)


if __name__ == "__main__":
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("codex", type=Path, nargs="?", help="Path to the pinned Windows CLI")
    cli.add_argument("--frames-only", action="store_true", help="Offline JVM tests without the Windows CLI")
    cli.add_argument("--catalog", type=Path,
                     help="Also test all visible IDs from 0.180.0 codex-rs/models-manager/models.json")
    options = cli.parse_args()
    if options.frames_only == bool(options.codex):
        cli.error("provide either --frames-only or a path to codex.exe")
    catalog = []
    if options.catalog:
        if options.frames_only:
            cli.error("--catalog requires the pinned Windows CLI")
        source = options.catalog.read_bytes()
        if hashlib.sha256(source).hexdigest() != CATALOG_SHA256:
            cli.error("expected the unmodified 0.180.0 model catalogue")
        catalog = [m["slug"] for m in json.loads(source)["models"] if m["visibility"] == "list"]
    if options.codex:
        exe = options.codex.resolve(strict=True)
        with exe.open("rb") as f:
            if hashlib.file_digest(f, "sha256").hexdigest() != SHA256:
                raise SystemExit("Expected the pinned, Authenticode-verified Windows binary")
    JVMTests.setUpClass()
    try:
        with tempfile.TemporaryDirectory() as out:
            android = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
            runtime = os.pathsep.join((out, JVMTests.cp, str(android)))
            subprocess.run([JVMTests.java / "javac", "-encoding", "UTF-8", "-cp", runtime, "-d", out,
                            HERE.parents[1] / "app/src/main/java/dev/vklab/lab/CodexStdio.java",
                            HERE.parents[1] / "app/src/main/java/dev/vklab/lab/CodexWire.java",
                            HERE / "CodexProbe.java", HERE / "CodexRpcChecks.java"], check=True)
            subprocess.run([JVMTests.java / "java", "-cp", runtime, "dev.vklab.lab.CodexRpcChecks"],
                           check=True, timeout=30)
            if options.codex:
                check(exe, "OPENAI", "gpt-5.4-mini", runtime)
                check(exe, "DEEPSEEK", "deepseek-v4-pro", runtime)
                check(exe, "OPENAI", "gpt-5.4-mini", runtime, effort="none")
                check(exe, "DEEPSEEK", "deepseek-v4-pro", runtime, effort="max")
                with wire(runtime) as normalize:
                    for model in ("gpt-5.5", "gpt-5.4", "gpt-5.5-codex", "fixture-unlisted",
                                  "gpt-6.3-astra", "gpt-6.2-sol", "gpt-5.6-terra"):
                        print("Synthetic CHATGPT auto", model, flush=True)
                        check(exe, "CHATGPT", model, runtime, effort="", wire=normalize)
                    print("Synthetic CHATGPT auto gpt-6.3-astra with compaction", flush=True)
                    check(exe, "CHATGPT", "gpt-6.3-astra", runtime, effort="", images=True,
                          compact=True, wire=normalize)
                    for model in catalog:
                        print("Bundled model ID / synthetic CHATGPT auto images", model, flush=True)
                        check(exe, "CHATGPT", model, runtime, effort="", images=True,
                              compact=model == "gpt-6.3-astra", wire=normalize)
    finally:
        JVMTests.doClassCleanups()
