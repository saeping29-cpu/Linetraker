"""Offline approximate image pipeline for labeled held-out clips.
Uses FFmpeg + scipy, not Android OpenCV. Original pixels and labels remain local.
Usage: python prepare_temporal_replay.py video labels kind > /tmp/replay.bin
"""
import json,sys,subprocess,struct
import numpy as np
from scipy.ndimage import gaussian_filter, maximum_filter
video, labels, kind=sys.argv[1:4]
W,H=152,275
rows=json.load(open(labels))['labels']
by={a['frame']:a for a in rows}
bound=0 if len(sys.argv)>4 and sys.argv[4]=='--all' else (62 if kind=='land' else 47)
vf='crop=152:275:404:130,format=rgb24' if kind=='land' else 'scale=152:275:flags=bilinear,format=rgb24'
proc=subprocess.Popen(['ffmpeg','-v','error','-i',video,'-vf',vf+',setpts=N','-fps_mode','passthrough','-f','rawvideo','-pix_fmt','rgb24','pipe:1'],stdout=subprocess.PIPE)
past=None;out=sys.stdout.buffer;i=0
def peaks(values,threshold,n):
    ids=np.flatnonzero((values==maximum_filter(values,size=3))&(values>threshold))
    flat=values.ravel()
    ids=ids[np.argsort(-flat[ids],kind='stable')]
    keep=set(ids[:n]);counts={}
    for at in ids:
        y,x=divmod(int(at),W);tile=(y//46,x//38)
        v=counts.get(tile,0)
        if v<3:keep.add(at)
        counts[tile]=v+1
    return keep
while True:
    b=proc.stdout.read(W*H*3)
    if len(b)!=W*H*3:break
    a=by.get(i);i+=1
    if not a or a['time_s']<bound-.3:continue
    rgb=np.frombuffer(b,np.uint8).reshape(H,W,3)
    g=np.round(np.sum(rgb*np.array([.299,.587,.114]),axis=2)).astype(np.float32)
    base=gaussian_filter(g,.6)
    dog=np.maximum.reduce([base-gaussian_filter(base,s) for s in (1.3,2.5,5,9)])
    motion=np.zeros_like(g) if past is None else gaussian_filter(np.maximum(0,g-past),.6)
    ids=peaks(dog,1.5,130)
    if past is not None:ids|=peaks(motion*np.clip(dog/5,0,1),2,80)
    past=g
    mx=rgb.max(axis=2).astype(np.float32);mn=rgb.min(axis=2)
    sat=np.round(255*(mx-mn)/np.maximum(mx,1)).astype(np.uint8)
    hsv=np.zeros((H,W,3),np.uint8);hsv[:,:,1]=sat
    x=y=float('nan')
    if a['visible'] and a['x'] is not None:
        x,y=a['x']*W,a['y']*H
        if kind=='land':x,y=a['x']*960-404,a['y']*540-130
        if not(0<=x<W and 0<=y<H):x=y=float('nan')
    out.write(struct.pack('>qff?i',round(a['time_s']*1000),x,y,a['time_s']>=bound,len(ids)))
    for xy in sorted(ids):out.write(struct.pack('>i',int(xy)))
    for ar in (g,dog,motion):out.write(ar.astype('>f4').tobytes())
    out.write(hsv.tobytes())
proc.wait()
