// 10 · 计算着色器 · 修改 main.comp 的粒子运动，再查看 dispatch 中的内存屏障。
// 本文件直接调用 Vulkan。窗口由应用借出，返回时保留最后一帧。
// 入口在文件末尾。长按并拖动可移动图案或旋转模型。
#define VK_USE_PLATFORM_ANDROID_KHR
#include <android/native_window.h>
#include <vulkan/vulkan.h>
#include "studio_assets.hpp"
#include <cstdio>
#include <cstddef>
#include <thread>
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstring>
#include <memory>
#include <stdexcept>
#include <string>
#include <vector>

namespace {
using std::vector;
using std::string;
using std::to_string;
#define LOG(...) do { std::printf(__VA_ARGS__); std::puts(""); std::fflush(stdout); } while(0)
void check(VkResult result, const char* call) {
    if (result != VK_SUCCESS)
        throw std::runtime_error(string(call)+" VkResult="+to_string(result));
}
#define VK(call) check(call, #call)

struct Vertex {
    float x, y, z, w = 1;
    float r, g, b, a = 1;
    float u = 0, v = 0, mode = 0, reserved = 0;
};
static_assert(sizeof(Vertex) == 48);
struct Input { float width, height, seconds, press, x, y, padding, reserved; };
struct Buffer { VkBuffer handle{}; VkDeviceMemory memory{}; };
struct Image { VkImage handle{}; VkDeviceMemory memory{}; VkImageView view{}; };
struct Frame {
    VkImageView view{};
    VkFramebuffer framebuffer{};
    VkSemaphore rendered{}; // 再次获得同一张交换链图像后，才会复用该信号量。
};
struct Point { float x,y,z; };
constexpr float tau = 6.283185307f;
constexpr uint32_t textureSize = 256;
constexpr uint32_t particleCount = 1024;

struct Scene {
    string warning;
    VkInstance instance{};
    VkSurfaceKHR surface{};
    VkPhysicalDevice gpu{};
    VkPhysicalDeviceProperties properties{};
    uint32_t family{};
    VkDevice device{};
    VkQueue queue{};
    VkSwapchainKHR swapchain{};
    VkFormat format{}, depthFormat{};
    VkExtent2D extent{};
    VkSampleCountFlagBits samples = VK_SAMPLE_COUNT_1_BIT;
    uint32_t mipLevels = 1;
    VkRenderPass pass{};
    vector<Frame> frames;
    VkCommandPool pool{};
    VkCommandBuffer cmd{};
    VkFence fence{};
    VkSemaphore acquired{};
    Buffer vertices, indices, uniform, staging;
    uint32_t vertexCount{}, indexCount{};
    Image picture, zBuffer, msaa;
    VkSampler sampler{};
    VkDescriptorPool descriptorPool{};
    VkDescriptorSetLayout setLayout{};
    VkDescriptorSet descriptorSet{};
    VkPipelineLayout layout{};
    VkPipeline graphics{}, simulation{};
    VkShaderModule vs{}, fs{}, cs{};

    void open(ANativeWindow* window, VkExtent2D requested) {
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName = "Vulkan Scene";
        app.apiVersion = VK_API_VERSION_1_1;
        const char* names[]{VK_KHR_SURFACE_EXTENSION_NAME,VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
        VkInstanceCreateInfo ci{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        ci.pApplicationInfo = &app;
        ci.enabledExtensionCount = 2;
        ci.ppEnabledExtensionNames = names;
        VK(vkCreateInstance(&ci,nullptr,&instance));
        VkAndroidSurfaceCreateInfoKHR si{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};
        si.window = window;
        VK(vkCreateAndroidSurfaceKHR(instance,&si,nullptr,&surface));
        chooseDevice();
        makeSwapchain(window,requested);
        commands();
        geometry();
        makeDescriptors();
        renderTargets();
        pipelines();
        LOG("lesson=%d GPU=%s queue=%u viewport=%ux%u vertices=%u indices=%u depth=%d mips=%u samples=%d %s",
            10,properties.deviceName,family,extent.width,extent.height,
            vertexCount,indexCount,false,mipLevels,samples,warning.c_str());
    }

    void chooseDevice() {
        uint32_t n = 0;
        VK(vkEnumeratePhysicalDevices(instance,&n,nullptr));
        vector<VkPhysicalDevice> devices(n);
        VK(vkEnumeratePhysicalDevices(instance,&n,devices.data()));
        for (auto candidate : devices) {
            vkGetPhysicalDeviceProperties(candidate,&properties);
            if (properties.apiVersion < VK_API_VERSION_1_1) continue;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate,&n,nullptr);
            vector<VkQueueFamilyProperties> queues(n);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate,&n,queues.data());
            for (uint32_t i=0; i<n; ++i) {
                VkBool32 present{};
                VK(vkGetPhysicalDeviceSurfaceSupportKHR(candidate,i,surface,&present));
                auto bits = queues[i].queueFlags;
                if (!present || !(bits & VK_QUEUE_GRAPHICS_BIT)) continue;
                if (!(bits & VK_QUEUE_COMPUTE_BIT)) continue;
                family=i;
                gpu=candidate;
                break;
            }
            if (gpu) break;
        }
        if (!gpu) throw std::runtime_error("当前设备没有同时支持图形、呈现与计算的队列");
        float priority = 1;
        VkDeviceQueueCreateInfo qi{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        qi.queueFamilyIndex = family;
        qi.queueCount = 1;
        qi.pQueuePriorities = &priority;
        const char* extension = VK_KHR_SWAPCHAIN_EXTENSION_NAME;
        VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        di.queueCreateInfoCount = 1;
        di.pQueueCreateInfos = &qi;
        di.enabledExtensionCount = 1;
        di.ppEnabledExtensionNames = &extension;
        VK(vkCreateDevice(gpu,&di,nullptr,&device));
        vkGetDeviceQueue(device,family,0,&queue);
    }

    void makeSwapchain(ANativeWindow* window, VkExtent2D requested) {
        VkSurfaceCapabilitiesKHR caps{};
        VK(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu,surface,&caps));
        // Android 的现有缓冲区可能仍是旧尺寸，优先使用窗口传来的新像素大小。
        extent = caps.currentExtent;
        if (requested.width && requested.height) {
            extent.width = std::clamp(requested.width,caps.minImageExtent.width,caps.maxImageExtent.width);
            extent.height = std::clamp(requested.height,caps.minImageExtent.height,caps.maxImageExtent.height);
        }
        if (extent.width == UINT32_MAX) {
            extent.width = std::clamp(uint32_t(ANativeWindow_getWidth(window)),caps.minImageExtent.width,caps.maxImageExtent.width);
            extent.height = std::clamp(uint32_t(ANativeWindow_getHeight(window)),caps.minImageExtent.height,caps.maxImageExtent.height);
        }
        if (!extent.width || !extent.height) throw std::runtime_error("等待可用的窗口尺寸");
        uint32_t n=0;
        VK(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu,surface,&n,nullptr));
        if (!n) throw std::runtime_error("窗口没有可用的颜色格式");
        vector<VkSurfaceFormatKHR> formats(n);
        VK(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu,surface,&n,formats.data()));
        auto chosen = formats.front();
        for (auto f : formats)
            if (f.format==VK_FORMAT_R8G8B8A8_UNORM && f.colorSpace==VK_COLOR_SPACE_SRGB_NONLINEAR_KHR) chosen=f;
        format = chosen.format==VK_FORMAT_UNDEFINED ? VK_FORMAT_R8G8B8A8_UNORM : chosen.format;
        VkSwapchainCreateInfoKHR ci{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
        ci.surface=surface;
        ci.minImageCount=caps.minImageCount+1;
        if (caps.maxImageCount) ci.minImageCount=std::min(ci.minImageCount,caps.maxImageCount);
        ci.imageFormat=format;
        ci.imageColorSpace=chosen.colorSpace;
        ci.imageExtent=extent;
        ci.imageArrayLayers=1;
        ci.imageUsage=VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        ci.imageSharingMode=VK_SHARING_MODE_EXCLUSIVE;
        ci.preTransform=(caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR)
                        ? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR : caps.currentTransform;
        ci.compositeAlpha=(caps.supportedCompositeAlpha & VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR)
                          ? VK_COMPOSITE_ALPHA_OPAQUE_BIT_KHR : VK_COMPOSITE_ALPHA_INHERIT_BIT_KHR;
        ci.presentMode=VK_PRESENT_MODE_FIFO_KHR;
        ci.clipped=VK_TRUE;
        VK(vkCreateSwapchainKHR(device,&ci,nullptr,&swapchain));
    }

    void commands() {
        VkCommandPoolCreateInfo pi{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        pi.queueFamilyIndex=family;
        VK(vkCreateCommandPool(device,&pi,nullptr,&pool));
        VkCommandBufferAllocateInfo ai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        ai.commandPool=pool;
        ai.level=VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        ai.commandBufferCount=1;
        VK(vkAllocateCommandBuffers(device,&ai,&cmd));
        VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        fi.flags=VK_FENCE_CREATE_SIGNALED_BIT;
        VK(vkCreateFence(device,&fi,nullptr,&fence));
        VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        VK(vkCreateSemaphore(device,&sem,nullptr,&acquired));
    }

    void begin() {
        VK(vkResetCommandPool(device,pool,0));
        VkCommandBufferBeginInfo info{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        info.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        VK(vkBeginCommandBuffer(cmd,&info));
    }

    VkDeviceMemory allocate(VkMemoryRequirements required, VkMemoryPropertyFlags flags) {
        VkPhysicalDeviceMemoryProperties memory{};
        vkGetPhysicalDeviceMemoryProperties(gpu,&memory);
        for (uint32_t i=0; i<memory.memoryTypeCount; ++i) {
            if (!(required.memoryTypeBits & (1u<<i))) continue;
            if ((memory.memoryTypes[i].propertyFlags & flags)!=flags) continue;
            VkMemoryAllocateInfo ai{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
            ai.memoryTypeIndex=i;
            ai.allocationSize=required.size;
            VkDeviceMemory result{};
            VK(vkAllocateMemory(device,&ai,nullptr,&result));
            return result;
        }
        throw std::runtime_error("没有匹配的 Vulkan 内存类型");
    }

    static constexpr VkMemoryPropertyFlags host = VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT |
                                                   VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;

    // [01] 顶点缓冲。顶点数据通过绑定点 0 交给图形管线。
    void buffer(Buffer& b, VkDeviceSize bytes, VkBufferUsageFlags usage, VkMemoryPropertyFlags flags) {
        VkBufferCreateInfo ci{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        ci.size=bytes;
        ci.usage=usage;
        ci.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
        VK(vkCreateBuffer(device,&ci,nullptr,&b.handle));
        VkMemoryRequirements required;
        vkGetBufferMemoryRequirements(device,b.handle,&required);
        b.memory=allocate(required,flags);
        VK(vkBindBufferMemory(device,b.handle,b.memory,0));
    }

    void geometry() {
        // 数据由计算着色器写入，同一块内存随后作为顶点缓冲使用。
        vertexCount=particleCount*6;
        buffer(vertices,vertexCount*sizeof(Vertex),VK_BUFFER_USAGE_VERTEX_BUFFER_BIT |
               VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
    }

    VkImageView makeView(VkImage handle,VkFormat fmt,VkImageAspectFlags aspect,uint32_t levels) {
        VkImageViewCreateInfo ci{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        ci.image=handle;
        ci.viewType=VK_IMAGE_VIEW_TYPE_2D;
        ci.format=fmt;
        ci.subresourceRange={aspect,0,levels,0,1};
        VkImageView view{};
        VK(vkCreateImageView(device,&ci,nullptr,&view));
        return view;
    }

    // 描述符只写一次。矩阵更新的是其指向的缓冲区，纹理绑定在 1 号槽位。
    void makeDescriptors() {

        VkDescriptorType type=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        VkShaderStageFlags access=VK_SHADER_STAGE_COMPUTE_BIT;
        uint32_t count=1;
        VkDescriptorSetLayoutBinding bindings[]={
            {0,type,1,access,nullptr}
        };
        VkDescriptorSetLayoutCreateInfo ci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        ci.bindingCount=count;
        ci.pBindings=bindings;
        VK(vkCreateDescriptorSetLayout(device,&ci,nullptr,&setLayout));
        VkDescriptorPoolSize sizes[]={{type,1}};
        VkDescriptorPoolCreateInfo pi{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        pi.maxSets=1;
        pi.poolSizeCount=count;
        pi.pPoolSizes=sizes;
        VK(vkCreateDescriptorPool(device,&pi,nullptr,&descriptorPool));
        VkDescriptorSetAllocateInfo ai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        ai.descriptorPool=descriptorPool;
        ai.descriptorSetCount=1;
        ai.pSetLayouts=&setLayout;
        VK(vkAllocateDescriptorSets(device,&ai,&descriptorSet));

        VkDescriptorBufferInfo b{vertices.handle,0,VK_WHOLE_SIZE};
        VkWriteDescriptorSet updates[1]{};
        for (uint32_t i=0;i<count;++i) {
            updates[i].sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
            updates[i].dstSet=descriptorSet;
            updates[i].dstBinding=i;
            updates[i].descriptorCount=1;
            updates[i].descriptorType=bindings[i].descriptorType;
        }
        updates[0].pBufferInfo=&b;
        vkUpdateDescriptorSets(device,count,updates,0,nullptr);
    }

    void renderTargets() {
        // 附件 0 为颜色；附件 1 按课程选用深度或单采样呈现图像。
        VkAttachmentDescription attachments[2]{};
        auto& color=attachments[0];
        color.format=format;
        color.samples=samples;
        color.loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR;
        color.storeOp=VK_ATTACHMENT_STORE_OP_STORE;
        color.stencilLoadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        color.stencilStoreOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;
        color.initialLayout=VK_IMAGE_LAYOUT_UNDEFINED;
        color.finalLayout=VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        attachments[1]=color;
        VkAttachmentReference out{0,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        VkAttachmentReference z{1,VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL};
        VkAttachmentReference resolve{1,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        VkSubpassDescription sub{};
        sub.pipelineBindPoint=VK_PIPELINE_BIND_POINT_GRAPHICS;
        sub.colorAttachmentCount=1;
        sub.pColorAttachments=&out;
        VkSubpassDependency dep{};
        dep.srcSubpass=VK_SUBPASS_EXTERNAL;
        dep.dstSubpass=0;
        dep.srcStageMask=dep.dstStageMask=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                                         VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT;
        dep.dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        VkRenderPassCreateInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
        rp.attachmentCount=1;
        rp.pAttachments=attachments;
        rp.subpassCount=rp.dependencyCount=1;
        rp.pSubpasses=&sub;
        rp.pDependencies=&dep;
        VK(vkCreateRenderPass(device,&rp,nullptr,&pass));

        uint32_t count=0;
        VK(vkGetSwapchainImagesKHR(device,swapchain,&count,nullptr));
        vector<VkImage> images(count);
        VK(vkGetSwapchainImagesKHR(device,swapchain,&count,images.data()));
        frames.resize(count);
        for (uint32_t i=0;i<count;++i) {
            auto& f=frames[i];
            f.view=makeView(images[i],format,VK_IMAGE_ASPECT_COLOR_BIT,1);
            VkImageView views[]={f.view, f.view};
            VkFramebufferCreateInfo fb{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
            fb.renderPass=pass;
            fb.attachmentCount=rp.attachmentCount;
            fb.pAttachments=views;
            fb.width=extent.width;
            fb.height=extent.height;
            fb.layers=1;
            VK(vkCreateFramebuffer(device,&fb,nullptr,&f.framebuffer));
            VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            VK(vkCreateSemaphore(device,&sem,nullptr,&f.rendered));
        }
    }

    template<size_t N>
    VkShaderModule module(const uint32_t (&words)[N]) {
        VkShaderModuleCreateInfo info{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        info.codeSize=sizeof words;
        info.pCode=words;
        VkShaderModule result{};
        VK(vkCreateShaderModule(device,&info,nullptr,&result));
        return result;
    }

    VkShaderStageFlags pushStages() const {
        return VK_SHADER_STAGE_VERTEX_BIT | (VK_SHADER_STAGE_COMPUTE_BIT);
    }

    void pipelines() {
        VkPushConstantRange range{pushStages(),0,sizeof(Input)};
        VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        if (setLayout) { li.setLayoutCount=1; li.pSetLayouts=&setLayout; }
        { li.pushConstantRangeCount=1; li.pPushConstantRanges=&range; }
        VK(vkCreatePipelineLayout(device,&li,nullptr,&layout));
        {
            cs=module(studio::main_comp);
            VkComputePipelineCreateInfo ci{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
            ci.stage={VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_COMPUTE_BIT,cs,"main"};
            ci.layout=layout;
            VK(vkCreateComputePipelines(device,VK_NULL_HANDLE,1,&ci,nullptr,&simulation));
        }

        vs=module(studio::main_vert);
        fs=module(studio::main_frag);
        makeGraphics();
    }

    void makeGraphics() {
        VkPipelineShaderStageCreateInfo stages[]={
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_VERTEX_BIT,vs,"main"},
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_FRAGMENT_BIT,fs,"main"}
        };
        VkVertexInputBindingDescription binding{0,sizeof(Vertex),VK_VERTEX_INPUT_RATE_VERTEX};
        VkVertexInputAttributeDescription attributes[]={
            {0,0,VK_FORMAT_R32G32B32A32_SFLOAT,offsetof(Vertex,x)},
            {1,0,VK_FORMAT_R32G32B32A32_SFLOAT,offsetof(Vertex,r)},
            {2,0,VK_FORMAT_R32G32B32A32_SFLOAT,offsetof(Vertex,u)}
        };
        VkPipelineVertexInputStateCreateInfo vi{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        vi.vertexBindingDescriptionCount=1;
        vi.pVertexBindingDescriptions=&binding;
        vi.vertexAttributeDescriptionCount=3;
        vi.pVertexAttributeDescriptions=attributes;
        VkPipelineInputAssemblyStateCreateInfo ia{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
        ia.topology=VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
        VkViewport viewport{0,0,float(extent.width),float(extent.height),0,1};
        VkRect2D scissor{{0,0},extent};
        VkPipelineViewportStateCreateInfo vp{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
        vp.viewportCount=vp.scissorCount=1;
        vp.pViewports=&viewport;
        vp.pScissors=&scissor;
        VkPipelineRasterizationStateCreateInfo raster{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
        raster.polygonMode=VK_POLYGON_MODE_FILL;
        raster.cullMode=VK_CULL_MODE_NONE;
        raster.lineWidth=1;
        VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
        ms.rasterizationSamples=samples;
        VkPipelineDepthStencilStateCreateInfo ds{VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO};
        ds.depthTestEnable=ds.depthWriteEnable=false;
        ds.depthCompareOp=VK_COMPARE_OP_LESS;
        VkPipelineColorBlendAttachmentState color{};
        color.colorWriteMask=VK_COLOR_COMPONENT_R_BIT|VK_COLOR_COMPONENT_G_BIT|
                             VK_COLOR_COMPONENT_B_BIT|VK_COLOR_COMPONENT_A_BIT;
        color.blendEnable=true; // 粒子颜色相加
        color.srcColorBlendFactor=color.dstColorBlendFactor=VK_BLEND_FACTOR_ONE;
        color.srcAlphaBlendFactor=VK_BLEND_FACTOR_ONE;
        color.dstAlphaBlendFactor=VK_BLEND_FACTOR_ZERO;
        VkPipelineColorBlendStateCreateInfo blend{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};
        blend.attachmentCount=1;
        blend.pAttachments=&color;
        VkGraphicsPipelineCreateInfo pi{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
        pi.stageCount=2;
        pi.pStages=stages;
        pi.pVertexInputState=&vi;
        pi.pInputAssemblyState=&ia;
        pi.pViewportState=&vp;
        pi.pRasterizationState=&raster;
        pi.pMultisampleState=&ms;
        pi.pDepthStencilState=&ds;
        pi.pColorBlendState=&blend;
        pi.layout=layout;
        pi.renderPass=pass;
        VK(vkCreateGraphicsPipelines(device,VK_NULL_HANDLE,1,&pi,nullptr,&graphics));
    }

    // [10] GPU 更新粒子。计算写入和图形读取之间必须建立内存依赖。
    void dispatch() {
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,simulation);
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,layout,0,1,&descriptorSet,0,nullptr);
        vkCmdDispatch(cmd,particleCount/64,1,1);
        VkMemoryBarrier barrier{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        barrier.srcAccessMask=VK_ACCESS_SHADER_WRITE_BIT;
        barrier.dstAccessMask=VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_VERTEX_INPUT_BIT,
                             0,1,&barrier,0,nullptr,0,nullptr);
    }

    void record(const Frame& f, Input in) {
        begin();
        vkCmdPushConstants(cmd,layout,pushStages(),0,sizeof(in),&in);
        dispatch();
        VkClearValue clear[2]{};
        clear[0].color={{.028f,.042f,.09f,1.f}};
        clear[1].depthStencil={1.f,0};
        VkRenderPassBeginInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        rp.renderPass=pass;
        rp.framebuffer=f.framebuffer;
        rp.renderArea.extent=extent;
        rp.clearValueCount=1;
        rp.pClearValues=clear;
        vkCmdBeginRenderPass(cmd,&rp,VK_SUBPASS_CONTENTS_INLINE);
        recordInline();
        vkCmdEndRenderPass(cmd);
        VK(vkEndCommandBuffer(cmd));
    }

    void recordInline() {
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,graphics);
        VkDeviceSize offset=0;
        vkCmdBindVertexBuffers(cmd,0,1,&vertices.handle,&offset);
        vkCmdDraw(cmd,vertexCount,1,0,0);
    }

    // 单帧在途。等栅栏完成再改写 uniform、命令池和共享的颜色或深度附件。
    VkResult draw(float seconds,float x,float y,float press) {
        constexpr uint64_t timeout=100'000'000; // 100 ms
        VkResult result=vkWaitForFences(device,1,&fence,VK_TRUE,timeout);
        if (result!=VK_SUCCESS) return result;
        Input in{float(extent.width),float(extent.height),seconds,press,x-.5f,y-.5f,0,0};
        uint32_t i=0;
        result=vkAcquireNextImageKHR(device,swapchain,timeout,acquired,VK_NULL_HANDLE,&i);
        if (result!=VK_SUCCESS && result!=VK_SUBOPTIMAL_KHR) return result;
        auto& f=frames.at(i);
        record(f,in);
        VkPipelineStageFlags wait=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.waitSemaphoreCount=submit.signalSemaphoreCount=submit.commandBufferCount=1;
        submit.pWaitSemaphores=&acquired;
        submit.pWaitDstStageMask=&wait;
        submit.pCommandBuffers=&cmd;
        submit.pSignalSemaphores=&f.rendered;
        VK(vkResetFences(device,1,&fence));
        VK(vkQueueSubmit(queue,1,&submit,fence));
        VkPresentInfoKHR present{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
        present.waitSemaphoreCount=present.swapchainCount=1;
        present.pWaitSemaphores=&f.rendered;
        present.pSwapchains=&swapchain;
        present.pImageIndices=&i;
        return vkQueuePresentKHR(queue,&present);
    }

    void destroy(Buffer& b) {
        vkDestroyBuffer(device,b.handle,nullptr);
        vkFreeMemory(device,b.memory,nullptr);
        b={};
    }
    void destroy(Image& im) {
        vkDestroyImageView(device,im.view,nullptr);
        vkDestroyImage(device,im.handle,nullptr);
        vkFreeMemory(device,im.memory,nullptr);
        im={};
    }

    // 改变尺寸时保留设备、命令池、顶点、纹理、描述符和计算管线。
    void releaseTargets() {
        for (const Frame& f:frames) {
            vkDestroyFramebuffer(device,f.framebuffer,nullptr);
            vkDestroyImageView(device,f.view,nullptr);
            vkDestroySemaphore(device,f.rendered,nullptr);
        }
        frames.clear();
        vkDestroyPipeline(device,graphics,nullptr);
        vkDestroyRenderPass(device,pass,nullptr);
        destroy(zBuffer);
        destroy(msaa);
        vkDestroySwapchainKHR(device,swapchain,nullptr);
        graphics=VK_NULL_HANDLE;
        pass=VK_NULL_HANDLE;
        swapchain=VK_NULL_HANDLE;
    }

    void resize(ANativeWindow* window, VkExtent2D requested) {
        VK(vkDeviceWaitIdle(device));
        releaseTargets();
        makeSwapchain(window,requested);
        renderTargets();
        makeGraphics();
    }

    ~Scene() {
        if (device) {
            vkDeviceWaitIdle(device);
            vkDestroyCommandPool(device,pool,nullptr);
            vkDestroyFence(device,fence,nullptr);
            vkDestroySemaphore(device,acquired,nullptr);
            releaseTargets();
            vkDestroyPipeline(device,simulation,nullptr);
            vkDestroyPipelineLayout(device,layout,nullptr);
            vkDestroyDescriptorPool(device,descriptorPool,nullptr);
            vkDestroyDescriptorSetLayout(device,setLayout,nullptr);
            vkDestroyShaderModule(device,vs,nullptr);
            vkDestroyShaderModule(device,fs,nullptr);
            vkDestroyShaderModule(device,cs,nullptr);
            vkDestroySampler(device,sampler,nullptr);
            destroy(picture);
            destroy(vertices); destroy(indices); destroy(staging); destroy(uniform);
            vkDestroyDevice(device,nullptr);
        }
        if (surface) vkDestroySurfaceKHR(instance,surface,nullptr);
        if (instance) vkDestroyInstance(instance,nullptr);
    }
};


} // namespace

extern "C" int studio_main(ANativeWindow* window) {
    if (!window) return 1;
    try {
        using Clock = std::chrono::steady_clock;
        auto previous = Clock::now(), deadline = previous;
        unsigned resumes = studio::resume_count();
        double seconds = 0;
        constexpr float duration = 0.f; // 0 表示持续运行，也可指定秒数
        unsigned frames = 0;
        std::unique_ptr<Scene> scene;
        int rebuilds = 0, width = 0, height = 0;
        bool resized = false, rebuild = false;
        while (duration <= 0 || seconds < duration) {
            auto bounds = studio::window_size();
            if (bounds.width <= 0 || bounds.height <= 0) {
                std::this_thread::sleep_for(std::chrono::milliseconds(16));
                previous = deadline = Clock::now();
                continue;
            }
            bool changed = width != bounds.width || height != bounds.height;
            if (changed) rebuilds = 0; // 每个新尺寸单独计算重试次数
            if (!scene || changed || rebuild) {
                width = bounds.width;
                height = bounds.height;
                VkExtent2D requested{uint32_t(width), uint32_t(height)};
                if (scene) {
                    scene->resize(window, requested);
                } else {
                    scene = std::make_unique<Scene>();
                    scene->open(window, requested);
                }
                rebuild = false;
                resized = frames > 0;
                previous = deadline = Clock::now();
            }
            unsigned generation = studio::resume_count();
            auto now = Clock::now();
            // 只跳过跨越暂停的间隔，低帧率时仍按实际耗时推进动画。
            if (generation == resumes) seconds += std::chrono::duration<double>(now - previous).count();
            resumes = generation;
            previous = now;
            auto point = studio::touch();
            VkResult r = scene->draw(float(seconds), point.x, point.y, point.down ? 1.f : 0.f);
            if (r == VK_TIMEOUT || r == VK_NOT_READY) continue;
            if (r == VK_ERROR_OUT_OF_DATE_KHR || r == VK_ERROR_SURFACE_LOST_KHR) {
                if (++rebuilds > 4) check(r,"rebuild");
                if (r == VK_ERROR_SURFACE_LOST_KHR) scene.reset();
                rebuild = true;
                continue;
            }
            if (r != VK_SUBOPTIMAL_KHR) check(r,"draw");
            studio::frame_presented();
            rebuilds = 0;
            ++frames;
            if (resized) {
                LOG("resize frame=%u size=%ux%u presented", frames, scene->extent.width, scene->extent.height);
                resized = false;
            } else if (frames % 300 == 1) {
                LOG("frame=%u vkQueueSubmit=0 vkQueuePresentKHR=%d", frames, int(r));
            }
            // 绝对时间表避免睡眠误差逐帧累积。长时间中断后从当前时刻继续。
            auto interval = std::chrono::nanoseconds(1000000000LL / studio::target_fps());
            deadline += interval;
            auto end = Clock::now();
            if (deadline + interval < end) deadline = end;
            else std::this_thread::sleep_until(deadline);
        }
        LOG("frames=%u", frames);
        return frames ? 0 : 2;
    } catch (const std::exception& e) {
        std::fprintf(stderr, "%s\n", e.what());
        return 3;
    }
}
