#pragma once
#include "xr_device.hpp"
#include <studio_vr.hpp>
#include "studio_assets.hpp"
#include <algorithm>
#include <cmath>

// 星环自己的第二个合成层。删掉这个面板也可以用 VR 按钮或返回键退出。
// exit.png 是透明底图，白点、进度条和停留判定由本文件实现。
#define TRY(call) do {auto status=(call);if(status!=0){ \
    printf("Exit panel %s returned %d\n",#call,int(status));return false;}}while(0)

struct ExitPanel {
    ExitPanel()=default;
    ExitPanel(const ExitPanel&)=delete;
    ExitPanel& operator=(const ExitPanel&)=delete;
    static constexpr int W=640,H=320;
    static constexpr size_t bytes=W*H*4;
    static constexpr float distance=1.4f, scale=0.00095f;
    static constexpr float pitch=-0.349066f; // 低头 20°
    static constexpr XrDuration dwell=1500000000;
    XrSession session{};
    XrSpace local{},view{};
    XrSwapchain chain{};
    XrCompositionLayerQuad quad{XR_TYPE_COMPOSITION_LAYER_QUAD};
    VkDevice device{};
    VkQueue queue{};
    VkCommandPool pool{};
    VkCommandBuffer cmd{};
    VkFence fence{};
    VkBuffer buffer{};
    VkDeviceMemory memory{};
    uint32_t* mapped=nullptr;
    std::vector<XrSwapchainImageVulkanKHR> images;
    std::vector<uint32_t> texture;
    bool sent=false,active=false,anchored=false,armed=false,exiting=false,bgra=false;
    float yaw=0;
    XrTime since=0,last=0;
    int prevX=-2,prevY=-2,prevFill=-2;

    bool init(const XrDevice& d){
        session=d.session;
        device=d.device;
        queue=d.queue;
        local=d.space;
        XrSystemProperties sys{XR_TYPE_SYSTEM_PROPERTIES};
        TRY(xrGetSystemProperties(d.xr,d.system,&sys));
        if(sys.graphicsProperties.maxLayerCount<2)return false;
        XrReferenceSpaceCreateInfo space{XR_TYPE_REFERENCE_SPACE_CREATE_INFO};
        space.poseInReferenceSpace.orientation.w=1;
        space.referenceSpaceType=XR_REFERENCE_SPACE_TYPE_VIEW;
        TRY(xrCreateReferenceSpace(session,&space,&view));
        uint32_t count=0;
        TRY(xrEnumerateSwapchainFormats(session,0,&count,nullptr));
        std::vector<int64_t> formats(count);
        TRY(xrEnumerateSwapchainFormats(session,count,&count,formats.data()));
        XrSwapchainCreateInfo sc{XR_TYPE_SWAPCHAIN_CREATE_INFO};
        sc.width=W;sc.height=H;
        sc.sampleCount=sc.faceCount=sc.arraySize=sc.mipCount=1;
        sc.usageFlags=XR_SWAPCHAIN_USAGE_SAMPLED_BIT|XR_SWAPCHAIN_USAGE_COLOR_ATTACHMENT_BIT|
                      XR_SWAPCHAIN_USAGE_TRANSFER_DST_BIT;
        for(auto f:formats){
            if(f!=VK_FORMAT_R8G8B8A8_SRGB && f!=VK_FORMAT_R8G8B8A8_UNORM &&
               f!=VK_FORMAT_B8G8R8A8_SRGB && f!=VK_FORMAT_B8G8R8A8_UNORM)continue;
            sc.format=f;
            XrSwapchain candidate{};
            if(xrCreateSwapchain(session,&sc,&candidate)==XR_SUCCESS){chain=candidate;break;}
        }
        if(!chain)return false;
        bgra=sc.format==VK_FORMAT_B8G8R8A8_SRGB||sc.format==VK_FORMAT_B8G8R8A8_UNORM;
        static_assert(studio::exit_png_width==W && studio::exit_png_height==H);
        texture.resize(W*H);
        memcpy(texture.data(),studio::exit_png,bytes);
        if(bgra)for(auto& rgb:texture)rgb=swapRB(rgb);
        TRY(xrEnumerateSwapchainImages(chain,0,&count,nullptr));
        images.resize(count,{XR_TYPE_SWAPCHAIN_IMAGE_VULKAN_KHR});
        TRY(xrEnumerateSwapchainImages(chain,count,&count,reinterpret_cast<XrSwapchainImageBaseHeader*>(images.data())));
        VkBufferCreateInfo bc{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        bc.size=bytes;bc.usage=VK_BUFFER_USAGE_TRANSFER_SRC_BIT;
        TRY(vkCreateBuffer(device,&bc,nullptr,&buffer));
        VkMemoryRequirements req{};
        vkGetBufferMemoryRequirements(device,buffer,&req);
        VkPhysicalDeviceMemoryProperties props{};
        vkGetPhysicalDeviceMemoryProperties(d.gpu,&props);
        VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        alloc.allocationSize=req.size;
        constexpr VkMemoryPropertyFlags flags=VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT|VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        for(;alloc.memoryTypeIndex<props.memoryTypeCount;alloc.memoryTypeIndex++){
            uint32_t i=alloc.memoryTypeIndex;
            if((req.memoryTypeBits&(1u<<i)) && (props.memoryTypes[i].propertyFlags&flags)==flags)break;
        }
        if(alloc.memoryTypeIndex==props.memoryTypeCount)return false;
        TRY(vkAllocateMemory(device,&alloc,nullptr,&memory));
        TRY(vkBindBufferMemory(device,buffer,memory,0));
        TRY(vkMapMemory(device,memory,0,bytes,0,reinterpret_cast<void**>(&mapped)));
        VkCommandPoolCreateInfo pc{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        pc.queueFamilyIndex=d.family;pc.flags=VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        TRY(vkCreateCommandPool(device,&pc,nullptr,&pool));
        VkCommandBufferAllocateInfo ca{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        ca.commandPool=pool;ca.commandBufferCount=1;
        TRY(vkAllocateCommandBuffers(device,&ca,&cmd));
        VkFenceCreateInfo fc{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        TRY(vkCreateFence(device,&fc,nullptr,&fence));
        quad.space=local;
        quad.layerFlags=XR_COMPOSITION_LAYER_BLEND_TEXTURE_SOURCE_ALPHA_BIT|XR_COMPOSITION_LAYER_UNPREMULTIPLIED_ALPHA_BIT;
        quad.eyeVisibility=XR_EYE_VISIBILITY_BOTH;
        quad.subImage.swapchain=chain;
        quad.subImage.imageRect.extent={W,H};
        quad.size={W*scale,H*scale};
        printf("Exit panel ready, format=%d\n",int(sc.format));
        return true;
    }
    static uint32_t swapRB(uint32_t c){
        return (c&0xff00ff00u)|((c&255)<<16)|((c>>16)&255);
    }
    bool upload(int x,int y,int fill){
        if(x==prevX && y==prevY && fill==prevFill)return true;
        if(sent){
            TRY(vkWaitForFences(device,1,&fence,VK_TRUE,500000000));
            sent=false;
            TRY(vkResetFences(device,1,&fence));
        }
        memcpy(mapped,texture.data(),bytes);
        uint32_t mint=bgra?0xff70e5ca:0xffcae570;
        for(int j=215;j<226;j++)std::fill_n(mapped+j*W+96,fill,mint);
        if(x>=0){
            for(int j=std::max(0,y-15);j<=std::min(H-1,y+15);j++)
                for(int i=std::max(0,x-15);i<=std::min(W-1,x+15);i++){
                    int r=(i-x)*(i-x)+(j-y)*(j-y);
                    if(r<=196)mapped[j*W+i]=r<=81?0xffffffff:0xff171717;
                }
        }
        uint32_t index=0;
        TRY(xrAcquireSwapchainImage(chain,nullptr,&index));
        XrSwapchainImageWaitInfo wi{XR_TYPE_SWAPCHAIN_IMAGE_WAIT_INFO};
        wi.timeout=XR_INFINITE_DURATION;
        TRY(xrWaitSwapchainImage(chain,&wi));
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        TRY(vkBeginCommandBuffer(cmd,&begin));
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        b.image=images[index].image;b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
        b.oldLayout=VK_IMAGE_LAYOUT_UNDEFINED;b.newLayout=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        b.dstAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT,VK_PIPELINE_STAGE_TRANSFER_BIT,0,0,nullptr,0,nullptr,1,&b);
        VkBufferImageCopy copy{};
        copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};copy.imageExtent={W,H,1};
        vkCmdCopyBufferToImage(cmd,buffer,b.image,b.newLayout,1,&copy);
        b.oldLayout=b.newLayout;b.newLayout=VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL;
        b.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;b.dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT,0,0,nullptr,0,nullptr,1,&b);
        TRY(vkEndCommandBuffer(cmd));
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.commandBufferCount=1;submit.pCommandBuffers=&cmd;
        TRY(vkQueueSubmit(queue,1,&submit,fence));
        sent=true;
        TRY(xrReleaseSwapchainImage(chain,nullptr));
        prevX=x;prevY=y;prevFill=fill;
        return true;
    }
    bool update(XrTime time,const StudioVrContext* host){
        XrSpaceLocation loc{XR_TYPE_SPACE_LOCATION};
        constexpr auto valid=XR_SPACE_LOCATION_ORIENTATION_VALID_BIT|XR_SPACE_LOCATION_POSITION_VALID_BIT;
        if(xrLocateSpace(view,local,time,&loc)!=XR_SUCCESS || (loc.locationFlags&valid)!=valid){
            since=0;armed=false;return false;
        }
        const auto& q=loc.pose.orientation;
        const auto& p=loc.pose.position;
        // Head-forward vector, projected onto a level, yaw-anchored panel.
        float fx=-2*(q.x*q.z+q.y*q.w),fy=2*(q.x*q.w-q.y*q.z),fz=2*(q.x*q.x+q.y*q.y)-1;
        float heading=atan2f(-fx,-fz);
        if(!anchored || (fabsf(fy)<.9f && cosf(heading-yaw)<.7071f)){
            anchored=true;yaw=heading;armed=false;since=0;
        }
        float sy=sinf(yaw),cy=cosf(yaw),sp=sinf(pitch),cp=cosf(pitch);
        quad.pose.position={p.x-sy*cp*distance,p.y+sp*distance,p.z-cy*cp*distance};
        float hx=sinf(pitch/2),hw=cosf(pitch/2),hy=sinf(yaw/2),cw=cosf(yaw/2);
        quad.pose.orientation={hx*cw,hw*hy,-hx*hy,hw*cw};
        float forward=-fx*sy-fz*cy;
        float dz=cp*forward+sp*fy;
        float ratio=distance/(scale*std::max(.1f,dz));
        int x=W/2+int((cy*fx-sy*fz)*ratio);
        int y=H/2-int((cp*fy-sp*forward)*ratio);
        // Arm only after looking away, and cancel rather than counting a tracking gap.
        if(!last || time<=last || time-last>200000000){since=0;armed=false;}
        last=time;
        if(dz<.1f || x<26 || x>614 || y<54 || y>266)armed=true;
        bool hit=armed && dz>.1f && x>=48 && x<=592 && y>=80 && y<=240;
        if(!hit)since=0;
        else if(!since)since=time;
        XrDuration duration=since?time-since:0;
        int fill=int(448*std::min(duration,dwell)/dwell);
        if(dz<.1f || x<0 || x>=W || y<0 || y>=H)x=y=-1;
        if(!upload(x,y,fill)){active=false;return false;}
        if(duration>=dwell&&!exiting){
            exiting=true;
            printf("Exit panel activated by head dwell\n");
            host->request_exit();
        }
        return true;
    }
    ~ExitPanel(){
        if(sent)vkWaitForFences(device,1,&fence,VK_TRUE,UINT64_MAX);
        if(mapped)vkUnmapMemory(device,memory);
        if(fence)vkDestroyFence(device,fence,nullptr);
        if(pool)vkDestroyCommandPool(device,pool,nullptr);
        if(buffer)vkDestroyBuffer(device,buffer,nullptr);
        if(memory)vkFreeMemory(device,memory,nullptr);
        if(chain)xrDestroySwapchain(chain);
        if(view)xrDestroySpace(view);
    }
};
#undef TRY
