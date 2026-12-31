import io, re, csv
from PIL import Image
import numpy as np
import reference as r
import targets as t
from host import kotlin, SH, CPP, KT
from replay import norm
from scipy.ndimage import gaussian_filter
def metrics(a,b):return r.compare(a,b)
def peak(a):return float(np.max(np.abs(a)))
def matrix(cpu,gpu):
    pairs=[]
    for name,p in t.profiles.items():
        for i in ('1','2'):
            pairs.append((name,i,p['ForwardMatrix'+i]+p['CameraCalibration'+i]))
    j=kotlin([x+list((1/np.array(t.profiles[name]['AsShotNeutral']))[[0,1,1,2]])+[1,1,1] for name,_,x in pairs])
    m=np.array([[1.13,-.21,.08],[-.07,1.26,-.19],[.04,-.37,1.33]])
    assert peak(np.array(j['basis']).T-m)<1e-6
    assert j['owner']==['CAMERA2_EXACT','CAMERA2_RECENT']+['CAMERA2_GAINS']*4+['SCENE_FALLBACK']
    output=np.array(j['d50']).reshape(3,3)
    diff=peak(output-r.INV@r.cat(r.D50,r.D65))
    assert diff<.001
    result=dict(kotlin=j,bradfordMax=diff,cat16Max=peak(output-r.INV@r.cat(r.D50,r.D65,'CAT16')),fallback=[])
    for (name,i,x),v in zip(pairs,j['static']):
        p=t.profiles[name]
        f,cc=np.array(x).reshape(2,3,3)
        if v=='rejected':
            result['fallback'].append(dict(sensor=name,index=i,rejected=True))
            continue
        actual=np.reshape(v,(3,3))
        neutral=np.array(p['AsShotNeutral'])
        ic=np.linalg.inv(cc)
        wanted=output@f@np.diag(1/(ic@neutral))@ic@np.diag(neutral)
        assert peak(actual-wanted)<2e-6
        a=np.full((1,3),.18)
        result['fallback'].append(dict(sensor=name,index=i,post=actual,reference=wanted,
            condition={k:np.linalg.cond(np.reshape(p[k+i],(3,3))) for k in ('ColorMatrix','CameraCalibration','ForwardMatrix')},
            fallbackWhite=actual.sum(1),pairedWhite=wanted.sum(1),whiteUV=np.linalg.norm(r.uv(r.M@actual.sum(1))-r.uv(r.M@wanted.sum(1))),
            greyDE00=metrics(a@wanted.T,a@actual.T)['inGamutDE00']))
    # Static JNI and C++ transport, independent of the actual Vulkan arithmetic checks below.
    native=(CPP/'native-lib.cpp').read_text()
    preview=(CPP/'vulkan/VulkanRawPreviewBackend.cpp').read_text()
    still=(CPP/'vulkan/VulkanSpectraResidentDemosaicBackend.cpp').read_text()
    result['sourceChecks']={'read9':native.count('GetFloatArrayRegion(colorMatrixArray, 0, 9')>=2,
        'previewCopy':'std::copy(request.colorMatrix.begin(), request.colorMatrix.end(), push.ccm)' in preview,
        'stillCopy':all(f'push.ccm[{i}] = request.colorMatrix[{i}]' in still for i in range(9)),
        'columnRow':'getElement(column, row)' in (KT/'quality/RawColorTransformEngine.kt').read_text()}
    assert all(result['sourceChecks'].values())
    if gpu:
        # Distinguish M*W from W*M with nonsymmetric rows and nonuniform diagonal.
        src=np.resize(np.vstack([.32*np.eye(3),[.2,.17,.1]]),(31,37,3))
        g=np.array([1.5,1.,2.1])
        ref=(src*g)@m.T
        v=gpu.sensor(src,g,m)
        errors={'correct':peak(v-ref),'transposed':peak(v-(src*g)@m),'inverse':peak(v-(src*g)@np.linalg.inv(m).T),
            'wrongOrder':peak(v-(src@m.T)*g),'doubleWB':peak(v-(src*g*g)@m.T),'clamp':peak(v-np.maximum(ref,0)),
            'doubleCAT':peak(v-ref@(r.INV@r.cat(r.D50,r.D65)@r.M).T)}
        assert errors['correct']<2e-6 and min(list(errors.values())[1:])>.001,errors
        hsm=np.r_[[1,4,2,1,0,1,0,0,8],np.zeros(7),np.tile([0,1,1],8)]
        valid=np.clip(src+.1,.08,.54)
        result['identityHSM']=peak(gpu.sensor(valid,hsm=hsm)-valid)
        hsm[16::3]=5
        result['plus5HSM']=metrics(valid,gpu.sensor(valid,hsm=hsm))
        result['gpuMaxError']=errors
    return result

def awb(cpu):
    prior=[1.42321,1,2.51388]
    data=[]
    for scene in ('wall','diverse','mixed'):
        d=np.repeat(np.arange(192),32)
        shift={'wall':np.zeros_like(d),'diverse':(d%5-2)*.043,'mixed':(d%2-.5)*.74}[scene]
        g=.22+.02*(np.arange(len(d))%3)
        rgb=np.stack([g*np.exp(shift)/1.212,g,g*np.exp(-shift)/2.97],1)
        for i,k in enumerate(['exact','recent','gains','explicit','scene']):
            start=np.array(prior if i<4 else [1,1,1])
            o=cpu.awb(rgb,start,i)
            if i<4:assert peak(o[3:6]-start)<1e-6 and o[2]==0
            data.append(dict(scene=scene,owner=k,prior=start,unowned=float(o[0]),authority=float(o[2]),final=o[3:6],chroma=norm(rgb*o[3:6])))
    v=np.array([[825.,818,216]])
    return dict(cases=data,illustrativePatch=[norm(v*x) for x in (prior,[1.23825,1,2.90057])])
def core(cpu,gpu,data):
    a=data['cube']
    u=cpu.render(a)
    five=cpu.previous(a)
    loss=1-five[:,0]/five[:,1]
    fixtures=np.array([[.4,.2,.2],[.4,.3,.2],[.4,.4,.2],[.9,.45,.2],[.9,.9,.2],[.9,.2,.2]])
    f=cpu.render(fixtures)
    hist=cpu.render(np.repeat(data['ramps'][:,None],3,1))[:,18:21]
    neutral=peak(np.ptp(hist,axis=-1))
    v=u[:,18:21]
    assert np.isfinite(u).all() and neutral<1e-6 and r.inside(v).all()
    result=dict(factors5e=cpu.previous(fixtures)[:,4],affected=int((loss>0).sum()),below=int((u[:,0]<1).sum()),maxLoss=loss.max(),worst=a[loss.argmax()],
                factors=f[:,4],swatches=fixtures,display=f[:,18:21],inputVolume=r.volume(a),outputVolume=r.volume(v),
                neutralError=neutral,midGrey=cpu.render([[.18]*3],wp=.39)[0,18],volumeDefinition='convex hull Oklab',
                quantizedSteps=len(np.unique(np.rint(255*r.encode(cpu.render(data['grey'])[:,18])))))
    x=np.linspace(0,8,32769)
    y=cpu.render(np.repeat(x[:,None],3,axis=1))[:,18]
    result.update(minSlope=np.min(np.diff(y)),maxSecondDifference=peak(np.diff(y,2)))
    assert np.min(np.diff(y))>-1e-6
    if gpu:
        signed=np.concatenate([a,data['signed'],data['clipping'].reshape(-1,3),np.array([[np.inf,0,1],[np.nan,1,.1]])])
        signed=np.resize(signed,(113,123,3))
        tests=[]
        for setting in [{},{'wp':.39},{'bp':.4,'photo_contrast':.3,'sigma':.05,'res':.8}]:
            cpuout=cpu.render(signed,**setting)[...,18:21]
            g=gpu.tone(signed,**setting)
            assert np.isfinite(g).all() and np.isfinite(cpuout).all()
            e=peak(g-cpuout)
            codes=gpu.publish(g)
            pub=peak(codes-gpu.lut[(np.clip(g,0,1)*4096+.5).astype(int)])
            tests.append(dict(settings=setting,maxAbs=e,meanAbs=r.mean(abs(g-cpuout)),byteError=pub,
                halfInput=peak(gpu.tone(signed.astype('f2').astype('f'),**setting)-g)))
            assert e<.0002 and pub<=1,(e,pub)
        result['parity']=tests
    return result

def warm(cpu,data,out):
    groups=[]
    raw=[]
    for space,l,c,a in t.sweeps():
        mask=r.inside(a)
        for ev in (-1,0,1):
            x=a*2.**ev
            p=cpu.render(x)
            free=cpu.previous(x,flags=2)[:,18:21]
            prior=cpu.previous(x)[:,18:21]
            v=p[:,18:21]
            before,after=r.ok(x),r.ok(v)
            rel=r.chroma(after)/np.maximum(.002,r.chroma(before))
            delta=r.dh(before,after)
            delta[r.chroma(after)<.002]=np.nan
            pure=r.linear_bound(x,p[:,6:9]@r.Y)
            head=r.chroma(r.ok(pure))-r.chroma(r.ok(p[:,6:9]))
            raw.append(np.column_stack([np.full(360,space=='Y'),np.full(360,l),np.full(360,c),np.full(360,ev),np.arange(360),
                mask.astype(int),r.inside(x),rel,delta,p[:,2:6],p[:,21],r.chroma(r.ok(free))-r.chroma(r.ok(prior)),head,x@r.Y,v@r.Y]))
            for name,start in [('warm',20),('cool',200)]:
                idx=np.arange(start,start+90)
                j=idx[mask[idx]&mask[(idx+180)%360]]
                if len(j):
                    groups.append(dict(axis=space,L=l,C=c,EV=ev,group=name,count=len(j),
                        retention=r.mean(rel[j]),absHue=r.mean(abs(delta[j][np.isfinite(delta[j])])),gain=r.mean(p[j,5]),
                        releaseC=r.mean(r.chroma(r.ok(free[j]))-r.chroma(r.ok(prior[j]))),headroomC=r.mean(head[j])))
    raw=np.vstack(raw)
    np.savetxt(out/'sweep.csv',raw,fmt='%.9g',delimiter=',',comments='',
        header='fixedY,L_or_cuberootY,C,EV,hue,baseValid,exposedValid,retention,deltaHue,sceneSat,cone,opponent,baseline,outputGain,removeWarmDeltaC,feasibleDeltaC,inputY,outputY')
    selected=[]
    for axis in ['L','Y']:
        for exp in (-1,0,1):
            for k in ('warm','cool'):
                a=[d for d in groups if d['axis']==axis and d['EV']==exp and d['group']==k]
                selected.append(dict(axis=axis,EV=exp,group=k,n=sum(i['count'] for i in a),
                    **{field:np.average([i[field] for i in a],weights=[i['count'] for i in a]) for field in ('retention','absHue','gain','releaseC','headroomC')}))
    return dict(summary=selected,groups=groups),raw
def highlights(cpu,gpu):
    coverage=[0,.0001,.001,.005,.01,.02,.05,.1,.25]
    n=256
    y,x=np.indices((n,n))
    samples=[]
    hist=[]
    if gpu:
        for kind,bg,loc,light in [
             ('white',.18,(128,128),[2,2,2]),('corner',.18,(206,206),[2,2,2]),
             ('red',.18,(128,128),[3,.3,.2]),('warm',.03,(192,206),[4,1,.21]),
             ('window',.03,(128,128),[6,6,6]),('bright field',.72,(128,128),[1.2]*3),
             ('subclip',.12,(64,202),[.9]*3),('green',.18,(128,128),[.1,2,.1])]:
            dist=(x-loc[0])**2+(y-loc[1])**2
            rank=np.argsort(np.argsort(dist.ravel(),kind='stable')).reshape(dist.shape)
            for a in coverage:
                mask=rank<round(n*n*a)
                scene=np.where(mask[...,None],np.array(light),np.full(3,bg))
                # Separate clipped 10-bit sensor and post-WB extended scene experiments.
                raw=np.rint(np.clip(np.take_along_axis(scene,t.sites((n,n),'RGGB')[...,None],-1)[...,0],0,1)*1023)
                prev=gpu.preview(raw,auto=True)
                hist.append(gpu.hist.tolist())
                s=gpu.stats
                top=scene.max(axis=2)
                lum=scene@r.Y
                p50,p75,p95=np.percentile(lum,[50,75,95])
                p99=np.percentile(top,99,method='lower')
                res=float(cpu.reserve([[p99,np.percentile(np.ptp(scene,axis=2)/top,90),0]])[0])
                plan=cpu.local([p50,p75,p95,p99,100*np.mean(raw>=1023),np.mean(top>.90),.002,.95,bg<.06,0,p50<.06 and (p99>.92 or np.mean(top>1)>.0005)])
                fixed=gpu.tone(scene,res=res)
                local=gpu.tone(scene,res=res,fllf=plan) if plan[0] else fixed
                roi=np.s_[12:36,12:36]
                assert not mask[roi].any()
                def read(v):return float((v[roi]@r.Y).mean())
                if not a:baseline=read(fixed),read(local),read(r.decode(prev))
                delta=[np.log2(read(v)/base) for v,base in zip([fixed,local,r.decode(prev)],baseline)]
                samples.append(dict(kind=kind,area=a,actual=r.mean(mask),bg=bg,light=light,center=loc,
                    distance=np.hypot(*np.subtract(loc,[128,128])),rawClip=s['clipped']/s['samples'],
                    samples=s['samples'],previewReserve=s['reserve'],reserve=res,plan=plan,
                    stillEV=delta[0],localEV=delta[1],previewEV=delta[2],peakLocal=peak(local-fixed),
                    backgroundChroma=norm(local[roi]),medianCode=int(np.median(raw))))
    terms=[[float(a),.18] for a in sorted(set(coverage+[.004999,.005001,.049999]))]
    if hist:
        med=kotlin(hist)['meter']
        for d,(l,) in zip(samples,med):
            d['observed']=l
            # Normalize measured median to the corresponding no-highlight scene.
            if d['area']==0:anchor=l
            terms.append([d['rawClip'],.18*l/anchor])
    values=kotlin(terms)['ae']
    for d,v in zip(samples,values[len(terms)-len(samples):]):
        d['targetPenalty'],d['product'],d['stepEV'],d['stepNs'],d['stepISO']=v
    curves=[]
    for (a,l),v in zip(terms[:len(terms)-len(samples)],values):
        row=dict(area=a,penalty=v[0],target=v[1],step=v[2],ns=v[3],iso=v[4])
        for name,ctrl in [('neutral',{}),('black',dict(bp=.6)),('white',dict(wp=.39))]:
            x=cpu.render(np.array([[.045]*3,[.045*v[1]]*3]),**ctrl)[:,18]
            row[name]=r.encode(x)[1]*255
            row[name+'EV']=np.log2(max(x[1],1e-8)/x[0])
        curves.append(row)
    return dict(cases=samples,thresholds=curves)

def parity(cpu,gpu,data):
    if not gpu:return []
    results=[]
    controls={'neutral':{},'white +.39':dict(wp=.39),'black +.55':dict(bp=.55),'black -.4':dict(bp=-.4),
         'contrast':dict(photo_contrast=.4),'live contrast':dict(contrast=.4),'saturation UI +.7':dict(sat=0),
         'forced native +.7':dict(sat=.7),'combined':dict(wp=.39,bp=.35,photo_contrast=.3)}
    assert 'PROFILE_SATURATION_ENABLED = false' in (KT/'quality/RenderQualityConfig.kt').read_text()
    for name,p in t.profiles.items():
        m,g,*_=r.profile(p)
        patches=np.vstack([np.clip(data['chart'],.002,.94),data['warm'][:8],
                      np.array([[.04,.04,.04],[.18,.18,.18],[.48,.46,.44],[.08,.06,.045],
                                [.206,.19,.175],[.26,.23,.22],[.04,.055,.07],[.28,.32,.34]])])
        # Synthetic colour coordinates as post-WB camera values. Measure from quantized sites,
        # not ideal input. One patch centre per complete 16x16 tile.
        a=np.repeat(np.repeat(patches.reshape(5,8,3)/g,16,axis=0),16,axis=1)
        idx=t.sites(a.shape[:2],p['pattern'])
        black=t.field(p['BlackLevel'],idx.shape)
        raw=np.round(np.take_along_axis(a,idx[...,None],-1)[...,0]*(1023-black)+black)
        midpoint=np.s_[8::16,8::16]
        kargs=dict(pattern=t.patterns.index(p['pattern']),wb=g,matrix=m)
        linear=gpu.sensor(t.levels(raw,p),**kargs)
        cam=gpu.demosaic[midpoint]
        instrumented=gpu.preview(raw,black=p['BlackLevel'],tap=True,**kargs)
        assert np.array_equal(instrumented,gpu.preview(raw,black=p['BlackLevel'],**kargs))
        mismatch=peak(linear[midpoint]-gpu.signed[midpoint])
        original=linear
        linear=gpu.signed
        assert np.isfinite(linear).all()
        for noise,sigma,so in [('zero',0,(0,0)),('matched high',.05,(0,.0025)),
                               ('profile',None,p['NoiseProfile'][2:4])]:
            if sigma is None:
                # Single-tile propagation of independent channel variance for this fixture.
                shot,read=np.reshape(p['NoiseProfile'],(3,2)).T
                so=cpu.preview_noise(p['NoiseProfile'],g,m)
                var=shot*np.mean(cam,(0,1))+read
                transform=(m[[0,2]]-m[1])*g
                sigma=min(.05,np.sqrt(np.mean((transform**2)@var)))
            for key,control in controls.items():
                preview=gpu.preview(raw,black=p['BlackLevel'],shot=so[0],read=so[1],**kargs,**control)[midpoint]
                still=gpu.tone(linear,sigma=sigma,**control)
                pub=gpu.publish(still)[midpoint]/255
                delta=(preview-pub)*255
                end=gpu.publish(gpu.tone(original,sigma=sigma,**control))[midpoint]/255
                if noise=='zero' and key=='neutral':
                    packed=gpu.preview(raw,black=p['BlackLevel'],packed=True,**kargs)[midpoint]
                    assert peak(packed-preview)==0
                results.append(dict(sensor=name,signedInputError=mismatch,noise=noise,control=key,sigma=sigma,previewSigma=np.minimum(.05,np.sqrt(so[0]*cam[...,1]+so[1])).mean(),
                          rawToEndMax=peak((preview-end)*255),maxCodes=peak(delta),maeCodes=r.mean(abs(delta)),**metrics(r.decode(pub),r.decode(preview))))
    return results

def jpeg(codes):
    stream=io.BytesIO()
    Image.fromarray(codes).save(stream,'JPEG',quality=98,subsampling=2,optimize=False)
    return np.asarray(Image.open(stream).convert('RGB'))/255

def trace(cpu,gpu,data,images):
    # Identity sensor makes camera RGB interpretable only after demosaicing.
    sim=t.simulate(data['fabric'],bias=.2,noise=.9)
    rows=[]
    def stage(name,x,domain,route,executed=True,sigma=None,measured=None,encoded=False):
        col=x.ndim==3
        v=x.reshape(-1,3) if col else x.ravel().reshape(-1,1)
        u=r.decode(v) if encoded else v
        limit=1023 if domain=='DN' else 1
        entry=dict(stage=name,executed=executed,method=route,input=rows[-1]['output'] if rows else 'incident light',
           output=domain,mean=v.mean(0),pixel=x[64,32],minimum=float(v.min()),maximum=float(v.max()),
           negative=r.mean(v<0),atBounds=r.mean(((v<=0)|(v>=limit)).any(1)),estimatedNoise=sigma,measuredNoise=measured)
        if col:
            q=r.ok(u)
            avg=u.mean(0)
            valid=r.chroma(q)>.002
            entry.update(Y=avg@r.Y,xy=r.xy(avg@r.M.T),L=r.mean(q[:,0]),C=r.mean(r.chroma(q)),h=r.hue(r.ok(avg)) if r.chroma(r.ok(avg))>.002 else None,
               inGamut=r.mean(r.inside(u)),colorCount=int(valid.sum()),occupancy=r.mean(np.ptp(u,axis=1)))
        rows.append(entry)
    stage('Sensor',sim['raw'],'DN','simulator')
    stage('Black subtraction',sim['black'],'signed CFA','reference',sigma=r.mean(sim['sigma']))
    stage('Defects',sim['repaired'],'signed CFA','oracle coordinates')
    stage('Shading',sim['corrected'],'signed CFA','known flat field')
    stage('CFA layout',sim['corrected'],'signed RGGB','identity layout')
    mosaic=sim['corrected']
    domain='linear sRGB D65'
    if gpu:
        cov=[.00001,.00005,.00005,.00002]
        b=gpu.sensor(mosaic,route=(7,8),cov=cov,diagnostic=True)
        a=gpu.demosaic
        d=gpu.sensor(a,cov=cov,luma=True,diagnostic=True)
        plain=gpu.sensor(a,cov=cov,luma=True,chroma=False,diagnostic=True)
        scene=gpu.sensor(a,cov=cov,luma=True)
    else:
        a=b=d=plain=scene=t.bilinear(mosaic,'RGGB')
    def residual(x):return float(np.std((x-data['fabric'])[:,8:52,:]))
    stage('Demosaic',a,domain,'Auto Hybrid GPU' if gpu else 'independent bilinear',measured=residual(a))
    stage('Physical chroma',b,domain,'GPU isolated',bool(gpu),measured=residual(b))
    stage('Physical luminance',d,domain,'GPU joint dispatch',bool(gpu),measured=residual(d))
    stage('WB',d,domain,'unit gains')
    stage('CCM',scene,domain,'identity matrix')
    stage('HueSatMap',scene,domain,'no measured map',False)
    stage('Scene working',scene,domain,'handoff')
    stage('FLLF',scene,domain,'controlled bypass',False)
    stage('Exposure',scene,domain,'gain 1')
    dev=cpu.render(scene,wp=.39)
    stage('Shoulder',dev[...,6:9],domain,'shared C++')
    stage('Look / contrast',dev[...,6:9],domain,'identity')
    stage('Baseline colour',dev[...,9:12],domain,'shared C++')
    stage('Output gamut',dev[...,12:15],domain,'shared C++')
    stage('Photographic RAW tone',dev[...,15:18],domain,'neutral tone')
    final=gpu.tone(scene,wp=.39) if gpu else dev[...,18:21]
    stage('Photographic controls',final,domain,'White Point +0.39')
    stage('Transfer',r.encode(final),'sRGB encoded','IEC curve',encoded=True)
    codes=gpu.publish(final) if gpu else np.rint(r.encode(final)*255).astype('u1')
    stage('Quantization',codes/255,'sRGB 8-bit / 255','GPU BGR LUT' if gpu else 'reference',encoded=True)
    jpg=jpeg(codes)
    stage('JPEG round trip',jpg,'sRGB 8-bit / 255','Pillow Q98 4:2:0',encoded=True)
    images['spatial']=np.hstack([r.encode(data['fabric']),r.encode(a),r.encode(scene),codes/255,jpg,np.clip(abs(jpg-codes/255)*6,0,1)])
    def edge(x):
        q=r.ok(x)
        return np.linalg.norm(q[:,61:64,1:].mean((0,1))-q[:,64:67,1:].mean((0,1)))
    return dict(rows=rows,physical=metrics(plain,d),luma=metrics(b,d),edgeBefore=edge(a),edgeAfter=edge(d),
          noiseRatio=residual(d)/residual(a),jpeg=metrics(r.decode(codes/255),r.decode(jpg)))
def transforms(cpu):
    stats=[]
    for name,p in t.profiles.items():
        m,g,*_=r.profile(p)
        test=cpu.profile([(p,m)],m,g)
        rows=[(v,m) for v in t.profiles.values()]
        index=list(t.profiles).index(name)
        selected=cpu.profile(rows,m,g,sensor=index)
        assert selected[1]==index and selected[5]==test[5]
        collision=cpu.profile(rows,m,g,sensor=-4)
        for key in (-1,-2,-3,-4):
            assert not cpu.profile(rows,m,g,sensor=key)[0]
        # An erroneous registration can look unambiguous. This tests identification, not a live mix-up.
        other=list(t.profiles.values())[(list(t.profiles).index(name)+1)%len(t.profiles)]
        bad=cpu.profile([(other,m)],m,g,sensor=-1)
        assert not bad[0]
        row=dict(sensor=name,camera=p['cameraId'],matched=test[5],sameShapeSelected=int(selected[1]),collisionRejected=not collision[0],
                 wrongOnlyAccepted=bool(bad[5]),wrongMatrixEffect=peak(bad[8:17]-test[8:17]) if bad[5] and test[5] else None)
        if test[5]:
            # Reconstruct independently from the resolver's weight, including row normalization.
            w=test[2]
            pcs=np.array([.3457,.3585,1-.3457-.3585])/.3585
            fm=[np.reshape(p['ForwardMatrix'+i],(3,3)) for i in '12']
            f1,f2=[f*(pcs/f.sum(1))[:,None] for f in fm]
            cc1,cc2=[np.reshape(p['CameraCalibration'+i],(3,3)) for i in '12']
            ic=np.linalg.inv(np.diag(p['AnalogBalance'] or [1]*3)@(w*cc1+(1-w)*cc2))
            neutral=1/g
            n=ic@(neutral/neutral.max())
            ref=(w*f1+(1-w)*f2)@np.diag(1/n)@ic
            row.update(pcsError=peak(ref-test[26:].reshape(3,3)),weightFirst=w,condition=np.linalg.cond(ref))
            assert row['pcsError']<2e-6
        stats.append(row)
    errors=[peak(cpu.bradford(w,r.D65)-r.cat(w,r.D65)) for _,w,*_ in r.lights()]
    assert max(errors)<2e-5
    return dict(sensors=stats,bradfordMax=max(errors))

def ablations(cpu,gpu,data):
    a=np.vstack((data['extended'],data['signed'],data['cube'][::3],data['warm']*1.6))
    a=np.concatenate((a,a*.15,a*1.65))
    baseline=cpu.render(a)
    out=baseline[:,18:21]
    results=[]
    def add(name,x,y):results.append(dict(name=name,**metrics(x,y)))
    for title,flags in [('unchanged',0),('no shoulder / cone',1),('5E no warmth limit',34),('5E confidence = 1',36),
                        ('no adaptive enhancement',8),('no final gamut',16),('5E no shoulder or warmth limit',35)]:
        add(title,out,cpu.render(a,flags=flags)[:,18:21])
    add('negative clamp',out,cpu.render(np.maximum(a,0))[:,18:21])
    add('photo WP .39',out,cpu.render(a,wp=.39)[:,18:21])
    add('photo BP .6',out,cpu.render(a,bp=.6)[:,18:21])
    add('Oklch boundary',out,r.gamut(baseline[:,9:12]))
    add('linear feasible chroma',baseline[:,6:9],r.linear_bound(a,baseline[:,6:9]@r.Y))
    add('profile sigma .05',out,cpu.render(a,sigma=.05)[:,18:21])
    # Explicit gamut stress after a requested lift, otherwise the final clamp is often idle.
    u=data['cube']
    profile=cpu.render(u)
    original=profile[:,6:9]
    l=original@np.array([.2126,.7152,.0722])
    boosted=l[:,None]+(profile[:,9:12]-l[:,None])*2**(.85*.7)
    if gpu:
        forced=gpu.tone(u.reshape(17,289,3),sat=.7).reshape(-1,3)
        add('forced saturation vs Oklch',forced,r.gamut(boosted))
        add('forced saturation vs clipping',forced,np.clip(boosted,0,1))
        a=data['tv']+data['gradient']*.35
        add('FLLF .6',gpu.tone(a),gpu.tone(a,fllf=.6))
        for route in [(0,),(1,),(5,6),(7,8)]:
            sim=t.simulate(data['edge'],noise=0,shade=0,defects=0,drift=0)
            add('edge mode '+str(route),data['edge'],gpu.sensor(sim['corrected'],route=route))
    return results

def sensor_suite(cpu,gpu,data):
    results=[]
    for name,p in dict(ideal=None,**t.profiles).items():
        meta=p or dict(pattern='RGGB',BlackLevel=[64,63.5,64.5,64],WhiteLevel=[1023])
        a=data['uniform']
        m,g=r.profile(p)[:2] if p else (np.eye(3),np.ones(3))
        sim=t.simulate(a,p,noise=1,defects=0,shade=0,drift=0)
        clean=t.simulate(a,p,noise=0,defects=0,shade=0,drift=0)
        truth=np.take_along_axis(sim['sensor'],t.sites(a.shape[:2],meta['pattern'])[...,None],axis=-1)[...,0]
        measured=np.std(sim['black']-truth)
        predicted=np.sqrt(np.mean(sim['sigma']**2)+1/(12*959**2))
        tests=dict(sensor=name,estimated=predicted,observed=measured,ratio=measured/predicted,packedError=peak(t.unpack(sim['packed'])-sim['raw']))
        assert .90<tests['ratio']<1.10
        if gpu:
            pattern=t.patterns.index(meta['pattern'])
            v=gpu.sensor(clean['corrected'],g,m,pattern)
            tests.update(flatError=peak(v[8:-8,8:-8]-(clean['sensor']*g@ m.T)[8:-8,8:-8]),
                         cameraResidual=peak(gpu.demosaic[8:-8,8:-8]-clean['sensor'][8:-8,8:-8]))
            assert tests['cameraResidual']<.001
        results.append(tests)
    if gpu:
        for i,k in enumerate(t.patterns):
            a=data['gradient']
            v=t.simulate(a,pattern=k,noise=0,shade=0,defects=0,drift=0)
            raw=v['raw']
            opts=dict(pattern=i,black=[64,63.5,64.5,64])
            diff=peak(gpu.preview(raw,**opts)-gpu.preview(raw,packed=True,**opts))
            assert diff==0
            test=gpu.sensor(v['corrected'],pattern=i,route=(0,))
            error=peak((test-t.bilinear(v['corrected'],k))[4:-4,4:-4])
            assert error<1e-5,error
            results.append(dict(sensor=k,packedPreview=diff,interiorBilinearError=error))
    return results
def relighting(cpu,data):
    results=[]
    for name,p in t.profiles.items():
        for key,w,s,d,nominal in r.lights():
            xyz=data['XYZ_'+key]
            kelvin=r.cct(r.uv(w))[0]
            weight=np.clip((1/kelvin-1/6504)/(1/2856-1/6504),0,1)
            def mix(tag):
                a,b=[np.reshape(p[tag+i],(3,3)) for i in '12']
                return a*(1-weight)+b*weight
            transform=mix('CameraCalibration')@mix('ColorMatrix')
            neutral=transform@w
            gains=neutral[1]/neutral
            synthetic=xyz@transform.T/neutral[1]
            m=r.profile(p)[0]
            v=cpu.profile([(p,m)],m,gains,False)
            samples=np.repeat(np.maximum(synthetic,0)*.35,256,axis=0)
            exact=cpu.awb(samples,gains,0)
            observer=cpu.awb(samples,np.ones(3),4)
            assert peak(exact[3:6]-gains)<1e-5
            out=dict(sensor=name,light=key,known=gains,scene=observer[3:6],sceneAuthority=observer[2],
                 clipped=r.mean((synthetic>1)|(synthetic<0)),fitReady=bool(v[5]),profileKelvin=v[4],kelvin=kelvin)
            if v[5]:
                matrix=v[8:17].reshape(3,3)
                ref=xyz@r.cat(w,r.D65).T@r.INV.T
                developed=synthetic*gains@matrix.T
                out.update(metrics(ref,developed))
            results.append(out)
    return results
