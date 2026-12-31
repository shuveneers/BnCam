"""Production Vulkan tone shader. Run with tools/color_lab environment."""
from host import CPU
from gpu import Vulkan,put,pack,groups
import numpy as np
import json,sys
from pathlib import Path
cpu=CPU()
gpu=Vulkan(cpu)
k=gpu.t
report={'gpu':gpu.name,'edges':{},'noise':[]}

def render(src,z,other=0,sigma=.003):
    a=src.astype('f')
    if a.ndim==2:a=np.repeat(a[:,:,None],3,axis=-1)
    h,w=a.shape[:2]
    put(k[1],a)
    put(k[3],cpu.plan(),12289*4)
    k[4][:]=bytes(len(k[4]))
    put(k[4],[other,0,0,0,sigma,z,.06,1],39*4)
    for mode in [16,17]:
        k.run(pack('8I8f10I4f',w,h,mode,0,0,0,1,0,1,*([0]*21)),groups(w),groups(h))
    result=np.frombuffer(k[1][:a.nbytes],'f').reshape(a.shape)
    assert np.isfinite(result).all()
    return result[:,:,0] if src.ndim==2 else result

y,x=np.indices((127,133))
rng=np.random.default_rng(515)
def evaluate(name,data,region=None):
    data=data.astype('f')
    values=[render(data,z) for z in [0,.55,1]]
    assert np.array_equal(data,values[0]),name
    if region is None:
        count=[int(np.count_nonzero(a!=data)) for a in values]
        report['edges'][name]=count
        print(name,count,flush=True)
        assert not any(count),name
    else:
        high=[float(a[region].std()) for a in values]
        print(name,high,flush=True)
        report['edges'][name]=high
        assert high[0]>high[1]>high[2] and high[2]<.1*high[0],name
        for a in values:assert np.array_equal(data[~region],a[~region])
for name,flat in [
 ('flat',np.ones_like(x)*.25),('ramp',x*.004),('vertical',np.where(x<60,.1,.75)),
 ('diagonal',np.where(x>y,.12,.55)),('slant',np.where(x>y*.37,.1,.8)),
 ('wire',np.where(abs(x-y)==0,.82,.04)),('grating',.2+.4*(x%2)),
 ('checker',.3+.3*((x+y)%2)),('corner',.12+.55*((x>=40)&(y>=35))),
 ('noise',.2+.003*rng.normal(size=x.shape)),('colour',np.where((x>y)[...,None],[.2,.5,.75],[.7,.1,.08]))]:
    evaluate(name,flat)
for name,dist,phase in [('vertical',x-63,y),('horizontal',y-63,x),('diagonal',x-y,x),('reverse',x+y-125,x)]:
    for label,signal in [('light',.009),('severe',.25),('thin',.09)]:
        data=np.where(dist==0,.43+signal*(1-2*(phase%2)),np.where((dist>0)&(label!='thin'),.8,.06))
        roi=(dist==0)&(x>=2)&(x<131)&(y>=2)&(y<125)
        evaluate(name+'-'+label,data,roi)
    paired=np.where(dist==0,.44+.15*(1-2*((phase//2)%2)),np.where(dist>0,.78,.09))
    mask=(dist==0)&(x>=4)&(x<129)&(y>=4)&(y<123)
    evaluate(name+'-paired',paired,mask)
# Exercise the final post-sharpen path, with a workgroup boundary through the line.
sample=np.where(x==64,.4+.08*(1-2*(y%2)),np.where(x>64,.8,.05))
plain=render(sample,0,other=.35)
fixed=render(sample,1,other=.35)
assert fixed[5:-5,64].std()<.15*plain[5:-5,64].std()
assert np.array_equal(plain[:,67:],fixed[:,67:])
assert np.frombuffer(k[4][:],'I')[64]>0
def derivative(tone,gain):
    # Probe every third pixel, assert the source and main-path counters survive.
    src=(rng.uniform(.05,1.35,(192,256,3))*np.exp2(rng.uniform(-6,.7,(192,256,1)))).astype('f')
    h,w=src.shape[:2]
    sample=src.reshape(-1,3)[::3]*np.float32(gain)
    count=len(sample)
    put(k[1],src)
    put(k[3],cpu.plan(tone=tone),12289*4)
    k[4][:]=bytes(len(k[4]))
    k.run(pack('8I8f10I4f',w,h,19,3,count,0,1,0,gain,0,0,0,.01,.1,0,0,*([0]*14)),(count+255)//256,1)
    assert k[1][:src.nbytes]==src.tobytes() and not any(k[4][:])
    result=np.frombuffer(k[2][:count*40],'f').reshape(count,10)
    y=np.array([.2126,.7152,.0722],'f')
    eps=np.maximum(.02,(sample*y).sum(axis=-1,keepdims=True))*.002
    channels=[]
    for j,d in enumerate([[1,1,1],[.7874,-.2126,-.2126],[-.0722,-.0722,.9278]]):
        low,high=[cpu.render(sample+sign*np.array(d,'f')*eps,res=.1,tone=tone)[:,18:21] for sign in (-1,1)]
        channels.append((high-low)*(gain/(2*eps)))
        if not j:mid=.5*(low+high)@y
    ref=np.column_stack([*channels,mid])
    err=abs(ref-result)
    rel=float(np.linalg.norm(err[:,:9])/np.linalg.norm(ref[:,:9]))
    record=dict(tone=tone,gain=gain,count=count,relativeError=rel,meanYError=float(err[:,9].mean()),peakYError=float(err[:,9].max()))
    print(record,flush=True)
    report['noise'].append(record)
    assert rel<.003 and err[:,9].max()<1.e-5
for t,g in [(0,1),(.55,.75),(1,1.4)]:derivative(t,g)
# Exercise the packaged YUV path as a full NV21->RGB compute dispatch.
from host import SH,BIN,SDK,cached
import os
import test_raw_statistics as vk
source=SH/'yuv_single_frame_isp.comp'
out=BIN/'yuv_single_frame_isp.spv'
gl=os.getenv('GLSLC') or sorted(SDK.glob('ndk/*/shader-tools/*/glslc*'))[-1]
cached(out,[source,*SH.glob('*.glsl')],[gl,'--target-env=vulkan1.1','-O',source,'-o',out])
argv=sys.argv
sys.argv=['lab',str(BIN)]
w,h=96,96
n=w*h
yu=vk.Kernel('yuv_single_frame_isp',[n*2,4096,n*3,n*4,n*4,n*4,n,256,256])
sys.argv=argv
for i in range(9):yu[i][:]=bytes(len(yu[i]))
yu[1][:1024]=np.arange(256,dtype='<u4').tobytes()
yu[0][n:n+n//2]=bytes([128])*(n//2)
def use_yuv(a,z):
    yu[0][:n]=a.astype('u1').tobytes()
    mask=-(513+1024*round(z*1023))/1048577 if z else 0
    push=pack('6I10f8I8f',w,h,w,h,0,n,1,1,1,*([0]*6),mask,*([0]*16))
    yu.run(push,(n+255)//256,1)
    return np.frombuffer(yu[2][:],'u1').reshape(h,w,3)
y,x=np.indices((h,w))
clean=np.where(x<50,35,194)
a=clean.copy()
a[:,50]=118+35*(1-2*(y[:,50]%2))
report['yuv']=[]
for z in [0,.55,1]:
    result=use_yuv(a,z)
    report['yuv'].append(float(result[5:-5,50,0].std()))
    assert np.array_equal(use_yuv(clean,z),use_yuv(clean,0))
print('YUV',report['yuv'])
assert report['yuv'][0]>report['yuv'][1]>report['yuv'][2] and report['yuv'][2]<1.
if len(sys.argv)>1:Path(sys.argv[1]).write_text(json.dumps(report,indent=2))
