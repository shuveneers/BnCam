// Per-channel source-RAW provenance; packed samples stay in their physical CFA positions.
vec3 highlightCellReliability(ivec2 cell) {
    ivec2 size=ivec2((pc.frameWidth+1u)/2u,(pc.frameHeight+1u)/2u);
    cell=clamp(cell,ivec2(0),size-1);
    vec4 q=unpackUnorm4x8(floatBitsToUint(inputMosaic[uint(cell.y*size.x+cell.x)]));
    vec3 outQ=vec3(0.0);
    for(int i=0;i<4;++i) {
        uint c=cfaColorAt(pc.cfaPattern,i%2,i/2);
        outQ[c]+=q[i]*(c==1u ? 0.5 : 1.0);
    }
    return outQ;
}
vec3 highlightChannelReliability(ivec2 pixel) {
    vec2 cell=vec2(pixel)*0.5-0.25; ivec2 at=ivec2(floor(cell));
    vec4 wx=highlightWeights(fract(cell.x)),wy=highlightWeights(fract(cell.y));
    vec3 q=vec3(0.0);
    for(int j=0;j<4;++j)for(int i=0;i<4;++i)
        q+=wx[i]*wy[j]*highlightCellReliability(at+ivec2(i-1,j-1));
    return clamp(q,0.0,1.0);
}
vec3 gradientHighlightAt(ivec2 pixel) {
    vec3 center=residentRgbAt(pixel.x,pixel.y);
    vec3 q=highlightChannelReliability(pixel);
    if(min(q.r,min(q.g,q.b))>0.999999) return center;
    // Match GradientHighlightRecovery.h. Keep the same continuous guide
    // across each ray, even when two CFA reliabilities cross.
    float best=max(q.r,max(q.g,q.b));
    vec3 gains=vec3(pc.wbR,pc.wbG,pc.wbB);
    vec3 balanced=center*gains;
    float neutralFloor=max(balanced.r,max(balanced.g,balanced.b));
    if(best<=1e-6) return vec3(neutralFloor)/gains;
    vec3 relative=q/best;
    vec3 weightsQ=relative*relative*relative*relative*smoothstep(vec3(.005),vec3(.035),center);
    float sumQ=dot(weightsQ,vec3(1));
    float usable=smoothstep(0.0,.002,sumQ);
    weightsQ/=max(1.e-8,sumQ);
    vec3 guide=weightsQ*gains;
    float base=max(.001,dot(guide,center));
    float support=max(min(q.r,q.g),max(min(q.r,q.b),min(q.g,q.b)));
    const ivec2 directions[8]=ivec2[8](ivec2(1,0),ivec2(-1,0),ivec2(0,1),ivec2(0,-1),
        ivec2(1,1),ivec2(1,-1),ivec2(-1,1),ivec2(-1,-1));
    const int radii[4]=int[4](2,8,32,128);
    vec3 outRgb=center;
    for(int c=0;c<3;++c) {
        float recovery=(1.0-q[c])*usable*(1.0-weightsQ[c]);
        if(recovery<=1.e-6) continue;
        float sum=0.0, weights=0.0;
        float path[8]=float[8](1,1,1,1,1,1,1,1);
        for(int s=0;s<4;++s)for(int d=0;d<8;++d) {
            ivec2 at=clamp(pixel+directions[d]*radii[s],ivec2(0),ivec2(pc.frameWidth,pc.frameHeight)-1);
            vec3 n=residentRgbAt(at.x,at.y), nq=highlightCellReliability(at/2);
            ivec2 mid=clamp(pixel+directions[d]*(radii[s]/2),ivec2(0),ivec2(pc.frameWidth,pc.frameHeight)-1);
            float nearGuide=dot(guide,n);
            float transmission=min(dot(guide,residentRgbAt(mid.x,mid.y)),nearGuide)/base;
            path[d]=min(path[d],smoothstep(.10,.55,transmission));
            if(path[d]<=0.0 || n[c]<=.005) continue;
            float edge=log2(max(.001,nearGuide/base)), hue=0.0;
            for(int k=0;k<3;++k) if(k!=c) {
                float trust=smoothstep(.55,.95,min(q[k],nq[k]));
                float a=max(.001,center[k]/base), b=max(.001,n[k]/nearGuide);
                hue=max(hue,trust*abs(log2(a/b)));
            }
            float w=path[d]*nq[c]*dot(weightsQ,nq)*smoothstep(.005,.025,n[c])*
                    exp(-1.5*edge*edge-8.0*hue*hue);
            sum+=w*clamp(log2(n[c]*gains[c]/nearGuide),-4.0,4.0);
            weights+=w;
        }
        float ratio=support*sum/(weights+.5);
        float estimate=base*exp2(ratio)/gains[c], e=estimate-center[c];
        estimate=center[c]+0.5*(e+sqrt(e*e+1e-6));
        estimate=min(estimate,max(0.02,center[c])*4.0);
        outRgb[c]=center[c]+(estimate-center[c])*recovery;
    }
    float fullLoss=1.0-smoothstep(0.0,0.65,best);
    return mix(outRgb,vec3(neutralFloor)/gains,fullLoss);
}
