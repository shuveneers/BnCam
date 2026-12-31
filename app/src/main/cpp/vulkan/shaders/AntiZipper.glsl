// Shared by RAW and YUV. Inspect a five-sample run ALONG a contour,
// then verify the two sides independently. Isolated extrema, monotone
// stair steps and parallel repeating texture are not sufficient evidence.
// zipperY() must sample an immutable neighbourhood, never the output.
float repairZipper(ivec2 p, ivec2 size, float original, float proposed, float sigma, float freedom) {
    if (freedom<=0.0 || any(lessThan(p,ivec2(2))) ||
        any(greaterThanEqual(p,size-2))) return proposed;
    const ivec2 tangents[4]=ivec2[4](ivec2(1,0),ivec2(0,1),ivec2(1,1),ivec2(1,-1));
    float best=0.0, target=proposed;
    float threshold=max(0.0015, sigma*mix(3.2,1.35,freedom));
    // Also cover pairs of teeth. For this wider stencil require the
    // intervening samples to corroborate a two-on, two-off sequence.
    for(int i=0;i<8;i++){
        int pitch=i<4?1:2;
        if(pitch==2 && (any(lessThan(p,ivec2(4))) || any(greaterThanEqual(p,size-4))))break;
        ivec2 dir=tangents[i&3], t=dir*pitch, n=ivec2(-dir.y,dir.x);
        float b=zipperY(p-t), d=zipperY(p+t);
        float polarity=sign(original-b);
        float swing=min(abs(original-b),polarity*(original-d));
        if(swing<=threshold)continue;
        float a=zipperY(p-2*t), e=zipperY(p+2*t);
        // All four differences must alternate, on both sides of the centre.
        swing=min(swing,min(polarity*(a-b),polarity*(e-d)));
        if(swing<=threshold)continue;
        float odd=0.5*(b+d), even=0.5*(a+e);
        float amplitude=abs(original-odd);
        float drift=max(abs(even-original),max(abs(b-d),abs(a-e))*.5);
        if(pitch==2){
            float m=zipperY(p-dir), r=zipperY(p+dir);
            float ml=zipperY(p-3*dir), rr=zipperY(p+3*dir);
            float matchA=max(max(abs(m-original),abs(r-odd)),max(abs(ml-odd),abs(rr-original)));
            float matchB=max(max(abs(m-odd),abs(r-original)),max(abs(ml-original),abs(rr-odd)));
            drift=max(drift,1.6*min(matchA,matchB));
        }
        float regularity=1.0-smoothstep(.22,.80,drift/amplitude);
        if(regularity<=0.0)continue;
        float left=zipperY(p-n), right=zipperY(p+n);
        float leftLo=zipperY(p-n-t),leftHi=zipperY(p-n+t);
        float rightLo=zipperY(p+n-t),rightHi=zipperY(p+n+t);
        float leftAvg=.5*(leftLo+leftHi), rightAvg=.5*(rightLo+rightHi);
        float span=right-left;
        float edge=min(abs(span),sign(span)*(rightAvg-leftAvg));
        // A thin wire has matching backgrounds on both sides. Require the
        // line to remain visible and of the same polarity even at the trough.
        float ridgeSign=sign(original-.5*(left+right));
        float ridge=min(min(ridgeSign*(original-left),ridgeSign*(original-right)),
                        min(ridgeSign*(odd-leftAvg),ridgeSign*(odd-rightAvg)));
        float support=max(edge,ridge);
        float floorEdge=max(max(.008,3.0*sigma),.045*max(original,odd));
        if(support<=floorEdge)continue;
        float change=max(abs(leftAvg-left),abs(rightAvg-right));
        float roughness=max(abs(leftLo-leftHi),abs(rightLo-rightHi));
        float isolation=1.0-smoothstep(.32,.90,change/amplitude);
        float continuity=1.0-smoothstep(.15,.55,roughness/support);
        float score=regularity*isolation*continuity*
            smoothstep(threshold,2.1*threshold,swing)*
            smoothstep(floorEdge,max(.026,2.0*floorEdge),support);
        if(score>best){
            // Preserve the local linear trend. Both phases converge to their
            // common mean at full authority without crossing the opposite phase.
            float mid=.5*(original+odd);
            if(polarity*(proposed-mid)<=0.0)continue;
            target=mid;
            best=score;
        }
    }
    if(best<=.18)return proposed;
    return mix(proposed,target,smoothstep(.18,.95,best)*freedom);
}
