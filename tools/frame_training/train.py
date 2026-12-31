import os
import pickle,numpy as np,time,sys
from sklearn.ensemble import ExtraTreesClassifier
R=np.random.default_rng(924)
rows=[];xx=[];off=0
for key,bound in [('land',62),('crop',47)]:
 X,rs=pickle.load(open((os.environ.get('LT_WORK_DIR','frame_training_output')+'/')+key+'.pkl','rb'))
 for i,t,gt,p,d in rs:
  n=len(p);rows.append((key,i,t,gt,p,d,slice(off,off+n),t<bound));off+=n
 xx.append(X)
X=np.concatenate(xx);del xx
# training split by full time windows. Sample negatives with more weight on positive frames.
pos=[];neg=[]
for k,i,t,g,p,d,sl,tr in rows:
 if not tr:continue
 idx=np.arange(sl.start,sl.stop)
 if g is not None:
  rad=6 if k=='crop' else 10
  cand=np.where(d<=rad)[0]
  if len(cand):
   # closest candidates; label tolerance accommodates annotation error.
   cand=cand[np.argsort(d[cand])[:3]]
   pos.extend(idx[cand])
  nn=idx[d>=max(rad+4,10)]
  neg.extend(R.choice(nn,min(35,len(nn)),replace=False))
 else:
  neg.extend(R.choice(idx,min(25,len(idx)),replace=False))
pos=np.array(pos);neg=np.array(neg);a=np.r_[pos,neg];y=np.r_[np.ones(len(pos)),np.zeros(len(neg))]
print('train',X.shape,len(pos),len(neg),flush=True)
f=ExtraTreesClassifier(n_estimators=100,max_depth=15,min_samples_leaf=2,max_features=.45,class_weight='balanced',n_jobs=7,random_state=18)
t0=time.monotonic();f.fit(X[a],y);print('fit',time.monotonic()-t0,flush=True)
testrows=[r for r in rows if not r[-1]]
allidx=np.concatenate([np.arange(r[6].start,r[6].stop) for r in testrows])
scores=f.predict_proba(X[allidx])[:,1];off=0
pred=[]
for r in testrows:
 n=len(r[4]);sc=scores[off:off+n];off+=n;pred.append((r,sc))
for key in ['land','crop','all']:
 for th in [.1,.2,.3,.4,.5,.6,.7,.8,.9]:
  tp=fp=fn=tn=wrong=0; positive=0;dist=[]
  for (k,i,t,g,p,d,sl,tr),sc in pred:
   if key!='all' and k!=key:continue
   best=sc.argmax();s=sc[best];hit=s>=th
   if g is not None:
    positive+=1
    if hit and d[best]<=6:tp+=1;dist.append(d[best])
    elif hit:wrong+=1;fn+=1;fp+=1
    else:fn+=1
   elif hit:fp+=1
   else:tn+=1
  print(key,th,'tp',tp,'pos',positive,'fp',fp,'wrong',wrong,'rec',round(tp/max(1,positive),3),'prec',round(tp/max(1,tp+fp),3))
pickle.dump((f,pred),open((os.environ.get('LT_WORK_DIR','frame_training_output')+'/model.pkl'),'wb'),protocol=5)
