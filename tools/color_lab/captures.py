"""Local only. Decode once per source. Never save changes to a DNG."""
import os, hashlib, re, json, zipfile, shutil
from pathlib import Path
from datetime import datetime
import numpy as np
import rawpy, tifffile

ROOT=Path(__file__).resolve().parents[2]
BASE=ROOT/'build/color_lab'
INBOX=BASE/'inbox'
CACHE=BASE/'decoded'
SIZE=128
def ingest(paths):
    INBOX.mkdir(parents=True,exist_ok=True)
    for p in paths:
        if p.suffix.lower()=='.zip':
            with zipfile.ZipFile(p) as z:
                for i in z.infolist():
                    dest=INBOX/i.filename
                    if not dest.resolve().is_relative_to(INBOX.resolve()): raise ValueError(i.filename)
                    if dest.suffix.lower() not in ('.dng','.jpg','.jpeg','.txt','.raw','.json'):continue
                    dest.parent.mkdir(parents=True,exist_ok=True)
                    if dest.exists() and dest.stat().st_size==i.file_size and zipfile.crc32(dest.read_bytes())==i.CRC:continue
                    if dest.exists():raise ValueError(f'conflicting capture {dest.name}')
                    with z.open(i) as src,dest.open('xb') as f:shutil.copyfileobj(src,f)
def paths(extra=(),archive=False):
    roots=[INBOX]+[p for p in extra if p.is_dir()]
    if archive: roots.extend([ROOT/'work',ROOT/'_trainin_local',*[p for p in (ROOT/'build').iterdir() if p.name!='color_lab']])
    for d in roots:
        yield from sorted(p for p in d.rglob('*') if p.suffix.lower()=='.dng')
    yield from (p for p in extra if p.suffix.lower()=='.dng')

def stamp(s):
    m=re.search(r'(\d{8}_\d{6}_\d{3})',str(s))
    return datetime.strptime(m[1],'%Y%m%d_%H%M%S_%f') if m else None

def debug(f,logs=None):
    t=stamp(f.stem)
    if not t:
        if (f.parent/'debug/04_ISP.txt').exists():
            candidates=[(0.,f.parent/'debug/04_ISP.txt')]
        else:return {}
    else:
        candidates=[(abs((stamp(p.parent.name)-t).total_seconds()),p) for p in (logs if logs is not None else f.parent.glob('**/04_ISP.txt')) if stamp(p.parent.name)]
    if not candidates or min(candidates)[0]>.75:return {}
    delta,p=min(candidates)
    s=re.sub(r'\n\.{26}','',p.read_text(encoding='utf-8-sig',errors='replace'))
    def val(k):
        a=re.search('^'+k+r'\.*([^\n]+)',s,re.M|re.I)
        if not a:return None
        a=a[1].strip()
        if a.startswith('['):return json.loads(a)
        try:return float(a)
        except ValueError:return a
    summ=p.parent/'01_SUMMARY.txt'
    summary=re.sub(r'\n\.{26}','',summ.read_text(encoding='utf-8-sig',errors='replace')) if summ.exists() else ''
    match=re.search(r'Camera ID\.+(\S+)',summary)
    name=re.search(r'Public filename\.+([^\n]+)',summary)
    if name and t and f.stem not in name[1]:return {}
    if not t:delta=None
    return dict(dt=delta,verifiedName=bool(name and t),camera=match[1] if match else None,route=p.parent.name.split('_')[0],**{k:val(k) for k in [
        'Raw Color Calibrated Profile Id','Raw Color Adaptive Profile Weight','Raw Color Calibrated Matrix Applied',
        'Raw Color Adaptive Exact Neutral Scale','Raw Color Calibrated Profile Weight First','Color Matrix Values','Phase7Awb Prior Rgb','Phase7Awb Final Rgb','Phase7Awb Data Authority',
        'Fllf Backend','Hue Sat Map Available','Baseline Sigma','Raw Reserve','Gpu Scene Chroma','Gpu Rendered Chroma','Post Raw Tone Gain']})

def tags(f):
    with tifffile.TiffFile(f) as tf:
        tags=tf.pages[0].tags
        def read(k):
            t=tags.get(k)
            if t is None:return None
            if t.dtype in (5,10):
                a=np.array(t.value,float).reshape(-1,2)
                return (a[:,0]/a[:,1]).tolist()
            return np.atleast_1d(t.value).tolist()
        return {k:read(k) for k in ['ColorMatrix1','ColorMatrix2','ForwardMatrix1','ForwardMatrix2','CameraCalibration1','CameraCalibration2',
             'CalibrationIlluminant1','CalibrationIlluminant2','AsShotNeutral','AnalogBalance','NoiseProfile','WhiteLevel','BlackLevel','Orientation','BaselineExposure']}

def decode(f,key):
    out=CACHE/(key+'.npz')
    if out.exists():return out
    meta=tags(f)
    with rawpy.imread(str(f)) as r:
        raw=r.raw_image_visible
        h,w=raw.shape
        y,x=(h-SIZE)//4*2,(w-SIZE)//4*2
        crop=raw[y:y+SIZE,x:x+SIZE].copy()
        pattern=''.join(chr(r.color_desc[i]) for i in r.raw_pattern.ravel())
        meta.update(pattern=pattern,width=w,height=h,xy=[x,y],libraw=list(rawpy.libraw_version))
        # No as-shot WB, colour transform, automatic brightness, gamma or orientation.
        dev=r.postprocess(user_wb=[1.,1.,1.,1.],use_camera_wb=False,use_auto_wb=False,
          output_color=rawpy.ColorSpace.raw,output_bps=16,gamma=(1.,1.),no_auto_bright=True,
          user_flip=0,demosaic_algorithm=rawpy.DemosaicAlgorithm.LINEAR,adjust_maximum_thr=0,
          bright=1.,user_sat=int((meta['WhiteLevel'] or [r.white_level])[0]))
        ref=dev[y:y+SIZE,x:x+SIZE].copy()
    np.savez(out.with_suffix('.tmp.npz'),raw=crop,lib=ref,meta=json.dumps(meta))
    out.with_suffix('.tmp.npz').replace(out)
    return out

def inventory(extra=(),archive=False):
    CACHE.mkdir(parents=True,exist_ok=True)
    index=BASE/'index.json'
    known=json.loads(index.read_text()) if index.exists() else {}
    rows={}
    for f in paths(extra,archive):
        stat=f.stat()
        key=f'{f}:{stat.st_mtime_ns}:{stat.st_size}'
        if key not in known:known[key]=hashlib.file_digest(f.open('rb'),'sha256').hexdigest()
        rows.setdefault(known[key],[]).append(f)
    index.write_text(json.dumps(known))
    return rows

def worker(item):
    key,files=item
    try:decode(files[0],key)
    except Exception as e:return (files[0].name,repr(e))

if __name__=='__main__':
    import concurrent.futures
    rows=inventory(archive=True)
    print(len(rows),flush=True)
    with concurrent.futures.ProcessPoolExecutor(4) as pool:
        for i,r in enumerate(pool.map(worker,rows.items())):
            if r or i%50==0:print(i,r,flush=True)
