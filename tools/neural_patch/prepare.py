"""Build private patch samples from user-labeled video. No video is exported."""
import json, subprocess, sys
import numpy as np
from scipy.ndimage import gaussian_filter, maximum_filter

video,labels,kind,out=sys.argv[1:]
W,H=152,275
rows={r['frame']:r for r in json.load(open(labels))['labels']}
vf='crop=152:275:404:130,format=rgb24' if kind=='land' else 'scale=152:275:flags=bilinear,format=rgb24'
proc=subprocess.Popen(['ffmpeg','-v','error','-i',video,'-vf',vf+',setpts=N','-fps_mode','passthrough','-f','rawvideo','-pix_fmt','rgb24','pipe:1'],stdout=subprocess.PIPE)
rng=np.random.default_rng(4127)
patches=[];ys=[];frames=[]
previous=older=None;last=None;index=0
def patch(stack,x,y):
    xx=np.clip(np.arange(x-4,x+5),0,W-1);yy=np.clip(np.arange(y-4,y+5),0,H-1)
    a=stack[:,yy[:,None],xx[None,:]].astype(np.float32)
    return np.clip((a-a[0].mean())/64,-3,3).reshape(-1)
while True:
    raw=proc.stdout.read(W*H*3)
    if len(raw)!=W*H*3:break
    row=rows.get(index);index+=1
    rgb=np.frombuffer(raw,np.uint8).reshape(H,W,3)
    gray=np.rint(rgb[:,:,0]*.299+rgb[:,:,1]*.587+rgb[:,:,2]*.114).astype(np.float32)
    t=round(row['time_s']*1000) if row else None
    if t is None or last is None or t<=last or t-last>500:previous=older=None
    if row and previous is not None and older is not None and row['state']!='unknown':
        if row['state']=='visible' and row['x'] is not None:
            x,y=(row['x']*960-404,row['y']*540-130) if kind=='land' else (row['x']*W,row['y']*H)
            valid=4<=x<W-4 and 4<=y<H-4
        else:x=y=-100;valid=False
        if valid or (row['state']=='absent' and index%3==0):
            stack=np.stack((gray,previous,older))
            if valid:
                for dy,dx in [(0,0),(-1,0),(1,0),(0,-1),(0,1),(-1,-1),(1,1)]:
                    patches.append(patch(stack,int(round(x))+dx,int(round(y))+dy));ys.append(1);frames.append(index-1)
            base=gaussian_filter(gray,.6)
            dog=np.maximum.reduce([base-gaussian_filter(base,s) for s in (1.3,2.5,5,9)])
            motion=np.maximum(0,gray-previous)
            strength=np.maximum(dog,0)*(0.5+np.minimum(motion/25,1))
            peaks=np.argwhere((strength==maximum_filter(strength,size=3))&(strength>1.5))
            if len(peaks):
                order=np.argsort(-strength[peaks[:,0],peaks[:,1]],kind='stable')[:50]
                peaks=peaks[order]
                if len(peaks)>12:peaks=peaks[rng.choice(len(peaks),12,replace=False)]
                for py,px in peaks:
                    if valid and (px-x)**2+(py-y)**2<25:continue
                    patches.append(patch(stack,int(px),int(py)));ys.append(0);frames.append(index-1)
            # Hard nearby negatives teach localization.
            if valid:
                for dx,dy in [(6,0),(-6,0),(0,6),(0,-6)]:
                    px,py=int(round(x))+dx,int(round(y))+dy
                    if 0<=px<W and 0<=py<H:
                        patches.append(patch(stack,px,py));ys.append(0);frames.append(index-1)
    older,previous=previous,gray;last=t
proc.wait()
np.savez_compressed(out,x=np.asarray(patches,dtype=np.float32),y=np.asarray(ys,np.float32),frame=np.asarray(frames))
print(out,len(ys),'positive',sum(ys))
