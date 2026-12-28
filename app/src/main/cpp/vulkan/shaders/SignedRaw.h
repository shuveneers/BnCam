// Shared by the CPU recovery path and the resident JPEG normalizer.
// The reader always refers to the immutable, uncorrected RAW16 publication.
#ifdef __cplusplus
#pragma once
#include <algorithm>
#include <cmath>
namespace bncam::signed_raw {
using std::max;
using std::min;
using std::sqrt;
#define RAW_FUNC inline
#define PIXEL_FUNC template<class Reader,class Map> inline
#define READ_ARGS Reader sampleRaw,Map mapped,
#define OUT_KIND int&
#else
#define RAW_FUNC
#define PIXEL_FUNC
#define READ_ARGS
#define OUT_KIND out int
#endif

RAW_FUNC float signedMeasurement(float code,float black,float inverseRange){
    return (code-black)*inverseRange;
}
RAW_FUNC float varianceAt(float measurement,float shot,float offset){
    return max(0.0f,shot*max(0.0f,min(1.0f,measurement))+offset);
}

// kind: 0 unchanged, 1 inferred hot, 2 protected point/edge,
// 3 known replacement, 4 insufficient intact same-site neighbours.
PIXEL_FUNC float correctSite(READ_ARGS int x,int y,int width,int height,float center,
        float quantum,float shot,float offset,bool known,OUT_KIND kind){
    kind=0;
    float threshold=max(0.035f,12.0f*quantum);
    if(!known){
        // No cold inference. A clipped point without persistent metadata
        // is ambiguous. Retain it and its original highlight evidence.
        if(center<threshold || center>=1.0f || x<2 || y<2 || x+2>=width || y+2>=height)
            return center;
        float l=sampleRaw(x-2,y),r=sampleRaw(x+2,y);
        float u=sampleRaw(x,y-2),d=sampleRaw(x,y+2);
        float high=max(max(l,r),max(u,d));
        float low=min(min(l,r),min(u,d));
        if(center<=high+max(threshold,3.0f*(high-low)))return center;
        // The sparse map is the sole writer for persistent defects.
        if(mapped(x,y))return center;
    }
    float neighbours[8];
    int count=0;
    for(int j=-2;j<=2;j+=2)for(int i=-2;i<=2;i+=2){
        if((i==0 && j==0)||x+i<0||y+j<0||x+i>=width||y+j>=height)continue;
        if(mapped(x+i,y+j))continue;
        float v=sampleRaw(x+i,y+j);
        int k=count;
        while(k>0 && neighbours[k-1]>v){
            neighbours[k]=neighbours[k-1];
            k--;
        }
        neighbours[k]=v;
        count++;
    }
    if(count<3 || (!known && count<8)){kind=4;return center;}
    float median=0.5f*(neighbours[(count-1)/2]+neighbours[count/2]);
    if(known){kind=3;return median;}
    float sigma=sqrt(varianceAt(median,shot,offset));
    float spread=neighbours[6]-neighbours[1];
    float residual=center-median;
    if(residual<=max(threshold,max(8.0f*sigma,5.0f*spread)) ||
       neighbours[7]>median+0.20f*residual){kind=2;return center;}
    // A compact optical spot usually excites nearby sites as well. A
    // different colour may veto a correction but never supplies its value.
    for(int j=-1;j<=1;j++)for(int i=-1;i<=1;i++){
        if((i!=0 || j!=0) && sampleRaw(x+i,y+j)>median+max(3.0f*sigma,0.10f*residual)){
            kind=2;
            return center;
        }
    }
    kind=1;
    return median;
}
#undef RAW_FUNC
#undef PIXEL_FUNC
#undef READ_ARGS
#undef OUT_KIND
#ifdef __cplusplus
}
#endif
