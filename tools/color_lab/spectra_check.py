"""Run production neural_writeback.spv on controlled neural predictions.
Usage: python tools/color_lab/spectra_check.py shader_dir [5E_or_5F_shader_dir]
Use the colour lab interpreter. This exercises writeback, not network inference.
"""
from pathlib import Path
import sys
import json
from struct import pack
import numpy as np
from host import TEST
sys.path.insert(0,str(TEST))
from test_raw_statistics import Kernel

STYLES={'Base':(0.,0.,0.,0.),'Natural':(.2,.6,.35,.6),
        'Detail':(-.24,.4,.8,.3),'Night':(.3,.9,.4,.92)}
W,H=64,32
N=W*H
HALF=W//2

def render(kernel,style,x,z,sigma=.02,head=None,confidence=5.,q=-.8):
    y,c,d,l=(.5*(1+u) for u in style)
    cond=np.zeros((H,W,16),np.float16)
    cond[:,:,:4]=x
    cond[:,:,4:8]=np.log(sigma)
    cond[:,:,13]=1. if head is None else head
    values=[(0,x.astype('f')),(1,cond),(2,z.astype('e')),
            (3,np.full_like(z,q,dtype='e')),(9,np.full_like(z,confidence,dtype='e'))]
    for i,arr in values:kernel[i][:]=arr.tobytes()
    pc=pack('8I2i13f3I',W,H,0,0,W,H,W,H,0,0,3.,-6.,2.,1.,y,c,d,l,1.,4.,48.,.999,.95,1,1,1)
    kernel.run(pc,W//8,H//8)
    clean,post,resid=[np.frombuffer(kernel[i],dtype='f').copy().reshape(H,W,4) for i in [4,5,6]]
    assert all(np.isfinite(a).all() for a in (clean,post,resid))
    assert clean.min()>=0 and clean.max()<=1 and post.min()>=0
    np.testing.assert_allclose(x-clean,resid,atol=2e-7)
    return clean,post,resid

def run():
    sizes=[N*i for i in [16,32,8,8,16,16,16,4,4,8]]
    new=Kernel('neural_writeback',sizes)
    old=None
    if len(sys.argv)>2:
        sys.argv[1]=sys.argv[2]
        old=Kernel('neural_writeback',sizes)
    rng=np.random.default_rng(26)
    m={}
    flat=np.full((H,W,4),.065,'f')
    z=rng.uniform(-1.5,1.5,flat.shape).astype('f')
    boundary=flat.copy()
    boundary[:,:HALF]=[.46,.17,.17,.07]
    side=np.zeros_like(z)
    side[:,:HALF]=[1,-.4,-.4,-1]
    clipped=flat.copy()
    clipped[:,HALF,0]=1.
    head=np.ones((H,W),'f')
    head[:,HALF]=0.
    grey=np.ones_like(z)
    color=np.zeros_like(z)
    color[:]=[1.,0.,0.,-1.]
    for name,p in STYLES.items():
        def measure(k):
            normal=render(k,p,flat,z)
            seam=render(k,p,boundary,side)
            hot=render(k,p,clipped,side,head=head)
            def amount(pred):return float(np.abs(render(k,p,flat,pred)[2][:,:,0]).mean())
            return dict(rms=float(np.mean(normal[2]**2)**.5),luma=amount(grey),chroma=amount(color),
                        seam=float(np.max(abs(seam[2][:,HALF]))),
                        protected=float(np.max(abs(hot[2][:,HALF]))),
                        protectedVariance=float(np.mean(hot[1][:,HALF]))),normal
        record,out=measure(new)
        m[name]=dict(signed=p,new=record)
        assert record['protected']==0 and record['luma']>0 and record['chroma']>0
        assert abs(record['protectedVariance']-np.exp(np.float32(np.float16(np.log(.02))))**2)<1e-8
        if name=='Detail':assert record['seam']<1e-7
        safe=render(new,p,flat*.95/.065,z,sigma=.001)
        assert np.max(abs(safe[2]))==0
        if old is not None:
            baseline,previous=measure(old)
            m[name]['old']=baseline
            m[name]['maxFlatChange']=float(np.max(abs(out[0]-previous[0])))
            if name in ('Base','Natural','Night'): assert m[name]['maxFlatChange']<2e-7
            if name=='Detail':assert baseline['seam']>1e-5
            assert baseline['protected']>1e-5
    assert m['Night']['new']['chroma']>m['Natural']['new']['chroma']>m['Base']['new']['chroma']
    assert m['Night']['new']['luma']>m['Natural']['new']['luma']>m['Detail']['new']['luma']
    print(json.dumps(m,indent=2))
if __name__=='__main__':run()
