// 13 · glTF 与 KTX2 · 查看 loadGltf 中的网格与 loadKtx2 中的纹理数据。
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
    VkPipeline graphics{};
    VkShaderModule vs{}, fs{};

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
        uploadTexture();
        makeDescriptors();
        renderTargets();
        pipelines();
        LOG("lesson=%d GPU=%s queue=%u viewport=%ux%u vertices=%u indices=%u depth=%d mips=%u samples=%d %s",
            13,properties.deviceName,family,extent.width,extent.height,
            vertexCount,indexCount,true,mipLevels,samples,warning.c_str());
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

                family=i;
                gpu=candidate;
                break;
            }
            if (gpu) break;
        }
        if (!gpu) throw std::runtime_error("未找到可呈现的 Vulkan 1.1 图形队列");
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

    void endUpload() {
        VK(vkEndCommandBuffer(cmd));
        VkSubmitInfo info{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        info.commandBufferCount=1;
        info.pCommandBuffers=&cmd;
        VK(vkQueueSubmit(queue,1,&info,VK_NULL_HANDLE));
        VK(vkQueueWaitIdle(queue)); // 仅初始化上传时等待，逐帧同步使用 fence
        destroy(staging);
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

    void write(Buffer& b, const void* data, size_t bytes) {
        void* mapped{};
        VK(vkMapMemory(device,b.memory,0,bytes,0,&mapped));
        std::memcpy(mapped,data,bytes);
        vkUnmapMemory(device,b.memory);
    }

    // [02] 暂存缓冲。先写主机可见内存，再由 GPU 复制到设备本地内存。
    void upload(Buffer& target, const void* data, size_t bytes, VkBufferUsageFlags role) {
        buffer(staging,bytes,VK_BUFFER_USAGE_TRANSFER_SRC_BIT,host);
        write(staging,data,bytes);
        buffer(target,bytes,role | VK_BUFFER_USAGE_TRANSFER_DST_BIT,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        begin();
        VkBufferCopy copy{0,0,bytes};
        vkCmdCopyBuffer(cmd,staging.handle,target.handle,1,&copy);
        VkMemoryBarrier barrier{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        barrier.srcAccessMask=VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask=role==VK_BUFFER_USAGE_INDEX_BUFFER_BIT ? VK_ACCESS_INDEX_READ_BIT
                                                                     : VK_ACCESS_VERTEX_ATTRIBUTE_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_TRANSFER_BIT,VK_PIPELINE_STAGE_VERTEX_INPUT_BIT,0,
                             1,&barrier,0,nullptr,0,nullptr);
        endUpload();
    }


    // [13] 一个 glTF 2.0 八面体和一张独立 KTX2 纹理。只读本文件里的固定布局，
    // 不接收路径、网络数据或其他 JSON。纹理由程序绑定，不使用材质扩展。
    void loadGltf(vector<Vertex>& out, vector<uint16_t>& ids) {
        const string json=R"gltf({
  "asset":{"version":"2.0"},
  "scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0}],
  "meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":1},"indices":2}]}],
  "accessors":[
    {"bufferView":0,"componentType":5126,"count":6,"type":"VEC3","min":[-0.875,-1,-0.875],"max":[0.875,1,0.875]},
    {"bufferView":1,"componentType":5126,"count":6,"type":"VEC2"},
    {"bufferView":2,"componentType":5123,"count":24,"type":"SCALAR"}],
  "bufferViews":[
    {"buffer":0,"byteOffset":0,"byteLength":72,"target":34962},
    {"buffer":0,"byteOffset":72,"byteLength":48,"target":34962},
    {"buffer":0,"byteOffset":120,"byteLength":48,"target":34963}],
  "buffers":[{"byteLength":168,"uri":"data:application/octet-stream;base64,AAAAAAAAgD8AAAAAAAAAAAAAgL8AAAAAAABgPwAAAAAAAAAAAAAAAAAAAAAAAGA/AABgvwAAAAAAAAAAAAAAAAAAAAAAAGC/AAAAPwrXozwAAAA/CtejPAAAgD0AAHA/AABwPwAAcD8AAIA9AABwPwAAcD8AAHA/AAADAAIAAQACAAMAAAAEAAMAAQADAAQAAAAFAAQAAQAEAAUAAAACAAUAAQAFAAIA"}]
})gltf";
        // 唯一的 buffer 内嵌为无填充 Base64。每 4 个字符还原 3 个字节。
        const string digits="ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        auto require=[](bool valid) { if (!valid) throw std::runtime_error("教学 glTF 布局不匹配"); };
        size_t p=json.find("base64,");
        require(p!=string::npos);
        p+=7;
        size_t end=json.find('"',p);
        require(end!=string::npos && end-p==224);
        vector<uint8_t> bytes;
        while (p<end) {
            uint32_t word=0;
            for (int i=0;i<4;++i) {
                size_t n=digits.find(json[p++]);
                require(n<64);
                word=(word<<6)|uint32_t(n);
            }
            for (int shift:{16,8,0}) bytes.push_back(uint8_t(word>>shift));
        }
        // 三个 accessor 按序引用三个紧密排列的 bufferView，没有附加偏移和步长。
        size_t cursor=0;
        auto number=[&](const string& key) {
            size_t pos=json.find(key,cursor);
            require(pos!=string::npos);
            cursor=pos+key.size();
            return std::stoul(json.substr(cursor));
        };
        size_t count[3]{}, offset[3]{};
        for (int i=0;i<3;++i) {
            require(number("\"bufferView\":")==unsigned(i));
            require(number("\"componentType\":")==(i==2 ? 5123u : 5126u));
            count[i]=number("\"count\":");
            require(count[i]==(i==2 ? 24u : 6u));
        }
        size_t stride[]={12,8,2};
        for (int i=0;i<3;++i) {
            offset[i]=number("\"byteOffset\":");
            size_t length=number("\"byteLength\":");
            require(length==count[i]*stride[i] && offset[i]<=bytes.size()-length);
        }
        for (size_t i=0;i<count[0];++i) {
            float xyz[3], uv[2];
            std::memcpy(xyz,bytes.data()+offset[0]+i*12,12);
            std::memcpy(uv,bytes.data()+offset[1]+i*8,8);
            float light=.84f-.16f*xyz[1]+.16f*xyz[0];
            out.push_back({xyz[0],xyz[1],xyz[2],1,light,light,light,1,uv[0],uv[1]});
        }
        ids.resize(count[2]);
        std::memcpy(ids.data(),bytes.data()+offset[2],ids.size()*2);
        for (auto i:ids) require(i<out.size());
    }

    vector<uint8_t> loadKtx2() {
        // 小端 RGBA8。像素按行排在文件末尾。DFD 描述线性 RGB 和直通 alpha。
        constexpr uint32_t B=0xff681b21, C=0xffecd82b, G=0xff4faeff, W=0xffdfffff;
        constexpr uint32_t file[]={
            0x58544bab,0xbb303220,0x0a1a0a0d, // 12 字节 KTX 2.0 标识
            VK_FORMAT_R8G8B8A8_UNORM,1,8,8,0,0,1,1,0,
            104,92,0,0,0,0,0,0, // DFD 偏移及长度，无键值和超压缩全局数据
            196,0,256,0,256,0, // 第 0 级，三个 uint64_t，偏移、大小、未压缩大小
            92,0,0x00580002,0x00010101,0,4,0,
            0x00070000,0,0,255, 0x01070008,0,0,255,
            0x02070010,0,0,255, 0x0f070018,0,0,255,
            W,W,W,W,W,W,W,W,
            B,B,C,C,C,C,B,B,
            B,C,C,B,B,C,C,B,
            C,C,B,G,G,B,C,C,
            C,B,G,W,W,G,B,C,
            B,G,W,B,B,W,G,B,
            G,W,B,C,C,B,W,G,
            W,C,C,C,C,C,C,W
        };
        static_assert(sizeof file==196+256);
        const auto* data=reinterpret_cast<const uint8_t*>(file);
        if (std::memcmp(data,"\xABKTX 20\xBB\r\n\x1A\n",12) ||
            file[3]!=VK_FORMAT_R8G8B8A8_UNORM || file[5]!=8 || file[6]!=8 ||
            file[10]!=1 || file[11]!=0 || file[20]!=196 || file[21]!=0 ||
            file[22]!=8*8*4 || file[23]!=0 || file[24]!=file[22] || file[25]!=0)
            throw std::runtime_error("需要教学用 8×8 未压缩 KTX2");
        return vector<uint8_t>(data+file[20],data+file[20]+file[22]);
    }

    void geometry() {
        vector<Vertex> v;
        vector<uint16_t> ids;
        loadGltf(v,ids);
        vertexCount=uint32_t(v.size());
        indexCount=uint32_t(ids.size());
        upload(vertices,v.data(),v.size()*sizeof(Vertex),VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        if (indexCount) upload(indices,ids.data(),ids.size()*sizeof(uint16_t),VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
    }

    // [04] 每帧把变换矩阵写入统一缓冲。列主序与 GLSL 的 mat4 一致。
    void updateCamera(Input in) {
        float t=in.seconds;
        float rx=0, ry=0, rz=0, zoom=2.75f;
        {
            rx=.38f+.22f*sinf(t*.81f);
            ry=.58f+t*.57f;
            zoom=2.68f;
        }
        ry+=in.x*in.press*(1.9f);
        rx+=in.y*in.press*(1.2f);
        auto rotate=[&](Point p) {
            float x=cosf(ry)*p.x+sinf(ry)*p.z;
            float z=cosf(ry)*p.z-sinf(ry)*p.x;
            float y=cosf(rx)*p.y-sinf(rx)*z;
            return Point{x*cosf(rz)-y*sinf(rz), x*sinf(rz)+y*cosf(rz), sinf(rx)*p.y+cosf(rx)*z};
        };
        float scale=std::min(in.width,in.height)*zoom;
        float mvp[16]{};
        for (int col=0; col<4; ++col) {
            Point p=rotate({float(col==0),float(col==1),float(col==2)});
            float w=p.z+(col==3 ? 3.35f : 0.f);
            mvp[4*col]=p.x*scale/in.width;
            mvp[4*col+1]=p.y*scale/in.height;
            mvp[4*col+2]=(w-(col==3 ? .2f : 0.f))*(10.f/9.8f); // Vulkan 深度 0..1
            mvp[4*col+3]=w;
        }
        write(uniform,mvp,sizeof mvp);
    }

    void image(Image& dst, VkFormat fmt, VkExtent2D size, VkImageUsageFlags usage,
               VkImageAspectFlags aspect, uint32_t levels, VkSampleCountFlagBits count) {
        VkImageCreateInfo ci{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        ci.imageType=VK_IMAGE_TYPE_2D;
        ci.format=fmt;
        ci.extent={size.width,size.height,1};
        ci.mipLevels=levels;
        ci.arrayLayers=1;
        ci.samples=count;
        ci.tiling=VK_IMAGE_TILING_OPTIMAL;
        ci.usage=usage;
        ci.sharingMode=VK_SHARING_MODE_EXCLUSIVE;
        VK(vkCreateImage(device,&ci,nullptr,&dst.handle));
        VkMemoryRequirements required{};
        vkGetImageMemoryRequirements(device,dst.handle,&required);
        dst.memory=allocate(required,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
        VK(vkBindImageMemory(device,dst.handle,dst.memory,0));
        dst.view=makeView(dst.handle,fmt,aspect,levels);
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

    void transition(uint32_t level, uint32_t count, VkImageLayout oldLayout, VkImageLayout newLayout) {
        VkImageMemoryBarrier b{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        b.srcQueueFamilyIndex=b.dstQueueFamilyIndex=VK_QUEUE_FAMILY_IGNORED;
        b.image=picture.handle;
        b.subresourceRange={VK_IMAGE_ASPECT_COLOR_BIT,level,count,0,1};
        b.oldLayout=oldLayout;
        b.newLayout=newLayout;
        bool first=oldLayout==VK_IMAGE_LAYOUT_UNDEFINED;
        bool end=newLayout==VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        if (!first) b.srcAccessMask=oldLayout==VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL ?
                                        VK_ACCESS_TRANSFER_READ_BIT : VK_ACCESS_TRANSFER_WRITE_BIT;
        b.dstAccessMask=end ? VK_ACCESS_SHADER_READ_BIT :
                              (first ? VK_ACCESS_TRANSFER_WRITE_BIT : VK_ACCESS_TRANSFER_READ_BIT);
        vkCmdPipelineBarrier(cmd,first ? VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT,
            end ? VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT : VK_PIPELINE_STAGE_TRANSFER_BIT,0,
            0,nullptr,0,nullptr,1,&b);
    }

    // [05] 先把纹理从缓冲区复制到图像，转成只读布局，再通过采样器访问。
    void uploadTexture() {
        constexpr auto rgba=VK_FORMAT_R8G8B8A8_UNORM;
        auto data=loadKtx2();
        uint32_t size=8;
        buffer(staging,data.size(),VK_BUFFER_USAGE_TRANSFER_SRC_BIT,host);
        write(staging,data.data(),data.size());
        VkImageUsageFlags usage=VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT;
        if (mipLevels>1) usage|=VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        image(picture,rgba,{size,size},usage,VK_IMAGE_ASPECT_COLOR_BIT,mipLevels,VK_SAMPLE_COUNT_1_BIT);
        begin();
        constexpr auto dst=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        constexpr auto read=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        transition(0,mipLevels,VK_IMAGE_LAYOUT_UNDEFINED,dst);
        VkBufferImageCopy copy{};
        copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        copy.imageExtent={size,size,1};
        vkCmdCopyBufferToImage(cmd,staging.handle,picture.handle,dst,1,&copy);

        transition(mipLevels-1,1,dst,read);
        endUpload();
        VkSamplerCreateInfo ci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
        ci.magFilter=ci.minFilter=VK_FILTER_NEAREST;
        ci.mipmapMode=VK_SAMPLER_MIPMAP_MODE_LINEAR;
        ci.addressModeU=ci.addressModeV=ci.addressModeW=VK_SAMPLER_ADDRESS_MODE_REPEAT;
        ci.maxLod=float(mipLevels-1);
        VK(vkCreateSampler(device,&ci,nullptr,&sampler));
    }


    // 描述符只写一次。矩阵更新的是其指向的缓冲区，纹理绑定在 1 号槽位。
    void makeDescriptors() {

        buffer(uniform,16*sizeof(float),VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,host);
        VkDescriptorType type=VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
        VkShaderStageFlags access=VK_SHADER_STAGE_VERTEX_BIT;
        constexpr auto textureType=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        uint32_t count=2;
        VkDescriptorSetLayoutBinding bindings[]={
            {0,type,1,access,nullptr}, {1,textureType,1,VK_SHADER_STAGE_FRAGMENT_BIT,nullptr}
        };
        VkDescriptorSetLayoutCreateInfo ci{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        ci.bindingCount=count;
        ci.pBindings=bindings;
        VK(vkCreateDescriptorSetLayout(device,&ci,nullptr,&setLayout));
        VkDescriptorPoolSize sizes[]={{type,1},{textureType,1}};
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

        VkDescriptorBufferInfo b{uniform.handle,0,VK_WHOLE_SIZE};
        VkDescriptorImageInfo img{sampler,picture.view,VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet updates[2]{};
        for (uint32_t i=0;i<count;++i) {
            updates[i].sType=VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET;
            updates[i].dstSet=descriptorSet;
            updates[i].dstBinding=i;
            updates[i].descriptorCount=1;
            updates[i].descriptorType=bindings[i].descriptorType;
        }
        updates[0].pBufferInfo=&b;
        updates[1].pImageInfo=&img;
        vkUpdateDescriptorSets(device,count,updates,0,nullptr);
    }

    void renderTargets() {
        // [06] 立方体、OBJ 和 glTF 使用深度缓冲。优先选 32 位浮点深度。
        {
            for (VkFormat f:{VK_FORMAT_D32_SFLOAT,VK_FORMAT_D16_UNORM}) {
                VkFormatProperties props{};
                vkGetPhysicalDeviceFormatProperties(gpu,f,&props);
                if (props.optimalTilingFeatures & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT) {
                    depthFormat=f;
                    break;
                }
            }
            if (!depthFormat) throw std::runtime_error("没有可用的深度格式");
            image(zBuffer,depthFormat,extent,VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,
                  VK_IMAGE_ASPECT_DEPTH_BIT,1,VK_SAMPLE_COUNT_1_BIT);
        }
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
        {
            attachments[1].format=depthFormat;
            attachments[1].finalLayout=z.layout;
            attachments[1].storeOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;
            sub.pDepthStencilAttachment=&z;
        }
        VkSubpassDependency dep{};
        dep.srcSubpass=VK_SUBPASS_EXTERNAL;
        dep.dstSubpass=0;
        dep.srcStageMask=dep.dstStageMask=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                                         VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT;
        dep.dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        dep.dstAccessMask|=VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        VkRenderPassCreateInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
        rp.attachmentCount=2;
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
            VkImageView views[]={f.view, zBuffer.view};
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

    void pipelines() {
        VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        if (setLayout) { li.setLayoutCount=1; li.pSetLayouts=&setLayout; }

        VK(vkCreatePipelineLayout(device,&li,nullptr,&layout));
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
        ds.depthTestEnable=ds.depthWriteEnable=true;
        ds.depthCompareOp=VK_COMPARE_OP_LESS;
        VkPipelineColorBlendAttachmentState color{};
        color.colorWriteMask=VK_COLOR_COMPONENT_R_BIT|VK_COLOR_COMPONENT_G_BIT|
                             VK_COLOR_COMPONENT_B_BIT|VK_COLOR_COMPONENT_A_BIT;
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

    void record(const Frame& f, Input in) {
        begin();
        VkClearValue clear[2]{};
        clear[0].color={{.028f,.042f,.09f,1.f}};
        clear[1].depthStencil={1.f,0};
        VkRenderPassBeginInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        rp.renderPass=pass;
        rp.framebuffer=f.framebuffer;
        rp.renderArea.extent=extent;
        rp.clearValueCount=2;
        rp.pClearValues=clear;
        vkCmdBeginRenderPass(cmd,&rp,VK_SUBPASS_CONTENTS_INLINE);
        recordInline();
        vkCmdEndRenderPass(cmd);
        VK(vkEndCommandBuffer(cmd));
    }

    void recordInline() {
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,graphics);
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,
                                              layout,0,1,&descriptorSet,0,nullptr);
        VkDeviceSize offset=0;
        vkCmdBindVertexBuffers(cmd,0,1,&vertices.handle,&offset);
        if (indexCount) {
            vkCmdBindIndexBuffer(cmd,indices.handle,0,VK_INDEX_TYPE_UINT16);
            uint32_t instanceCount=1;
            vkCmdDrawIndexed(cmd,indexCount,instanceCount,0,0,0);
        } else vkCmdDraw(cmd,vertexCount,1,0,0);
    }

    // 单帧在途。等栅栏完成再改写 uniform、命令池和共享的颜色或深度附件。
    VkResult draw(float seconds,float x,float y,float press) {
        constexpr uint64_t timeout=100'000'000; // 100 ms
        VkResult result=vkWaitForFences(device,1,&fence,VK_TRUE,timeout);
        if (result!=VK_SUCCESS) return result;
        Input in{float(extent.width),float(extent.height),seconds,press,x-.5f,y-.5f,0,0};
        updateCamera(in);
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
            vkDestroyPipelineLayout(device,layout,nullptr);
            vkDestroyDescriptorPool(device,descriptorPool,nullptr);
            vkDestroyDescriptorSetLayout(device,setLayout,nullptr);
            vkDestroyShaderModule(device,vs,nullptr);
            vkDestroyShaderModule(device,fs,nullptr);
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
