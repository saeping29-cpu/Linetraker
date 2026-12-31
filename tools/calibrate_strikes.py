#!/usr/bin/env python3
"""Fit an optional calibration file from independently labeled game sessions.
CSV columns: session_id,pitch_id,raw_probability,eta_ms,actual_strike
One row per pitch, using the first calibration_sample event (65–95 ms).
Requires numpy and scikit-learn. Output is never created if checks fail.
"""
import argparse
import csv
import math
import random
from pathlib import Path

import numpy as np
from sklearn.linear_model import LogisticRegression


def wilson_lower(correct, total):
    if not total:
        return 0.0
    z = 1.96
    p = correct / total
    return (p + z*z/(2*total) - z*math.sqrt(p*(1-p)/total + z*z/(4*total*total))) / (1+z*z/total)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("csv")
    parser.add_argument("--output", required=True)
    args = parser.parse_args()
    rows = []
    seen = set()
    with open(args.csv, newline="", encoding="utf-8-sig") as stream:
        for row in csv.DictReader(stream):
            key = (row["session_id"], row["pitch_id"])
            if key in seen or not all(key):
                raise ValueError("Missing or duplicate session/pitch")
            seen.add(key)
            p, eta = float(row["raw_probability"]), float(row["eta_ms"])
            y = int(row["actual_strike"])
            if not (math.isfinite(p) and 0 <= p <= 1 and 65 <= eta <= 95 and y in (0, 1)):
                raise ValueError("Invalid probability, ETA or label")
            rows.append((key[0], p, y))
    sessions = sorted({r[0] for r in rows})
    if len(sessions) < 5:
        raise SystemExit("Need at least 5 independent sessions.")
    random.Random(37).shuffle(sessions)
    n = max(1, len(sessions)//5)
    test_ids, val_ids = set(sessions[:n]), set(sessions[n:2*n])

    def split(ids, invert=False):
        selected = [r for r in rows if (r[0] in ids) != invert]
        if not selected:
            raise SystemExit("Empty split.")
        p = np.clip([r[1] for r in selected], 1e-6, 1-1e-6)
        x = np.log(p/(1-p)).reshape(-1, 1)
        y = np.array([r[2] for r in selected])
        if len(set(y)) < 2:
            raise SystemExit("Each split needs both labels.")
        return x, y

    x, y = split(test_ids | val_ids, invert=True)
    xv, yv = split(val_ids)
    xt, yt = split(test_ids)
    model = LogisticRegression(C=10, max_iter=1000).fit(x, y)
    slope, intercept = float(model.coef_[0, 0]), float(model.intercept_[0])
    if not (0 < slope <= 100 and abs(intercept) <= 100):
        raise SystemExit("Unusable calibration slope.")
    pv = model.predict_proba(xv)[:, 1]
    candidates = []
    for threshold in np.arange(.50, .995, .005):
        chosen = pv >= threshold
        count = int(chosen.sum())
        if count >= 40 and wilson_lower(int(yv[chosen].sum()), count) >= .90:
            candidates.append(float(threshold))
    if not candidates:
        raise SystemExit("Validation does not support the requested precision.")
    threshold = min(candidates)
    pt = model.predict_proba(xt)[:, 1]
    chosen = pt >= threshold
    count = int(chosen.sum())
    correct = int(yt[chosen].sum())
    lower = wilson_lower(correct, count)
    print(f"Test accepted={count}, correct={correct}, Wilson lower={lower:.3f}, Brier={np.mean((pt-yt)**2):.3f}")
    if count < 40 or lower < .90:
        raise SystemExit("Held-out test failed. No calibration file written.")
    out = Path(args.output)
    with out.open("x", encoding="utf-8") as stream:
        stream.write(f"version=1\nslope={slope:.12g}\nintercept={intercept:.12g}\nthreshold={threshold:.12g}\n")
    print(f"Saved {out}")


if __name__ == "__main__":
    main()
