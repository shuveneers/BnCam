"""Whole-field visual controls in addition to the 912 original centre ROIs."""
from pathlib import Path
import numpy as np,sys,json,ctypes
from PIL import Image,ImageOps,JpegImagePlugin
import captures as c,targets as t,reference as r
from host import CPU,BIN
from gpu import Vulkan
from phase5f import Y,bound,measures,chroma,summary
from run import dump
# Immutable file prefixes instead of positional indices. These are viewing examples only.
selected={'91f3bcd0d':'Hout en servies','72ca98a25':'Warm interieur','de26c4620':'Televisie en wandlicht',
'153db6fd0':'Fles bij weinig licht','2df60c12a':'Gele stof','40a809a27':'Lichtbron',
'c63cdd039':'5C · interieur','0b283660c':'5C · schaduw','1ecae1a78':'Rode auto',
'3c01e6fd5':'Bloemen','4406331be':'Zonlicht en lucht','e0280a40f':'Daglicht'}
def encode(x):return np.rint(255*r.encode(x)).astype('u1')
def visual(base,dest):
    sys.path.insert(0,str(c.BASE/'codec'))
    import cv2
    cpu=CPU.__new__(CPU)
    cpu.lib=ctypes.CDLL(str(BIN/('lab.dll' if sys.platform=='win32' else 'liblab.so')))
    gpu=Vulkan(cpu)
    old=json.loads((base/'results.json').read_text(encoding='utf8'))
    inv=c.inventory([],True)
    result=[]
    examples={}
    header=[]
    for row in old['replay']['rows']:
        if not row['pairedJpeg']:continue
        sha=row['sha256']
        file=inv[sha][0]
        jpg=next(j for f in inv[sha] for j in [f.with_suffix('.jpg'),f.with_suffix('.jpeg')] if j.is_file())
        key=sha[:9]
        with Image.open(jpg) as img:
            exif=img.getexif()
            tags=exif.get_ifd(34665)
            iso=tags.get(34855)
            header.append(dict(key=key,sampling=JpegImagePlugin.get_sampling(img),icc=bool(img.info.get('icc_profile')),
                               space=tags.get(40961),software=exif.get(305),iso=iso))
            if key not in selected:continue
            img.draft('RGB',(384,512))
            photo=ImageOps.exif_transpose(img)
        meta=json.loads(np.load(c.CACHE/(sha+'.npz'))['meta'].item())
        with c.rawpy.imread(str(file)) as handle:
            # Average each CFA plane independently before running the production Vulkan demosaic.
            src=handle.raw_image_visible
            w=512;h=2*round(w*len(src)/src.shape[1]/2)
            raw=np.empty((h,w),'f')
            for i,j in [(0,0),(0,1),(1,0),(1,1)]:
                raw[i::2,j::2]=cv2.resize(src[i::2,j::2].astype('f'),(w//2,h//2),interpolation=cv2.INTER_AREA)
        mosaic=t.levels(raw,meta)
        gain=np.array(row['wb']);m=np.array(row['postMatrix'])
        scene=gpu.sensor(mosaic,gain,m,t.patterns.index(meta['pattern']),route=(7,8))
        sigma=row['sigma'];reserve=row['debug'].get('Raw Reserve') or 0
        e=cpu.previous(scene,sigma,reserve)[...,18:21]
        f=gpu.tone(scene,sigma=sigma,res=reserve)
        verify=cpu.render(scene,sigma,reserve)[...,18:21]
        assert abs(verify-f).max()<2e-5
        # Independent bilinear interpolation, same WB and matrix. Scalar shoulder in float64.
        alt=(t.bilinear(mosaic,meta['pattern'])*gain)@m.T
        y=np.maximum(0,(alt@Y)[...,None])
        slope=.12-.055*reserve
        delta=np.maximum(0,y-1)
        join=.8+.05*(.25+slope);rise=slope*(delta-.1);room=1-join-.156
        target=np.where(y<=.6,y,np.where(y<1,1-.16/np.maximum(y-.2,.1),np.where(delta<.1,.8+delta*(.25-5*(.25-slope)*delta),
                        np.where(rise<=.156,join+rise,1-room*room/np.maximum(1e-10,room+rise-.156)))))
        ref=bound(alt,target)
        match=f*((e@Y)[...,None]/np.maximum((f@Y)[...,None],1e-10))
        delta=np.clip(abs(r.encode(f)-r.encode(e))*5,0,1)
        orient={6:3,8:1,3:2}.get((meta.get('Orientation') or [1])[0],0)
        views=[np.rot90(z,orient) for z in [encode(e),encode(ref),encode(f),np.rint(255*delta).astype('u1'),encode(match)]]
        a,b=views[0].shape[:2]
        views.append(np.asarray(photo.resize((b,a),Image.Resampling.LANCZOS)))
        examples[key]=np.stack(views)
        metrics=measures(e.reshape(-1,3),f.reshape(-1,3))
        result.append(dict(key=key,title=selected[key],sensor=row['sensor'],iso=iso,meanC5E=chroma(e).mean(),meanC5F=chroma(f).mean(),
            matchedC=chroma(match).mean(),maxDY=abs((e-f)@Y).max(),change=metrics,sigma=sigma,reserve=reserve))
    np.savez_compressed(dest/'scenes.npz',**examples)
    (dest/'scenes.json').write_text(dump(dict(examples=result,jpegHeaders=header)),encoding='utf8')
    print(len(result),'fields',len(header),'headers')
if __name__=='__main__':visual(*map(Path,sys.argv[1:]))
