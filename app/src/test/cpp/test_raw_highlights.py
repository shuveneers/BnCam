"""Run with candidate.dll signed.dll [task3.dll]. No capture files used.
Each sparse measurement is checked against an independent full RAW16 pass.
"""
import ctypes as C
import sys, statistics as stats, random, math, time
from array import array

dense=C.CDLL(sys.argv[2]).dense
dense.argtypes=[C.c_void_p]+[C.c_int]*4+[C.c_void_p]
def load(path):
    f=C.CDLL(path).sample
    f.argtypes=[C.c_void_p,C.c_int,C.c_void_p,C.c_void_p,C.c_void_p]
    return f
new=load(sys.argv[1])
old=load(sys.argv[3]) if len(sys.argv)>3 else None
def setup(w,h,background=90):
    global stride,width,height,plane,ptr,args
    width,height=w,h
    stride=w+16
    plane=array("H",[background])*(stride*h)
    ptr=C.c_void_p(plane.buffer_info()[0])
    layout=(C.c_int*16)(w,h,stride*2,2,0,3,0,1023,0,0,w,h,0,0,0,0)
    cal=(C.c_float*12)(*([64]*4+[.0001,1e-6]*4))
    args=(ptr,len(plane)*2,layout,cal)
def measure(fn):
    out=(C.c_float*5012)()
    assert fn(*args,out)
    assert all(math.isfinite(x) for x in out)
    if fn is new:
        assert out[5000]==49152 and 0<=out[5001]<=4096
        assert out[27]+out[5002]<=1.000001 and out[5007]>0
        assert abs(sum(out[28:32])/4-out[26])<1e-6
    return out
def truth():
    d=(C.c_int*6)()
    dense(ptr,stride,width,height,3,d)
    return list(d)
def patch(x,y,n,aspect=1,channels=(0,1,2,3),lamp=False,code=1023):
    # Number of clipped sites in successive cells. BGGR blue is site zero.
    cells=8202+math.ceil((n-32808)/3) if lamp else math.ceil(n/len(channels))
    a=max(1,int(math.sqrt(cells*aspect)))
    b=math.ceil(cells/a)
    left=max(0,min(width//2-a,x//2-a//2))
    top=max(0,min(height//2-b,y//2-b//2))
    for j in range(b):
        for k in channels:
            if lamp:
                # 8202 full cells, remaining sites in Gr/Gb/R.
                limit=8202 if k==0 else 8202+(n-32808+3-k)//3
            else:limit=(n+len(channels)-1-channels.index(k))//len(channels)
            count=min(a,max(0,limit-j*a))
            if count:
                pos=(2*(top+j)+k//2)*stride+2*left+k%2
                plane[pos:pos+count*2:2]=array("H",[code])*count
def benchmark(fn):
    out=(C.c_float*5012)()
    times=[]
    for i in range(125):
        start=time.perf_counter_ns()
        assert fn(*args,out)
        times.append((time.perf_counter_ns()-start)/1e6)
    return round(stats.median(times[5:]),4)
setup(4096,3072)
print("median ms, repeated plane",benchmark(old) if old else None,benchmark(new))
assert sum(truth())==measure(new)[26]==0
def origin(extent,index,count,seed):
    return (16*index+2+(seed*37+index*17)%13)*(extent-18)//(16*count)+9
rng=random.Random(304)
places=[(rng.randrange(width),rng.randrange(height)) for _ in range(48)]
places += [(0,0),(4095,0),(0,3071),(4095,3071),(2048,1536),(512,512)]
places += [(origin(width,u,8,3*v+1),origin(height,v,6,5*u+4)) for u,v in [(0,0),(5,4)]]
total=[0,0]
errors=[0,0]
for n in [29,526,1142,2950,58684]:
    estimates=[[],[]]
    full=[];blue=[];hits=0
    for i,(x,y) in enumerate(places):
        aspect=(1,3,.4,1.8)[i%4]
        patch(x,y,n,aspect,lamp=n==58684)
        d=truth()
        assert sum(d[:4])==n
        a=measure(new)
        if old:estimates[0].append(measure(old)[26])
        estimates[1].append(a[26])
        hits+=a[5004]+a[5005]+a[5011]>0
        if n==58684:
            assert d[4]==d[3]==8202
            full.append(a[27]);blue.append(a[31])
            assert a[27]>0 and a[31]>0
        patch(x,y,n,aspect,lamp=n==58684,code=90)
    p=n/(width*height)
    print("sites",n,"truth %",round(100*p,7),"detected",hits,"/",len(places))
    for k,data in enumerate(estimates):
        if not data:continue
        mae=stats.mean(abs(v-p) for v in data)
        total[k]+=data.count(0)
        errors[k]+=mae
        print(" old" if k==0 else " new","FN",data.count(0),"mean/min/max %",*[round(v*100,7) for v in (stats.mean(data),min(data),max(data))],
              "MAE pp",round(mae*100,7),"relative MAE %",round(mae/p*100,2))
    if full:
        print("full cell and blue truth/means %",8202*400/(width*height),stats.mean(full)*100,stats.mean(blue)*100)
        assert abs(stats.mean(full)-8202*4/(width*height))<.0002
        assert mae<.0005
    if n>=1142:assert hits>=len(places)*.5
if old:
    assert errors[1]<errors[0] and total[1]<total[0]
print("total misses",total)
for w,h in [(4096,3072),(4000,3000),(4080,3060)]:
    setup(w,h,1022)
    a=measure(new)
    assert sum(truth())==a[26]==a[27]==0 and a[25]==1 and a[5001]==4096
    for k in range(4):
        patch((k%2)*(w-1),(k//2)*(h-1),25000,channels=(k,))
        d=truth()
        a=measure(new)
        assert d[k^3]==25000 and a[27]==0 and a[5002]>0
        assert abs(a[28+(k^3)]-25000*4/(w*h))<.001
    patch(w//2,h//2,180000,16/9)
    patch(w//4,h//2,900000,.6)
    d=truth()
    a=measure(new)
    assert abs(a[26]-sum(d[:4])/(w*h))<.003 and abs(a[27]-d[4]*4/(w*h))<.003
    setup(w,h,1023)
    a=measure(new)
    assert a[26]==a[27]==1 and a[5002]==0 and truth()[4]*4==w*h
print("PASS")
