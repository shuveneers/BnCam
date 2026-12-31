"""Photographic rendering experiments. Inputs are signed linear sRGB D65."""
import numpy as np
import reference as r, targets
from time import perf_counter
Y=np.array([.2126,.7152,.0722])
def smooth(a,b,z):
    t=np.clip((z-a)/(b-a),0,1)
    return t*t*(3-2*t)
def knee(ratio,k):
    x=np.maximum(0,ratio-k)
    return np.where(ratio<=k,1,(k+(1-k)*x/np.maximum(1e-14,1-k+x))/np.maximum(1e-14,ratio))
def yv(x):return (x@Y)[...,None]
def occupancy(x):
    y=yv(x)
    return np.maximum((x.max(-1,keepdims=True)-y)/np.maximum(1e-12,1-y),
                      (y-x.min(-1,keepdims=True))/np.maximum(1e-12,y))
def chroma(x):return r.chroma(r.ok(x))
def degree(x,z):
    a,b=r.ok(x),r.ok(z)
    use=(r.chroma(a)>.02)&(r.chroma(b)>.02)
    return abs(r.dh(a[use],b[use]))
def summary(a):
    x=np.asarray(a)
    if not x.size:return None
    assert np.isfinite(x).all()
    return dict(median=float(np.median(x)),p95=float(np.percentile(x,95)),worst=float(np.max(x)),mean=float(np.mean(x)))
def measures(ref,z):
    a,b=r.ok(ref),r.ok(z)
    c,d=r.chroma(a),r.chroma(b)
    mask=(c>.02)&(a[...,0]>.05)
    inside=r.inside(ref)&r.inside(z)
    return dict(n=len(ref),hue=summary(degree(ref,z)),dY=summary(abs((ref-z)@Y)),
        dL=summary(abs(a[...,0]-b[...,0])),C=summary(d),dC=summary(abs(d-c)),relative=summary(d/np.maximum(b[...,0],1e-6)),
        retention=summary(d[mask]/c[mask]),occupancy=summary(occupancy(z)),outside=float((~r.inside(z)).mean()),
        atLimit=float(np.any((z<=0)|(z>=1),axis=-1).mean()),countDE=int(inside.sum()),
        de=summary(r.de00(r.lab(ref[inside]),r.lab(z[inside]))))
def bound(x,t):
    # Reference: maintain C/L under scalar exposure, truncate only infeasible excursions.
    y=yv(x)
    d=x-y
    room=np.min(np.where(d>0,(1-t)/np.maximum(d,1e-14),t/np.maximum(-d,1e-14)),axis=-1,keepdims=True)
    return t+np.minimum(room,t/np.maximum(y,1e-12))*d
def cmax(lab):
    # Constant Oklab L and angle, independent double-precision sRGB boundary.
    u=lab[...,1:]/np.maximum(1e-14,r.chroma(lab)[...,None])
    lo=np.zeros_like(lab[...,0])
    hi=np.full_like(lo,.6)
    for i in range(32):
        m=(lo+hi)/2
        test=r.invok(np.concatenate([lab[...,:1],u*m[...,None]],-1))
        ok=((test>=0)&(test<=1)).all(-1)
        lo,hi=np.where(ok,m,lo),np.where(ok,hi,m)
    return lo
def expand(z,sigma=.01,amount=.27,cut=.23,gate=3.0):
    # First-order relative Oklab response around neutral, evaluated without cube roots.
    y=yv(z)
    rg=z[...,:1]-z[...,1:2];bg=z[...,2:3]-z[...,1:2]
    ca=.1135116*rg+.04160037*bg
    cb=.0350474*rg-.14134951*bg
    c2=(ca**2+cb**2)/np.maximum(1e-8,y*y)
    spread=np.ptp(z,axis=-1,keepdims=True)
    snr=smooth(.001+sigma,.006+gate*sigma,spread)
    light=smooth(.001,.024,y)*(1-smooth(.70,.99,y))
    gain=1+amount*snr*light*(1-smooth(.62,.98,occupancy(z)))*(1-smooth(.0016,cut**2,c2))
    return y+(z-y)*gain
def scaled(x,t):
    return x*t/np.maximum(yv(x),1e-12)
def perceptual(x,t,soft):
    lab=r.ok(scaled(x,t))
    lab[...,:1]=np.clip(lab[...,:1],0,1)
    if not soft:return r.gamut(scaled(x,t))
    cap=cmax(lab)
    lab[...,1:]*=knee(r.chroma(lab)/np.maximum(cap,1e-12),.86)[...,None]
    return np.clip(r.invok(lab),0,1)
def shoulder(x,t,peakTone,fraction=.53,k=.90):
    y=yv(x)
    p=x.max(-1,keepdims=True)
    cap=peakTone+fraction*(1-peakTone)
    ratio=(p-y)*t/np.maximum(1e-12,y*(cap-t))
    return t+(x-y)*t/np.maximum(1e-12,y)*knee(ratio,k)
def matched():
    groups=[]
    for axis,level,c,x in targets.sweeps():
        warm=np.arange(20,110)
        use=r.inside(x)[warm]&r.inside(x)[warm+180]
        groups.append((axis,x[warm[use]],x[warm[use]+180]))
    return [(key,*[np.concatenate([z[i] for z in groups if z[0]==key]) for i in (1,2)]) for key in ('L','Y')]
def cases():
    names=['red','scarlet','orange','amber','gold','yellow','lime','wood','brown','skin','skin-light','blue','TV','LED']
    return names,np.array([[.9,.2,.2],[.93,.12,.04],[.90,.45,.20],[.91,.54,.07],[.86,.68,.12],[.90,.90,.20],
        [.74,.89,.12],[.275,.114,.044],[.09,.043,.016],[.37,.176,.105],[.73,.41,.30],[.13,.32,.88],[.19,.74,.94],[1.8,.05,.025]])
def prep(cpu,x):
    a=cpu.previous(x)
    return yv(a[...,6:9]),cpu.previous(np.repeat(x.max(-1,keepdims=True),3,axis=-1))[...,6:7]
def feasible_deficit(x,z,ref):
    want=chroma(ref)
    return float(np.maximum(0,want-chroma(z)).sum()/want.sum())
def optimize(cpu,data):
    # Nonnegative development samples. Frozen DNG replays and complementary illuminants are held out.
    rng=np.random.default_rng(108)
    warm=cases()[1][:7]
    highlights=(warm[None]*np.linspace(.84,1.08,60)[:,None,None]).reshape(-1,3)
    x=np.vstack((data['cube'][::2],data['chart'][::2],highlights))
    t,p=prep(cpu,x)
    ref=bound(x,t)
    flat=np.maximum(0,rng.normal(size=(4096,3))*[.006,.003,.008]+[.019]*3)
    old=cpu.previous(flat,sigma=.01)[:,18:21]
    def noise(z):return np.sqrt(np.mean(np.var(z[:,[0,2]]-z[:,1:2],axis=0)))
    groups=matched()
    rows=[]
    for fraction in (.3,.42,.53,.65):
        for k in (.8,.90,.95):
            tone=shoulder(x,t,p,fraction,k)
            for amount in (.19,.25,.30,.35):
                z=expand(tone,amount=amount)
                j=-len(highlights)
                hu=degree(ref,z)
                noiseRatio=noise(expand(flat,amount=amount))/noise(old)
                valid=occupancy(ref).ravel()<.65
                c0=chroma(ref)
                mask=valid&(c0>.02)
                lift=np.median(chroma(z)[mask]/c0[mask])-1
                rows.append(dict(fraction=fraction,knee=k,amount=amount,hue95=np.percentile(hu,95),
                   dC=abs(chroma(z)-c0).mean(),deficit=feasible_deficit(x[j:],z[j:],ref[j:]),noiseRatio=noiseRatio,
                   midLift=lift,peak=np.max(z),min=np.min(z)))
    return rows
def strategy(cpu,data):
    # Complementary samples, illuminants and a denser cube than used in development.
    cube=np.stack(np.meshgrid(*([np.arange(33)/32]*3),indexing='ij'),axis=-1).reshape(-1,3)
    x=np.vstack([cube,cases()[1],data['chart'][1::2],data['extended']])
    x=x[(x.min(-1)>=0)&(x.max(-1)<=1)]
    t,p=prep(cpu,x)
    ref=bound(x,t)
    variants={'A · 5E':lambda:cpu.previous(x)[:,18:21],
      'B · warmtefilter uit':lambda:cpu.previous(x,flags=2)[:,18:21],
      'C · nieuwe betrouwbaarheid':lambda:expand(cpu.previous(x)[:,6:9]),
      'D · lineaire grens':lambda:ref.copy(),
      'E · Oklab':lambda:perceptual(x,t,False),
      'F · Oklab Cmax':lambda:perceptual(x,t,True),
      'G · nieuwe schouder':lambda:cpu.render(x,flags=8)[:,18:21],
      'H · 5F':lambda:cpu.render(x)[:,18:21]}
    scores=[]
    for name,fn in variants.items():
        start=perf_counter()
        z=fn()
        ms=1000*(perf_counter()-start)
        scores.append(dict(name=name,labMs=ms,deficit=feasible_deficit(x,z,ref),**measures(ref,z)))
    return scores

def stress(cpu):
    n,swatches=cases()
    x=np.arange(4097)/1024
    rgb=swatches[:,None,:]*x[None,:,None]
    steps=np.arange(360)
    q=np.stack((np.full(360,.64),.092*np.cos(np.deg2rad(steps)),.092*np.sin(np.deg2rad(steps))),-1)
    chart=r.invok(q)
    highlights=(swatches[None,:7]*np.linspace(.85,1.10,101)[:,None,None]).reshape(-1,3)
    t,_=prep(cpu,highlights)
    ref=bound(highlights,t)
    rows=[]
    for name,run in [('5E',cpu.previous),('5F',cpu.render)]:
        ramp=run(rgb)[:,:,18:21]
        tone=run(highlights)[:,6:9]
        out=run(highlights)[:,18:21]
        ring=run(chart)[:,18:21]
        d=np.diff(ramp,axis=1)
        hd=r.dh(r.ok(ring),r.ok(np.roll(ring,-1,axis=0)))
        sample=run(swatches)
        rows.append(dict(name=name,deficit=feasible_deficit(highlights,out,ref),toneDeficit=feasible_deficit(highlights,tone,ref),
            high=measures(ref,out),rampMinDy=float((d@Y).min()),rampMin=float(d.min()),maxStep=float(np.max(abs(d))),
            fallByPatch=np.min(d,axis=(1,2)),wrap=hd[-1],adjacent=summary(abs(hd)),swatches=sample[:,18:21],
            k=sample[:,4],swatchC=chroma(sample[:,18:21]),sceneC=chroma(swatches),
            neutralPeak=np.max(np.ptp(run(np.stack([x]*3,-1))[:,18:21],axis=-1))))
    return rows

def noise_cases(cpu):
    rng=np.random.default_rng(5501)
    out=[]
    for label,mean in [('black',[.004]*3),('neutral',[.024]*3),('wall',[.12]*3),('bright',[.78]*3),
        ('fabric',[.034,.024,.044]),('wood',[.065,.038,.019]),('skin',[.34,.19,.12]),('orange',[.54,.21,.05])]:
        for level,sigma in [('clean',.001),('low',.01),('tele',.04)]:
            # Add asymmetric common and independent noise after the 5E transform.
            eps=rng.normal(size=(8192,4))*sigma
            raw=np.asarray(mean)+eps[:,:3]*np.array([.78,.42,1.03])+eps[:,3,None]*.45
            def rms(x):
                return np.sqrt(np.mean(np.var(x[:,[0,2]]-x[:,1:2],axis=0)))
            a,b=[run(raw,sigma=sigma)[:,18:21] for run in (cpu.previous,cpu.render)]
            out.append(dict(region=label,noise=level,before=rms(a),after=rms(b),ratio=rms(b)/rms(a),
                beforeC=chroma(a.mean(0)),afterC=chroma(b.mean(0)),meanY=yv(b).mean()))
    return out

def lift(x,z,sigma,amount,lightEnd,gate=4.5):
    spread=np.ptp(z,axis=-1,keepdims=True)
    sat=np.maximum(spread/np.maximum(z.max(-1,keepdims=True),.0001),
        np.ptp(x,axis=-1,keepdims=True)/np.maximum(x.max(-1,keepdims=True),.0001))
    y=yv(z)
    weight=smooth(.002+1.6*sigma,.005+gate*sigma,spread)*smooth(.005,lightEnd,y)*(1-smooth(.66,.95,y))
    risk=np.maximum(sat,occupancy(z))
    return y+(z-y)*(1+amount*weight*(1-smooth(.45,.98,risk)))

def iteration(cpu):
    # Second stage. Optimise on asymmetric noise and the fixed development grid.
    rng=np.random.default_rng(5501)
    groups=[]
    for base in [[.004]*3,[.024]*3,[.12]*3,[.78]*3,[.034,.024,.044],[.065,.038,.019],[.34,.19,.12],[.54,.21,.05]]:
        for s in [.001,.01,.04]:
            eps=rng.normal(size=(8192,4))*s
            x=np.asarray(base)+eps[:,:3]*np.array([.78,.42,1.03])+eps[:,3,None]*.45
            def rms(a):return np.sqrt(np.mean(np.var(a[:,[0,2]]-a[:,1:2],axis=0)))
            groups.append((x,cpu.render(x,sigma=s)[:,6:9],s,rms(cpu.previous(x,sigma=s)[:,18:21])))
    curves=[]
    xx=np.stack(matched()[0][1:])
    tone=cpu.render(xx)[...,6:9]
    for amount in [.19,.21,.22,.23,.25,.275]:
        for floor in [.028,.045,.055,.065,.075]:
            change=[rms(lift(x,z,s,amount,floor))/orig for x,z,s,orig in groups]
            warm,cool=np.mean(chroma(lift(xx,tone,.01,amount,floor))/chroma(xx),axis=1)
            curves.append(dict(amount=amount,floor=floor,noiseMax=max(change),noiseDark=max(change[:9]+change[12:]),
                fabric=change[12],skin=change[18],wood=change[16],warm=warm,cool=cool))
    return curves

def photo_change(cpu,scene,out,sigma,reserve):
    old=cpu.previous(scene,sigma,reserve)[...,18:21]
    a,b=r.ok(old),r.ok(out)
    c,d=r.chroma(a),r.chroma(b)
    h=r.hue(a)
    rows={}
    for name,lo,hi in [('red',350,380),('orange',20,60),('yellow',60,110),('green',110,175),('cyan',175,230),('blue',230,290),('magenta',290,350)]:
        use=((h-lo)%360<hi-lo)&(c>.02)
        rows[name]=[int(use.sum()),float(c[use].sum()),float(d[use].sum())]
    high=(scene.max(-1)>.75)&(scene.min(-1)>=0)&(c>.02)
    return dict(oldC=float(c.mean()),newC=float(d.mean()),maxDY=float(abs((old-out)@Y).max()),
        deltaY=float(((out-old)@Y).mean()),dHueMean=r.mean(degree(old,out)),bins=rows,
        highlights=[int(high.sum()),float(c[high].sum()),float(d[high].sum())],
        changedCodes=float(np.mean(abs(r.encode(old)-r.encode(out))))*255)

def jpeg_probe(cpu,gpu,data,out):
    import sys,io
    from PIL import Image,JpegImagePlugin
    from host import BASE
    sys.path.insert(0,str(BASE/'codec'))
    import cv2
    patterns=np.repeat(np.repeat(np.vstack((data['chart'],data['warm'])).reshape(6,6,3),48,0),48,1)
    # Include a non-DCT-aligned edge at equal linear luminance.
    x=np.arange(288)
    colors=np.array([[.46,.133,.05],[.046,.205,.56]])
    colors[1]*=(colors[0]@Y)/(colors[1]@Y)
    edge=colors[(x>=141).astype(int)]
    scene=np.vstack([patterns,np.tile(edge,(76,1,1))])
    developed=gpu.tone(scene) if gpu else cpu.render(scene)[...,18:21]
    codes=gpu.publish(developed) if gpu else np.rint(r.encode(developed)*255).astype('u1')
    np.save(out/'before_encode_bgr.npy',np.ascontiguousarray(codes[...,::-1]))
    Image.fromarray(codes).save(out/'before_encode.png')
    result=dict(version=cv2.__version__,quality=98,fullRange=[int(codes.min()),int(codes.max())],tests=[])
    for mode,sampling in [('444',cv2.IMWRITE_JPEG_SAMPLING_FACTOR_444),('420',cv2.IMWRITE_JPEG_SAMPLING_FACTOR_420)]:
        ok,blob=cv2.imencode('.jpg',codes[:,:,::-1],[cv2.IMWRITE_JPEG_QUALITY,98,cv2.IMWRITE_JPEG_SAMPLING_FACTOR,sampling,cv2.IMWRITE_JPEG_OPTIMIZE,0])
        assert ok
        (out/('codec'+mode+'.jpg')).write_bytes(blob.tobytes())
        header=Image.open(io.BytesIO(blob))
        assert JpegImagePlugin.get_sampling(header)==(0 if mode=='444' else 2)
        decoded=cv2.imdecode(blob,cv2.IMREAD_COLOR)[...,::-1]
        a,b=[r.decode(x/255.) for x in (codes,decoded)]
        for label,idx in [('flat',np.s_[24:288:48,24::48]),('edge',np.s_[304:350,137:145])]:
            u,v=[z[idx].reshape(-1,3) for z in [a,b]]
            result['tests'].append(dict(sampling=mode,region=label,errors=summary(abs(codes[idx].astype(float)-decoded[idx])),**measures(u,v)))
    ramp=np.linspace(0,1,256).reshape(1,-1,1)*np.ones(3)
    if gpu:
        pub=gpu.publish(ramp)
        result['rampEndpoints']=[int(pub.min()),int(pub.max())]
        result['transferMax']=float(abs(pub-255*r.encode(ramp)).max())
        assert result['rampEndpoints']==[0,255] and result['transferMax']<1.1
    return result

def extra(cpu,gpu,data,out):
    a=data['signed']
    x=np.vstack((a,data['cube'],data['warm'],data['clipping'].reshape(-1,3)))
    lab=r.ok(x)
    xyzError=np.max(np.abs(r.invok(lab)-x))
    scaleError=np.max(np.abs(r.ok(2.7*x)-np.cbrt(2.7)*lab))
    assert max(xyzError,scaleError)<1e-10
    q=dict(roundTrip=xyzError,scale=scaleError,stress=stress(cpu),noise=noise_cases(cpu),
           methods=strategy(cpu,data),initialSearch=optimize(cpu,data),refinement=iteration(cpu),responseSearch=response(cpu),
           jpeg=jpeg_probe(cpu,gpu,data,out),groups=[],illumination=[],stages=[],gradients=[],screen=[])
    assert q['stress'][1]['deficit']<.5*q['stress'][0]['deficit']
    assert q['stress'][1]['rampMinDy']>=-2e-6 and q['stress'][1]['neutralPeak']<1e-6
    assert max(i['ratio'] for i in q['noise'])<1.05
    for axis,a,b in matched():
        means=[]
        for run in (cpu.previous,cpu.render):
            means.append([float(np.mean(chroma(run(z)[:,18:21])/chroma(z))) for z in (a,b)])
        q['groups'].append(dict(axis=axis,before=means[0],after=means[1]))
        assert abs(means[1][0]-means[1][1])<.01
    for l in [.18,.38,.55,.72,.90]:
        h=np.radians(np.arange(360))
        lab=np.stack((np.full_like(h,l),np.cos(h),np.sin(h)),1)
        limit=cmax(lab)
        for frac in [.25,.5,.75,.98]:
            c=lab.copy()
            c[:,1:]*=limit[:,None]*frac
            rgb=r.invok(c)
            z=cpu.render(rgb)[:,18:21]
            q['gradients'].append(dict(L=l,occupancy=frac,hue=summary(degree(rgb,z)),dY=summary(abs((rgb-z)@Y)),
                steps=summary(np.linalg.norm(np.diff(r.ok(z),axis=0),axis=-1)),wrap=float(np.linalg.norm(r.ok(z[-1])-r.ok(z[0])))))
    for i,(name,w,*_) in enumerate(r.lights()):
        rgb=data['XYZ_'+name]@r.cat(w,r.D65).T@r.INV.T
        t,_=prep(cpu,rgb)
        ref=bound(rgb,t)
        q['illumination'].append(dict(name=name,split='holdout' if i%2 else 'development',
            before=measures(ref,cpu.previous(rgb)[:,18:21]),after=measures(ref,cpu.render(rgb)[:,18:21])))
    for name,raw,yuv in [('wall',[134,100,60],[169,101,47]),('shelf',[22,18,27],[9,6,9]),('light',[174,144,102],[203,162,102])]:
        u,v=r.decode(np.array([raw,yuv])/255.)
        q['screen'].append(dict(name=name,Yraw=u@Y,Yyuv=v@Y,Craw=chroma(u),Cyuv=chroma(v),
            hue=float(r.dh(r.ok(u),r.ok(v))),atRawY=chroma(v*(u@Y)/(v@Y))))
    q['exposures']=ramps(cpu)
    q['colouredNoise']=coloured_noise(cpu)
    return q

def response(cpu):
    # Second family of responses. Compare roll-off shape at fixed hue and
    # estimate RMS using the same samples as the final independent tests.
    rng=np.random.default_rng(5501)
    groups=[]
    for base in [[.004]*3,[.024]*3,[.12]*3,[.78]*3,[.034,.024,.044],[.065,.038,.019],[.34,.19,.12],[.54,.21,.05]]:
        for s in [.001,.01,.04]:
            eps=rng.normal(size=(8192,4))*s
            x=np.asarray(base)+eps[:,:3]*np.array([.78,.42,1.03])+eps[:,3,None]*.45
            def rms(a):return np.sqrt(np.mean(np.var(a[:,[0,2]]-a[:,1:2],axis=0)))
            groups.append((x,cpu.render(x,sigma=s)[:,6:9],s,rms(cpu.previous(x,sigma=s)[:,18:21])))
    xx=np.stack(matched()[0][1:])
    tone=cpu.render(xx)[...,6:9]
    cube=np.stack(np.meshgrid(*([np.arange(17)/16]*3),indexing='ij'),axis=-1).reshape(-1,3)
    col=cpu.render(cube)[:,6:9]
    target=bound(cube,yv(col))
    wall=np.array([[.15,.087,.055],[.22,.105,.067],[.11,.07,.045],[.33,.23,.14]])
    def features(x,z,s):
        y=yv(z)
        spread=np.ptp(z,axis=-1,keepdims=True)
        sat=np.maximum(spread/np.maximum(z.max(-1,keepdims=True),.0001),
            np.ptp(x,axis=-1,keepdims=True)/np.maximum(x.max(-1,keepdims=True),.0001))
        weight=smooth(.002+1.6*s,.005+4.5*s,spread)*smooth(.005,.055,y)*(1-smooth(.66,.95,y))
        return z,z-y,weight,sat,occupancy(z)
    feat=[features(x,z,s) for x,z,s,_ in groups]
    sweep=features(xx,tone,.01);test=features(cube,col,.01);sample=features(wall,wall,.01)
    rows=[]
    for start in [.21,.25,.29,.33,.37]:
        for amount in [.32,.36,.38,.40,.42]:
            for mix in [0,.15,.20,.25]:
                def eval_gain(z,axis,w,sat,edge):
                    lower=(yv(z)-z.min(-1,keepdims=True))/np.maximum(.0001,yv(z))
                    risk=np.maximum(edge,sat+mix*(lower-.5*sat))
                    return z+axis*(amount*w*(1-smooth(start,.98,risk)))
                norm=[rms(eval_gain(*p))/orig for p,(_,_,_,orig) in zip(feat,groups)]
                warm,cool=np.mean(chroma(eval_gain(*sweep))/chroma(xx),axis=1)
                hue=np.percentile(degree(target,eval_gain(*test)),95)
                gain=np.mean(chroma(eval_gain(*sample))/chroma(cpu.previous(wall)[:,18:21]))
                rows.append(dict(start=start,amount=amount,mix=mix,warm=warm,cool=cool,diff=abs(warm-cool),hue=hue,
                   noiseMax=max(norm),wood=max(norm[15:18]),skin=max(norm[18:21]),fabric=max(norm[12:15]),wall=gain))
    return rows

def ramps(cpu):
    rows=[]
    colors=np.random.default_rng(59).uniform(.02,1,(400,3))
    # -5 .. +3 EV and a uniformly spaced intensity ramp.
    u=colors[:,None]*np.linspace(.001,3,1024)[None,:,None]
    ev=np.linspace(-5,3,161)
    x=cases()[1][:,None]*2**ev[None,:,None]
    for sig in (0.,.01,.03,.05):
        for label,fn in [('5E',cpu.previous),('5F',cpu.render)]:
            z=fn(u,sigma=sig)[...,18:21]
            run=fn(x,sigma=sig)[...,18:21]
            rows.append(dict(sigma=sig,version=label,minimumStep=np.diff(z,axis=1).min(),
                peakDrop=np.max(np.maximum.accumulate(z,axis=1)-z),dy=np.diff(z@Y,axis=1).min(),
                ev=ev,curves=run,evStepY=np.diff(run@Y,axis=1).min()))
            if label=='5F':
                assert rows[-1]['peakDrop']<2e-6 and rows[-1]['evStepY']>=-2e-6
    return rows

def coloured_noise(cpu):
    """Report hot coloured flats separately, including the cost of restoring signal.
    The narrow blend is retained only as an offline counterfactual, using a saved host library when available.
    """
    from host import CPU,BIN
    import ctypes,sys
    tests=[('5E',cpu.previous),('5F',cpu.render)]
    frozen=BIN.parent/'near5f'/('lab.dll' if sys.platform=='win32' else 'liblab.so')
    if frozen.is_file():
        prior=CPU.__new__(CPU)
        prior.lib=ctypes.CDLL(str(frozen))
        tests.append(('narrow',prior.render))
    def contrast(x):
        v=x[:,[0,2]]-x[:,1:2]
        return dict(rms=np.sqrt(np.mean(np.var(v,axis=0))),signal=np.linalg.norm(v.mean(axis=0)),C=chroma(x.mean(axis=0)))
    rng=np.random.default_rng(4512)
    names,values=cases()
    extra=['pale','cream','wall','white']
    colors=np.vstack([values,[[.93,.84,.74],[.9,.75,.70],[.15,.087,.055],[.9,.9,.9]]])
    result=[]
    for label,mean in zip(names+extra,colors):
        for s in [.001,.01,.04]:
            e=rng.normal(size=(8192,4))*s
            x=mean+e[:,:3]*np.array([.78,.42,1.03])+e[:,3:]*.45
            samples={k:contrast(fn(x,sigma=s)[:,18:21]) for k,fn in tests}
            a,b=samples['5E'],samples['5F']
            ratio=b['rms']/a['rms']
            norm=ratio*a['signal']/b['signal'] if label!='white' else None
            result.append(dict(name=label,rgb=mean,sigma=s,samples=samples,ratio=ratio,relativeNoise=norm))
    assert max(x['ratio'] for x in result if x['name'] in ('pale','cream'))<1.4
    return result
