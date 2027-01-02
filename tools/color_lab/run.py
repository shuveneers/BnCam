"""Run from any directory. Intermediates and capture data stay under ignored build/."""
import sys, os, argparse, json, csv, hashlib, subprocess, platform, importlib.util
from pathlib import Path
base=Path(__file__).resolve().parents[2]/'build/color_lab'
venv=base/'env'/('Scripts/python.exe' if os.name=='nt' else 'bin/python')
if venv.is_file() and Path(sys.executable).absolute()!=venv.absolute() and not os.getenv('BNCAM_LAB_EXTERNAL'):
    sys.exit(subprocess.call([venv,*sys.argv]))
os.environ['OPENBLAS_NUM_THREADS']='1'
os.environ['OMP_NUM_THREADS']='1'
if not __debug__:raise SystemExit('Run without -O. Assertions are regression gates.')
import numpy as np
import captures as c, reference as r, targets, experiments as e, replay
from host import CPU,BIN,CPP,SH,KT,ROOT,LAB
from gpu import Vulkan

def serialize(o):
    if isinstance(o,np.ndarray):return o.tolist()
    if isinstance(o,np.generic):return o.item()
    raise TypeError(type(o))
def dump(obj):return json.dumps(obj,default=serialize,allow_nan=False,indent=2)
def table(out,rows):
    if not rows:return
    keys=list(dict.fromkeys(k for row in rows for k in row))
    with out.open('w',newline='',encoding='utf-8') as f:
        writer=csv.DictWriter(f,fieldnames=keys)
        writer.writeheader()
        for row in rows:
            writer.writerow({k:json.dumps(v,default=serialize,allow_nan=False) if isinstance(v,(dict,list,np.ndarray,tuple)) else v for k,v in row.items()})
def manifest():
    files=[*CPP.glob('*.h'),*SH.glob('*.glsl'),*SH.glob('*.comp'),*CPP.glob('*.cpp'),*(CPP/'vulkan').glob('*.cpp'),
           *(KT/'quality').glob('*.kt'),*(KT/'capture').glob('*.kt'),KT/'engine/BnCameraManager.kt',KT/'engine/ImageUtils.kt',
           *[f for f in LAB.iterdir() if f.is_file()]]
    return {p.relative_to(ROOT).as_posix():hashlib.sha256(p.read_bytes()).hexdigest() for p in sorted(files)}

def regression(d):
    core=d['core']
    assert core['affected']==455 and core['below']==0 and abs(core['maxLoss']-.11623914)<1e-6
    assert np.allclose(core['factors5e'],[1,1,1,.654731,.351783,.766734],atol=2e-6)
    assert abs(core['midGrey']-.22663015)<2e-6
    if 'parity' in d and d['parity']:
        matched=[x for x in d['parity'] if x['noise']!='profile' and 'forced' not in x['control']]
        assert max(x['maxCodes'] for x in matched)<=1.0001
        assert max(x['maxCodes'] for x in d['parity'] if x['noise']=='profile' and 'forced' not in x['control'])<=2.0001
    if 'highlights' in d:
        h=d['highlights']
        assert all(abs(q['previewEV'])<1e-5 and abs(q['stillEV'])<1e-5 for q in h['cases'])
        curve={q['area']:q for q in h['thresholds']}
        for lo,hi in ((.004999,.005),(.049999,.05)):
            for metric in ('penalty','step'):
                assert abs(curve[hi][metric]-curve[lo][metric])<.01
        assert curve[.01]['penalty']<.10 and curve[.02]['penalty']<.20
        assert curve[.25]['step'] < -1
    if 'replay' in d:
        assert not d['replay']['failed'],d['replay']['failed'][:2]
        for x in d['replay']['rows']:
            if x.get('id','').startswith('IMG_BNC_20261228_21') and x['debug'].get('Raw Color Adaptive Profile Weight') is not None:
                assert x['loggedWeightError']<.001 and x['debug']['Phase7Awb Data Authority']==0
    return 'PASS'

def run():
    parser=argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--suite',default='smoke',choices=['exposure-control','metering','exposure-temporal','highlight-stability','exposure-noise','rendering','warm-recovery','hue-continuity','gamut-occupancy','highlight-colour','shadow-reliability','jpeg-transfer','full','smoke','sensor-profiles','colour-transform','matrices','awb','warm-colours','highlights','gamut','preview-parity','dng-replay','regression'])
    parser.add_argument('--input',action='append',type=Path,default=[],help='DNG, directory or paired ZIP. Repeat as needed.')
    parser.add_argument('--archive',action='store_true',help='Also include repository work, build and training DNGs.')
    parser.add_argument('--cpu-only',action='store_true')
    parser.add_argument('--out',type=Path)
    opt=parser.parse_args()
    suite=opt.suite
    out=opt.out or base/suite
    out.mkdir(parents=True,exist_ok=True)
    full=suite in ('full','regression')
    def want(*s):return full or suite in s
    meta=manifest()
    (out/'source.json').write_text(dump(meta))
    cpu=CPU()
    if suite in ('exposure-control','metering','exposure-temporal','highlight-stability','exposure-noise'):
        import exposure
        return exposure.run(cpu,out)
    gpu=None if opt.cpu_only else Vulkan(cpu)
    result=dict(suite=suite,python=platform.python_version(),libraw=c.rawpy.libraw_version,
        versions=(LAB/'requirements.txt').read_text().splitlines(),git=subprocess.check_output(['git','rev-parse','HEAD'],cwd=ROOT,text=True).strip(),
        manifest=hashlib.sha256(dump(meta).encode()).hexdigest(),device=gpu.name if gpu else 'CPU only',
        shaders=gpu.compiler if gpu else None,de00=r.validate(),nativeTest=(BIN/'test.log').read_text().splitlines())
    data,illuminants=targets.make(out)
    result.update(lights=illuminants,core=e.core(cpu,gpu,data))
    images={'original':r.encode(data['chart'])}
    images['rendered']=r.encode(cpu.render(data['chart'])[:,18:21])
    images['difference']=np.clip(abs(images['original']-images['rendered'])*5,0,1)
    if want('matrices','awb','sensor-profiles','colour-transform'):
        result.update(matrices=e.matrix(cpu,gpu),profiles=e.transforms(cpu))
    if want('sensor-profiles','colour-transform'):
        import phase5e
        result['phase5e']=phase5e.measure(cpu,result)
    if want('awb','smoke','colour-transform'):result['awb']=e.awb(cpu)
    if want('awb','matrices','sensor-profiles','colour-transform'):result['relighting']=e.relighting(cpu,data)
    if want('gamut','smoke','preview-parity'):
        result.update(sensor=e.sensor_suite(cpu,gpu,data),trace=e.trace(cpu,gpu,data,images))
    if want('warm-colours','gamut'):
        result['warm'],sweep=e.warm(cpu,data,out)
        result['ablations']=e.ablations(cpu,gpu,data)
    if want('highlights'):result['highlights']=e.highlights(cpu,gpu)
    if want('preview-parity','rendering','colour-transform'):result['parity']=e.parity(cpu,gpu,data)
    if want('rendering','warm-recovery','hue-continuity','gamut-occupancy','highlight-colour','shadow-reliability','jpeg-transfer'):
        import phase5f
        result['phase5f']=phase5f.extra(cpu,gpu,data,out)
    if suite=='regression' and gpu is not None:
        import palette_check
        result['palette']=palette_check.check(cpu,gpu)
    if want('dng-replay') and suite!='regression':
        for p in opt.input:
            if not p.exists():raise FileNotFoundError(p)
        c.ingest(opt.input)
        print('Replay',flush=True)
        result['replay']=replay.replay(cpu,gpu,opt.input,opt.archive,images)
    if want('regression') or suite=='smoke':
        result['regression']=regression(result)
    x=np.linspace(0,4,1025)
    y=np.repeat(x[:,None],3,1)
    tracks={'linear':x}
    for name,p in [('neutral',{}),('white',{'wp':.39}),('black',{'bp':.60}),('reserve',{'res':1})]:
        samples=cpu.render(y,**p)[:,18:21]
        tracks[name]=samples[:,0]
        tracks[name+'Spread']=np.ptp(samples,axis=-1)
    np.savez(out/'response.npz',**tracks)
    cube=data['cube']
    bins=np.linspace(0,1.00001,41)
    counts=lambda a:np.histogram(np.ptp(a,axis=1),bins)[0]
    np.savez(out/'occupancy.npz',x=(bins[1:]+bins[:-1])/2,input=counts(cube),rendered=counts(cpu.render(cube)[:,18:21]))
    (out/'results.json').write_text(dump(result),encoding='utf-8')
    for key in ['parity','lights','relighting','sensor','ablations','trace','replay','highlights','warm']:
        if key in result:
            rows=result[key]
            if isinstance(rows,dict):rows=rows[dict(trace='rows',replay='rows',highlights='cases',warm='groups')[key]]
            table(out/(key+'.csv'),rows)
    np.savez_compressed(out/'panels.npz',**{k:np.rint(v*255).astype('u1') for k,v in images.items()})
    from report import generate
    generate(out)
    print(suite,'PASS',out/'report.html')
if __name__=='__main__':run()
