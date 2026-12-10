"""Compare the command benchmark of a change (new) against main (old). Writes a Markdown report.
Exit code 1 if the change makes Jarvis understand commands worse. Usage: compare.py new.json [old.json] report.md"""
import json, sys, os

new = json.load(open(sys.argv[1]))
old = json.load(open(sys.argv[2])) if len(sys.argv) > 3 and os.path.exists(sys.argv[2]) else None
report = sys.argv[-1]

def row(name, key, unit, higher_better=True):
    n = new[key]
    if old is None:
        return f"| {name} | {n}{unit} | n/a | |"
    o = old[key]
    d = n - o
    good = (d > 0) == higher_better
    mark = "" if abs(d) < 1e-9 else ("better" if good else "worse")
    return f"| {name} | {n}{unit} | {o}{unit} | {d:+.2f}{unit} {mark} |"

lines = ["## Jarvis benchmark", "",
         "| Measure | This change | Main | Difference |", "|---|---|---|---|",
         row("Commands routed to the right skill", "routing_accuracy", "%"),
         row("Times, durations and names read correctly", "value_accuracy", "%"),
         row("Time to understand one command", "micros_per_command", " µs", higher_better=False),
         "", f"{new['cases']} test phrases in bench/commands.tsv."]
if new["misses"]:
    lines += ["", "<details><summary>Phrases still misunderstood</summary>", ""]
    lines += [f"- {m}" for m in new["misses"]] + ["", "</details>"]

failed = []
if old is not None:
    if new["routing_accuracy"] < old["routing_accuracy"]:
        failed.append("routing accuracy dropped")
    if new["value_accuracy"] < old["value_accuracy"]:
        failed.append("value accuracy dropped")
    # CI machines are noisy: only flag big slowdowns.
    if new["micros_per_command"] > old["micros_per_command"] * 1.5 + 5:
        failed.append("understanding got more than 50% slower")
lines += ["", "**Result: " + ("FAILED, " + "; ".join(failed) if failed else "passed") + "**"]
open(report, "w").write("\n".join(lines) + "\n")
print("\n".join(lines))
sys.exit(1 if failed else 0)
