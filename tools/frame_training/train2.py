import os
# Fit with hard negatives and candidate-relative context. All training selection restricted to training time windows.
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
f0,oldpred=pickle.load(open((os.environ.get('LT_WORK_DIR','frame_training_output')+'/model.pkl'),'rb'))
trainrows=[r for r in rows if r[-1]]
trainidx=np.concatenate([np.arange(r[6].start,r[6].stop) for r in trainrows])
sc0=f0.predict_proba(X[trainidx])[:,1]
off=0;pos=[];neg=[]
for k,i,t,g,p,d,sl,tr in trainrows:
 idx=np.arange(sl.start,sl.stop);n=len(idx);sc=sc0[off:off+n];off+=n
 if g is not None:
  rad=9 if k=='crop' else 12
  cand=np.where(d<=rad)[0]
  if len(cand):
   # Pick an observed feature near the click. Model weight prevents choosing an off-center background point.
   rank=sc[cand]-.025*d[cand]
   cand=cand[np.argsort(-rank)[:2]]
   pos.extend(idx[cand])
  nn=np.where(d>=max(rad+3,12))[0]
  top=nn[np.argsort(-sc[nn])[:12]]
  neg.extend(idx[top]);neg.extend(R.choice(idx[nn],min(15,len(nn)),replace=False))
 else:
  top=np.argsort(-sc)[:12];neg.extend(idx[top]);neg.extend(R.choice(idx,min(12,len(idx)),replace=False))
pos=np.array(pos);neg=np.unique(neg);a=np.r_[pos,neg];y=np.r_[np.ones(len(pos)),np.zeros(len(neg))]
print('train',X.shape,len(pos),len(neg),flush=True)
f=ExtraTreesClassifier(n_estimators=88,max_depth=18,min_samples_leaf=2,max_features=.6,class_weight='balanced',n_jobs=7,random_state=24)
t0=time.monotonic();f.fit(X[a],y);print('fit',time.monotonic()-t0,flush=True)
testrows=[r for r in rows if not r[-1]]
allidx=np.concatenate([np.arange(r[6].start,r[6].stop) for r in testrows])
scores=f.predict_proba(X[allidx])[:,1];off=0
pred=[]
for r in testrows:
 n=len(r[4]);sc=scores[off:off+n];off+=n;pred.append((r,sc))
for key in ['land','crop','all']:
 for th in [.1,.2,.3,.4,.5,.6,.7,.8,.9]:
  tp=fp=fn=wrong=0; positive=0;tp6=0
  for (k,i,t,g,p,d,sl,tr),sc in pred:
   if key!='all' and k!=key:continue
   best=sc.argmax();s=sc[best];hit=s>=th
   if g is not None:
    positive+=1
    if hit and d[best]<=10:tp+=1;tp6+=int(d[best]<=6)
    elif hit:wrong+=1;fn+=1;fp+=1
    else:fn+=1
   elif hit:fp+=1
  print(key,th,'tp10',tp,'tp6',tp6,'pos',positive,'fp10',fp,'wrong',wrong,'rec10',round(tp/max(1,positive),3),'prec10',round(tp/max(1,tp+fp),3))
pickle.dump((f,pred),open((os.environ.get('LT_WORK_DIR','frame_training_output')+'/model2.pkl'),'wb'),protocol=5)
