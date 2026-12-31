"""Deterministic targets and scene-to-sensor simulation, independent of BnCam."""
import json
from pathlib import Path
import numpy as np
from PIL import Image,ImageDraw
from scipy.ndimage import convolve, gaussian_filter
import reference as r

profiles=json.loads(Path(__file__).with_name('profiles.json').read_text())
patterns=['RGGB','GRBG','GBRG','BGGR']
def sites(shape,pattern):
    y,x=np.indices(shape)
    return np.array(['RGB'.index(i) for i in pattern])[(y%2)*2+x%2]
def raw10(a):
    assert a.shape[1]%4==0 and a.min()>=0 and a.max()<=1023
    a=a.astype(np.uint16).reshape(len(a),-1,4)
    return np.concatenate((a>>2,np.sum((a&3)<<np.arange(0,8,2),axis=-1,keepdims=True)),axis=-1).astype('u1')
def unpack(b):
    return ((b[...,:4].astype('u2')<<2)+((b[...,4:]>>np.arange(0,8,2))&3)).reshape(len(b),-1)
def field(v,shape):return np.tile(np.resize(v,(2,2)),((shape[0]+1)//2,(shape[1]+1)//2))[:shape[0],:shape[1]]
def levels(a,meta):
    b=field(meta['BlackLevel'],a.shape)
    return (a-b)/(meta['WhiteLevel'][0]-b)
def bilinear(a,pattern):
    p=sites(a.shape,pattern)
    k=np.outer([1,2,1],[1,2,1])
    return np.stack([np.where(p==i,a,convolve(a*(p==i),k,mode='mirror')/
                         convolve((p==i).astype(float),k,mode='mirror')) for i in range(3)],-1)

def simulate(rgb,meta=None,seed=505,pattern=None,noise=1,shade=.35,bias=0,drift=.25,correlation=.2,defects=5,illuminant=None):
    rng=np.random.default_rng(seed)
    h,w=rgb.shape[:2]
    y,x=np.indices((h,w))
    if meta is None:
        meta=dict(BlackLevel=[64,63.5,64.5,64],WhiteLevel=[1023],NoiseProfile=[.0001,1e-6]*3,pattern='RGGB')
        sensor=rgb.copy()
    else:
        # Camera calibration maps scene XYZ into the individual camera, never invert a BnCam CCM.
        light=r.D65 if illuminant is None else illuminant
        t=r.cct(r.uv(light))[0]
        u=np.clip((1/t-1/6504)/(1/2856-1/6504),0,1)
        def mix(k):return np.reshape(np.array(meta[k+'1'])*(1-u)+np.array(meta[k+'2'])*u,(3,3))
        m=mix('CameraCalibration')@mix('ColorMatrix')
        sensor=rgb@r.M.T@r.cat(r.D65,light).T@m.T/(m@light)[1]
    pat=pattern or meta['pattern']
    p=sites((h,w),pat)
    signal=np.take_along_axis(sensor,p[...,None],-1)[...,0]
    falloff=1/(1+shade*((x/(w-1)*2-1)**2+(y/(h-1)*2-1)**2))
    clean=np.maximum(signal*falloff,0)
    s,o=np.moveaxis(np.reshape(meta['NoiseProfile'],(3,2))[p],-1,0)
    z=gaussian_filter(rng.normal(size=(h,w)),1)
    read=(rng.normal(size=(h,w))*np.sqrt(1-correlation**2)+correlation*z/z.std())*np.sqrt(o)
    a=clean+noise*(rng.poisson(clean/s)*s-clean+read)
    black=field(meta['BlackLevel'],a.shape)
    white=meta['WhiteLevel'][0]
    analog=a*(white-black)+black+bias+drift*(2*y/(h-1)-1)
    bad=np.zeros_like(p,bool)
    bad.flat[rng.choice(h*w,defects,replace=False)]=True
    analog[bad]=rng.choice([0,white],defects)
    raw=np.rint(np.clip(analog,0,white)).astype('<u2')
    fixed=levels(raw,meta)
    repaired=fixed.copy()
    # Oracle defect coordinates. Same-colour neighbours, no production DPC claim.
    for i,j in zip(*np.where(bad)):
        v=fixed[max(i-2,i%2):i+3:2,max(j-2,j%2):j+3:2]
        repaired[i,j]=np.median(v)
    return dict(raw=raw,packed=raw10(raw),black=fixed,repaired=repaired,corrected=repaired/falloff,
                sensor=sensor,shade=falloff,defects=bad,sigma=noise*np.sqrt(s*clean+o),preclip=analog)
def sweeps():
    for level in (.16,.35,.55,.72,.86,.95):
        for c in (.012,.035,.07,.12,.18):
            h=np.radians(np.arange(360))
            q=np.stack((np.full_like(h,level),c*np.cos(h),c*np.sin(h)),-1)
            for space in ('L','Y'):
                v=q.copy()
                if space=='Y':
                    for _ in range(7):
                        dy=invY(v)-level**3
                        v[:,0]-=dy/np.maximum((invY(v+[1e-5,0,0])-invY(v))*1e5,.01)
                rgb=r.invok(v)
                yield space,level,c,rgb
def invY(v):return r.invok(v)@r.Y
def spatial(n=128):
    y,x=np.indices((n,n))
    u=x/(n-1)
    flat=np.ones((n,n,3))*.18
    colors=np.array([[.7,.1,.015],[.015,.15,.62]])
    colors[1,1]+=(colors[0]-colors[1])@r.Y/r.Y[1]
    edge=colors[(x>=n//2).astype(int)]
    weave=.78+.10*np.sin(1.7*x+.25*y)+.10*np.cos(1.6*y)
    text=Image.new('L',(n,n))
    draw=ImageDraw.Draw(text)
    for i in range(8):draw.text((3,15*i),f'BnCam {i}  1234',fill=255)
    a=dict(uniform=flat,edge=edge,gradient=colors[0]*(1-u[...,None])+colors[1]*u[...,None],
           fabric=edge*weave[...,None],text=np.where(np.asarray(text)[...,None]>64,edge,flat))
    for k,color,mask in [('object',[1,.02,.005],(x-60)**2+(y-60)**2<32**2),
                         ('window',[4,5,6],(x>86)&(y<85)),('tv',[1,1.4,2.1],(x>30)&(x<100)&(y>40)&(y<80)),
                         ('bulb',[8,3,.6],(x-35)**2+(y-38)**2<16),
                         ('led',[.02,.1,8],(x-55)**2+(y-77)**2<6)]:
        a[k]=np.where(mask[...,None],color,flat*(1 if k=='object' else .17))
    return a
def make(out):
    illuminants,charts=r.illuminate()
    chart=charts['D65']@r.cat(r.white(r.colour.SDS_ILLUMINANTS['D65'].copy().align(r.shape).values),r.D65).T@r.INV.T
    cube=np.stack(np.meshgrid(*([np.arange(17)/16]*3),indexing='ij'),axis=-1).reshape(-1,3)
    warm=r.decode(np.array([[150,9,20],[232,55,13],[230,114,25],[250,165,14],[244,197,36],
             [231,226,28],[183,216,40],[120,64,28],[151,94,58],[99,59,48],[226,166,123],[255,182,89]])/255)
    neutral=np.repeat(np.linspace(0,1,256)[:,None],3,1)
    ext=np.vstack((chart,warm,warm[:,::-1],cube[31::47],neutral[::13],neutral[3::19]+[.0005,0,-.0005]))
    ramp=np.concatenate((np.linspace(0,.01,256),np.linspace(.17,.19,80),[.18],np.linspace(.9,1,256),np.geomspace(1,16,256)))
    data=dict(cube=cube,chart=chart,extended=ext,grey=neutral,ramps=ramp,
              clipping=np.array([ramp[:,None]*v for v in ([1,.02,.01],[1,1,.04],[1,1,1])]),
              signed=np.array([[-.05,.2,.3],[.4,-.01,.2],[1,1,-.03],[1.5,.9,2.2]]),
              warm=warm,cool=warm[:,::-1],**spatial())
    data.update({'XYZ_'+k:v for k,v in charts.items()})
    data.update({f'{s}_{l}_{c}':a for s,l,c,a in sweeps()})
    np.savez_compressed(out/'targets.npz',**data)
    for k,meta in dict(ideal=None,**profiles).items():
        v=simulate(data['fabric'],meta)
        assert np.array_equal(unpack(v['packed']),v['raw'])
        np.savez_compressed(out/(k+'.npz'),**v)
        v['raw'].tofile(out/(k+'.raw16'))
        v['packed'].tofile(out/(k+'.raw10'))
    return data,illuminants
