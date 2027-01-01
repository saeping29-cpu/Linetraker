"""Make low-weight, video-verified pseudo-label patches from a paired ROI JSONL.
Usage: python prepare_multivideo.py VIDEO LOG OFFSET_MS EXCLUDED_SEGMENTS OUT
EXCLUDED_SEGMENTS is a comma-separated list of visually rejected segment indices.
Video and logs remain private. Indices follow the chronological segmentation below.
"""
import json,sys,subprocess
import numpy as np
from scipy.ndimage import gaussian_filter,maximum_filter
video,log,offset,excluded,out=sys.argv[1:]
offset=float(offset); excluded=set(map(int,excluded.split(','))) if excluded else set()
W,H=152,275
rows=[json.loads(s) for s in open(log) if s.strip()]
rows=[r for r in rows if r.get('x') is not None and r.get('y') is not None and not r.get('predicted')]
segments=[];cur=[]
def finish():
    if len(cur)>=3 and cur[-1][2]-cur[0][2]>12:segments.append(cur.copy())
for r in rows:
    t=r['t_ms']-r.get('capture_to_record_ms',0);x=r['x']*W;y=r['y']*H
    if cur and (t-cur[-1][0]>140 or t<=cur[-1][0] or abs(x-cur[-1][1])>30 or y<cur[-1][2]-7):
        finish();cur=[]
    cur.append((t,x,y))
finish()
times=np.array([float(f['best_effort_timestamp_time'])*1000 for f in json.loads(subprocess.check_output(
    ['ffprobe','-v','quiet','-select_streams','v:0','-show_entries','frame=best_effort_timestamp_time','-of','json',video]))['frames']])
wanted={}
for si,seg in enumerate(segments):
    if si in excluded:continue
    for t,x,y in seg:
        k=int(np.argmin(abs(times-(t+offset))))
        if abs(times[k]-(t+offset))<=35 and 8<=x<W-8 and 8<=y<H-8:
            wanted[k]=(x,y)
p=subprocess.Popen(['ffmpeg','-v','error','-i',video,'-vf','scale=152:275:flags=bilinear,format=rgb24,setpts=N',
                    '-fps_mode','passthrough','-f','rawvideo','-pix_fmt','rgb24','pipe:1'],stdout=subprocess.PIPE)
xs=[];ys=[];frames=[];weights=[];rng=np.random.default_rng(4127);idx=0;prev=prev2=None;last=-1;accepted=0
def patch(stack,x,y):
    xx=np.clip(np.arange(x-4,x+5),0,W-1);yy=np.clip(np.arange(y-4,y+5),0,H-1)
    a=stack[:,yy[:,None],xx[None,:]].astype(np.float32)
    return np.clip((a-a[0].mean())/64,-3,3).reshape(-1)
def add(stack,x,y,label):
    xs.append(patch(stack,x,y));ys.append(label);frames.append(idx);weights.append(.25)
while True:
    raw=p.stdout.read(W*H*3)
    if len(raw)!=W*H*3:break
    rgb=np.frombuffer(raw,np.uint8).reshape(H,W,3)
    g=np.rint(rgb[:,:,0]*.299+rgb[:,:,1]*.587+rgb[:,:,2]*.114).astype(np.float32)
    if idx>=len(times) or last<0 or times[idx]-last>150:prev=prev2=None
    if idx in wanted and prev is not None and prev2 is not None:
        x,y=wanted[idx];x=int(round(x));y=int(round(y))
        base=gaussian_filter(g,.6)
        dog=np.maximum.reduce([base-gaussian_filter(base,s) for s in (1.3,2.5,5,9)])
        # Require a bright local feature near the logged observation.
        crop=dog[y-2:y+3,x-2:x+3];dy,dx=np.unravel_index(np.argmax(crop),crop.shape)
        px,py=x+dx-2,y+dy-2
        motion=np.maximum(0,g-prev)
        if dog[py,px]>=12 and np.max(motion[max(0,py-3):py+4,max(0,px-3):px+4])>=6:
            accepted+=1;stack=np.stack((g,prev,prev2))
            for ax,ay in [(0,0),(-1,0),(1,0),(0,-1),(0,1)]:add(stack,px+ax,py+ay,1)
            strength=np.maximum(dog,0)*(.5+np.minimum(motion/25,1))
            peaks=np.argwhere((strength==maximum_filter(strength,size=3))&(strength>1.5))
            if len(peaks):
                order=np.argsort(-strength[peaks[:,0],peaks[:,1]],kind='stable')[:50]
                peaks=peaks[order]
                if len(peaks)>12:peaks=peaks[rng.choice(len(peaks),12,replace=False)]
                for ny,nx in peaks:
                    if (nx-px)**2+(ny-py)**2>=100:add(stack,int(nx),int(ny),0)
            for ax,ay in [(10,0),(-10,0),(0,10),(0,-10)]:
                if 0<=px+ax<W and 0<=py+ay<H:add(stack,px+ax,py+ay,0)
    prev2,prev=prev,g
    last=times[idx] if idx<len(times) else -1;idx+=1
p.wait()
np.savez_compressed(out,x=np.asarray(xs,dtype=np.float32).reshape(-1,243),y=np.asarray(ys,dtype=np.float32),
                    frame=np.asarray(frames),weight=np.asarray(weights,dtype=np.float32))
print('segments',len(segments),'requested_frames',len(wanted),'accepted_frames',accepted,'patches',len(ys))
