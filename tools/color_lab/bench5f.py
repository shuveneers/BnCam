"""Vulkan timestamp queries. Identical frames and push constants on one queue."""
import sys,ctypes,json
from pathlib import Path
import numpy as np
from struct import pack
from host import BIN,BASE,TEST,CPU
from gpu import put
sys.path.insert(0,str(TEST))
from test_raw_statistics import vkGetPhysicalDeviceProperties,gpu,Kernel,queue,dev,cmd,ffi
from vulkan import *
from phase5f import summary

def run(previous):
    cpu=CPU.__new__(CPU)
    cpu.lib=ctypes.CDLL(str(BIN/('lab.dll' if sys.platform=='win32' else 'liblab.so')))
    w=h=512
    n=w*h
    phys=vkGetPhysicalDeviceProperties(gpu)
    period=phys.limits.timestampPeriod
    pool=vkCreateQueryPool(dev,VkQueryPoolCreateInfo(queryType=VK_QUERY_TYPE_TIMESTAMP,queryCount=2),None)
    readings=ffi.new('uint64_t[2]')
    def dispatch(k,push):
        vkResetCommandBuffer(cmd,0)
        vkBeginCommandBuffer(cmd,VkCommandBufferBeginInfo())
        vkCmdResetQueryPool(cmd,pool,0,2)
        barrier=VkMemoryBarrier(srcAccessMask=VK_ACCESS_HOST_WRITE_BIT|VK_ACCESS_SHADER_WRITE_BIT,dstAccessMask=VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT)
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_HOST_BIT|VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,1,[barrier],0,None,0,None)
        vkCmdBindPipeline(cmd,1,k.pipe)
        vkCmdBindDescriptorSets(cmd,1,k.layout,0,1,[k.ds],0,None)
        vkCmdPushConstants(cmd,k.layout,VK_SHADER_STAGE_COMPUTE_BIT,0,len(push),ffi.from_buffer(push))
        vkCmdWriteTimestamp(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,pool,0)
        vkCmdDispatch(cmd,w//16,h//16,1)
        vkCmdWriteTimestamp(cmd,VK_PIPELINE_STAGE_BOTTOM_OF_PIPE_BIT,pool,1)
        vkEndCommandBuffer(cmd)
        vkQueueSubmit(queue,1,[VkSubmitInfo(pCommandBuffers=[cmd])],VK_NULL_HANDLE)
        vkQueueWaitIdle(queue)
        vkGetQueryPoolResults(dev,pool,0,2,16,readings,8,VK_QUERY_RESULT_64_BIT|VK_QUERY_RESULT_WAIT_BIT)
        return (readings[1]-readings[0])*period*1e-6
    x=np.random.default_rng(550).uniform(.001,1.15,(512,512,3)).astype('f')
    raw=(x[...,0]*873).astype('<u2').tobytes()
    result=dict(device=phys.deviceName,width=w,height=h,periodNs=period)
    for name in ('spectra_tone_resident','raw_preview'):
        preview=name=='raw_preview'
        sizes=[2*n,4*n,256000,4*4541,12*n,512,256] if preview else [12*n,12*n,4*n,4*13000,1024,256,256,4*n,256,256,4*n,4*n,4*n]
        kernels=[]
        for folder in (previous,BIN):
            sys.argv=['lab',str(folder)]
            k=Kernel(name,sizes)
            for i,size in enumerate(sizes):k[i][:]=bytes(size)
            lut=np.linspace(0,1,4096)
            if preview:
                k[0][:]=raw
                put(k[3],lut)
                put(k[3],cpu.plan(),4096*4)
                put(k[2],[0,.0001],15932*4)
                push=pack('8I11fI12f',w,h,2*w,(2<<16)|32,w,h,1,(85<<16)|(2<<8),0,0,0,0,1023,100,10,8,1.5,1,1.9,0,*np.eye(3).ravel(),0,0,1)
            else:
                put(k[3],np.column_stack((lut,lut*0)))
                put(k[3],cpu.plan(),12289*4)
                push=pack('8I8f10I4f',w,h,3,0,0,0,1,0,1.,0,0,0,.01,0,0,0,*([0]*14))
            kernels.append(k)
        elapsed=[[],[]]
        for i in range(140):
            for j in [i%2,1-i%2]:
                k=kernels[j]
                if not preview:put(k[1],x)
                dt=dispatch(k,push)
                if i>=40:elapsed[j].append(dt)
        result[name]=[summary(v) for v in elapsed]
    return result
if __name__=='__main__':
    dest=Path(sys.argv[2])
    report=run(Path(sys.argv[1]))
    print(report)
    (dest/'timing.json').write_text(json.dumps(report,indent=2))
