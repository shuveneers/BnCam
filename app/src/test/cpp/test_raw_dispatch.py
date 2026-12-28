"""Run with the Android build generated/shaders directory and the Python vulkan package."""
from test_raw_statistics import Kernel, gpu, vkGetPhysicalDeviceProperties
from struct import pack, pack_into, unpack_from
from array import array

limits=vkGetPhysicalDeviceProperties(gpu).limits
print("group limits", list(limits.maxComputeWorkGroupCount),limits.maxComputeWorkGroupInvocations,
      "storage",limits.maxStorageBufferRange)
# Force multiple Y groups even when the desktop device accepts a wide dispatch.
canonical=Kernel("raw_capture_canonicalize",[65536,65536])
raw16=Kernel("raw16_canonicalize",[65536,65536])
raw10=Kernel("raw10_unpack",[65536,65536])
def run_unpack(w,h):
    n=w*h
    groups=(n+511)//512
    samples=[(i*7919+13)%1024 for i in range(n)]
    expected=array("H",samples).tobytes()+bytes(2*(n%2))
    raw=array("H",samples).tobytes()
    for k in (canonical,raw16,raw10):
        for fmt in ([0,1] if k is canonical else [int(k is raw16)]):
            if fmt:
                row=w*2+3
                source=b"".join(raw[y*w*2:(y+1)*w*2]+b"abc" for y in range(h))
            else:
                row=(w+3)//4*5+5
                source=bytearray(row*h)
                for i,v in enumerate(samples):
                    x=i%w
                    start=i//w*row+x//4*5
                    source[start+x%4]=v>>2
                    source[start+4]|=(v&3)<<(2*(x%4))
            k[0][0:len(source)]=bytes(source)
            k[1][:]=b"Z"*65536
            push=pack("19I",w,h,w,h,row,2*fmt,0,0,fmt,1023,1023,*([0]*8)) if k is canonical else pack("4I",w,h,row,w*2)
            k.run(push,3,(groups+2)//3)
            assert k[1][:len(expected)]==expected,(fmt,w,h,k)
            assert k[1][len(expected):]==b"Z"*(65536-len(expected))
for dims in [(131,99),(130,99),(131,100),(64,32),(17,17)]:
    run_unpack(*dims)
print("PASS RAW10, RAW_SENSOR and shared unpack: all words and padding")

# Persistent buffers, repeated changes of extent, full gate, overlap, partial gates.
nmax=1024*768
size=nmax*2+32
k=Kernel("raw_multiframe_fusion",[size,size,4*nmax,4*nmax,4,4,4,192,size,80000,136])
for w,h,accepted,dx in [(100,100,1,0),(100,100,100,0),(100,100,5000,0),
                          (100,100,0,0),(131,99,131*99,0),(132,99,132*99,2),
                          (1024,768,nmax,0),(17,17,28,0)]:
    n=w*h
    words=(n+1)//2
    params=bytearray(192)
    pack_into("12I",params,0,w,h,dx,0,0,0,0,0,0,32,(w+31)//32,(h+31)//32)
    pack_into("2f",params,52,4095,0.25)
    pack_into("4f",params,112,.001,.002,.003,.004)
    k[7][:]=params
    k[0][0:2*n]=pack("H",1000)*n
    k[1][0:2*n]=pack("H",1040)*accepted+pack("H",4095)*(n-accepted)
    k[10][:]=bytes(136)
    k.run(pack("I",0),(w+15)//16,(h+15)//16)
    k.run(pack("I",1),(w+15)//16,(h+15)//16)
    bins=unpack_from("34I",k[10])
    count=accepted-dx*h
    assert bins[3]==count and bins[4]==dx*h and sum(bins[3:12])==n,bins
    assert sum(bins[14:18])==sum(bins[18:])==count
    assert (bins[12]+(bins[13]<<32))==count*16384
    expected=array("H",(1008 if i%w>=dx and i-dx<accepted else 1000 for i in range(n))).tobytes()+bytes(2*(n%2))
    for gx,gy in [((w+31)//32,(h+15)//16),(7,(words+7*256-1)//(7*256))]:
        k[8][:]=b"Z"*size
        k[10][:]=pack("I",65535)+bytes(132)
        k.run(pack("I",2),gx,gy)
        assert k[8][:words*4]==expected and k[1][:words*4]==expected
        assert k[8][words*4:]==b"Z"*(size-words*4)
        assert unpack_from("4I",k[10])[3]==words
print("PASS exact fusion, compact counts, integrated weights, both final outputs and guards")

# Real 12.58 MP finalizer launch, with a different value in every adjacent lane.
# No ambiguity about which half-word was written, including first and last.
if limits.maxStorageBufferRange>=4096*3072*4:
    w,h=4096,3072
    n=w*h
    cells=w*h//1024
    large=Kernel("raw_multiframe_fusion",[2*n,2*n,4*n,4*n,4,4,4,192,2*n+32,cells*80,136])
    params=bytearray(192)
    pack_into("12I",params,0,w,h,0,0,0,0,0,0,0,32,w//32,h//32)
    pack_into("f",params,52,65535)
    large[7][:]=params
    reference=array("H",range(65536)).tobytes()*(n//65536)
    large[0][:]=reference
    large[8][:]=b"Z"*(2*n+32)
    large[10][:]=pack("I",65535)+bytes(132)
    large.run(pack("I",0),w//16,h//16)
    large.run(pack("I",2),128,192)
    assert large[8][:2*n]==reference and large[1][:]==reference
    assert large[8][2*n:]==b"Z"*32
    assert unpack_from("4I",large[10])==(0,65535,n//65536,n//2)
    print("PASS 4096 x 3072: 6291456 packed words, all 65536 native sample codes, exact min/max/saturation")

# Both observer passes plus the static grid. A second launch has padding
# groups in both layouts and must reproduce the complete evidence bytewise.
w,h=196,154
nx,ny=(w-5)//4,(h-5)//4
cols,rows=(w+47)//48,(h+47)//48
groups=(nx*ny+63)//64
sizes=[2*w*h,2*w*h,36*4,groups*40,groups*976,cols*rows*8,4096]
obs=Kernel("spectra_temporal_observer",[size+64 for size in sizes])
source=array("H",(600+(i*19+i//w*31)%120 for i in range(w*h))).tobytes()
params=pack("16I19fI",w,h,w,h,4,w-4,4,h-4,nx,ny,0,cols,rows,48,0,0,
            .5,1,4095,*([.001]*4+[.00001]*4+[64]*4+[0]*4),nx*ny)
def observe(split):
    for i,size in enumerate(sizes):
        obs[i][:]=bytes(size)+b"Z"*64
    obs[0][0:len(source)]=source
    obs[1][0:len(source)]=source
    obs[2][0:len(params)]=params
    for mode,n in [(0,groups),(1,groups),(2,cols*rows)]:
        gx=3 if split else n
        obs.run(pack("I",mode),gx,(n+gx-1)//gx)
    assert obs[0][:len(source)]==obs[1][:len(source)]==source
    for i,size in enumerate(sizes):
        assert obs[i][size:]==b"Z"*64
    assert any(obs[3][:sizes[3]]) and any(obs[5][:sizes[5]])
    return tuple(obs[i][:] for i in range(3,7))
assert observe(False)==observe(True)
print("PASS observer evidence 1D vs 2D with guard bytes and immutable anchor")
