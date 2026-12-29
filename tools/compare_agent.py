"""Summarize paired Studio fixtures or manually reviewed task receipts. No device, model or network access."""
import argparse
from collections import defaultdict
import csv
import json
import math
from pathlib import Path
import re
from statistics import median


PREFIX = "INSTRUMENTATION_STATUS: synthetic="
METRICS = ("studioTools", "posts", "elapsedMsFromGrantTap", "fixtureInputTokens", "fixtureOutputTokens")
SPLIT_METRICS = ("firstPostMsFromGrantTap", "lastPostMsFromGrantTap", "idleMsFromGrantTap",
                 "validationMs", "requestBytes")
ARMS = ("legacy", "Koog")
SELECTIONS = {("deepseek-v4-pro", "high"), ("gpt-5.4-mini", "medium")}


def paired(lines):
    """A failed or incomplete instrumentation run has no valid comparison."""
    pairs = defaultdict(dict)
    project = None
    timing_origin = None
    finished = False
    for line in lines:
        if line.startswith("INSTRUMENTATION_CODE:"):
            if finished or line.strip() != "INSTRUMENTATION_CODE: -1":
                raise ValueError("missing or unsuccessful instrumentation result")
            finished = True
        if not line.startswith(PREFIX):
            continue
        row = json.loads(line[len(PREFIX):])
        if (finished or not isinstance(row, dict) or row.get("task") != "openxr-draft-v1" or
                row.get("provider") != "synthetic" or row.get("timing") != "device-elapsed-realtime" or
                row.get("outcome") != "draft+diff+readback+undo" or row.get("harness") not in ARMS or
                any(type(row.get(k)) is not int or row[k] < 0 for k in (*METRICS, "attempts", "passed")) or
                row["attempts"] != 1 or row["passed"] != 1):
            raise ValueError("invalid synthetic trial")
        if (not isinstance(row.get("project"), str) or not re.fullmatch(r"AgentTrial[0-9a-f]+", row["project"]) or
                not isinstance(row.get("model"), str) or not isinstance(row.get("effort"), str)):
            raise ValueError("invalid trial identity")
        project = project or row["project"]
        key = row["model"], row["effort"]
        if project != row["project"] or row["harness"] in pairs[key]:
            raise ValueError("different project or duplicate trial")
        # Keep the original metric keys readable. Current trials start at Send,
        # while logs predating timingOrigin started at the separate grant tap.
        origin = row.get("timingOrigin", "grantTap")
        if origin not in ("grantTap", "send") or timing_origin not in (None, origin):
            raise ValueError("unknown or inconsistent trial start")
        timing_origin = origin
        metrics = METRICS
        if any(k in row for k in SPLIT_METRICS):
            if (any(type(row.get(k)) is not int or row[k] < 0 for k in SPLIT_METRICS) or
                    not row["firstPostMsFromGrantTap"] <= row["lastPostMsFromGrantTap"] <= row["idleMsFromGrantTap"] or
                    row["idleMsFromGrantTap"] + row["validationMs"] != row["elapsedMsFromGrantTap"] or
                    not row["requestBytes"]):
                raise ValueError("invalid timing breakdown")
            metrics += SPLIT_METRICS
        pairs[key][row["harness"]] = {k: row[k] for k in metrics}
        pairs[key][row["harness"]]["timingOrigin"] = timing_origin
    if not finished or pairs.keys() != SELECTIONS or any(set(pair) != set(ARMS) for pair in pairs.values()):
        raise ValueError("expected two complete model/effort pairs per file")
    return pairs


def summarize(runs):
    # These counts measure completion of fixed fixtures. A missing run must not raise a success rate.
    trials = defaultdict(list)
    metrics = None
    timing_origin = None
    for pairs in runs:
        for (model, effort), pair in pairs.items():
            for harness, record in pair.items():
                origin = record["timingOrigin"]
                if timing_origin not in (None, origin):
                    raise ValueError("separate grant tap and send measurements")
                timing_origin = origin
                fields = tuple(key for key in record if key != "timingOrigin")
                if metrics is None:
                    metrics = fields
                if fields != metrics:
                    raise ValueError("separate old measurements from logs with a timing breakdown")
                trials[model, effort, harness].append(record)
    if not trials:
        raise ValueError("no complete comparisons")
    return {"provider": "synthetic", "task": "openxr-draft-v1", "timing": "device-elapsed-realtime",
            "timingOrigin": timing_origin,
            "results": [{"model": key[0], "effort": key[1], "harness": key[2],
                         "verifiedFixtures": len(rows),
                         "median": {k: median(r[k] for r in rows) for k in metrics}}
                        for key, rows in sorted(trials.items())]}


# One manually reviewed pair per row. No app files, prompts or model access are needed.
OBSERVED_ARMS = ("Agent", "Koog")
GROUP = ("api", "model", "effort", "project", "task")
MEASURES = ("tools", "requests", "seconds", "input", "output")
COLUMNS = ("trial", *GROUP, "first", *(arm + "_" + k for arm in OBSERVED_ARMS for k in ("result", *MEASURES)))


def observed(lines):
    """Keep failures in the denominator. Compare resources only over matched measurements."""
    reader = csv.DictReader(lines, strict=True)
    if tuple(reader.fieldnames or ()) != COLUMNS:
        raise ValueError("expected the --template header")
    seen = set()
    groups = defaultdict(list)
    for row in reader:
        if None in row or None in row.values():
            raise ValueError(f"incomplete row {reader.line_num}")
        group = tuple(row[k] for k in GROUP)
        trial = (group, row["trial"])
        if (row["api"] not in ("DeepSeek", "OpenAI", "ChatGPT") or row["first"] not in OBSERVED_ARMS or
                not all(re.fullmatch(r"[a-zA-Z0-9._-]+", s) for s in (*group, row["trial"])) or trial in seen):
            raise ValueError(f"invalid pair or repeated trial at row {reader.line_num}")
        seen.add(trial)
        for arm in OBSERVED_ARMS:
            if row[arm + "_result"] not in ("pass", "fail"):
                raise ValueError(f"both attempts require a user verdict at row {reader.line_num}")
            for key in MEASURES:
                field = arm + "_" + key
                value = row[field]
                if not value:
                    row[field] = None
                elif re.fullmatch(r"[0-9]+(?:\.[0-9]{1,3})?" if key == "seconds" else r"[0-9]+", value):
                    row[field] = float(value) if key == "seconds" else int(value)
                    if key == "seconds" and not math.isfinite(row[field]):
                        raise ValueError(f"invalid elapsed time at row {reader.line_num}")
                else:
                    raise ValueError(f"invalid numeric field at row {reader.line_num}")
            if (row[arm + "_input"] is None) != (row[arm + "_output"] is None):
                raise ValueError(f"leave both token fields empty for partial reports at row {reader.line_num}")
        groups[group].append(row)
    if not seen:
        raise ValueError("no completed trial pairs")

    results = []
    for group, rows in sorted(groups.items()):
        arms = {}
        for arm in OBSERVED_ARMS:
            passed = sum(row[arm + "_result"] == "pass" for row in rows)
            arms[arm] = {"passed": passed, "attempts": len(rows), "successRate": passed / len(rows),
                         "ranFirst": sum(row["first"] == arm for row in rows)}
        metrics = {}
        for key in MEASURES:
            paired_rows = [row for row in rows if all(row[arm + "_" + key] is not None for arm in OBSERVED_ARMS)]
            metrics[key] = {"pairs": len(paired_rows)}
            for arm in OBSERVED_ARMS:
                metrics[key][arm] = median(row[arm + "_" + key] for row in paired_rows) if paired_rows else None
        results.append({**dict(zip(GROUP, group)), "outcomes": arms, "pairedMedians": metrics})
    return {"source": "manually-reviewed-receipts", "results": results}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("logs", type=Path, nargs="*", help="One signed-out AVD agent-compare output per file")
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument("--template", action="store_true", help="Print the CSV header for manually reviewed pairs")
    mode.add_argument("--observed", type=Path, help="Analyze one local CSV of manually reviewed pairs")
    args = parser.parse_args()
    if args.logs and (args.template or args.observed):
        parser.error("Synthetic fixture logs and manual receipts must be kept separate.")
    if args.template:
        print(",".join(COLUMNS))
        return
    if args.observed:
        try:
            with args.observed.open(encoding="utf-8-sig", newline="") as table:
                print(json.dumps(observed(table), indent=2, allow_nan=False))
        except (OSError, csv.Error, UnicodeError):
            parser.error("Expected a local UTF-8 CSV matching --template.")
        except ValueError as error:
            parser.error(str(error))
        return
    try:
        if len({path.resolve() for path in args.logs}) != len(args.logs):
            raise ValueError("duplicate input")
        runs = []
        for path in args.logs:
            with path.open(encoding="utf-8-sig") as log:
                runs.append(paired(log))
        print(json.dumps(summarize(runs), indent=2))
    except (ValueError, OSError):
        parser.error("Expected complete matching agent-compare fixtures. No partial results were scored.")


if __name__ == "__main__":
    main()
