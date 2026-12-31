"""Independent float64 colourimetry. Row arrays, transforms act on column vectors."""
import warnings
import numpy as np
from scipy.optimize import minimize_scalar
from scipy.spatial import ConvexHull
with warnings.catch_warnings():
    warnings.simplefilter('ignore')
    import colour
from colour.difference import delta_E_CIE2000 as de00

M=np.array([[.4124564,.3575761,.1804375],[.2126729,.7151522,.0721750],[.0193339,.1191920,.9503041]])
Y=M[1]
INV=np.linalg.inv(M)
D65=M.sum(axis=1)
D50=np.array([.96422,1.,.82521])
CATS={'Bradford':np.array([[.8951,.2664,-.1614],[-.7502,1.7135,.0367],[.0389,-.0685,1.0296]]),
      'CAT16':np.array([[.401288,.650173,-.051461],[-.250268,1.204414,.045854],[-.002079,.048952,.953127]])}
def cat(src,dst,method='Bradford'):
    c=CATS[method]
    return np.linalg.solve(c,np.diag((c@dst)/(c@src))@c)

def xy(xyz):return xyz[..., :2]/np.maximum(xyz.sum(axis=-1,keepdims=True),1e-14)
def uv(xyz):
    x,y,z=np.moveaxis(xyz,-1,0)
    return np.stack((4*x,6*y),-1)/np.maximum(x+15*y+3*z,1e-14)[...,None]
def from_uv(u,v):return np.array([1.5*u/v,1.,(2-.5*u-5*v)/v])
def encode(a):
    x=np.clip(a,0,1)
    return np.where(x<=.0031308,12.92*x,1.055*x**(1/2.4)-.055)
def decode(a):
    x=np.clip(a,0,1)
    return np.where(x<=.04045,x/12.92,((x+.055)/1.055)**2.4)
def lab(a):
    x=a@M.T/D65
    f=np.where(x>(6/29)**3,np.cbrt(x),x*(29/6)**2/3+4/29)
    return np.stack((116*f[...,1]-16,500*(f[...,0]-f[...,1]),200*(f[...,1]-f[...,2])),-1)
A=np.array([[.4122214708,.5363325363,.0514459929],[.2119034982,.6806995451,.1073969566],[.0883024619,.2817188376,.6299787005]])
B=np.array([[.2104542553,.793617785,-.0040720468],[1.9779984951,-2.428592205,.4505937099],[.0259040371,.7827717662,-.808675766]])
def ok(x):return np.cbrt(x@A.T)@B.T
def invok(x):return (x@np.linalg.inv(B).T)**3@np.linalg.inv(A).T
def chroma(x):return np.hypot(x[...,1],x[...,2])
def hue(x):return np.degrees(np.arctan2(x[...,2],x[...,1]))%360
def dh(a,b):return (hue(b)-hue(a)+180)%360-180
def inside(a):return np.all((a>=-1e-7)&(a<=1.0000001),axis=-1)
def gamut(x):
    # Constant Oklab L and hue ray, testing all six RGB faces.
    q=ok(x)
    q[...,0]=np.clip(q[...,0],0,1)
    lo=inside(x).astype(float)
    hi=np.ones_like(lo)
    for i in range(22):
        mid=(lo+hi)/2
        test=q.copy()
        test[...,1:]*=mid[...,None]
        valid=inside(invok(test))
        lo,hi=np.where(valid,mid,lo),np.where(valid,hi,mid)
    q[...,1:]*=lo[...,None]
    return np.clip(invok(q),0,1)
def linear_bound(a,target):
    # Exact feasible scale along each fixed linear opponent vector.
    d=a-(a@Y)[...,None]
    limit=np.min(np.where(d>0,(1-target)[...,None]/np.maximum(d,1e-15),
                    target[...,None]/np.maximum(-d,1e-15)),axis=-1)
    return target[...,None]+d*np.clip(limit,0,1)[...,None]
def mean(x):return float(np.mean(x)) if np.size(x) else None
def compare(ref,out,full=True):
    a,b=(np.asarray(i,float).reshape(-1,3) for i in (ref,out))
    ar,br=ok(a),ok(b)
    c,d=chroma(ar),chroma(br)
    y,z=a@Y,b@Y
    valid=(y>.001)&(z>.001)
    high=(c>.002)&valid
    h=high&(d>.002)
    result=dict(n=len(a),inputOutside=mean(~inside(a)),outside=mean(~inside(b)),
        absY=mean(abs(z-y)),dY=mean(z-y),EV=mean(np.log2(z[valid]/y[valid])),
        channelMAE=np.mean(abs(a-b),0),maxAbs=float(np.max(abs(a-b))),
        okDistance=mean(np.linalg.norm(br-ar,axis=-1)),dL=mean(br[:,0]-ar[:,0]),dC=mean(d-c),
        retention=mean(d[high]/c[high]),hueMAE=mean(abs(dh(ar[h],br[h]))),hueCount=int(h.sum()))
    if full:
        u,v=lab(a),lab(b)
        mask=inside(a)&inside(b)
        result.update(dLabL=mean(v[:,0]-u[:,0]),dLabC=mean(chroma(v)-chroma(u)),
            inGamutDE00=mean(de00(u[mask],v[mask])) if mask.any() else None,
            dCoverL=mean(d[high]/br[high,0]-c[high]/ar[high,0]),
            clipChannels=np.mean((b>=1)|(b<=0),0),nearNeutralC=mean(d[c<.002]),
            deltaUV=mean(np.linalg.norm(uv(a[valid]@M.T)-uv(b[valid]@M.T),axis=-1)),
            deltaOKh=mean(dh(ar[h],br[h])))
        for name,mask in [('shadow',high&(y<.08)),('highlight',high&(y>.6))]:
            result[name]=mean(d[mask]/c[mask])
    return result
def volume(a):
    return float(ConvexHull(ok(a.reshape(-1,3))).volume)

# CIE 1931 2 degree observer. Integrate every 5 nm over the chart support.
shape=colour.SpectralShape(380,730,5)
wl=shape.wavelengths
cmf=colour.MSDS_CMFS['CIE 1931 2 Degree Standard Observer'].copy().align(shape).values
spectra=np.array([v.copy().align(shape).values for v in colour.SDS_COLOURCHECKERS['BabelColor Average'].values()])
def planck(t):return (560/wl)**5/np.expm1(1.438776877e7/(wl*t))
def white(s):
    v=s@cmf
    return v/v[1]
def locus(t):return uv(white(planck(t)))
def normal(t):
    x,y=locus(t+1)-locus(t-1)
    return np.array([y,-x])/np.hypot(x,y)
def cct(p):
    t=minimize_scalar(lambda t:sum((locus(t)-p)**2),bounds=(1500,25000),method='bounded').x
    return t,(p-locus(t))@normal(t)
def lights():
    for t in (2000,2500,2856,3000,3500,4000,4500,5000,8000,10000):
        for d in (-.005,0,.005):
            p=locus(t)+d*normal(t)
            yield f'P{t}_{d:+.3f}',from_uv(*p),planck(t),d,t
    for name in ['D50','D55','D65','D75','LED-B3','FL2','A']:
        s=colour.SDS_ILLUMINANTS[name].copy().align(shape).values
        yield name,white(s),s,0,None
def illuminate():
    rows,charts=[],{}
    for name,w,s,d,t in lights():
        # Nonzero Duv is a whitepoint perturbation, not a measured SPD.
        xyz=(spectra*s)@cmf/(s@cmf)[1]
        if d:xyz=xyz@cat(white(s),w).T
        a,b=[cat(w,D65,m) for m in CATS]
        charts[name]=xyz
        T,D=cct(uv(w))
        if t:assert abs(T-t)<.1 and abs(D-d)<1e-7 and normal(t)[1]>0
        err=max(max(abs(c@w-D65).max(),abs(cat(D65,w,m)@c-np.eye(3)).max(),
                    abs(cat(w,w,m)-np.eye(3)).max()) for m,c in zip(CATS,(a,b)))
        assert err<1e-12
        rows.append(dict(light=name,xyz=w,xy=xy(w),uv=uv(w),kelvin=T,duv=D,
            residual=err,bradfordCat16DeltaE=mean(de00(lab(xyz@a.T@INV.T),lab(xyz@b.T@INV.T)))))
    return rows,charts
def validate():
    # Sharma, Wu, Dalal supplementary pairs including achromatic and wrap cases.
    pairs=np.array([[50,2.6772,-79.7751,50,0,-82.7485,2.0425],[50,3.1571,-77.2803,50,0,-82.7485,2.8615],
        [50,2.8361,-74.02,50,0,-82.7485,3.4412],[50,-1.3802,-84.2814,50,0,-82.7485,1],
        [50,0,0,50,-1,2,2.3669],[50,2.49,-.001,50,-2.49,.0009,7.1792],
        [50,2.49,-.001,50,-2.49,.0011,7.2195],[50,2.5,0,50,0,-2.5,4.3065]])
    error=abs(de00(pairs[:,:3],pairs[:,3:6])-pairs[:,6]).max()
    assert error<.00005,error
    a=np.linspace(0,1,300).reshape(-1,3)
    assert abs(invok(ok(a))-a).max()<2e-14 and abs(decode(encode(a))-a).max()<1e-14
    return dict(pairs=len(pairs),maxError=error)

def profile(meta,method='Bradford'):
    """DNG 1.6 ch 6, three-channel forward route. Separate post-WB and total."""
    def matrix(k,i,default=None):
        a=meta.get(k+str(i))
        return np.array(a).reshape(3,3) if a else default
    neutral=np.array(meta['AsShotNeutral'])
    ab=np.diag(meta.get('AnalogBalance') or [1,1,1])
    temps={17:2856,21:6504,20:5503,22:7504,23:5003,3:2856,1:5500}
    t1,t2=[temps.get((meta.get('CalibrationIlluminant'+str(i)) or [None])[0]) for i in (1,2)]
    def mix(k,d=None):
        m=matrix(k,1,d)
        v=matrix(k,2,m)
        if k=='ForwardMatrix' and m is not None:
            m=m*(D50/m.sum(1))[:,None]
            v=v*(D50/v.sum(1))[:,None]
        return (1-weight)*m+weight*v if m is not None else None
    weight=0.
    for _ in range(12):
        cc=ab@mix('CameraCalibration',np.eye(3))
        cm=cc@mix('ColorMatrix')
        w=np.linalg.solve(cm,neutral)
        w/=w[1]
        if not (t1 and t2 and t1!=t2):break
        temp=cct(uv(w))[0]
        u=np.clip((1/temp-1/t1)/(1/t2-1/t1),0,1)
        if abs(weight-u)<1e-7:break
        weight=u
    f=mix('ForwardMatrix')
    if f is not None:
        ic=np.linalg.inv(cc)
        total=INV@cat(D50,D65,method)@f@np.diag(1/(ic@neutral))@ic
    else:
        total=INV@cat(w,D65,method)@np.linalg.inv(cm)
        total/=Y@total@neutral
    return total@np.diag(neutral),1/neutral,weight,w
