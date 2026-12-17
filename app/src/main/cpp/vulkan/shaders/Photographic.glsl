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
PINLINE void photoApply(PARGS PF r,PF g,PF b,float u,float v) {
    if(PHOTO_AT(13)==0.0f)return;
    float y=photoY(r,g,b);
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
    shift+=photoDelta(PVAL 6,y+shift);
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
    r=clamp(r*shade,0.0f,1.0f);g=clamp(g*shade,0.0f,1.0f);b=clamp(b*shade,0.0f,1.0f);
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
vec3 photoLinear(vec3 rgb,vec2 uv){
    if(PHOTO_AT(13)==0.0)return rgb;
    rgb=mix(1.055*pow(max(rgb,vec3(0)),vec3(1.0/2.4))-0.055,rgb*12.92,lessThanEqual(rgb,vec3(0.0031308)));
    rgb=photoDisplay(rgb,uv);
    return mix(pow((rgb+0.055)/1.055,vec3(2.4)),rgb/12.92,lessThanEqual(rgb,vec3(0.04045)));
}
#endif
