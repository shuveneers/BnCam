"""Replay a synthetic long exposure on a local DNG using the logged camera shift.
The only reference is the published master. This is a stress test of grid and motion
sensitivity, not a reconstruction of the original source or an image comparison.
"""
from pathlib import Path
import numpy as np, zipfile, re, io, json, sys, ctypes as ct
from support_check import build,CPP,rawpy

def ptr(a):
    return ct.c_void_p(a.ctypes.data)

def grid(a):
    return (a[::2,::2].astype('f')+a[1::2,::2]+a[::2,1::2]+a[1::2,1::2])*.25

def gradients(y,limit,mask):
    # mean absolute cell-to-cell change at 32px boundaries vs other locations
    values=[]
    for field,gate in ((y,mask),(y.T,mask.T)):
        step=np.minimum(limit,np.abs(np.diff(field,axis=1)))
        valid=gate[:,:-1]&gate[:,1:]
        means=np.array([step[:,i::16][valid[:,i::16]].mean() for i in range(16)])
        values.append(dict(ratio=float(means[-1]/means[:-1].mean()),edge=float(means[-1]),
                           within=float(means[:-1].mean())))
    return values

def cases(dbg,images):
    for folder in dbg.namelist():
        if not folder.endswith('/'):continue
        txt=' '.join(dbg.read(q).decode(errors='replace') for q in dbg.namelist()
                     if q.startswith(folder)).replace('\r','').replace('\n'+'.'*26,'')
        name=re.search(r'IMG_BNC_\d+_\d+_\d+\.jpg',txt)[0]
        anchor=re.search(r'nearZslPhysicalUserShutterTimestampNs=(\d+)',txt)
        rec=re.search(r'supportRecovery:(?:frame=0 )?ts=(\d+) ns=(\d+) iso=(\d+) scale=([\d.]+) (?:frame=0 )?shift=(-?\d+),(-?\d+) cells=(\d+)',txt)
        if not rec or not anchor:continue
        ts,ns,iso,scale,dx,dy,cells=rec.groups()
        with rawpy.imread(io.BytesIO(images.read(name[:-3]+'dng'))) as raw:
            a=np.array(raw.raw_image_visible,dtype=np.uint16,order='C',copy=True)
            zero=np.asarray(raw.black_level_per_channel,dtype='f')[raw.raw_pattern]
            white=float(raw.white_level)
        params=np.array([*zero.flat,*zero.flat,white,white,float(scale)],dtype='f')
        yield name,a,params,dict(shift=[int(dx),int(dy)],longNs=int(ns),iso=int(iso),
            msAfterShutter=(int(ts)-int(anchor[1]))/1e6,cells=int(cells),ratio=float(scale))

def run(old,archives):
    engines=[build(old.resolve(),'support_old'),build(CPP,'support')]
    records=[]
    with zipfile.ZipFile(archives[0]) as debug,zipfile.ZipFile(archives[1]) as images:
        for name,a,p,info in cases(debug,images):
            h,w=a.shape
            y=(grid(a)-64)/959
            info['verticalHorizontal']=gradients(np.rot90(y,-1),.015,np.rot90(y,-1)<.12)
            dx,dy=info['shift']
            rng=np.random.default_rng(451)
            s=np.empty_like(a)
            for i in range(4):
                ch=a[i//2::2,i%2::2].astype('f')
                base=(ch-p[i])*p[10]
                sample=base+p[4+i]+rng.standard_normal(ch.shape,dtype='f')*np.sqrt(.36+.05*np.maximum(0,base))
                s[i//2::2,i%2::2]=np.round(np.clip(sample,0,p[8]))
            # Mismatch in the interior, separated from global camera motion.
            roi=np.s_[h//4:3*h//4,w//4:3*w//4]
            s[roi]=np.roll(s[roi],(6,-10),(0,1))
            s=np.roll(s,(dy,dx),(0,1))
            tests=[]
            for engine in engines:
                out=a.copy()
                stats=np.zeros(4,'i')
                ok=engine.simulate(ptr(a),ptr(s),w,h,ptr(p),ptr(out),ptr(stats))
                assert ok and list(stats[:2])==[dx,dy]
                error=grid(out)-grid(a)
                local=np.s_[h//8:3*h//8,w//8:3*w//8]
                delta=error[local]
                measures=gradients(delta,20,y[local]<.12)
                tests.append(dict(changed=int(stats[2]),grid=measures,
                    largeChanges=int(np.sum(np.abs(delta)>5)),rms=float(np.mean(delta**2)**.5)))
            records.append(dict(name=name,logged=info,simulation=tests))
    print(json.dumps(records,indent=2,allow_nan=False))

if __name__=='__main__':run(Path(sys.argv[1]),sys.argv[2:])
