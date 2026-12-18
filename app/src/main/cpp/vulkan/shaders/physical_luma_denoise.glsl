#include "luma_reconstruction.glsl"
// CPU oracle: PhysicalLumaDenoise.h. Mode 3 only; evidence reads immutable
// demosaic Y. Add the existing camera-RGB luma delta AFTER physical chroma.
vec3 physicalLumaDenoise(ivec2 xy,vec3 postChroma,out vec3 telemetry,out vec4 detail) {
    telemetry=vec3(0); detail=vec4(0);
    if(pc.cfaEvidence1.y<=0.0 || !physicalChromaFinite(postChroma)) return postChroma;
    float center=opponentAtRgb(physicalChromaRead(xy)).x;
    float s=physicalChromaShape(xy),variance=pc.padding0;
    float v=variance*s*s;
    if(!(v>0.0) || isnan(v) || isinf(v)) return postChroma;
    float physical=pc.cfaEvidence1.y*v/(v+0.001*center*center);
    float pressure=physicalNoisePressure(v,center);
    // Separate from the chroma flag on fused and Spectra routes.
    bool adaptiveCoherentLuma=(pc.residualStride&4u)!=0u;
    float correction=0.f,structure=0.f,support=0.f,agreement=0.f;
    float authority[2],applied[2],previous[4],priorSupport[4];
    // [1,-1/2,-1/2] energy. Use the independent upper estimate for
    // positive, decaying demosaic correlations when no lag model exists.
    float noise=1.5f*v;
    const ivec2 directions[4]=ivec2[4](ivec2(1,0),ivec2(0,1),ivec2(1,1),ivec2(1,-1));
    for(int dir=0;dir<4;++dir){
        previous[dir]=0.f;
        priorSupport[dir]=0.f;
    }
    for(int band=0;band<2;++band){
        int radius=band+1;
        float delta=0.f,weight=0.f,veto=0.f;
        for(int dir=0;dir<4;++dir){
            float left=0.f,right=0.f,residual=0.f,power=0.f;
            for(int k=-2;k<=2;++k){
                ivec2 d=directions[dir],t=ivec2(-d.y,d.x);
                ivec2 p=xy+k*t,a=p-radius*d,b=p+radius*d;
                float cY=opponentAtRgb(physicalChromaRead(p)).x;
                float aY=opponentAtRgb(physicalChromaRead(a)).x;
                float bY=opponentAtRgb(physicalChromaRead(b)).x;
                float r=cY-.5f*(aY+bY);
                if(isnan(r)||isinf(r))return postChroma;
                if(k<0)left+=.5f*r;
                else if(k>0)right+=.5f*r;
                else residual=r;
                power+=r*r;
            }
            DirectionResult q=lumaDirection(left,right,residual,.2f*power,
                    noise,previous[dir],priorSupport[dir]);
            previous[dir]=residual;
            priorSupport[dir]=q.support;
            support+=.125f*q.support;
            agreement+=.25f*q.agreement;
            // Only a strong repeatable response vetoes unrelated axes.
            // Across-edge weights vanish first, leaving tangent filtering.
            veto=max(veto,lumaRamp((q.support-.62f)/.32f));
            structure+=.125f*q.structure;
            delta+=q.weight*residual;
            weight+=q.weight;
        }
        float cap=band==0?.28f+.32f*pressure:.16f+.20f*pressure;
        if(adaptiveCoherentLuma)cap*=1.f+.20f*(1.f-veto);
        // Both predictors share the centre. Spend only remaining authority
        // on the parent and keep the sum a convex interpolation.
        float gain=.25f*physical*cap*(1.f-veto);
        if(band==1)gain*=1.f-authority[0];
        authority[band]=gain*weight;
        applied[band]=gain*delta;
        correction+=applied[band];
    }
    telemetry=vec3(authority[0],authority[1],structure);
    detail=vec4(support,agreement,abs(applied[0]),abs(applied[1]));
    vec3 result=postChroma-vec3(correction);
    return physicalChromaFinite(result)?result:postChroma;
}
