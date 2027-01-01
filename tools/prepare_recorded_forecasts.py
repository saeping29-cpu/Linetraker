#!/usr/bin/env python3
"""Convert a tracking JSONL to the TSV input for RecordedForecastReplay."""
import json,sys
with open(sys.argv[1],encoding="utf-8") as src:
    for line in src:
        if not line.strip(): continue
        r=json.loads(line)
        x,y=r.get("x"),r.get("y")
        if r.get("predicted"): x=y=None
        print(round(r["t_ms"]),"" if x is None else x*152,
              "" if y is None else y*275,int(bool(r.get("scene_change"))),sep="\t")
