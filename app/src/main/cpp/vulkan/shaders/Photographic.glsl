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
// Separate overlapping tonal ranges without a whole-frame gain. Endpoints
// are fixed, the toe fades quadratically into black and diffuse grey stays put.
// No histogram dependency: a changing sky cannot modulate the ground.
PINLINE float photoToneLinear(PARGS float x) {
    float xx=x*x;
    float shadows=0.044f*xx/(xx+0.0016f)*
            (1.0f-photoGate((x-0.04f)/0.14f));
    float lights=0.055f*photoGate((x-0.24f)/0.46f)*
            (1.0f-photoGate((x-0.70f)/0.30f));
    return x+PHOTO_AT(12)*(shadows-lights);
}
PINLINE float photoDecodeTone(float x) {
    return x<=0.04045f ? x/12.92f : pow((x+0.055f)/1.055f,2.4f);
}
PINLINE float photoEncodeTone(float x) {
    return x<=0.0031308f ? 12.92f*x : 1.055f*pow(x,1.0f/2.4f)-0.055f;
}
PINLINE void photoBalance(PARGS PF r,PF g,PF b,bool raw) {
    if (PHOTO_AT(12)==0.0f) return;
    // Map the two endpoints through the monotone profile. Transport the
    // middle component by the same affine map, preserving opponent hue
    // without depending on which channel is dominant.
    float lo=min(r,min(g,b)), hi=max(r,max(g,b));
    float low=photoToneLinear(PVAL lo), high=photoToneLinear(PVAL hi);
    float gain=(high-low)/max(hi-lo,1.e-8f);
    if (!raw) {
        r=low+(r-lo)*gain; g=low+(g-lo)*gain; b=low+(b-lo)*gain;
        return;
    }
    float y=photoY(r,g,b);
    float target=low+(y-lo)*gain;
    // Keep the existing Tone luminance. Lifting a coloured shadow's
    // smallest channel independently can turn a rich colour pastel.
    // Recover the missing C/Y only where there is signal and room.
    if (y>0.0f && hi>lo) {
        float trust=photoGate((y-0.012f)/0.058f)*photoGate(((hi-lo)/hi-0.16f)/0.46f);
        // A highly dominant channel carries little luminance. Limit
        // recovery there so a gradual change of hue cannot fold a ramp.
        trust*=1.0f-0.64f*photoGate((hi/y-2.5f)/1.3f);
        float desired=target/max(y,1.e-8f);
        // A broad taper keeps the crest of a saturated ramp smooth,
        // even as the darkest channel passes out of the lifted toe.
        float bright=photoGate((y-0.14f)/0.26f);
        float margin=1.0f-photoGate((hi-0.42f)/(0.38f+0.20f*bright));
        float room=(1.0f-target)/max(hi-y,1.e-8f);
        gain+=0.88f*trust*margin*max(0.0f,min(desired,room)-gain);
    }
    r=target+(r-y)*gain; g=target+(g-y)*gain; b=target+(b-y)*gain;
}
PINLINE void photoRawTone(PARGS PF r,PF g,PF b) {
    photoBalance(PVAL r,g,b,true);
}
PINLINE float photoOccupancy(float r,float g,float b,float y) {
    return max((max(r,max(g,b))-y)/max(1.0f-y,1.e-8f),
               (y-min(r,min(g,b)))/max(y,1.e-8f));
}
PINLINE void photoControls(PARGS PF r,PF g,PF b,float u,float v,bool raw) {
    if(PHOTO_AT((raw?14:13))==0.0f)return;
    if (!raw && PHOTO_AT(12)>0.0f) {
        r=photoDecodeTone(r); g=photoDecodeTone(g); b=photoDecodeTone(b);
        photoBalance(PVAL r,g,b,false);
        r=photoEncodeTone(r); g=photoEncodeTone(g); b=photoEncodeTone(b);
    }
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
// A common multiplier transports texture and chromaticity. Base luminance
// comes from the existing spatial pyramid or the preview workgroup tile.
// Disagreement at hard edges releases the guide instead of dragging
// brightness from the other side. Near black, require usable local SNR.
vec3 photoLocalBalance(vec3 rgb, float baseY, float sigma) {
    float y=max(0.0,photoY(rgb.r,rgb.g,rgb.b));
    float edge=abs(y-baseY)/max(0.003,y+baseY);
    float base=mix(baseY,y,smoothstep(0.12,0.52,edge));
    float confidence=smoothstep(0.0015,0.010,base)*
        smoothstep(0.6,2.4,base/max(0.0001,sigma));
    float lift=0.46*confidence*(1.0-smoothstep(0.010,0.095,base));
    float headroom=1.0-smoothstep(0.32,0.68,max(rgb.r,max(rgb.g,rgb.b)));
    return rgb*exp2(PHOTO_AT(12)*lift*headroom);
}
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
