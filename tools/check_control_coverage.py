"""Inventory Studio UI sources and check their documented business paths. No device or network."""
import argparse
import csv
import hashlib
from pathlib import Path
import re

ROOT = Path(__file__).resolve().parents[1]
DOC = ROOT / "docs/CONTROL-COVERAGE.md"
SOURCE = ROOT / "app/src"
WIDGET = re.compile(
    r"\b(setOn(?:\w+)Listener|set(?:Positive|Negative|Neutral)Button|set(?:SingleChoice|MultiChoice)?Items|"
    r"registerOnBackInvokedCallback|on(?:BackPressed|KeyDown|TouchEvent|CreateOptionsMenu|OptionsItemSelected)|"
    r"controlMenu|menu|toolbar|button|nav|option|action(?=\s*\(\s*[^)])|ui\.command|controls\.(?:allow|protect|register))\s*\("
)


def inventory():
    for file in sorted((SOURCE / "main" / "java").rglob("*"), key=lambda item: item.as_posix()):
        if file.suffix not in {".java", ".kt"}:
            continue
        text = file.read_text("utf-8")
        # DeviceAccess retains the legacy synthetic transport tests only. No
        # Studio feature or active tool may be gated by the Review package.
        active = text
        if file.stem == "DeviceAccess":
            active = text.replace(
                "if(!BuildConfig.CONTROL_LAB){confirm(recipient,run,null,connection);return;}", "", 1)
        if re.search(r"\bCONTROL_LAB\b", active):
            raise SystemExit(f"Review-only feature gate in {file}")
        for index, line in enumerate(text.splitlines(), 1):
            if line.lstrip().startswith(("//", "*", "/*")):
                continue
            for match in WIDGET.finditer(line):
                yield file, index, match[1], line.strip()


def report():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--inventory", type=Path)
    args = parser.parse_args()
    actions = set(re.findall(r'Map.entry\("(\w+)",new Spec\(', (
        SOURCE / "main/java/dev/vklab/lab/StudioActionSchema.java").read_text("utf-8")))
    document = DOC.read_text("utf-8")
    # Browser names are scoped projections of the five frame-bound device actions.
    actions.update(re.findall(r'"(browser_\w+)","device_\w+"', (
        SOURCE / "main/java/dev/vklab/lab/StudioActionSchema.java").read_text("utf-8")))
    groups = {}
    covered = set()
    for row in document.splitlines():
        if not row.startswith("| ") or row.startswith("| 类"):
            continue
        classes, ops, scope, manual, evidence = [x.strip() for x in row.strip("|").split("|")]
        if not all((classes, ops, scope, manual, evidence)):
            raise SystemExit("Incomplete UI row: " + row)
        for action in ops.split():
            if action != "-" and action not in actions:
                raise SystemExit("Unknown Studio action: " + action)
            covered.add(action)
        for name in classes.split():
            if name in groups:
                raise SystemExit("Duplicate UI class: " + name)
            groups[name] = (ops, scope, manual, evidence)
    rows, seen = [], set()
    digest = hashlib.sha256()
    for file, index, method, line in inventory():
        path = file.relative_to(ROOT).as_posix()
        seen.add(file.stem)
        digest.update((path + "|" + method + "|" + line + "\n").encode())
        rows.append((path, index, method, *groups.get(file.stem, ("?",) * 4)))
    print(f"UI candidates={len(rows)}, classes={len(seen)}, referenced actions={len(covered & actions)}")
    print("inventory=" + digest.hexdigest())
    if args.inventory:
        with args.inventory.open("w", encoding="utf-8-sig", newline="") as file:
            writer = csv.writer(file)
            writer.writerow(["source", "line", "candidate", "class actions", "scope", "boundary or gap", "related scenario"])
            writer.writerows(rows)
    if seen != set(groups):
        raise SystemExit(f"Unclassified={sorted(seen - groups.keys())}, stale={sorted(groups.keys() - seen)}")
    if "inventory=" + digest.hexdigest() not in document:
        raise SystemExit("UI candidates changed. Review the source diff, then update the coverage inventory.")


if __name__ == "__main__":
    report()
