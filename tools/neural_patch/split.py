"""Keep chronological prefixes only. Remaining frames are held out."""
import numpy as np
import sys
source,cut,destination=sys.argv[1:]
d=np.load(source);mask=d['frame']<int(cut)
np.savez_compressed(destination,**{k:d[k][mask] for k in d.files})
