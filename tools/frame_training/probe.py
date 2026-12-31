import os
import cv2 as cv,numpy as np,json,sys,time
from pathlib import Path
cv.setNumThreads(1)
ROOT=Path(os.environ.get('LT_DATA_DIR','upload'))
W,H=152,275
def peak(score,threshold,window=3):
 ys,xs=np.where((score==cv.dilate(score,np.ones((window,window),np.uint8)))&(score>threshold))
 return np.column_stack((xs,ys)),score[ys,xs]
def proposals(g,prev):
 b=cv.GaussianBlur(g,(0,0),.6)
 dog=np.maximum.reduce([b-cv.GaussianBlur(b,(0,0),s) for s in (1.3,2.5,5,9)])
 motion=np.zeros_like(g) if prev is None else cv.GaussianBlur(np.maximum(g-prev,0),(0,0),.6)
 m=motion*np.clip(dog/5,0,1)
 # Spatial budget gives smaller, distant balls a chance even under a bright scoreboard.
 allp=[]
 for s,th,n in [(dog,1.5,130),(m,2,80)]:
  pp,ss=peak(s,th)
  order=np.argsort(-ss,kind='stable')
  allp.extend(pp[order[:n]].tolist())
  for y in range(0,H,46):
   for x in range(0,W,38):
    ids=order[(pp[order,0]>=x)&(pp[order,0]<x+38)&(pp[order,1]>=y)&(pp[order,1]<y+46)]
    allp.extend(pp[ids[:3]].tolist())
 p=np.unique(np.array(allp,dtype=np.int32),axis=0)
 return p,dog,motion
def features(im,g,prev,prev2,p,dog,motion):
 x,y=p.T
 def sample(ar,spacing=2,half=4):
  offset=np.arange(-half,half+1)*spacing
  return ar[np.clip(y[:,None,None]+offset[None,:,None],0,H-1),np.clip(x[:,None,None]+offset[None,None,:],0,W-1)].reshape(len(p),-1)
 a=sample(g)/255
 med=np.median(a,axis=1)
 sd=np.maximum(np.std(a,axis=1),.03)
 norm=(a-med[:,None])/sd[:,None]
 small=sample(g,1,2)/255.
 hsv=cv.cvtColor(im,cv.COLOR_BGR2HSV)
 sat=sample(hsv[:,:,1],2,2)/255.
 temporal=[]
 for old in [prev,prev2]:
  temporal.append(np.zeros_like(a) if old is None else (sample(g-old)/255.))
 ctx=sample(g,7,3)/255.
 return np.column_stack([norm, a, small, sat, ctx, *temporal, 
     dog[y,x]/255,motion[y,x]/255, x/W,y/H]).astype(np.float32)
def extract(key,video,label):
 lab=json.load(open(ROOT/label)); labels={l['frame']:l for l in lab['labels']}
 cap=cv.VideoCapture(str(ROOT/video)); prev=prev2=None; prevt=None
 rows=[]; X=[]; n=0; pos=0; candhit=0; t0=time.monotonic()
 while True:
  ok,im=cap.read()
  if not ok:break
  l=labels.get(n); idx=n;n+=1
  if im.shape[:2]==(540,960): im=im[130:405,404:556].copy(); full=True
  else: im=cv.resize(im,(W,H));full=False
  g=cv.cvtColor(im,cv.COLOR_BGR2GRAY).astype(np.float32)
  if l is None:prev2,prev=prev,g;continue
  t=l['time_s']; 
  if prevt is not None and t-prevt>.5:prev=prev2=None
  if l['state']=='unknown':prev2,prev=prev,g;prevt=t;continue
  visible=l['visible']; gt=None
  if visible:
   xx,yy=l['x'],l['y']
   if full: xx=(xx*960-404)/152; yy=(yy*540-130)/275
   if 0<=xx<1 and 0<=yy<1:gt=np.array([xx*W,yy*H])
   else:prev2,prev=prev,g;prevt=t;continue
  p,dog,motion=proposals(g,prev)
  if gt is not None:
   pos+=1; d=np.linalg.norm(p-gt,axis=1);candhit+=int(d.min()<=6)
  else:d=np.full(len(p),999.)
  feat=features(im,g,prev,prev2,p,dog,motion)
  X.append(feat);rows.append((idx,t,gt,p,d))
  prev2,prev=prev,g;prevt=t
  if n%250==0:print(key,n,'pos',pos,'hit',candhit,'s',round(time.monotonic()-t0,1),flush=True)
 cap.release()
 import pickle
 with open((os.environ.get('LT_WORK_DIR','frame_training_output')+'/')+key+'.pkl','wb') as f:pickle.dump((np.concatenate(X),rows),f,protocol=5)
 print(key,'done',n,pos,candhit,time.monotonic()-t0,flush=True)
if __name__=='__main__':
 key=sys.argv[1]
 if key=='land':extract(key,'LineTracker_1797582102863.mp4','LineTracker_1797582102863_labels.json')
 else:extract(key,'1000010673.mp4','1000010634_labels.json')
