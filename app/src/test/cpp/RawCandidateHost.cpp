#include "../../main/cpp/RawCandidateQuality.h"
// Host bridge for the exact native estimator. The test driver supplies strided sample buffers.
extern "C" int sample(const unsigned char* p,int n,const int* l,const float* cal,float* out){
    return bncam::candidate::analyze(p,n,l,cal,out);
}
extern "C" void match(const float* u,const float* v,float* out){
    bncam::candidate::motion(u,v,out);
}
#if defined(_WIN32) && defined(BNCAM_FREESTANDING)
extern "C" int _fltused=0;
extern "C" void* memset(void* ptr,int c,decltype(sizeof(0)) n){
    auto* p=static_cast<volatile unsigned char*>(ptr);
    while(n--)*p++=static_cast<unsigned char>(c);
    return ptr;
}
#endif
