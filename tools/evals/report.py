#!/usr/bin/env python3
"""Makes the report of an eval run from the trial files and the relay's log.

report.py RESULTS_FOLDER REQUEST_LOG [--json FILE]   prints Markdown

Ends with an error if the run says nothing about the model: no trials, or too many that failed
because the provider did not answer.
"""
import argparse
import json
import math
import pathlib
import statistics
import sys
from collections import defaultdict

MAX_UNANSWERED = 0.1


def load(folder, log):
    requests = defaultdict(list)
    if pathlib.Path(log).exists():
        for line in pathlib.Path(log).read_text(encoding="utf-8").splitlines():
            record = json.loads(line)
            requests[record["trial"]].append(record)
    trials = []
    for file in sorted(pathlib.Path(folder).rglob("*.trial.json")):
        trial = json.loads(file.read_text(encoding="utf-8"))
        sent = requests[f"{trial['task']}.{trial['trial']}"]
        trial["passed"] = not trial["problems"]
        # The provider's fault, not the model's: it says nothing about how good the model is.
        trial["unanswered"] = not trial["passed"] and not trial["completed"] and (not sent or sent[-1]["error"])
        trial["tokens_in"] = sum((r["usage"] or {}).get("prompt_tokens") or 0 for r in sent)
        trial["tokens_out"] = sum((r["usage"] or {}).get("completion_tokens") or 0 for r in sent)
        trial["answer_seconds"] = [r["seconds"] for r in sent if not r["error"]]
        trials.append(trial)
    return trials


def interval(passed, count):
    """95 % Wilson interval: the range the true rate is most likely in."""
    if not count:
        return 0.0, 1.0
    z = 1.96
    rate = passed / count
    middle = (rate + z * z / (2 * count)) / (1 + z * z / count)
    half = z * math.sqrt(rate * (1 - rate) / count + z * z / (4 * count * count)) / (1 + z * z / count)
    return max(0.0, middle - half), min(1.0, middle + half)


def summarize(trials):
    counted = [t for t in trials if not t["unanswered"]]
    passed = sum(t["passed"] for t in counted)
    low, high = interval(passed, len(counted))
    tasks = defaultdict(list)
    for trial in counted:
        tasks[trial["task"]].append(trial)
    seconds = [s for t in counted for s in t["answer_seconds"]]
    return {
        "trials": len(trials),
        "unanswered": len(trials) - len(counted),
        "counted": len(counted),
        "passed": passed,
        "rate": passed / len(counted) if counted else None,
        "low": low,
        "high": high,
        "tasks": len(tasks),
        "always_passed": sum(all(t["passed"] for t in group) for group in tasks.values()),
        "false_done": sum(t["completed"] and not t["passed"] for t in counted),
        "answer_seconds": statistics.median(seconds) if seconds else None,
        "requests": sum(len(t["answer_seconds"]) for t in trials),
        "tokens_in": sum(t["tokens_in"] for t in trials),
        "tokens_out": sum(t["tokens_out"] for t in trials),
    }


def cell(text):
    return " ".join(str(text).split()).replace("|", "\\|").replace("<", "&lt;").replace("`", "'")


def markdown(trials, total, model):
    lines = [f"## Phone tasks with {cell(model)}", ""]
    if total["counted"]:
        lines += [
            f"**{total['passed']} of {total['counted']} trials passed ({total['rate']:.0%}).** "
            f"With this few trials the true rate is probably between {total['low']:.0%} and {total['high']:.0%}.",
            "",
            f"- Tasks that passed every time: {total['always_passed']} of {total['tasks']}",
            f"- Said \"done\" although it was wrong: {total['false_done']}",
        ]
    if total["unanswered"]:
        lines.append(f"- Not counted, because the provider did not answer: {total['unanswered']}")
    if total["answer_seconds"] is not None:
        lines.append(f"- Typical time for one answer: {total['answer_seconds']:.1f} s")
    lines.append(f"- Used: {total['requests']} requests, {total['tokens_in']:,} tokens in, {total['tokens_out']:,} out")
    lines += ["", "| Task | Passed | Steps | Seconds | What went wrong |", "| --- | --- | --- | --- | --- |"]
    groups = defaultdict(list)
    for trial in trials:
        groups[trial["task"]].append(trial)
    for task, group in sorted(groups.items(), key=lambda g: (sum(t["passed"] for t in g[1]) / len(g[1]), g[0])):
        counted = [t for t in group if not t["unanswered"]]
        wrong = [f"#{t['trial']}: {', '.join(t['problems'])} (\"{t['summary'][:120]}\")" for t in counted if not t["passed"]]
        wrong += [f"#{t['trial']}: no answer from the provider" for t in group if t["unanswered"]]
        steps = statistics.median(t["steps"] for t in group)
        seconds = statistics.median(t["seconds"] for t in group)
        passed = f"{sum(t['passed'] for t in counted)}/{len(counted)}"
        lines.append(f"| {cell(task)} | {passed} | {steps:g} | {seconds:g} | {'<br>'.join(cell(w) for w in wrong)} |")
    return "\n".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument("results")
    parser.add_argument("log")
    parser.add_argument("--model", default="the task model")
    parser.add_argument("--json")
    options = parser.parse_args()
    trials = load(options.results, options.log)
    if not trials:
        sys.exit("There are no trial results")
    total = summarize(trials)
    print(markdown(trials, total, options.model))
    if options.json:
        pathlib.Path(options.json).write_text(json.dumps({"total": total, "trials": trials}, indent=1), encoding="utf-8")
    if total["unanswered"] > MAX_UNANSWERED * total["trials"]:
        sys.exit("Too many trials got no answer from the provider, so the result means little")


if __name__ == "__main__":
    main()
