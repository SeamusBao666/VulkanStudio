"""Exercise the operator's real loopback bridge on the disposable, signed-out API36 AVD only."""
import socket
import sys
import contextlib
import subprocess
import time
from pathlib import Path
from types import SimpleNamespace

import studio_agent as client

SERIAL = "emulator-5566"
PACKAGE = "dev.vklab.lab"


def adb(*args):
    return subprocess.check_output(["adb", "-s", SERIAL, *args], timeout=25)


@contextlib.contextmanager
def paired_test(native=False):
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen(1)
        listener.settimeout(35)
        reverse = int(adb("reverse", "tcp:0", f"tcp:{listener.getsockname()[1]}"))
        try:
            run = subprocess.Popen(["adb", "-s", SERIAL, "shell", "am", "instrument", "-w", "-e", "exercise", "mcp-usb" if native else "mcp-adb",
                                    "-e", "port", str(reverse), "dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks"],
                                   stdout=subprocess.PIPE)
            with listener.accept()[0] as control, control.makefile("rb") as stream:
                control.settimeout(25)
                def step(op):
                    control.sendall((op+"\n").encode())
                    if stream.readline().strip() != b"ok":
                        raise AssertionError((op, run.communicate(timeout=20)[0].decode("utf-8", "replace")[-1600:]))
                raw = stream.readline(2048).decode().strip()
                if native:
                    assert raw=="ready"
                    args = SimpleNamespace(serial=SERIAL, adb=None, adb_pair=True, pair=False, ws=False, op="session")
                    from unittest.mock import patch
                    with patch.object(client, "show_check"), client.connect(args) as mcp:
                        assert client.is_failure(mcp("status",{}))
                        try:
                            client.adb_invitation(args)
                            raise AssertionError("ADB invite reused")
                        except ValueError:
                            pass
                        step("combined")
                        yield mcp, step
                    step("closed")
                    assert b"INSTRUMENTATION_CODE: -1" in run.communicate(timeout=35)[0]
                    return
                link = client.parse_link(raw)
                assert link["mode"] == "loopback-pair"
                with client.endpoint(SimpleNamespace(serial=SERIAL, port=link["port"], adb=None)) as forward:
                    key = link["key"]
                    token, _ = client.credentials(client.call_http(forward, key, "pair", {}))
                    try:
                        for op in ("status", "pair"):
                            try:
                                client.call_http(forward, key, op, {})
                                raise AssertionError("invitation reused")
                            except PermissionError:
                                pass
                        assert client.is_failure(client.call_http(forward, token, "project", {}))
                        step("read")
                        yield forward, token, step
                    finally:
                        client.call_http(forward, token, "session", {})
                    step("closed")
            assert b"INSTRUMENTATION_CODE: -1" in run.communicate(timeout=35)[0]
        finally:
            adb("reverse", "--remove", f"tcp:{reverse}")


def check():
    if (not __debug__ or adb("emu", "avd", "name").splitlines()[0].strip() != b"VulkanStudio_API36"
            or adb("shell", "getprop", "ro.product.cpu.abi").strip() != b"x86_64"):
        raise RuntimeError("Requires the dedicated AVD and enabled test assertions")
    with paired_test(native=True) as (mcp, step):
        step("watching")
        assert mcp.watch and mcp("status",{})["status"]=="ok" and len(mcp.tools)==8
        assert "state" in mcp("catalog",{})
        def action():
            return client.dispatch(mcp,"operate",{"command":{"action":"state"}})
        first = action()
        assert first["runAllowed"] and not first["library"]
        print("PASS one confirmation for read and execution, current project only", flush=True)
        assert client.dispatch(mcp,"operate",{"command":{"action":"done","message":"完成"}})["status"]=="ok"
        assert client.is_failure(action())
        if "--idle" in sys.argv:
            sid = mcp.sid
            print("Holding an authorized connection without RPCs for 190 seconds", flush=True)
            time.sleep(190)  # Longer than the old idle lease, invite and per-request watchdog.
            assert mcp.sid == sid and mcp("status", {})["status"] == "ok"
            assert not mcp.watch.ended.is_set()
            print("PASS 190s idle and same session after done", flush=True)
        step("again")
        assert action()["runAllowed"]
        print("PASS second task without a new invitation", flush=True)
        if "--idle" in sys.argv:
            mcp.watch.close()  # Simulate client exit without sending DELETE.
            mcp.sid = None  # paired_test verifies phone cleanup before ending the test.
    print("PASS USB MCP auto-pair, single use, consent, status, execution gate and",
          "abrupt disconnect" if "--idle" in sys.argv else "DELETE")
    with paired_test() as (forward, token, step):
        def call(op, body, ws=False):
            return (client.call_ws if ws else client.call_http)(forward, token, op, body)

        def operate(action, ws=False, **params):
            body = {"command": {"action": action, **params}}
            return client.dispatch(lambda op, data: call(op, data, ws), "operate", body)

        assert client.is_failure(operate("state")), "pairing alone must not allow control"
        step("grant")
        state = operate("state", ws=True)
        assert state.get("runAllowed") and not state["library"], "missing foreground grant"
        assert client.is_failure(operate("projects"))
        assert client.is_failure(operate("write", path="../test.cpp", text=""))
        assert operate("sample", sample="triangle")["ok"]
        assert operate("stat", path="main.frag")["bytes"] > 0
        assert operate("mkdir", path="src")["ok"]
        assert operate("write", path="src/temp.hpp", text="// test")["ok"]
        assert operate("move", path="src", to="draft")["ok"]
        assert operate("read", path="draft/temp.hpp")["text"] == "// test"
        assert client.is_failure(operate("remove", path="draft"))
        assert operate("remove", path="draft/temp.hpp")["ok"]
        assert operate("remove", path="draft")["ok"]
        assert client.is_failure(operate("remove", path="main.cpp"))
        assert operate("view", target="files")["ok"]
        assert operate("view", target="code")["ok"]
        assert operate("fps", value=30)["state"]["fps"] == 30
        assert operate("fps", value=60)["state"]["fps"] == 60
        source = operate("read", path="main.cpp")["text"]
        assert "studio_main" in source
        assert operate("edit", path="main.cpp", old="studio_main(", text="/* operator */ studio_main(")["ok"]
        assert operate("run")["startedBuild"]
        for _ in range(180):
            state = operate("state")
            if not state["building"]:
                break
            time.sleep(1)
        assert state["running"], "Vulkan sample failed to run"
        time.sleep(1)
        assert operate("tap", x=300, y=400, endX=660, endY=510)["sent"]
        image = call("screenshot", {})
        assert isinstance(image, bytes) and len(image) > 900
        Path("build/operator-triangle.png").write_bytes(image)
        assert operate("pause")["ok"]
        time.sleep(.5)
        assert operate("state")["paused"]
        assert operate("resume")["ok"]
        assert operate("stop", ws=True)["ok"]
        assert operate("done", message="三角形验证通过")["status"] == "ok"
        assert client.is_failure(operate("state")), "grant survived done"
        print("PASS: paired-only denial, grant, HTTP/WS, draft, Vulkan, gesture, screenshot, pause/resume, revocation")


if __name__ == "__main__":
    if not __debug__:
        raise RuntimeError("Run tests without -O")
    try:
        check()
    finally:
        if adb("emu", "avd", "name").splitlines()[0].strip() == b"VulkanStudio_API36":
            adb("shell", "am", "force-stop", PACKAGE)
