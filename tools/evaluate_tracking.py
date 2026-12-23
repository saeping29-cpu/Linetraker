#!/usr/bin/env python3
"""Annotate ROI video frames and score LineTracker JSONL logs.
Install: python -m pip install opencv-python
"""
import argparse
import bisect
import json
import math
import subprocess
from pathlib import Path

def timestamps(video):
    raw = subprocess.check_output([
        "ffprobe", "-v", "error", "-select_streams", "v:0",
        "-show_entries", "frame=best_effort_timestamp_time", "-of", "json", str(video)
    ], text=True)
    values = [float(f["best_effort_timestamp_time"]) * 1000
              for f in json.loads(raw)["frames"] if "best_effort_timestamp_time" in f]
    if not values:
        raise ValueError("영상 타임스탬프를 읽을 수 없습니다.")
    return [v - values[0] for v in values]

def annotate(args):
    import cv2
    video = cv2.VideoCapture(str(args.video))
    times = timestamps(args.video)
    labels = {}
    if args.labels.exists():
        labels = json.loads(args.labels.read_text(encoding="utf-8")).get("labels", {})
    n = 0
    current = None
    def save():
        args.labels.write_text(json.dumps({"video": args.video.name, "labels": labels},
            ensure_ascii=False, indent=2), encoding="utf-8")
    def click(event, x, y, flags, param):
        nonlocal n, current
        if event == cv2.EVENT_LBUTTONDOWN and current is not None:
            h, w = current.shape[:2]
            if 0 <= x < w and 0 <= y < h:
                labels[str(n)] = {"t_ms": times[n], "state": "BALL", "x": x / w, "y": y / h}
                n = min(n + 1, len(times) - 1)
                save()
    cv2.namedWindow("annotation", cv2.WINDOW_AUTOSIZE)
    cv2.setMouseCallback("annotation", click)
    try:
        while n < len(times):
            video.set(cv2.CAP_PROP_POS_FRAMES, n)
            ok, current = video.read()
            if not ok:
                break
            view = current.copy()
            entry = labels.get(str(n))
            if entry and entry.get("x") is not None:
                h, w = view.shape[:2]
                cv2.circle(view, (int(entry["x"] * w), int(entry["y"] * h)), 6, (0, 255, 0), 2)
            cv2.putText(view, f"Frame {n} / {len(times)-1}  {times[n]:.1f} ms",
                        (5, 18), cv2.FONT_HERSHEY_SIMPLEX, .45, (0,255,255), 1)
            cv2.putText(view, "click=ball  b=no ball  u=occluded  n=skip  p=prev  q=quit",
                        (5, 36), cv2.FONT_HERSHEY_SIMPLEX, .38, (255,255,255), 1)
            cv2.imshow("annotation", view)
            shown = n
            while True:
                key = cv2.waitKey(30) & 255
                if key != 255 or n != shown:
                    break
            if n != shown:
                continue
            if key == ord("q") or key == 27:
                break
            if key == ord("b"):
                labels[str(n)] = {"t_ms": times[n], "state": "NO_BALL", "x": None, "y": None}
                n = min(n + 1, len(times) - 1)
                save()
            elif key == ord("u"):
                labels[str(n)] = {"t_ms": times[n], "state": "OCCLUDED", "x": None, "y": None}
                n = min(n + 1, len(times) - 1)
                save()
            elif key == ord("n"):
                n = min(n + 1, len(times) - 1)
            elif key == ord("p"):
                n = max(0, n - 1)
            elif key == ord("s"):
                save()
    finally:
        save()
        video.release()
        cv2.destroyAllWindows()

def score(args):
    import cv2
    cap = cv2.VideoCapture(str(args.video))
    w, h = cap.get(cv2.CAP_PROP_FRAME_WIDTH), cap.get(cv2.CAP_PROP_FRAME_HEIGHT)
    cap.release()
    if not w or not h:
        raise ValueError("영상 크기를 읽을 수 없습니다.")
    labels = json.loads(args.labels.read_text(encoding="utf-8"))["labels"]
    rows = [json.loads(line) for line in args.log.read_text(encoding="utf-8").splitlines() if line.strip()]
    rows.sort(key=lambda r: r["t_ms"])
    ts = [r["t_ms"] for r in rows]
    tp = fp = fn = predicted = unmatched = negative = occluded = 0
    no_proposal = rejected = unselected = 0
    errors = []
    for label in labels.values():
        t = label["t_ms"]
        i = bisect.bisect_left(ts, t)
        choices = [j for j in (i-1, i) if 0 <= j < len(rows)]
        if not choices:
            unmatched += 1
            continue
        j = min(choices, key=lambda k: abs(ts[k] - t))
        if abs(ts[j] - t) > args.tolerance_ms:
            unmatched += 1
            continue
        row = rows[j]
        state = label.get("state")
        truth = label.get("x") is not None and state != "OCCLUDED"
        detected = row.get("x") is not None
        if row.get("predicted", False) and detected:
            predicted += 1
            detected = False
        if state == "OCCLUDED":
            occluded += 1
            if detected:
                unselected += 1
            continue
        if not truth:
            negative += 1
            if detected:
                fp += 1
        elif not detected:
            fn += 1
            proposals = int(row.get("bright_components", 0)) + int(row.get("local_peak_components", 0))
            if proposals == 0:
                no_proposal += 1
            elif int(row.get("candidates", 0)) == 0:
                rejected += 1
            else:
                unselected += 1
        else:
            distance = math.hypot((row["x"] - label["x"]) * w, (row["y"] - label["y"]) * h)
            errors.append(distance)
            if distance <= args.radius_px:
                tp += 1
            else:
                fp += 1
                fn += 1
    precision = tp / (tp + fp) if tp + fp else None
    recall = tp / (tp + fn) if tp + fn else None
    print(json.dumps({"TP": tp, "FP": fp, "FN": fn, "negative_labels": negative,
        "occluded_labels": occluded, "visible_ball_no_candidate_proposal": no_proposal,
        "visible_ball_candidates_all_rejected": rejected, "visible_ball_candidate_not_selected": unselected,
        "prediction_only": predicted, "unmatched_labels": unmatched,
        "precision": precision, "recall": recall,
        "mean_error_px_on_detected_positive_pairs": sum(errors)/len(errors) if errors else None},
        ensure_ascii=False, indent=2))

def main():
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest="command", required=True)
    a = sub.add_parser("annotate")
    a.add_argument("video", type=Path); a.add_argument("labels", type=Path)
    a.set_defaults(func=annotate)
    s = sub.add_parser("score")
    s.add_argument("video", type=Path); s.add_argument("labels", type=Path); s.add_argument("log", type=Path)
    s.add_argument("--radius-px", type=float, default=8)
    s.add_argument("--tolerance-ms", type=float, default=40)
    s.set_defaults(func=score)
    args = p.parse_args()
    args.func(args)

if __name__ == "__main__":
    main()
