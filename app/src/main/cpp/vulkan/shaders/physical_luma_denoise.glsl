#include "luma_reconstruction.glsl"
// CPU oracle: PhysicalLumaDenoise.h. Mode 3 only; evidence reads immutable
// demosaic Y. Add the existing camera-RGB luma delta AFTER physical chroma.
vec3 physicalLumaDenoise(ivec2 xy,vec3 postChroma,out vec3 telemetry,out vec4 detail) {
    telemetry=vec3(0); detail=vec4(0);
    if(pc.cfaEvidence1.y<=0.0 || !physicalChromaFinite(postChroma)) return postChroma;
    float center=opponentAtRgb(physicalChromaRead(xy)).x;
    float v=cameraVariance(xy);
    float confidence=mappedNoise()?noiseRecord(xy,1u).z:pc.cfaEvidence1.y;
    if(!(confidence>0.0))return postChroma;
    if(!(v>0.0) || isnan(v) || isinf(v)) return postChroma;
    float pressure=physicalNoisePressure(v,center);
    // Separate from the chroma flag on fused and Spectra routes.
    bool adaptiveCoherentLuma=(pc.residualStride&4u)!=0u;
    float correction=0.f,structure=0.f,support=0.f,agreement=0.f;
    float authority[2],applied[2],previous[4],priorSupport[4];
    const ivec2 directions[4]=ivec2[4](ivec2(1,0),ivec2(0,1),ivec2(1,1),ivec2(1,-1));
    for(int dir=0;dir<4;++dir){
        previous[dir]=0.f;
        priorSupport[dir]=0.f;
    }
    for(int band=0;band<2;++band){
        int radius=band+1;
        vec4 prediction=vec4(1.5*v);
        if(mappedNoise()&&all(greaterThanEqual(xy,ivec2(4)))&&
           all(lessThan(xy,ivec2(pc.frameWidth,pc.frameHeight)-4)))
            prediction=noiseRecord(xy,3u+2u*noisePhase(xy)+uint(band));
        float axisMean=0.f;
        float delta=0.f,weight=0.f,veto=0.f,flatEvidence=0.f;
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
            if(!(prediction[dir]>0.f))continue;
            DirectionResult q=lumaDirection(left,right,residual,.2f*power,
                    prediction[dir],previous[dir],priorSupport[dir]);
            // Pool capped energy across directions. One narrow structure
            // cannot promote every other direction to texture.
            flatEvidence+=.25f*(1.f-lumaRamp((.2f*power/prediction[dir]-1.f)/1.5f));
            previous[dir]=residual;
            priorSupport[dir]=q.support;
            support+=.125f*q.support;
            agreement+=.25f*q.agreement;
            // Only a strong repeatable response vetoes unrelated axes.
            // Across-edge weights vanish first, leaving tangent filtering.
            veto=max(veto,lumaRamp((q.support-.62f)/.32f));
            structure+=.125f*q.structure;
            // Project the parallel profiles onto the two image axes.
            // Suppress resolved edges in the diagonal prediction.
            float projection=projectedResponse(
                    .2f*(residual+2.f*(left+right)),prediction[dir],mappedNoise());
            q.weight=directionalWeight(q.weight,.2f*power,prediction[dir],q.structure,mappedNoise());
            if(dir<2)axisMean+=(1.f-lumaRamp((q.structure-.35f)/.55f))*projection;
            else projection=axisMean;
            delta+=q.weight*(residual-.85f*projection);
            weight+=q.weight;
        }
        // The two predictions share their centre. Spend only the remaining
        // weight on the parent. The two budgets sum to at most one.
        float gain=.25f*detailBudget(band,v,center,pressure,
                confidence,flatEvidence*flatEvidence,veto,adaptiveCoherentLuma,mappedNoise());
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
