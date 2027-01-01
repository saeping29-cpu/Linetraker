#!/usr/bin/env python3
"""Compare two RecordedForecastReplay outputs against crossings interpolated from the same log.
This measures agreement with logged detections, not game outcomes or detector accuracy."""
import argparse,json,statistics

p=argparse.ArgumentParser()
p.add_argument("log");p.add_argument("old");p.add_argument("new")
a=p.parse_args()
target=(.60-.24)/.51*275
rows=[json.loads(s) for s in open(a.log,encoding="utf-8") if s.strip()]
cross=[];prev=None
for r in rows:
    if r.get("scene_change"):prev=None
    if r.get("x") is None or r.get("predicted"):continue
    t=round(r["t_ms"]);x=r["x"]*152;y=r["y"]*275
    if prev:
        t0,x0,y0=prev;dt=t-t0
        if 0<dt<=90 and y0<target<=y and 0<y-y0<=3.6*dt+10:
            f=(target-y0)/(y-y0)
            cross.append((t0+f*dt,x0+f*(x-x0)))
    prev=(t,x,y)

def read(path):
    out=[]
    for line in open(path):
        t,c,x,call=line.strip().split("\t")
        out.append((int(t),int(c),float(x),call))
    return out

def errors(pred):
    out={}
    for i,(cross_t,cross_x) in enumerate(cross):
        candidates=[p for p in pred if 20<=cross_t-p[0]<=120]
        if candidates:
            # Compare the latest available prediction at or before the 70 ms lead point.
            p=min(candidates,key=lambda p:abs((cross_t-p[0])-70))
            out[i]=(abs(p[1]-cross_t),abs(p[2]-cross_x),p[3])
    return out
old,new=errors(read(a.old)),errors(read(a.new))
shared=sorted(old.keys()&new.keys())
print(f"Observed crossings: {len(cross)}; comparable forecasts: {len(shared)}")
for name,values in (("v11",old),("v12",new)):
    if shared:
        print(f"{name}: available={len(values)}, shared time MAE={statistics.mean(values[i][0] for i in shared):.1f}ms, "
              f"shared x MAE={statistics.mean(values[i][1] for i in shared):.1f} grid units")
    else: print(f"{name}: available={len(values)}")
print("Crossings and coordinates are inferred from prior detector logs, not independently labeled game truth.")
