#!/usr/bin/env python3
"""Summarize observed scheduler and gesture times from SwingTiming JSONL.
Gesture completion is an Android callback, not the game's hit time."""
import argparse, collections, json, re, statistics

def numbers(rows, event, key):
    values=[]
    for r in rows:
        if r.get("event")!=event: continue
        if key in r and isinstance(r[key],(int,float)): values.append(float(r[key])); continue
        m=re.search(r"(?:^|;\s*)"+re.escape(key)+r"=(-?\d+(?:\.\d+)?)",r.get("detail",""))
        if m: values.append(float(m.group(1)))
    return values

def describe(name, values):
    if not values: print(f"{name}: no samples"); return
    values.sort()
    print(f"{name}: n={len(values)} median={statistics.median(values):.1f}ms p95={values[min(len(values)-1, int(.95*(len(values)-1)))]:.1f}ms")

def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("jsonl")
    args=parser.parse_args()
    with open(args.jsonl,encoding="utf-8") as f: rows=[json.loads(line) for line in f if line.strip()]
    print("events:",dict(collections.Counter(r.get("event") for r in rows)))
    for event in ("dispatch","contact_dispatch"):
        describe(event+" frame age",numbers(rows,event,"frame_age_ms"))
        describe(event+" scheduler lateness",numbers(rows,event,"lateness_ms"))
    describe("gesture callback duration",numbers(rows,"gesture_completed","gesture_duration_ms"))
    describe("stale capture age",numbers(rows,"stale_frame","capture_to_decision_ms"))
    print("Game reaction delay and hit success require separately labeled game results.")
if __name__=="__main__": main()
