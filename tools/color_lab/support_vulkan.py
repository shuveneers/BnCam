"""Run with the colour lab Python environment. Only local synthetic RAWs are needed.
Optional: pass a folder with pairs.json and a ZIP with the corresponding DNGs.
The support exposures are simulated even for DNG input. Host timing includes
individual queue waits and buffer transfers. It is not Android shot latency.
"""
import io,json,sys,zipfile
import numpy as np
from captures import rawpy
from pathlib import Path
from host import SDK, BIN
h=BIN/'support_vulkan'
h.mkdir(exist_ok=True)
args=sys.argv[1:]
if args:
    assert len(args)==2
    pairs=json.loads((Path(args[0])/'pairs.json').read_text())
    bn=zipfile.ZipFile(args[1])
from host import CPP,BIN,TEST,SH,SDK,cached
import time,ctypes as ct,os,struct
from support_check import build
gl=os.getenv('GLSLC') or sorted(SDK.glob('ndk/*/shader-tools/*/glslc*'))[-1]
source=SH/'single_support.comp'
shader=h/'single_support.spv'
cached(shader,[source],[gl,'--target-env=vulkan1.1','-O',source,'-o',shader])
engine=build(CPP,'support')
def ptr(a):return ct.c_void_p(a.ctypes.data)
sys.path.insert(0,str(TEST))
import test_raw_statistics as vk
sys.argv=['lab',str(h)]
k=vk.Kernel('single_support',[64000000,32000000,32000000,2000000])
def gpu(a,extras,packed=False):
 H,W=a.shape
 k[1][:a.nbytes]=a.tobytes()
 k[3][:64]=bytes(64)
 offset=0
 for frame,(s,p) in enumerate(extras):
  if packed:
   from targets import raw10
   z=np.pad(s,((1,1),(3,1)),mode='edge')
   plane=np.pad(raw10(z).reshape(H+2,-1),((0,0),(0,12))).tobytes()
   dims=[3,1,(W+4)//4*5+12,0]
  else:
   plane=s.tobytes()
   dims=[0,0,W*2,2]
  k[0][offset:offset+len(plane)]=plane
  for mode,n in enumerate([81,1,25,1,25,1,625,1,81,1,1,1,((W+7)//8+8)//8,(W+15)//16]):
   push=struct.pack('8i11fi',W,H,*dims,offset//4,frame,*p,mode)
   k.run(push,n,((H+7)//8+8)//8 if mode==12 else (H+15)//16 if mode==13 else 1)
  offset+=len(plane)
 out=np.frombuffer(k[2][:a.nbytes],'<u2').reshape(a.shape)
 status=np.frombuffer(k[3][:16*len(extras)],'i').reshape(-1,4).copy()
 for row in status:
  if row[3]==1 and row[2]==0:row[3]=0
 return out,status
records=[]
def verify(label,a,extras,packed=False):
 H,W=a.shape
 cpu=a.copy()
 stats=np.zeros((len(extras),4),'i')
 ok=False
 for idx,(s,params) in enumerate(extras):
  fn=engine.appendLong if ok else engine.simulate
  ok=fn(ptr(a),ptr(s),W,H,ptr(params),ptr(cpu),ptr(stats[idx])) or ok
 t=time.perf_counter()
 out,status=gpu(a,extras,packed)
 ms=1000*(time.perf_counter()-t)
 diff=np.abs(cpu.astype('i')-out)
 record=dict(scene=label,cpu=stats.tolist(),gpu=status.tolist(),hostDispatchMs=ms,changed=int((cpu!=a).sum()),diff=int((diff>0).sum()),maxDelta=int(diff.max()),meanDelta=float(diff.mean()))
 print(record,flush=True)
 records.append(record)
 (h/'support-gpu.json').write_text(json.dumps(records,indent=2))
 if label in ('both','reversed'):assert min(stats[:,2])>0
 if label in ('tele+motion','raw10-odd-crop'):
  assert (status[0,:2]==[62,-24]).all() and status[0,2]>0
  assert np.array_equal(a[140:204,250:330],out[140:204,250:330])
 assert (status[:,[0,1,3]]==stats[:,[0,1,3]]).all() and diff.max()<=1
rng=np.random.default_rng(128)
H,W=600,800
a=np.repeat(np.repeat(rng.integers(80,158,(34,45)),18,0),18,1)[:H,:W].copy().astype('<u2')
p=np.array([64]*8+[1023,1023,3],'f')
s=np.roll((a-64)*3+67,(-24,62),(0,1))
s[110:190,300:400]=900
verify('tele+motion',a,[(s,p)])
verify('raw10-odd-crop',a,[(s,p)],True)
reject=rng.integers(64,1000,a.shape,dtype='<u2')
verify('unrelated',a,[(reject,p)])
# The negative exposure recovers clipped sites while the second one
# only changes shadows. Exercise both orders and partial rejection.
y,x=np.indices((H,W))
scene=.112+.045*np.sin(.18*x)+.04*np.cos(.079*y)
scene[64:200,64:360]=1.64
q=lambda z:np.clip(np.rint(64+959*z),0,1023).astype('<u2')
short=p.copy()
short[10]=.25
a=q(scene)
s=q(.25*scene)
l=q(3*scene+.002)
verify('both',a,[(s,short),(l,p)])
verify('reversed',a,[(l,p),(s,short)])
verify('rejected-first',a,[(reject,short),(l,p)])
verify('rejected-second',a,[(s,short),(reject,p)])
for i,d in enumerate(pairs if args else []):
 with rawpy.imread(io.BytesIO(bn.read(d['bn']['name'][:-3]+'dng'))) as p:
  a=np.array(p.raw_image_visible,copy=True,order='C')
  black=np.array(p.black_level_per_channel)[p.raw_pattern].flatten()
  H,W=a.shape
  white=p.white_level
 extras=[]
 for f in d['perf']['support']:
  gain=f['gain']
  if i==0:f['shift']=[62,-24]
  ss=np.empty_like(a)
  rng=np.random.default_rng(42)
  for t in range(4):
   ch=(a[t//2::2,t%2::2].astype('f')-black[t])*gain
   ss[t//2::2,t%2::2]=np.round(np.clip(ch+black[t]+rng.standard_normal(ch.shape,dtype='f')*np.sqrt(.36+.05*np.maximum(0,ch)),0,white))
  extras.append((np.roll(ss,f['shift'][::-1],(0,1)),np.array([*black,*black,white,white,gain],dtype='f')))
 verify(i,a,extras)
