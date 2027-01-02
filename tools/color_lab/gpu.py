"""Unmodified production SPIR-V, host SSBO transport per app/src/test/cpp."""
import numpy as np
from struct import pack
import sys
from host import TEST,BIN,shader_build,fp
def groups(w):return (w+15)//16
def put(buf,x,offset=0):
    data=np.asarray(x,'<f4').tobytes()
    assert len(data)+offset<=len(buf)
    buf[offset:offset+len(data)]=data

class Vulkan:
    def __init__(self,cpu):
        self.cpu=cpu
        self.compiler=shader_build()
        sys.path.insert(0,str(TEST))
        import test_raw_statistics as vk
        self.name=vk.vkGetPhysicalDeviceProperties(vk.gpu).deviceName
        # The existing Kernel reader accepts a shader directory in argv[1].
        argv=sys.argv
        sys.argv=['lab',str(BIN)]
        n=512**2
        try:
            self.t=vk.Kernel('spectra_tone_resident',[12*n,12*n,4*n,4*13000,1024,256,256,4*n,256,12*n,4*n,4*n,4*n])
            self.d=vk.Kernel('spectra_demosaic_resident',[4*n,12*n,12*n,4*n,2*n,304,512,512],True)
            sizes=[2*n,4*n,256000,4*4541,12*n,512,256]
            self.p=vk.Kernel('raw_preview',sizes)
            self.tap=vk.Kernel('preview_tap',sizes)
        finally:sys.argv=argv
        for k in (self.t,self.d,self.p,self.tap):
            for i in range(len(k.buffers)):k[i][:]=bytes(len(k[i]))
        lut=np.linspace(0,1,4096)
        put(self.t[3],np.column_stack((lut,lut*0)))
        put(self.p[3],lut)
        put(self.tap[3],lut)
        self.lut=np.zeros(4097,'f')
        cpu.lib.srgb(fp(self.lut))
        put(self.t[3],self.lut,8192*4)
    def publish(self,a):
        k=self.t
        h,w=a.shape[:2]
        put(k[1],a)
        words=(w*3+3)//4
        k.run(pack('8I8f10I4f',w,h,18,0,0,0,1,0,*([0]*10),w,h,words,*([0]*9)),groups(words),groups(h))
        data=np.frombuffer(k[7][:4*words*h],'u1').reshape(h,4*words)
        assert not data[:,3*w:].any()
        return data[:,:3*w].reshape(h,w,3)[:,:,::-1].copy()
    def tone(self,a,sigma=.01,res=0,gain=1,sat=0,contrast=0,fllf=0,**photo):
        k=self.t
        h,w=a.shape[:2]
        put(k[1],a)
        put(k[3],self.cpu.plan(**photo),12289*4)
        k[4][:]=bytes(len(k[4]))
        def dispatch(mode,src=(0,0,0),dst=(0,0,0)):
            si,sw,sh=src
            di,dw,dh=dst
            k.run(pack('8I8f10I4f',w,h,mode,si,di,sw,1,sh,gain,0,sat,contrast,sigma,res,0,0,
                       dw,dh,*([0]*12)),groups(dw or w),groups(dh or h))
        if fllf:
            terms=fllf if isinstance(fllf,list) else [fllf,0,1,.7,.62,.1,0]
            put(k[4],terms[:6],32)
            put(k[4],terms[6:],76)
            levels=[(0,(w+1)//2,(h+1)//2)]
            dispatch(10,dst=levels[0])
            while min(levels[-1][1:])>2 and len(levels)<6:
                i,u,v=levels[-1]
                levels.append((i+u*v,(u+1)//2,(v+1)//2))
                dispatch(11,levels[-2],levels[-1])
            dispatch(12,levels[-1],levels[-1])
            for i in range(len(levels)-1,0,-1):dispatch(13,levels[i],levels[i-1])
        dispatch(3,(0,0,int(bool(fllf))))
        return np.frombuffer(k[1][:12*w*h],'f').reshape(h,w,3).astype(float)
    def preview(self,raw,black=(0,)*4,white=1023,pattern=0,wb=(1,1,1),matrix=np.eye(3),
                shot=0,read=0,gain=1,contrast=0,sat=0,res=0,auto=False,packed=False,tap=False,**photo):
        k=self.tap if tap else self.p
        h,w=raw.shape
        data=raw.astype('<u2').tobytes()
        if packed:
            from targets import raw10
            data=raw10(raw).tobytes()
        k[0][:len(data)]=data
        put(k[3],self.cpu.plan(**photo),4096*4)
        k[2][:]=bytes(len(k[2]))
        put(k[2],[shot,read],(572+64*48*5)*4)
        put(k[2],[res],550*4)
        def run(mode,x,y):
            k.run(pack('8I11fI12f',w,h,len(data)//h,37 if packed else (2<<16)|32,w,h,1,pattern|(85<<16)|(mode<<8),
                  *black,white,100,10,8,*wb,0,*np.ravel(matrix),sat,contrast,gain),x,y)
        if auto:
            for a in [(0,groups((w+7)//8),groups((h+7)//8)),(1,1,1),(4,4,3),(5,4,3),(6,1,1)]:run(*a)
        run(2,groups(w),groups(h))
        stats=np.frombuffer(k[2][:],'I')
        if tap:self.signed=np.frombuffer(k[4][:12*w*h],'f').reshape(h,w,3).astype(float)
        self.hist=stats[:256].copy()
        self.stats=dict(clipped=int(stats[539]),samples=int(stats[540]),reserve=float(stats.view('f')[550]))
        assert k[0][:len(data)]==data
        return np.frombuffer(k[1][:4*w*h],'u1').reshape(h,w,4)[:,:,:3].astype(float)/255
    def sensor(self,src,wb=(1,1,1),matrix=np.eye(3),pattern=0,route=(1,),cov=None,luma=False,chroma=True,diagnostic=False,hsm=None,edge_repair=False,clip_source=None):
        k=self.d
        h,w=src.shape[:2]
        model=cov is not None
        m=np.zeros((19,4),'f')
        if model:
            # One uniform tile in the format of ChromaReconstructionTest. No spatial map fit.
            m[0]=cov
            m[1]=[0,0,.9,.9]
            m[2:11]=cov[0]
            for i in range(3):
                m[12+i]=m[0]/(4<<i)**2
                m[15+i]=m[12+i]*(1-18/64+100/1024)
            m[18]=[.45,.45,.45,0]
        put(k[5],m)
        k[6][:]=bytes(len(k[6]))
        k[7][:]=bytes(len(k[7]))
        if hsm is not None:put(k[7],hsm)
        def dispatch(mode,step=1):
            values=(*wb,.0001,*np.ravel(matrix),1,1,1) if mode==3 or mode>=14 else [0]*16
            push=pack('4I16f4I8f',w,h,pattern,mode,*values,((31 if luma else 27) | (32 if edge_repair else 0)) if model else 0,
                      3,3,int(mode==3 and clip_source=="neutral"),*m[0],
                      int(mode==3 and clip_source is not None),.9 if luma else 0,int(diagnostic),int(model and chroma))
            k.run(push,groups((w+step-1)//step),groups((h+step-1)//step))
        if src.ndim==2:
            put(k[0],src)
            for mode in route:dispatch(mode)
        else:put(k[1],src)
        def read(i):return np.frombuffer(k[i][:w*h*12],'f').reshape(h,w,3).astype(float)
        self.demosaic=read(1)
        if model:
            for mode,step in zip(range(14,21),(4,8,16,32,16,8,4)):dispatch(mode,step)
        if clip_source is not None:
            # Mirror writeSourceClipConfidenceCell for a known linear RAW.
            # The actual production AWB+CCM shader samples this map in mode 3.
            assert src.ndim==2 and h%2==w%2==0
            c=src.reshape(h//2,2,w//2,2).transpose(0,2,1,3).reshape(h//2,w//2,4)
            t=np.clip((c-.94)/.06,0,1)
            if clip_source=="neutral":
                confidence=1-t**3*(t*(t*6-15)+10)
                packed=np.rint(255*confidence).astype('u1').tobytes()
                k[0][:len(packed)]=packed
            else:
                assert clip_source=="spectra"
                confidence=1-t*t*(3-2*t)
                v=.55*confidence.min(2)+.45*confidence.mean(2)
                put(k[0],np.where(c.min(2)>=.99,0,v))
        dispatch(3)
        return read(2)
