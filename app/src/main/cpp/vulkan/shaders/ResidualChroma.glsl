// Shared post-CCM residual bands. Each level stores Y, R-G, B-G, variance.
// Corrections are separate from immutable analysis samples.
#ifdef __cplusplus
namespace bncam::chroma {
using std::min;
using std::max;
using std::sqrt;
using std::abs;
using vec4=cv::Vec4f;
using vec2=cv::Vec2f;
struct ResidualBands {
    cv::Mat& image;
    int width,height;
    float variance;
    std::function<float(int,int)> shape;
    std::vector<vec4> cells;
    std::vector<vec2> shifts;
    vec4 original(int x,int y) {
        auto p=image.at<cv::Vec3f>(y,x);
        float s=shape(x,y);
        return vec4(.2126f*p[0]+.7152f*p[1]+.0722f*p[2],p[0]-p[1],p[2]-p[1],variance*s*s);
    }
    vec4 cell(int k){return cells[k];}
    vec2 shiftAt(int k){return shifts[k];}
    void saveCell(int k,vec4 p){cells[k]=p;}
    void saveShift(int k,vec2 p){shifts[k]=p;}
    void applyShift(int x,int y,vec2 d){
        float g=-.2126f*d[0]-.0722f*d[1];
        image.at<cv::Vec3f>(y,x)+=cv::Vec3f(g+d[0],g,g+d[1]);
    }
#else
vec4 original(int x,int y) {
    int k=3*(y*int(pc.frameWidth)+x);
    float s=physicalChromaShape(ivec2(x,y));
    return vec4(opponentAtRgb(vec3(colorRgb[k],colorRgb[k+1],colorRgb[k+2])),
                .5*(pc.cfaEvidence0.y+pc.cfaEvidence0.z)*s*s);
}
// Binding 1 becomes scratch after mode 3 has consumed the immutable demosaic.
vec4 cell(int k) {
    return vec4(outputRgb[4*k],unpackHalf2x16(floatBitsToUint(outputRgb[4*k+1])),outputRgb[4*k+2]);
}
vec2 shiftAt(int k){return unpackHalf2x16(floatBitsToUint(outputRgb[4*k+3]));}
void saveCell(int k,vec4 p) {
    outputRgb[4*k]=p.x;
    outputRgb[4*k+1]=uintBitsToFloat(packHalf2x16(clamp(p.yz,vec2(-65504),vec2(65504))));
    outputRgb[4*k+2]=p.w;
}
void saveShift(int k,vec2 d){outputRgb[4*k+3]=uintBitsToFloat(packHalf2x16(d));}
void applyShift(int x,int y,vec2 d){
    int k=3*(y*int(pc.frameWidth)+x);
    float g=-.2126*d.x-.0722*d.y;
    if(detailSample()){
        uint base=detailBase();
        vec2 c=vec2(colorRgb[k]-colorRgb[k+1],colorRgb[k+2]-colorRgb[k+1]);
        colorStats[base+40u]=abs(d.x);
        colorStats[base+41u]=abs(d.y);
        colorStats[base+42u]=length(d)>1e-7?1.0:0.0;
        colorStats[base+43u]=(length(c+d)+1e-5)/(length(c)+1e-5);
    }
    colorRgb[k]+=g+d.x; colorRgb[k+1]+=g; colorRgb[k+2]+=g+d.y;
}
#endif
float bandGate(vec4 a,vec4 b) {
    float v=max(1e-12f,a[3]+b[3]);
    float l=a[0]-b[0], r=a[1]-b[1], u=a[2]-b[2];
    float q=l*l/(.000025f+.35f*v)+(r*r+u*u)/(8.0f*v);
    return 1.0f/(1.0f+q*q);
}
vec2 liftBand(int x,int y,vec4 p,int w,int h,int base) {
    vec2 sum=vec2(0.0f,0.0f);
    for(int j=0;j<2;j++) for(int i=0;i<2;i++) {
        int xx=min(w-1,max(0,x/2+i*(2*(x%2)-1)));
        int yy=min(h-1,max(0,y/2+j*(2*(y%2)-1)));
        int k=base+yy*w+xx;
        float weight=(i==0?.75f:.25f)*(j==0?.75f:.25f);
        sum+=shiftAt(k)*(weight*bandGate(p,cell(k)));
    }
    return sum;
}
void residualPass(int mode,int x,int y,int W,int H,int levels) {
    int hw=(W+1)/2,hh=(H+1)/2;
    bool coarse=mode==15||mode==16;
    int w=coarse?(hw+1)/2:hw,h=coarse?(hh+1)/2:hh;
    if(mode==18) {
        if(x<W&&y<H)applyShift(x,y,liftBand(x,y,original(x,y),hw,hh,0));
        return;
    }
    if(x>=w||y>=h)return;
    int base=coarse?hw*hh:0,k=base+y*w+x;
    if(mode<=15) {
        vec4 sum=vec4(0.0f,0.0f,0.0f,0.0f);
        float n=0.0f,sd=0.0f;
        for(int j=0;j<2;j++)for(int i=0;i<2;i++){
            int xx=2*x+i,yy=2*y+j;
            if(xx>=(coarse?hw:W)||yy>=(coarse?hh:H))continue;
            vec4 p=coarse?cell(yy*hw+xx):original(xx,yy);
            sum+=p; sd+=sqrt(max(0.0f,p[3])); n+=1.0f;
        }
        // Blend independent box variance with the fully correlated upper bound.
        // Overlap from demosaicing and the 5x5 filter is strongest on level one.
        float rho=coarse?.20f:.45f;
        sum[3]=((1.0f-rho)*sum[3]+rho*sd*sd)/n;
        saveCell(k,sum/n);
        return;
    }
    vec4 p=cell(k);
    vec2 d=vec2(0.0f,0.0f);
    if(!coarse&&levels==2)d=liftBand(x,y,p,(hw+1)/2,(hh+1)/2,hw*hh);
    // Opposed support cancels linear gradients. Reject both sides at a colour edge.
    vec2 band=vec2(0.0f,0.0f);
    if(x>0&&x+1<w&&y>0&&y+1<h)for(int axis=0;axis<2;axis++){
        int stepSize=axis==0?1:w;
        vec4 a=cell(k-stepSize),b=cell(k+stepSize);
        vec4 diff=(a+b)*.5f-p;
        float v=p[3]+.25f*(a[3]+b[3]);
        if(v>0.f){
            float energy=.5f*(diff[1]*diff[1]+diff[2]*diff[2]);
#ifdef __cplusplus
            using bncam::residual::bandGain;
#endif
            float removal=bandGain(sqrt(energy),0.f,energy,v,v,1.f,1.f,
                    0.f,0.f,0.f,1.f,coarse?1:0);
            band+=vec2(diff[1],diff[2])*(removal*min(bandGate(a,p),bandGate(b,p)));
        }
    }
    float pressure=p[3]/(p[3]+.000004f+.0002f*p[0]*p[0]);
    saveShift(k,d+band*(pressure*(coarse?.20f:.26f)));
}
#ifdef __cplusplus
    void run(int levels) {
        int count=((width+1)/2)*((height+1)/2)+((width+3)/4)*((height+3)/4);
        cells.resize(count); shifts.resize(count);
        for(int mode=14;mode<=18;mode++){
            int scale=mode==18?1:(mode==15||mode==16?4:2);
            if(scale==4&&levels<2)continue;
            cv::parallel_for_(cv::Range(0,(height+scale-1)/scale),[&](const cv::Range& rows){
                for(int y=rows.start;y<rows.end;y++)for(int x=0;x<(width+scale-1)/scale;x++)
                    residualPass(mode,x,y,width,height,levels);
            });
        }
    }
};
}
#endif
