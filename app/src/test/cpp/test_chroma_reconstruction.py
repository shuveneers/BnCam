"""Run with numpy + vulkan. Args: generated/shaders [5B generated/shaders [output.bin [ChromaReconstructionTest executable]]].
For full coverage, generate output.bin with the C++ test and install Pillow.
Use the same production specialization, input and dispatch order for both.
RGB fields isolate the physical filter; the CFA cases also run demosaic.
"""
from pathlib import Path
import numpy as np
from struct import pack
import sys,time,subprocess,tempfile
from test_raw_statistics import Kernel
W,H=259,197
X,Y=np.meshgrid(np.arange(W),np.arange(H))
groups=((W+15)//16)*((H+15)//16)
tiles=(W//64)*(H//64)
n=W*H
shader='spectra_demosaic_resident'
def pipeline(name):
    return Kernel(name,[n*4,n*12,n*12,4*(56*groups+64*tiles),2*n,304,512,256],True)
new=pipeline(shader)
old=pipeline(str(Path(sys.argv[2]).resolve()/shader)) if len(sys.argv)>2 else None
def rms(a):return float(np.sqrt(np.mean(a*a)))
def rgb(y,c):
    g=y-.2126*c[...,0]-.0722*c[...,1]
    return np.stack((g+c[...,0],g,g+c[...,1]),-1)
def chroma(a):return a[...,(0,2)]-a[...,1:2]
def luma(a):return a@np.array([.2126,.7152,.0722])
def block(a,k=8):
    h,w=a.shape[:2]
    return a[:h//k*k,:w//k*k].reshape(h//k,k,w//k,k,2).mean((1,3))
def render(kernel,src,cov,route=None,wb=(1,1,1),matrix=np.eye(3),depth=3,live=False,model=True,tile=None,pattern=0,luma_on=False,chroma_on=True):
    # One spatially constant tile. Fixed scene variance in linear RGB.
    for j in (2,3,4,5,6,7):kernel[j][:]=bytes(len(kernel[j]))
    kernel[0 if route is not None else 1][:]=src.astype('f').tobytes()
    m=np.zeros((19,4),'f')
    m[0]=[.0001,*cov]
    m[1]=[0,0,.9,.9]
    m[2:11]=.0001
    for level in range(3):
        m[12+level]=m[0]/(4<<level)**2
        m[15+level]=m[12+level]*(1-18/64+100/1024)
    m[18]=[.45,.45,.45,0]
    if tile is not None:m=tile
    kernel[5][:]=m.tobytes()
    def execute(mode,side=1):
        params=pack('4I16f4I8f',W,H,pattern,mode,*wb,.0001,*matrix.ravel(),1,1,1,
            (31 if luma_on else 27) if model else 0,depth,depth,0,*m[0],0,.9 if luma_on else 0,0 if live else 1,int(model and chroma_on))
        kernel.run(params,(W//side+15)//16,(H//side+15)//16)
    if route is not None:
        for mode in route:
            kernel.run(pack('4I16f4I8f',W,H,pattern,mode,*([0.]*16),0,0,0,0,*([0.]*8)),(W+15)//16,(H+15)//16)
    original=np.frombuffer(kernel[1][:],dtype='f').reshape(H,W,3).astype(float)
    start=time.perf_counter()
    if model:
        for mode,side in zip(range(14,21),(4,8,16,32,16,8,4)):execute(mode,side)
    execute(3)
    elapsed=1000*(time.perf_counter()-start)
    out=np.frombuffer(kernel[2][:],dtype='f').reshape(H,W,3).astype(float)
    assert np.isfinite(out).all()
    assert np.array_equal(original,np.frombuffer(kernel[1][:],dtype='f').reshape(H,W,3))
    if kernel is new and model and chroma_on and m[1,3]>0:
        telemetry=np.frombuffer(kernel[3][:],dtype='f',offset=56*groups*4).reshape(tiles,4,16)
        assert np.isfinite(telemetry).all() and (telemetry[:,:depth+1,13]==1).all()
        assert (telemetry[:,:,7:9]>=0).all() and (telemetry[:,:,7:9]<=1.00001).all()
    if not live and not luma_on:
        transform=matrix@np.diag(wb)
        err=np.abs(luma((out-original)@transform.T)).max()
        assert err<2e-6,err
    return out,elapsed
def display_test():
    from io import BytesIO
    from PIL import Image
    # Mode 3 with neutral controls, linear look LUT, no local tone or detail
    # tuning. Mode 18 produces the 8-bit BGR bytes with production addressing.
    words=(3*W+3)//4
    k=Kernel("spectra_tone_resident",[12*n,12*n,256,12800*4,1024,256,256,words*H*4,*([256]*5)])
    lut=np.zeros(12800,"f")
    lut[:8192:2]=np.linspace(0,1,4096)
    x=np.linspace(0,1,4097)
    lut[8192:12289]=np.rint(255*np.where(x<.0031308,12.92*x,1.055*x**(1/2.4)-.055))
    k[3][:]=lut.tobytes()
    def measure(linear):
        k[1][:]=linear.astype("f").tobytes()
        k[4][:]=bytes(len(k[4]))
        for mode,size in ((3,W),(18,words)):
            k.run(pack('8I8f10I4f',W,H,mode,0,0,0,1,0,1,0,0,0,.02,0,0,0,
                       0,0,W,H,words,0,0,0,0,0,0,0,0,0),(size+15)//16,(H+15)//16)
        scene=np.frombuffer(k[1][:],"f").reshape(H,W,3)
        rgb=np.frombuffer(k[7][:],"B").reshape(H,-1)[:,:3*W].reshape(H,W,3)[:,:,::-1]
        assert np.isfinite(scene).all() and 90<rgb.mean()<125
        # Desktop codec proxy only. Actual device encoding is done by OpenCV.
        buf=BytesIO()
        Image.fromarray(rgb).save(buf,"JPEG",quality=95,subsampling=0)
        decoded=np.asarray(Image.open(buf),float)
        def deviations(image):
            y=image@np.array([.299,.587,.114])
            uv=np.stack(((image[...,2]-y)/1.772,(image[...,0]-y)/1.402),-1)
            crop=uv[32:160,64:192].reshape(2,64,2,64,2)
            return np.sqrt(np.mean((crop-crop.mean((1,3),keepdims=True))**2,(0,1,2,3)))
        return np.r_[rms(chroma(scene[16:-16,16:-16])),deviations(rgb),deviations(decoded)]
    return measure

def protected_render(kernel,src,route,wb,cm):
    # Execute the normal CFA guard with S/O, including the compact mode 4
    # measurement. A constant field needs only one covariance tile.
    kernel[0][:]=src.astype("f").tobytes()
    for j in (1,2,4):kernel[j][:]=bytes(len(kernel[j]))
    nx,ny=32,24
    for mode in (*route,4):
        params=pack('4I16f4I8f',W,H,0,mode,0,0,0,1,.5,0,.5,*([.001]*3),*([.004**2]*3),
                    .01,.02,.5,8,nx,ny,1,*([0.]*8))
        kernel.run(params,(W+15)//16,(H+15)//16)
    with tempfile.TemporaryDirectory() as folder:
        weights=Path(folder)/"weights.bin"
        maps=Path(folder)/"map.bin"
        weights.write_bytes(kernel[4][:nx*ny*32])
        subprocess.run([sys.argv[4],str(maps),str(weights)],check=True)
        pair=np.fromfile(maps,"f").reshape(2,19,4)
        tile=pair[int(kernel is new)]
    original=np.frombuffer(kernel[1][:],dtype="f").reshape(H,W,3)
    return render(kernel,original,tile[0,1:],None,wb,cm,live=True,tile=tile,luma_on=True)[0]

def main():
    rng=np.random.default_rng(515)
    def gaussian():return rng.standard_normal((H,W,2))
    def blobs(side):
        z=rng.standard_normal((H//side+2,W//side+2,2))
        u=X//side;v=Y//side
        f=(X%side/side)[...,None];g=(Y%side/side)[...,None]
        return 1.5*((1-g)*((1-f)*z[v,u]+f*z[v,u+1])+g*((1-f)*z[v+1,u]+f*z[v+1,u+1]))
    def bands(a):
        result=[]
        for k in (1,4,8,16):
            p=block(a,k)
            q=block(a,4 if k==1 else 2*k)
            ratio=4 if k==1 else 2
            q=q.repeat(ratio,0).repeat(ratio,1)
            result.append(rms(p[:q.shape[0],:q.shape[1]]-q))
        return np.array(result)
    samples=[]
    print("case: chroma RMS input old new, change %, 8px RMS old new, RG/BG, max bias")
    for case in ("neutral","warm","shadow","blue","cluster","cloud","gradient","extreme","low",
                 "equalRG","equalBY","fabric","text","saturated","falseColour","repeat","clean"):
        y=.20+0.*X
        c=np.zeros((H,W,2))
        sigma=.025
        scale=1.5
        if case=="warm":c[:]=(.065,-.052)
        if case=="shadow":y[:]=.025
        if case=="blue":scale=2.7
        if case=="extreme":sigma=.095
        if case=="low":sigma=.00015
        if case=="gradient":c=np.stack((.15*X/W-.07,.09*Y/H-.04),-1)
        if case in ("equalRG","equalBY","saturated"):
            c[...,int(case=="equalBY")]=np.where(X<127,-.065,.065)
            if case=="saturated":c*=2.6
            sigma=.002
        if case=="text":
            mask=((X%15<3)|(Y%17<2))&(Y>16)
            c[mask]=(.09,-.07)
            sigma=.004
        if case in ("repeat","fabric"):
            c[...,0]=.026*np.cos(2*np.pi*X/(4 if case=="repeat" else 7))
            c[...,1]=.021*np.sin(2*np.pi*Y/5)
            sigma=.003
        if case=="clean":sigma=1e-7;c[...,0]=.03*np.sin(X*.16)
        if case=="falseColour":y+=.06*((X//4)%2)
        z=gaussian()
        if case in ("cluster","gradient"):z=.55*z+.65*blobs(4)
        if case=="cloud":z=.55*z+.38*blobs(10)
        if case=="falseColour":z[...,1]+=.65*(-1.)**(X//2)
        z[...,1]=scale*(.45*z[...,0]+np.sqrt(1-.45**2)*z[...,1])
        cov=np.array([1,scale**2,.45*scale])*sigma**2
        src=rgb(y,c+sigma*z)
        if case=="clean":src=rgb(y,c)
        before=chroma(src)-c
        def run(k):
            a,ms=render(k,src,cov,depth=0 if sigma<.001 else 3)
            return chroma(a)-c,ms
        prev,tm=run(old) if old else (before,0.)
        after,ms=run(new)
        samples.append((tm,ms))
        change=100*(1-rms(after)/max(1e-12,rms(prev)))
        print(case,*[round(rms(x),7) for x in (before,prev,after)],round(change,1),
              round(rms(block(prev)),7),round(rms(block(after)),7),
              np.round(np.sqrt((after**2).mean((0,1))),6),round(abs(after.mean((0,1))).max(),7))
        if case in ("neutral","shadow","blue","warm"):assert rms(after)<.45*rms(before)
        if case in ("neutral","shadow","blue","warm","cluster","cloud","gradient"):
            print("  bands 1:4 / 4:8 / 8:16 / 16:32",bands(prev).round(7),bands(after).round(7))
            print("  RG/BG previous",np.round(np.sqrt((prev**2).mean((0,1))),6))
            if old and case in ("neutral","shadow","blue","warm"):assert change>=40
            if old and case=="cluster":
                # Aggregate both mid-frequency bands, without the 1:4 speckles.
                mid_change=1-rms(bands(after)[1:3])/rms(bands(prev)[1:3])
                print("  4:8 and 8:16 combined reduction",mid_change)
                assert change>=30 and mid_change>=.30
            if old and case=="cloud":assert rms(block(after))<rms(block(prev))
        if case in ("neutral","shadow","blue","warm"):assert abs(after.mean((0,1))).max()<.0006
        if case=="clean":assert abs(after).max()<2.e-6
        if case in ("equalRG","equalBY","saturated","text","fabric","repeat"):
            strength=np.sum(c*(c+after))/np.sum(c*c)
            print("  projection",round(strength,5))
            assert strength>.95
        if case in ("equalRG","equalBY","saturated"):
            edge=(c+after)[:,:,int(case=="equalBY")].mean(axis=0)
            unit=abs(c[0,0]).max()
            contrast=(edge[127]-edge[126])/(2*unit)
            spread=np.count_nonzero(abs(edge)<.8*unit)
            leakage=np.max(abs(edge[125:129]-np.array([-1,-1,1,1])*unit))/(2*unit)
            print("  adjacent contrast, spread px, leakage",round(contrast,4),spread,round(leakage,4))
            assert contrast>=.95 and spread==0 and leakage<.02
        if case=="warm":
            avg=(c+after).mean((0,1))
            print("  mean hue difference",np.degrees(np.arctan2(*avg)-np.arctan2(*c[0,0])),
                  "saturation ratio",np.linalg.norm(avg)/np.linalg.norm(c[0,0]))
        if case=="gradient":
            slope=np.diff((c+after)[...,0].mean(axis=0))
            print("  gradient mean/slope rms",slope.mean(),rms(slope-.15/W))
    print("desktop fence-inclusive median ms",np.median(samples,axis=0))
    direct=render(new,src,[0,0,0],model=False)[0]
    assert np.array_equal(direct,src.astype("f"))
    # A mobile Auto Hybrid route can have moderate prior confidence despite
    # plentiful local evidence. Use separate synthetic random state to keep
    # the established 5B Bayer comparison inputs unchanged.
    z=np.random.default_rng(746).standard_normal((H,W,3))
    mat=np.array([[1.45,-.26,-.19],[-.14,1.22,-.08],[-.04,-.57,1.61]])
    wb=(1.25,1.,2.35)
    transform=mat@np.diag(wb)
    cov=np.array([.0022,.0033,.00079])
    model=np.zeros((19,4),"f")
    model[0]=[.00035,*cov]
    model[1,2:]=.522
    model[2:11]=.00035
    for level in range(3):
        model[12+level]=model[0]/(4<<level)**2
        model[15+level]=model[12+level]*(1-18/64+100/1024)
    model[18,:3]=.5
    noise=z[:,:,:2]@np.linalg.cholesky([[cov[0],cov[2]],[cov[2],cov[1]]]).T
    src=rgb(.20+z[...,2]*.013,noise)@np.linalg.inv(transform).T
    def projected(k,on):
        return render(k,src,cov,wb=wb,matrix=mat,tile=model,luma_on=on)[0]@transform.T
    off=projected(new,False)
    on=projected(new,True)
    leak=abs(chroma(on-off)).max()
    print("moderate prior flat RMS, max luma-to-chroma leakage",rms(chroma(on)),leak)
    assert rms(chroma(on))<.015 and leak<2e-6 and rms(luma(on-off))>1.e-5
    if old:
        prev=projected(old,True)
        print("previous luma-to-chroma RMS, current",rms(chroma(prev-projected(old,False))),rms(chroma(on-off)))
        assert rms(luma(on-.20))<=rms(luma(prev-.20))
    # Compare against this version's exact directional luma correction in
    # camera space. An older version can intentionally estimate different Y.
    def check_y(src,args,wb,cm,tile,combined):
        linear=cm@np.diag(wb)
        control=render(new,src,args,wb=wb,matrix=cm,tile=tile,luma_on=True,chroma_on=False)[0]
        assert rms(luma(combined-control@linear.T))<2e-6
    check_y(src,cov,wb,mat,model,on)
    for name in ("surface","ramp","thin","weave","step"):
        truth=.15+0.*X
        if name=="ramp":truth+=X*.15/W
        if name=="step":truth+=.20*(X>=127)
        if name=="thin":truth+=.05*(X%13==3)
        if name=="weave":truth+=.035*np.cos(X*2*np.pi/5)*np.cos(Y*2*np.pi/6)
        var=.000064
        src=rgb(truth+np.sqrt(var)*z[...,2],noise*0.)
        local=model.copy()
        local[0,0]=var
        local[2:11]=var
        for level in range(3):
            local[12+level,0]=var/(4<<level)**2
            local[15+level,0]=local[12+level,0]*(1-18/64+100/1024)
        def run_y(k):
            return luma(render(k,src,cov,tile=local,luma_on=True)[0])
        yout=run_y(new)
        prev=run_y(old) if old else luma(src)
        pattern=truth-truth.mean()
        contrast=1 if name=="surface" else (pattern*yout).sum()/(pattern**2).sum()
        print("Y",name,"old/new RMS, contrast",rms(prev-truth),rms(yout-truth),contrast)
        assert abs(contrast-1)<.05 and abs(np.mean(yout-truth))<.0002
        if name in ("surface","ramp"):assert rms(yout-truth)<.8*np.sqrt(var)
        if name=="step":assert (yout[:,127]-yout[:,126]).mean()>.19
    reference=None
    if len(sys.argv)>3:
        data=np.fromfile(sys.argv[3],"f")
        reference=data[:8*76].reshape(4,2,19,4)
        tile=data[8*76:9*76].reshape(19,4)
        source,target=data[9*76:].reshape(2,H,W,3)
        delta=render(new,source,tile[0,1:],tile=tile)[0]-target
        print("CPU vs GPU RGB RMS / max",rms(delta),abs(delta).max())
        assert rms(delta)<3e-5 and abs(delta).max()<.0005
        invalid=tile.copy()
        invalid[1,3]=0
        assert np.array_equal(render(new,source,tile[0,1:],tile=invalid)[0],source)
        invalid=tile.copy()
        invalid[0,3]=2*np.sqrt(invalid[0,1]*invalid[0,2])
        assert np.array_equal(render(new,source,tile[0,1:],tile=invalid)[0],source)
    print("CFA variance via", "C++ production map" if reference is not None else "point approximation")
    display=display_test() if len(sys.argv)>4 else None
    for levels in (1023,4095):
        for index,route in enumerate([(0,),(1,),(5,6),(7,8)]):
            # Heteroscedastic Poisson + read noise in a warm Bayer mosaic.
            wb=(1.34,1,2.1)
            cm=np.array([[1.3,-.25,-.05],[-.07,1.14,-.07],[.01,-.3,1.29]])
            plane=np.where((X%2+Y%2)==0,0,np.where((X%2+Y%2)==2,2,1))
            mean=.15/np.array(wb)[plane]
            noisy=rng.poisson(mean/.001)*.001+rng.normal(0,.004,mean.shape)
            src=np.round(noisy*levels)/levels
            j=np.array([[1,-1,0],[0,-1,1]])@cm@np.diag(wb)
            cov=j@np.diag(.15/np.array(wb)*.001+.004**2)@j.T
            args=(src,(cov[0,0],cov[1,1],cov[0,1]),route,wb,cm)
            oldTile,newTile=reference[index] if reference is not None else (None,None)
            out=render(new,*args,live=True,tile=newTile)[0]
            prev=render(old,*args,live=True,tile=oldTile)[0] if old else out
            mid=np.s_[16:-16,16:-16]
            print("CFA",levels,route,"whole",round(rms(chroma(prev)),6),round(rms(chroma(out)),6),
                  "interior",round(rms(chroma(prev[mid])),6),round(rms(chroma(out[mid])),6))
            if old:assert rms(chroma(out[mid]))<rms(chroma(prev[mid]))
            if reference is not None:
                combined=render(new,*args,live=True,tile=newTile,luma_on=True)[0]
                prior=render(old,*args,live=True,tile=oldTile,luma_on=True)[0]
                print("  luma on, chroma then Y RMS",round(rms(chroma(prior)),6),round(rms(chroma(combined)),6),
                      round(rms(luma(prior)-.15),6),round(rms(luma(combined)-.15),6))
                assert rms(chroma(combined))<rms(chroma(prior))
                # Isolate the filter from demosaic border corrections.
                original=np.frombuffer(new[1][:],dtype='f').reshape(H,W,3)
                check_y(original,args[1],wb,cm,newTile,combined)
            if len(sys.argv)>4 and index>0:
                guarded=protected_render(new,src,route,wb,cm)
                control=protected_render(old,src,route,wb,cm)
                print("  protected CFA + luma, interior",rms(chroma(control[mid])),rms(chroma(guarded[mid])))
                assert rms(chroma(guarded[mid]))<rms(chroma(control[mid]))
                was,now=display(control),display(guarded)
                print("  post-tone RMS, sRGB Cb/Cr, JPEG proxy Cb/Cr",np.round(was,6),np.round(now,6))
                assert (now<was).all()
            assert rms(chroma(out))<.035
            if old:assert rms(chroma(out))<=rms(chroma(prev))
    for pattern in range(4):
        # Non-neutral camera RGB. A clamped colour tap corrupts neutral WB here.
        site=((X+pattern%2)%2+(Y+pattern//2)%2)
        mosaic=.15/np.array(wb)[site]
        for route in ((0,),(1,)):
            def edge_error(k):
                rec=render(k,mosaic,(0,0,0),route,wb,cm,live=True,model=False,pattern=pattern)[0]
                return abs(rec-.15).max()
            err=edge_error(new)
            print("noiseless CFA max error",pattern,route,edge_error(old) if old else "-",err)
            assert err<2e-6
    # Lower variance as supplied after fusion or a neural posterior. These
    # inputs test the boundary, not the fusion or neural implementations.
    z=gaussian()
    for factor in (1.,.25,.0625,.0001):
        var=.0004*factor
        src=rgb(.2,z*np.sqrt(var))
        depth=sum(var>=s*s*1.25e-7 for s in (4,8,16))
        out=render(new,src,(var,var,0),depth=depth)[0]
        print("variance multiplier / depth / RMS",factor,depth,rms(chroma(out)))
        assert rms(chroma(out))<=rms(chroma(src))*1.001
    # A weak, equal-luminance repeating pattern at three times the local noise.
    c=np.stack((.009*np.cos(2*np.pi*X/6),.009*np.sin(2*np.pi*Y/7)),-1)
    src=rgb(.2,c+.003*z)
    out=chroma(render(new,src,(9e-6,9e-6,0),depth=2)[0])
    contrast=(out*c).sum()/(c*c).sum()
    print("weak fabric projection",contrast)
    assert contrast>.95
    print("PASS")
if __name__=="__main__":main()
