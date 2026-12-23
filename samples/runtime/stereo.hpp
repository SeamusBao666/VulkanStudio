#pragma once
// Test extension of the editable OpenXR project. See RuntimeChecks.stereoProject.
// Read each acquired application image before release; never sample a compositor surface.
#include "video.hpp"
#include "picture.hpp"
#include <thread>

struct EyeCopy {
    VkDevice device{};
    VkBuffer buffer{};
    VkDeviceMemory memory{};
    VkCommandPool pool{};
    VkCommandBuffer cmd{};
    VkQueue queue{};
    VkExtent2D extent{};
    std::vector<VkImage> images;
    bool bgra{};
    uint32_t* pixels{};
    void init(XrDevice& d, Scene& scene, const std::vector<VkImage>& handles) {
        device=d.device;
        queue=d.queue;
        images=handles;
        extent=scene.extent;
        bgra=scene.format==VK_FORMAT_B8G8R8A8_SRGB||scene.format==VK_FORMAT_B8G8R8A8_UNORM;
        VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        bi.size=extent.width*extent.height*4ull;
        bi.usage=VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        VK(vkCreateBuffer(device,&bi,nullptr,&buffer));
        VkMemoryRequirements req{};
        vkGetBufferMemoryRequirements(device,buffer,&req);
        VkPhysicalDeviceMemoryProperties props{};
        vkGetPhysicalDeviceMemoryProperties(d.gpu,&props);
        VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        ai.allocationSize=req.size;
        auto& type=ai.memoryTypeIndex;
        constexpr auto flags=VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        while (type<props.memoryTypeCount && (!(req.memoryTypeBits & (1u<<type)) ||
               (props.memoryTypes[type].propertyFlags & flags)!=flags)) ++type;
        if (type==props.memoryTypeCount) throw 1;
        VK(vkAllocateMemory(device,&ai,nullptr,&memory));
        VK(vkBindBufferMemory(device,buffer,memory,0));
        void* ptr=nullptr;
        VK(vkMapMemory(device,memory,0,bi.size,0,&ptr));
        pixels=static_cast<uint32_t*>(ptr);
        VkCommandPoolCreateInfo pi{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        pi.queueFamilyIndex=d.family;
        VK(vkCreateCommandPool(device,&pi,nullptr,&pool));
        VkCommandBufferAllocateInfo ci{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        ci.commandPool=pool;
        ci.commandBufferCount=1;
        VK(vkAllocateCommandBuffers(device,&ci,&cmd));
    }
    void read(uint32_t index,Frame& sbs,int eye) {
        VK(vkResetCommandPool(device,pool,0));
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        VK(vkBeginCommandBuffer(cmd,&begin));
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        b.image=images.at(index);
        b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        b.oldLayout=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        b.newLayout=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        b.srcAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        b.dstAccessMask=VK_ACCESS_TRANSFER_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,
            0,0,nullptr,0,nullptr,1,&b);
        VkBufferImageCopy copy{};
        copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        copy.imageExtent={extent.width,extent.height,1};
        vkCmdCopyImageToBuffer(cmd,b.image,b.newLayout,buffer,1,&copy);
        std::swap(b.oldLayout,b.newLayout);
        std::swap(b.srcAccessMask,b.dstAccessMask);
        VkMemoryBarrier host{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        host.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        host.dstAccessMask=VK_ACCESS_HOST_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,
            VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT|VK_PIPELINE_STAGE_HOST_BIT,0,1,&host,0,nullptr,1,&b);
        VK(vkEndCommandBuffer(cmd));
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.commandBufferCount=1;
        submit.pCommandBuffers=&cmd;
        VK(vkQueueSubmit(queue,1,&submit,VK_NULL_HANDLE));
        VK(vkQueueWaitIdle(queue));
        for(int y=0;y<H;y++)for(int x=0;x<W/2;x++){
            uint32_t v=pixels[(y*extent.height/H)*extent.width+x*extent.width/(W/2)];
            if(bgra)v=(v&0xff00ff00u)|((v>>16)&255)|((v&255)<<16);
            sbs[y*W+x+eye*(W/2)]=v;
        }
    }
    ~EyeCopy(){
        if(!device)return;
        vkDeviceWaitIdle(device);
        if(pixels)vkUnmapMemory(device,memory);
        vkDestroyBuffer(device,buffer,nullptr);
        vkFreeMemory(device,memory,nullptr);
        vkDestroyCommandPool(device,pool,nullptr);
    }
};

struct StereoClip {
    std::vector<Frame> clip;
    Frame image=Frame(W*H);
    XrTime next=0;
    std::thread worker;
    std::atomic<bool> encoded{false};
    bool sample(XrTime time)const{return clip.size()<frames&&time>=next;}
    void submitted(XrTime time){
        if(encoded.exchange(false))std::puts("xrEndFrame OK after recording");
        if(!sample(time))return;
        next=time+1000000000LL/fps;
        clip.push_back(image);
        if(clip.size()==frames)worker=std::thread([this]{
            try{
                png(clip.front());
                Encoder{}.encode("stereo.mp4",[this](int t, Frame& dst){dst=clip[t];});
                std::puts("SBS complete");
                encoded=true;
            }catch(const std::exception& e){std::fprintf(stderr,"SBS: %s\n",e.what());}
        });
    }
    ~StereoClip(){if(worker.joinable())worker.join();}
};
