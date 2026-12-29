"""Exercise Codex app-server's actual MCP client. Never start a model turn or inherit user auth."""
import json
import os
from pathlib import Path
import queue
import re
import subprocess
import tempfile
import threading
import time
from contextlib import contextmanager


@contextmanager
def process(command, **kwargs):
    child = subprocess.Popen(command, stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True,
                             encoding="utf-8", **kwargs)
    try:
        yield child
    finally:
        child.stdin.close()
        try:
            child.wait(timeout=5)
        except subprocess.TimeoutExpired:
            child.kill()
            child.wait()
        child.stdout.close()


def check(java, classpath, assets):
    with process([java, "-cp", classpath, "dev.vklab.lab.StudioContractChecks", "serve"], cwd=assets) as studio:
        return check_url(studio.stdout.readline().strip())


def check_url(url, confirm=None):
    """Use an isolated Codex home and one initialized session. Never print the invitation."""
    timeout = 180 if confirm else 30
    with tempfile.TemporaryDirectory() as work:
        if not re.fullmatch(r"http://127\.0\.0\.1:\d+/mcp/[A-Za-z0-9_-]{43}", url):
            raise AssertionError("Studio fixture did not start")
        home = Path(work) / ".codex"
        home.mkdir(mode=0o700)
        (home / "app-server").mkdir(mode=0o700)
        (home / "config.toml").write_text(
            f'project_doc_max_bytes = 0\n[mcp_servers.studio]\nurl = "{url}"\n'
            f'startup_timeout_sec = {timeout}\ntool_timeout_sec = {timeout}\n'
            '[analytics]\nenabled = false\n[feedback]\nenabled = false\n', encoding="utf-8")
        env = {"HOME": work, "CODEX_HOME": str(home), "PATH": os.environ["PATH"], "LANG": "C.UTF-8",
               "TMPDIR": work, "XDG_RUNTIME_DIR": work}
        if os.name == "nt":
            # SQLite needs a writable temp directory for app-server's initial migration.
            env.update(SystemRoot=os.environ["SystemRoot"], USERPROFILE=work, TEMP=work, TMP=work)
        with process(["codex", "app-server", "--stdio"], cwd=work, env=env, stderr=subprocess.DEVNULL) as client:
            incoming = queue.Queue()
            def read():
                for line in client.stdout:
                    incoming.put(json.loads(line))
                incoming.put(None)
            threading.Thread(target=read, daemon=True).start()
            index = 0

            def rpc(method, params, notify=False):
                nonlocal index
                index += 1
                message = {"method": method, "params": params}
                if not notify:
                    message["id"] = index
                client.stdin.write(json.dumps(message) + "\n")
                client.stdin.flush()
                if notify:
                    return
                deadline = time.monotonic() + timeout + 5
                while True:
                    item = incoming.get(timeout=max(0, deadline - time.monotonic()))
                    if item is None:
                        raise RuntimeError("Codex stopped")
                    if item.get("id") == index:
                        if item.get("error"):
                            raise RuntimeError(method, item["error"].get("code"))
                        return item["result"]

            rpc("initialize", {"clientInfo": {"name": "studio_checks", "version": "1", "title": "Studio checks"},
                               "capabilities": {"experimentalApi": True}})
            rpc("initialized", {}, notify=True)
            thread = rpc("thread/start", {"ephemeral": True, "cwd": work, "approvalPolicy": "never",
                                          "baseInstructions": "Offline MCP contract test only.",
                                          "sandbox": "read-only"})["thread"]["id"]
            # Reuse that thread's connection. A second initialization would consume a new invitation.
            status = rpc("mcpServerStatus/list", {"serverName": "studio", "threadId": thread,
                                                   "detail": "toolsAndAuthOnly"})
            tools = status["data"][0]["tools"]

            def call(tool, *, denied=False, **args):
                reply = rpc("mcpServer/tool/call", {"threadId": thread, "server": "studio",
                                                    "tool": tool, "arguments": args})
                if bool(reply.get("isError")) != denied:
                    raise AssertionError("Unexpected result for " + tool)
                text = reply["content"][0]["text"]
                value = json.loads(text.rsplit("\n", 1)[-1] if tool == "pairing" else text)
                if denied and value.get("status") != "error":
                    raise AssertionError("Missing tool error")
                if reply.get("structuredContent") is not None and reply["structuredContent"] != value:
                    raise AssertionError("Inconsistent result")
                return value

            catalog = call("inspect", topic="actions")
            actions, routes = catalog["actions"], catalog["tools"]
            schema = call("inspect", topic="schema", action="sdk_read")
            if ({"frame", "undo", "recall", "ask_user", "web_search", "web_fetch", "library_import"}.intersection(actions)
                    or "path" not in schema["required"]
                    or "undo" in tools):
                raise AssertionError("Wrong scope")
            protocol = {"pairing", "inspect", "operate", "screenshot", "stop"}
            if set(routes) != set(actions) or set(tools) != set(routes.values()) | protocol:
                raise AssertionError("VicoFun actions and advertised tools differ")
            if routes["stop"] != "runtime" or routes["terminal_ls"] != "terminal":
                raise AssertionError("Wrong runtime or project terminal route")
            if any(routes.get(name) != "workspace" for name in ("projects", "open", "tag")):
                raise AssertionError("Missing global project management routes")
            for group in ("editor", "workspace", "runtime", "terminal", "git"):
                members = tools[group]["inputSchema"]["properties"]["op"]["enum"]
                expected = {name for name, route in routes.items() if route == group}
                if len(members) != len(expected) or set(members) != expected:
                    raise AssertionError("Missing or duplicate operations in " + group)
            for name in ("read", "edit", "run", "sdk_read", "sdk_search"):
                atomic = tools[name]["inputSchema"]
                full = call("inspect", topic="schema", action=name)
                if (full["required"][1:] != atomic["required"]
                        or {k:v for k,v in full["properties"].items() if k != "action"} != atomic["properties"]):
                    raise AssertionError("Changed atomic contract for " + name)
            tags = call("inspect", topic="schema", action="tag")["properties"]
            if "name" not in tags or "to" in tags or set(tags["target"]["enum"]) != {"list", "add", "remove"}:
                raise AssertionError("Wrong external tag operations")
            def pairing(state, read, execute):
                lifecycle = call("pairing")
                if (lifecycle["state"], lifecycle["canRead"], lifecycle["canExecute"]) != (state, read, execute):
                    raise AssertionError("Unexpected pairing state")

            if confirm:
                pairing("awaiting_consent", False, False)
                call("operate", command={"action": "state"}, denied=True)
                call("workspace", op="projects", denied=True)
                call("workspace", op="tag", target="list", denied=True)
                call("sdk_search", text="xrCreateInstance(", denied=True)
                confirm(actions)
                pairing("ready", True, True)
            match = call("sdk_search", text="xrCreateInstance(", path="openxr/")["matches"][0]
            page = call("sdk_read", path=match["path"], line=match["line"])
            if "XRAPI_CALL xrCreateInstance(" not in page["text"]:
                raise AssertionError("Wrong OpenXR result")
            state = call("state")
            git = call("git", op="git_status")
            if not confirm and git.get("initialized") is not False:
                raise AssertionError("Unexpected fixture Git status")
            call("terminal", op="git_status", denied=True)
            call("read", action="edit", path="main.cpp", denied=True)
            call("run", approval="auto", denied=True)
            compat = call("operate", command={"action": "state"})
            if compat.get("name") != state.get("name"):
                raise AssertionError("Changed project")
            if confirm:
                if not state["library"] or not state["runAllowed"] or not state["active"]:
                    raise AssertionError("Expected global project management after execution consent")
                if not isinstance(call("workspace", op="projects")["projects"], list):
                    raise AssertionError("Missing project list")
                if not isinstance(call("workspace", op="tag", target="list", sample="triangle")["tags"], str):
                    raise AssertionError("Missing project tags")
                call("operate", command={"action": "state", "approval": "auto"}, denied=True)
                call("operate", command={"action": "done", "message": "完成"})
                pairing("read_only", True, False)
                call("operate", command={"action": "state"}, denied=True)
                call("workspace", op="projects", denied=True)
                call("workspace", op="tag", target="list", denied=True)
            elif state["source"] != "fixture":
                raise AssertionError("Wrong state")
            size = len(json.dumps(tools, ensure_ascii=False, separators=(",", ":")).encode("utf-8"))
            return len(tools), len(actions), size
