"""Numerical tests for production SPIR-V. pip install vulkan, pass compiled shader folder."""
from vulkan import *
from pathlib import Path
from struct import pack,unpack_from,pack_into
from array import array
import math,sys,time,statistics

instance=vkCreateInstance(VkInstanceCreateInfo(),None)
devices=vkEnumeratePhysicalDevices(instance)
gpu=devices[len(devices)-1]
print(vkGetPhysicalDeviceProperties(gpu).deviceName)
family=next(i for i,f in enumerate(vkGetPhysicalDeviceQueueFamilyProperties(gpu)) if f.queueFlags & VK_QUEUE_COMPUTE_BIT)
dev=vkCreateDevice(gpu,VkDeviceCreateInfo(pQueueCreateInfos=[VkDeviceQueueCreateInfo(queueFamilyIndex=family,pQueuePriorities=[1.0])]),None)
queue=vkGetDeviceQueue(dev,family,0)
pool=vkCreateCommandPool(dev,VkCommandPoolCreateInfo(queueFamilyIndex=family,flags=2),None)
cmd=vkAllocateCommandBuffers(dev,VkCommandBufferAllocateInfo(commandPool=pool,level=0,commandBufferCount=1))[0]
storage=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER
compute=VK_SHADER_STAGE_COMPUTE_BIT
dp=vkCreateDescriptorPool(dev,VkDescriptorPoolCreateInfo(maxSets=8,pPoolSizes=[VkDescriptorPoolSize(type=storage,descriptorCount=64)]),None)
def buffer(n):
    b=vkCreateBuffer(dev,VkBufferCreateInfo(size=n,usage=VK_BUFFER_USAGE_STORAGE_BUFFER_BIT),None)
    r=vkGetBufferMemoryRequirements(dev,b)
    props=vkGetPhysicalDeviceMemoryProperties(gpu)
    i=next(i for i in range(props.memoryTypeCount) if (r.memoryTypeBits>>i)&1 and props.memoryTypes[i].propertyFlags&6==6)
    mem=vkAllocateMemory(dev,VkMemoryAllocateInfo(allocationSize=r.size,memoryTypeIndex=i),None)
    vkBindBufferMemory(dev,b,mem,0)
    return b,mem,vkMapMemory(dev,mem,0,n,0)
class Kernel:
    def __init__(self,name,sizes,specialize=False):
        code=(Path(sys.argv[1])/(name+'.spv')).read_bytes()
        module=vkCreateShaderModule(dev,VkShaderModuleCreateInfo(codeSize=len(code),pCode=code),None)
        bindings=[VkDescriptorSetLayoutBinding(binding=i,descriptorType=storage,descriptorCount=1,stageFlags=compute) for i in range(len(sizes))]
        sl=vkCreateDescriptorSetLayout(dev,VkDescriptorSetLayoutCreateInfo(pBindings=bindings),None)
        self.layout=vkCreatePipelineLayout(dev,VkPipelineLayoutCreateInfo(pSetLayouts=[sl],pPushConstantRanges=[VkPushConstantRange(stageFlags=compute,size=128)]),None)
        flag=ffi.new("uint32_t *",1)
        spec=VkSpecializationInfo(pMapEntries=[VkSpecializationMapEntry(constantID=0,offset=0,size=4)],
                                    dataSize=4,pData=flag) if specialize else None
        stage=VkPipelineShaderStageCreateInfo(stage=compute,module=module,pName='main',pSpecializationInfo=spec)
        self.pipe=vkCreateComputePipelines(dev,VK_NULL_HANDLE,1,[VkComputePipelineCreateInfo(stage=stage,layout=self.layout)],None)[0]
        self.ds=vkAllocateDescriptorSets(dev,VkDescriptorSetAllocateInfo(descriptorPool=dp,pSetLayouts=[sl]))[0]
        self.buffers=[buffer(n) for n in sizes]
        for i,(b,mem,data) in enumerate(self.buffers):
            info=VkDescriptorBufferInfo(buffer=b,range=sizes[i])
            vkUpdateDescriptorSets(dev,1,[VkWriteDescriptorSet(dstSet=self.ds,dstBinding=i,descriptorType=storage,pBufferInfo=[info])],0,None)
    def __getitem__(self,i):return self.buffers[i][2]
    def run(self,push,x,y=1):
        vkResetCommandBuffer(cmd,0)
        vkBeginCommandBuffer(cmd,VkCommandBufferBeginInfo())
        barrier=VkMemoryBarrier(srcAccessMask=VK_ACCESS_SHADER_WRITE_BIT|VK_ACCESS_HOST_WRITE_BIT,
                                dstAccessMask=VK_ACCESS_SHADER_READ_BIT|VK_ACCESS_SHADER_WRITE_BIT)
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT|VK_PIPELINE_STAGE_HOST_BIT,
                             VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,0,1,[barrier],0,None,0,None)
        vkCmdBindPipeline(cmd,1,self.pipe)
        vkCmdBindDescriptorSets(cmd,1,self.layout,0,1,[self.ds],0,None)
        vkCmdPushConstants(cmd,self.layout,compute,0,len(push),ffi.from_buffer(push))
        vkCmdDispatch(cmd,x,y,1)
        barrier=VkMemoryBarrier(srcAccessMask=VK_ACCESS_SHADER_WRITE_BIT,dstAccessMask=VK_ACCESS_HOST_READ_BIT)
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
                             0,1,[barrier],0,None,0,None)
        vkEndCommandBuffer(cmd)
        vkQueueSubmit(queue,1,[VkSubmitInfo(pCommandBuffers=[cmd])],VK_NULL_HANDLE)
        vkQueueWaitIdle(queue)

def close(x,y):
    assert math.isfinite(x) and math.isclose(x,y,rel_tol=3e-5,abs_tol=1e-8),(x,y)
def alignment():
    w,h=512,384
    k=Kernel("raw_multiframe_alignment",[2*w*h]*2+[81*48,48])
    old=Kernel("old",[2*w*h]*2+[81*16,16]) if (Path(sys.argv[1])/"old.spv").exists() else None
    prior=[]
    hits=0
    blacks=[64,77,100,150]
    time_ms=[]
    for ch in range(4):
        for frame in range(2):
            def value(x,y):
                site=x%2+2*(y%2)
                xx=x+4*frame
                yy=y-2*frame
                t=(math.sin(.001*xx**2+.41*yy)+math.cos(.0017*yy**2+.21*xx)) if site==ch else 0
                return round(blacks[site]+(4095-blacks[site])*(.3+.11*t)*(1+.22*frame))
            k[frame][:]=array("H",(value(x,y) for y in range(h) for x in range(w))).tobytes()
        for step in (16,32,64):
            for sign in [1,-1]:
                start=time.perf_counter()
                for mode in [0,1]:
                    push=pack('10I5fI8f',w,h,0,0,8,2,step,9,9,8,4095,*blacks,mode,*([.0001]*4+[.00001]*4))
                    k.run(push,81 if not mode else 1)
                time_ms.append(1000*(time.perf_counter()-start))
                r=unpack_from("12f",k[3])
                assert r[:2]==(4*sign,-2*sign) and r[2]>.99 and r[4+ch]>=64,r
                if old:
                    old[0][:]=k[0][:]
                    old[1][:]=k[1][:]
                    t=time.perf_counter()
                    for mode in [0,1]:
                        old.run(pack('10I5fI',w,h,0,0,8,2,step,9,9,8,4095,*blacks,mode),81 if not mode else 1)
                    prior.append(1000*(time.perf_counter()-t))
                    dx,dy,score,_=unpack_from("4f",old[3])
                    hits+=int((dx,dy)==(4*sign,-2*sign) and score>.99)
                first=k[0][:]
                k[0][:]=k[1][:]
                k[1][:]=first
    if old:print("baseline matches",hits,"of 24, median ms",statistics.median(prior))
    # Shifted dark texture, spatial noise and a clipped light.
    import random
    rnd=random.Random(606)
    for f in range(2):
        def low(x,y):
            site=x%2+2*(y%2)
            if x<80:return 4095
            z=.04+.022*math.sin((x+4*f)*.31+(y-2*f)**2*.002)+rnd.gauss(0,.001)
            return round(blacks[site]+z*(4095-blacks[site]))
        k[f][:]=array("H",(low(x,y) for y in range(h) for x in range(w))).tobytes()
    for mode in [0,1]:
        k.run(pack('10I5fI8f',w,h,0,0,8,2,16,9,9,8,4095,*blacks,mode,*([.00001]*4+[.000001]*4)),81 if not mode else 1)
    r=unpack_from("12f",k[3])
    assert r[:2]==(4,-2) and r[8]>0,r
    print("24 translations matched, median ms including two synchronized submissions",statistics.median(time_ms))
def fusion():
    w,h=130,99
    n=w*h
    cells=((w+31)//32)*((h+31)//32)
    k=Kernel("raw_multiframe_fusion",[2*n,2*n,4*n,4*n,4,4,4,192,2*n,cells*80+64,34*4])
    k[0][:]=pack("H",1300)*n
    for pattern in range(4):
        for weights in [[],[1],[1]*3,[1]*7,[.3,.7,0]]:
            params=bytearray(192)
            pack_into('12I',params,0,w,h,0,0,pattern,0,0,0,0,32,5,4)
            pack_into('f',params,52,4095)
            pack_into('4f',params,112,.001,.002,.003,.004)
            k[7][:]=params
            k[9][:]=b'Z'*len(k[9])
            k[10][:]=bytes(len(k[10]))
            k.run(pack('I',0),9,7)
            k[1][:]=k[0][:]
            for weight in weights:
                pack_into('f',params,56,weight)
                k[7][:]=params
                k.run(pack('I',1),9,7)
            k.run(pack('I',3),1,1)
            assert k[9][cells*80:]==b'Z'*64
            for i in range(cells):
                x=min(w-1,32*(i%5)+(i%5)%2)
                y=min(h-1,32*(i//5)+(i//5)%2)
                ch=(x%2+2*(y%2))^pattern
                a,b,c,d,v,q,amp,rho=unpack_from("8f",k[9],i*80)
                total=1+sum(weights)
                sq=1+sum(t*t for t in weights)
                close(b*b/c,total**2/sq)
                close(q/b**2,.001*(ch+1)*sq/total**2)
                close(d,sum(t>0 for t in weights))
                close(v,.001*(ch+1))
    # Spatial rejection on one side and one channel, no accepted
    # contribution outside the true gates. Compare with a dense oracle.
    pack_into('f',params,56,1.)
    k[7][:]=params
    k[1][:]=array('H',(4095 if x<64 or (x%2+2*(y%2))==0 else 1300 for y in range(h) for x in range(w))).tobytes()
    k.run(pack('I',0),9,7)
    k.run(pack('I',1),9,7)
    times=[]
    for i in range(20):
        t=time.perf_counter()
        k.run(pack('I',3),1,1)
        times.append(1000*(time.perf_counter()-t))
    for i in range(cells):
        x=min(w-1,32*(i%5)+(i%5)%2)
        y=min(h-1,32*(i//5)+(i//5)%2)
        close(unpack_from('f',k[9],80*i+12)[0],float(x>=64 and (x%2+2*(y%2))!=0))
    print("small fusion stats dispatch median ms",statistics.median(times))
    print("fusion moments, channel variances, anchor only and guard bytes OK")
def scene():
    w,h=512,384
    data=array("f",(.1*(1+x%2+2*(y%2)) for y in range(h) for x in range(w))).tobytes()
    for name in ['neural_remaining_lsc','spectra_raw_finalize']:
        k=Kernel(name,[len(data)]*5)
        k[1][:]=data
        for stride in [15,16,32,64]:
            nx=((w-9)//stride+1)&~1
            ny=((h-9)//stride+1)&~1
            params=[w,h,0,0,0,0,0,0,1,nx,ny,stride] if name.startswith('neural') else [w,h,0,0,0,0,2,stride,stride,nx,ny]
            k.run(pack('32I',*(params+[0]*(32-len(params)))),(nx+15)//16,(ny+15)//16)
            counts=[0]*4
            for i in range(nx*ny):
                z,gradient=unpack_from('ff',k[3 if name.startswith('neural') else 2],16*i)
                counts[round(z*10)-1]+=1
                close(gradient,0)
            assert counts==[nx*ny//4]*4,counts
        # Independent CPU interpretation of the strata and same-site derivative.
        values=array("f",(.35+.1*math.sin(x*.72)+.08*math.cos(y*.45) for y in range(h) for x in range(w)))
        k[1][:]=values.tobytes()
        k.run(pack('32I',*(params+[0]*(32-len(params)))),(nx+15)//16,(ny+15)//16)
        def coord(i,n,d,bits):
            cells=(d-8)//2
            start=(i//2)*cells//(n//2)
            stop=(i//2+1)*cells//(n//2)
            return 4+2*(start+bits%(stop-start))+i%2
        for j in range(ny):
            for i in range(nx):
                seed=((i//2)*0x9e3779b9^(j//2)*0x85ebca6b)&0xffffffff
                seed=((seed^(seed>>16))*0x7feb352d)&0xffffffff
                seed^=seed>>15
                x,y=coord(i,nx,w,seed),coord(j,ny,h,seed>>16)
                t=y*w+x
                z,g=unpack_from("ff",k[3 if name.startswith('neural') else 2],16*(j*nx+i))
                close(z,values[t])
                close(g,max(abs(values[t+2]-values[t-2]),abs(values[t+2*w]-values[t-2*w]))/2)
        print(name,'equal coverage and CPU gradient agreement')
if __name__=='__main__':
    alignment()
    fusion()
    scene()
    print("PASS")

