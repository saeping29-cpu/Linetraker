#!/usr/bin/env python3
import sys,struct,json,math,cv2 as cv,numpy as np
from pathlib import Path
cv.setNumThreads(1)
import argparse
parser=argparse.ArgumentParser(description="Train the landscape candidate gate")
parser.add_argument("--video", required=True)
parser.add_argument("--labels", required=True)
parser.add_argument("--forest", required=True, help="Full model .bin")
parser.add_argument("--out", required=True, help="Output gate .bin")
parser.add_argument("--train-before", type=int, default=390)
args=parser.parse_args()
model=Path(args.forest)
f=model.open('rb')
def unpack(fmt): return struct.unpack('>'+fmt,f.read(struct.calcsize('>'+fmt)))
assert f.read(4)==b'LBF1'
nt,nf=unpack('ii'); trees=[]
for _ in range(nt):
 n,=unpack('i'); a=np.array([unpack('iiidd') for j in range(n)])
 trees.append((a[:,0].astype(int),a[:,1].astype(int),a[:,2].astype(int),a[:,3],a[:,4]))
def predict(x):
 out=np.zeros(len(x))
 for l,r,ft,th,pr in trees:
  nodes=np.zeros(len(x),dtype=int)
  for step in range(20):
   active=l[nodes]!=-1
   if not active.any(): break
   idx=np.flatnonzero(active); n=nodes[idx]; nodes[idx]=np.where(x[idx,ft[n]]<=th[n],l[n],r[n])
  out+=pr[nodes]
 return out/len(trees)
def candidates(im,old=False):
 if old: x0,y0,x1,y1=360,145,610,445; reg=im[y0:y1,x0:x1]
 else: x0=y0=0;reg=im
 g=cv.cvtColor(reg,cv.COLOR_BGR2GRAY).astype('float32')
 base=cv.GaussianBlur(g,(0,0),.8)
 score=np.maximum.reduce([base-cv.GaussianBlur(base,(0,0),s) for s in (1.5,4.,8.)])
 yy,xx=np.where((score==cv.dilate(score,np.ones((5,5),np.uint8))) & (score>3))
 order=sorted(range(len(xx)),key=lambda i:(score[yy[i],xx[i]],yy[i],xx[i]),reverse=True)
 out=[]
 for i in order:
  p=(int(xx[i])+x0,int(yy[i])+y0)
  if all((p[0]-q[0])**2+(p[1]-q[1])**2>=16 for q in out): out.append(p)
  if len(out)>=75:break
 return out
def crop(im,x,y):
 return cv.resize(cv.cvtColor(cv.getRectSubPix(im,(17,17),(float(x),float(y))),cv.COLOR_BGR2GRAY),(31,31),interpolation=cv.INTER_LINEAR).astype('float32')/255
def feat(im,x,y,past):
 a=crop(im,x,y);sm=cv.resize(a,(9,9),interpolation=cv.INTER_AREA)
 norm=(sm-np.median(sm))/max(float(sm.std()),.03)
 grad=cv.resize(cv.magnitude(cv.Sobel(a,cv.CV_32F,1,0),cv.Sobel(a,cv.CV_32F,0,1)),(4,4),interpolation=cv.INTER_AREA)
 sat=cv.cvtColor(cv.getRectSubPix(im,(9,9),(float(x),float(y))),cv.COLOR_BGR2HSV)[:,:,1].mean()/255
 fs=[norm.ravel(),grad.ravel(),np.array([a.mean(),a.std(),a[12:19,12:19].mean(),a.max(),sat],np.float32)]
 for old in (past+[None,None])[:2]:
  if old is None:fs.append(np.zeros(50,np.float32));continue
  d=a-crop(old,x,y);fs.extend([cv.resize(d,(7,7),interpolation=cv.INTER_AREA).ravel(),np.array([np.abs(d).mean()],np.float32)])
 return np.concatenate(fs).astype('float32')

from sklearn.ensemble import ExtraTreesClassifier
labels={l["frame"]:l for l in json.load(open(args.labels, encoding="utf-8"))["labels"]}
cap=cv.VideoCapture(args.video)
if not cap.isOpened(): raise ValueError("Cannot open video")
hist=[]; X=[]; targets=[]; idx=0
while True:
    ok,im=cap.read()
    if not ok: break
    if im.shape[:2] != (540,960): raise ValueError("Expected 960x540")
    roi=im[130:405,404:556].copy()
    label=labels.get(idx)
    past=[a for a,t in hist if label and 0<label["time_s"]-t<=.5]
    if idx<args.train_before and label and label["state"] in ("visible","absent"):
        cs=candidates(roi)
        if cs:
            full=np.stack([feat(roi,x,y,past) for x,y in cs])
            X.append(full[:,list(range(81))+list(range(97,102))])
            targets.extend((predict(full)>=.53).astype(int))
    if label: hist=[(roi,label["time_s"])]+hist[:1]
    idx+=1
cap.release()
gate=ExtraTreesClassifier(n_estimators=24,max_depth=8,min_samples_leaf=4,
    class_weight="balanced",random_state=21,n_jobs=1)
gate.fit(np.concatenate(X),np.array(targets))
mapping=list(range(81))+list(range(97,102))
with open(args.out,"wb") as out:
    out.write(b"LBF1"+struct.pack(">ii",len(gate.estimators_),202))
    for estimator in gate.estimators_:
        tree=estimator.tree_
        out.write(struct.pack(">i",tree.node_count))
        for n in range(tree.node_count):
            v=tree.value[n,0]; prob=float(v[1]/v.sum()) if v.sum() else 0.
            feature=mapping[int(tree.feature[n])] if tree.feature[n]>=0 else -2
            out.write(struct.pack(">iiidd",int(tree.children_left[n]),
                int(tree.children_right[n]),feature,float(tree.threshold[n]),prob))
