"""Exercise the operator's real loopback bridge on the disposable, signed-out API36 AVD only."""
import os
import socket
import sys
import contextlib
import subprocess
import time
from pathlib import Path
from types import SimpleNamespace

import studio_agent as client

DRIVERS = "--drivers" in sys.argv
REVIEW = "--review" in sys.argv
SERIAL = os.environ.get("STUDIO_TEST_SERIAL", "") if DRIVERS else "emulator-5574" if REVIEW else "emulator-5566"
PACKAGE = "dev.vklab.lab.drivers.lab30" if DRIVERS else "dev.vklab.lab.review.dec28" if REVIEW else "dev.vklab.lab"


def adb(*args):
    return subprocess.check_output(["adb", "-s", SERIAL, *args], timeout=25)


@contextlib.contextmanager
def paired_test(native=False, *, codex=False):
    require_test_device(codex)
    timeout = 480 if codex else 35  # AVDs without hardware acceleration need more wall time.
    with socket.socket() as listener:
        listener.bind(("127.0.0.1", 0))
        listener.listen(1)
        listener.settimeout(timeout)
        reverse = int(adb("reverse", "tcp:0", f"tcp:{listener.getsockname()[1]}"))
        try:
            run = subprocess.Popen(["adb", "-s", SERIAL, "shell", "am", "instrument", "-w", "-e", "exercise", "mcp-usb" if native else "mcp-adb",
                                    "-e", "port", str(reverse), PACKAGE + ".test/dev.vklab.lab.StudioAiChecks"],
                                   stdout=subprocess.PIPE)
            with listener.accept()[0] as control, control.makefile("rb") as stream:
                control.settimeout(timeout)
                def step(op):
                    control.sendall((op+"\n").encode())
                    if stream.readline().strip() != b"ok":
                        raise AssertionError("Studio failed step " + op)
                raw = stream.readline(2048).decode().strip()
                if native:
                    assert raw=="ready"
                    args = SimpleNamespace(serial=SERIAL, adb_package=PACKAGE, adb=None, adb_pair=True, pair=False, ws=False, op="session")
                    if codex:
                        link = client.parse_link(client.adb_invitation(args))
                        assert link["native"] and link["route"] == "adb" and link["mode"] == "loopback"
                        args.port = link["port"]
                        with client.endpoint(args) as port:
                            yield f"http://127.0.0.1:{port}" + link["path"], step
                        step("closed")
                        assert b"INSTRUMENTATION_CODE: -1" in run.communicate(timeout=timeout)[0]
                        return
                    from unittest.mock import patch
                    with patch.object(client, "show_check", side_effect=AssertionError("unexpected code prompt")), client.connect(args) as mcp:
                        assert mcp.initial_state.get("state")=="ready" and mcp.initial_state.get("canExecute")
                        assert mcp("status",{})["status"]=="ok"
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


def require_test_device(codex):
    allowed = (b"VulkanStudio_API36", b"StudioMcp36") if codex else (b"VulkanStudio_API36",)
    if REVIEW:
        allowed = (b"VulkanStudio_Git36",)
    if DRIVERS:
        name = os.environ.get("STUDIO_TEST_AVD", "")
        if not name or not SERIAL.startswith("emulator-") or not SERIAL[9:].isdigit():
            raise RuntimeError("Set STUDIO_TEST_SERIAL and STUDIO_TEST_AVD for the disposable AVD")
        allowed = (name.encode("ascii"),)
    if (not __debug__ or adb("emu", "avd", "name").splitlines()[0].strip() not in allowed
            or adb("shell", "getprop", "ro.boot.qemu").strip() != b"1"
            or adb("shell", "getprop", "ro.build.version.sdk").strip() != b"36"
            or adb("shell", "getprop", "ro.product.cpu.abi").strip() != b"x86_64"
            or adb("shell", "dumpsys account | grep -E '^ *Accounts: [0-9]+'").strip() != b"Accounts: 0"):
        raise RuntimeError("Requires a signed-out dedicated API 36 AVD and enabled test assertions")


def check_codex():
    import codex_mcp_check
    with paired_test(native=True, codex=True) as (url, step):
        print("VicoFun ready for offline Codex", flush=True)
        def confirm(actions):
            # Compare the names discovered by Codex with the active device's external projection.
            step("actions:" + ",".join(sorted(actions)))
            step("combined")

        tools, actions, size = codex_mcp_check.check_url(url, confirm=confirm)
        assert tools == 20 and actions > tools
        print(f"PASS Codex discovery {tools} tools, {actions} actions, {size} bytes, consent, SDK and state",
              flush=True)
    print("PASS Codex disconnect")


def check():
    with paired_test(native=True) as (mcp, step):
        step("watching")
        assert mcp.watch and mcp("status",{})["status"]=="ok" and len(mcp.tools)==8
        assert {"state", "projects", "open", "tag"} <= mcp("catalog",{}).keys()
        def action(name="state", **params):
            return client.dispatch(mcp,"operate",{"command":{"action":name, **params}})
        first = action()
        assert first["runAllowed"] and first["library"]
        assert isinstance(action("projects")["projects"], list)
        assert isinstance(action("tag", target="list", sample="triangle")["tags"], str)
        print("PASS one consent for read and execution including global projects and tags", flush=True)
        assert action("done", message="完成")["status"]=="ok"
        assert client.is_failure(action())
        assert client.is_failure(action("projects"))
        assert client.is_failure(action("tag", target="list"))
        if "--idle" in sys.argv:
            sid = mcp.sid
            print("Holding an authorized connection without RPCs for 190 seconds", flush=True)
            time.sleep(190)  # Longer than the old idle lease, invite and per-request watchdog.
            assert mcp.sid == sid and mcp("status", {})["status"] == "ok"
            assert not mcp.watch.ended.is_set()
            print("PASS 190s idle and same session after done", flush=True)
        state = mcp.pairing_state()[1]
        assert state["state"] == "read_only" and state["canRead"] and not state["canExecute"]
        print("PASS execution ended without regrant", flush=True)
        if "--idle" in sys.argv:
            mcp.watch.close()  # Simulate client exit without sending DELETE.
            mcp.sid = None  # paired_test verifies phone cleanup before ending the test.
    print("PASS USB MCP auto-pair, single use, consent, status, execution gate and",
          "abrupt disconnect" if "--idle" in sys.argv else "DELETE")
    if DRIVERS:
        return
    with paired_test() as (forward, token, step):
        def call(op, body, ws=False):
            return (client.call_ws if ws else client.call_http)(forward, token, op, body)

        def operate(action, ws=False, **params):
            body = {"command": {"action": action, **params}}
            return client.dispatch(lambda op, data: call(op, data, ws), "operate", body)

        assert client.is_failure(operate("state")), "pairing alone must not allow control"
        assert client.is_failure(operate("projects"))
        assert client.is_failure(operate("tag", target="list"))
        step("grant")
        state = operate("state", ws=True)
        assert state.get("runAllowed") and state["library"], "missing foreground grant"
        assert isinstance(operate("projects")["projects"], list)
        assert isinstance(operate("tag", ws=True, target="list", sample="triangle")["tags"], str)
        assert client.is_failure(operate("write", path="../test.cpp", text=""))
        assert operate("sample", sample="triangle")["ok"]
        assert operate("state")["library"]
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
        assert client.is_failure(operate("projects"))
        assert client.is_failure(operate("tag", target="list"))
        print("PASS: paired-only denial, grant, HTTP/WS, draft, Vulkan, gesture, screenshot, pause/resume, revocation")


if __name__ == "__main__":
    if DRIVERS:
        if REVIEW or sys.argv[1:] != ["--drivers"]:
            raise SystemExit("Use --drivers alone for the isolated three-driver AVD")
        sys.argv.remove("--drivers")
    if REVIEW:
        sys.argv.remove("--review")
    if sys.argv[1:] not in ([], ["--idle"], ["--codex"]):
        raise SystemExit("Expected --idle or --codex")
    codex = "--codex" in sys.argv
    if codex:
        check_codex()
    else:
        try:
            check()
        finally:
            require_test_device(False)
            adb("shell", "am", "force-stop", PACKAGE)
