// Dyadic Laplacian reconstruction. The 1- and 2-pixel stencils live in the
// fine filters. Nodes here are 4, 8, 16 and 32 pixel means. The last is DC.
// All three decisions use the same immutable observations, never a filtered
// neighbour. This file is also the standalone CPU numerical reference.
#ifdef __cplusplus
#include <functional>
namespace bncam::physical {
using std::abs;
using std::max;
using std::min;
using std::sqrt;
using std::clamp;
struct Pyramid {
    using vec3=std::array<float,3>;
    using vec4=Record;
    int width,height;
    View view;
    bool lumaOn,chromaOn;
    std::function<vec3(int,int)> source;
    struct Node { vec3 signal{},shift{},gain{}; float texture=0; };
    std::vector<Node> nodes;
    vec3 node(int k){return nodes[k].signal;}
    vec3 shift(int k){return nodes[k].shift;}
    void saveMean(int k,vec3 p){nodes[k].signal=p;}
    void saveShift(int k,vec3 v,vec3 g,int,int,int,float protect){
        nodes[k].shift=v;nodes[k].gain=g;nodes[k].texture=protect;
    }
    float guardAt(int k){return nodes[k].texture;}
    vec4 field(int x,int y,int slot){
        return view.at(x,y,[&](auto& t){
            if(slot==1)return t.info;
            if(slot==18)return t.spatial;
            return slot<15?t.low[slot-12]:t.band[slot-15];
        });
    }
    vec3 zero3(){return {};}
#else
// Binding 4 is reused before the compact residual observer. Four words per
// node, no full-resolution scratch. FP32 for reductions and covariance.
#define width int(pc.frameWidth)
#define height int(pc.frameHeight)
#define lumaOn (pc.cfaEvidence1.y>0.0)
#define chromaOn (pc.cfaEvidence1.w>0.0)
vec3 zero3(){return vec3(0);}
float packPair(vec2 p){return uintBitsToFloat(packHalf2x16(clamp(p,vec2(-65504),vec2(65504))));}
vec2 unpackPair(int i){return unpackHalf2x16(floatBitsToUint(residualCandidates[i]));}
vec3 node(int k){return vec3(residualCandidates[4*k],unpackPair(4*k+1));}
vec3 shift(int k){return vec3(unpackPair(4*k+2).x,unpackPair(4*k+3));}
float guardAt(int k){return unpackPair(4*k+2).y;}
void saveMean(int k,vec3 p){
    residualCandidates[4*k]=p.x;
    residualCandidates[4*k+1]=packPair(p.yz);
}
void saveShift(int k,vec3 v,vec3 g,int level,int x,int y,float protect){
    residualCandidates[4*k+2]=packPair(vec2(v.x,protect));
    residualCandidates[4*k+3]=packPair(v.yz);
    // One retained-power sample per complete 16x16 group, per scale.
    int n=4>>level;
    if(x%n==n/2 && y%n==n/2){
        int base=56*((y/n)*((width+15)/16)+x/n)+47+level*3;
        for(int c=0;c<3;c++)colorStats[base+c]=g[c];
    }
}
vec4 field(int x,int y,int slot){return noiseRecord(ivec2(x,y),uint(slot));}
vec3 source(int x,int y){
    vec3 rgb=physicalChromaRead(ivec2(x,y));
    return vec3(opponentAtRgb(rgb).x,opponentAtRgb(physicalChromaTransform()*rgb).yz);
}
#endif
int offsetOf(int level){
    int base=0;
    for(int i=0;i<level;i++)base+=(width>>(2+i))*(height>>(2+i));
    return base;
}
float sqBand(float v){return v*v;}
float rampBand(float x){
    x=clamp(x,0.f,1.f);
    return x*x*(3.f-2.f*x);
}
// Robust range weights. No cross-edge renormalization: lost support means
// lower authority. Opponent distance protects isoluminant boundaries.
float transfer(vec3 a,vec3 b,vec4 noise,int c){
    float y=sqBand(a[0]-b[0])/max(1e-12f,noise[0]);
    if(c==0)return 1.f/(1.f+sqBand(y/16.f));
    float dr=a[1]-b[1],db=a[2]-b[2];
    float rr=max(1e-12f,noise[1]),bb=max(1e-12f,noise[2]);
    float cross=clamp(noise[3],-.999f*sqrt(rr*bb),.999f*sqrt(rr*bb));
    float mahal=dr*dr/rr+sqBand(db-dr*cross/rr)/max(1e-12f,bb-cross*cross/rr);
    return 1.f/(1.f+sqBand(mahal/24.f)+sqBand(y/32.f));
}
void reduceBand(int level,int x,int y){
    int w=width>>(2+level),h=height>>(2+level);
    if(x>=w||y>=h)return;
    vec3 sum=zero3();
    int side=level==0?4:2;
    int base=offsetOf(level-1),stride=width>>(1+level);
    for(int j=0;j<side;j++)for(int i=0;i<side;i++){
        vec3 p=level==0?source(4*x+i,4*y+j):node(base+(2*y+j)*stride+2*x+i);
        for(int c=0;c<3;c++)sum[c]+=p[c]/float(side*side);
    }
    saveMean(offsetOf(level)+y*w+x,sum);
}
// Three parallel directional curvature tests. Second differences vanish on
// affine gradients. Coherent signs across parallel profiles protect weak lines.
float lineEvidence(float a,float b,float c,float v){
    float mean=(a+b+c)/3.f;
    float scatter=(sqBand(a-mean)+sqBand(b-mean)+sqBand(c-mean))*.5f;
    float coherentEnergy=max(0.f,mean*mean-scatter/3.f-.25f*v);
    return coherentEnergy/(coherentEnergy+scatter+.25f*v);
}
void reconstructBand(int level,int x,int y){
    int side=4<<level,w=width/side,h=height/side;
    if(x>=w||y>=h)return;
    int k=offsetOf(level)+y*w+x;
    vec3 delta=zero3(),gains=zero3();
    int tx=side*x+side/2,ty=side*y+side/2;
    int pw=w/2,ph=h/2;
    if(x==0||y==0||x+1>=2*pw||y+1>=2*ph){
        saveShift(k,delta,gains,level,x,y,0.f);
        return;
    }
    vec4 v=field(tx,ty,12+level),noise=field(tx,ty,15+level);
    vec4 trust=field(tx,ty,1),evidence=field(tx,ty,18);
    vec3 p=node(k),a=node(k-1),b=node(k+1),u=node(k-w),d=node(k+w);
    vec3 ul=node(k-w-1),ur=node(k-w+1),dl=node(k+w-1),dr=node(k+w+1);
    // Energy over nine neighbouring cells is more reliable than an
    // individual ridge vote for low-contrast, repeating textures. Start
    // protection above the expected scatter, allowing for shared taps.
    float protection=0.f;
    if(level==0&&lumaOn&&v[0]>1e-14f){
        float avg=(p[0]+a[0]+b[0]+u[0]+d[0]+ul[0]+ur[0]+dl[0]+dr[0])/9.f;
        float scatter=sqBand(p[0]-avg)+sqBand(a[0]-avg)+sqBand(b[0]-avg)
            +sqBand(u[0]-avg)+sqBand(d[0]-avg)+sqBand(ul[0]-avg)
            +sqBand(ur[0]-avg)+sqBand(dl[0]-avg)+sqBand(dr[0]-avg);
        // A fitted plane spends three degrees of freedom. An affine
        // lighting gradient is not evidence against fine noise removal.
        float sx=ur[0]+b[0]+dr[0]-ul[0]-a[0]-dl[0];
        float sy=dl[0]+d[0]+dr[0]-ul[0]-u[0]-ur[0];
        float detrended=max(0.f,scatter-(sx*sx+sy*sy)/6.f);
        protection=rampBand((detrended/(6.f*v[0])-1.5f)/2.f);
    }
    vec3 prediction=zero3(),parent=zero3(),support=zero3();
    int pk=offsetOf(level+1)+(y/2)*pw+x/2;
    vec3 coarse=node(pk);
    for(int j=0;j<2;j++)for(int i=0;i<2;i++){
        int q=pk+i*(2*(x%2)-1)+j*pw*(2*(y%2)-1);
        vec3 tapValue=node(q);
        vec3 correction=zero3();
        if(level<2)correction=shift(q);
        float wgt=(i==0?.75f:.25f)*(j==0?.75f:.25f);
        for(int c=0;c<3;c++){
            float allowed=wgt*transfer(p,tapValue,v,c);
            prediction[c]+=wgt*tapValue[c];
            support[c]+=allowed;
            parent[c]+=allowed*correction[c];
        }
    }
    for(int c=0;c<3;c++){
        if((c==0?!lumaOn:!chromaOn)||!(v[c]>1e-14f&&noise[c]>1e-14f))continue;
        float z=p[c],n=v[c],bandNoise=noise[c],detail=z-prediction[c];
        float hx=z-.5f*(a[c]+b[c]),hy=z-.5f*(u[c]+d[c]);
        float ht=u[c]-.5f*(ul[c]+ur[c]),hb=d[c]-.5f*(dl[c]+dr[c]);
        float vl=a[c]-.5f*(ul[c]+dl[c]),vr=b[c]-.5f*(ur[c]+dr[c]);
        float signalX=max(0.f,(ht*ht+hx*hx+hb*hb)/3.f-1.5f*n);
        float signalY=max(0.f,(vl*vl+hy*hy+vr*vr)/3.f-1.5f*n);
        float cx=lineEvidence(ht,hx,hb,n),cy=lineEvidence(vl,hy,vr,n);
        // Noise-subtracted diagonal of the local gradient tensor. The
        // low-energy tangent can still contribute at an isolated edge.
        float gx=max(0.f,.25f*sqBand(b[c]-a[c])-.5f*n)+signalX;
        float gy=max(0.f,.25f*sqBand(d[c]-u[c])-.5f*n)+signalY;
        float anisotropy=abs(gx-gy)/(gx+gy+n);
        float alongX=n/(n+gx),alongY=n/(n+gy);
        float tangent=((1.f-cx)*alongX*hx+(1.f-cy)*alongY*hy)/max(.001f,alongX+alongY);
        float edge=anisotropy*rampBand((gx+gy)/(6.f*n));
        float texture=max(max(cx,cy),min(signalX,signalY)/(n+min(signalX,signalY)));
        float neighbour=(a[c]+b[c]+u[c]+d[c])*.25f;
        float coarseResidual=coarse[c]-neighbour;
        float curvature=(ht*ht+hx*hx+hb*hb+vl*vl+hy*hy+vr*vr)/9.f;
#ifdef __cplusplus
        using bncam::residual::bandGain;
#endif
        float gain=bandGain(detail,coarseResidual,curvature,n,bandNoise,
                clamp(c==0?trust[2]:trust[3],0.f,1.f),clamp(evidence[c],0.f,1.f),
                evidence[3],texture,c==0?protection:0.f,support[c],level);
        float residual=(1.f-edge)*detail+edge*tangent;
        // Bound noise removal at ambiguous structures and keep the sign.
        float bound=2.f*sqrt(bandNoise);
        float applied=gain*clamp(residual,-bound,bound);
        delta[c]=parent[c]-applied;
        gains[c]=clamp(applied*detail/(detail*detail+1e-15f),0.f,1.f);
    }
    saveShift(k,delta,gains,level,x,y,protection);
}
// Pixel-centred synthesis using the 4x4 band. The two fine stencils are
// independent of this lift. No corrected pixel enters any range weight.
#ifdef __cplusplus
vec3 liftBand(int x,int y,vec3 p,vec4 noise,float& protect){
#else
vec3 liftBand(int x,int y,vec3 p,vec4 noise,out float protect){
#endif
    protect=0.f;
    vec3 sum=zero3();
    int w=width/4,h=height/4;
    float fx=(float(x)+.5f)*.25f-.5f,fy=(float(y)+.5f)*.25f-.5f;
    int ix=int(floor(fx)),iy=int(floor(fy));
    fx-=float(ix);fy-=float(iy);
    for(int j=0;j<2;j++)for(int i=0;i<2;i++){
        int k=clamp(iy+j,0,h-1)*w+clamp(ix+i,0,w-1);
        vec3 q=node(k),v=shift(k);
        float weight=(i==0?1.f-fx:fx)*(j==0?1.f-fy:fy);
        protect+=weight*guardAt(k);
        float wy=weight*transfer(p,q,noise,0),wc=weight*transfer(p,q,noise,1);
        sum[0]+=wy*v[0];sum[1]+=wc*v[1];sum[2]+=wc*v[2];
    }
    protect=clamp(protect,0.f,1.f);
    return sum;
}
#ifdef __cplusplus
    void build(){
        nodes.resize(offsetOf(4));
        for(int l=0;l<4;l++)for(int y=0;y<(height>>(l+2));y++)
            for(int x=0;x<(width>>(l+2));x++)reduceBand(l,x,y);
        for(int l=2;l>=0;l--)for(int y=0;y<(height>>(l+2));y++)
            for(int x=0;x<(width>>(l+2));x++)reconstructBand(l,x,y);
    }
};
}
#else
#undef width
#undef height
#undef lumaOn
#undef chromaOn
#endif
