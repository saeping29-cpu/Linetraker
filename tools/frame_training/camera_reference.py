import os,json,cv2 as cv,numpy as np
from pathlib import Path
import sys
root=Path(os.environ.get('LT_DATA_DIR','upload'))
positive=[]
for key,v,l,bound in [('land','LineTracker_1797582102863.mp4','LineTracker_1797582102863_labels.json',62),('crop','1000010673.mp4','1000010634_labels.json',47)]:
 labels={a['frame']:a for a in json.load(open(root/l))['labels']}
 cap=cv.VideoCapture(str(root/v));i=0
 while True:
  ok,im=cap.read()
  if not ok:break
  a=labels.get(i);i+=1
  if not a or not a['visible'] or a['time_s']>=bound:continue
  if key=='land':
   if not (.42<=a['x']<=.58 and .24<=a['y']<=.75):continue
   im=im[130:405,404:556]
  else:im=cv.resize(im,(152,275))
  positive.append(cv.resize(im,(8,12),interpolation=cv.INTER_AREA).astype(np.float32).ravel())
A=np.stack(positive)
centers=[A[0]];mins=np.abs(A-centers[0]).mean(1)
for i in range(23):
 c=A[mins.argmax()];centers.append(c);mins=np.minimum(mins,np.abs(A-c).mean(1))
np.stack(centers).astype(np.uint8).tofile(sys.argv[1])
