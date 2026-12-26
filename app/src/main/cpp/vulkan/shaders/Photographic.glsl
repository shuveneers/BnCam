// Shared display-referred response. Keep scalar math identical on CPU and Vulkan.
#ifdef PHOTO_CPP
#define PARGS const Plan& p,
#define PVAL p,
#define PF float&
#define PINLINE inline
#else
#define PARGS
#define PVAL
#define PF inout float
#define PINLINE
#endif
PINLINE float photoDelta(PARGS int k,float x) {
    float z=clamp(x,0.0f,1.0f)*32.0f;
    int i=min(31,int(z)), j=16+k*33+i;
    return PHOTO_AT(j)+(z-float(i))*(PHOTO_AT(j+1)-PHOTO_AT(j));
}
PINLINE float photoGate(float x){
    x=clamp(x,0.0f,1.0f);
    return x*x*(3.0f-2.0f*x);
}
PINLINE float photoY(float r,float g,float b){return 0.2126f*r+0.7152f*g+0.0722f*b;}
PINLINE float photoEnds(PARGS float x){
    if(PHOTO_AT(4)!=0.0f)x+=photoDelta(PVAL 4,x);
    if(PHOTO_AT(5)!=0.0f)x+=photoDelta(PVAL 5,x);
    return x;
}
// A cubic B-spline of the monotone measured response gives a C2 slope
// transition across the 8-bit knots. Linear extension pins both endpoints.
PINLINE float photoToneLinear(PARGS float x) {
    float z=x<=0.0031308f ? 12.92f*x : 1.055f*pow(x,1.0f/2.4f)-0.055f;
    z=clamp(z,0.0f,1.0f)*32.0f;
    int i=min(31,int(z)), j=16+6*33+i;
    float t=z-float(i);
    float a=PHOTO_AT(j)+float(i)/32.0f, b=PHOTO_AT(j+1)+float(i+1)/32.0f;
    float prev=i==0 ? 2.0f*a-b : PHOTO_AT(j-1)+float(i-1)/32.0f;
    float next=i==31 ? 2.0f*b-a : PHOTO_AT(j+2)+float(i+2)/32.0f;
    float v=(prev+4.0f*a+b+t*(3.0f*(b-prev)+t*(3.0f*(prev-2.0f*a+b)+
            t*(next-prev+3.0f*(a-b)))))/6.0f;
    return v<=0.04045f ? v/12.92f : pow((v+0.055f)/1.055f,2.4f);
}
PINLINE void photoRawTone(PARGS PF r,PF g,PF b) {
    if (PHOTO_AT(12)==0.0f) return;
    // Map the two endpoints through the monotone profile. Transport the
    // middle component by the same affine map, preserving opponent hue
    // without depending on which channel is dominant.
    float lo=min(r,min(g,b)), hi=max(r,max(g,b));
    float low=photoToneLinear(PVAL lo), high=photoToneLinear(PVAL hi);
    float gain=(high-low)/max(hi-lo,1.e-8f);
    r=low+(r-lo)*gain; g=low+(g-lo)*gain; b=low+(b-lo)*gain;
}
PINLINE float photoOccupancy(float r,float g,float b,float y) {
    return max((max(r,max(g,b))-y)/max(1.0f-y,1.e-8f),
               (y-min(r,min(g,b)))/max(y,1.e-8f));
}
PINLINE void photoControls(PARGS PF r,PF g,PF b,float u,float v,bool raw) {
    if(PHOTO_AT((raw?14:13))==0.0f)return;
    float y=photoY(r,g,b);
    float prior=raw ? photoOccupancy(r,g,b,y) : 0.0f;
    if(PHOTO_AT(0)!=0.0f){
        float change=photoDelta(PVAL 0,y);
        float chroma=1.0f+min(change,0.0f)*1.25f;
        r=y+change+(r-y)*chroma;g=y+change+(g-y)*chroma;b=y+change+(b-y)*chroma;
        y+=change;
    }
    if(PHOTO_AT(1)!=0.0f){
        float ratio=1.0f+photoDelta(PVAL 1,y)/max(y,0.001f);
        r*=ratio;g*=ratio;b*=ratio;y*=ratio;
    }
    float shift=photoDelta(PVAL 2,y)+photoDelta(PVAL 3,y);
    if (!raw) shift+=photoDelta(PVAL 6,y+shift);
    r=photoEnds(PVAL r+shift);g=photoEnds(PVAL g+shift);b=photoEnds(PVAL b+shift);
    y=photoY(r,g,b);
    r+=photoDelta(PVAL 7,y)+photoDelta(PVAL 10,y);
    g+=photoDelta(PVAL 8,y)+photoDelta(PVAL 11,y);
    b+=photoDelta(PVAL 9,y)+photoDelta(PVAL 12,y);
    if(PHOTO_AT(8)!=0.0f){
        float w=photoGate((r-b)*8.0f)*photoGate((g-b+0.01f)*10.0f)*photoGate((r-g)*10.0f);
        float s=PHOTO_AT(8)*w*0.52f;
        r+=(r-y)*s;g+=(g-y)*s;b+=(b-y)*s;
    }
    if(PHOTO_AT(9)!=0.0f){
        float w=photoGate((b-r)*6.0f)*photoGate((b-g)*4.0f)*photoGate((g-r+0.1f)*6.0f);
        float s=w*PHOTO_AT(9)*(PHOTO_AT(9)>0.0f?0.68f:0.50f);
        r-=(b-r)*s;g-=(b-g)*s;
    }
    float shade=1.0f-PHOTO_AT(11)*min(0.98f,(u*u+v*v)*0.64f);
    r*=shade; g*=shade; b*=shade;
    if (raw) {
        // Explicit display edits can themselves create a new excursion.
        // Reduce only their excess along the encoded opponent direction.
        float y1=photoY(r,g,b);
        float knee=clamp(prior,0.90f,1.0f);
        float ratio=photoOccupancy(r,g,b,y1);
        if (ratio>knee) {
            float room=1.0f-knee, excess=ratio-knee;
            float gain=(knee+room*excess/(room+excess))/ratio;
            r=y1+(r-y1)*gain; g=y1+(g-y1)*gain; b=y1+(b-y1)*gain;
        }
    }
    r=clamp(r,0.0f,1.0f);g=clamp(g,0.0f,1.0f);b=clamp(b,0.0f,1.0f);
}
PINLINE void photoApply(PARGS PF r,PF g,PF b,float u,float v) {
    photoControls(PVAL r,g,b,u,v,false);
}
#undef PARGS
#undef PVAL
#undef PINLINE
#undef PF
#ifndef PHOTO_CPP
vec3 photoDisplay(vec3 rgb,vec2 uv){
    vec2 pos=uv*2.0-1.0;
    photoApply(rgb.r,rgb.g,rgb.b,pos.x,pos.y);
    return rgb;
}
vec3 photoLinear(vec3 rgb,vec2 uv,bool raw){
    if(PHOTO_AT((raw?14:13))==0.0)return rgb;
    rgb=mix(1.055*pow(max(rgb,vec3(0)),vec3(1.0/2.4))-0.055,rgb*12.92,lessThanEqual(rgb,vec3(0.0031308)));
    vec2 pos=uv*2.0-1.0;
    photoControls(rgb.r,rgb.g,rgb.b,pos.x,pos.y,raw);
    return mix(pow((rgb+0.055)/1.055,vec3(2.4)),rgb/12.92,lessThanEqual(rgb,vec3(0.04045)));
}
#endif
