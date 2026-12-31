"""Independent validation after candidate selection, using the built lab and cached raw tiles."""
import ctypes,sys,json
from pathlib import Path
import numpy as np
from host import CPU,BIN
from gpu import Vulkan
import captures,targets,reference as r
from phase5f import Y,bound,prep,yv,chroma,expand,measures,perceptual,cases,summary,occupancy
from run import dump

def evaluate(cpu):
    # A separate seed, intermediate material values, separate grey positions and noise levels.
    rng=np.random.default_rng(59174)
    flat=np.array([[.006]*3,[.018]*3,[.063]*3,[.143]*3,[.52]*3,[.91]*3,
                   [.022,.017,.031],[.082,.054,.027],[.35,.2,.13],[.58,.22,.07]])
    sig=np.array([.0015,.008,.036])
    materials=[]
    for s in sig:
        noise=rng.normal(size=(len(flat),2048,4))*s
        arr=flat[:,None,:]+noise[:,:,:3]*[.78,.42,1.03]+noise[:,:,3:]*.45
        materials.append(arr)
    def variants(x,s):
        t,_=prep(cpu,x)
        old=cpu.previous(x,sigma=s)
        return [old[:,18:21],cpu.previous(x,flags=2,sigma=s)[:,18:21],expand(old[:,6:9],sigma=s),
                bound(x,t),perceptual(x,t,False),perceptual(x,t,True),
                cpu.render(x,flags=8,sigma=s)[:,18:21],cpu.render(x,sigma=s)[:,18:21]]
    def rms(z):
        u=z.reshape(len(flat),-1,3)
        return np.sqrt(np.mean(np.var(u[:,:,[0,2]]-u[:,:,1:2],axis=1),axis=-1))
    # Nonnegative test values for D/E/F. Signed noise is tested separately on both production versions.
    proxy=[];exact=[]
    for s,raw in zip(sig,materials):
        x=raw.reshape(-1,3)
        proxy.append([rms(z) for z in variants(x.clip(0),s)])
        exact.append([rms(fn(x,sigma=s)[:,18:21]) for fn in (cpu.previous,cpu.render)])
    proxy,exact=map(np.asarray,(proxy,exact))
    high=cases()[1][:7,None]*np.linspace(.65,1.4,401)[None,:,None]
    x=high.reshape(-1,3)
    ref=bound(x,prep(cpu,x)[0])
    edge=np.array([[.225,.125,.061],[.165,.134,.15],[.095,.148,.22],[.196,.13,.099]])
    edge*=.15/yv(edge)
    values=[]
    ev=variants(edge,.01)
    for i,z in enumerate(variants(x,.01)):
        u=z.reshape(high.shape)
        peak=np.maximum.accumulate(u,axis=1)
        values.append(dict(method='ABCDEFGH'[i],negativeStep=np.diff(u,axis=1).min(),peakFall=(peak-u).max(),
            outOfRange=float((~r.inside(z)).mean()),atLimit=float(np.any((z<=0)|(z>=1),axis=1).mean()),
            hue=summary(abs(r.dh(r.ok(ref),r.ok(z)))),absY=summary(abs((ref-z)@Y)),
            equalYEdge=np.linalg.norm(np.diff(r.ok(ev[i]),axis=0),axis=1),
            noisePositive=summary(proxy[:,i]/proxy[:,0])))
    # Hold out the new cube positions with at least one odd index on the 33^3 grid.
    idx=np.indices((33,33,33)).reshape(3,-1).T
    rgb=idx[(idx%2).any(1)]/32
    ref=bound(rgb,prep(cpu,rgb)[0])
    a,b=[measures(ref,fn(rgb)[:,18:21]) for fn in (cpu.previous,cpu.render)]
    # Direct ablations. The 5E warmth and confidence toggles apply to the frozen code only.
    test=idx[~(idx%2).any(1)]/32
    ablation=[]
    for name,fn,flags in [('5E',cpu.previous,[0,2,4,8,16]),('5F',cpu.render,[0,8,16])]:
        default=fn(test)[:,18:21]
        for flag in flags:
            z=fn(test,flags=flag)[:,18:21]
            ablation.append(dict(version=name,flags=flag,changeC=(chroma(z)-chroma(default)).mean(),
                changeY=((z-default)@Y).mean(),meanC=chroma(z).mean(),outside=(~r.inside(z)).mean()))
    return dict(variants=values,noiseSigned=dict(sigma=sig,flat=flat,values=exact,ratio=exact[:,1]/exact[:,0]),
                complementaryCube=[a,b],ablation=ablation)

def saturation(cpu):
    result=[]
    for l in (.12,.35,.55,.72,.90,.97):
        a=np.radians(np.arange(0,360,5))
        labs=np.stack([a*0+l,np.cos(a),np.sin(a)],axis=-1)
        from phase5f import cmax
        c=cmax(labs)
        ring=np.repeat(labs[:,None],513,axis=1)
        ring[:,:,1:]*=(c[:,None]*np.linspace(0,1,513))[...,None]
        rgb=r.invok(ring)
        for label,fn in [('5E',cpu.previous),('5F',cpu.render)]:
            z=fn(rgb)[...,18:21]
            o=r.ok(z);out=r.chroma(o)
            assert np.isfinite(z).all()
            result.append(dict(L=l,version=label,n=len(a),maxCdrop=np.max(np.maximum.accumulate(out,axis=1)-out),
                minCstep=np.diff(out,axis=1).min(),stepOK=summary(np.linalg.norm(np.diff(o,axis=1),axis=-1)),
                outside=float((~r.inside(z)).mean()),atLimit=float(np.any((z<=0)|(z>=1),axis=-1).mean())))
    return result

def verify(dest):
    cpu=CPU.__new__(CPU)
    cpu.lib=ctypes.CDLL(str(BIN/('lab.dll' if sys.platform=='win32' else 'liblab.so')))
    gpu=Vulkan(cpu)
    result=evaluate(cpu)
    result['saturation']=saturation(cpu)
    rows=json.loads((dest/'results.json').read_text(encoding='utf8'))['replay']['rows']
    crops={};result['crops']=[]
    for sensor in ['tele','main','ultra_wide','front']:
        x=max((x for x in rows if x['sensor']==sensor),key=lambda x:x['renderChange']['changedCodes'])
        with np.load(captures.CACHE/(x['sha256']+'.npz')) as file:
            meta=json.loads(file['meta'].item())
            src=targets.levels(file['raw'],meta)
        scene=gpu.sensor(src,wb=np.array(x['wb']),matrix=np.array(x['postMatrix']),pattern=targets.patterns.index(meta['pattern']),route=(7,8))
        s=x['sigma'];reserve=x['debug'].get('Raw Reserve') or 0
        e=cpu.previous(scene,s,reserve)[8:-8,8:-8,18:21]
        f=gpu.tone(scene,sigma=s,res=reserve)[8:-8,8:-8]
        assert abs(float(abs(r.encode(f)-r.encode(e)).mean()*255)-x['renderChange']['changedCodes'])<.0005
        orient={6:3,8:1,3:2}.get((meta.get('Orientation') or [1])[0],0)
        crops[sensor]=np.stack([np.rot90(np.rint(y*255).astype('u1'),orient) for y in (r.encode(e),r.encode(f),np.minimum(1,5*abs(r.encode(f)-r.encode(e))))])
        result['crops'].append(dict(sensor=sensor,key=x['sha256'][:9],clip=x['clip'],values=x['renderChange'],comparison=measures(e.reshape(-1,3),f.reshape(-1,3))))
    np.savez_compressed(dest/'crops.npz',**crops)
    (dest/'detail.json').write_text(dump(result),encoding='utf8')
if __name__=='__main__':verify(Path(sys.argv[1]))
