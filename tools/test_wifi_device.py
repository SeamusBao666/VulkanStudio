"""Real Android TLS server and desktop client on the isolated API36 emulator.
ADB launches the instrumentation only. No ADB data channel, port forward or reverse.
"""
import io
import sys
import asyncio
import json
import re
from pathlib import Path
import socket
import subprocess
import time
from types import SimpleNamespace
from unittest.mock import patch

import studio_agent as client
from test_operator_device import PACKAGE, SERIAL, require_test_device


def require_rejection(fn):
    try:
        fn()
    except (ValueError, PermissionError, OSError):
        return
    raise AssertionError("expected rejection")


def exercise(listener):
    control, _ = listener.accept()
    listener.settimeout(15)
    with control, control.makefile("rb") as data:
        control.settimeout(45)

        def receive():
            raw = data.readline(4096)
            assert raw, "test controller exited"
            return raw.decode("utf-8").strip()

        def step(name, text=False):
            control.sendall(name.encode("ascii") + b"\n")
            result = receive()
            if text:
                return result
            assert result == "ok", "test step failed"

        invitation = receive()
        if "--native" in sys.argv or "--phone" in sys.argv:
            with patch.object(subprocess, "run", side_effect=AssertionError("adb")):
                asyncio.run(native(json.loads(invitation), step, listener, control))
            return
        link = client.parse_link(invitation)
        assert link["mode"] == "wifi-tls" and link["host"].startswith("10.0.2.")
        print("PASS copy + system share + Home, received full invitation", flush=True)

        def nat(address, timeout):
            # Only replace IP routing. TLS, Host, certificate validation and HTTP are unchanged.
            assert address == (link["host"], link["port"])
            control.sendall(b"tcp\n")
            conn, _ = listener.accept()
            conn.settimeout(timeout)
            return conn

        with patch.object(socket, "create_connection", nat), patch.object(subprocess, "run", side_effect=AssertionError("adb")):
            for field, prefix in (("sha256", "手机证书不匹配"), ("key", "配对信息错误")):
                try:
                    client.exchange({**link, field: "X" * 43})
                    raise AssertionError("should reject")
                except PermissionError as error:
                    assert str(error).startswith(prefix)
            print("PASS wrong certificate and wrong pairing key", flush=True)
            args = SimpleNamespace(serial=None, pair=True, adb=None, op="session", ws=False)
            with patch("getpass.getpass", return_value=invitation), patch("sys.stderr", io.StringIO()), client.connect(args) as transport:
                require_rejection(lambda: client.exchange(link))

                def call(op, body=None):
                    return client.dispatch(transport, op, body or {})

                def action(name, **params):
                    return call("operate", {"command": {"action": name, **params}})

                assert "STUDIO_BACKGROUND" in call("project")["message"]
                print("PASS in-background pairing, replay rejected, background read denied", flush=True)
                step("back")
                assert "核对" in call("status")["message"]
                step("read")
                assert not client.is_failure(call("status"))
                assert client.is_failure(call("stop"))
                assert client.is_failure(action("state"))
                assert client.is_failure(action("projects"))
                assert client.is_failure(action("tag", target="list"))
                step("grant")
                catalog = transport("catalog", {})
                assert "state" in catalog and "ask_user" not in catalog and "delete_saved" not in catalog
                hello = {"protocolVersion": "2025-11-25", "capabilities": {}, "clientInfo": {"name": "wifi", "version": "1"}}
                requests = [{"id": 0, "method": "initialize", "params": hello}, {"method": "notifications/initialized"},
                            {"id": 1, "method": "tools/list"},
                            {"id": 2, "method": "tools/call", "params": {
                                "name": "operate", "arguments": {"command": {"action": "state"}}}}]
                inp = io.BytesIO(b"".join(client.encode({"jsonrpc": "2.0", **r}) + b"\n" for r in requests))
                out = io.BytesIO()
                client.serve_mcp(call, inp, out, catalog)
                results = {r["id"]: r["result"] for r in map(json.loads, out.getvalue().splitlines())}
                tools = {t["name"]: t for t in results[1]["tools"]}
                assert set(tools) == {"inspect", "operate", "screenshot", "stop"} and "oneOf" not in tools["operate"]["inputSchema"]["properties"]["command"]
                assert not results[2]["isError"]
                assert results[2]["structuredContent"]["library"]
                assert isinstance(action("projects")["projects"], list)
                assert isinstance(action("tag", target="list", sample="triangle")["tags"], str)
                assert client.is_failure(action("write", path="../file.cpp", text=""))
                assert action("sample", sample="triangle")["ok"]
                assert action("state")["library"]
                assert "studio_main" in action("read", path="main.cpp")["text"]
                assert action("edit", path="main.cpp", old="studio_main(", text="/* LAN */ studio_main(")["ok"]
                assert "/* LAN */" in action("read", path="main.cpp")["text"]
                assert action("run")["startedBuild"]
                for _ in range(30):
                    time.sleep(1)
                    state = action("state")
                    if not state["building"]:
                        break
                assert state["running"], "Vulkan run"
                time.sleep(1)
                image = call("screenshot")
                assert isinstance(image, bytes) and len(image) > 900
                Path("build/wifi-triangle.png").write_bytes(image)
                print("PASS phone approval, MCP discovery/call, global projects and tags, edit, compile, run and PNG", flush=True)
                assert action("stop")["ok"]
                step("home")
                assert "STUDIO_BACKGROUND" in call("project")["message"]
                step("back")
                assert "/* LAN */" in call("project")["files"]["main.cpp"]
                assert client.is_failure(action("state"))
                assert client.is_failure(action("projects"))
                assert client.is_failure(action("tag", target="list"))
            step("disconnected")
            print("PASS Home, revocation and automatic close on client exit", flush=True)
            cancelled = client.parse_link(step("new", text=True))
            step("cancelOffer")
            # The old listener is already gone. Challenge the fresh listener with both
            # stale identities instead of asking the emulator relay to reach a closed port.
            link = client.parse_link(step("new", text=True))
            assert time.time() < link["expires"] <= time.time()+605
            for field in ("key", "sha256"):
                assert cancelled[field] != link[field]
                require_rejection(lambda: client.exchange({**link, field: cancelled[field]}))
            step("cancelOffer")
            step("finish")
            print("PASS manually cancelled unclaimed invitation rejected and cleaned up", flush=True)


async def native(link, step, listener, control):
    """Official SDK and unmodified httpx transport. Route raw TLS via emulator NAT."""
    import base64
    import hashlib
    import ssl
    from urllib.parse import urlsplit
    import httpx
    from mcp import ClientSession
    from mcp.client.streamable_http import streamable_http_client

    url = urlsplit(link["url"])
    assert url.scheme == "https" and url.hostname.startswith("10.0.2.") and url.path.startswith("/mcp/")
    assert time.time() < link["expires"] <= time.time()+605
    cert = base64.b64decode(link["certificateDer"], validate=True)
    assert base64.urlsafe_b64encode(hashlib.sha256(cert).digest()).decode().rstrip("=") == link["sha256"]
    ctx = ssl.SSLContext(ssl.PROTOCOL_TLS_CLIENT)
    ctx.minimum_version = ssl.TLSVersion.TLSv1_3
    ctx.check_hostname = False  # Private trust store for this one DER identity, no system roots or DNS.
    ctx.load_verify_locations(cadata=ssl.DER_cert_to_PEM_cert(cert))
    assert ctx.verify_mode == ssl.CERT_REQUIRED

    async def pump(reader, writer):
        while block := await reader.read(65536):
            writer.write(block)
            await writer.drain()
        writer.write_eof()

    lock = asyncio.Lock()

    async def relay(rx, tx):
        guest = None
        try:
            async with lock:
                control.sendall(b"tcp\n")
                sock, _ = await asyncio.to_thread(listener.accept)
            other, guest = await asyncio.open_connection(sock=sock)
            await asyncio.gather(pump(rx, guest), pump(other, tx))
        except (ConnectionError, OSError):
            pass
        finally:
            if guest:
                guest.close()
            tx.close()

    server = await asyncio.start_server(relay, "127.0.0.1", 0)
    local_port = server.sockets[0].getsockname()[1]
    assert link["route"] == ("lan-phone" if "--phone" in sys.argv else "lan-pc")
    assert "bearer" not in link and "key" not in link
    headers = {"Host": url.netloc}
    streams = []
    async def observe(response):
        if response.request.method == "GET":
            streams.append((response.status_code, response.headers.get("content-type")))
    delete = "--phone" not in sys.argv
    async with server, httpx.AsyncClient(headers=headers, verify=ctx, trust_env=False, timeout=18,
                                         event_hooks={"response": [observe]}) as http:
        async with streamable_http_client(f"https://127.0.0.1:{local_port}{url.path}", http_client=http,
                                          terminate_on_close=delete) as (rx, tx, sid):
            async with ClientSession(rx, tx) as session:
                hello = await session.initialize()
                assert sid() and hello.serverInfo.name == "vulkan-studio"
                tools = {tool.name: tool for tool in (await session.list_tools()).tools}
                assert len(tools) == 20 and {"pairing", "inspect", "operate", "screenshot", "stop", "workspace"} <= tools.keys()
                assert {"projects", "open", "tag"} <= set(tools["workspace"].inputSchema["properties"]["op"]["enum"])
                assert "oneOf" not in tools["operate"].inputSchema["properties"]["command"]
                index = json.loads((await session.call_tool("inspect", {"topic": "actions"})).content[0].text)["actions"]
                assert len(index) > 25 and "read" in index and "delete_saved" not in index
                spec = json.loads((await session.call_tool("inspect", {"topic": "schema", "action": "edit"})).content[0].text)
                assert set(spec["required"]) == {"action", "path", "old", "text"}
                assert (await session.call_tool("inspect", {"topic": "status"})).isError
                async def lifecycle(expected):
                    reply = (await session.call_tool("pairing", {})).content[0].text
                    intro, status = reply.rsplit("\n", 1)
                    # Only initialize includes the development guide. The pairing code is stable.
                    code = re.match(r"核对码 [0-9]{6}(?![0-9])", intro)
                    assert code and hello.instructions.startswith(code.group())
                    assert json.loads(status)["state"] == expected
                await lifecycle("background")
                assert (await session.call_tool("project", {})).isError
                print("PASS SDK Streamable HTTP over TLS 1.3, tools/list, pairing, background gate", flush=True)
                step("back")
                await lifecycle("awaiting_consent")
                assert (await session.call_tool("status", {})).isError
                assert (await session.call_tool("workspace", {"op":"projects"})).isError
                assert (await session.call_tool("workspace", {"op":"tag", "target":"list"})).isError
                step("combined")
                await lifecycle("ready")
                assert not (await session.call_tool("inspect", {"topic": "project"})).isError
                assert not (await session.call_tool("project", {})).isError
                state = await session.call_tool("operate", {"command": {"action": "state"}})
                assert not state.isError and json.loads(state.content[0].text)["library"]
                projects = await session.call_tool("workspace", {"op":"projects"})
                tags = await session.call_tool("workspace", {"op":"tag", "target":"list", "sample":"triangle"})
                assert not projects.isError and isinstance(json.loads(projects.content[0].text)["projects"], list)
                assert not tags.isError and isinstance(json.loads(tags.content[0].text)["tags"], str)

                async def action(name, **params):
                    result = await session.call_tool("operate", {"command": {"action": name, **params}})
                    assert not result.isError, name
                    return json.loads(result.content[0].text)

                assert (await action("sample", sample="triangle"))["ok"]
                assert (await action("state"))["library"]
                assert (await action("edit", path="main.cpp", old="studio_main(", text="/* native */ studio_main("))["ok"]
                assert "/* native */" in (await action("read", path="main.cpp"))["text"]
                assert (await action("run"))["startedBuild"]
                for _ in range(30):
                    await asyncio.sleep(1)
                    state = await action("state")
                    if not state["building"]:
                        break
                assert state["running"]
                await asyncio.sleep(1)
                picture = (await session.call_tool("screenshot", {})).content[0]
                assert picture.mimeType == "image/png"
                data = base64.b64decode(picture.data, validate=True)
                assert data.startswith(b"\x89PNG") and len(data) > 900
                Path("build/mcp-triangle.png").write_bytes(data)
                assert (await action("stop"))["ok"]
                assert (await action("done", message="完成"))["status"] == "ok"
                assert (await session.call_tool("operate", {"command": {"action": "state"}})).isError
                assert (await session.call_tool("workspace", {"op":"projects"})).isError
                assert (await session.call_tool("workspace", {"op":"tag", "target":"list"})).isError
                print("PASS single foreground consent, edit, run, screenshot, done and revoke", flush=True)
                original = sid()
                await asyncio.sleep(11)  # Cross a quiet interval on the server's event stream.
                assert streams == [(200, "text/event-stream")] and sid() == original, streams
                assert not (await session.call_tool("status", {})).isError
                print("PASS idle TLS event stream and next request after done", flush=True)
        step("deleted")
        print("PASS SDK shutdown via" if delete else "PASS client stream closed without",
              "DELETE, Studio listener closed", flush=True)


def main():
    require_test_device(codex=False)
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen()
        listener.settimeout(85)
        run = subprocess.Popen(["adb", "-s", SERIAL, "shell", "am", "instrument", "-w", "-e", "exercise", "mcp-phone" if "--phone" in sys.argv else "mcp-wifi" if "--native" in sys.argv else "wifi",
                                "-e", "port", str(listener.getsockname()[1]),
                                PACKAGE + ".test/dev.vklab.lab.StudioAiChecks"], stdout=subprocess.PIPE)
        try:
            exercise(listener)
        finally:
            listener.close()
            output = run.communicate(timeout=70)[0]
            print(output.decode("utf-8", "replace"))
        assert b"INSTRUMENTATION_CODE: -1" in output


if __name__ == "__main__":
    main()
