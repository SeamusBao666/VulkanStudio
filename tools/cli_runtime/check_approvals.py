"""Static tripwires for AI approval ownership. Run with the policy and device tests."""
from pathlib import Path
import re

root = Path(__file__).resolve().parents[2]
app = root / "app/src/main/java/dev/vklab/lab"
adk = root / "studio-agent/src/main/kotlin/dev/vklab/lab/agent"


def source(path):
    return path.read_text(encoding="utf-8")


def require(condition, label):
    if not condition:
        raise SystemExit("Approval regression: " + label)


def includes(path, *fragments):
    code = re.sub(r"\s+", "", source(path))
    for fragment in fragments:
        require(fragment in code, f"{path.name} missing {fragment}")


# Verify both directions. Every current client reaches the editor. Providers
# and adapters cannot introduce their own renderer or read the global switch.
includes(adk / "GeminiClient.kt", 'part["functionCall"]', "calls+=Call(id,name,args)")
includes(adk / "AdkDriver.kt", "studioActions(host.actions(),model)", "action.call(id,arguments)")
includes(adk / "StudioAgent.kt", "actions.forCall(id).call(name,arguments.toString())")
includes(app / "CliSession.java", "workspace.prepare(", "workspace.invoke(host.actions().forCall(key),",
         "ticket.invoke(host.actions().forCall(key),")
includes(app / "DshDriver.java", "workspace.prepare(target,name,json)", "prepared.invoke(host.actions().forCall(id),")
includes(app / "AcpDriver.java", "workspace.invoke(host.actions().forCall(id),")
includes(app / "CodexStdio.java", "current(host).forCall(key).call(name,call.arguments())")
includes(app / "TaskActions.java", "menu().bind(", "command=bind(", "dispatch.accept(command,p)")
adapters = list(adk.rglob("*.kt")) + [
    path for path in app.glob("*.java")
    if re.search(r"implements\s+AgentDriver\b", source(path)) and path.stem != "StudioOperator"
]
require(len(adapters) >= 7, "adapters not found")
for path in adapters:
    require(not re.search(r"AlertDialog|safeDialog\s*\(|approvalMode\s*\(|\.approvals\b", source(path)),
            path.name + " contains an independent UI or mode switch")

op = app / "StudioOperator.java"
functions = app / "StudioFunctions.java"
includes(op, "current.command(command,reply)", "checkedCommand(normalize(raw))",
         "normalize(taskActions.bind(name,arguments))", "ActionPolicy.normalize(",
         "reviewAction(command)", "policy.review(c,scope,page,automaticWorkspace(c),request,warning)",
         "recheck(c,prepared)", "recheck(c,checked)", "a.approvals.pending(this)",
         "a.approvals.show(this,ActionPolicy.required(grant.manual())",
         "fresh=decide(command)", "fresh.review().equals(shown.review())",
         "decision.epoch()!=assistant.grantEpoch()", "a.approvals.dismiss(this)")
includes(functions, "ActionPolicy.function(", "decision==ActionPolicy.Check.ALLOW",
         "a.approvals.show(StudioFunctions.class,decision", "approvals.cancel(StudioFunctions.class)")
for path in (op, functions):
    code = source(path)
    require(code.count("AlertDialog.Builder(") == 1 and code.count("approvals.show(") == 1,
            path.name + " unexpected prompt construction")
    require(not re.search(r"safeDialog\(|\.show\(\)|set(?:Positive|Negative)Button|AlertDialog\s+\w+\s*[;=]", code),
            path.name + " owns a separate dialog or response")

includes(app / "Assistant.java", 'case"operate"->a.operator.external(',
         "a.approvals.show(incomingProject,ActionPolicy.required(false)", "issued==epoch&&!a.operator.active()")
includes(app / "StudioActivity.java", "approvals.cancelAll()", "newAiApprovals(this)",
         "approvals.show(uiRunConsent,ActionPolicy.required(false)", "if(copies||!valid())")
includes(app / "AiApprovals.java", "check!=ActionPolicy.Check.REVIEW&&check!=ActionPolicy.Check.CONSENT",
         "IDS.incrementAndGet()", "request.id()!=id", "!activity.controls.clicking()", "activity.foreground()",
         "requests.remove(owner)", "setOnDismissListener(", "setOnCancelListener(")
sites = sorted(path.stem for path in app.glob("*.java")
               for _ in re.finditer(r"\bapprovals\s*\.\s*show\s*\(", source(path)))
require(sites == ["Assistant", "StudioActivity", "StudioFunctions", "StudioOperator"],
        "audit new approval sites " + str(sites))
print(f"PASS {len(adapters)} adapter sources, 4 guarded callers, 1 activity presenter")
