# Numerical support recovery check. Pass one or more local photo ZIPs in argv.
import ctypes as ct
import io, json, os, subprocess as sp, sys, zipfile, time
import numpy as np
from host import CPP,BIN,cached
from captures import rawpy

def build(folder, label):
    cpp=BIN/(label+'.cpp')
    cpp.write_text('''#include "SupportRecovery.h"
extern "C"
#ifdef _WIN32
__declspec(dllexport)
#endif
int simulate(const uint16_t* a,const uint8_t* s,int w,int h,const float* p,uint16_t* o,int32_t* stats) {
    return bncam::support::recover({a,s,w,h,0,0,w*2,2,p},o,stats);
}
''')
    if label=='support':
        # The second pass reads the same anchor and reuses the first output.
        with cpp.open('a') as source:
            source.write('''
extern "C"
#ifdef _WIN32
__declspec(dllexport)
#endif
int appendLong(const uint16_t* a,const uint8_t* s,int w,int h,const float* p,uint16_t* o,int32_t* stats) {
    return bncam::support::recover({a,s,w,h,0,0,w*2,2,p},o,stats,false);
}
''')
    lib=BIN/(label+('.dll' if os.name=='nt' else '.so'))
    cc=[os.environ['CXX']] if 'CXX' in os.environ else [sys.executable,'-m','ziglang','c++']
    cached(lib,[cpp,folder/'SupportRecovery.h'],cc+['-std=c++17','-O2','-shared','-fPIC','-I',folder,cpp,'-o',lib])
    return ct.CDLL(str(lib))

def main(paths):
    from pathlib import Path
    engine=build(CPP,'support')
    fn=engine.simulate
    reference=os.environ.get('BNC_SUPPORT_BASELINE')
    old=build(Path(reference),'support_old').simulate if reference else None
    def ptr(a):return ct.c_void_p(a.ctypes.data)
    results=[]
    for path in paths:
        with zipfile.ZipFile(path) as z:
            for n in z.namelist():
                if not n.lower().endswith('.dng'):continue
                with rawpy.imread(io.BytesIO(z.read(n))) as raw:
                    # Use the actual mosaic as a fixed radiance proxy. No inference
                    # about the unknown signal above the original white point.
                    a=np.ascontiguousarray(raw.raw_image_visible,dtype=np.uint16)
                    h,w=a.shape
                    black=np.array(raw.black_level_per_channel,dtype='f')[raw.raw_pattern]
                    white=raw.white_level
                    rng=np.random.default_rng(42)
                    for ratio in (.25,3.0):
                        # Same CFA phase. Inject known camera motion and noise.
                        s=np.empty_like(a)
                        for j in range(2):
                            for i in range(2):
                                zero=black[j,i]
                                v=a[j::2,i::2].astype('f')-zero
                                sigma=np.sqrt(.05*np.maximum(0,v*ratio)+.36)
                                sample=v*ratio+zero+sigma*rng.standard_normal(v.shape,dtype='f')
                                s[j::2,i::2]=np.round(np.clip(sample,0,white))
                        s=np.roll(s,(-4,6),(0,1))
                        params=np.array([*black.flat,*black.flat,white,white,ratio],dtype='f')
                        out=np.empty_like(a)
                        stats=np.zeros(4,'i')
                        def measure(call):
                            times=[]
                            for _ in range(4 if old else 1):
                                stats.fill(0)
                                start=time.perf_counter()
                                ok=call(ptr(a),ptr(s),w,h,ptr(params),ptr(out),ptr(stats))
                                times.append((time.perf_counter()-start)*1000)
                            return dict(accepted=bool(ok),shift=stats[:2].tolist(),cells=int(stats[2]),
                                        status=int(stats[3]),ms=float(np.median(times[-3:])))
                        baseline=measure(old) if old else None
                        result=measure(fn)
                        if result['accepted']:
                            assert out.max()<=white
                            # Unclipped midtone cells must be identical. Mixed
                            # cells are covered by the native colour/edge test.
                            mid=(a>.18*white)&(a<.65*white)
                            mask=np.logical_and.reduce([mid[j::2,i::2] for j in range(2) for i in range(2)])
                            for j in range(2):
                                for i in range(2):
                                    assert np.array_equal(a[j::2,i::2][mask],out[j::2,i::2][mask])
                        results.append(dict(file=n,ratio=ratio,baseline=baseline,**result))
                        if ratio<1:
                            short,shortLevels,shortResult=s,params,out
                    if old:
                        # Time the two complete native passes with preallocated
                        # destinations. Alternate run order to reduce cache bias.
                        merged=np.empty_like(a)
                        prev=np.empty_like(a)
                        times=[[],[]]
                        for attempt in range(8):
                            for current in (attempt%2,1-attempt%2):
                                start=time.perf_counter()
                                call=fn if current else old
                                buf=merged if current else prev
                                stats.fill(0)
                                accepted=call(ptr(a),ptr(short),w,h,ptr(shortLevels),ptr(buf),ptr(stats))
                                stats.fill(0)
                                if current:
                                    second=engine.appendLong if accepted else fn
                                    second(ptr(a),ptr(s),w,h,ptr(params),ptr(merged),ptr(stats))
                                else:
                                    old(ptr(prev if accepted else a),ptr(s),w,h,ptr(params),ptr(merged),ptr(stats))
                                times[current].append((time.perf_counter()-start)*1000)
                                if current and result['accepted'] and accepted:
                                    assert np.array_equal(merged,np.where(out!=a,out,shortResult))
                        results[-1]['pairMs']={label:float(np.median(t[1:]))
                            for label,t in zip(('before','after'),times)}
    print(json.dumps(results,indent=2))
if __name__=='__main__':main(sys.argv[1:])
