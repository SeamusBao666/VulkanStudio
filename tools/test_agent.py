"""Desktop-only tests. No physical device, ADB daemon, Android emulator or model required."""
import asyncio
import base64
from concurrent.futures import ThreadPoolExecutor
import importlib.util
import io
import json
import os
import re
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
    from . import studio_agent as agent, agent_loop, compare_agent, package_mcp
else:
    import studio_agent as agent
    import agent_loop
    import compare_agent
    import package_mcp


TOOLS = Path(__file__).resolve().parent
APP_BUILD = Path(os.environ.get("STUDIO_TEST_BUILD", TOOLS.parent / "app/build")).resolve()
HELLO = {"protocolVersion":"2025-11-25", "capabilities":{}, "clientInfo":{"name":"test","version":"1"}}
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
    def test_observed_trial_receipts(self):
        header = ",".join(compare_agent.COLUMNS)
        first = "1,DeepSeek,deepseek-v4-pro,high,p1,t1,Agent,pass,6,7,11.25,200,30,fail,2,2,7.10,,"
        second = "2,DeepSeek,deepseek-v4-pro,high,p1,t1,Koog,fail,3,4,14.15,100,20,pass,6,6,18.30,220,22"
        third = first.replace("high", "max")
        output = compare_agent.observed([header, first, second, third])
        self.assertEqual(output["source"], "manually-reviewed-receipts")
        self.assertEqual(len(output["results"]), 2)
        one, other = output["results"]
        for arm in ("Agent", "Koog"):
            self.assertEqual(one["outcomes"][arm], {"attempts": 2, "passed": 1, "successRate": .5, "ranFirst": 1})
        self.assertEqual(one["pairedMedians"]["input"], {"pairs": 1, "Agent": 100, "Koog": 220})
        self.assertEqual(one["pairedMedians"]["tools"], {"pairs": 2, "Agent": 4.5, "Koog": 4})
        self.assertEqual(other["pairedMedians"]["output"], {"pairs": 0, "Agent": None, "Koog": None})
        plan = first.replace("DeepSeek,deepseek-v4-pro", "ChatGPT,gpt-example")
        pairs = compare_agent.observed([header, plan, plan.replace("ChatGPT", "OpenAI")])
        self.assertEqual([r["api"] for r in pairs["results"]], ["ChatGPT", "OpenAI"])
        for invalid in ([header], [header, first, first], [header, first + ",unexpected"], [header, first + "22"],
                        [header, first.replace("fail", "")], [header, first.replace("7.10", "NaN")],
                        [header, first.replace("DeepSeek", "unknown")], [header, first.replace("200", "-2")]):
            with self.assertRaises(ValueError):
                compare_agent.observed(invalid)

    def test_paired_agent_fixtures(self):
        records = [{"provider": "synthetic", "task": "openxr-draft-v1", "timing": "device-elapsed-realtime",
                    "model": model, "effort": effort, "project": "AgentTrialabc", "harness": harness,
                    "attempts": 1, "passed": 1, "outcome": "draft+diff+readback+undo", "studioTools": 6,
                    "posts": 7, "elapsedMsFromGrantTap": 30, "fixtureInputTokens": 728, "fixtureOutputTokens": 70}
                   for model, effort in compare_agent.SELECTIONS for harness in compare_agent.ARMS]
        def lines(rows, code=-1):
            return (["unrelated trace"] + [compare_agent.PREFIX + json.dumps(row) for row in rows] +
                    [f"INSTRUMENTATION_CODE: {code}"])
        first = compare_agent.paired(lines(records))
        second = compare_agent.paired(lines([{**r, "elapsedMsFromGrantTap": 40, "project": "AgentTrialfff"}
                                             for r in records[::-1]]))
        result = compare_agent.summarize([first, second])
        self.assertEqual(result["timingOrigin"], "grantTap")
        self.assertEqual(len(result["results"]), 4)
        for trial in result["results"]:
            self.assertEqual(trial["verifiedFixtures"], 2)
            self.assertEqual(trial["median"]["elapsedMsFromGrantTap"], 35)
            self.assertNotIn("project", trial)
        split = {"firstPostMsFromGrantTap": 5, "lastPostMsFromGrantTap": 20, "idleMsFromGrantTap": 28,
                 "validationMs": 2, "requestBytes": 40000}
        detailed = [{**r, **split} for r in records]
        run = compare_agent.paired(lines(detailed))
        sample = compare_agent.summarize([run])["results"][0]["median"]
        self.assertEqual((sample["idleMsFromGrantTap"], sample["validationMs"]), (28, 2))
        sent = [{**r, "timingOrigin": "send"} for r in detailed]
        from_send = compare_agent.paired(lines(sent))
        self.assertEqual(compare_agent.summarize([from_send])["timingOrigin"], "send")
        with self.assertRaises(ValueError):
            compare_agent.summarize([run, from_send])
        with self.assertRaises(ValueError):
            compare_agent.paired(lines([sent[0], *detailed[1:]]))
        with self.assertRaises(ValueError):
            compare_agent.summarize([first, run])
        for invalid in ({"validationMs": 0}, {"idleMsFromGrantTap": None}, {"lastPostMsFromGrantTap": 31},
                        {"firstPostMsFromGrantTap": 27}, {"requestBytes": False}, {"timingOrigin": "unknown"}):
            with self.assertRaises(ValueError):
                compare_agent.paired(lines([{**detailed[0], **invalid}, *detailed[1:]]))
        for invalid in ({"project":"AgentTrialdef"}, {"effort":"wrong"}, {"task":"unrelated"},
                        {"provider":"live"}, {"passed":0}, {"studioTools":-1}, {"posts":True}):
            with self.assertRaises(ValueError):
                compare_agent.paired(lines([{**records[0], **invalid}, *records[1:]]))
        for invalid in (lines(records[:-1]), lines(records * 2), lines(records, 0), lines(records)[:-1]):
            with self.assertRaises(ValueError):
                compare_agent.paired(invalid)

    def test_lifecycle_state(self):
        fake = agent.NativeMcp(None, 0)
        fake.rpc = Mock()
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
        fake.rpc.return_value = {"content": [{"type": "text", "text": "核对码 123456。"}],
                                 "structuredContent": {"state": "background", "private": "do not relay"}}
        info = agent.NativeMcp.pairing(fake, include_status=True)
        self.assertIn("background", info)
        self.assertNotIn("do not relay", info)
        self.assertEqual(fake.pairing_state()[1], {"state":"background"})
        fake.rpc.return_value["structuredContent"].update(
            {"connected":True, "canRead":"false", "canExecute":1, "projectChanged":"true", "next":"do not relay"})
        self.assertEqual(fake.pairing_state()[1], {"state":"background", "connected":True})
        fake.rpc.return_value["structuredContent"].update({"state":"ready", "projectChanged":True})
        display, data = fake.pairing_state()
        self.assertEqual(data, {"state":"ready", "connected":True, "projectChanged":True})
        self.assertIn("旧指令已失效", display)
        self.assertIn("state", display)
        self.assertNotIn("do not relay", display)
        fake.rpc.return_value["structuredContent"]["projectChanged"] = False
        display, data = fake.pairing_state()
        self.assertIs(data["projectChanged"], False)
        self.assertNotIn("旧指令已失效", display)
        fake.rpc.return_value["structuredContent"]["state"] = []
        self.assertEqual(fake.pairing_state(), ("123456", {}))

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

    @patch.object(agent, "find_adb", return_value="adb")
    @patch.object(agent.subprocess, "run")
    def test_adb_package_selection(self, run, _find):
        args = SimpleNamespace(serial="emulator-9998", adb=None)
        link = {"route": "adb", "transport": "streamable-http", "guide": "",
                "expires": int(time.time()) + 300, "url": "http://127.0.0.1:1245/mcp/" + "R" * 43}
        run.return_value = SimpleNamespace(stdout=agent.encode(link), returncode=0)
        for chosen in ("dev.vklab.lab.drivers.lab30", "dev.vklab.lab.review.dec28", "dev.vklab.lab.atoms.preview", "dev.vklab.lab", "dev.vklab.lab.koog", "dev.vklab.lab.spatial", "dev.vklab.lab.koog.protest", "dev.vklab.lab.agent.preview", "dev.vklab.lab.web.preview", "dev.vklab.lab.web.media"):
            args.adb_package = chosen
            run.reset_mock()
            self.assertEqual(json.loads(agent.adb_invitation(args)), link)
            self.assertEqual(run.call_count, 1)
            self.assertEqual(run.call_args.args[0], ["adb", "-s", args.serial, "exec-out", "content", "read",
                                                    "--uri", f"content://{chosen or 'dev.vklab.lab'}.adb/invitation"])
        run.reset_mock()
        for bad in (None, "", "dev.vklab.lab.other", "dev.vklab.lab/extra", "dev.vklab.lab.koog.protest.bad", "com.example"):
            args.adb_package = bad
            with self.assertRaises(ValueError):
                agent.adb_invitation(args)
        run.assert_not_called()
        args.adb_package = "dev.vklab.lab.koog"
        run.return_value = SimpleNamespace(stdout=b"", returncode=1)
        with self.assertRaisesRegex(ValueError, "koog"):
            agent.adb_invitation(args)
        self.assertEqual(run.call_count, 1)
        # A mismatched command must not fall back to a pasted or environment invitation.
        with patch.dict(os.environ, STUDIO_LINK=json.dumps(link)), self.assertRaisesRegex(ValueError, "adb-pair"):
            with agent.connect(SimpleNamespace(adb_package=args.adb_package, op="mcp", pair=False)):
                self.fail()
        self.assertEqual(run.call_count, 1)

    def test_desktop_archive(self):
        from zipfile import ZipFile
        with tempfile.TemporaryDirectory() as work:
            archive = Path(work) / "VicoFun-MCP.pyz"
            package_mcp.build(archive)
            with self.assertRaises(FileExistsError):
                package_mcp.build(archive)
            with ZipFile(archive) as data:
                self.assertEqual(data.namelist(), ["__main__.py", "studioctl.py"])
                self.assertEqual(data.read("__main__.py"), (TOOLS/"studio_agent.py").read_bytes())
                self.assertEqual(data.read("studioctl.py"), (TOOLS/"studioctl.py").read_bytes())
            help_text = subprocess.check_output([sys.executable, "-B", str(archive), "--help"], cwd=work)
            self.assertIn(b"--adb-package", help_text)
            self.assertIn(b"dev.vklab.lab.koog", help_text)
            self.assertIn(b"dev.vklab.lab.koog.protest", help_text)

    def test_wifi_mcp_entrypoint(self):
        # Exercise the real argument parser and stdio framing with a test-only invitation.
        link = {"mode": "wifi-tls", "host": "10.0.0.8", "port": 23456, "expires": int(time.time()+120),
                "key": "J"*43, "sha256": "K"*43, "guide": "example"}
        lines = [{"method": "initialize", "id": 0, "params": HELLO}, {"method": "notifications/initialized"},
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
        self.assertEqual(replies[0]["serverInfo"]["title"], "VicoFun")
        for expected in ("VicoFun", "Android", "Vulkan", "OpenXR", "PICO Spatial", "空白 C++", "SDK 头文件",
                         "studio_input.hpp", "studio_window.hpp", "window_info()", "poll_motion()", "viewport",
                         "TinyGLTF", "<tiny_gltf_v3.h>", "glTF/GLB", "studio_files.hpp", "studio_permissions.hpp", "apk-manifest.json", "open_fd", "MediaMuxer", "手动授权", "文件输入输出", "pick_file", "save_file", "AI 运行 input 为空"):
            self.assertIn(expected, intro)
        self.assertIn("C++17", intro)
        self.assertIn("request", intro)
        self.assertNotIn("main.cpp", intro)
        self.assertNotIn("轮询 state", intro)
        self.assertIn("可按需组合", intro)
        self.assertIn("本人允许执行后全局管理工程与标签", intro)
        self.assertIn("重查 state", intro)
        self.assertLess(len(intro), 440)
        tools = {item["name"]: item for item in replies[1]["tools"]}
        self.assertIn("inspect", tools)
        for op in ("projects", "tag", "open"):
            self.assertIn(op, tools["operate"]["description"])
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
            {"id": 0, "method": "initialize", "params": HELLO},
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
            extra = {"area.c", "detail.hxx", "data.inc", "code.inl", "templates.tpp"}
            for path in extra:
                (root / path).write_bytes(b"/* test */")
            self.assertEqual(set(agent.load_project(root)["files"]), set(CONSOLE["files"]) | extra)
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

    def test_workspace_commands_preserve_targets_and_denials(self):
        # A global management scope never authorizes a local grant or a retry on another project.
        stale = {"status": "error", "message": "工程已切换"}
        transport = Mock(return_value=stale)
        for command in ({"action":"projects", "text":"review"},
                        {"action":"tag", "target":"list", "name":"B"},
                        {"action":"open", "name":"B"}):
            transport.reset_mock()
            self.assertEqual(agent.dispatch(transport, "operate", {"command":command}), stale)
            transport.assert_called_once()
            self.assertEqual(json.loads(transport.call_args.args[1]["command"]), command)
        with self.assertRaises(ValueError):
            agent.dispatch(transport, "operate", {"command": {"action":"projects"}, "library": True})
        transport.assert_called_once()

    def test_stdio_cancellation_uses_own_phone_id(self):
        started, released = threading.Event(), threading.Event()
        forwarded, cancelled = [], []
        class Native:
            tools = {name:agent.tool(name) for name in ("inspect", "operate")}
            def rpc(self, method, params, *, ident=None, notify=False):
                if method == "notifications/cancelled" and notify:
                    cancelled.append(params["requestId"])
                    released.set()
                    return
                forwarded.append(ident)
                started.set()
                released.wait(5)
                return {"content":[{"type":"text","text":"late"}]}

        def messages():
            yield {"id":1, "method":"initialize", "params":HELLO}
            yield {"method":"notifications/initialized"}
            yield {"id":"2", "method":"tools/call", "params":{"name":"operate","arguments":{"command":{"action":"state"}}}}
            self.assertTrue(started.wait(3))
            yield {"method":"notifications/cancelled", "params":{"requestId":2}}
            self.assertFalse(released.is_set())
            yield {"method":"notifications/cancelled", "params":{"requestId":"2"}}
            yield {"id":3, "method":"ping"}

        lines = iter(agent.encode({"jsonrpc":"2.0", **m})+b"\n" for m in messages())
        stdin = SimpleNamespace(readline=lambda _: next(lines, b""))
        stdout = io.BytesIO()
        agent.serve_mcp(Mock(), stdin, stdout, native=Native())
        self.assertEqual(forwarded, cancelled)
        self.assertEqual(len(cancelled), 1)
        self.assertNotEqual(cancelled[0], "2")
        self.assertEqual([m["id"] for m in map(json.loads, stdout.getvalue().splitlines())], [1,3])

    def test_mcp_tools(self):
        requests = [
            {"id": 0, "method": "initialize", "params": {**HELLO, "protocolVersion": "2025-06-18"}},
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
    public boolean post(Runnable job) { ui.execute(job); return true; }
    public boolean postAtTime(Runnable job, Object token, long at) { ui.execute(job); return true; }
    public void removeCallbacksAndMessages(Object token) {}
}""",
    "AssetManager": """package android.content.res;
public class AssetManager {
    public static final int ACCESS_RANDOM = 1;
    public java.io.InputStream open(String name, int mode) throws java.io.IOException { return open(name); }
    public java.io.InputStream open(String name) throws java.io.IOException {
        String root = name.startsWith("toolchain/") ? "lessons" : "device";
        return new java.io.FileInputStream(new java.io.File(root, name));
    }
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
    public static final com.google.gson.stream.JsonToken NUMBER = com.google.gson.stream.JsonToken.NUMBER;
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
        var held = new java.util.HashMap<String,LocalBridge.Reply>();
        var cancelled = new java.util.ArrayList<String>();
        try(LocalBridge service = new LocalBridge(new android.os.Handler(), (op, body, reply) -> {
            if (!Thread.currentThread().getName().equals("fake-ui")) throw new IllegalStateException();
            if (nativeMode.get()&&op.equals("catalog")) reply.json(StudioActionSchema.catalog(true));
            else if (op.equals("lifecycle")) reply.json(Protocol.obj("state","awaiting_consent","connected",true,
                "canExecute",false,"canRead",false,"projectChanged",false,"next","confirm_read","ignored","do not relay"));
            else if (nativeMode.get() && op.equals("operate") && body.has("command")) {
                var command = Protocol.decode(body.optString("command"));
                String tag = command.optString("tag");
                switch (command.optString("action")) {
                    case "hold" -> {
                        held.put(tag,reply);
                        reply.onCancel(()->{held.remove(tag,reply);cancelled.add(tag);});
                    }
                    case "gates" -> reply.json(Protocol.obj("waiting",new org.json.JSONArray(held.keySet()),
                        "cancelled",new org.json.JSONArray(cancelled)));
                    case "release" -> {
                        held.remove(tag).json(Protocol.obj("tag",tag));
                        reply.json(Protocol.obj("status","ok"));
                    }
                    default -> reply.json(Protocol.obj("status","ok","op",op,"body",body));
                }
            }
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


def action_matrix(contract, functions):
    """Render the two schema projections and the real Android property adapter."""
    # The synthetic contract includes historical private-display frame actions for
    # compatibility tests. No Android build can open that transport in Control Lab 18.
    inside = {k: v for k, v in contract["internalTools"].items() if not k.startswith("device_")}
    outside = contract["externalTools"]
    lines = [
        "# VicoFun 动作目录",
        "",
        "由 `tools/test_agent.py` 从内置原生工具、外部 MCP 的统一描述和 Android 静态索引生成。"
        "业务流程、手动分享导入、本人确认与测试范围见 [四入口验收](AI-COVERAGE.md)。",
        "",
        f"内置常规任务 {len(inside)} 项，外部 {len(outside)} 项。"
        "另有 11 个按视觉任务提供的浏览器动作，见[内置网页](DEVICE-CONTROL.md)。已停用的无线 ADB 不计入。"
        f"平台 {len(set(item['function'] for item in functions.values()))} 个函数映射到 {len(functions)} 种动作。"
        "手动导入仅交换文件或文本，不接受在线动作。",
        "",
        "参数名带 `?` 表示可选，省略通用的可选 `message`。"
        "“无参数”表示不需要额外字段，“—”表示该入口未声明此语义操作。"
        "若外部与内置同名但枚举不同，外部以 `inspect(schema)` 为准。"
        "常用工具直调，分类入口用 `op` 指定下表的动作名。内置 `tools(name)` 和外部 `inspect(actions)` 可查入口。外部兼容 `operate` 和旧名，`runtime(op=\"stop\")` 只停运行或构建，独立的 `stop` 可中断任务。"
        "App Functions 的 `ui` 按该行的动作名填写 `action`。"
        "实际可用性仍须检查授权、工作区、设备、请求状态和参数。",
        "",
        "| 动作 | 用途 | 内置参数 | 外部参数 | App Functions | 调度 |",
        "|---|---|---|---|---|---|",
    ]

    def fields(tool, restricted=None):
        if tool is None:
            return "—"
        spec = tool["inputSchema"]
        required = set(spec["required"])
        allowed = set(spec["properties"]) if restricted is None else set(restricted) - {"action"}
        assert allowed <= set(spec["properties"]) and required <= allowed
        if "message" not in required:
            allowed.discard("message")
        names = [("" if k in required else "?") + k for k in sorted(allowed, key=lambda k: (k not in required, k))]
        return "`" + " ".join(names) + "`" if names else "无参数"

    for op in sorted(inside.keys() | outside.keys()):
        tool = inside.get(op, outside.get(op))
        parallel = tool["_meta"]["dev.vklab.lab/maxParallel"]
        effect = "独占" if not tool["annotations"]["readOnlyHint"] else "只读串行"
        if parallel > 1:
            assert effect == "只读串行"
            effect = f"只读并发 ×{parallel}"
        platform = "—"
        if op in functions:
            binding = functions[op]
            platform = "`" + binding["function"] + "` " + fields(outside[op], binding["fields"])
        row = ["`" + op + "`", tool["title"], fields(inside.get(op)), fields(outside.get(op)), platform, effect]
        lines.append("| " + " | ".join(row) + " |")
    return "\n".join(lines) + "\n"


@unittest.skipUnless(os.environ.get("STUDIO_TEST_JARS"), "Set STUDIO_TEST_JARS for JVM socket tests")
class JVMTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        output = tempfile.TemporaryDirectory()
        cls.addClassCleanup(output.cleanup)
        # LocalBridge uses the real project filename rules. Assemble the app before the JVM tests.
        classes = APP_BUILD / "intermediates/javac/debug/compileDebugJavaWithJavac/classes"
        deps = os.environ["STUDIO_TEST_JARS"]
        if classes.is_dir():
            deps += os.pathsep + str(classes)
        src = TOOLS.parent / "app/src/main/java/dev/vklab/lab"
        cls.java = Path(os.environ["JAVA_HOME"]) / "bin"
        for name, code in JVM_SOURCES.items():
            (Path(output.name) / (name+".java")).write_text(code, encoding="utf-8")
        subprocess.run([str(cls.java/"javac"), "-encoding", "UTF-8", "-classpath", deps, "-d", output.name,
                        *(str(f) for f in Path(output.name).glob("*.java")),
                        str(src/"LocalBridge.java"), str(src/"McpServer.java"), str(src/"Protocol.java"), str(src/"ToolSummary.java"), str(src/"McpTraffic.java"),
                        str(src/"StudioActionSchema.java"), str(src/"ToolMenu.java"), str(src/"SdkReads.java"), str(src/"ApiReply.java"),
                        str(TOOLS/"StudioContractChecks.java"), str(TOOLS/"TaskActionChecks.java"), str(src/"TaskActions.java"),
                        str(src/"AgentDriver.java"), str(src/"Approval.java"),
                        str(src/"ActionPolicy.java"), str(src/"TaskRequest.java"), str(src/"CliMcpBindings.java"),
                        str(TOOLS/"SdkReadChecks.java")], check=True)
        cls.cp = output.name + os.pathsep + deps

    def setUp(self):
        # HotSpot PID collisions across process namespaces can emit a performance-data
        # warning before the port line. This fixture's stdout is a strict two-field protocol.
        self.proc = subprocess.Popen([str(self.java/"java"), "-XX:-UsePerfData", "-cp", self.cp, "dev.vklab.lab.Fixture"],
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

    @unittest.skipUnless(os.environ.get("ANDROID_HOME"), "Requires the Android 36 SDK and a debug build")
    def test_shared_limits_and_edits(self):
        root = TOOLS.parent
        sdk = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
        jar = APP_BUILD / "intermediates/compile_and_runtime_not_namespaced_r_class_jar/debug/processDebugResources/R.jar"
        checks = root / "app/src/androidTest/java/dev/vklab/lab/SharedChecks.java"
        with tempfile.TemporaryDirectory() as output:
            cp = os.pathsep.join((output, self.cp, str(jar), str(sdk)))
            subprocess.run([str(self.java/"javac"), "-encoding", "UTF-8", "-classpath", cp,
                            "-d", output, str(checks)], check=True, timeout=40)
            subprocess.run([str(self.java/"java"), "-cp", cp, "dev.vklab.lab.SharedChecks"], check=True, timeout=30)

    @unittest.skipUnless(os.environ.get("ANDROID_HOME"), "Requires the Android 36 SDK and a debug build")
    def test_platform_projection(self):
        import xml.etree.ElementTree as ET
        root = TOOLS.parent
        xml = root / "app/src/main/assets/app_functions.xml"
        ids = [item.text for item in ET.parse(xml).findall("./appfunction/function_id")]
        self.assertEqual(len(ids), len(set(ids)))
        sdk = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
        jar = APP_BUILD / "intermediates/compile_and_runtime_not_namespaced_r_class_jar/debug/processDebugResources/R.jar"
        with tempfile.TemporaryDirectory() as output:
            cp = os.pathsep.join((output, self.cp, str(jar), str(sdk)))
            subprocess.run([str(self.java/"javac"), "-encoding", "UTF-8", "-classpath", cp, "-d", output,
                            str(TOOLS/"FunctionContractChecks.java")], check=True, timeout=40)
            def probe(name, *args):
                result = subprocess.run([str(self.java/"java"), "-Dfile.encoding=UTF-8", "-cp", cp, "dev.vklab.lab."+name, *args],
                                        capture_output=True, text=True, encoding="utf-8", timeout=30)
                self.assertEqual(result.returncode, 0, result.stderr)
                return json.loads(result.stdout)
            functions = probe("FunctionContractChecks", *ids)
            self.assertEqual(len(ids), 40)
            self.assertEqual(len(functions), 44)
            self.assertEqual(functions["terminal_ls"]["function"], "terminalLs")
            self.assertNotIn("terminal_command", functions)
            self.assertEqual(functions["git_status"], {"function":"gitStatus","fields":["offset"]})
            self.assertEqual(functions["open_git"], {"function":"openGit","fields":[]})
            self.assertEqual({item["function"] for item in functions.values()}, {name.split("#")[1] for name in ids})
            contract = probe("StudioContractChecks")
            self.assertLessEqual(set(functions), set(contract["external"]))
            for name, tool in contract["externalTools"].items():
                if name.startswith("git_"):
                    self.assertEqual(set(tool["inputSchema"]["properties"]) - {"message"}, set(functions[name]["fields"]))
            doc = root / "docs/AI-ACTIONS.md"
            rendered = action_matrix(contract, functions)
            if os.environ.get("STUDIO_WRITE_AI_MATRIX") == "1":
                doc.write_text(rendered, encoding="utf-8")
            self.assertEqual(doc.read_text(encoding="utf-8"), rendered)

    def test_action_policy(self):
        sdk = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
        with tempfile.TemporaryDirectory() as out:
            cp = os.pathsep.join((out, self.cp, str(sdk)))
            subprocess.run([str(self.java/"javac"), "-encoding", "UTF-8", "-classpath", cp, "-d", out,
                            str(TOOLS/"ActionPolicyChecks.java")], check=True, timeout=40)
            subprocess.run([str(self.java/"java"), "-Dfile.encoding=UTF-8", "-cp", cp,
                            "dev.vklab.lab.ActionPolicyChecks"], check=True, timeout=45)

    def test_action_contract(self):
        result = subprocess.run([str(self.java/"java"), "-Dfile.encoding=UTF-8", "-cp", self.cp, "dev.vklab.lab.StudioContractChecks"],
                                text=True, encoding="utf-8", capture_output=True, timeout=20)
        self.assertEqual(result.returncode, 0, result.stderr)
        contract = json.loads(result.stdout)
        self.assertEqual(set(contract["external"]) - set(contract["internal"]), {"vr"})
        self.assertNotIn("ask_user", contract["external"])
        self.assertNotIn("capture", contract["external"]["edit"]["properties"])
        self.assertEqual(set(contract["external"]["run"]["properties"]), {"action", "rebuild", "message"})
        self.assertIn("capture", contract["internal"]["run"]["properties"])
        for scope in ("external", "internal"):
            for name, schema in contract[scope].items():
                atomic = contract[scope+"Tools"][name]["inputSchema"]
                self.assertEqual({k:v for k,v in schema["properties"].items() if k != "action"}, atomic["properties"])
                self.assertEqual(schema["required"][1:], atomic["required"])
                if importlib.util.find_spec("jsonschema"):
                    from jsonschema import Draft202012Validator
                    for item in (schema, atomic):
                        Draft202012Validator.check_schema(item)
                        validator = Draft202012Validator(item)
                        sample = {}
                        for key in item["required"]:
                            field = item["properties"][key]
                            default = max(0, field.get("minimum", 0)) if field["type"] == "integer" else "x"
                            sample[key] = field.get("enum", ["01234567" if key == "deviceFrame" else default])[0]
                        validator.validate(sample)
                        for key, field in item["properties"].items():
                            if "maxLength" in field:
                                full = ("a" if field.get("pattern") else "🚀") * field["maxLength"]
                                validator.validate({**sample, key: full})
                                self.assertFalse(validator.is_valid({**sample, key: full + "x"}))
                            if field.get("minLength") == 1:
                                self.assertFalse(validator.is_valid({**sample, key: ""}))
                        self.assertFalse(validator.is_valid({**sample, "approval": "auto"}))
                        for key in item["required"]:
                            self.assertFalse(validator.is_valid({k:v for k,v in sample.items() if k != key}))
        if importlib.util.find_spec("jsonschema"):
            for scope in ("internal", "external"):
                validator = Draft202012Validator(contract[scope+"Tools"]["tag"]["inputSchema"])
                validator.validate({"target":"list"})
                validator.validate({"target":"add", "sample":"triangle", "text":"Review"})
                for invalid in ({"target":"list", "name":"x", "sample":"y"}, {"target":"add"},
                                {"target":"remove", "text":""}, {"target":"rename", "text":"x"}):
                    self.assertFalse(validator.is_valid(invalid))
                for restricted in ({"target":"rename", "text":"x", "to":"y"}, {"target":"delete", "text":"x"}):
                    self.assertEqual(validator.is_valid(restricted), scope == "internal")
                handoff = Draft202012Validator(contract[scope+"Tools"]["handoff"]["inputSchema"])
                self.assertFalse(handoff.is_valid({"target":"details"}))
                handoff.validate({"target":"details","path":"main.cpp"})
            audio = Draft202012Validator(contract["internalTools"]["audio"]["inputSchema"])
            audio.validate({"target":"seek","value":0})
            for args in ({"target":"seek"}, {"target":"seek","value":-1}):
                self.assertFalse(audio.is_valid(args))
            for action, args in (("sdk_read", {"path":"x", "line":1, "offset":0}),
                                 ("window", {"target":"display", "old":"normal", "text":"sensor"}),
                                 ("sdk_read", {"path":"x", "limit":8001}), ("run", {"rebuild":2}),
                                 ("ui_scroll", {"target":"s", "value":0}), ("tap", {"x":1, "y":2, "x2":3})):
                self.assertFalse(Draft202012Validator(contract["externalTools"][action]["inputSchema"]).is_valid(args))

    @unittest.skipUnless(os.environ.get("STUDIO_TEST_CODEX") == "1", "Opt in to installed Codex app-server")
    def test_codex_mcp(self):
        if __package__:
            from . import codex_mcp_check
        else:
            import codex_mcp_check
        size, actions, byte_count = codex_mcp_check.check(str(self.java/"java"), self.cp, APP_BUILD / "generated")
        self.assertGreaterEqual(actions,48)
        self.assertEqual(size, 20)
        print(f"Codex MCP: {size} tools, {actions} actions, {byte_count} UTF-8 bytes")
        self.assertGreater(byte_count, 0)

    @unittest.skipUnless(os.environ.get("STUDIO_CONTROL_LAB") == "1", "Requires -PcontrolLab assembleDebug and assembleDebugAndroidTest")
    def test_control_lab(self):
        root = TOOLS.parent
        sdk = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
        with tempfile.TemporaryDirectory() as out:
            # Retired transport fixtures only exist in the instrumentation APK.
            fixtures = APP_BUILD / "intermediates/javac/debugAndroidTest/compileDebugAndroidTestJavaWithJavac/classes"
            cp = os.pathsep.join((out, self.cp, str(fixtures), str(sdk)))
            subprocess.run([str(self.java/"javac"), "-encoding", "UTF-8", "-classpath", cp,
                            "-d", out, str(TOOLS/"ControlLabChecks.java")], check=True, timeout=40)
            subprocess.run([str(self.java/"java"), "-cp", cp, "dev.vklab.lab.ControlLabChecks"], check=True, timeout=30)

    def test_task_actions(self):
        subprocess.run([str(self.java/"java"), "-cp", self.cp, "dev.vklab.lab.TaskActionChecks"],
                       cwd=APP_BUILD / "generated", check=True, timeout=30)

    @unittest.skipUnless(os.environ.get("STUDIO_TEST_ADK") == "1", "Opt in to ADK checks")
    def test_task_adk(self):
        cp = (TOOLS.parent / "studio-agent/build/client-classpath.txt").read_text()
        with tempfile.TemporaryDirectory() as td:
            runtime = os.pathsep.join((td, cp, self.cp))
            subprocess.run([str(self.java/"javac"), "-encoding", "UTF-8", "-cp", runtime,
                            "-d", td, str(TOOLS/"AdkChecks.java")], check=True, timeout=30)
            subprocess.run([str(self.java/"java"), "-Xmx192m", "-cp", runtime, "dev.vklab.lab.AdkChecks"],
                           check=True, timeout=100)

    def test_sdk_reads(self):
        subprocess.run([str(self.java/"java"), "-cp", self.cp, "dev.vklab.lab.SdkReadChecks"],
                       cwd=APP_BUILD / "generated", check=True, timeout=30)

    @unittest.skipUnless(os.environ.get("STUDIO_TEST_ADK") == "1", "Opt in to ADK checks")
    def test_provider_adk(self):
        self._provider_contract("ADK")

    def _provider_contract(self, engine):
        cp = (TOOLS.parent / "studio-agent/build/client-classpath.txt").read_text()
        android = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
        with tempfile.TemporaryDirectory() as td:
            fixture = Path(td) / "ChatGptAuth.java"
            fixture.write_text("package dev.vklab.lab; final class ChatGptAuth {static void protectProcess() {}}")
            runtime = os.pathsep.join((td, cp, self.cp, str(android)))
            test = TOOLS.parent / "app/src/androidTest/java/dev/vklab/lab/ProviderContract.java"
            subprocess.run([str(self.java/"javac"), "-encoding", "UTF-8", "-cp", runtime, "-d", td,
                            str(fixture), str(test), str(TOOLS/"ProviderContinuationChecks.java")],
                           check=True, timeout=30)
            for suite in ("ProviderContract", "ProviderContinuationChecks"):
                subprocess.run([str(self.java/"java"), "-cp", runtime, "dev.vklab.lab." + suite, engine],
                               check=True, timeout=75)

    @unittest.skipUnless(os.environ.get("STUDIO_TEST_ADK") == "1", "Opt in to ADK checks")
    def test_chatgpt_adk(self):
        self._chatgpt("ADK")

    def _chatgpt(self, engine):
        # Compile a synthetic account only on this subprocess's classpath.
        if __package__:
            from .test_chatgpt_responses import HARNESS
        else:
            from test_chatgpt_responses import HARNESS
        cp = (TOOLS.parent / "studio-agent/build/client-classpath.txt").read_text()
        android = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
        with tempfile.TemporaryDirectory() as td:
            fixture = Path(td) / "ResponsesTest.java"
            fixture.write_text(HARNESS, encoding="utf-8")
            runtime = os.pathsep.join((td, cp, self.cp, str(android)))
            subprocess.run([str(self.java/"javac"), "-encoding", "UTF-8", "-cp", runtime, "-d", td,
                            str(fixture), str(TOOLS/"ChatGptDriverChecks.java")], check=True, timeout=30)
            run = subprocess.run([str(self.java/"java"), "-Dfile.encoding=UTF-8", "-cp", runtime,
                                  "dev.vklab.lab.ChatGptDriverChecks", engine],
                                 encoding="utf-8", stdout=subprocess.PIPE, timeout=60)
            self.assertEqual(run.returncode, 0)
            self.assertIn("PASS ChatGPT", run.stdout)

    @unittest.skipUnless(os.environ.get("STUDIO_TEST_ADK") == "1", "Opt in to ADK checks")
    def test_driver_adk(self):
        output = self._driver_probe("ADK")
        self.assertRegex(output, r"PASS direct tools · [1-9]\d* actions · ADK")
        self.assertIn("ordered edit/read", output)
        self.assertIn("SSE + disconnect + cancellation", output)

    def _driver_probe(self, engine):
        cp = (TOOLS.parent / "studio-agent/build/client-classpath.txt").read_text()
        # Include the real Project edit function, with Android classes only for linkage.
        android = Path(os.environ["ANDROID_HOME"]) / "platforms/android-36/android.jar"
        runtime = os.pathsep.join((cp, self.cp, str(android)))
        run = subprocess.run([str(self.java/"java"), "-Dfile.encoding=UTF-8", "-cp", runtime,
                              "dev.vklab.lab.TaskActionChecks", engine],
                             cwd=APP_BUILD / "generated", encoding="utf-8",
                             capture_output=True, timeout=100)
        self.assertEqual(run.returncode, 0, "Embedded client failure")
        self.assertIn("PASS provider port · amendment · screenshot · " + engine, run.stdout)
        return run.stdout

    @unittest.skipUnless(os.environ.get("STUDIO_TEST_ADK") == "1", "Opt in to Kotlin client checks")
    def test_kotlin_mcp(self):
        cp = (TOOLS.parent / "studio-agent/build/client-classpath.txt").read_text()
        with subprocess.Popen([str(self.java/"java"), "-cp", self.cp, "dev.vklab.lab.StudioContractChecks", "serve"],
                              cwd=APP_BUILD / "generated", text=True, stdin=subprocess.PIPE,
                              stdout=subprocess.PIPE) as fixture:
            try:
                url = fixture.stdout.readline()
                self.assertTrue(url.startswith("http://127.0.0.1:"))
                reply = subprocess.run([str(self.java/"java"), "-Dfile.encoding=UTF-8", "-cp", cp, "dev.vklab.lab.agent.McpProbe"],
                                       input=url, encoding="utf-8", capture_output=True, timeout=100)
                self.assertEqual(reply.returncode, 0, "Kotlin MCP probe failed")
                count = re.search(r"(\d+) tools · (\d+) actions · OpenXR", reply.stdout)
                self.assertIsNotNone(count)
                self.assertGreaterEqual(int(count[2]),48)
                self.assertEqual(int(count[1]),20)
                self.assertIn("ADK · GPT API 2 simulated model turns · 2 tool calls", reply.stdout)
                self.assertIn("DeepSeek 3 simulated model turns · 3 tool calls", reply.stdout)
                self.assertIn("SSE + disconnect + cancellation", reply.stdout)
            finally:
                fixture.stdin.close()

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
            params = StdioServerParameters(command=sys.executable, args=["-B", str(archive), "mcp"],
                                           env={"STUDIO_LINK":json.dumps(invite)})
            async with stdio_client(params) as (rx,tx), ClientSession(rx,tx) as client:
                hello = await client.initialize()
                self.assertIn("本人允许执行后全局管理工程与标签", hello.instructions)
                tools = {t.name: t for t in (await client.list_tools()).tools}
                self.assertIn("inspect", tools)
                self.assertNotIn("oneOf", tools["operate"].inputSchema["properties"]["command"])
                self.assertTrue({"run","edit","read","sdk_read","sdk_search","runtime","stop"} <= tools.keys())
                self.assertFalse({"ask_user","recall","undo","overwrite","delete_saved","web_fetch","web_search","library_import"} & tools.keys())
                self.assertFalse(tools["read"].annotations.readOnlyHint)
                self.assertFalse(tools["edit"].annotations.readOnlyHint)
                self.assertEqual(tools["edit"].inputSchema["required"],["path","old","text"])
                self.assertFalse(tools["git"].annotations.readOnlyHint)
                self.assertFalse(tools["terminal"].annotations.readOnlyHint)
                self.assertEqual(len(tools),20)
                routes = {op:name for name,t in tools.items()
                          for op in t.inputSchema["properties"].get("op",{}).get("enum",[])}
                self.assertEqual(routes["open_git"],"git")
                self.assertEqual(routes["terminal_pipe"],"terminal")
                for operation in ("projects", "tag", "open"):
                    self.assertEqual(routes[operation], "workspace")
                self.assertNotIn("sh", tools)
                for name,args in (("state",{}),("git_status",{}),("open_git",{}),("read",{"path":"main.cpp"}),("stop_run",{}),
                                  ("projects",{"text":"review"}),("tag",{"target":"list","name":"B"}),("open",{"name":"B"}),
                                  ("terminal_pwd",{}),("terminal_cd",{"path":"src"}),("terminal_ls",{}),
                                  ("terminal_command",{"text":"git status"}),("terminal_tree",{}),
                                  ("terminal_grep",{"text":"main"}),("terminal_diff",{"path":"a.cpp","to":"b.cpp"}),
                                  ("terminal_pipe",{"text":"cat main.cpp | grep return | head -n 3"}),
                                  ("git_changes",{"target":"staged"})):
                    if name in routes:
                        grouped = await client.call_tool(routes[name],{"op":name,**args})
                        self.assertFalse(grouped.isError)
                        self.assertEqual(json.loads(grouped.structuredContent["body"]["command"]),{"action":name,**args})
                    received = await client.call_tool(name,args)
                    self.assertFalse(received.isError)
                    self.assertEqual(json.loads(received.structuredContent["body"]["command"]),
                                     {"action":"stop" if name=="stop_run" else name,**args})
                self.assertTrue(tools["pairing"].annotations.readOnlyHint)
                self.assertFalse(tools["inspect"].annotations.readOnlyHint)
                for name in ("sdk_read","sdk_search"):
                    self.assertTrue(tools[name].annotations.readOnlyHint)
                    self.assertNotIn("action", tools[name].inputSchema["properties"])
                sdk = await client.call_tool("sdk_read", {"path":"studio_input.hpp"})
                self.assertEqual(json.loads(sdk.structuredContent["body"]["command"]),
                                 {"action":"sdk_read","path":"studio_input.hpp"})
                actions = await client.call_tool("inspect", {"topic": "actions"})
                catalog = json.loads(actions.content[0].text)["actions"]
                self.assertIn("state",catalog)
                self.assertEqual(set(catalog),set(routes) | (set(tools) - {"pairing","inspect","operate","screenshot","stop",
                                                                          "workspace","editor","runtime","git","terminal"}))
                self.assertEqual(json.loads(actions.content[0].text)["tools"]["terminal_ls"],"terminal")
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
                self.assertEqual(proof.structuredContent, json.loads(proof.content[1].text))
                self.assertEqual(proof.structuredContent, {"state":"awaiting_consent","connected":True,
                    "canExecute":False,"canRead":False,"projectChanged":False,"next":"confirm_read"})
                self.assertNotIn("do not relay", str(proof))
                self.assertNotIn(self.token, str(proof))
                # A current standards client uses only discovered tools. Desktop 1.0's
                # flat aliases are exercised separately in the compatibility session.
                for name in ("status","project","diagnostics","screenshot","request","operate"):
                    body = {"command":{"action":"state"}} if name=="operate" else {}
                    result = await client.call_tool(name, body) if name in tools else await client.call_tool(
                        "inspect", {"topic": name})
                    self.assertFalse(result.isError)
                    self.assertNotIn(self.token,str(result))
                    if name=="operate":
                        self.assertEqual(json.loads(json.loads(result.content[0].text)["body"]["command"]),body["command"])
        with tempfile.TemporaryDirectory() as work:
            archive = Path(work) / "VulkanStudio-MCP.pyz"
            package_mcp.build(archive)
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
            self.assertEqual(len(client.tools), 8)
            self.assertIn("oneOf", client.tools["operate"]["inputSchema"]["properties"]["command"])
            self.assertIn("sdk_read", client("catalog", {}))
            self.assertNotIn("ask_user", client("catalog", {}))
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

    def native_http(self):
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
        return headers, post, init

    def test_streamable_http_media_types(self):
        headers, post, init = self.native_http()
        for value in ("application/jsonp, text/event-stream", "application/json, text/event-stream-extra",
                      "application/json; q=0, text/event-stream", "application/json, text/event-stream;Q=0.000",
                      "application/json; q=1.1, text/event-stream", "text/event-stream, application/json; q=0.1234"):
            post(init, 406, Accept=value)
        for value in ("application/jsonp", "application/json; charset=utf-16", "application/json; q=1"):
            post(init, 415, **{"Content-Type": value})
        # A refused media type must not consume the invitation. Both individual Accept fields count.
        session, _ = post(init, 200, Accept='APPLICATION/JSON; charset="UTF-8"; q=0.001',
                          accept="TEXT/EVENT-STREAM; q=1.000", **{"Content-Type": 'application/json; charset="UTF-8"'})
        self.assertTrue(session)
        headers["Mcp-Session-Id"] = session
        for value in ("text/event-stream2", "text/event-stream; q=0"):
            post(b"", 406, method="GET", Accept=value)
        post({"jsonrpc": "2.0", "method": "ping", "id": 1}, 200)
        post(b"", 200, method="DELETE")

    def test_native_mcp_boundary(self):
        headers, post, init = self.native_http()
        post(init, 401, Authorization="Bearer invalid")
        post(init, 400, **{"authorization": "Bearer " + self.token})
        post(init, 406, Accept="text/plain", accept="text/event-stream")
        post(init, 403, Origin="https://example.org")
        post(init, 403, Host="example.org")
        post(init, 406, Accept="text/plain")
        post(b"", 404, method="GET", path="/v1/project")
        self.assertEqual(post(b'{"id":1,"id":2}', 400)[1]["error"]["code"], -32700)
        self.assertEqual(post([init], 400)[1]["error"]["code"], -32600)
        for bad, expected in (({"method": 0}, -32600), ({"result": {}}, -32600),
                              ({"params": []}, -32602), ({"params": None}, -32602)):
            for ident in ("002", 2):
                error = post({**init, "id": ident, **bad}, 400)[1]
                self.assertEqual((error["id"], error["error"]["code"]), (ident, expected))
        post(b'{"key":' + b'['*200 + b']'*200 + b'}', 400)
        for invalid in ({"clientInfo": {}}, {"clientInfo": {"name": 7, "version": "1"}},
                        {"capabilities": []}, {"protocolVersion": 1}):
            bad = {**init, "params": {**init["params"], **invalid}}
            self.assertEqual(post(bad, 400)[1]["error"]["code"], -32602)
        self.assertEqual(post({**init, "id": 1.5}, 400)[1]["error"]["code"], -32600)
        sid, hello = post(init, 200, **{"accept": "text/event-stream"})
        self.assertTrue(sid)
        self.assertEqual(hello["result"]["protocolVersion"], "2025-11-25")
        intro = hello["result"]["instructions"]
        self.assertEqual(intro.count(agent.ENVIRONMENT), 1)
        self.assertLess(len(intro), 440)
        self.assertLessEqual(len(intro) - len(agent.ENVIRONMENT), 120)
        for word in ("actions", "schema", "request", "operate"):
            self.assertTrue(word in intro)
        for word in ("轮询 state", "first client only", "main.cpp", "projectName", "vkstudio"):
            self.assertFalse(word in intro)
        post(init, 409)
        message = {"jsonrpc": "2.0", "method": "tools/list", "id": 3}
        post(message, 400)
        post(message, 404, **{"Mcp-Session-Id": "wrong"})
        headers["Mcp-Session-Id"] = sid
        post(message, 400, **{"MCP-Protocol-Version": "wrong"})
        post({"jsonrpc": "2.0", "method": "notifications/initialized", "params": []}, 202)
        self.assertEqual(post(message, 200)[1]["error"]["code"], -32002)
        post({"jsonrpc": "2.0", "method": "notifications/initialized"}, 202)
        message["id"] = 4
        tools = {t["name"]:t for t in post(message, 200)[1]["result"]["tools"]}
        self.assertEqual(set(tools),{"pairing","inspect","operate","screenshot","stop","state","sdk_search","sdk_read",
                                     "read","edit","find","write","build","run","log","git","terminal","editor","workspace","runtime"})
        for bad in ({},{"op":"state"},{"op":"device_view"},{"op":"git_init"},{"op":"terminal_pipe","action":"state"},
                    {"op":"terminal_ls","then":"run"},{"op":3}):
            invalid={"jsonrpc":"2.0","method":"tools/call","id":12,"params":{"name":"terminal","arguments":bad}}
            self.assertTrue(post(invalid,200)[1]["result"]["isError"])
        self.assertFalse({"frame","ask_user","recall","undo","overwrite","delete_saved","web_fetch","web_search","library_import"} & tools.keys())
        self.assertEqual(set(tools["run"]["inputSchema"]["properties"]),{"message","rebuild"})
        self.assertFalse(tools["read"]["annotations"]["readOnlyHint"])
        self.assertFalse(tools["editor"]["annotations"]["readOnlyHint"])
        self.assertEqual(tools["read"]["_meta"]["dev.vklab.lab/maxParallel"],1)
        self.assertFalse(tools["inspect"]["annotations"]["readOnlyHint"])
        self.assertEqual(tools["sdk_read"]["inputSchema"]["required"], ["path"])
        self.assertEqual(tools["sdk_search"]["inputSchema"]["required"], ["text"])
        for name in ("sdk_read","sdk_search","read","edit","run","runtime","editor"):
            self.assertNotIn("action", tools[name]["inputSchema"]["properties"])
            self.assertEqual(tools[name]["annotations"]["readOnlyHint"], name.startswith("sdk_"))
            override = {"jsonrpc":"2.0", "method":"tools/call", "id":name,
                        "params":{"name":name,"arguments":{"action":"write","path":"main.cpp","text":"bad"}}}
            self.assertTrue(post(override, 200)[1]["result"]["isError"])
        self.assertEqual(post({**message, "id": 5, "params": {"cursor": "unknown"}}, 200)[1]["error"]["code"], -32602)
        post(b"", 400, method="DELETE", **{"MCP-Protocol-Version": "wrong"})
        post(b"", 400, method="GET", **{"MCP-Protocol-Version": "wrong"})
        post(b"", 404, method="GET", **{"Mcp-Session-Id": "wrong"})
        post(b"", 406, method="GET", Accept="text/plain")
        call = {**message, "id": 6, "method": "tools/call", "params": {"name": "shell", "arguments": {}}}
        self.assertEqual(post(call, 200)[1]["error"]["code"], -32602)
        for i, arguments in enumerate(({}, {"topic": "schema"}, {"topic": "unknown"},
                                       {"topic": "skill", "name": "x", "offset": 0.5}), 7):
            invalid = {**call, "id": i, "params": {"name": "inspect", "arguments": arguments}}
            refusal = post(invalid, 200)[1]["result"]
            self.assertTrue(refusal["isError"])
            self.assertEqual(refusal["structuredContent"]["status"], "error")
        call["id"] = 11
        call["params"] = {"name": "operate", "arguments": {"command": {"action": "state"}}}
        post(agent.encode(call).replace(b'"action":', b'"action":"write","action":'), 400)
        result = post(call, 200)[1]["result"]
        self.assertFalse(result["isError"])
        self.assertEqual(result["structuredContent"], json.loads(result["content"][0]["text"]))
        post(b"", 200, method="DELETE")
        with self.assertRaises(ConnectionError):
            post(message, 401)

    def test_discovery_agrees_with_catalog_and_legacy(self):
        for legacy in (True,False):
            headers, post, init = self.native_http()
            if legacy:
                init["params"]["clientInfo"] = {"name":"vulkan-studio-desktop","version":"1.0"}
            sid, hello = post(init, 200)
            headers.update({"Mcp-Session-Id": sid, "MCP-Protocol-Version": hello["result"]["protocolVersion"]})
            post({"jsonrpc":"2.0","method":"notifications/initialized"}, 202)
            msg = {"jsonrpc":"2.0","id":2,"method":"tools/list"}
            result = post(msg, 200)[1]["result"]
            tools = {item["name"]:item for item in result["tools"]}
            self.assertEqual(len(tools),len(result["tools"]))
            op = tools["operate"]["inputSchema"]["properties"]["command"]
            if legacy:
                self.assertEqual(set(tools),{"pairing","request","project","diagnostics","operate","screenshot","stop","status"})
                external = {s["properties"]["action"]["enum"][0]:s for s in op["oneOf"]}
                self.assertIn("sdk_search",external)
                self.assertFalse({"ask_user","web_fetch","web_search","library_import"} & external.keys())
                self.assertNotIn("capture",external["run"]["properties"])
            else:
                self.assertEqual(len(tools),20)
                self.assertLess(len(agent.encode(result)),20000)
                routes = {}
                for group in ("git","terminal","editor","workspace","runtime"):
                    item = tools[group]
                    self.assertEqual(item["inputSchema"]["required"],["op"])
                    self.assertFalse(item["annotations"]["readOnlyHint"])
                    for action in item["inputSchema"]["properties"]["op"]["enum"]:
                        self.assertNotIn(action,routes)
                        routes[action]=group
                self.assertEqual(set(routes) | (set(tools) - {"pairing","inspect","operate","screenshot","stop",
                                                             "workspace","editor","runtime","git","terminal"}),set(external))
                self.assertEqual(routes["stop"],"runtime")
                self.assertEqual(routes["git_changes"],"git")
                self.assertEqual(routes["terminal_command"],"terminal")
                self.assertEqual(set(op["properties"]["action"]["enum"]),set(external))
                for name, spec in external.items():
                    tool = tools[routes.get(name,name)]
                    schema = {k:v for k,v in spec.items() if k!="description"}
                    schema["properties"]={k:v for k,v in schema["properties"].items() if k!="action"}
                    schema["required"]=schema["required"][1:]
                    if name in routes:
                        for key,field in schema["properties"].items():
                            self.assertEqual(tool["inputSchema"]["properties"][key]["type"],field["type"])
                        # One live inspection per group keeps the test within the bridge's request budget.
                        if name in ("stat","ui_click","execution_status","terminal_grep","git_commit"):
                            call={"jsonrpc":"2.0","id":name,"method":"tools/call",
                                  "params":{"name":"inspect","arguments":{"topic":"schema","action":name}}}
                            self.assertEqual(post(call,200)[1]["result"]["structuredContent"],spec)
                    else:
                        self.assertEqual(tool["inputSchema"],schema,name)
                    self.assertEqual(tool["_meta"]["dev.vklab.lab/maxParallel"],2 if name in ("sdk_read","sdk_search") else 1)
                    self.assertTrue(tool["description"].strip())
                self.assertFalse(tools["stop"]["annotations"]["readOnlyHint"])
            post(b"", 200, method="DELETE")

    def test_protocol_negotiation(self):
        for requested, selected in (("2025-03-26", "2025-03-26"), ("2025-06-18", "2025-06-18"),
                                    ("2099-01-01", "2025-11-25")):
            headers, post, init = self.native_http()
            init["params"]["protocolVersion"] = requested
            sid, hello = post(init, 200)
            self.assertEqual(hello["result"]["protocolVersion"], selected)
            self.assertEqual(hello["result"]["capabilities"], {"tools": {"listChanged": False}})
            headers.update({"Mcp-Session-Id": sid, "MCP-Protocol-Version": selected})
            self.assertEqual(post({"jsonrpc":"2.0", "method":"ping", "id":1}, 200)[1]["result"], {})
            post({"jsonrpc":"2.0", "method":"notifications/initialized"}, 202)
            query = {"jsonrpc":"2.0", "method":"tools/call", "id":2,
                     "params":{"name":"inspect", "arguments":{"topic":"actions"}}}
            reply = post(query, 200)[1]["result"]
            self.assertEqual("structuredContent" in reply, selected != "2025-03-26")
            self.assertIn("state", json.loads(reply["content"][0]["text"])["actions"])
            info = post({**query, "id": 3, "params": {"name": "pairing"}}, 200)[1]["result"]
            text = info["content"][0]["text"]
            self.assertRegex(text, r"核对码 [0-9]{6}")
            if selected == "2025-03-26":
                self.assertNotIn("structuredContent", info)
            else:
                self.assertEqual(info["structuredContent"], json.loads(text.rsplit("\n", 1)[1]))
                self.assertNotIn("核对码", json.dumps(info["structuredContent"], ensure_ascii=False))
            post(b"", 200, method="DELETE")

    def test_cancel_one_typed_request(self):
        headers, post, init = self.native_http()
        headers["Mcp-Session-Id"] = post(init, 200)[0]
        post({"jsonrpc":"2.0", "method":"notifications/initialized"}, 202)
        def command(request_id, action, tag="", expected=200):
            args = {"command":{"action":action, "tag":tag}}
            msg = {"jsonrpc":"2.0", "method":"tools/call", "id":request_id,
                   "params":{"name":"operate", "arguments":args}}
            return post(msg, expected)[1]

        def cancel(target, expected=202, **extra):
            msg = {"jsonrpc":"2.0", "method":"notifications/cancelled", "params":{"requestId":target}}
            return post(msg, expected, **extra)[1]

        ids = iter(range(101, 180))
        def gates(waiting, cancelled):
            for _ in range(15):
                state = command(next(ids), "gates")["result"]["structuredContent"]
                if set(state["waiting"]) == waiting and state["cancelled"] == cancelled:
                    return
                time.sleep(.02)
            self.fail("Unexpected in-flight state " + str(state))
        with ThreadPoolExecutor(2) as pool:
            a = pool.submit(command, "42", "hold", "A", 202)
            b = pool.submit(command, 42, "hold", "B")
            gates({"A","B"}, [])
            self.assertEqual(command(42,"hold","C")["error"]["code"], -32600)
            cancel("42", 404, **{"Mcp-Session-Id":"other"})
            cancel("42", 400, **{"MCP-Protocol-Version":"wrong"})
            cancel("q")  # initialize
            cancel("unknown")
            gates({"A","B"}, [])
            self.assertIsNone(cancel("42"))
            self.assertIsNone(a.result(timeout=4))  # no JSON-RPC response after cancellation
            cancel("42")
            gates({"B"}, ["A"])
            self.assertFalse(b.done())
            command(next(ids), "release", "B")
            reply = b.result(timeout=4)
            self.assertEqual((reply["id"], reply["result"]["structuredContent"]), (42, {"tag":"B"}))
            cancel(42)
            gates(set(), ["A"])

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
