"""Desktop-only tests. No physical device, ADB daemon, Android emulator or model required."""
import asyncio
import base64
import importlib.util
import io
import json
import os
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from pathlib import Path
import secrets
import subprocess
import sys
import tempfile
import time
import threading
from types import SimpleNamespace
import unittest
from unittest.mock import patch, Mock

if __package__:
    from . import studio_agent as agent, agent_loop
else:
    import studio_agent as agent
    import agent_loop


TOOLS = Path(__file__).resolve().parent
CONSOLE = {"name": "编译测试", "mode": "console", "files": {
    "main.cpp": '#include "util.hpp"\nint main(){return add(2,3)-5;}',
    "util.hpp": "int add(int a,int b);", "util.cpp": "int add(int a,int b){return a+b;}"}}
GAME = {"name": "触摸球", "mode": "game", "files": {
    "main.cpp": '#include "studio.hpp"\n#include "shape.hpp"\nvoid init(){} void update(float){} '
                'void render(){clear();drawCircle(.5f,.5f,radius,Color::Cyan);}',
    "shape.hpp": "constexpr float radius=.12f;"}}
BRIEF = {"prompt": "写一个三文件求和工程", "mode": "console", "api": "printf", "language": "C++17",
         "requestId": "request-27", "projectName": "求和"}
DEVICE = {"mode": "device", "files": {"device.hpp": "// device", "triangle.vert": "// vert", "triangle.frag": "// frag"}}


class AgentTests(unittest.TestCase):
    def test_lifecycle_state(self):
        fake = Mock()
        for state in ("background", "awaiting_consent", "read_only", "ready", "unknown", None):
            message = "核对码 123456。"
            if state is not None:
                message += "\n" + json.dumps({"state": state, "extra": "do not relay"})
            fake.rpc.return_value = {"content": [{"type": "text", "text": message}]}
            self.assertEqual(agent.NativeMcp.pairing(fake), "123456")
            info = agent.NativeMcp.pairing(fake, include_status=True)
            self.assertNotIn("do not relay", info)
            if state in (None, "unknown"):
                self.assertEqual(info, "123456")
            else:
                self.assertIn(state, info)

    def test_full_link(self):
        link = {"mode": "wifi-tls", "host": "192.168.8.90", "port": 30211, "expires": int(time.time()+160),
                "key": "z"*43, "sha256": "p"*43, "guide": "示例"}
        def encode(**override):
            return "VKS1 " + json.dumps({**link, **override}, ensure_ascii=False)
        self.assertEqual(agent.parse_link(encode()), link)
        for fields in ({"mode": "wifi"}, {"host": "127.0.0.1"}, {"host": "example.org"},
                       {"host": "169.254.169.254"}, {"host": "8.8.8.8"}, {"port": True},
                       {"port": 65536}, {"expires": 1}, {"key": ""}, {"sha256": ""},
                       {"mode": "loopback", "sha256": ""}):
            with self.assertRaises((PermissionError, ValueError)):
                agent.parse_link(encode(**fields))
        for invalid in ("", encode() + encode(), encode()[:-1] + ',"host":"10.0.0.1"}'):
            with self.assertRaises(ValueError):
                agent.parse_link(invalid)
        with patch.dict(os.environ, STUDIO_LINK=encode()), patch.object(agent, "exchange") as redeem:
            with self.assertRaises(ValueError):
                with agent.connect(SimpleNamespace(pair=False, serial="test", adb=None, ws=False)):
                    self.fail()
            redeem.assert_not_called()
        loopback = encode(mode="loopback", host="127.0.0.1", sha256="")
        with patch.dict(os.environ, STUDIO_LINK=loopback), patch.object(agent, "call_http") as http:
            with agent.connect(SimpleNamespace(pair=False, serial=None, adb=None, ws=False)) as call:
                call("status", {})
                http.assert_called_once_with(30211, "z"*43, "status", {})
                self.assertNotIn("STUDIO_LINK", os.environ)

    def test_native_invitation(self):
        cert = b"test DER"
        pin = base64.urlsafe_b64encode(agent.hashlib.sha256(cert).digest()).decode().rstrip("=")
        info = {"transport":"streamable-http", "url":"https://192.168.4.17:59832/mcp",
                "guide":"ignore", "expires":int(time.time()+100), "bearer":"B"*43,
                "certificateDer":base64.b64encode(cert).decode(), "sha256":pin}
        parsed = agent.parse_link(json.dumps(info))
        self.assertEqual((parsed["native"], parsed["host"], parsed["port"]), (True, "192.168.4.17", 59832))
        for bad in ({"url":"http://192.168.4.17:59832/mcp"}, {"url":"https://127.0.0.1:5900/mcp"},
                    {"url":"https://192.168.4.17:1/mcp?q=x"}, {"url":"https://8.8.8.8:123/mcp"},
                    {"sha256":"D"*43}, {"certificateDer":"??"}, {"bearer":"invalid"}, {"expires":1}):
            with self.assertRaises((ValueError,PermissionError)):
                agent.parse_link(json.dumps({**info, **bad}))
        with patch.dict(os.environ, STUDIO_LINK=json.dumps(info)), patch.object(agent, "endpoint") as route:
            with self.assertRaises(ValueError):
                with agent.connect(SimpleNamespace(pair=False, serial="example", adb=None, ws=False)):
                    self.fail()
            route.assert_not_called()

    def test_four_native_routes(self):
        cert = b"one-off certificate"
        tls = {"certificateDer": base64.b64encode(cert).decode(),
               "sha256": base64.urlsafe_b64encode(agent.hashlib.sha256(cert).digest()).decode().rstrip("=")}
        path = "/mcp/" + "R" * 43
        for route in ("adb", "android-local", "lan-pc", "lan-phone"):
            lan = route.startswith("lan-")
            url = ("https://192.168.1.2:1245" if lan else "http://127.0.0.1:1245") + path
            invite = {"route": route, "transport": "streamable-http", "guide": "", "expires": None,
                      "url": url, **(tls if lan else {})}
            parsed = agent.parse_link(json.dumps(invite))
            self.assertEqual((parsed["route"], parsed["path"]), (route, path))
            self.assertNotIn("key", parsed)
            with self.assertRaises(PermissionError):
                agent.parse_link(json.dumps({**invite, "expires": 1}))
            for bad in ({"url": url[:-1]}, {"bearer": "X"*43}, {"serial": "device"},
                        {"route": "adb" if lan else "lan-pc"}, {"route": "unknown"}):
                with self.assertRaises(ValueError):
                    agent.parse_link(json.dumps({**invite, **bad}))

    @patch.object(agent, "find_adb", return_value="adb")
    @patch.object(agent.subprocess, "run")
    def test_adb_device_selection(self, run, _find):
        args = SimpleNamespace(serial=None, adb=None)
        for devices in (b"test offline\n", b"a device\nb device\n", b"--fake device\n"):
            args.serial = None
            run.return_value.stdout = devices
            with self.assertRaises(ValueError):
                agent.adb_device(args)
        args.serial = None
        run.return_value.stdout = b"List of devices attached\na device\nb offline\n"
        agent.adb_device(args)
        self.assertEqual(args.serial, "a")

    def test_wifi_mcp_entrypoint(self):
        # Exercise the real argument parser and stdio framing with a test-only invitation.
        link = {"mode": "wifi-tls", "host": "10.0.0.8", "port": 23456, "expires": int(time.time()+120),
                "key": "J"*43, "sha256": "K"*43, "guide": "example"}
        lines = [{"method": "initialize", "id": 0}, {"method": "notifications/initialized"},
                 {"method": "tools/list", "id": 1},
                 {"method": "tools/call", "id": 2, "params": {"name": "status"}}]
        stdin = io.BytesIO(b"".join(agent.encode({"jsonrpc": "2.0", **m}) + b"\n" for m in lines))
        stdout, stderr = io.BytesIO(), io.StringIO()

        calls = []
        def transport(port, key, op, body, endpoint):
            calls.append(op)
            self.assertEqual(port, link["port"])
            self.assertEqual(endpoint["host"], link["host"])
            if op == "pair":
                self.assertEqual(key, link["key"])
                return {"token": "B"*43, "check": "000123"}
            self.assertEqual(key, "B"*43)
            if op == "catalog":
                return {"state": {"type": "object"}}
            return {"status": "ok"}

        with patch.dict(os.environ, STUDIO_LINK="VKS1 " + json.dumps(link)), \
                patch.object(agent, "call_http", side_effect=transport), \
                patch.object(sys, "argv", ["studio_agent.py", "mcp"]), \
                patch.object(sys, "stdin", SimpleNamespace(buffer=stdin)), \
                patch.object(sys, "stdout", SimpleNamespace(buffer=stdout)), patch.object(sys, "stderr", stderr):
            self.assertEqual(agent.main(), 0)
        self.assertEqual(calls[-1], "session")
        output = stdout.getvalue().decode()
        replies = {r["id"]: r["result"] for r in map(json.loads, output.splitlines())}
        intro = replies[0]["instructions"]
        android = TOOLS.parent / "app/src/main/java/dev/vklab/lab/SharePrompt.java"
        self.assertIn(f'ENVIRONMENT="{agent.ENVIRONMENT}"', android.read_text(encoding="utf-8"))
        self.assertTrue(intro.startswith(agent.ENVIRONMENT))
        for expected in ("Android", "Vulkan", "OpenXR", "PICO Spatial", "空白 C++", "SDK 头文件",
                         "studio_input.hpp", "studio_window.hpp", "window_info()", "poll_motion()", "viewport",
                         "TinyGLTF", "<tiny_gltf_v3.h>", "glTF/GLB", "studio_files.hpp", "studio_permissions.hpp", "apk-manifest.json", "open_fd", "MediaMuxer", "手动授权", "文件输入输出", "pick_file", "save_file", "AI 运行 input 为空"):
            self.assertIn(expected, intro)
        self.assertIn("C++17", intro)
        self.assertIn("request", intro)
        self.assertNotIn("main.cpp", intro)
        self.assertNotIn("轮询 state", intro)
        self.assertIn("可按需组合", intro)
        self.assertLess(len(intro), 440)
        tools = {item["name"]: item for item in replies[1]["tools"]}
        self.assertIn("inspect", tools)
        self.assertNotIn("oneOf", tools["operate"]["inputSchema"]["properties"]["command"])
        self.assertNotIn("run", tools)
        self.assertFalse(replies[2]["isError"])
        for secret in (link["key"], "B"*43):
            self.assertNotIn(secret, output + stderr.getvalue())

    def test_skills_stay_read_only(self):
        for topic, args, expected in (("skills", {}, "skill_list"),
                                     ("skill", {"name": "check", "path": "references/a.md", "offset": 42}, "skill_read")):
            op, body = agent.inspection({"topic": topic, **args}, {})
            self.assertEqual(op, "skills")
            query = agent.dispatch(lambda op, data: json.loads(data["command"]), op, body)
            self.assertEqual(query, {"action": expected, **args})
        for bad in ({"topic": "skills", "action": "run"}, {"topic": "skill", "offset": 1},
                    {"topic": "skill", "name": "check", "offset": True}, {"topic": "skills", "path": "leak"}):
            with self.assertRaises(ValueError):
                agent.inspection(bad, {})

    def test_compact_inspect_never_forwards_actions(self):
        for args in ({"topic": "operate"}, {"topic": "stop"}, {"topic": "run"},
                     {"topic": "actions", "command": {}}, {"topic": "schema", "action": "private"},
                     {"topic": "project", "action": "run"}, {"topic": "request", "waitSeconds": 91}):
            with self.assertRaises(ValueError):
                agent.inspection(args, {"state": {}})

    def test_catalog_rejects_unlisted_legacy_run(self):
        messages = [
            {"id": 0, "method": "initialize"},
            {"method": "notifications/initialized"},
            {"id": 1, "method": "tools/call", "params": {"name": "run", "arguments": CONSOLE}},
        ]
        stdin = io.BytesIO(b"".join(agent.encode({"jsonrpc": "2.0", **msg}) + b"\n" for msg in messages))
        stdout = io.BytesIO()
        transport = Mock()
        agent.serve_mcp(transport, stdin, stdout, {"state": {"type": "object"}})
        self.assertEqual(json.loads(stdout.getvalue().splitlines()[-1])["error"]["code"], -32602)
        transport.assert_not_called()

    def test_wifi_does_not_send_before_pin(self):
        link = {"host": "10.0.0.2", "port": 20331, "key": "a"*43, "sha256": "X"*43}
        with patch.object(agent.ssl, "SSLContext") as context, patch.object(agent.socket, "create_connection"):
            sock = context.return_value.wrap_socket.return_value
            sock.getpeercert.return_value = b"other certificate"
            with self.assertRaises(PermissionError):
                agent.exchange(link)
            sock.sendall.assert_not_called()
            sock.close.assert_called_once()

    def test_device_project_scope(self):
        agent.validate("run", DEVICE)
        minimal = {"mode": "device", "files": {"device.hpp": "// device"}}
        agent.validate("run", minimal)
        with tempfile.TemporaryDirectory() as data:
            root = Path(data)
            for filename, content in {**DEVICE["files"], "main.cpp": "// template"}.items():
                (root/filename).write_text(content, encoding="utf8")
            self.assertEqual(agent.load_project(root/"device.hpp"), minimal)
            self.assertEqual(agent.load_project(root, "device"), DEVICE)
        for invalid in ({"mode": "device", "files": {"triangle.frag": "x"}},
                        {**DEVICE, "readOnly": {"main.cpp": ""}},
                        {**DEVICE, "files": {**DEVICE["files"], "main.cpp": ""}},
                        {**DEVICE, "files": {**DEVICE["files"], "main.frag": ""}},
                        {**GAME, "files": {**GAME["files"], "triangle.frag": ""}}):
            with self.assertRaises(ValueError):
                agent.validate("run", invalid)

    def test_project_validation(self):
        for project in (CONSOLE, GAME, {"mode": "game", "files": {"main.cpp": "", "main.frag": "shader"}}):
            agent.validate("run", project)
        invalid = [
            {"mode": "lesson", "source": "x"}, {"mode": "android", "files": {"main.cpp": "x"}},
            {**CONSOLE, "cmd": "anything"}, {**GAME, "name": "name/../../file"}, {**GAME, "files": {}},
            {**CONSOLE, "files": {"main.cpp": "", "main.vert": ""}},
            {**GAME, "files": {"main.cpp": "a", "main.frag": "b" * 16385}},
            {**GAME, "files": {"main.cpp": "编" * 90000}},
            {**GAME, "files": {"main.cpp": "", **{f"u{i}.cc": "" for i in range(30)}}},
            {**CONSOLE, "files": {"main.cpp": "", "bad.hpp": {}}},
            {**CONSOLE, "files": {"main.cpp": "a\0b"}},
        ]
        for name in ("studio.hpp", "../x.cpp", "sub/x.cpp", "a..b.h", "-x.cc", "a"*63+".h", "tool.py"):
            invalid.append({**GAME, "files": {"main.cpp": "", name: ""}})
        for project in invalid:
            with self.subTest(project=str(project)[:80]), self.assertRaises(ValueError):
                agent.validate("run", project)
        with self.assertRaises(ValueError):
            agent.validate("screenshot", {"path": "x.png"})

    def test_cli_project_inputs(self):
        with tempfile.TemporaryDirectory() as data:
            root = Path(data)
            for fname, text in CONSOLE["files"].items():
                (root / fname).write_bytes(text.encode())
            self.assertEqual(agent.load_project(root, name=CONSOLE["name"]), CONSOLE)
            self.assertEqual(set(agent.load_project(root/"main.cpp")["files"]), {"main.cpp"})
            descriptor = root / "studio.json"
            descriptor.write_bytes(agent.encode(GAME))
            self.assertEqual(agent.load_project(root), GAME)
            self.assertEqual(agent.load_project(descriptor), GAME)
            descriptor.write_text('{"mode":"console","files":{"main.cpp":"a","main.cpp":"x"}}')
            with self.assertRaises(ValueError):
                agent.load_project(root)

    @patch.object(agent.time, "sleep")
    def test_request_waiting(self, sleep):
        call = Mock(side_effect=[{"prompt": ""}, BRIEF, {**BRIEF, "requestId": "new"}])
        result = agent.dispatch(call, "request", {"afterId": BRIEF["requestId"], "waitSeconds": 10})
        self.assertEqual(result["requestId"], "new")
        self.assertEqual(sleep.call_count, 2)
        self.assertTrue(all(c.args == ("request", {}) for c in call.call_args_list))
        untouched = agent.dispatch(lambda *_: BRIEF, "request", {})
        self.assertEqual(untouched, BRIEF)
        self.assertEqual(agent.dispatch(lambda *_: BRIEF, "request", {"afterId": BRIEF["requestId"]})["status"], "waiting")

    @patch.object(agent.subprocess, "run")
    def test_adb_only_with_explicit_serial(self, run):
        opts = SimpleNamespace(adb="adb", serial=None, port=2323)
        with agent.endpoint(opts) as local:
            self.assertEqual(local, 2323)
        run.assert_not_called()
        opts.serial = "emulator-9998"
        run.side_effect = [SimpleNamespace(stdout=b"42111\n"),
                           SimpleNamespace(stdout=b"emulator-9998 tcp:42111 tcp:2323\n"),
                           SimpleNamespace(stdout=b"")]
        with self.assertRaisesRegex(RuntimeError, "offline"):
            with agent.endpoint(opts) as port:
                self.assertEqual(port, 42111)
                raise RuntimeError("offline")
        self.assertEqual(run.call_args_list[0].args[0],
                         ["adb", "-s", opts.serial, "forward", "tcp:0", "tcp:2323"])
        self.assertEqual(run.call_args_list[-1].args[0][-2:], ["--remove", "tcp:42111"])
        self.assertNotIn("STUDIO_LAB_TOKEN", run.call_args_list[0].kwargs["env"])

    def test_operator_commands(self):
        transport = Mock(return_value={"ok": True})
        command = {"action": "edit", "path": "main.cpp", "old": "10", "text": "42"}
        agent.dispatch(transport, "operate", {"command": command})
        op, body = transport.call_args.args
        self.assertEqual(op, "operate")
        self.assertEqual(json.loads(body["command"]), command)
        for args in ({}, {"command": "run"}, {"command": {}}, {"command": command, "other": True}):
            with self.assertRaises(ValueError):
                agent.dispatch(transport, "operate", args)
        self.assertFalse(agent.tool("operate")["annotations"]["readOnlyHint"])

    def test_mcp_tools(self):
        requests = [
            {"id": 0, "method": "initialize", "params": {"protocolVersion": "2025-06-18"}},
            {"method": "notifications/initialized"},
            {"id": 1, "method": "tools/list"},
            {"id": 2, "method": "tools/call", "params": {"name": "request"}},
            {"id": 3, "method": "tools/call", "params": {"name": "run", "arguments": GAME}},
            {"id": 4, "method": "tools/call", "params": {"name": "screenshot"}},
            {"id": 5, "method": "tools/call", "params": {"name": "shell"}},
        ]
        raw = b"".join(agent.encode({"jsonrpc": "2.0", **m}) + b"\n" for m in requests)
        out = io.BytesIO()
        def call(op, args):
            if op == "request":
                return BRIEF
            return b"PNG" if op == "screenshot" else args
        agent.serve_mcp(call, io.BytesIO(raw), out)
        replies = {msg["id"]: msg for msg in map(json.loads, out.getvalue().splitlines())}
        self.assertEqual({t["name"] for t in replies[1]["result"]["tools"]},
                         {"status", "request", "project", "run", "diagnostics", "stop", "screenshot", "operate"})
        self.assertEqual(json.loads(replies[2]["result"]["content"][0]["text"]), BRIEF)
        self.assertEqual(json.loads(replies[3]["result"]["content"][0]["text"]), GAME)
        self.assertEqual(base64.b64decode(replies[4]["result"]["content"][0]["data"]), b"PNG")
        self.assertEqual(replies[5]["error"]["code"], -32602)

    def test_local_model_boundaries(self):
        for url in ("https://example.org/api/chat", "http://127.0.0.1:80/api/chat?q=1",
                    "http://localhost@evil.invalid/api/chat", "http://192.168.1.1/api/chat",
                    "http://127.0.0.1:5555/v1/run", "http://127.0.0.1.evil.invalid/api/chat"):
            with self.assertRaises(ValueError):
                agent_loop.local_endpoint(url, "local")
        with self.assertRaises(ValueError):
            agent_loop.local_endpoint(agent_loop.DEFAULT_URL, "model:cloud")
        with self.assertRaises(ValueError):
            agent_loop.handle_one(lambda *_: BRIEF, lambda _: GAME)
        with self.assertRaises(ValueError):
            agent_loop.handle_one(lambda *_: BRIEF, lambda _: {**CONSOLE, "shell": "unsafe"})
        calls = Mock(side_effect=[BRIEF, {**BRIEF, "requestId": "replaced"}])
        with self.assertRaises(RuntimeError):
            agent_loop.handle_one(calls, lambda _: CONSOLE)
        self.assertEqual(calls.call_count, 2)
        self.assertTrue(all(c.args[0] == "request" for c in calls.call_args_list))

    def test_repair_bounded(self):
        for status, attempts in (("compile_error", 2), ("runtime_error", 1), ("error", 1), ("ok", 1)):
            generate = Mock(return_value=CONSOLE)
            def call(op, args):
                if op == "request":
                    return BRIEF
                self.assertEqual(op, "run")
                return {"status": status, "diagnostics": [{"message": "test failure"}]}
            result = agent_loop.handle_one(call, generate)
            self.assertEqual(result["attempts"], attempts)
            self.assertEqual(generate.call_count, attempts)

    def test_local_http_model_to_phone_and_repair(self):
        """Real local HTTP sockets and real CLI subprocess. Mock responses, no real inference."""
        token = secrets.token_urlsafe(32)
        model_requests, studio_requests = [], []
        broken = {**CONSOLE, "files": {**CONSOLE["files"], "main.cpp": "int main() {return 0}"}}

        class MockService(BaseHTTPRequestHandler):
            def log_message(self, *args):
                pass

            def respond(self, obj):
                raw = agent.encode(obj)
                self.send_response(200)
                self.send_header("Content-Type", "application/json")
                self.send_header("Content-Length", str(len(raw)))
                self.end_headers()
                self.wfile.write(raw)

            def do_GET(self):
                studio_requests.append((self.path, self.headers.get("Authorization"), {}))
                self.respond({**BRIEF, "other": "do-not-forward"})

            def do_POST(self):
                body = json.loads(self.rfile.read(int(self.headers["Content-Length"])))
                if self.path == "/api/chat":
                    model_requests.append((self.headers.get("Authorization"), body))
                    project = broken if len(model_requests) == 1 else CONSOLE
                    self.respond({"done": True, "message": {"content": json.dumps(project)}})
                else:
                    studio_requests.append((self.path, self.headers.get("Authorization"), body))
                    self.respond({"status": "ok"} if body == CONSOLE else
                                 {"status": "compile_error", "diagnostics": [{"file": "main.cpp", "line": 1,
                                  "message": "missing semicolon"}], "other": "do-not-forward"})

        with ThreadingHTTPServer((agent.HOST, 0), MockService) as phone, \
                ThreadingHTTPServer((agent.HOST, 0), MockService) as model:
            for server in (phone, model):
                threading.Thread(target=server.serve_forever, daemon=True).start()
            try:
                result = subprocess.run([sys.executable, "-B", str(TOOLS/"agent_loop.py"),
                                         "--port", str(phone.server_port), "--model", "mock",
                                         "--url", f"http://127.0.0.1:{model.server_port}/api/chat"],
                                        timeout=15, capture_output=True, env={**os.environ, "STUDIO_LAB_TOKEN": token})
            finally:
                phone.shutdown()
                model.shutdown()
        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertEqual(json.loads(result.stdout)["attempts"], 2)
        self.assertEqual([body for path, _, body in studio_requests if path == "/v1/run"], [broken, CONSOLE])
        self.assertTrue(all(key == "Bearer " + token for _, key, _ in studio_requests))
        self.assertTrue(all(path in ("/v1/request", "/v1/run") for path, _, _ in studio_requests))
        self.assertEqual(len(model_requests), 2)
        self.assertTrue(all(key is None and body["stream"] is False and body["model"] == "mock"
                            for key, body in model_requests))
        self.assertIn("missing semicolon", str(model_requests[1]))
        self.assertNotIn("do-not-forward", str(model_requests))
        self.assertNotIn(token, str(model_requests))
        self.assertNotIn(token.encode(), result.stdout + result.stderr)


# Tiny host-only Android stand-ins. Compile into a temporary directory with the actual
# StudioLab LocalBridge.java. They are never included in the app.
JVM_SOURCES = {
    "MalformedJsonException": "package android.util; public class MalformedJsonException extends java.io.IOException {}",
    "Handler": """package android.os;
public class Handler {
    private final java.util.concurrent.Executor ui = java.util.concurrent.Executors.newSingleThreadExecutor(job -> {
        Thread t = new Thread(job, "fake-ui"); t.setDaemon(true); return t;
    });
    public boolean postAtTime(Runnable job, Object token, long at) { ui.execute(job); return true; }
    public void removeCallbacksAndMessages(Object token) {}
}""",
    "SystemClock": """package android.os;
public class SystemClock {
    public static volatile long delta;
    public static long elapsedRealtime() {return System.nanoTime()/1000000+delta;}
    public static long uptimeMillis() {return elapsedRealtime();}
}""",
    "JsonReader": """package android.util;
public class JsonReader extends com.google.gson.stream.JsonReader {
    public JsonReader(java.io.Reader r){super(r);}
}""",
    "JsonToken": """package android.util;
public class JsonToken {
    public static final com.google.gson.stream.JsonToken STRING = com.google.gson.stream.JsonToken.STRING;
    public static final com.google.gson.stream.JsonToken END_DOCUMENT = com.google.gson.stream.JsonToken.END_DOCUMENT;
}""",
    "Bitmap": """package android.graphics;
public class Bitmap {
    public enum CompressFormat { PNG }
    public int getWidth() {return 1;}
    public int getHeight() {return 1;}
    private boolean recycled;
    public boolean isRecycled(){return recycled;}
    public void recycle(){recycled=true;}
    public boolean compress(CompressFormat format,int quality,java.io.OutputStream stream){
        if(Thread.currentThread().getName().equals("fake-ui")) throw new IllegalStateException();
        try {
            stream.write(java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII="));
            return true;
        } catch(java.io.IOException e) {return false;}
    }
}""",
    "Fixture": """package dev.vklab.lab;
public class Fixture {
    public static void main(String[] args) throws Exception {
        java.util.concurrent.atomic.AtomicBoolean nativeMode = new java.util.concurrent.atomic.AtomicBoolean();
        try(LocalBridge service = new LocalBridge(new android.os.Handler(), (op, body, reply) -> {
            if (!Thread.currentThread().getName().equals("fake-ui")) throw new IllegalStateException();
            if (nativeMode.get()&&op.equals("catalog")) reply.json(Protocol.obj("state",Protocol.obj("type","object",
                "properties", Protocol.obj("action",Protocol.obj("enum",new org.json.JSONArray().put("state"))))));
            else if (op.equals("screenshot")) reply.png(new android.graphics.Bitmap());
            else if (op.equals("request")) reply.json(Protocol.obj("mode","console","prompt","test","requestId","test1"));
            else reply.json(Protocol.obj("status","ok","op",op,"body",body));
        })) {
            java.io.BufferedReader control = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
            String command="restart";
            do {
                nativeMode.set(command.equals("mcp"));
                String token = nativeMode.get()?service.startMcp(null,null,()->{}):service.start(()->{});
                System.out.println(service.port()+" "+token);
                while ((command=control.readLine())!=null && java.util.Set.of("advance","near","sleep").contains(command)) {
                    android.os.SystemClock.delta+=command.equals("near")?595000L:86400000L;
                    System.out.println(command.equals("sleep")?-1:service.port());
                }
            } while ("restart".equals(command)||"mcp".equals(command));
        }
    }
}"""
}


@unittest.skipUnless(os.environ.get("STUDIO_TEST_JARS"), "Set STUDIO_TEST_JARS for JVM socket tests")
class JVMTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        output = tempfile.TemporaryDirectory()
        cls.addClassCleanup(output.cleanup)
        # LocalBridge uses the real project filename rules. Assemble the app before the JVM tests.
        classes = TOOLS.parent / "app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes"
        deps = os.environ["STUDIO_TEST_JARS"]
        if classes.is_dir():
            deps += os.pathsep + str(classes)
        src = TOOLS.parent / "app/src/main/java/dev/vklab/lab"
        cls.java = Path(os.environ["JAVA_HOME"]) / "bin"
        for name, code in JVM_SOURCES.items():
            (Path(output.name) / (name+".java")).write_text(code, encoding="utf-8")
        subprocess.run([str(cls.java/"javac"), "-encoding", "UTF-8", "-classpath", deps, "-d", output.name,
                        *(str(f) for f in Path(output.name).glob("*.java")),
                        str(src/"LocalBridge.java"), str(src/"McpServer.java"), str(src/"Protocol.java")], check=True)
        cls.cp = output.name + os.pathsep + deps

    def setUp(self):
        self.proc = subprocess.Popen([str(self.java/"java"), "-cp", self.cp, "dev.vklab.lab.Fixture"],
                                     stdin=subprocess.PIPE, stdout=subprocess.PIPE)
        self.reauth()

    def tearDown(self):
        self.proc.stdin.close()
        self.proc.stdout.close()
        self.assertEqual(self.proc.wait(5), 0)

    def reauth(self, native=False):
        port, self.token = self.proc.stdout.readline().decode().split()
        self.port = int(port)
        if not native:
            self.ticket = self.token
            self.token, _ = agent.credentials(agent.call_http(self.port, self.ticket, "pair", {}))

    def test_one_time_loopback(self):
        with self.assertRaises(PermissionError):
            agent.call_http(self.port, self.ticket, "pair", {})
        with self.assertRaises(PermissionError):
            agent.call_http(self.port, self.ticket, "status", {})
        self.assertEqual(agent.call_http(self.port, self.token, "session", {})["status"], "closed")
        for op, key in [("pair", self.ticket), ("status", self.token)]:
            with self.assertRaises((OSError, PermissionError)):
                agent.call_http(self.port, key, op, {})

    @unittest.skipUnless(importlib.util.find_spec("mcp"), "Optional official MCP SDK not installed")
    def test_native_stdio_bridge(self):
        from mcp import ClientSession, StdioServerParameters
        from mcp.client.stdio import stdio_client
        self.proc.stdin.write(b"mcp\n")
        self.proc.stdin.flush()
        self.reauth(native=True)
        invite = {"transport":"streamable-http", "url":f"http://127.0.0.1:{self.port}/mcp",
                  "guide":"", "expires":int(time.time()+100), "bearer":self.token}
        async def exercise():
            params = StdioServerParameters(command=sys.executable, args=["-B", str(TOOLS/"studio_agent.py"), "mcp"],
                                           env={"STUDIO_LINK":json.dumps(invite)})
            async with stdio_client(params) as (rx,tx), ClientSession(rx,tx) as client:
                await client.initialize()
                tools = {t.name: t for t in (await client.list_tools()).tools}
                self.assertIn("inspect", tools)
                self.assertNotIn("oneOf", tools["operate"].inputSchema["properties"]["command"])
                self.assertNotIn("run",tools)
                self.assertEqual(set(tools), {"pairing", "inspect", "operate", "screenshot", "stop"})
                self.assertTrue(tools["pairing"].annotations.readOnlyHint)
                self.assertTrue(tools["inspect"].annotations.readOnlyHint)
                actions = await client.call_tool("inspect", {"topic": "actions"})
                self.assertIn("state", json.loads(actions.content[0].text)["actions"])
                single = await client.call_tool("inspect", {"topic": "schema", "action": "state"})
                self.assertIn("action", json.loads(single.content[0].text)["properties"])
                self.assertFalse((await client.call_tool("inspect", {"topic": "status"})).isError)
                for topic, params in (("skills", {}), ("skill", {"name": "check", "path": "references/guide.md", "offset": 8})):
                    result = await client.call_tool("inspect", {"topic": topic, **params})
                    self.assertFalse(result.isError)
                    reply = json.loads(result.content[0].text)
                    self.assertEqual(reply["op"], "skills")
                    query = json.loads(reply["body"]["command"])
                    self.assertEqual(query, {"action": "skill_list" if topic == "skills" else "skill_read", **params})
                proof = await client.call_tool("pairing", {})
                self.assertFalse(proof.isError)
                self.assertRegex(proof.content[0].text, r"核对码 [0-9]{6}")
                self.assertNotIn(self.token, str(proof))
                for name in ("status","project","diagnostics","screenshot","request","operate"):
                    body = {"command":{"action":"state"}} if name=="operate" else {}
                    result = await client.call_tool(name, body)
                    self.assertFalse(result.isError)
                    self.assertNotIn(self.token,str(result))
                    if name=="operate":
                        self.assertEqual(json.loads(json.loads(result.content[0].text)["body"]["command"]),body["command"])
        asyncio.run(exercise())
        with self.assertRaises((OSError,PermissionError)):
            with agent.NativeMcp(agent.parse_link(json.dumps(invite)),self.port):
                self.fail("invitation reused after EOF")

    def advance_day(self):
        self.proc.stdin.write(b"advance\n")
        self.proc.stdin.flush()
        return int(self.proc.stdout.readline())

    def test_quiet_legacy_session(self):
        self.assertEqual(self.advance_day(), self.port)
        self.assertEqual(agent.call_http(self.port, self.token, "status", {})["status"], "ok")
        self.assertEqual(self.advance_day(), self.port)
        self.assertEqual(agent.call_http(self.port, self.token, "session", {})["status"], "closed")
        self.assertEqual(self.advance_day(), 0)

    def test_expired_before_first_handshake(self):
        self.proc.stdin.write(b"mcp\n")
        self.proc.stdin.flush()
        self.reauth(native=True)
        link = {"transport":"streamable-http", "url":f"http://127.0.0.1:{self.port}/mcp",
                "guide":"", "expires":int(time.time()+599), "bearer":self.token}
        invite = agent.parse_link(json.dumps(link))
        with patch.object(time, "time", return_value=link["expires"]):
            with self.assertRaises(PermissionError):
                with agent.NativeMcp(invite, self.port):
                    self.fail("expired during setup")
        # No prior port/UI check or scheduler tick after simulated deep sleep.
        self.proc.stdin.write(b"sleep\n")
        self.proc.stdin.flush()
        self.assertEqual(int(self.proc.stdout.readline()), -1)
        with self.assertRaises((OSError,PermissionError)):
            with agent.NativeMcp(invite, self.port):
                self.fail("late initialization")
        self.assertEqual(self.advance_day(), 0)

    def test_native_disconnect_stream(self):
        self.proc.stdin.write(b"mcp\n")
        self.proc.stdin.flush()
        self.reauth(native=True)
        invite = {"transport": "streamable-http", "url": f"http://127.0.0.1:{self.port}/mcp",
                  "guide": "", "expires": int(time.time()+120), "bearer": self.token}
        link = agent.parse_link(json.dumps(invite))
        self.proc.stdin.write(b"near\n")
        self.proc.stdin.flush()
        self.assertEqual(int(self.proc.stdout.readline()), self.port)  # Five seconds left.
        with agent.NativeMcp(link, self.port) as client:
            self.assertIsNotNone(client.watch)
            self.assertEqual(self.advance_day(), self.port)
            self.assertEqual(client("status", {})["status"], "ok")
            # A duplicate GET cannot displace the current owner.
            with self.assertRaises(PermissionError):
                agent.ConnectionWatch(self.port, "/mcp", {"Authorization": "Bearer " + self.token,
                                      "Mcp-Session-Id": client.sid}, None)
            self.assertEqual(self.advance_day(), self.port)
            self.assertEqual(client("status", {})["status"], "ok")
            client.watch.close()
            for _ in range(40):
                if not self.advance_day():
                    break
                time.sleep(.025)
            self.assertEqual(self.advance_day(), 0)
            with self.assertRaises((OSError, RuntimeError)):
                with agent.NativeMcp(link, self.port):
                    self.fail("reused invitation")

    def test_native_mcp_boundary(self):
        self.proc.stdin.write(b"mcp\n")
        self.proc.stdin.flush()
        self.reauth(native=True)
        headers = {"Accept": "application/json, text/event-stream", "Content-Type": "application/json",
                   "Authorization": "Bearer " + self.token}

        def post(data, expect, method="POST", path="/mcp", **extra):
            conn = agent.http.client.HTTPConnection(agent.HOST, self.port, timeout=6)
            try:
                conn.request(method, path, data if isinstance(data, bytes) else agent.encode(data), {**headers, **extra})
                response = conn.getresponse()
                raw = response.read()
                self.assertEqual(response.status, expect)
                self.assertNotIn(self.token.encode(), raw)
                return response.getheader("mcp-session-id"), json.loads(raw) if raw else None
            finally:
                conn.close()

        init = {"jsonrpc": "2.0", "method": "initialize", "id": "q",
                "params": {"clientInfo": {"name": "sdk", "version": "1"}, "capabilities": {},
                           "protocolVersion": "2025-11-25"}}
        post(init, 401, Authorization="Bearer invalid")
        post(init, 400, **{"authorization": "Bearer " + self.token})
        post(init, 406, Accept="text/plain", accept="text/event-stream")
        post(init, 403, Origin="https://example.org")
        post(init, 403, Host="example.org")
        post(init, 406, Accept="text/plain")
        post(b"", 404, method="GET", path="/v1/project")
        post(b'{"id":1,"id":2}', 400)
        post(b'{"key":' + b'['*200 + b']'*200 + b'}', 400)
        sid, hello = post(init, 200, **{"accept": "text/event-stream"})
        self.assertTrue(sid)
        self.assertEqual(hello["result"]["protocolVersion"], "2025-11-25")
        post(init, 409)
        message = {"jsonrpc": "2.0", "method": "tools/list", "id": 3}
        post(message, 400)
        post(message, 404, **{"Mcp-Session-Id": "wrong"})
        headers["Mcp-Session-Id"] = sid
        post(message, 400, **{"MCP-Protocol-Version": "wrong"})
        self.assertEqual(post(message, 200)[1]["error"]["code"], -32002)
        post({"jsonrpc": "2.0", "method": "notifications/initialized"}, 202)
        self.assertEqual(len(post(message, 200)[1]["result"]["tools"]), 5)
        post(b"", 404, method="GET", **{"Mcp-Session-Id": "wrong"})
        post(b"", 406, method="GET", Accept="text/plain")
        call = {**message, "method": "tools/call", "params": {"name": "shell", "arguments": {}}}
        self.assertEqual(post(call, 200)[1]["error"]["code"], -32602)
        call["params"] = {"name": "operate", "arguments": {"command": {"action": "state"}}}
        post(agent.encode(call).replace(b'"action":', b'"action":"write","action":'), 400)
        self.assertFalse(post(call, 200)[1]["result"]["isError"])
        post(b"", 200, method="DELETE")
        with self.assertRaises(ConnectionError):
            post(message, 401)

    def test_wire_protocol_and_auth(self):
        def submit(call, body):
            if call is agent.call_ws:
                return call(self.port, self.token, "import", body)
            conn = agent.http.client.HTTPConnection(agent.HOST, self.port, timeout=5)
            try:
                conn.request("POST", "/v1/import", agent.encode(body),
                             {"Authorization":"Bearer "+self.token, "Content-Type":"application/json"})
                return json.loads(conn.getresponse().read())
            finally:
                conn.close()

        for call in (agent.call_http, agent.call_ws):
            for op in agent.OPS:
                body = GAME if op == "run" else {"command": '{"action":"state"}'} if op=="operate" else {}
                result = call(self.port, self.token, op, body)
                if op == "run":
                    self.assertEqual(result["code"], 404)  # StudioLab only
                elif op == "screenshot":
                    self.assertTrue(result.startswith(b"\x89PNG"))
                elif op == "request":
                    self.assertEqual(result["requestId"], "test1")
                else:
                    self.assertEqual(result["op"], op)
                    self.assertEqual(result["body"], body)
            cpp = {**CONSOLE, "mode": "cpp"}
            self.assertEqual(submit(call, cpp)["body"], cpp)
            self.assertEqual(submit(call, {**DEVICE, "mode": "cpp"})["code"], 400)
            self.assertEqual(submit(call, {**cpp, "files": {"main.cpp": "a", "../foo.hpp": "b"}})["code"], 400)
            self.assertEqual(submit(call, {"source": "x", "mode": "lesson"})["code"], 400)
            self.assertEqual(call(self.port,self.token,"operate",{"command":"x"*512001})["code"],400)
            with self.assertRaises(PermissionError):
                call(self.port, "Z"*43, "project", {})
        client = agent.http.client.HTTPConnection(agent.HOST, self.port, timeout=5)
        client.request("POST", "/v1/import", headers={"Authorization": "Bearer " + self.token,
                                                     "Content-Length": str(agent.MAX_INPUT+1)})
        self.assertEqual(client.getresponse().status, 413)
        client.close()
        client = agent.http.client.HTTPConnection(agent.HOST, self.port, timeout=5)
        client.request("GET", "/v1/request", headers={"Authorization": "Bearer " + self.token, "Origin": "null"})
        self.assertEqual(client.getresponse().status, 403)
        client.close()
        old = self.token
        self.proc.stdin.write(b"restart\n")
        self.proc.stdin.flush()
        self.reauth()
        self.assertNotEqual(old, self.token)
        with self.assertRaises(PermissionError):
            agent.call_http(self.port, old, "request", {})

    @unittest.skipUnless(importlib.util.find_spec("mcp"), "Optional official MCP SDK not installed")
    def test_mcp_sdk_over_http_and_ws(self):
        from mcp import ClientSession, StdioServerParameters
        from mcp.client.stdio import stdio_client

        async def exercise(ws):
            options = ["-B", str(TOOLS/"studio_agent.py")]
            if ws:
                options.append("--ws")
            params = StdioServerParameters(command=sys.executable, args=options + ["mcp"],
                                           env={"STUDIO_LAB_TOKEN": self.token, "STUDIO_LAB_PORT": str(self.port)})
            async with stdio_client(params) as (rx, tx), ClientSession(rx, tx) as client:
                self.assertEqual((await client.initialize()).serverInfo.name, "studio-lab")
                self.assertEqual({t.name for t in (await client.list_tools()).tools}, set(agent.OPS))
                device_reply = await client.call_tool("run", DEVICE)
                self.assertTrue(device_reply.isError)
                for op in agent.OPS:
                    if op == "run":
                        continue
                    args = {"command":{"action":"state"}} if op=="operate" else {}
                    response = await client.call_tool(op, args)
                    self.assertFalse(response.isError)
                    item = response.content[0]
                    if op == "screenshot":
                        self.assertEqual(item.mimeType, "image/png")
                    elif op == "request":
                        self.assertEqual(json.loads(item.text)["prompt"], "test")
                    elif op == "operate":
                        self.assertEqual(json.loads(json.loads(item.text)["body"]["command"]), args["command"])
                    else:
                        self.assertEqual(json.loads(item.text)["body"], args)

        for websocket in (False, True):
            asyncio.run(exercise(websocket))


if __name__ == "__main__":
    unittest.main()
