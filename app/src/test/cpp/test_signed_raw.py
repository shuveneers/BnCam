"""python test_signed_raw.py SPIRV_FOLDER signed.dll (compiled RawSignedHost.cpp)."""
import ctypes as C
import sys, math, random
from struct import pack, unpack_from
from test_raw_statistics import Kernel

cpu=C.CDLL(sys.argv[2]).reference
cpu.argtypes=[C.c_void_p]+[C.c_int]*5+[C.c_float,C.c_void_p,C.c_void_p,C.c_int,C.c_void_p,C.c_void_p]
w,h=38,30
stride=w+6
size=w*h
k=Kernel("raw_jpeg_normalize",[stride*(h+2)*2,size*4+32,128,64])
f=Kernel("spectra_raw_finalize",[size*4,size*5+32,64,128,16])
guard=bytes([137])*32
peak=0
def run(cfa,phase,white,black,codes,known=(),noise=0,enable=True):
    global peak
    left,top=phase%2,phase//2
    src=(C.c_ushort*(stride*(h+2)))()
    start=top*stride+left
    for i,v in enumerate(codes):src[start+(i//w)*stride+i%w]=v
    raw=bytes(src)
    coords=sorted(set(y*w+x for x,y in known))
    ids=(C.c_int*len(coords))(*coords)
    levels=black+[noise*(i+1) for i in range(4)]+[noise*(i+1)/50 for i in range(4)]
    expected=(C.c_float*size)()
    stats=(C.c_int*7)()
    ok=cpu(C.byref(src,2*start),stride,w,h,phase,cfa,white,(C.c_float*12)(*levels),ids,len(ids),expected,stats)
    if not enable:
        assert not ok
        return
    assert ok and bytes(src)==raw
    k[0][:]=raw
    k[1][:]=bytes(size*4)+guard
    k[2][:]=b"".join(pack("ii",i%w,i//w) for i in coords).ljust(128,b"\0")
    k[3][:]=bytes(64)
    def push(mode):return pack("8If3I12f4I",stride,h+2,left,top,w,h,left,top,white,cfa,int(noise>0),len(coords),*levels,mode,0,0,0)
    k.run(push(0),(w+15)//16,(h+15)//16)
    if coords:k.run(push(1),1)
    assert bytes(k[0][:])==raw and bytes(k[1][size*4:])==guard
    values=unpack_from(f"{size}f",k[1])
    telemetry=unpack_from("7I",k[3])
    assert tuple(stats)==telemetry,(tuple(stats),telemetry)
    for i,(a,b) in enumerate(zip(values,expected)):
        assert math.isfinite(a) and abs(a-b)<3e-7,(i,a,b)
        peak=max(peak,abs(a-b))
    # Exercise the actual finalizer, including its non-negative conversion,
    # green calibration, lens gains, clipping map and partial workgroups.
    f[0][:]=k[1][:size*4]
    f[1][:]=bytes(size*5)+guard
    f[3][:]=bytes(128)
    # Camera2 even/odd gains refer to sensor rows, including in the green
    # diagnostic pass. Do not truncate negative calibration samples here.
    f.run(pack("14I4fI8fI",w,h,cfa^phase,cfa,left,top,0,2,2,1,1,0,0,0,
               .035,1,1,1.1,0,*([0]*8),0),1)
    g=unpack_from("4f",f[2])
    assert g[2:]==(1,1)
    for index in (0,1,w,w+1):
        ch=((index%w)%2+2*((index//w)%2))^phase^cfa
        if ch in (1,2):
            row=(top+index//w)%2
            assert abs(g[row]-values[index]*[2.2/2.1,2/2.1][row])<4e-7
    f[4][:]=pack("4f",2,2,2,2)
    f.run(pack("14I4fI8fI",w,h,cfa^phase,cfa,left,top,1,1,1,1,1,1,1,1,
               .035,1,1,1.1,0,*([0]*8),0),(w+15)//16,(h+15)//16)
    assert bytes(f[1][size*5:])==guard
    bounded=unpack_from(f"{size}f",f[1])
    for i,(a,b) in enumerate(zip(values,bounded)):
        ch=((i%w)%2+2*((i//w)%2))^phase^cfa
        if ch in (1,2): ch=1+(((i//w)+top)%2) # Camera2 even/odd sensor row
        target=min(4,max(0,a*2*[1,2.2/2.1,2/2.1,1][ch]))
        assert math.isfinite(b) and abs(target-b)<1e-6,(i,target,b)
    assert all(0<=q<=1 for q in unpack_from(f"{size//4}f",f[1],size*4))
    return values,telemetry

for invalid in (float('nan'),-1,1023,1022.5):
    run(0,0,1023,[invalid]*4,[64]*size,enable=False)
for white in (1023,4095,16383):
    for cfa in range(4):
        for phase in range(4):
            black=[63.75,62.5,65,66.25]
            levels=[63,64,65,66,white-1,white,white+5]
            codes=[levels[i%len(levels)] for i in range(size)]
            a,t=run(cfa,phase,white,black,codes,noise=.0001)
            assert t[6]==sum(v>=white for v in codes)
            for i,v in enumerate(a):
                b=black[(i%2+2*((i//w)%2))^phase]
                assert abs(v-(codes[i]-b)/(white-b))<3e-7
for sigma in (1,6):
    # Paired residuals in each physical channel, with unequal noise.
    codes=[64]*size
    for y in range(h):
        for x in range(w-2):
            ch=x%2+2*(y%2)
            codes[y*w+x]+=sigma*[1,2,3,5][ch]*(1 if x%4<2 else -1)
    a,t=run(0,0,1023,[64]*4,codes,noise=.001)
    for ch in range(4):
        vals=[v for i,v in enumerate(a) if (i%2+2*((i//w)%2))==ch]
        assert abs(sum(vals))<1e-7 and max(vals)>0>min(vals)
    print("symmetric",sigma,"signed mean",sum(a)/size,"early rectification bias",sum(max(0,v) for v in a)/size)
a,t=run(0,0,1023,[64]*4,[64]*size)
assert not any(a)
# Real low-contrast structures, unequal colour gains and shot/read profiles.
# No chromatic equalization, stripe suppression or row subtraction.
for cfa in range(4):
    gradient=[64+(i%w)//5+((i//w)%3)*2+[1,3,4,7][(i%2+2*((i//w)%2))^cfa] for i in range(size)]
    a,t=run(cfa,0,1023,[64]*4,gradient,noise=.001)
    assert t[1]==0
    for i,v in enumerate(a):
        gain=[1.9,1,1.08,2.4][(i%2+2*((i//w)%2))^cfa]
        assert abs(v*gain-(gradient[i]-64)*gain/959)<1e-7
rng=random.Random(44)
a,t=run(3,3,1023,[64]*4,[max(0,round(rng.gauss(64,12))) for _ in range(size)],noise=.01)
assert t[1]==0
known=[(0,0),(6,6),(8,6),(6,8),(8,8),(6,6)]
codes=[64]*size
for x,y in known:codes[y*w+x]=0 if y==8 else 1023
points=[(16,6,620),(24,6,1023),(30,6,800),(31,6,430),(12,25,1023)]
for x,y,v in points:codes[y*w+x]=v
for x in range(w):codes[14*w+x]=700
for x in range(20,w,2):
    for y in range(20,h,2):codes[y*w+x]=550
for noise in (0,.0001):
    a,t=run(3,3,1023,[64]*4,codes,known,noise)
    assert t[:3]==(5,1,0) and t[5:]==(3,5),t
    for i,v in enumerate(a):
        fix=(i%w,i//w) in known or i==6*w+16
        assert abs(v-(0 if fix else (codes[i]-64)/959))<2e-7
# An unmapped outlier adjacent to a mapped site is never reclassified
# after the known correction. Sparse edge clusters abstain without support.
codes=[64]*size
codes[6*w+6]=codes[6*w+8]=600
a,t=run(0,0,1023,[64]*4,codes,[(6,6)])
assert a[6*w+6]==0 and a[6*w+8]>.5 and t[1]==0
a,t=run(0,0,1023,[64]*4,codes,[(0,0),(0,2),(2,0),(2,2)])
assert t[2]>0
# Separate manual JPEG and physical payload whites. Sensor saturation remains
# visible even if a mapped hot site is repaired, including with larger working white.
for manual in (900,2047):
    src=[64]*(stride*(h+2))
    src[6*stride+6]=1023
    src[12*stride+12]=1023
    src[20*stride+10]=950
    k[0][:]=pack(f"{len(src)}H",*src)
    k[2][:]=pack("ii",6,6)+bytes(120)
    k[3][:]=bytes(64)
    for mode in (0,1):
        push=pack("8If3I12f4I",stride,h+2,0,0,w,h,0,0,manual,3,0,1,*([64]*4+[0]*8),mode,1023,0,0)
        k.run(push,3 if not mode else 1,2 if not mode else 1)
    assert unpack_from("2I",k[3],20)==(1,2)
    assert unpack_from("f",k[1],(6*w+6)*4)[0]==0
    assert abs(unpack_from("f",k[1],(12*w+12)*4)[0]-959/(manual-64))<1e-6

# Packed RAW10 and right-justified RAW_SENSOR, arbitrary byte stride and odd crop.
capture=Kernel("raw_capture_canonicalize",[128*32,size*2+32])
for fmt in (0,1):
    for white in ([1023] if not fmt else [1023,4095,16383]):
        source=[rng.randint(0,white) for _ in range(44*32)]
        encoded=bytearray(128*32)
        for y in range(32):
            for x in range(44):
                code=source[y*44+x]
                if fmt:
                    j=128*y+2*x
                    encoded[j:j+2]=pack("H",code)
                else:
                    j=128*y+5*(x//4)
                    encoded[j+x%4]=code>>2
                    encoded[j+4]|=(code&3)<<(2*(x%4))
        capture[0][:]=bytes(encoded)
        for payload in ([1023,4095] if not fmt else [white]):
            nb=[60,61,62,63]
            pb=nb if white==payload else [v*4 for v in nb]
            capture[1][:]=bytes(size*2)+guard
            capture.run(pack("19I",44,32,w,h,128,2 if fmt else 0,1,1,fmt,white,payload,*nb,*pb),(size+511)//512)
            codes=unpack_from(f"{size}H",capture[1])
            for i,v in enumerate(codes):
                site=i%2+2*((i//w)%2)
                z=source[(i//w+1)*44+i%w+1]
                target=pb[site]+(z-nb[site])*(payload-pb[site])/(white-nb[site])
                assert abs(v-max(0,target))<=.501
            assert bytes(capture[0][:])==encoded and bytes(capture[1][size*2:])==guard
            run(3,3,payload,[b-.25 for b in reversed(pb)],codes)
print("PASS RAW10 / RAW_SENSOR publication and independent payload clipping")
print("PASS signed RAW, defects, preserved detail, bounded finalize. CPU/GPU max abs",peak)
