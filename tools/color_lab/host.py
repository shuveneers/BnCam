"""Build exact production units and two controlled counterfactual headers."""
import ctypes as ct, os, sys, shutil, subprocess as sp, hashlib
from pathlib import Path
import numpy as np
from captures import ROOT,BASE
LAB=Path(__file__).parent.resolve()
CPP=ROOT/'app/src/main/cpp'
KT=ROOT/'app/src/main/java/com/bncam/core'
SH=CPP/'vulkan/shaders'
TEST=ROOT/'app/src/test/cpp'
SDK=Path(os.environ.get('ANDROID_HOME',str(Path.home()/'AppData/Local/Android/Sdk')))
BIN=BASE/'bin'
BIN.mkdir(parents=True,exist_ok=True)
def cached(out,inputs,cmd):
    key=hashlib.sha256(repr(list(map(str,cmd))).encode())
    for p in sorted(inputs):key.update(p.read_bytes())
    marker=out.with_suffix(out.suffix+'.sha')
    if not(out.exists() and marker.exists() and key.hexdigest()==marker.read_text()):
        sp.run(list(map(str,cmd)),check=True,cwd=BIN)
        marker.write_text(key.hexdigest())

def build():
    src=(LAB/'Color5E.glsl').read_text()
    (BIN/'Tone5E.h').write_text((LAB/'Tone5E.h').read_text().replace('bncam::tone','bncam::frozen').replace('vulkan/shaders/RawShoulder.glsl','Shoulder5E.glsl'))
    (BIN/'Shoulder5E.glsl').write_bytes((LAB/'Shoulder5E.glsl').read_bytes())
    (BIN/'Color5E.h').write_text(src.replace('bncam::baseline','bncam::previous'))
    for name,namespace,match in [('Unrestricted','unrestricted','(1.0f-0.42f*warmth)'),('Confidence','confident','confidence*light')]:
        if src.count(match)!=1:raise RuntimeError('Review ablation anchor '+match)
        (BIN/(name+'.h')).write_text(src.replace('bncam::baseline','bncam::'+namespace).replace(match,'light' if name=='Confidence' else '1.0f'))
    cc=[os.environ['CXX']] if 'CXX' in os.environ else [sys.executable,'-m','ziglang','c++']
    # zig c++ defines NDEBUG with -O2. The native regression gates use assert().
    flags=['-std=c++17','-O2','-UNDEBUG','-I',CPP,'-I',BIN]
    lib=BIN/('lab.dll' if os.name=='nt' else 'liblab.so')
    deps=[*CPP.glob('*.h'),*SH.glob('*.glsl'),*BIN.glob('*.h'),BIN/'Shoulder5E.glsl']
    registry=(CPP/'RawCameraColorProfileRegistry.cpp').read_text()
    # Extract the exact production validators without pulling in the Android JNI registration methods.
    portable=registry[:registry.index('std::array<float, 9> readMatrix')].replace('#include <jni.h>','')
    portable+='}\n'+registry[registry.index('bool RawCameraNativeHueSatProfile::valid'):registry.index('RawCameraColorProfileRegistry& RawCameraColorProfileRegistry::instance')]+'}\n'
    (BIN/'validation.cpp').write_text(portable)
    units=[LAB/'native.cpp',BIN/'validation.cpp',CPP/'RawCameraDngForwardTransform.cpp',CPP/'RawCameraColorProfileResolver.cpp']
    cached(lib,deps+units,cc+flags+['-shared','-fPIC',*units,'-o',lib])
    exe=BIN/('RawColorTest.exe' if os.name=='nt' else 'RawColorTest')
    cached(exe,deps+[TEST/'RawColorTest.cpp'],cc+flags+[TEST/'RawColorTest.cpp','-o',exe])
    (BIN/'test.log').write_bytes(sp.check_output([exe,BIN/'test.bin']))
    for name in ('SupportRecoveryTest','SoftHighlightToneTest','RawColourContinuityTest','RawPrimaryRampTest','GradientHighlightRecoveryTest'):
        test=TEST/(name+'.cpp')
        target=BIN/(name+('.exe' if os.name=='nt' else ''))
        cached(target,deps+[test],cc+flags+[test,'-o',target])
        report=sp.check_output([target]).decode()
        with (BIN/'test.log').open('a') as f:f.write(name+' PASS\n'+report)
    for name in ('RawCameraColorProfileResolverTest','RawCameraCalibratedColorIntegrationTest'):
        test=CPP/'tests'/(name+'.cpp')
        target=BIN/(name+('.exe' if os.name=='nt' else ''))
        cached(target,deps+[test,*units[1:]],cc+flags+[test,*units[1:],'-o',target])
        sp.run([target],check=True)
        with (BIN/'test.log').open('a') as f:f.write(name+' PASS\n')
    return ct.CDLL(str(lib))

def shader_build():
    gl=os.getenv('GLSLC') or shutil.which('glslc') or sorted(SDK.glob('ndk/*/shader-tools/*/glslc*'))[-1]
    for name,src,args in [('raw_preview','raw_preview_image',['-DBNCAM_RAW_PREVIEW_BUFFER_OUTPUT=1']),
            ('spectra_tone_resident','spectra_tone_resident',[]),('spectra_demosaic_resident','spectra_demosaic_resident',[])]:
        path=SH/(src+'.comp')
        out=BIN/(name+'.spv')
        cached(out,[path,*SH.glob('*.glsl')],[gl,'--target-env=vulkan1.1','-O',*args,path,'-o',out])
    # Only the laboratory copy exposes the signed pre-tone input in unused binding 4.
    probe=(SH/'raw_preview_image.comp').read_text()
    anchor='vec3 rgb = colorTransform(sensor) * pc.postRawGain;'
    assert probe.count(anchor)==1
    source=BIN/'preview_tap.comp'
    source.write_text(probe.replace(anchor,anchor+"""
    uint offset=3u*(gid.y*pc.previewWidth+gid.x);
    localToneBase[offset]=rgb.x;
    localToneBase[offset+1]=rgb.y;
    localToneBase[offset+2]=rgb.z;"""))
    out=BIN/'preview_tap.spv'
    cached(out,[source,*SH.glob('*.glsl')],[gl,'--target-env=vulkan1.1','-O','-I',SH,'-DBNCAM_RAW_PREVIEW_BUFFER_OUTPUT=1',source,'-o',out])
    return sp.check_output([gl,'--version'],text=True).strip()

def compiler():
    java=os.getenv('JAVA_LAB') or shutil.which('java') or 'C:/Program Files/Android/Android Studio/jbr/bin/java.exe'
    modules=Path(os.environ.get("GRADLE_USER_HOME", Path.home()/'.gradle'))/'caches/modules-2/files-2.1'
    def jar(mod,ver='*'):
        return sorted(modules.glob('*/'+mod+'/'+ver+'/*/'+mod+'-*.jar'))[-1]
    std=jar('kotlin-stdlib','2.2.10')
    jars=[jar('kotlin-compiler-embeddable','2.2.10'),std,jar('kotlin-reflect','2.2.10'),jar('kotlin-script-runtime','2.2.10'),*[jar(i) for i in ['kotlinx-coroutines-core-jvm','annotations']]]
    cp=os.pathsep.join(map(str,jars))
    android=sorted(SDK.glob('platforms/android-*/android.jar'))[-1]
    return java,std,cp,android

def kotlin(rows=()):
    java,std,cp,android=compiler()
    sources=[KT/'quality/RawColorTransformEngine.kt',KT/'quality/RawColorHistory.kt',KT/'capture/DefaultRawMeteringArchitecture.kt',LAB/'Probe.kt']
    bounds=(KT/'capture/CameraControlPolicy.kt').read_text().split('data class ExposureBounds(')[1].split(')')[0]
    (BIN/'Bounds.kt').write_text('package com.bncam.core.capture\ndata class ExposureBounds('+bounds+')')
    with (BIN/'Bounds.kt').open('a') as f:
        f.write('\ndata class NormalizedPoint('+(KT/'capture/CameraControlPolicy.kt').read_text().split('data class NormalizedPoint(')[1].split('}')[0]+'}')
    sources.extend([KT/'capture/ExposureStatistics.kt',BIN/'Bounds.kt',*(KT/'capture'/(n+'.kt') for n in ['RawFlickerConstraint','DefaultRawExposureAllocator','DefaultRawShutterManualFallbackPolicy'])])
    out=BIN/'probe.jar'
    cached(out,sources,[java,'-cp',cp,'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler','-no-stdlib','-no-reflect','-cp',os.pathsep.join(map(str,[android,std])),'-d',out,*sources])
    data=''.join(' '.join(map(str,row))+'\n' for row in rows)
    resp=sp.check_output([java,'-cp',os.pathsep.join(map(str,[out,std,android])),'ProbeKt'],text=True,input=data)
    answer={}
    for line in resp.splitlines():
        k,*a=line.split()
        answer.setdefault(k,[]).append(a[0] if k=='owner' or a[0]=='rejected' else list(map(float,a)))
    return answer

def params(wp=0,bp=0,photo_contrast=0,tone=0,**kw):
    p=np.zeros(13,'f')
    p[[1,4,5,12]]=[photo_contrast,wp,bp,tone]
    return p

def fp(a):return a.ctypes.data_as(ct.POINTER(ct.c_float))

class CPU:
    def __init__(self):
        self.lib=build()
    def bradford(self,src,dst):
        a,b=[np.ascontiguousarray(v,'f') for v in (src,dst)]
        out=np.zeros((3,3),'f')
        self.lib.bradford(fp(a),fp(b),fp(out))
        return out
    def profile(self,profiles,direct,gains,exact=True,sensor=0):
        rows=[]
        for p,m in profiles:
            row=[p['CalibrationIlluminant1'][0],(p['CalibrationIlluminant2'] or [0])[0]]
            for tag in ['ColorMatrix','CameraCalibration','ForwardMatrix']:
                for i in ['1','2']:row.extend(p.get(tag+i) or np.eye(3).ravel())
            row.extend(np.ravel(m))
            row.extend(p['AnalogBalance'] or [1,1,1])
            rows.append(row)
        a,b,g=[np.ascontiguousarray(v,'f') for v in (rows,direct,gains)]
        assert a.shape==(len(rows),68) and b.size==9 and g.size==3
        out=np.zeros(35,'f')
        self.lib.profile(len(rows),fp(a),fp(b),fp(g),int(exact),int(sensor),fp(out))
        return out.astype(float)
    def local(self,terms):
        p=np.ascontiguousarray(terms,'f')
        assert p.size==11
        out=np.zeros(7,'f')
        self.lib.local(fp(p),fp(out))
        return out.tolist()
    def plan(self,**kw):
        p=params(**kw)
        out=np.zeros(445,'f')
        self.lib.plan(fp(p),fp(out))
        return out
    def preview_noise(self,so,g,m):
        a,b,c=[np.ascontiguousarray(x,'f') for x in (so,g,m)]
        assert (a.size,b.size,c.size)==(6,3,9)
        out=np.zeros(2,'f')
        self.lib.projectPreview(fp(a),fp(b),fp(c),fp(out))
        w=(((m[[0,2]]-m[1])*g)**2).mean(axis=0)
        ref=np.array([(w*g[1]/g)@a.reshape(3,2)[:,0],w@a.reshape(3,2)[:,1]])
        assert np.allclose(out,ref,rtol=2e-6,atol=1e-10)
        return out
    def previous(self,v,sigma=.01,res=0,flags=0,**kw):
        return self.render(v,sigma,res,flags|32,**kw)
    def render(self,v,sigma=.01,res=0,flags=0,**kw):
        a=np.ascontiguousarray(v,'f')
        out=np.empty((*a.shape[:-1],22),'f')
        p=params(**kw)
        fn=self.lib.render5e if flags&32 else self.lib.render
        fn(a.size//3,fp(a),fp(p),ct.c_float(sigma),ct.c_float(res),flags,fp(out))
        return out.astype(float)
    def reserve(self,inputs):
        v=np.ascontiguousarray(inputs,'f').reshape(-1,3)
        out=np.empty(len(v),'f')
        self.lib.reserve(len(v),fp(v),fp(out))
        return out
    def awb(self,rgb,gains,owner):
        v=np.ascontiguousarray(rgb,'f')
        g=np.ascontiguousarray(gains,'f')
        o=np.empty(9,'f')
        self.lib.resolve_awb(v.size//3,fp(v),fp(g),owner,fp(o))
        return o

if __name__=='__main__':
    a=np.stack(np.meshgrid(*([np.linspace(0,1,17)]*3)),axis=-1).reshape(-1,3)
    cpu=CPU()
    r=cpu.render(a)
    print('cube',sum(r[:,0]<r[:,1]),min(r[:,0]),max(1-r[:,0]/r[:,1]),flush=True)
    print(shader_build(),flush=True)
    print(kotlin([[.005,.18]]))
