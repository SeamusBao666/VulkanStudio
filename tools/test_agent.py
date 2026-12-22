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

    def test_wifi_mcp_entrypoint(self):
        # Exercise the real argument parser and stdio framing with a test-only invitation.
        link = {"mode": "wifi-tls", "host": "10.0.0.8", "port": 23456, "expires": int(time.time()+120),
                "key": "J"*43, "sha256": "K"*43, "guide": "example"}
        lines = [{"method": "initialize", "id": 0}, {"method": "notifications/initialized"},
                 {"method": "tools/list", "id": 1},
                 {"method": "tools/call", "id": 2, "params": {"name": "status"}}]
        stdin = io.BytesIO(b"".join(agent.encode({"jsonrpc": "2.0", **m}) + b"\n" for m in lines))
        stdout, stderr = io.BytesIO(), io.StringIO()

        def transport(port, key, op, body, endpoint):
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
        output = stdout.getvalue().decode()
        replies = {r["id"]: r["result"] for r in map(json.loads, output.splitlines())}
        intro = replies[0]["instructions"]
        self.assertIn("C++17", intro)
        self.assertIn("request", intro)
        self.assertNotIn("main.cpp", intro)
        self.assertNotIn("轮询 state", intro)
        self.assertIn("可按需组合", intro)
        self.assertLess(len(intro), 200)
        tools = {item["name"]: item for item in replies[1]["tools"]}
        self.assertIn("oneOf", tools["operate"]["inputSchema"]["properties"]["command"])
        self.assertNotIn("run", tools)
        self.assertFalse(replies[2]["isError"])
        for secret in (link["key"], "B"*43):
            self.assertNotIn(secret, output + stderr.getvalue())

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
    public static long elapsedRealtime() {return System.nanoTime()/1000000;}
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
            if (nativeMode.get()&&op.equals("catalog")) reply.json(Protocol.obj("state",Protocol.obj("type","object")));
            else if (op.equals("screenshot")) reply.png(new android.graphics.Bitmap());
            else if (op.equals("request")) reply.json(Protocol.obj("mode","console","prompt","test","requestId","test1"));
            else reply.json(Protocol.obj("status","ok","op",op,"body",body));
        })) {
            java.io.BufferedReader control = new java.io.BufferedReader(new java.io.InputStreamReader(System.in));
            String command="restart";
            do {
                nativeMode.set(command.equals("mcp"));
                String token = nativeMode.get()?service.startMcp(null,null,()->{}):service.start();
                System.out.println(service.port()+" "+token);
                command=control.readLine();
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

    def reauth(self):
        port, self.token = self.proc.stdout.readline().decode().split()
        self.port = int(port)

    def test_native_mcp_boundary(self):
        self.proc.stdin.write(b"mcp\n")
        self.proc.stdin.flush()
        self.reauth()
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
        post(init, 403, Origin="https://example.org")
        post(init, 403, Host="example.org")
        post(init, 406, Accept="text/plain")
        post(b"", 404, method="GET", path="/v1/project")
        post(b'{"id":1,"id":2}', 400)
        post(b'{"key":' + b'['*200 + b']'*200 + b'}', 400)
        sid, hello = post(init, 200)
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
        self.assertEqual(len(post(message, 200)[1]["result"]["tools"]), 8)
        post(b"", 405, method="GET")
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
