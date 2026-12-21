#!/usr/bin/env python3
"""Turns saved runs into the table in docs/eval.md:  tools/report.py docs/runs/A.json [B.json ...]"""
import json, statistics, sys

rows = [r for f in sys.argv[1:] for r in json.load(open(f))]
ids = sorted({r["id"] for r in rows})
cell = lambda r: "|".join([" pass " if r["passed"] else " **fail** ", f" {len(r['steps'])} ", f" {r['calls']} ", f" {r['first'] / 1000:.1f} " if r["first"] >= 0 else " none ", f" {r['total'] / 1000:.1f} "])
print("| # | Task | Run 1 | Steps | AI | First | Total | Run 2 | Steps | AI | First | Total |\n|---|---|---|---|---|---|---|---|---|---|---|---|")
for i in ids:
    one = [r for r in rows if r["id"] == i]
    pair = [next((r for r in one if r["run"] == n), None) for n in (1, 2)]
    print(f"| {i} | {one[0]['task']} |" + "|".join(cell(r) if r else " | | | | " for r in pair) + "|")
for n in (1, 2):
    some = [r for r in rows if r["run"] == n]
    if not some: continue
    first = [r["first"] / 1000 for r in some if r["first"] >= 0]
    print(f"\nRun {n}: {sum(r['passed'] for r in some)} of {len(some)} passed, {sum(r['calls'] for r in some)} AI requests, "
          f"median first action {statistics.median(first):.2f} s over {len(first)} tasks that act, median total {statistics.median(r['total'] / 1000 for r in some):.2f} s")
