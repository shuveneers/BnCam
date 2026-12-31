"""Paired ROI counterfactuals. A crop is not a full scene or a calibration chart."""
import numpy as np
from PIL import Image,ImageOps
import json
from pathlib import Path
import reference as r
import captures as c
import targets as t
from host import CPU

def norm(rgb):
    return float(np.mean(np.minimum(2,np.linalg.norm(rgb[...,[0,2]]-rgb[...,1:2],axis=-1)/np.maximum(.001,np.linalg.norm(rgb,axis=-1)))))

def replay(cpu,gpu,extra,archive,images):
    inventory=c.inventory(extra,archive)
    results,fail=[],[]
    logs=list(c.INBOX.rglob("04_ISP.txt"))
    if archive:
        for folder in [c.ROOT/'work',c.ROOT/'build/phase1-color',c.ROOT/'build/raw-truth-audit/metadata']:
            logs.extend(folder.rglob('04_ISP.txt'))
    for folder in extra:
        if folder.is_dir():logs.extend(folder.rglob('04_ISP.txt'))
    for key,files in inventory.items():
        f=files[0]
        try:
            path=c.decode(f,key)
            with np.load(path) as a:
                meta=json.loads(a['meta'].item())
                raw=a['raw']
                lib=a['lib']/65535
            info=c.debug(f,logs)
            if info.get('Color Matrix Values') and len(info['Color Matrix Values'])!=9:info={}
            m,wb,weight,w=r.profile(meta)
            pattern=meta['pattern']
            sensor=t.levels(raw,meta)
        except (ValueError,TypeError,KeyError,IndexError,OSError,RuntimeError) as e:
            fail.append(dict(key=key,error=str(e)))
            continue
        direct=info.get('Color Matrix Values')
        frame=np.reshape(direct,(3,3)) if direct else m
        base=frame
        if not np.all(np.isfinite(base)):raise ValueError(f.name)
        g=np.array(info.get('Phase7Awb Prior Rgb') or wb)
        gf=np.array(info.get('Phase7Awb Final Rgb') or g)
        # Isolate native calibration with the file's own profile. Discovery identity is controlled.
        o=cpu.profile([(meta,frame)],frame,g,exact=bool(direct))
        if o[5]:base=o[17:26].reshape(3,3)
        sigma=info.get('Baseline Sigma')
        if sigma is None:sigma=.01
        reserve=info.get('Raw Reserve') or 0
        roi=np.s_[8:-8,8:-8]
        math=t.bilinear(sensor,pattern)
        if gpu:
            scene=gpu.sensor(sensor,wb=g,matrix=base,pattern=t.patterns.index(pattern),route=(7,8))
            camera=gpu.demosaic
            out=gpu.tone(scene,sigma=sigma,res=reserve)
            published=gpu.publish(out)
        else:
            camera=math
            scene=(camera*g)@base.T
            out=cpu.render(scene,sigma,res=reserve)[...,18:21]
            published=np.rint(r.encode(out)*255).astype('u1')
        # Shared camera-domain input for WB, matrix and display ablations.
        ref=(math*g)@base.T
        lr=(lib*g)@base.T
        pre=(camera*g)@base.T
        a=cpu.awb(camera[roi],g,0)
        fallback=cpu.awb(camera[roi],[1,1,1],4)
        assert np.allclose(a[3:6],g,atol=2e-6) and a[2]==0
        def rgb(gains,mat):return (camera*gains)@mat.T
        def err(x,y):return float(np.mean(abs(x[roi]-y[roi])))
        def ch(x):return norm(x[roi])
        alternative=rgb(g,m)
        dev=cpu.render(scene[roi],sigma,reserve)
        row=dict(sha256=key,aliases=len(files),shape=[meta['height'],meta['width']],cfa=pattern,origin=meta['xy'],
            dngMix2=weight,whiteXY=r.xy(w),dngGain=wb,wb=g,postMatrix=base,condition=np.linalg.cond(base),
            debug=info,source=('native matched blend' if direct else 'native DNG only') if o[5] else ('logged matrix' if direct else 'DNG estimate'),
            nativeWeight1=o[2],nativeProfileWeight=o[6],nativeResolved=bool(o[5]),frameMatrix=frame,
            loggedWeightError=abs(o[6]-info['Raw Color Adaptive Profile Weight']) if isinstance(info.get('Raw Color Adaptive Profile Weight'),float) else None,
            sensor=next((k for k,p in t.profiles.items() if p['ColorMatrix1']==meta['ColorMatrix1'] and p['ColorMatrix2']==meta['ColorMatrix2']),'other'),
            matrices={k:v for k,v in meta.items() if k.startswith(('ColorMatrix','CameraCalibration','ForwardMatrix','AnalogBalance','CalibrationIlluminant'))},
            cameraLibRawMAE=err(math,lib),linearLibRawMAE=err(lr,ref),linearMathMAE=err(scene,ref),
            meanLinearY=r.mean(scene[roi]@r.Y),clip=r.mean(sensor[roi]>=1),
            exactChroma=ch(pre),loggedFinalChroma=ch(rgb(gf,base)),asnChroma=ch(rgb(wb,base)),matrixOnlyChroma=ch(alternative),
            displayChroma=ch(out),sigma=sigma,awbObserver=a,fallbackObserver=fallback,fallbackChroma=ch(rgb(fallback[3:6],base)),
            warmBypassMAE=r.mean(abs(cpu.previous(scene[roi],sigma,reserve,2)[...,18:21]-cpu.previous(scene[roi],sigma,reserve)[...,18:21])),
            shoulderMAE=r.mean(abs(cpu.render(scene[roi],sigma,reserve,1)[...,18:21]-dev[...,18:21])),
            gpuCpuMAE=r.mean(abs(out[roi]-dev[...,18:21])) if gpu else None,
            dngVsDirect=err(rgb(g,frame),alternative),activeVsFrame=err(pre,rgb(g,frame)),pairedJpeg=False)
        from phase5f import photo_change
        row['renderChange']=photo_change(cpu,scene[roi],out[roi],sigma,reserve)
        jpg=next((q for p in files for q in (p.with_suffix('.jpg'),p.with_suffix('.jpeg')) if q.is_file()),None)
        if jpg:
            with Image.open(jpg) as img:
                row.update(pairedJpeg=True,originalDimensions=img.size)
        if f.parent==c.INBOX or info:
            if gpu and meta['NoiseProfile']:
                # One-tile spatial approximation using the DNG shot/read terms and actual colour transform.
                so=np.reshape(meta['NoiseProfile'],(3,2))
                var=so[:,0]*np.maximum(camera[roi].mean((0,1)),0)+so[:,1]
                trans=np.array([[.2126,.7152,.0722],[1,-1,0],[0,-1,1]])@base@np.diag(g)
                cov=trans@np.diag(var)@trans.T
                cc=[cov[0,0],cov[1,1],cov[2,2],cov[1,2]]
                den=gpu.sensor(camera,g,base,cov=cc,luma=True)
                ctrl=gpu.sensor(camera,g,base,cov=cc,luma=True,chroma=False)
                row.update(physicalChroma=err(ctrl,den),physicalBoth=err(scene,den),approxCov=cc,
                        preToneChromaFiltered=ch(den))
                projected=cpu.preview_noise(so,g,base)
                rawPrev=gpu.preview(raw,black=np.resize(meta['BlackLevel'],4),white=meta['WhiteLevel'][0],
                      pattern=t.patterns.index(pattern),wb=g,matrix=base,shot=projected[0],read=projected[1],res=reserve)
                row['previewVsCropCodes']=err(rawPrev,published/255)*255
            row.update(id=f.stem,referenceMetrics=r.compare(ref[roi],scene[roi]),matrixOnly=r.compare(pre[roi],alternative[roi]),
                       frameOnly=r.compare(pre[roi],rgb(g,frame)[roi]),asnOnly=r.compare(pre[roi],rgb(wb,base)[roi]),
                       cct=r.cct(r.uv(w))[0],wbOnly=r.compare(pre[roi],rgb(gf,base)[roi]))
            # Identity-matched WB, CCM, display and exposure for independent demosaicers.
            panels=[r.encode(cpu.render(x,sigma,reserve)[...,18:21]) for x in (ref,lr,alternative)]
            panels+=[published/255,np.clip(abs(published/255-panels[0])*4,0,1)]
            orientation={6:3,8:1,3:2}.get((meta.get('Orientation') or [1])[0],0)
            panels=[np.rot90(x,orientation) for x in panels]
            if jpg:
                with Image.open(jpg) as img:
                    oriented=ImageOps.exif_transpose(img)
                    u,v=oriented.width//2,oriented.height//2
                    display=np.asarray(oriented.crop((u-64,v-64,u+64,v+64)).convert('RGB'))/255
                    panels.append(display)
                    row.update(pairedJpeg=True,jpegMeanEncoded=display.mean((0,1)),originalDimensions=oriented.size)
            if f.parent==c.INBOX:images[f.stem]=np.concatenate(panels,axis=1)
        results.append(row)
    return dict(rows=results,failed=fail,total=len(inventory),fileCount=sum(map(len,inventory.values())))
if __name__=='__main__':
    from gpu import Vulkan
    cpu=CPU()
    images={}
    data=replay(cpu,Vulkan(cpu),[],True,images)
    print(len(data['rows']),len(data['failed']),len(images))
    print(data['failed'][:2])
    for row in data['rows'][:27]:
        print(row.get('id'),row['debug'].get('camera'),row['cameraLibRawMAE'],row['gpuCpuMAE'])
