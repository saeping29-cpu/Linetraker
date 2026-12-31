import pickle,struct,gzip,sys
model,_=pickle.load(open(sys.argv[1],'rb'))
with gzip.open(sys.argv[2],'wb',compresslevel=9) as out:
 out.write(b'LBF1'+struct.pack('>ii',len(model.estimators_),427))
 for e in model.estimators_:
  t=e.tree_;out.write(struct.pack('>i',t.node_count))
  for i in range(t.node_count):
   v=t.value[i,0];pr=v[1]/v.sum();out.write(struct.pack('>iiidd',int(t.children_left[i]),int(t.children_right[i]),int(t.feature[i]),float(t.threshold[i]),float(pr)))
