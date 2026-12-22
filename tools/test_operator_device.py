"""Exercise the operator's real loopback bridge on the disposable, signed-out API36 AVD only."""
import json
import re
import subprocess
import time
import xml.etree.ElementTree as ET
from pathlib import Path
from types import SimpleNamespace

import studio_agent as client

SERIAL = "emulator-5566"
PACKAGE = "dev.vklab.lab"


def adb(*args):
    return subprocess.check_output(["adb", "-s", SERIAL, *args], timeout=25)


def tree():
    data = adb("exec-out", "uiautomator", "dump", "/proc/self/fd/1")
    return list(ET.fromstring(data.split(b"</hierarchy>")[0] + b"</hierarchy>").iter("node"))


def press(label):
    for _ in range(3):
        for n in reversed(tree()):
            if n.get("package") != PACKAGE or label not in (n.get("text"), n.get("content-desc")):
                continue
            x, y, right, bottom = map(int, re.findall(r"\d+", n.get("bounds")))
            adb("shell", "input", "tap", str((x + right) // 2), str((y + bottom) // 2))
            time.sleep(.35)
            return
    raise AssertionError("missing operator control " + label)


def check():
    if (not __debug__ or adb("emu", "avd", "name").splitlines()[0].strip() != b"VulkanStudio_API36"
            or adb("shell", "getprop", "ro.product.cpu.abi").strip() != b"x86_64"):
        raise RuntimeError("Requires the dedicated AVD and enabled test assertions")
    adb("shell", "am", "start", "-W", "-n", PACKAGE + "/dev.vklab.lab.StudioActivity")
    press("AI 对话")
    assert any("Continue with ChatGPT" in n.get("text") for n in tree()), "requires signed out AVD"
    press("MCP")
    press("兼容工具")
    press("本机 / ADB")
    # Never persist or print the pairing dialog, port or bearer.
    local = next(n.get("text") for n in tree() if n.get("text").startswith("http://127.0.0.1:"))
    port = int(re.search(r":(\d+)/v1/", local)[1])
    details = next(n.get("text") for n in tree() if "Bearer" in n.get("text"))
    token = re.search(r"\n([a-zA-Z0-9_-]{43})\n", details)[1]
    press("收起")
    with client.endpoint(SimpleNamespace(serial=SERIAL, port=port, adb=None)) as forward:
        def call(op, body, ws=False):
            return (client.call_ws if ws else client.call_http)(forward, token, op, body)

        def operate(action, ws=False, **params):
            body = {"command": {"action": action, **params}}
            return client.dispatch(lambda op, data: call(op, data, ws), "operate", body)

        assert client.is_failure(operate("state")), "pairing alone must not allow control"
        press("管理连接")
        press("允许外部 AI 操作")
        press("允许执行")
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
