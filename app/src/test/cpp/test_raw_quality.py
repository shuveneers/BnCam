"""Run against RawCandidateHost.cpp built as a shared library. No SDK or phone required."""
import ctypes as C
import math
import random
import statistics
import sys
import time

lib = C.CDLL(sys.argv[1])
Summary = C.c_float * (80 + 60 * 82 + 12)
lib.match.restype = None
lib.sample.argtypes = [C.c_void_p, C.c_int, C.POINTER(C.c_int), C.POINTER(C.c_float), C.POINTER(C.c_float)]
lib.match.argtypes = [C.POINTER(C.c_float)] * 3

def fixture(scene, sigma=0., seed=1, cfa=0, packed=False, phase=0, model=True,
            size=(192, 144), crop=(3, 5), roi=None, stride=2, shot=0):
    w, h = size
    row = (w//4*5 if packed else w*stride) + 32
    buf = bytearray(row*h)
    white = 1023 if packed else 4095
    black = [white*r for r in (.02,.04,.06,.08)]
    rand = random.Random(seed)
    for y in range(h):
        for x in range(w):
            site = ((x&1)+2*(y&1)) ^ phase
            val = scene(x,y,site^cfa)
            if sigma or shot:
                val += rand.gauss(0, math.sqrt(sigma*sigma+shot*max(0,val)))
            code = min(white,max(0,round(black[site]+val*(white-black[site]))))
            i = row*y
            if packed:
                i += x//4*5
                buf[i+x%4] = code>>2
                buf[i+4] |= (code&3) << (2*(x%4))
            else:
                i += stride*x
                buf[i:i+2] = code.to_bytes(2,'little')
    a,b=crop
    rect=(a,b,w-2*a,h-2*b)
    layout=(C.c_int*16)(w,h,row,stride if not packed else 0,int(packed),cfa,phase,white,*rect,*(roi or (0,0,0,0)))
    cal=(C.c_float*12)(*black,*([shot,sigma*sigma+1e-10]*4 if model else [0]*8))
    return bytes(buf),len(buf),layout,cal

def run(*args,**kwargs):
    out=Summary()
    assert lib.sample(*fixture(*args,**kwargs),out)
    assert all(math.isfinite(x) for x in out)
    return out

def flat(k):return lambda x,y,c:k
def edges(blur,vertical=True):
    # Gaussian-smoothed step edge train, sigma in sensor pixels.
    return lambda x,y,c:.30+.16*math.erf((abs(((x if vertical else y)+10)%40-20)-10)/max(.01,blur*math.sqrt(2)))
def texture(x,y,c):return .35+.13*math.sin(x*.72)+.11*math.cos(y*.55)+.06*math.sin(.2*x+.4*y)
def noise_trials():
    clean=run(edges(.2))
    print("sharp, defocused, flat, texture:", *(round(a[33],4) for a in (clean,run(edges(3)),run(flat(.2)),run(texture))))
    assert clean[33] > run(edges(3))[33]+.15
    assert clean[14]>0 and clean[15]<0
    assert run(edges(.2,False))[15]>0
    # Horizontal motion smears vertical edges while preserving horizontal ones.
    cross=lambda x,y,c:(edges(.2)(x,y,c)+edges(.2,False)(x,y,c))*.5
    sharp=run(cross)
    for axis in (0,1):
        a=run(lambda x,y,c:sum(cross(x+i*(1-axis),y+i*axis,c) for i in range(-4,5))/9)
        assert a[14+axis]<sharp[14+axis]*.7 and abs(a[15-axis]-sharp[15-axis])<.025
        assert a[33]<sharp[33]
    for noise in (.002,.012,.035):
        flats=[run(flat(.05),noise,i) for i in range(6)]
        sharp=[run(edges(.2),noise,i,shot=.0001) for i in range(6)]
        blur=[run(edges(3),noise,i,shot=.0001) for i in range(6)]
        q=lambda frames:statistics.mean(a[33]*a[34] for a in frames)
        print("sigma, flat, sharp, blur (confidence weighted):",noise,*(round(q(a),5) for a in (flats,sharp,blur)))
        assert q(flats)<.015 and q(sharp)>q(blur)+.12
        assert q(sharp)<q([clean])+.035 and q([clean])>q(blur)
        assert all(abs(a[4]/a[5]-1)<.20 for a in flats)
        assert q([run(texture)])>q(flats)+.05
    assert run(flat(.1),.02,model=False)[34]<.15
    assert run(edges(.25),.01,model=False)[0]==0
    assert run(lambda x,y,c:1 if (x*89+y*71)%503==0 else .03)[34]<.1
    assert run(lambda x,y,c:0 if x%4<2 else 1)[34]==0

def distribution():
    dark=run(flat(.035),.001)
    dim=run(flat(.001),.012)
    bright=run(flat(1.0))
    small=run(lambda x,y,c:1 if 60<=x<90 and 40<=y<60 else .04)
    lamp=run(lambda x,y,c:1 if x%71==0 and y%23==0 else .02)
    print("dark/small TV/lamp/full highlight fractions",dark[8],small[8],lamp[8],bright[8])
    near=run(lambda x,y,c:1.-1./(4095*(1.-(.02+.02*c))))
    assert near[25]==1 and near[26]==0 and near[27]==0
    assert bright[26]==1 and bright[27]==1
    assert 0<small[8]<.1 and lamp[8]<.005 and bright[8]==1
    assert dark[9]==0 and dark[10]==0 and dim[10]>.9 and dim[9]>.3 and dim[11]<dim[9]
    assert dark[13]>.9 and dim[13]<.3
    assert all(x<=y for x,y in zip(small[20:24],small[21:25]))
    inside=lambda x,y:50<=x<140 and 32<=y<112
    roi=(50,32,90,80)
    a=run(lambda x,y,c:edges(.2 if inside(x,y) else 3)(x,y,c),roi=roi)
    b=run(lambda x,y,c:edges(3 if inside(x,y) else .2)(x,y,c),roi=roi)
    print("subject vs background",a[69],b[69],a[33],b[33])
    assert a[69]>b[69]+.15 and a[33]<b[33]
    for phase in range(4):
        for cfa in range(4):
            for packed in (True,False):
                a=run(lambda x,y,c:1 if c==phase else .17,packed=packed,cfa=cfa,phase=phase,
                      stride=4,size=(192+4*cfa,144+phase*2),crop=(phase,3))
                assert a[3]==48*81 and a[8]==0 and a[16+phase]==1 and sum(a[16:20])==1
                assert abs(a[1]-(1+3*.17)/4)<.001
    a,b=run(texture,packed=True),run(texture)
    assert abs(a[33]-b[33])<.02 and abs(a[22]-b[22])<.01
    data,n,l,cal=fixture(texture)
    assert not lib.sample(data,n-128,l,cal,Summary())
    l[2]=8
    assert not lib.sample(data,n,l,cal,Summary())

def motion():
    def match(a,b):
        r=(C.c_float*8)()
        lib.match(a,b,r)
        return list(r)
    def pattern(x,y,c):return .32+.08*math.sin(x*x*.015+y*.4)+.065*math.sin(y*y*.031+x*.2)
    a=run(pattern)
    b=run(lambda x,y,c:pattern(x-2,y,c))
    r=match(a,b)
    print("sparse motion confidence, dx, dy, inliers",r[:4])
    assert r[0]>.4 and r[1]==2 and r[2]==0
    assert match(run(flat(.3)),run(flat(.3)))[0]==0
    assert match(a,run(lambda x,y,c:pattern(x,y,c)*.5))[0]==0
    assert match(a,a)[1:3]==[0,0]
    roi=(64,40,64,64)
    local=match(run(pattern,roi=roi),run(lambda x,y,c:pattern(x-2 if 62<=x<130 and 38<=y<106 else x,y,c),roi=roi))
    assert local[0]>.4 and local[1]==0 and local[4]>.35 and local[5]==2
    print("global vs local motion",local)

def benchmark():
    # Tile the synthetic scene across a 4096x3072 plane, 32 bytes of row padding.
    buf,n,l,cal=fixture(texture,size=(256,192),crop=(0,0))
    plane=b''.join((buf[i:i+512]*16+bytes(32)) for i in range(0,n,544))*16
    l[0],l[1],l[2],l[10],l[11]=4096,3072,8224,4096,3072
    l[12],l[13],l[14],l[15]=1100,800,1024,768
    f=plane,len(plane),l,cal
    a=Summary()
    for _ in range(50):assert lib.sample(*f,a)
    t=[]
    for _ in range(500):
        start=time.perf_counter_ns()
        lib.sample(*f,a)
        t.append((time.perf_counter_ns()-start)/1e6)
    print("4096x3072 CPU ms/frame median, p95",statistics.median(t),sorted(t)[474])
    results=(C.c_float*8)()
    b=Summary()
    assert lib.sample(*f,b)
    t=[]
    for _ in range(500):
        start=time.perf_counter_ns()
        lib.match(a,b,results)
        t.append((time.perf_counter_ns()-start)/1e6)
    print("CPU ms/pair median, p95",statistics.median(t),sorted(t)[474])

if __name__=="__main__":
    noise_trials()
    distribution()
    motion()
    benchmark()
    print("PASS")
