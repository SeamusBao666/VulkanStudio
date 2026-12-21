#define VK_USE_PLATFORM_ANDROID_KHR
#include <android/native_window.h>
#include <vulkan/vulkan.h>
#include "studio_input.hpp"
#include "studio_assets.hpp"
#include "music.hpp"
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>

// All art is drawn here as colored triangles. No file, network or JNI access.
namespace {
void check(VkResult r,const char* what) {
    if(r!=VK_SUCCESS) throw std::runtime_error(std::string(what)+": "+std::to_string(r));
}
struct Vertex { float x,y,r,g,b; };
struct RGB { float r,g,b; };
RGB rgb(uint32_t c) { return {float(c>>16&255)/255,float(c>>8&255)/255,float(c&255)/255}; }

class Renderer {
public:
    VkInstance instance=VK_NULL_HANDLE;
    VkSurfaceKHR surface=VK_NULL_HANDLE;
    VkPhysicalDevice gpu=VK_NULL_HANDLE;
    VkDevice device=VK_NULL_HANDLE;
    VkQueue queue=VK_NULL_HANDLE;
    uint32_t family=0;
    VkSwapchainKHR swap=VK_NULL_HANDLE;
    VkExtent2D extent{};
    VkFormat format=VK_FORMAT_UNDEFINED;
    VkRenderPass pass=VK_NULL_HANDLE;
    VkPipelineLayout layout=VK_NULL_HANDLE;
    VkPipeline pipeline=VK_NULL_HANDLE;
    VkCommandPool pool=VK_NULL_HANDLE;
    VkCommandBuffer command=VK_NULL_HANDLE;
    VkSemaphore acquired=VK_NULL_HANDLE;
    VkFence fence=VK_NULL_HANDLE;
    VkBuffer buffer=VK_NULL_HANDLE;
    VkDeviceMemory memory=VK_NULL_HANDLE;
    void* mapped=nullptr;
    bool coherent=false,dirty=true,firstFrame=true;
    std::vector<VkImage> images;
    std::vector<VkImageView> views;
    std::vector<VkFramebuffer> frames;
    std::vector<VkSemaphore> rendered;
    static constexpr VkDeviceSize capacity=2*1024*1024;

    void init(ANativeWindow* window) {
        auto versionFn=reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
            vkGetInstanceProcAddr(VK_NULL_HANDLE,"vkEnumerateInstanceVersion"));
        uint32_t version=VK_API_VERSION_1_0;
        if(versionFn) check(versionFn(&version),"instance version");
        if(version<VK_API_VERSION_1_1) throw std::runtime_error("Vulkan 1.1 is required");
        uint32_t n=0;
        check(vkEnumerateInstanceExtensionProperties(nullptr,&n,nullptr),"instance extensions");
        std::vector<VkExtensionProperties> extensions(n);
        check(vkEnumerateInstanceExtensionProperties(nullptr,&n,extensions.data()),"instance extensions");
        const char* required[]={VK_KHR_SURFACE_EXTENSION_NAME,VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
        for(auto name:required) {
            bool found=false;
            for(auto& e:extensions) if(!std::strcmp(e.extensionName,name)) found=true;
            if(!found) throw std::runtime_error(std::string("Missing extension ")+name);
        }
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName="Super Mario First Stage"; app.applicationVersion=1;
        app.pEngineName="Direct Vulkan"; app.apiVersion=VK_API_VERSION_1_1;
        VkInstanceCreateInfo ci{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        ci.pApplicationInfo=&app; ci.enabledExtensionCount=2; ci.ppEnabledExtensionNames=required;
        check(vkCreateInstance(&ci,nullptr,&instance),"create instance");
        VkAndroidSurfaceCreateInfoKHR sci{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};
        sci.window=window;
        check(vkCreateAndroidSurfaceKHR(instance,&sci,nullptr,&surface),"Android surface");
        check(vkEnumeratePhysicalDevices(instance,&n,nullptr),"physical devices");
        std::vector<VkPhysicalDevice> devices(n);
        check(vkEnumeratePhysicalDevices(instance,&n,devices.data()),"physical devices");
        for(auto candidate:devices) {
            VkPhysicalDeviceProperties props{};
            vkGetPhysicalDeviceProperties(candidate,&props);
            if(props.apiVersion<VK_API_VERSION_1_1) continue;
            uint32_t count=0;
            check(vkEnumerateDeviceExtensionProperties(candidate,nullptr,&count,nullptr),"device extensions");
            std::vector<VkExtensionProperties> ex(count);
            check(vkEnumerateDeviceExtensionProperties(candidate,nullptr,&count,ex.data()),"device extensions");
            bool supported=false;
            for(auto& e:ex) if(!std::strcmp(e.extensionName,VK_KHR_SWAPCHAIN_EXTENSION_NAME)) supported=true;
            if(!supported) continue;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate,&count,nullptr);
            std::vector<VkQueueFamilyProperties> qs(count);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate,&count,qs.data());
            for(uint32_t i=0;i<count;i++) {
                VkBool32 present=VK_FALSE;
                check(vkGetPhysicalDeviceSurfaceSupportKHR(candidate,i,surface,&present),"surface support");
                if(qs[i].queueCount && (qs[i].queueFlags&VK_QUEUE_GRAPHICS_BIT) && present) {
                    gpu=candidate; family=i; break;
                }
            }
            if(gpu) break;
        }
        if(!gpu) throw std::runtime_error("No Vulkan 1.1 graphics/present device");
        float priority=1;
        VkDeviceQueueCreateInfo qi{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        qi.queueFamilyIndex=family; qi.queueCount=1; qi.pQueuePriorities=&priority;
        const char* swapExtension=VK_KHR_SWAPCHAIN_EXTENSION_NAME;
        VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        di.queueCreateInfoCount=1; di.pQueueCreateInfos=&qi;
        di.enabledExtensionCount=1; di.ppEnabledExtensionNames=&swapExtension;
        // No optional features are required by these shaders.
        check(vkCreateDevice(gpu,&di,nullptr,&device),"create device");
        vkGetDeviceQueue(device,family,0,&queue);
        VkCommandPoolCreateInfo pc{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        pc.flags=VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT; pc.queueFamilyIndex=family;
        check(vkCreateCommandPool(device,&pc,nullptr,&pool),"command pool");
        VkCommandBufferAllocateInfo ca{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        ca.commandPool=pool; ca.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY; ca.commandBufferCount=1;
        check(vkAllocateCommandBuffers(device,&ca,&command),"command buffer");
        VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        check(vkCreateSemaphore(device,&sem,nullptr,&acquired),"acquire semaphore");
        VkFenceCreateInfo fc{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        fc.flags=VK_FENCE_CREATE_SIGNALED_BIT;
        check(vkCreateFence(device,&fc,nullptr,&fence),"frame fence");
        VkBufferCreateInfo bc{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        bc.size=capacity; bc.usage=VK_BUFFER_USAGE_VERTEX_BUFFER_BIT; bc.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
        check(vkCreateBuffer(device,&bc,nullptr,&buffer),"vertex buffer");
        VkMemoryRequirements mr{};
        vkGetBufferMemoryRequirements(device,buffer,&mr);
        VkPhysicalDeviceMemoryProperties mp{};
        vkGetPhysicalDeviceMemoryProperties(gpu,&mp);
        int selected=-1;
        for(uint32_t i=0;i<mp.memoryTypeCount;i++) {
            auto flags=mp.memoryTypes[i].propertyFlags;
            if((mr.memoryTypeBits&(1u<<i)) && (flags&VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT)) {
                if(selected<0) selected=int(i);
                if(flags&VK_MEMORY_PROPERTY_HOST_COHERENT_BIT) { selected=int(i); break; }
            }
        }
        if(selected<0) throw std::runtime_error("No host-visible vertex memory");
        coherent=(mp.memoryTypes[selected].propertyFlags&VK_MEMORY_PROPERTY_HOST_COHERENT_BIT)!=0;
        VkMemoryAllocateInfo ma{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        ma.allocationSize=mr.size; ma.memoryTypeIndex=uint32_t(selected);
        check(vkAllocateMemory(device,&ma,nullptr,&memory),"vertex memory");
        check(vkBindBufferMemory(device,buffer,memory,0),"bind vertex memory");
        check(vkMapMemory(device,memory,0,VK_WHOLE_SIZE,0,&mapped),"map vertex memory");
    }
    void dropSwap() {
        for(auto f:frames) vkDestroyFramebuffer(device,f,nullptr);
        frames.clear();
        if(pipeline) vkDestroyPipeline(device,pipeline,nullptr);
        if(layout) vkDestroyPipelineLayout(device,layout,nullptr);
        if(pass) vkDestroyRenderPass(device,pass,nullptr);
        pipeline=VK_NULL_HANDLE; layout=VK_NULL_HANDLE; pass=VK_NULL_HANDLE;
        for(auto v:views) vkDestroyImageView(device,v,nullptr);
        views.clear();
        for(auto s:rendered) vkDestroySemaphore(device,s,nullptr);
        rendered.clear(); images.clear();
        if(swap) vkDestroySwapchainKHR(device,swap,nullptr);
        swap=VK_NULL_HANDLE;
    }
    VkShaderModule shader(const uint32_t* data,size_t bytes) {
        VkShaderModuleCreateInfo ci{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        ci.codeSize=bytes; ci.pCode=data;
        VkShaderModule result=VK_NULL_HANDLE;
        check(vkCreateShaderModule(device,&ci,nullptr,&result),"shader module");
        return result;
    }
    bool rebuild(uint32_t width,uint32_t height) {
        if(!width||!height) return false;
        check(vkDeviceWaitIdle(device),"wait before resize");
        dropSwap();
        VkSurfaceCapabilitiesKHR caps{};
        check(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu,surface,&caps),"surface capabilities");
        if(!(caps.supportedUsageFlags&VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT))
            throw std::runtime_error("Surface cannot be a color attachment");
        extent=caps.currentExtent;
        if(extent.width==UINT32_MAX) {
            extent.width=std::clamp(width,caps.minImageExtent.width,caps.maxImageExtent.width);
            extent.height=std::clamp(height,caps.minImageExtent.height,caps.maxImageExtent.height);
        }
        if(!extent.width||!extent.height) return false;
        uint32_t n=0;
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu,surface,&n,nullptr),"surface formats");
        if(!n) throw std::runtime_error("No surface formats");
        std::vector<VkSurfaceFormatKHR> formats(n);
        check(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu,surface,&n,formats.data()),"surface formats");
        auto chosen=formats[0];
        if(n==1 && chosen.format==VK_FORMAT_UNDEFINED) chosen.format=VK_FORMAT_R8G8B8A8_UNORM;
        for(auto f:formats) if((f.format==VK_FORMAT_R8G8B8A8_UNORM || f.format==VK_FORMAT_B8G8R8A8_UNORM)
            && f.colorSpace==VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) { chosen=f; break; }
        format=chosen.format;
        uint32_t count=caps.minImageCount+1;
        if(caps.maxImageCount) count=std::min(count,caps.maxImageCount);
        VkCompositeAlphaFlagBitsKHR alpha=VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR;
        for(auto a:{VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR,VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR,
                    VK_COMPOSITE_ALPHA_PRE_MULTIPLIED_BIT_KHR,VK_COMPOSITE_ALPHA_POST_MULTIPLIED_BIT_KHR})
            if(caps.supportedCompositeAlpha&a) { alpha=a; break; }
        VkSwapchainCreateInfoKHR sc{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
        sc.surface=surface; sc.minImageCount=count; sc.imageFormat=format; sc.imageColorSpace=chosen.colorSpace;
        sc.imageExtent=extent; sc.imageArrayLayers=1; sc.imageUsage=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        sc.imageSharingMode=VK_SHARING_MODE_EXCLUSIVE; sc.preTransform=caps.currentTransform;
        sc.compositeAlpha=alpha; sc.presentMode=VK_PRESENT_MODE_FIFO_KHR; sc.clipped=VK_TRUE;
        check(vkCreateSwapchainKHR(device,&sc,nullptr,&swap),"swapchain");
        check(vkGetSwapchainImagesKHR(device,swap,&n,nullptr),"swapchain images");
        images.resize(n);
        check(vkGetSwapchainImagesKHR(device,swap,&n,images.data()),"swapchain images");
        for(auto image:images) {
            VkImageViewCreateInfo vi{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
            vi.image=image; vi.viewType=VK_IMAGE_VIEW_TYPE_2D; vi.format=format;
            vi.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,0,1,0,1};
            VkImageView v=VK_NULL_HANDLE;
            check(vkCreateImageView(device,&vi,nullptr,&v),"image view"); views.push_back(v);
            VkSemaphoreCreateInfo si{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            VkSemaphore s=VK_NULL_HANDLE;
            check(vkCreateSemaphore(device,&si,nullptr,&s),"present semaphore"); rendered.push_back(s);
        }
        VkAttachmentDescription attachment{};
        attachment.format=format; attachment.samples=VK_SAMPLE_COUNT_1_BIT;
        attachment.loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR; attachment.storeOp=VK_ATTACHMENT_STORE_OP_STORE;
        attachment.stencilLoadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        attachment.stencilStoreOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;
        attachment.initialLayout=VK_IMAGE_LAYOUT_UNDEFINED; attachment.finalLayout=VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        VkAttachmentReference reference{0,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        VkSubpassDescription sub{};
        sub.pipelineBindPoint=VK_PIPELINE_BIND_POINT_GRAPHICS; sub.colorAttachmentCount=1; sub.pColorAttachments=&reference;
        VkSubpassDependency dep{};
        dep.srcSubpass=VK_SUBPASS_EXTERNAL; dep.dstSubpass=0;
        dep.srcStageMask=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        dep.dstStageMask=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        dep.dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        VkRenderPassCreateInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
        rp.attachmentCount=1; rp.pAttachments=&attachment; rp.subpassCount=1; rp.pSubpasses=&sub;
        rp.dependencyCount=1; rp.pDependencies=&dep;
        check(vkCreateRenderPass(device,&rp,nullptr,&pass),"render pass");
        for(auto view:views) {
            VkFramebufferCreateInfo fi{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
            fi.renderPass=pass; fi.attachmentCount=1; fi.pAttachments=&view;
            fi.width=extent.width; fi.height=extent.height; fi.layers=1;
            VkFramebuffer f=VK_NULL_HANDLE;
            check(vkCreateFramebuffer(device,&fi,nullptr,&f),"framebuffer"); frames.push_back(f);
        }
        VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        check(vkCreatePipelineLayout(device,&li,nullptr,&layout),"pipeline layout");
        VkShaderModule vs=VK_NULL_HANDLE,fs=VK_NULL_HANDLE;
        try {
            vs=shader(studio::main_vert,sizeof(studio::main_vert));
            fs=shader(studio::main_frag,sizeof(studio::main_frag));
            VkPipelineShaderStageCreateInfo stages[2]{};
            for(auto& s:stages) { s.sType=VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO; s.pName="main"; }
            stages[0].stage=VK_SHADER_STAGE_VERTEX_BIT; stages[0].module=vs;
            stages[1].stage=VK_SHADER_STAGE_FRAGMENT_BIT; stages[1].module=fs;
            VkVertexInputBindingDescription binding{0,sizeof(Vertex),VK_VERTEX_INPUT_RATE_VERTEX};
            VkVertexInputAttributeDescription attrs[]={{0,0,VK_FORMAT_R32G32_SFLOAT,0},
                {1,0,VK_FORMAT_R32G32B32_SFLOAT,2*sizeof(float)}};
            VkPipelineVertexInputStateCreateInfo vertex{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
            vertex.vertexBindingDescriptionCount=1; vertex.pVertexBindingDescriptions=&binding;
            vertex.vertexAttributeDescriptionCount=2; vertex.pVertexAttributeDescriptions=attrs;
            VkPipelineInputAssemblyStateCreateInfo ia{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
            ia.topology=VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
            VkPipelineViewportStateCreateInfo vp{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
            vp.viewportCount=1; vp.scissorCount=1;
            VkPipelineRasterizationStateCreateInfo raster{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
            raster.polygonMode=VK_POLYGON_MODE_FILL; raster.cullMode=VK_CULL_MODE_NONE;
            raster.frontFace=VK_FRONT_FACE_COUNTER_CLOCKWISE; raster.lineWidth=1;
            VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
            ms.rasterizationSamples=VK_SAMPLE_COUNT_1_BIT;
            VkPipelineColorBlendAttachmentState blend{}; blend.colorWriteMask=15;
            VkPipelineColorBlendStateCreateInfo cb{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};
            cb.attachmentCount=1; cb.pAttachments=&blend;
            VkDynamicState dynamics[]={VK_DYNAMIC_STATE_VIEWPORT,VK_DYNAMIC_STATE_SCISSOR};
            VkPipelineDynamicStateCreateInfo dy{VK_STRUCTURE_TYPE_PIPELINE_DYNAMIC_STATE_CREATE_INFO};
            dy.dynamicStateCount=2; dy.pDynamicStates=dynamics;
            VkGraphicsPipelineCreateInfo pi{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
            pi.stageCount=2; pi.pStages=stages; pi.pVertexInputState=&vertex; pi.pInputAssemblyState=&ia;
            pi.pViewportState=&vp; pi.pRasterizationState=&raster; pi.pMultisampleState=&ms;
            pi.pColorBlendState=&cb; pi.pDynamicState=&dy; pi.layout=layout; pi.renderPass=pass;
            check(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&pi,nullptr,&pipeline),"graphics pipeline");
        } catch(...) {
            if(vs) vkDestroyShaderModule(device,vs,nullptr);
            if(fs) vkDestroyShaderModule(device,fs,nullptr);
            throw;
        }
        vkDestroyShaderModule(device,vs,nullptr); vkDestroyShaderModule(device,fs,nullptr);
        dirty=false;
        return true;
    }
    void draw(const std::vector<Vertex>& vertices) {
        if(vertices.size()*sizeof(Vertex)>capacity) throw std::runtime_error("Vertex capacity exceeded");
        check(vkWaitForFences(device,1,&fence,VK_TRUE,UINT64_MAX),"wait frame fence");
        uint32_t index=0;
        VkResult a=vkAcquireNextImageKHR(device,swap,UINT64_MAX,acquired,VK_NULL_HANDLE,&index);
        if(a==VK_ERROR_OUT_OF_DATE_KHR) { dirty=true; return; }
        if(a!=VK_SUCCESS && a!=VK_SUBOPTIMAL_KHR) check(a,"acquire image");
        if(a==VK_SUBOPTIMAL_KHR) dirty=true;
        std::memcpy(mapped,vertices.data(),vertices.size()*sizeof(Vertex));
        if(!coherent) {
            VkMappedMemoryRange range{VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE};
            range.memory=memory; range.offset=0; range.size=VK_WHOLE_SIZE;
            check(vkFlushMappedMemoryRanges(device,1,&range),"flush vertex memory");
        }
        check(vkResetCommandBuffer(command,0),"reset command buffer");
        VkCommandBufferBeginInfo bi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        bi.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        check(vkBeginCommandBuffer(command,&bi),"begin command buffer");
        VkClearValue clear{}; clear.color.float32[0]=0.025f; clear.color.float32[1]=0.04f;
        clear.color.float32[2]=0.08f; clear.color.float32[3]=1;
        VkRenderPassBeginInfo ri{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        ri.renderPass=pass; ri.framebuffer=frames.at(index); ri.renderArea.extent=extent;
        ri.clearValueCount=1; ri.pClearValues=&clear;
        vkCmdBeginRenderPass(command,&ri,VK_SUBPASS_CONTENTS_INLINE);
        VkViewport viewport{0,0,float(extent.width),float(extent.height),0,1};
        VkRect2D scissor{{0,0},extent};
        vkCmdSetViewport(command,0,1,&viewport); vkCmdSetScissor(command,0,1,&scissor);
        vkCmdBindPipeline(command,VK_PIPELINE_BIND_POINT_GRAPHICS,pipeline);
        VkDeviceSize offset=0;
        vkCmdBindVertexBuffers(command,0,1,&buffer,&offset);
        vkCmdDraw(command,uint32_t(vertices.size()),1,0,0);
        vkCmdEndRenderPass(command);
        check(vkEndCommandBuffer(command),"end command buffer");
        check(vkResetFences(device,1,&fence),"reset frame fence");
        VkPipelineStageFlags wait=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.waitSemaphoreCount=1; submit.pWaitSemaphores=&acquired; submit.pWaitDstStageMask=&wait;
        submit.commandBufferCount=1; submit.pCommandBuffers=&command;
        submit.signalSemaphoreCount=1; submit.pSignalSemaphores=&rendered[index];
        check(vkQueueSubmit(queue,1,&submit,fence),"submit");
        VkPresentInfoKHR present{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
        present.waitSemaphoreCount=1; present.pWaitSemaphores=&rendered[index];
        present.swapchainCount=1; present.pSwapchains=&swap; present.pImageIndices=&index;
        VkResult p=vkQueuePresentKHR(queue,&present);
        if(p==VK_SUCCESS || p==VK_SUBOPTIMAL_KHR) {
            studio::frame_presented();
            if(firstFrame){
                std::printf("vkQueuePresentKHR=%d · 第一关 / 左右移动，长按 JUMP 跳得更高\n",int(p));
                std::fflush(stdout);firstFrame=false;
            }
        }
        if(p==VK_ERROR_OUT_OF_DATE_KHR || p==VK_SUBOPTIMAL_KHR) dirty=true;
        else check(p,"present");
    }
    ~Renderer() {
        if(device) {
            vkDeviceWaitIdle(device);
            dropSwap();
            if(mapped) vkUnmapMemory(device,memory);
            if(buffer) vkDestroyBuffer(device,buffer,nullptr);
            if(memory) vkFreeMemory(device,memory,nullptr);
            if(fence) vkDestroyFence(device,fence,nullptr);
            if(acquired) vkDestroySemaphore(device,acquired,nullptr);
            if(pool) vkDestroyCommandPool(device,pool,nullptr);
            vkDestroyDevice(device,nullptr);
        }
        if(surface) vkDestroySurfaceKHR(instance,surface,nullptr);
        if(instance) vkDestroyInstance(instance,nullptr);
    }
};

constexpr int Columns=216,Rows=12;
constexpr float Tile=16,GameW=384,GameH=240,Floor=176;
struct Body { float x=0,y=0,w=12,h=16,vx=0,vy=0; bool ground=false; };
struct Enemy { Body b; bool alive=true; float flat=0; };
struct Item { Body b; bool alive=true; float emerging=0.55f; };
struct Particle { float x,y,vx,vy,life; int kind; };
struct Controls { bool left=false,right=false,jump=false,jumpPress=false,pause=false,restart=false; };
bool overlaps(const Body& a,const Body& b) {
    return a.x<b.x+b.w && a.x+a.w>b.x && a.y<b.y+b.h && a.y+a.h>b.y;
}
struct Game {
    std::array<std::array<int,Columns>,Rows> map{};
    std::array<std::array<float,Columns>,Rows> bumps{};
    Body hero;
    std::vector<Enemy> enemies;
    std::vector<Item> items;
    std::vector<Particle> particles;
    int lives=3,coins=0,score=0;
    float timer=400,camera=0,clock=0,invincible=0,deadTime=0,winTime=0;
    float coyote=0,jumpBuffer=0;
    bool big=false,paused=false,dead=false,won=false,over=false,previousJump=false;
    static constexpr float flagX=198*16;
    void build() {
        audio::reset(true);
        for(auto& row:map) row.fill(0);
        for(auto& row:bumps) row.fill(0);
        for(int x=0;x<Columns;x++) {
            bool hole=(x>=69&&x<=70)||(x>=86&&x<=88)||(x>=153&&x<=155);
            if(!hole) map[11][x]=1;
        }
        auto block=[&](int x,int y,int type){ map[y][x]=type; };
        block(16,7,3); block(20,7,2); block(21,7,4); block(22,7,2); block(23,7,3);
        block(24,7,2); block(22,4,3);
        auto pipe=[&](int x,int height) {
            for(int y=11-height;y<11;y++) { block(x,y,5); block(x+1,y,6); }
        };
        pipe(28,2); pipe(38,3); pipe(46,4); pipe(57,4);
        block(77,7,2); block(78,7,4); block(79,7,2);
        for(int x=80;x<=87;x++) block(x,4,2);
        for(int x=91;x<=93;x++) block(x,4,2);
        block(94,4,3); block(94,7,2);
        block(100,7,2); block(101,7,2); block(106,7,3); block(109,7,3);
        block(109,4,3); block(112,7,3);
        block(118,7,2); block(121,4,2); block(122,4,2); block(123,4,2);
        block(128,4,2); block(129,4,3); block(130,4,3); block(131,4,2);
        block(129,7,2); block(130,7,2);
        auto stairs=[&](int x,int height,bool descending) {
            for(int i=0;i<height;i++) {
                int h=descending?height-i:i+1;
                for(int j=0;j<h;j++) block(x+i,10-j,7);
            }
        };
        stairs(134,4,false); stairs(140,4,true);
        stairs(148,5,false); stairs(156,4,true);
        pipe(163,2); block(168,7,2); block(169,7,2); block(170,7,3); block(171,7,2);
        pipe(179,2); stairs(181,8,false);
        for(int y=3;y<=10;y++) block(189,y,7);
        block(198,10,7);
        hero={40,160,12,16,0,0,true};
        enemies.clear(); items.clear(); particles.clear();
        for(float x:{352.f,640.f,672.f,800.f,1280.f,1312.f,1520.f,1600.f,1744.f,1800.f,
                     1920.f,1984.f,2048.f,2112.f,2640.f,2688.f,2752.f}) {
            Enemy e; e.b={x,160,14,16,-24,0,true}; enemies.push_back(e);
        }
        camera=0; timer=400; invincible=0; deadTime=0; winTime=0; coyote=0; jumpBuffer=0;
        big=false; dead=false; won=false; over=false; paused=false; previousJump=false;
    }
    Game() { build(); }
    void restart() { lives=3; coins=0; score=0; clock=0; build(); }
    int cell(int x,int y) const {
        if(x<0||x>=Columns||y<0||y>=Rows) return 0;
        return map[y][x];
    }
    void addScore(int points) { score+=points; }
    void coin(float x,float y) {
        audio::reward(988);
        ++coins; addScore(200);
        if(coins>=100) { coins-=100; ++lives; }
        particles.push_back({x,y,0,-90,0.7f,0});
    }
    void hitBlock(int x,int y) {
        int& t=map[y][x];
        audio::tone(204,95,.104f,.145f,0,0,.22f);
        if(t==2&&big) {
            audio::tone(610,107,.33f,.215f,0,0,.82f);
            t=0; addScore(50);
            for(int i=0;i<4;i++) particles.push_back({x*16.f+8,y*16.f+8,
                (i%2?1.f:-1.f)*(35+i*8),-110.f-(i/2)*25,0.8f,1});
        } else if(t==3 || t==4) {
            bool power=t==4;
            t=8; bumps[y][x]=0.18f;
            if(power&&!big) {
                audio::tone(262,784,.37f,.14f);
                Item i; i.b={x*16.f,y*16.f,14,14,38,0,false}; items.push_back(i);
            } else coin(x*16.f+6,y*16.f-10);
        } else if(t==2) bumps[y][x]=0.18f;
        for(auto& e:enemies) if(e.alive && std::abs(e.b.y+e.b.h-y*16.f)<3 &&
            e.b.x+e.b.w>x*16 && e.b.x<(x+1)*16) {
            e.alive=false; e.flat=0.3f; addScore(100);
        }
    }
    void move(Body& b,float dt,bool player) {
        b.ground=false;
        b.x+=b.vx*dt;
        int minx=int(std::floor(b.x/Tile)),maxx=int(std::floor((b.x+b.w-0.01f)/Tile));
        int miny=int(std::floor(b.y/Tile)),maxy=int(std::floor((b.y+b.h-0.01f)/Tile));
        for(int y=std::max(0,miny);y<=std::min(Rows-1,maxy);y++)
            for(int x=std::max(0,minx);x<=std::min(Columns-1,maxx);x++) if(cell(x,y)) {
                if(b.vx>0) b.x=x*Tile-b.w;
                else if(b.vx<0) b.x=(x+1)*Tile;
                if(player) b.vx=0; else b.vx=-b.vx;
                // One horizontal collision per step avoids reversing twice on tall walls.
                y=Rows; break;
            }
        if(player && b.x<0) { b.x=0; b.vx=0; }
        b.y+=b.vy*dt;
        minx=int(std::floor(b.x/Tile)); maxx=int(std::floor((b.x+b.w-0.01f)/Tile));
        miny=int(std::floor(b.y/Tile)); maxy=int(std::floor((b.y+b.h-0.01f)/Tile));
        bool collided=false;
        float collisionY=b.y;
        std::vector<std::array<int,2>> heads;
        for(int y=std::max(0,miny);y<=std::min(Rows-1,maxy);y++)
            for(int x=std::max(0,minx);x<=std::min(Columns-1,maxx);x++) if(cell(x,y)) {
                if(b.vy>0) {
                    float top=y*Tile-b.h;
                    collisionY=collided?std::min(collisionY,top):top;
                    b.ground=true; collided=true;
                } else if(b.vy<0) {
                    float bottom=(y+1)*Tile;
                    collisionY=collided?std::max(collisionY,bottom):bottom;
                    collided=true; if(player) heads.push_back({x,y});
                }
            }
        if(collided) {
            b.y=collisionY; b.vy=0;
            if(!heads.empty()) {
                auto closest=heads.front();
                for(auto pos:heads) if(std::abs(pos[0]*16+8-(b.x+b.w/2))<
                    std::abs(closest[0]*16+8-(b.x+b.w/2))) closest=pos;
                hitBlock(closest[0],closest[1]);
            }
        }
    }
    void die() {
        if(dead||won||over) return;
        music::lost();
        dead=true; deadTime=0; hero.vy=-190; hero.vx=0; --lives;
    }
    void damage() {
        if(invincible>0||dead) return;
        if(big) { audio::tone(660,110,.43f,.18f); big=false; hero.y+=14; hero.h=16; invincible=2.5f; }
        else die();
    }
    void update(float dt,Controls input) {
        if(input.restart) { restart(); return; }
        if(input.pause && !over && !won && !dead) { paused=!paused; previousJump=false; }
        if(paused||over) { previousJump=false; jumpBuffer=0; return; }
        clock+=dt;
        for(auto& row:bumps) for(auto& b:row) b=std::max(0.f,b-dt);
        for(auto& p:particles) { p.life-=dt; p.x+=p.vx*dt; p.y+=p.vy*dt; p.vy+=240*dt; }
        particles.erase(std::remove_if(particles.begin(),particles.end(),
            [](const Particle& p){return p.life<=0;}),particles.end());
        if(dead) {
            deadTime+=dt;
            if(deadTime>0.15f) { hero.vy+=500*dt; hero.y+=hero.vy*dt; }
            if(deadTime>1.8f) { if(lives>0) build(); else { over=true; dead=false; } }
            return;
        }
        if(won) {
            winTime+=dt;
            if(winTime<1.3f) { hero.x=flagX+3; hero.y=std::min(144.f,hero.y+110*dt); }
            else if(hero.x<205*16) { hero.vx=50; hero.vy+=600*dt; move(hero,dt,true); }
            if(timer>0) {
                int before=int(std::ceil(timer));
                timer=std::max(0.f,timer-80*dt);
                addScore((before-int(std::ceil(timer)))*50);
            }
            return;
        }
        timer=std::max(0.f,timer-dt*2.4f);
        invincible=std::max(0.f,invincible-dt);
        if(timer<=0) { die(); return; }
        bool press=input.jumpPress || (input.jump&&!previousJump);
        previousJump=input.jump;
        jumpBuffer=press?0.12f:std::max(0.f,jumpBuffer-dt);
        coyote=hero.ground?0.09f:std::max(0.f,coyote-dt);
        if(jumpBuffer>0&&coyote>0) {
            audio::tone(big?198:289,big?580:817,.214f,.165f);
            hero.vy=-310; hero.ground=false; coyote=0; jumpBuffer=0;
        }
        if(!input.jump&&hero.vy<-115) hero.vy+=1000*dt;
        float direction=float(input.right)-float(input.left);
        float target=direction*112,accel=hero.ground?680:420;
        if(hero.vx<target) hero.vx=std::min(target,hero.vx+accel*dt);
        if(hero.vx>target) hero.vx=std::max(target,hero.vx-accel*dt);
        float oldBottom=hero.y+hero.h;
        hero.vy=std::min(360.f,hero.vy+650*dt);
        move(hero,dt,true);
        if(hero.y>250) { die(); return; }
        camera=std::clamp(hero.x-120.f,0.f,Columns*Tile-GameW);
        for(auto& e:enemies) {
            e.flat=std::max(0.f,e.flat-dt);
            if(!e.alive || e.b.x>camera+GameW+48 || e.b.x<camera-80) continue;
            e.b.vy=std::min(360.f,e.b.vy+650*dt); move(e.b,dt,false);
            if(e.b.y>240) { e.alive=false; continue; }
            if(overlaps(hero,e.b)) {
                if(hero.vy>0 && oldBottom<=e.b.y+7) {
                    audio::tone(409,91,.13f,.21f,0,0,.14f);
                    e.alive=false; e.flat=0.3f; hero.vy=-180; addScore(100);
                } else damage();
            }
        }
        for(auto& i:items) if(i.alive) {
            if(i.emerging>0) { i.emerging-=dt; i.b.y-=26*dt; continue; }
            i.b.vy=std::min(360.f,i.b.vy+650*dt); move(i.b,dt,false);
            if(i.b.y>250) i.alive=false;
            if(overlaps(hero,i.b)) {
                music::power();
                i.alive=false; addScore(1000);
                if(!big) { hero.y-=14; hero.h=30; big=true; invincible=1; }
            }
        }
        if(hero.x+hero.w>=flagX && hero.x<flagX+24 && hero.y+hero.h<=Floor+1) {
            audio::reset(false); audio::win();
            won=true; winTime=0; hero.vx=hero.vy=0; big=false; hero.h=16;
            addScore(hero.y<70?5000:hero.y<120?2000:1000);
        }
    }
};

class Painter {
public:
    std::vector<Vertex> vertices;
    struct FingerRole { int64_t id; int role; };
    std::vector<FingerRole> held;
    float scale=1,ox=0,oy=0,width=1,height=1;
    void begin(uint32_t w,uint32_t h) {
        width=float(w); height=float(h);
        scale=std::min(width/GameW,height/GameH);
        ox=(width-GameW*scale)*0.5f; oy=(height-GameH*scale)*0.5f;
        vertices.clear(); vertices.reserve(50000);
    }
    void rect(float x,float y,float w,float h,uint32_t color) {
        float x0=std::max(x,0.f),y0=std::max(y,0.f);
        float x1=std::min(x+w,GameW),y1=std::min(y+h,GameH);
        if(x1<=x0||y1<=y0) return;
        x0=(ox+x0*scale)/width*2-1; x1=(ox+x1*scale)/width*2-1;
        y0=(oy+y0*scale)/height*2-1; y1=(oy+y1*scale)/height*2-1;
        RGB c=rgb(color);
        Vertex a{x0,y0,c.r,c.g,c.b},b{x1,y0,c.r,c.g,c.b};
        Vertex d{x0,y1,c.r,c.g,c.b},e{x1,y1,c.r,c.g,c.b};
        vertices.insert(vertices.end(),{a,b,e,a,e,d});
    }
    void worldRect(float x,float y,float w,float h,uint32_t c,float camera) {
        if(y>=192) return;
        rect(x-camera,y,w,std::min(h,192-y),c);
    }
    static std::array<uint8_t,7> glyph(char c) {
        switch(c) {
        case 'A':return {14,17,17,31,17,17,17};
        case 'B':return {30,17,17,30,17,17,30};
        case 'C':return {14,17,16,16,16,17,14};
        case 'D':return {30,17,17,17,17,17,30};
        case 'E':return {31,16,16,30,16,16,31};
        case 'F':return {31,16,16,30,16,16,16};
        case 'G':return {14,17,16,23,17,17,15};
        case 'H':return {17,17,17,31,17,17,17};
        case 'I':return {31,4,4,4,4,4,31};
        case 'J':return {7,2,2,2,2,18,12};
        case 'K':return {17,18,20,24,20,18,17};
        case 'L':return {16,16,16,16,16,16,31};
        case 'M':return {17,27,21,21,17,17,17};
        case 'N':return {17,25,21,19,17,17,17};
        case 'O':return {14,17,17,17,17,17,14};
        case 'P':return {30,17,17,30,16,16,16};
        case 'Q':return {14,17,17,17,21,18,13};
        case 'R':return {30,17,17,30,20,18,17};
        case 'S':return {15,16,16,14,1,1,30};
        case 'T':return {31,4,4,4,4,4,4};
        case 'U':return {17,17,17,17,17,17,14};
        case 'V':return {17,17,17,17,17,10,4};
        case 'W':return {17,17,17,21,21,21,10};
        case 'X':return {17,17,10,4,10,17,17};
        case 'Y':return {17,17,10,4,4,4,4};
        case 'Z':return {31,1,2,4,8,16,31};
        case '0':return {14,17,19,21,25,17,14};
        case '1':return {4,12,4,4,4,4,14};
        case '2':return {14,17,1,2,4,8,31};
        case '3':return {30,1,1,14,1,1,30};
        case '4':return {2,6,10,18,31,2,2};
        case '5':return {31,16,16,30,1,1,30};
        case '6':return {14,16,16,30,17,17,14};
        case '7':return {31,1,2,4,8,8,8};
        case '8':return {14,17,17,14,17,17,14};
        case '9':return {14,17,17,15,1,1,14};
        case '?':return {14,17,1,2,4,0,4};
        case '-':return {0,0,0,31,0,0,0};
        case ':':return {0,4,4,0,4,4,0};
        case '<':return {2,4,8,16,8,4,2};
        case '>':return {8,4,2,1,2,4,8};
        case '!':return {4,4,4,4,4,0,4};
        default:return {0,0,0,0,0,0,0};
        }
    }
    void text(float x,float y,const std::string& s,float size=1,uint32_t color=0xffffff) {
        for(char c:s) {
            auto g=glyph(c);
            for(int row=0;row<7;row++) for(int col=0;col<5;col++)
                if(g[row]&(1<<(4-col))) rect(x+col*size,y+row*size,size,size,color);
            x+=6*size;
        }
    }
    void centered(float y,const std::string& s,float size=1,uint32_t color=0xffffff) {
        text((GameW-s.size()*6*size)/2,y,s,size,color);
    }
    void sprite(float x,float y,const std::vector<std::string>& rows,float sx,float sy,
                bool flip,float camera) {
        for(size_t r=0;r<rows.size();r++) for(size_t c=0;c<rows[r].size();c++) {
            char p=rows[r][c]; uint32_t color=0;
            switch(p) {
            case 'R':color=0xe64232;break; case 'B':color=0x245bc2;break;
            case 'S':color=0xffbd7b;break; case 'K':color=0x322016;break;
            case 'W':color=0xffffff;break; case 'Y':color=0xffdb62;break;
            case 'M':color=0xa35425;break; case 'T':color=0xd58a47;break;
            default:continue;
            }
            float px=float(flip?rows[r].size()-1-c:c);
            worldRect(x+px*sx,y+r*sy,sx,sy,color,camera);
        }
    }
    void draw(Game& g,const Controls& in) {
        constexpr uint32_t sky=0x6598ef;
        rect(0,0,GameW,192,sky);
        // Repeating distant silhouettes use a slower camera for depth.
        for(int i=-1;i<12;i++) {
            float x=i*176.f-std::fmod(g.camera*0.3f,176.f);
            rect(x+24,49,40,10,0xffffff); rect(x+31,41,24,8,0xffffff);
            rect(x+39,36,10,7,0xffffff); rect(x+28,58,31,3,0xc7e9ff);
            for(int j=0;j<7;j++) rect(x+80+j*5,176-j*7,70-j*10,j*7,0x418745);
            rect(x+104,156,3,5,0x286831); rect(x+116,146,3,5,0x286831);
        }
        for(int i=0;i<25;i++) {
            float x=i*192.f+110-g.camera;
            rect(x,166,44,10,0x48ac40); rect(x+6,160,30,9,0x48ac40);
            rect(x+14,157,12,8,0x48ac40); rect(x+8,168,2,3,0x226c32);
        }
        int first=std::max(0,int(g.camera/Tile)-1);
        int last=std::min(Columns-1,int((g.camera+GameW)/Tile)+1);
        for(int y=0;y<Rows;y++) for(int x=first;x<=last;x++) {
            int t=g.map[y][x]; if(!t) continue;
            float px=x*Tile-g.camera,py=y*Tile;
            if(g.bumps[y][x]>0) py-=std::sin(g.bumps[y][x]/0.18f*3.14159265f)*4;
            if(t==5||t==6) {
                bool top=y==0 || g.cell(x,y-1)!=t;
                rect(px,py,16,16,0x166b1d);
                rect(px+2,py,4,16,0x91e738); rect(px+6,py,6,16,0x43b528);
                rect(px+13,py,1,16,0x244815);
                if(top) { rect(px-1,py,18,8,0x173c19); rect(px,py+1,16,5,0x7ddd32); }
            } else if(t==3||t==4) {
                rect(px,py,16,16,0x74351b); rect(px+1,py+1,14,14,0xf1a936);
                rect(px+2,py+2,12,1,0xffda73); rect(px+2,py+13,12,1,0xbc6523);
                for(int xx:{2,13}) for(int yy:{2,13}) rect(px+xx,py+yy,1,1,0x773621);
                text(px+5,py+4,"?",1,int(g.clock*5)%2?0x773621:0xfff4bb);
            } else if(t==8) {
                rect(px,py,16,16,0x603819); rect(px+1,py+1,14,14,0x9e6c37);
                rect(px+3,py+3,10,10,0x88542b);
            } else if(t==7) {
                rect(px,py,16,16,0x5b341d); rect(px+1,py+1,14,14,0xc77b39);
                rect(px+2,py+2,12,2,0xf2b563); rect(px+2,py+4,2,10,0xf2b563);
                rect(px+12,py+5,2,9,0x8f4f29); rect(px+4,py+12,8,2,0x8f4f29);
            } else {
                rect(px,py,16,16,0x6c341f); rect(px+1,py+1,14,14,t==1?0xb96b37:0xc57b42);
                rect(px+1,py+1,14,1,0xf0b46b);
                rect(px,py+7,16,1,0x633320); rect(px+7,py,1,7,0x633320);
                rect(px+3,py+8,1,8,0x633320); rect(px+12,py+8,1,8,0x633320);
            }
        }
        float fx=Game::flagX-g.camera;
        rect(fx+6,31,2,129,0xd9edbf); rect(fx+4,28,6,6,0x55b43c);
        float fy=g.won?std::min(145.f,35+g.winTime*85):35;
        for(int i=0;i<12;i++) rect(fx-13+i,fy+i*0.6f,20-i,1,0xffffff);
        rect(fx-5,fy+3,3,4,0x40a744);
        // Brick castle and arched doorway.
        float castle=203*16-g.camera;
        rect(castle,128,64,48,0x864127);
        rect(castle+8,112,48,16,0xb96b37);
        for(int i=0;i<4;i++) rect(castle+8+i*12,104,8,8,0xc98348);
        for(int y=128;y<176;y+=8) for(int x=0;x<64;x+=16) {
            rect(castle+x,y,15,1,0xe0a265); rect(castle+x+(y%16?7:0),y,1,8,0x5b2a1c);
        }
        rect(castle+24,153,16,23,0x281e20); rect(castle+27,149,10,4,0x281e20);
        rect(castle+15,120,6,8,0x281e20); rect(castle+43,120,6,8,0x281e20);
        static const std::vector<std::string> goomba={
            "....MMMMMM....","...MMMMMMMM...","..MMMMMMMMMM..",".MMWMMMMMMWMM.",
            "MMWKWMMMMWKWMM","MMMMMMMMMMMMMM","MMMMMMMMMMMMMM","..TTTTTTTTTT..",
            "...TTTTTTTT...","..KKK....KKK..","KKKKK....KKKKK"};
        for(const auto& e:g.enemies) {
            if(e.alive) {
                sprite(e.b.x,e.b.y+2,goomba,1,1.25f,int(g.clock*6)%2,g.camera);
            } else if(e.flat>0) {
                worldRect(e.b.x,e.b.y+12,14,4,0xa35425,g.camera);
                worldRect(e.b.x+2,e.b.y+14,10,2,0x322016,g.camera);
            }
        }
        static const std::vector<std::string> mushroom={
            "....RRRRRR....","..RRRWWRRRRR..",".RRRWWWWRRWRR.","RRRRRWWRRWWWRR",
            "RWWRRRRRRRWWRR","RWWWRRRRRRRRRR","RRRRRRRRRRRRRR","....SSSSSS....",
            "...SSKSSKSS...","...SSSSSSSS...","....SSSSSS...."};
        for(const auto& i:g.items) if(i.alive) sprite(i.b.x,i.b.y,mushroom,1,1.25f,false,g.camera);
        for(const auto& p:g.particles) {
            if(p.kind==0) {
                worldRect(p.x,p.y,5,9,0xffcf3c,g.camera);
                worldRect(p.x+2,p.y+1,1,7,0xfff5aa,g.camera);
            } else worldRect(p.x,p.y,4,4,0xc57b42,g.camera);
        }
        static const std::vector<std::string> mario={
            "...RRRRR....","..RRRRRRRR..","..KKSSKS....",".KSKSSKSSS..",
            ".KSKKSSKSSS.","..KSSSKKKK..","...SSSSSS...","..RRBRR.....",
            ".RRRBRBRRR..","RRRRBBBBRRRR","SSRB Y YBRSS","SSSBBBBBBSSS",
            "..BBBBBBBB..","..BBB..BBB..",".KKK....KKK.","KKKK....KKKK"};
        if(!(g.invincible>0&&int(g.clock*12)%2) && !(g.won&&g.hero.x>=205*16))
            sprite(g.hero.x,g.hero.y,mario,1,g.big?1.875f:1,g.hero.vx<0,g.camera);
        // HUD and separate touch panel keep game pixels unobscured.
        rect(0,0,384,27,0x162b50);
        text(10,4,"MARIO"); text(10,15,std::to_string(g.score));
        text(100,4,"COIN"); text(100,15,std::to_string(g.coins));
        text(168,4,"WORLD"); text(168,15,"1-1");
        text(238,4,"TIME"); text(238,15,std::to_string(int(std::ceil(g.timer))));
        text(301,4,"LIFE"); text(308,15,std::to_string(g.lives));
        rect(352,3,26,21,0x34527d); text(359,9,g.paused?">":"II");
        rect(0,192,384,48,0x101d32);
        auto button=[&](float x,float w,bool active,const std::string& label) {
            rect(x,198,w,36,active?0x3f7ebc:0x29415c);
            rect(x+2,200,w-4,1,active?0x8ad4ff:0x536f8c);
            text(x+(w-label.size()*12)/2,209,label,2);
        };
        button(8,60,in.left,"<"); button(76,60,in.right,">");
        rect(158,204,70,25,0x253952); text(173,213,"RESET");
        button(256,120,in.jump,"JUMP");
        if(g.camera<16&&g.clock<9&&!g.dead) {
            rect(49,68,286,32,0x1c3458);
            centered(75,"SUPER MARIO  1-1",1.5f,0xffdc75);
            centered(90,"MOVE + HOLD JUMP FOR HEIGHT",1,0xe4efff);
        }
        if(g.paused||g.over||(g.won&&g.winTime>3.1f)) {
            rect(52,67,280,69,0x101f38); rect(54,69,276,2,0xffcd65);
            centered(81,g.paused?"PAUSED":g.over?"GAME OVER":"COURSE CLEAR!",2,0xffdc75);
            centered(105,g.paused?"TAP II TO CONTINUE":"TAP RESET TO PLAY AGAIN");
            if(g.won) centered(121,"SCORE "+std::to_string(g.score));
        }
    }
    Controls input() {
        Controls result;
        // Exactly one snapshot per host frame. Each id has an independent role.
        auto fingers=studio::touches();
        std::vector<FingerRole> nextHeld;
        for(const auto& p:fingers) {
            float x=(p.x*width-ox)/scale,y=(p.y*height-oy)/scale;
            int role=0;
            for(auto old:held) if(old.id==int64_t(p.id)) { role=old.role; break; }
            bool inside=x>=0&&x<=GameW&&y>=0&&y<=GameH;
            if(!role&&inside&&y>=192) {
                if(x>=8&&x<=68) role=1;
                else if(x>=76&&x<=136) role=2;
                else if(x>=256&&x<=376) role=3;
            }
            if(p.down&&role) {
                nextHeld.push_back({int64_t(p.id),role});
                if(role==1) result.left=true;
                if(role==2) result.right=true;
                if(role==3) result.jump=true;
            }
            if(role==3&&(p.pressed||p.tapped)) result.jumpPress=true;
            // Buttons act on the completed tap only, avoiding a second action on release.
            if(inside&&p.tapped) {
                if(y>=192&&x>=158&&x<=228) result.restart=true;
                if(y<=27&&x>=350) result.pause=true;
            }
        }
        held=std::move(nextHeld);
        return result;
    }
};
} // namespace

extern "C" int studio_main(ANativeWindow* window) {
    if(!window) { std::fprintf(stderr,"No Android window\n"); return 1; }
    try {
        Renderer renderer;
        renderer.init(window);
        Game game;
        audio::Player player(music::play);
        unsigned resumes=studio::resume_count();
        Painter painter;
        using Clock=std::chrono::steady_clock;
        auto previous=Clock::now(),deadline=previous;
        int lastWidth=-1,lastHeight=-1;
        double accumulator=0;
        for(;;) {
            // Host stop ends the invocation; no arbitrary foreground time limit.
            int fps=std::max(1,int(studio::target_fps()));
            auto period=std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double>(1.0/fps));
            if(period<=Clock::duration::zero()) period=Clock::duration(1);
            auto size=studio::window_size();
            int w=int(size.width),h=int(size.height);
            auto now=Clock::now();
            double elapsed=std::clamp(std::chrono::duration<double>(now-previous).count(),0.0,0.1);
            unsigned generation=studio::resume_count();
            if(resumes!=generation){
                elapsed=accumulator=0;
                painter.held.clear();game.previousJump=false;game.jumpBuffer=0;
                resumes=generation;deadline=now;
            }
            previous=now;
            if(w!=lastWidth||h!=lastHeight) { renderer.dirty=true; lastWidth=w; lastHeight=h; }
            bool ready=w>0&&h>0&&(!renderer.dirty||renderer.rebuild(uint32_t(w),uint32_t(h)));
            // Read touches even at zero size so stale press events never survive a suspension.
            painter.begin(ready?renderer.extent.width:uint32_t(std::max(1,w)),
                          ready?renderer.extent.height:uint32_t(std::max(1,h)));
            Controls input=painter.input();
            audio::paused=!ready||game.paused;
            if(w<=0||h<=0) {
                input=Controls{}; painter.held.clear();
                game.previousJump=false; game.jumpBuffer=0; accumulator=0;
            } else if(ready) {
                accumulator+=elapsed;
                constexpr double step=1.0/120;
                bool first=true;
                while(accumulator>=step) {
                    Controls tick=input;
                    if(!first) { tick.jumpPress=false; tick.pause=false; tick.restart=false; }
                    game.update(float(step),tick);
                    if(game.paused) input.left=input.right=input.jump=false;
                    accumulator-=step; first=false;
                }
                // Preserve edge actions even on frames shorter than one physics tick.
                if(first&&(input.pause||input.restart||input.jumpPress)) {
                    if(input.restart) game.restart();
                    else {
                        if(input.pause&&!game.over&&!game.won&&!game.dead) {
                            game.paused=!game.paused; game.previousJump=false; game.jumpBuffer=0;
                        }
                        if(input.jumpPress&&!game.paused) game.jumpBuffer=0.12f;
                    }
                }
                audio::paused=game.paused;
                if(game.paused) { input=Controls{}; painter.held.clear(); }
                painter.draw(game,input);
                renderer.draw(painter.vertices);
            } else accumulator=0;
            deadline+=period;
            auto after=Clock::now();
            if(deadline<after) deadline+=period*((after-deadline)/period+1);
            std::this_thread::sleep_until(deadline);
        }
    } catch(const std::exception& e) {
        std::fprintf(stderr,"Vulkan game: %s\n",e.what());
        return 1;
    }
}
