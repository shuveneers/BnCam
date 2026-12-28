// Shared C++ / GLSL. Coordinates are local to the already cropped plane.
// Odd boundaries leave at most one incomplete row/column unsampled.
#ifdef __cplusplus
#pragma once
namespace bncam::statistics {
using uint=unsigned;
#define RAW_INLINE inline
#else
#define RAW_INLINE
#endif
RAW_INLINE uint spatialHash(uint x,uint y){
    uint h=(x*0x9e3779b9u)^(y*0x85ebca6bu);
    h^=h>>16u; h*=0x7feb352du; return h^(h>>15u);
}
// Partition whole cells, never sites. Each stratum selects one complete cell.
RAW_INLINE uint cellAxis(uint index,uint count,uint extent,uint randomBits){
    uint cells=extent/2u;
    uint begin=index*cells/count;
    uint span=(index+1u)*cells/count-begin;
    return 2u*(begin+randomBits%(span>0u?span:1u));
}
RAW_INLINE uint sceneAxis(uint index,uint count,uint extent,uint randomBits){
    return 4u+cellAxis(index/2u,count/2u,extent-8u,randomBits)+(index&1u);
}
// Existing staggered observer: one unique slot per block. Keep registration
// unchanged because the JPEG disagreement gate also interpolates this lattice.
RAW_INLINE uint momentAxis(uint block,uint extent){
    uint p=32u*block+(block&1u);
    return p<extent?p:extent-1u;
}
#undef RAW_INLINE
#ifdef __cplusplus
}
#endif
