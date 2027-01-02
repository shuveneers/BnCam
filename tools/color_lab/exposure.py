# Production JVM exposure control, closed-loop sensor simulation and radiometric gates.
import csv, json, os, subprocess as sp
from collections import defaultdict
import numpy as np
from host import KT,LAB,BIN,cached,compiler

def probe(out):
    java,std,cp,android=compiler()
    names='CameraControlPolicy SpatialMetering RawPreviewMotionMeter BnAutoRawMeter BnAutoExposureEngine BnAutoExposureTrajectory BnAutoFlickerSafetyPolicy RawIlluminationChangePolicy RawFlickerConstraint DefaultRawExposureAllocator DefaultRawMeteringArchitecture DefaultRawShutterManualFallbackPolicy'
    src=[KT/'capture'/(n+'.kt') for n in names.split()]+[LAB/'ExposureProbe.kt']
    jar=BIN/'exposure.jar'
    cached(jar,src,[java,'-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-cp',str(std),'-d',jar,*src])
    areas=sorted(set([0,.0001,.001,.0025,.0049,.004999,.005,.005001,.0051,.0075,.01,.02,.03,.04,.0499,.049999,.05,.050001,.0501,.075,.1,.25,.5,.9]+[round(x+i*1e-6,6) for x in [.005,.05] for i in range(-500,501)]))
    with (out/'probe.csv').open('w') as f:
        sp.run([java,'-Xmx768m','-cp',os.pathsep.join(map(str,[jar,std])),'ExposureProbeKt'],text=True,
            input=''.join(str(a)+'\n' for a in areas),stdout=f,check=True)

def analyze(out):
    groups=defaultdict(list)
    sweep=[]
    regions=[]
    allocations=[]
    for row in csv.reader((out/'probe.csv').open()):
        kind,*fields=row
        if kind=='S':
            area,p,gain,limit,step,ns,iso,prod=map(float,fields)
            # Frozen scalar historical equations checked against measured 5D JVM fixtures.
            old=0 if area<.005 else min(2,.35+1.65*(area-.005)/.045)
            oldstep=-min(1.5,.72*old) if area>=.05 else -min(.18,.35*old)
            t=min(area/.20,1)
            mid=.18*prod/1e9
            def snr(y):return y/np.sqrt(4e-5*y+.000175**2+1/(12*4095**2))
            sweep.append(dict(area=area,oldPenalty=old,oldStep=oldstep,smoothstep=2*t*t*(3-2*t),
                softKnee=2*(1-np.exp(-(area/.12)**2)),penalty=p,target=1e9*2**(-p),gain=gain,
                limit=limit,step=step,shutter=ns,iso=iso,product=prod,realized=np.log2(prod/1e9),
                mid=mid,subjectSnr=snr(mid),shadowSnr=snr(mid/8),oldSubjectSnr=snr(.18*2**oldstep)))
        if kind=='F':
            hz,i,ns,iso,residual=fields
            allocations.append(dict(hz=hz,ev=int(i)/30,ns=int(ns),iso=int(iso),residual=float(residual)))
        if kind=='M':
            mode,n,tap,boxes=fields
            rects=[list(map(float,x.split(':'))) for x in boxes.split('|') if x]
            assert len(rects)<=int(n)
            for x,y,r,b,w in rects:
                assert 0<=x<r<=1 and 0<=y<b<=1 and 0<w<=1000
            if rects and tap=='true':
                x,y,r,b,_=rects[-1]
                assert x<=.82<=r and y<=.24<=b
            regions.append(dict(mode=mode,limit=int(n),tap=tap=='true',regions=rects))
        if kind=='T':
            name,closed,fps,delay,*data=fields
            groups[name,closed,int(fps),int(delay)].append(list(map(float,data)))
    by={r['area']:r for r in sweep}
    assert len(sweep)>2000 and len(groups)==96
    assert np.min(np.diff([q['penalty'] for q in sweep]))>=0
    assert np.max(np.diff([q['step'] for q in sweep]))<1e-6
    for cutoff in (.005,.05):
        for metric in ('penalty','gain','limit','step','realized'):
            assert max(abs(by[cutoff][metric]-by[round(cutoff+d,6)][metric]) for d in (-1e-6,1e-6))<.01
    assert by[.01]['penalty']<.1 and by[.02]['penalty']<.2 and by[.25]['step']<-1
    assert max(abs(r['residual']) for r in allocations)<.03
    assert len(regions)==32
    rows=[]
    for (name,closed,fps,delay),data in groups.items():
        a=np.array(data)
        assert np.isfinite(a).all() and len(a)==fps*8
        ev=np.log2(a[:,1]*a[:,2]/1e9)
        req=np.log2(a[:,3]/1e9)
        stable=slice(int(4.5*fps),5*fps)
        recovery=slice(7*fps,8*fps)
        diff=np.diff(req[stable])
        alt=int(((diff[:-1]*diff[1:]<0)&(abs(diff[:-1])>.10)&(abs(diff[1:])>.10)).sum())
        rows.append(dict(name=name,closed=closed=='true',fps=fps,delay=delay,first=req[2*fps]-req[2*fps-1],
            settled=float(ev[stable].mean()),range=float(np.ptp(ev[stable])),alternations=alt,
            end=float(ev[recovery].mean()),endRange=float(np.ptp(ev[recovery])),
            goal=float(np.median(np.log2(a[stable,4]/1e9))),penalty=float(-a[stable,5].mean()),
            touch=float(a[stable,6].mean()),roomSignal=float(a[stable,8].mean()),
            snr=float(a[stable,9].mean()),shadowSnr=float(a[stable,10].mean()),
            chromaSigma=float(a[stable,11].mean()),trace=ev[::max(1,fps//10)].tolist()))
    for fps in (20,30):
        d={q['name']:q for q in rows if q['closed'] and q['fps']==fps}
        for name,limit in [('tv1',.10),('tv2',.20)]:
            for field in ('first','settled','end'):
                assert abs(d['grey'][field]-d[name][field])<limit
            assert d[name]['snr']>=.99*d['grey']['snr']
        assert d['tapDark']['touch']>0>d['tapLight']['touch']
        assert len({round(d['meter'+str(i)]['settled'],2) for i in range(4)})==4
        for name,q in d.items():
            if name!='pan':
                assert q['alternations']==0 and q['endRange']<.10, (name,fps,q['endRange'])
            if name in ('sky','sunlitSky','window','silhouette','entry','corner','lamp','tree'):
                assert q['range']<.10, (name,fps,q['range'])
            if name in ('daylight','interior','switch'):
                assert abs(q['settled']-q['goal'])<.10 and q['range']<.1
    return dict(sweep=sweep,sequences=rows,regions=regions,allocations=allocations)

def tone_checks(cpu,gpu):
    from reference import Y
    grey=[0,.001,.005,.01,.025,.045,.09,.18,.4,.6,.75,1,1.5]
    scene=np.repeat(np.array(grey)[:,None],3,1)
    ramp=np.repeat(np.linspace(0,1.6,65537)[:,None],3,1)
    response=[]
    raw=np.tile(np.round(np.linspace(0,1023,256)),(128,1))
    inputs=np.broadcast_to(scene,(16,len(scene),3)).copy()
    for setting in (0,.25,.5,.75,1,1.075,1.15):
        output=cpu.render(scene,tone=setting)[:,18]
        curve=cpu.render(ramp,tone=setting)[:,18]
        gpuValues=gpu.tone(inputs,tone=setting)[0,:,0]
        preview=gpu.preview(raw,auto=True,tone=setting)
        if not setting:
            hist=gpu.hist.copy()
            base=output.copy()
        assert np.array_equal(gpu.hist,hist)
        assert np.min(np.diff(curve))>=-1e-6 and np.max(np.abs(gpuValues-output))<2e-6
        assert abs(output[7]-.18)<1e-6 and output[0]==0
        if setting:
            assert output[5]>base[5] and output[10]<base[10]
        response.append(dict(tone=setting,input=grey,linear=output.tolist(),maxShaderDelta=float(max(abs(gpuValues-output))),
            previewCodes=np.round(preview[64,::16,1]*255).tolist()))
    assert response[-1]['linear'][5]>response[4]['linear'][5]
    assert response[-1]['linear'][10]<response[4]['linear'][10]
    assert np.array_equal(cpu.render(scene,tone=2),cpu.render(scene,tone=1.15))
    controls=[]
    for bp in (0,.30,.60):
        for wp in (0,.39,.60):
            for exposure in (0,-.35):
                scale=2**exposure
                img=cpu.render(scene*scale,bp=bp,wp=wp)[:,18:21]
                rgb=cpu.render(np.array([[.09,.04,.016],[.055,.15,.07],[.15,.42,.88]])*scale,bp=bp,wp=wp)[:,18:21]
                controls.append(dict(bp=bp,wp=wp,acquisitionEv=exposure,linear=(scene[:,0]*scale).tolist(),
                    luminance=(img@Y).tolist(),black=int((img.max(1)<=0).sum()),white=int((img.min(1)>=1).sum()),
                    chroma=np.ptp(rgb,axis=1).tolist()))
    # Change only the upper field. The lower half has trees, ground and
    # diffuse grey. A different sky must not change its tone or metering.
    balance=[]
    guided=[]
    for strength in [0,.5,1.0]:
        ground=None
        for sky in [.18,.80,1.2,3.0]:
            rgb=np.zeros((128,128,3))
            rgb[:56]=np.array([.55,.8,1.0])*sky
            rgb[56:,:48]=[.023,.055,.014]
            rgb[56:,48:92]=[.07,.045,.02]
            rgb[56:,92:]=.18
            rendered=gpu.tone(rgb,tone=strength)
            if ground is None:ground=rendered[56:].copy()
            delta=float(abs(rendered[56:]-ground).max())
            assert delta<1e-6
            balance.append(dict(tone=strength,sky=sky,trees=rendered[80,20].tolist(),
                soil=rendered[80,70].tolist(),grey=rendered[80,105].tolist(),
                skyRgb=rendered[20,20].tolist(),groundChange=delta))
            full=gpu.tone(rgb,fllf=[.7,0,.4,.7,.62,.1,.002],tone=strength)
            guided.append(dict(tone=strength,sky=sky,trees=float(full[80,20]@Y),
                soil=float(full[80,70]@Y),grey=float(full[80,105]@Y),skyY=float(full[20,20]@Y)))
    for i in range(4):
        base,mid,high=guided[i::4]
        for k in ('trees','soil'):
            assert base[k]<mid[k]<high[k]
        assert abs(high['grey']-base['grey'])<.001
        if base['sky']>=.8:
            assert high['skyY']<mid['skyY']<base['skyY']
    # Across bright skies, limit indirect changes from the multiscale base.
    for i in range(0,len(guided),4):
        for k in ('trees','soil','grey'):
            assert np.ptp(np.log2([r[k] for r in guided[i+1:i+4]]))<.075
    # Exercise the actual pyramid-guided RAW tone path and its SNR guard.
    local=[]
    for level in (.002,.012,.025,.045,.09,.18):
        x=np.full((128,128,3),level)
        x[:48]=.80
        # Run the guide with the legacy local correction disabled to isolate
        # Tone, then repeat with the same nonzero FLLF on both sides.
        y=gpu.tone(x,fllf=[0,0,0,0,.62,.1,.002],tone=1)
        params=[.7,0,.4,.7,.62,.1,.002]
        full=gpu.tone(x,fllf=params,tone=1)
        legacy=gpu.tone(x,fllf=params,tone=0)
        z=gpu.tone(x,tone=1)
        local.append(dict(input=level,ground=float(y[100,65,0]),withoutGuide=float(z[100,65,0]),
                          sky=float(y[15,65,0]),full=float(full[100,65,0]),legacy=float(legacy[100,65,0]),
                          fullSky=float(full[15,65,0]),legacySky=float(legacy[15,65,0])))
    assert local[2]['ground']>1.10*local[2]['withoutGuide']
    assert abs(local[-1]['ground']-.18)<1e-5
    assert np.ptp([r['sky'] for r in local])<.001
    assert abs(local[-1]['full']-local[-1]['legacy'])<.001
    assert local[2]['full']>local[2]['legacy']
    assert all(r['fullSky']<r['legacySky'] for r in local)
    # Centre at a multiple of 64 so every octave has mirror symmetry.
    y,x=np.indices((385,385))
    symmetry={}
    for label,field in (("band",np.where(abs(x-192)<85,.068,.018)),
                        ("ramp",.013+abs(x-192)*.0004),
                        ("disk",np.where((x-192)**2+(y-192)**2<109**2,.033,.24))):
        rgb=np.repeat(field[...,None],3,axis=2)
        out=gpu.tone(rgb,fllf=params,tone=1)
        symmetry[label]=float(np.max(np.abs(out-out[:,::-1])))
        assert symmetry[label]<1.e-5
    return dict(tone=response,controls=controls,balance=balance,guided=guided,local=local,symmetry=symmetry)

def run(cpu,out):
    from gpu import Vulkan
    probe(out)
    results=analyze(out)
    results.update(tone_checks(cpu,Vulkan(cpu)))
    (out/'results.json').write_text(json.dumps(results,indent=2,allow_nan=False))
    print('Exposure checks PASS',out)
