"""Train a tiny causal patch MLP using NumPy. Output format is Java DataInput."""
import argparse,struct
import numpy as np
p=argparse.ArgumentParser()
p.add_argument('--data',nargs='+',required=True);p.add_argument('--out',required=True)
p.add_argument('--epochs',type=int,default=45);args=p.parse_args()
rng=np.random.default_rng(7349)
sets=[np.load(f) for f in args.data]
x=np.concatenate([s['x'] for s in sets]);y=np.concatenate([s['y'] for s in sets])[:,None]
sample_weight=np.concatenate([s['weight'] if 'weight' in s.files else np.ones(len(s['y']),dtype=np.float32) for s in sets])[:,None]
dims=[243,32,16,1]
w=[(rng.standard_normal((a,b))*np.sqrt(2/a)).astype('f') for a,b in zip(dims,dims[1:])]
b=[np.zeros((1,d),dtype='f') for d in dims[1:]]
params=[v for pair in zip(w,b) for v in pair]
m=[np.zeros_like(v) for v in params];v=[np.zeros_like(v) for v in params]
positive=float((sample_weight*(y==0)).sum()/max(1,(sample_weight*(y==1)).sum()))
step=0
for epoch in range(args.epochs):
    perm=rng.permutation(len(y));loss=0
    for start in range(0,len(y),128):
        ids=perm[start:start+128];a=x[ids].copy();target=y[ids]
        flip=rng.random(len(ids))<.5
        a[flip]=a[flip].reshape(-1,3,9,9)[:,:,:,::-1].reshape(-1,243)
        h1=np.maximum(a@w[0]+b[0],0)
        mask1=(rng.random(h1.shape)>.12).astype('f')/.88
        u1=h1*mask1
        h2=np.maximum(u1@w[1]+b[1],0)
        mask2=(rng.random(h2.shape)>.12).astype('f')/.88
        u2=h2*mask2
        logit=u2@w[2]+b[2]
        prob=1/(1+np.exp(-np.clip(logit,-30,30)))
        weight=np.where(target==1,positive,1).astype('f')*sample_weight[ids]
        loss+=float(np.sum(weight*(np.logaddexp(0,logit)-target*logit)))
        dz=(prob-target)*weight/len(ids)
        dw2=u2.T@dz+1e-4*w[2];db2=dz.sum(axis=0,keepdims=True)
        du2=(dz@w[2].T)*mask2*(h2>0)
        dw1=u1.T@du2+1e-4*w[1];db1=du2.sum(axis=0,keepdims=True)
        du1=(du2@w[1].T)*mask1*(h1>0)
        dw0=a.T@du1+1e-4*w[0];db0=du1.sum(axis=0,keepdims=True)
        grads=[dw0,db0,dw1,db1,dw2,db2];step+=1
        for j,(par,g) in enumerate(zip(params,grads)):
            np.clip(g,-5,5,out=g)
            m[j]=.9*m[j]+.1*g;v[j]=.999*v[j]+.001*g*g
            par-=.001*(m[j]/(1-.9**step))/(np.sqrt(v[j]/(1-.999**step))+1e-8)
    if epoch in (0,14,29,args.epochs-1): print('epoch',epoch+1,'loss',round(loss/len(y),4),flush=True)
with open(args.out,'wb') as f:
    f.write(struct.pack('>5i',0x4e504c31,243,32,16,1))
    for par in params:f.write(par.astype('>f4').tobytes())
print('saved',args.out,flush=True)
