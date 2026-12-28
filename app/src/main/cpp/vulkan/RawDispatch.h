#pragma once
#include <algorithm>
#include <cstdint>
#include <string>
#include <mutex>

namespace bncam::vulkan::dispatch {
using U = std::uint32_t;
using Wide = std::uint64_t;
struct Grid {
    U x=0,y=0;
    explicit operator bool() const { return x && y; }
};
constexpr Wide divUp(Wide a, Wide b) { return a/b + (a%b != 0); }
struct Limits {
    U x=0,y=0,z=0,lx=0,ly=0,lz=0,invocations=0,shared=0,storage=0,push=0,bindings=0,allocations=0;
    Wide alignment=0;
    std::string name;
    bool local(U a,U b,U bytes=0,U constants=0,U buffers=0) const {
        return a && b && a<=lx && b<=ly && lz && z && Wide(a)*b<=invocations &&
               bytes<=shared && constants<=push && buffers<=bindings;
    }
    bool fits(Wide bytes) const { return bytes && bytes<=storage; }
    bool image(Wide w,Wide h) const {
        return w && h && w<=INT32_MAX && h<=INT32_MAX && w*h<=INT32_MAX;
    }
    Grid plane(U w,U h,U a=16,U b=16) const {
        if(!image(w,h)||!local(a,b)||divUp(w,a)>x||divUp(h,b)>y)return {};
        return {U(divUp(w,a)),U(divUp(h,b))};
    }
    // Linear shader order is globalX + globalY * (groupsX * localX).
    // Minimise padding even on devices with a small maxCountX.
    Grid linear(Wide items,U a,U b=1) const {
        if(!items||items>UINT32_MAX||!x||!y||!local(a,b))return {};
        Wide groups=divUp(items,Wide(a)*b), rows=divUp(groups,x), cols=divUp(groups,rows);
        if(rows>y || rows*cols>UINT32_MAX/(Wide(a)*b))return {};
        return {U(cols),U(rows)};
    }
};
// Only a complete transaction may move its bytes into the JNI owner.
// A late completion after timeout cannot restore publication authority.
template<class Result> bool publishable(const Result& r,U w,U h,Wide generation){
    return w && h && generation && r.success && !r.submissionMayRemainInFlight &&
        r.width==w && r.height==h && r.outputRaw16.size()==Wide(w)*h &&
        r.residentOutputProduced && r.residentOutputGeneration==generation;
}
inline std::mutex limitsMutex;
inline Limits current;
inline Limits limits(){std::lock_guard<std::mutex> l(limitsMutex);return current;}
template<class Properties> inline void publish(const Properties& props){
    const auto& d=props.limits;
    auto c=d.maxComputeWorkGroupCount,s=d.maxComputeWorkGroupSize;
    std::lock_guard<std::mutex> l(limitsMutex);
    current={c[0],c[1],c[2],s[0],s[1],s[2],d.maxComputeWorkGroupInvocations,
        d.maxComputeSharedMemorySize,d.maxStorageBufferRange,d.maxPushConstantsSize,
        std::min(d.maxPerStageDescriptorStorageBuffers,d.maxDescriptorSetStorageBuffers),
        d.maxMemoryAllocationCount,d.minStorageBufferOffsetAlignment,props.deviceName};
}
inline std::string report(){
    auto d=limits();
    std::string s=";vulkanDeviceName="+(d.name.empty()?"unavailable":d.name);
    auto field=[&](const char* k,Wide n){s+=";vulkan"+std::string(k)+"="+std::to_string(n);};
    field("DispatchValidationEnabled",d.x!=0);
    field("MaxComputeWorkGroupCountX",d.x);field("MaxComputeWorkGroupCountY",d.y);field("MaxComputeWorkGroupCountZ",d.z);
    field("MaxComputeWorkGroupSizeX",d.lx);field("MaxComputeWorkGroupSizeY",d.ly);field("MaxComputeWorkGroupSizeZ",d.lz);
    field("MaxComputeWorkGroupInvocations",d.invocations);field("MaxComputeSharedMemorySize",d.shared);
    field("MaxStorageBufferRange",d.storage);field("MaxPushConstantsSize",d.push);
    field("MinStorageBufferOffsetAlignment",d.alignment);field("MaxMemoryAllocationCount",d.allocations);
    field("StorageBufferBindings",d.bindings);
    return s;
}
}
