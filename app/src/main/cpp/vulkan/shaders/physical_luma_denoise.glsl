#include "luma_reconstruction.glsl"
// CPU oracle: PhysicalLumaDenoise.h. Mode 3 only; evidence reads immutable
// demosaic Y. Add the existing camera-RGB luma delta AFTER physical chroma.
vec3 physicalLumaDenoise(ivec2 xy,vec3 postChroma,out vec3 telemetry,out vec4 detail,out float textureDelta) {
    telemetry=vec3(0); detail=vec4(0); textureDelta=0.f;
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
    float sumY=0.f,squaresY=0.f,sx=0.f,sy=0.f,strongestLine=0.f;
    float low=0.f,high=0.f;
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
            float left=0.f,right=0.f,residual=0.f,power=0.f,slope=0.f;
            for(int k=-2;k<=2;++k){
                ivec2 d=directions[dir],t=ivec2(-d.y,d.x);
                ivec2 p=xy+k*t,a=p-radius*d,b=p+radius*d;
                float cY=opponentAtRgb(physicalChromaRead(p)).x;
                float aY=opponentAtRgb(physicalChromaRead(a)).x;
                float bY=opponentAtRgb(physicalChromaRead(b)).x;
                float r=cY-.5f*(aY+bY);
                if(isnan(r)||isinf(r))return postChroma;
                if(dir==0){
                    float l=aY-center,h=bY-center,m=band==0?cY-center:0.f;
                    low=min(low,min(l,min(h,m)));
                    high=max(high,max(l,max(h,m)));
                    sumY+=l+h+m;
                    squaresY+=l*l+h*h+m*m;
                    sx+=float(radius)*(h-l);
                    sy+=float(k)*(l+h+m);
                }
                if(k<0)left+=.5f*r;
                else if(k>0)right+=.5f*r;
                else {residual=r;slope=.5f*(aY-bY);}
                power+=r*r;
            }
            if(!(prediction[dir]>0.f))continue;
            DirectionResult q=lumaDirection(left,right,residual,.2f*power,
                    prediction[dir],previous[dir],priorSupport[dir]);
            // Pool capped energy across directions. One narrow structure
            // cannot promote every other direction to texture.
            float full=1.f-lumaRamp((.2f*power/prediction[dir]-1.f)/1.5f);
            float surround=mappedNoise()?lumaSurround(
                    power,residual,slope,prediction[dir],q.support):0.f;
            flatEvidence+=.25f*max(full,surround);
            strongestLine=max(strongestLine,q.support);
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
            q.weight+=.65f*surround*(1.f-q.structure)*(1.f-q.weight);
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
    if(mappedNoise()&&all(greaterThanEqual(xy,ivec2(2)))&&all(lessThan(xy,ivec2(pc.frameWidth,pc.frameHeight)-2))){
        float smoothArea=surfaceSupport(sumY,squaresY,sx,sy,v,strongestLine);
        float trust=supportedNoiseTrust(confidence,1.f,smoothArea);
        float gain=.86f*trust*v/(v+1.e-7f);
        float blend=smoothArea*(1.f-structure);
        // Mix two estimates of the same signal, never stack two removals.
        applied[0]+=blend*(-gain*sumY/24.f-applied[0]);
        applied[1]*=1.f-blend;
        authority[0]+=blend*(gain-authority[0]);
        authority[1]*=1.f-blend;
        textureDelta=textureResidual(sumY,squaresY,sx,sy,v,center,low,high,agreement,structure);
        correction=applied[0]+applied[1];
    }
    telemetry=vec3(authority[0],authority[1],structure);
    detail=vec4(support,agreement,abs(applied[0]),abs(applied[1]));
    vec3 result=postChroma-vec3(correction);
    return physicalChromaFinite(result)?result:postChroma;
}
