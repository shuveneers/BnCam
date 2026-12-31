"""Independent static, native colour ownership and noise regressions."""
import ctypes as ct
import numpy as np
import captures as c, reference as r, targets as t
from host import kotlin
from experiments import peak

patches=np.array([[.39,.19,.09],[.43,.34,.08],[.39,.21,.17],[.36,.16,.12],[.37,.17,.07],[.31,.26,.18],
                  [.12,.20,.38],[.13,.23,.27],[.18,.23,.34],[.13,.28,.24],[.14,.28,.36],[.16,.19,.32]])
ramp=np.geomspace(.005,.95,24)[:,None]*np.ones(3)
def stats(a,b):
    v=r.compare(a,b)
    return {k:v[k] for k in ('inGamutDE00','hueMAE','dC','dY','maxAbs')}|dict(negative=int((b<0).sum()))

def static():
    g=np.array([1.54,.99,1.01,2.4])
    ab=[1.11,.96,1.05]
    eye=np.eye(3)
    cross=np.array([[1.1,.032,-.021],[-.008,.98,.014],[.02,.04,.94]])
    f=r.cat(r.D65,r.D50)@r.M@np.array([[1.35,-.28,-.07],[-.17,1.36,-.19],[.012,-.24,1.228]])
    def args(m,gains=g,balance=[1]*3,forward=f):
        return [*forward.ravel(),*m.ravel(),*gains,*balance]
    valid=[args(eye),args(np.diag([1.15,1,.92])),args(cross),args(cross,g,ab),args(cross,1.2*g,ab)]
    bad=[args(np.zeros((3,3))),args(np.diag([1.,1.,.00005])),args(eye,[1,0,0,1]),
         args(cross,g,[1,0,1]),args(eye,forward=np.zeros((3,3))),args(cross)[:18],
         args(np.array([[1,.92,0],[0,1,0],[0,0,1.]]))]
    j=kotlin(valid+bad)
    output=np.reshape(j['d50'],(3,3))
    assert j['static'][len(valid):]==['rejected']*len(bad)
    rows=[]
    for name,args_,v in zip(['identity','diagonal','cross','AB + cross','WB scale'],valid,j['static']):
        a=np.diag(args_[-3:])@np.reshape(args_[9:18],(3,3))
        red,gr,gb,blue=args_[18:22]
        n=1/np.array([red,(gr+gb)/2,blue])
        ref=output@f@np.diag(1/np.linalg.solve(a,n))@np.linalg.solve(a,np.diag(n))
        actual=np.reshape(v,(3,3))
        err=peak(actual-ref)
        assert err<1e-5 and peak(actual@np.ones(3)-output@r.D50)<1e-5
        row=dict(name=name,error=err,condition=np.linalg.cond(actual),reference=ref,actual=actual,
                 greyError=peak(ramp@(actual-ref).T),signed=(np.eye(3)@actual.T).min())
        for label,p in [('warm',patches[:6]),('cool',patches[6:]),('neutral',ramp)]:
            row[label]=stats(p@ref.T,p@actual.T)
        rows.append(row)
    return dict(valid=rows,rejections=len(bad))

def cats(cpu):
    rows=[]
    for label,w in [('D50 PCS',r.D50),('D65 RGB',r.D65)]+[(s,w) for s,w,*_ in r.lights()]:
        for to,white in [('D50',r.D50),('D65',r.D65)]:
            b=cpu.bradford(w,white)
            x=dict(light=label,target=to,nativeError=peak(b-r.cat(w,white)),nativeWhite=peak(b@w-white),
                   nativeRoundTrip=peak(cpu.bradford(white,w)@b-np.eye(3)))
            for method in r.CATS:
                m=r.cat(w,white,method)
                x[method]=max(peak(m@w-white),peak(r.cat(white,w,method)@m-np.eye(3)),peak(r.cat(w,w,method)-np.eye(3)))
                assert x[method]<1e-12
            x['methodDifference']=peak(r.cat(w,white,'CAT16')-r.cat(w,white))
            rows.append(x)
    assert max(x['nativeError'] for x in rows)<1e-5
    return rows

def noise(cpu,m,g):
    out=[]
    for exposure,fusion in [(1.,1.),(2.,.25),(.25,.5)]:
        a=np.array([[.015,0,0],[.003,.009,0],[.001,-.002,.021]])
        sigma=a@a.T*fusion
        t=np.ascontiguousarray(m@np.diag(g),dtype=np.float64)
        dst=np.empty_like(sigma)
        cpu.lib.covariance(*(v.ctypes.data_as(ct.POINTER(ct.c_double)) for v in (t,sigma,dst)))
        dst*=exposure**2
        err=peak(dst-(exposure*t)@sigma@(exposure*t).T)
        eig=np.linalg.eigvalsh(dst)[0]
        assert err<1e-12 and eig>=0 and peak(dst-dst.T)<1e-12
        out.append(dict(exposure=exposure,fusion=fusion,minEigen=eig,maxError=err,T=t))
    return out

def scenes(cpu):
    rng=np.random.default_rng(551)
    rows=[]
    prior=np.array([1.42321,1,2.51388])
    previous=np.array([1.23825,1,2.90057])
    for name,x in zip(['wall','tungsten tiles','yellow','orange','skin','mixed','daylight','sunset','cold LED','low light'],
        [[.4,.28,.14],[.5,.4,.29],patches[1],patches[4],patches[2],patches[3],[.29,.29,.29],
         [.55,.25,.13],[.19,.25,.42],[.024,.016,.009]]):
        raw=np.tile(x,(6144,1))/prior
        if name=='mixed':raw[::2]=patches[-1]/prior
        if name=='low light':raw=np.maximum(0,raw+rng.normal(0,[.003,.001,.005],raw.shape))
        for kind in range(5):
            g=prior if kind<4 else np.ones(3)
            z=cpu.awb(raw,g,kind)
            assert np.array_equal(z,cpu.awb(raw,g,kind))
            if kind<4:assert peak(z[3:6]-g)<1e-6 and z[2]==0
            rows.append(dict(scene=name,owner=kind,authority=z[2],final=z[3:6],
                historicalDifference=stats(raw*prior,raw*previous) if kind==0 else None))
    return rows

def authority(cpu,a,b,fit,flags):
    from host import fp
    m,n=[np.ascontiguousarray(v,'f') for v in (a,b)]
    out=np.zeros(10,'f')
    cpu.lib.authority(fp(m),fp(n),ct.c_float(fit),flags,fp(out))
    return float(out[0]),out[1:].astype(float).reshape(3,3)

def recorded(cpu):
    import json
    from host import LAB
    fixture=LAB/'recorded5e.json'
    shots=json.loads(fixture.read_text())
    rows=[]
    for i,shot in enumerate(shots):
        name=shot['id']
        a=np.array(shot['frameMatrix'])
        g=np.array(shot['wb'])
        p=shot['profile']
        o=cpu.profile([(p,a)],a,g)
        assert o[5] and abs(o[6]-shot['logged'])<1e-6
        m=o[17:26].reshape(3,3)
        f=o[8:17].reshape(3,3)
        distance=np.linalg.norm(a/np.linalg.norm(a)-f/np.linalg.norm(f))/3
        width=.010+.065*np.clip(o[3],0,.30)
        expected=1/(1+(distance/width)**4)
        assert abs(expected-o[6])<1e-6
        row=dict(id=name,sensor=shot['sensor'],camera=shot['camera'],weight=o[6],logged=shot['logged'],
            error=abs(shot['logged']-o[6]),d=distance,width=width,fit=o[3],kelvin=o[4],w1=o[2],gains=g,
            frame=a,calibrated=f,final=m,scale=o[7],noise=noise(cpu,m,g),tests=[])
        def test(key,weight,mat,gain=g):
            image=(patches*gain/g)@mat.T
            w=mat.sum(axis=1)
            row['tests'].append(dict(test=key,weight=weight,dWeight=weight-o[6],matrix=mat,white=w,
                whiteUV=peak(r.uv(r.M@w)-r.uv(r.D65)),condition=np.linalg.cond(mat),
                **stats(patches@m.T,image)))
        test('base',o[6],m)
        other=shots[i^1]
        for label,x,y in [('red +0.1%',a,g*[1.001,1,1]),('blue -0.1%',a,g*[1,1,.999]),
                           ('ccm +0.0001',a+np.diag([.0001,0,0]),g),
                           ('other CCM',np.array(other['frameMatrix']),g),('other WB',a,np.array(other['wb'])),
                           ('ISO only',a,g),('exposure only',a,g)]:
            v=cpu.profile([(p,a)],x,y)
            test(label,v[6],v[17:26].reshape(3,3) if v[5] else x,y)
            if 'only' in label:assert np.array_equal(o,v)
        for label,flags in [('no pair',2),('no profile',1),('paired HSM',7)]:
            w,matrix=authority(cpu,a,f,o[3],flags)
            assert w==int(flags!=1) and peak(matrix-(a if flags==1 else f))<1e-6
            test(label,w,matrix)
        test('fit +0.001',*authority(cpu,a,f,o[3]+.001,3))
        # Isolate the interpolation coefficient from the WB estimator. Same normalized
        # F/CC convention as the DNG solver. Only the mix is perturbed.
        for change in (-10,10):
            kelvin=o[4]+change
            if (p['CalibrationIlluminant1'][0],p['CalibrationIlluminant2'][0]) not in [(17,21),(21,17)]:continue
            u=cpu.lib.weight(p['CalibrationIlluminant1'][0],p['CalibrationIlluminant2'][0],int(round(kelvin)))
            def interp(v):
                pcs=np.array([.3457,.3585,.2958])/.3585
                ff=[np.reshape(p['ForwardMatrix'+n],(3,3)) for n in '12']
                l,h=[b*(pcs/b.sum(1))[:,None] for b in ff]
                H=np.linalg.inv(np.diag(p['AnalogBalance'] or [1]*3)@np.reshape(v*np.array(p['CameraCalibration1'])+(1-v)*np.array(p['CameraCalibration2']),(3,3)))
                return (v*l+(1-v)*h)@np.diag(1/(H@(1/g)))@H@np.diag(1/g)
            test('CCT '+str(change),*authority(cpu,a,f@np.linalg.solve(interp(o[2]),interp(u)),o[3],3))
        assert not cpu.profile([(p,a)],a,g,sensor=-1)[0]
        test('wrong sensor',0.,a)
        rows.append(row)
    return rows

def measure(cpu,result):
    cpu.lib.weight.restype=ct.c_float
    errors=[]
    for kelvin in range(2500,7501):
        ref=np.clip((1/kelvin-1/6500)/(1/2850-1/6500),0,1)
        errors.append(max(abs(cpu.lib.weight(17,21,kelvin)-ref),abs(cpu.lib.weight(21,17,kelvin)+ref-1)))
    assert max(errors)<1e-6
    sensor=t.profiles['tele']
    m,g,*_=r.profile(sensor)
    bad=dict(sensor,CameraCalibration1=np.diag([1,1,.00001]).ravel().tolist(),
             CameraCalibration2=np.diag([1,1,.00001]).ravel().tolist())
    assert not cpu.profile([(bad,m)],m,g)[5]
    assert len(result['matrices']['fallback'])==8 and max(x['greyDE00'] for x in result['matrices']['fallback'])<.1
    return dict(static=static(),adaptation=cats(cpu),awb=scenes(cpu),shots=recorded(cpu),
                reciprocalMax=max(errors),historicalAuthority=.878758,patches=patches)

