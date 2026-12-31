#!/usr/bin/env python3
"""Convert verified template labels to calibration CSV. Unknown pitches are excluded."""
import argparse
import csv
import json
from pathlib import Path

p = argparse.ArgumentParser()
p.add_argument("inputs", nargs="+")
p.add_argument("--output", required=True)
a = p.parse_args()
seen = set()
rows = []
for name in a.inputs:
    with Path(name).open(encoding="utf-8-sig") as f:
        for line in f:
            row = json.loads(line)
            if row.get("label_source") != "user_calibrated_result_template":
                continue
            label, c = row.get("actual_strike"), row.get("calibration", {})
            if label not in (0, 1) or not 65 <= c.get("eta_ms", -1) <= 95:
                continue
            key = (row["session_id"], row["pitch_id"])
            if key in seen:
                continue
            seen.add(key)
            rows.append((*key, c["raw_probability"], c["eta_ms"], label))
with Path(a.output).open("x", newline="", encoding="utf-8") as f:
    writer = csv.writer(f)
    writer.writerow(["session_id", "pitch_id", "raw_probability", "eta_ms", "actual_strike"])
    writer.writerows(rows)
print(f"Exported {len(rows)} labeled pitches from {len({r[0] for r in rows})} sessions.")
