// Vulkan Course • 所有 C++、GLSL 和模型数据都在这里。
// 独立 APK 从 android_main 开始。编辑器预览用同一份 Course::open 和 draw。
#include <vulkan/vulkan.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#ifdef COURSE_APK
#include <android_native_app_glue.h>
#endif
#include <algorithm>
#include <array>
#include <chrono>
#include <cmath>
#include <cstring>
#include <future>
#include <memory>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

constexpr int lesson = 1;
static_assert(lesson >= 1 && lesson <= 13);
// 1 顶点缓冲  2 暂存复制  3 索引绘制  4 统一缓冲  5 纹理采样
// 6 深度测试  7 加载模型  8 多级纹理  9 多重采样  10 计算着色器
// 11 实例绘制  12 多线程录制  13 glTF 与 KTX2 资产

// 以下 5 段原始字符串由 CMake 在构建时交给 NDK glslc，修改后重新编译即可。
// 顶点由缓冲区提供，而不是在着色器里写死。每个属性占 16 字节。
constexpr char basicVert[] = R"glsl(#version 450
layout(location=0) in vec4 position;
layout(location=1) in vec4 color;
layout(location=2) in vec4 texcoord;
layout(location=0) out vec4 tint;
layout(location=1) out vec3 uv;
layout(push_constant) uniform Input { vec4 view; vec4 touch; } pc;

mat2 rotate(float angle) {
    float c=cos(angle), s=sin(angle);
    return mat2(c,s,-s,c);
}

void main() {
    vec2 p = position.xy;
    tint = color;
    float t=pc.view.z, lessonId=pc.touch.z, id=float(gl_InstanceIndex);
    if (lessonId == 11.0) {
        // 实例 0 位于中心。其他星星共用一个网格，公转和自转独立。
        float angle=(id-1.0)*6.2831853/12.0 + t*0.32;
        float scale=id==0.0 ? 0.40 : 0.156+0.02*sin(2.0*t+id);
        p=rotate(t*(0.50+id*0.11) + id)*p*scale;
        if (id>0.0) p+=0.75*vec2(cos(angle),sin(angle));
        vec3 hue=id==0.0 ? vec3(1,0.53,0.10) : 0.55+0.45*cos(id*0.52+vec3(0,2,4));
        tint.rgb=mix(vec3(1),hue,texcoord.x);
    } else if (lessonId == 12.0) {
        // 两条次级命令缓冲分别推送 0 或 1。两组叶片反向旋转。
        bool outer=pc.touch.w>0.5;
        float angle=id*6.2831853/24.0+t*(outer ? 0.38 : -0.62);
        p.y*=outer ? 1.0 : -0.56;
        p.x+= (outer ? 0.74 : 0.33) + 0.032*sin(5.0*angle+t*2.0);
        p=rotate(angle)*p;
        vec3 hue=outer ? vec3(0.10,0.98,0.87) : vec3(1.0,0.70,0.15);
        tint.rgb=mix(outer ? vec3(0.26,0.16,0.89) : vec3(0.96,0.10,0.32),hue,texcoord.x);
    } else if (lessonId != 10.0) {
        p=rotate(lessonId==2.0 ? t*0.48 : sin(t)*0.21)*p;
    }
    vec2 ratio = min(pc.view.x,pc.view.y) / pc.view.xy;
    gl_Position = vec4(p * ratio + pc.touch.xy * pc.view.w * 0.74, 0, 1);
    uv = texcoord.xyz;
}
)glsl";

constexpr char cameraVert[] = R"glsl(#version 450
layout(location=0) in vec4 position;
layout(location=1) in vec4 color;
layout(location=2) in vec4 texcoord;
layout(location=0) out vec4 tint;
layout(location=1) out vec3 uv;
layout(set=0,binding=0) uniform Camera { mat4 mvp; } camera;

void main() {
    gl_Position = camera.mvp * position;
    tint = color;
    uv = texcoord.xyz;
}
)glsl";

constexpr char colorFrag[] = R"glsl(#version 450
layout(location=0) in vec4 tint;
layout(location=1) in vec3 uv;
layout(location=0) out vec4 outColor;
void main() {
    // 第 10 课把四边形变成柔和的小光点。
    float glow = uv.z > 1.5 ? exp(-5.0 * dot(uv.xy,uv.xy)) : 1.0;
    outColor = vec4(tint.rgb * glow, 1.0);
}
)glsl";

constexpr char sampleFrag[] = R"glsl(#version 450
layout(location=0) in vec4 tint;
layout(location=1) in vec3 uv;
layout(location=0) out vec4 outColor;
layout(set=0,binding=1) uniform sampler2D picture;
void main() {
    vec3 rgb = texture(picture, uv.xy).rgb * tint.rgb;
    if (uv.z > 0.5) {
        // 第 8 课以颜色标示采样器选取的层级，远处的纹理使用更小的图像。
        float lod = textureQueryLod(picture, uv.xy).x;
        rgb *= mix(vec3(0.14, 0.95, 1), vec3(1, 0.29, 0.65), clamp(lod/5.0,0.0,1.0));
    }
    outColor = vec4(rgb,1);
}
)glsl";

constexpr char swarmComp[] = R"glsl(#version 450
layout(local_size_x=64) in;
struct Vertex { vec4 position; vec4 color; vec4 texcoord; };
layout(set=0,binding=0,std430) writeonly buffer Particles { Vertex points[]; };
layout(push_constant) uniform Input { vec4 view; vec4 touch; } pc;

void main() {
    uint id = gl_GlobalInvocationID.x;
    float t = pc.view.z;
    float a = float(id) * 2.39996323;
    float r = 0.07 + 0.78 * sqrt((float(id)+0.5)/1024.0);
    float spin = a + 1.55*t/(0.5+r);
    float radius = r + 0.06*sin(6.0*spin - t*2.0 + 9.0*r);
    vec2 center = radius*vec2(cos(spin),sin(spin));
    float sparkle = 0.5 + 0.5*cos(a*13.0 + 3.1*t);
    vec3 color = mix(vec3(0.10,1.0,0.83),vec3(0.76,0.20,1.0),r);
    color = mix(color, vec3(1.0,0.56,0.14),pow(sparkle,14.0));
    // 一个工作项写入六个顶点，形成一个朝向屏幕的粒子。
    for (uint j=0; j<6; ++j) {
        vec2 corner = vec2(j==1 || j==2 || j==4 ? 1 : -1, j==2 || j>=4 ? 1 : -1);
        uint dst = 6*id + j;
        points[dst].position = vec4(center + corner*(0.012+0.031*sparkle),0,1);
        points[dst].color = vec4(color*(0.5+0.45*sparkle),1);
        points[dst].texcoord = vec4(corner,2,0);
    }
}
)glsl";

namespace {
using std::vector;
using std::string;
using std::to_string;
#define LOG(...) __android_log_print(ANDROID_LOG_INFO, "CourseVK", __VA_ARGS__)
void check(VkResult result, const char* call) {
    if (result != VK_SUCCESS)
        throw std::runtime_error(string(call)+" VkResult="+to_string(result));
}
#define VK(call) check(call, #call)

const uint32_t basicSPV[] =
#include "basicVert.inc"
;
const uint32_t cameraSPV[] =
#include "cameraVert.inc"
;
const uint32_t colorSPV[] =
#include "colorFrag.inc"
;
const uint32_t sampleSPV[] =
#include "sampleFrag.inc"
;
const uint32_t swarmSPV[] =
#include "swarmComp.inc"
;

struct Vertex {
    float x, y, z, w = 1;
    float r, g, b, a = 1;
    float u = 0, v = 0, mode = 0, reserved = 0;
};
static_assert(sizeof(Vertex) == 48);
struct Input { float width, height, seconds, press, x, y, stage, reserved; };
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

struct Course {
    int stage;
    bool textured() const { return stage == 5 || stage == 6 || stage == 8 || stage==13; }
    bool depth() const { return stage == 6 || stage == 7 || stage==13; }
    bool camera() const { return (stage >= 4 && stage <= 9) || stage==13; }
    bool compute() const { return stage == 10; }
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
    VkCommandPool threadPools[2]{};
    VkCommandBuffer secondary[2]{};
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

    void open(ANativeWindow* window, int selected, VkExtent2D requested = {}) {
        stage = selected;
        if (stage < 1 || stage > 13) throw std::runtime_error("课程编号应为 1 到 13");
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName = "Vulkan Course";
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
        if (textured()) uploadTexture();
        makeDescriptors();
        renderTargets();
        pipelines();
        LOG("lesson=%d GPU=%s queue=%u viewport=%ux%u vertices=%u indices=%u depth=%d mips=%u samples=%d %s",
            stage,properties.deviceName,family,extent.width,extent.height,
            vertexCount,indexCount,depth(),mipLevels,samples,warning.c_str());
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
                if (compute() && !(bits & VK_QUEUE_COMPUTE_BIT)) continue;
                family=i;
                gpu=candidate;
                break;
            }
            if (gpu) break;
        }
        if (!gpu) throw std::runtime_error(compute() ? "当前设备没有同时支持图形、呈现与计算的队列"
                                                    : "未找到可呈现的 Vulkan 1.1 图形队列");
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
        if (stage==12) {
            ai.level=VK_COMMAND_BUFFER_LEVEL_SECONDARY;
            for (int i=0;i<2;++i) {
                VK(vkCreateCommandPool(device,&pi,nullptr,&threadPools[i]));
                ai.commandPool=threadPools[i];
                VK(vkAllocateCommandBuffers(device,&ai,&secondary[i]));
            }
        }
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
        if (stage==1) {
            buffer(target,bytes,role,host);
            write(target,data,bytes);
            return;
        }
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


    // [07] 加载网格。这个 OBJ 用 12 个位置和 20 个三角面定义正二十面体。
    // 只解析本示例需要的 v 和三角形 f；OBJ 的位置编号从 1 开始。
    void loadObj(vector<Vertex>& verts, vector<uint16_t>& ids) {
        const char* obj=R"obj(
v -1 1.618 0
v 1 1.618 0
v -1 -1.618 0
v 1 -1.618 0
v 0 -1 1.618
v 0 1 1.618
v 0 -1 -1.618
v 0 1 -1.618
v 1.618 0 -1
v 1.618 0 1
v -1.618 0 -1
v -1.618 0 1
f 1 12 6
f 1 6 2
f 1 2 8
f 1 8 11
f 1 11 12
f 2 6 10
f 6 12 5
f 12 11 3
f 11 8 7
f 8 2 9
f 4 10 5
f 4 5 3
f 4 3 7
f 4 7 9
f 4 9 10
f 5 10 6
f 3 5 12
f 7 3 11
f 9 7 8
f 10 9 2
)obj";
        vector<Point> positions;
        std::istringstream input(obj);
        string tag;
        while (input >> tag) {
            if (tag=="v") {
                Point p{};
                if (!(input >> p.x >> p.y >> p.z)) throw std::runtime_error("OBJ 顶点格式错误");
                positions.push_back(p);
            } else if (tag=="f") {
                float h = float(ids.size()/3)*2.4f;
                for (int k=0;k<3;++k) {
                    size_t i=0;
                    if (!(input>>i) || i==0 || i>positions.size() || verts.size()>=65535)
                        throw std::runtime_error("OBJ 三角面引用了不存在的顶点");
                    Point p=positions[i-1];
                    // 每个面使用独立的颜色，重复的位置也保留独立的顶点。
                    ids.push_back(uint16_t(verts.size()));
                    float light = 0.94f - p.y*0.11f;
                    verts.push_back({p.x*.51f,p.y*.51f,p.z*.51f,1,
                                     (.44f+.32f*cosf(h))*light,(.61f+.26f*sinf(h))*light,.92f*light});
                }
            } else throw std::runtime_error("示例只接受 v 和三角形 f");
        }
        if (ids.empty()) throw std::runtime_error("OBJ 缺少三角面");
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
        auto quad=[&](Point a, Point b, Point c, Point d, float light=1.0f) {
            float repeat=stage==8 ? 7.0f : 1.0f;
            auto start=uint16_t(v.size());
            auto vertex=[&](Point p,float x,float y) {
                v.push_back({p.x,p.y,p.z,1,light,light,light,1,x*repeat,y*repeat,stage==8?1.f:0.f});
            };
            vertex(a,0,0); vertex(b,1,0); vertex(c,1,1); vertex(d,0,1);
            for (int k:{0,1,2,0,2,3}) ids.push_back(uint16_t(start+k));
        };
        if (stage==1) {
            v={{0,-.85f,0,1,.16f,1,.79f},{-.82f,.61f,0,1,.58f,.20f,1},
               {.82f,.61f,0,1,1,.37f,.35f}};
        } else if (stage==2) {
            for (int i=0;i<8;++i) {
                float angle=tau*i/8;
                v.push_back({0,0,0,1,1,.94f,.45f});
                v.push_back({.90f*cosf(angle),.90f*sinf(angle),0,1,1,.22f,.34f});
                v.push_back({.58f*cosf(angle+.72f),.58f*sinf(angle+.72f),0,1,.55f,.21f,.98f});
            }
        } else if (stage==3) {
            // [03] 四个顶点和六个索引。两个三角形共享对角线上的两个顶点。
            v={{-.62f,-.62f,0,1,.10f,.95f,.91f},{.62f,-.62f,0,1,.27f,.33f,1},
               {.62f,.62f,0,1,1,.20f,.60f},{-.62f,.62f,0,1,1,.76f,.15f}};
            ids={0,1,2,0,2,3};
        } else if (stage==4 || stage==9) {
            int n=stage==4 ? 10 : 48;
            for (int i=0;i<n;++i) {
                float t=tau*i/n;
                float outer=(i%2) ? .72f : .98f;
                float inner=(stage==4) ? .36f : .48f+.045f*sinf(3*t);
                v.push_back({outer*cosf(t),outer*sinf(t),0,1,
                             .53f+.43f*cosf(t),.59f+.4f*sinf(2*t),1});
                v.push_back({inner*cosf(t+.12f),inner*sinf(t+.12f),0,1,.06f,.98f,.76f});
                int k=2*i, next=2*((i+1)%n);
                for (int j:{k,k+1,next,next,k+1,next+1}) ids.push_back(uint16_t(j));
            }
        } else if (stage==5) {
            quad({-1,-1,0},{1,-1,0},{1,1,0},{-1,1,0});
        } else if (stage==6) {
            // 立方体的六面各有独立 UV。遮挡关系由深度缓冲决定。
            constexpr float s=.70f;
            quad({-s,-s,-s},{s,-s,-s},{s,s,-s},{-s,s,-s});
            quad({s,-s,s},{-s,-s,s},{-s,s,s},{s,s,s},.84f);
            quad({s,-s,-s},{s,-s,s},{s,s,s},{s,s,-s},.70f);
            quad({-s,-s,s},{-s,-s,-s},{-s,s,-s},{-s,s,s},.85f);
            quad({-s,-s,s},{s,-s,s},{s,-s,-s},{-s,-s,-s},.95f);
            quad({-s,s,-s},{s,s,-s},{s,s,s},{-s,s,s},.63f);
        } else if (stage==13) {
            loadGltf(v,ids);
        } else if (stage==7) {
            loadObj(v,ids);
        } else if (stage==8) {
            quad({-1.40f,-2.08f,0},{1.40f,-2.08f,0},{1.40f,2.08f,0},{-1.40f,2.08f,0});
        } else if (stage==11) {
            // 中心顶点与十个轮廓顶点组成五角星。u 从中心的 0 插值到外圈的 1。
            v.push_back({0,0,0,1,1,1,1});
            for (int i=0;i<10;++i) {
                float a=tau*i/10, r=i%2 ? .46f : 1.f;
                v.push_back({r*sinf(a),-r*cosf(a),0,1,1,1,1,1,1});
                for (int k:{0,i+1,(i+1)%10+1}) ids.push_back(uint16_t(k));
            }
        } else if (stage==12) {
            quad({-.16f,-.055f,0},{.06f,-.07f,0},{.18f,.09f,0},{-.05f,.04f,0});
        } else {
            // 数据由计算着色器写入，同一块内存随后作为顶点缓冲使用。
            vertexCount=particleCount*6;
            buffer(vertices,vertexCount*sizeof(Vertex),VK_BUFFER_USAGE_VERTEX_BUFFER_BIT |
                   VK_BUFFER_USAGE_STORAGE_BUFFER_BIT,VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT);
            return;
        }
        vertexCount=uint32_t(v.size());
        indexCount=uint32_t(ids.size());
        upload(vertices,v.data(),v.size()*sizeof(Vertex),VK_BUFFER_USAGE_VERTEX_BUFFER_BIT);
        if (indexCount) upload(indices,ids.data(),ids.size()*sizeof(uint16_t),VK_BUFFER_USAGE_INDEX_BUFFER_BIT);
    }

    // [04] 每帧把变换矩阵写入统一缓冲。列主序与 GLSL 的 mat4 一致。
    void updateCamera(Input in) {
        float t=in.seconds;
        float rx=0, ry=0, rz=0, zoom=2.75f;
        if (stage==4) { ry=.6f*sinf(t); rz=.64f*t; }
        if (stage==5) { rz=.08f*sinf(t); ry=.23f*sinf(t*.68f); zoom=2.40f; }
        if (depth()) {
            rx=.38f+.22f*sinf(t*.81f);
            ry=.58f+t*.57f;
            zoom=stage==6 ? 2.06f : 2.68f;
        }
        if (stage==8) { rx=-1.16f+.045f*sinf(t*.75f); zoom=2.12f; }
        if (stage==9) { rz=.39f*t; zoom=2.88f; }
        ry+=in.x*in.press*(stage==8?.14f:1.9f);
        rx+=in.y*in.press*(stage==8?.15f:1.2f);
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
            mvp[4*col+1]=p.y*scale/in.height-(stage==8 ? .41f*w : 0.f);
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

    // 用代码生成 RGBA8 图像。第 5、6 课为夕阳山峦，第 8 课为高频棋盘。
    vector<uint8_t> pixels() {
        vector<uint8_t> data(textureSize*textureSize*4);
        for (unsigned y=0;y<textureSize;++y) for (unsigned x=0;x<textureSize;++x) {
            float u=(x+.5f)/textureSize,v=(y+.5f)/textureSize;
            Point c{.19f+v,.14f+.42f*v,.58f+.25f*v};
            if (hypotf(u-.56f,v-.39f)<.24f) c={1,.96f-.71f*v,.4f};
            if (v>.47f+.10f*sinf(7*u)+.04f*sinf(22*u)) c={.67f,.27f,.61f};
            if (v>.54f+.11f*sinf(9*u+4)+.03f*cosf(42*u)) c={.33f,.16f,.53f};
            if (v>.68f+.09f*cosf(6*u)+.03f*sinf(33*u)) c={.12f,.12f,.32f};
            if (v>.80f+.06f*sinf(6*u+3)) c={.06f,.07f,.18f};
            if (std::min({u,v,1-u,1-v})<.018f) c={1,.73f,.55f};
            if (stage==8) {
                float tile=(((x/32)^(y/32))&1u) ? 1.f : .20f;
                if (x%32==0 || y%32==0) tile=.055f;
                c={tile,tile,tile};
            }
            size_t offset=(y*textureSize+x)*4;
            for (float f:{c.x,c.y,c.z,1.f}) data[offset++]=uint8_t(255*std::clamp(f,0.f,1.f));
        }
        return data;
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
        VkFormatProperties features{};
        vkGetPhysicalDeviceFormatProperties(gpu,rgba,&features);
        VkFormatFeatureFlags required=VK_FORMAT_FEATURE_BLIT_SRC_BIT | VK_FORMAT_FEATURE_BLIT_DST_BIT |
                                       VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT;
        if (stage==8) {
            if ((features.optimalTilingFeatures & required)==required) {
                for (unsigned n=textureSize;n>1;n>>=1) ++mipLevels;
            } else warning="不支持线性 blit，已使用单级纹理";
        }
        auto data=stage==13 ? loadKtx2() : pixels();
        uint32_t size=stage==13 ? 8 : textureSize;
        buffer(staging,data.size(),VK_BUFFER_USAGE_TRANSFER_SRC_BIT,host);
        write(staging,data.data(),data.size());
        VkImageUsageFlags usage=VK_IMAGE_USAGE_TRANSFER_DST_BIT|VK_IMAGE_USAGE_SAMPLED_BIT;
        if (mipLevels>1) usage|=VK_IMAGE_USAGE_TRANSFER_SRC_BIT;
        image(picture,rgba,{size,size},usage,VK_IMAGE_ASPECT_COLOR_BIT,mipLevels,VK_SAMPLE_COUNT_1_BIT);
        begin();
        constexpr auto dst=VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        constexpr auto src=VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        constexpr auto read=VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        transition(0,mipLevels,VK_IMAGE_LAYOUT_UNDEFINED,dst);
        VkBufferImageCopy copy{};
        copy.imageSubresource={VK_IMAGE_ASPECT_COLOR_BIT,0,0,1};
        copy.imageExtent={size,size,1};
        vkCmdCopyBufferToImage(cmd,staging.handle,picture.handle,dst,1,&copy);

        // [08] 生成 mip 链。每次把上一层缩小到一半，直到 1×1。
        int side=int(size);
        for (uint32_t i=1;i<mipLevels;++i) {
            transition(i-1,1,dst,src);
            VkImageBlit blit{};
            blit.srcSubresource={VK_IMAGE_ASPECT_COLOR_BIT,i-1,0,1};
            blit.dstSubresource={VK_IMAGE_ASPECT_COLOR_BIT,i,0,1};
            blit.srcOffsets[1]={side,side,1};
            side/=2;
            blit.dstOffsets[1]={side,side,1};
            vkCmdBlitImage(cmd,picture.handle,src,picture.handle,dst,1,&blit,VK_FILTER_LINEAR);
            transition(i-1,1,src,read);
        }
        transition(mipLevels-1,1,dst,read);
        endUpload();
        VkSamplerCreateInfo ci{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
        ci.magFilter=ci.minFilter=stage==13 ? VK_FILTER_NEAREST : VK_FILTER_LINEAR;
        ci.mipmapMode=VK_SAMPLER_MIPMAP_MODE_LINEAR;
        ci.addressModeU=ci.addressModeV=ci.addressModeW=VK_SAMPLER_ADDRESS_MODE_REPEAT;
        ci.maxLod=float(mipLevels-1);
        VK(vkCreateSampler(device,&ci,nullptr,&sampler));
    }


    // 描述符只写一次。矩阵更新的是其指向的缓冲区，纹理绑定在 1 号槽位。
    void makeDescriptors() {
        if (!camera() && !compute()) return;
        if (camera()) buffer(uniform,16*sizeof(float),VK_BUFFER_USAGE_UNIFORM_BUFFER_BIT,host);
        VkDescriptorType type=compute() ? VK_DESCRIPTOR_TYPE_STORAGE_BUFFER : VK_DESCRIPTOR_TYPE_UNIFORM_BUFFER;
        VkShaderStageFlags access=compute() ? VK_SHADER_STAGE_COMPUTE_BIT : VK_SHADER_STAGE_VERTEX_BIT;
        constexpr auto textureType=VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        uint32_t count=textured() ? 2 : 1;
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

        VkDescriptorBufferInfo b{compute() ? vertices.handle : uniform.handle,0,VK_WHOLE_SIZE};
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
        if (depth()) {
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
        // [09] 根据目标格式和帧缓冲能力选择 4×、2× 或 1×。
        if (stage==9) {
            VkImageFormatProperties props{};
            VK(vkGetPhysicalDeviceImageFormatProperties(gpu,format,VK_IMAGE_TYPE_2D,VK_IMAGE_TILING_OPTIMAL,
                VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,0,&props));
            samples=VK_SAMPLE_COUNT_1_BIT;
            auto supported=props.sampleCounts & properties.limits.framebufferColorSampleCounts;
            if (supported & VK_SAMPLE_COUNT_4_BIT) samples=VK_SAMPLE_COUNT_4_BIT;
            else if (supported & VK_SAMPLE_COUNT_2_BIT) samples=VK_SAMPLE_COUNT_2_BIT;
            if (samples!=VK_SAMPLE_COUNT_4_BIT) warning="4× MSAA 不可用，实际采用 "+to_string(samples)+"×";
            if (samples>1) image(msaa,format,extent,VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT,
                                 VK_IMAGE_ASPECT_COLOR_BIT,1,samples);
        }

        // 附件 0 为颜色；附件 1 按课程选用深度或单采样呈现图像。
        VkAttachmentDescription attachments[2]{};
        auto& color=attachments[0];
        color.format=format;
        color.samples=samples;
        color.loadOp=VK_ATTACHMENT_LOAD_OP_CLEAR;
        color.storeOp=samples>1 ? VK_ATTACHMENT_STORE_OP_DONT_CARE : VK_ATTACHMENT_STORE_OP_STORE;
        color.stencilLoadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        color.stencilStoreOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;
        color.initialLayout=VK_IMAGE_LAYOUT_UNDEFINED;
        color.finalLayout=samples>1 ? VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL : VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        attachments[1]=color;
        VkAttachmentReference out{0,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        VkAttachmentReference z{1,VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL};
        VkAttachmentReference resolve{1,VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        VkSubpassDescription sub{};
        sub.pipelineBindPoint=VK_PIPELINE_BIND_POINT_GRAPHICS;
        sub.colorAttachmentCount=1;
        sub.pColorAttachments=&out;
        if (depth()) {
            attachments[1].format=depthFormat;
            attachments[1].finalLayout=z.layout;
            attachments[1].storeOp=VK_ATTACHMENT_STORE_OP_DONT_CARE;
            sub.pDepthStencilAttachment=&z;
        } else if (samples>1) {
            attachments[1].samples=VK_SAMPLE_COUNT_1_BIT;
            attachments[1].loadOp=VK_ATTACHMENT_LOAD_OP_DONT_CARE;
            attachments[1].storeOp=VK_ATTACHMENT_STORE_OP_STORE;
            attachments[1].finalLayout=VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
            sub.pResolveAttachments=&resolve;
        }
        VkSubpassDependency dep{};
        dep.srcSubpass=VK_SUBPASS_EXTERNAL;
        dep.dstSubpass=0;
        dep.srcStageMask=dep.dstStageMask=VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                                         VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT;
        dep.dstAccessMask=VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        if (depth()) dep.dstAccessMask|=VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        VkRenderPassCreateInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
        rp.attachmentCount=depth() || samples>1 ? 2 : 1;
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
            VkImageView views[]={samples>1 ? msaa.view : f.view, depth() ? zBuffer.view : f.view};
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
        return VK_SHADER_STAGE_VERTEX_BIT | (compute() ? VK_SHADER_STAGE_COMPUTE_BIT : 0);
    }

    void pipelines() {
        VkPushConstantRange range{pushStages(),0,sizeof(Input)};
        VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        if (setLayout) { li.setLayoutCount=1; li.pSetLayouts=&setLayout; }
        if (!camera()) { li.pushConstantRangeCount=1; li.pPushConstantRanges=&range; }
        VK(vkCreatePipelineLayout(device,&li,nullptr,&layout));
        if (compute()) {
            cs=module(swarmSPV);
            VkComputePipelineCreateInfo ci{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
            ci.stage={VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO,nullptr,0,VK_SHADER_STAGE_COMPUTE_BIT,cs,"main"};
            ci.layout=layout;
            VK(vkCreateComputePipelines(device,VK_NULL_HANDLE,1,&ci,nullptr,&simulation));
        }

        vs=camera() ? module(cameraSPV) : module(basicSPV);
        fs=textured() ? module(sampleSPV) : module(colorSPV);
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
        ds.depthTestEnable=ds.depthWriteEnable=depth();
        ds.depthCompareOp=VK_COMPARE_OP_LESS;
        VkPipelineColorBlendAttachmentState color{};
        color.colorWriteMask=VK_COLOR_COMPONENT_R_BIT|VK_COLOR_COMPONENT_G_BIT|
                             VK_COLOR_COMPONENT_B_BIT|VK_COLOR_COMPONENT_A_BIT;
        color.blendEnable=compute(); // 粒子颜色相加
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

    // [12] 两个线程各自录制一个图层。命令池不能并发访问，工作线程独占自己的池。
    void recordLayer(int layer, VkFramebuffer framebuffer, Input in) {
        VK(vkResetCommandPool(device,threadPools[layer],0));
        VkCommandBuffer part=secondary[layer];
        VkCommandBufferInheritanceInfo inherit{VK_STRUCTURE_TYPE_COMMAND_BUFFER_INHERITANCE_INFO};
        inherit.renderPass=pass;
        inherit.subpass=0;
        inherit.framebuffer=framebuffer;
        VkCommandBufferBeginInfo bi{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        bi.flags=VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT | VK_COMMAND_BUFFER_USAGE_RENDER_PASS_CONTINUE_BIT;
        bi.pInheritanceInfo=&inherit;
        VK(vkBeginCommandBuffer(part,&bi));
        // 次级缓冲必须自行绑定管线和顶点、索引缓冲。
        in.reserved=float(layer);
        vkCmdPushConstants(part,layout,pushStages(),0,sizeof(in),&in);
        vkCmdBindPipeline(part,VK_PIPELINE_BIND_POINT_GRAPHICS,graphics);
        VkDeviceSize offset=0;
        vkCmdBindVertexBuffers(part,0,1,&vertices.handle,&offset);
        vkCmdBindIndexBuffer(part,indices.handle,0,VK_INDEX_TYPE_UINT16);
        vkCmdDrawIndexed(part,indexCount,24,0,0,0);
        VK(vkEndCommandBuffer(part));
    }

    void record(const Frame& f, Input in) {
        begin();
        if (!camera() && stage!=12) vkCmdPushConstants(cmd,layout,pushStages(),0,sizeof(in),&in);
        if (compute()) dispatch();
        VkClearValue clear[2]{};
        clear[0].color={{.028f,.042f,.09f,1.f}};
        clear[1].depthStencil={1.f,0};
        VkRenderPassBeginInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        rp.renderPass=pass;
        rp.framebuffer=f.framebuffer;
        rp.renderArea.extent=extent;
        rp.clearValueCount=depth() ? 2 : 1;
        rp.pClearValues=clear;
        if (stage==12) {
            // 主线程和工作线程并行录制，get 等待完成并传播异常。提交仍由主线程完成。
            auto worker=std::async(std::launch::async,&Course::recordLayer,this,1,f.framebuffer,in);
            recordLayer(0,f.framebuffer,in);
            worker.get();
            vkCmdBeginRenderPass(cmd,&rp,VK_SUBPASS_CONTENTS_SECONDARY_COMMAND_BUFFERS);
            vkCmdExecuteCommands(cmd,2,secondary);
        } else {
            vkCmdBeginRenderPass(cmd,&rp,VK_SUBPASS_CONTENTS_INLINE);
            recordInline();
        }
        vkCmdEndRenderPass(cmd);
        VK(vkEndCommandBuffer(cmd));
    }

    void recordInline() {
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,graphics);
        if (camera()) vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_GRAPHICS,
                                              layout,0,1,&descriptorSet,0,nullptr);
        VkDeviceSize offset=0;
        vkCmdBindVertexBuffers(cmd,0,1,&vertices.handle,&offset);
        if (indexCount) {
            vkCmdBindIndexBuffer(cmd,indices.handle,0,VK_INDEX_TYPE_UINT16);
            // [11] 一次索引绘制提交 13 颗星，顶点着色器按 gl_InstanceIndex 计算各自变换。
            uint32_t instanceCount=stage==11 ? 13 : 1;
            vkCmdDrawIndexed(cmd,indexCount,instanceCount,0,0,0);
        } else vkCmdDraw(cmd,vertexCount,1,0,0);
    }

    // 单帧在途。等栅栏完成再改写 uniform、命令池和共享的颜色或深度附件。
    VkResult draw(float seconds,float x,float y,float press) {
        constexpr uint64_t timeout=100'000'000; // 100 ms
        VkResult result=vkWaitForFences(device,1,&fence,VK_TRUE,timeout);
        if (result!=VK_SUCCESS) return result;
        Input in{float(extent.width),float(extent.height),seconds,press,x-.5f,y-.5f,float(stage),0};
        if (camera()) updateCamera(in);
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

    ~Course() {
        if (device) {
            vkDeviceWaitIdle(device);
            vkDestroyCommandPool(device,pool,nullptr);
            for (auto p:threadPools) if (p) vkDestroyCommandPool(device,p,nullptr);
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


// 两种入口都通过这个会话绘制。窗口失效时重建资源，只有呈现成功才递增帧号。
struct Session {
    std::unique_ptr<Course> course;
    ANativeWindow* window{};
    int stage{};
    uint64_t frameId{};

    void close() {
        course.reset();
        if (window) ANativeWindow_release(window);
        window=nullptr;
    }
    ~Session() { close(); }
    void rebuild() {
        if (!window) throw std::runtime_error("窗口不可用");
        course.reset();
        auto next=std::make_unique<Course>();
        next->open(window,stage);
        course=std::move(next);
    }
    void open(ANativeWindow* w, int selected) {
        close();
        window=w; // 接管调用者已经取得的引用
        stage=selected;
        rebuild();
    }
    VkResult draw(float time,float x,float y,float press) {
        if (!course) rebuild();
        for (int i=0;i<5;++i) {
            auto r=course->draw(time,x,y,press);
            if (r==VK_TIMEOUT || r==VK_NOT_READY) continue;
            if (r==VK_ERROR_OUT_OF_DATE_KHR || r==VK_ERROR_SURFACE_LOST_KHR) {
                rebuild();
                continue;
            }
            if (r!=VK_SUBOPTIMAL_KHR) check(r,"draw");
            if (++frameId%120==1)
                LOG("lesson=%d frameId=%llu vkQueueSubmit=0 vkQueuePresentKHR=%d draw=%u dispatch=%u",
                    stage,(unsigned long long)frameId,r,course->indexCount?course->indexCount:course->vertexCount,
                    course->compute()?particleCount/64:0);
            return r;
        }
        throw std::runtime_error("等待交换链图像超时");
    }
};
} // namespace

#ifdef COURSE_APK
// 独立 APK 入口。后台不绘制，触摸操控位置和旋转。
void android_main(android_app* app) {
    struct Demo { Session player; float x=.5f,y=.5f,press=0; } demo;
    app->userData=&demo;
    app->onAppCmd=[](android_app* a,int32_t event) {
        if (event==APP_CMD_TERM_WINDOW || event==APP_CMD_PAUSE ||
            event==APP_CMD_WINDOW_RESIZED || event==APP_CMD_CONFIG_CHANGED)
            static_cast<Demo*>(a->userData)->player.close();
    };
    app->onInputEvent=[](android_app* a,AInputEvent* event)->int32_t {
        if (!a->window || AInputEvent_getType(event)!=AINPUT_EVENT_TYPE_MOTION) return 0;
        auto& d=*static_cast<Demo*>(a->userData);
        int action=AMotionEvent_getAction(event)&AMOTION_EVENT_ACTION_MASK;
        d.press=(action==AMOTION_EVENT_ACTION_UP || action==AMOTION_EVENT_ACTION_CANCEL)?0.f:1.f;
        d.x=AMotionEvent_getX(event,0)/std::max(1,ANativeWindow_getWidth(a->window));
        d.y=AMotionEvent_getY(event,0)/std::max(1,ANativeWindow_getHeight(a->window));
        return 1;
    };
    using Clock=std::chrono::steady_clock;
    auto start=Clock::now();
    bool finishing=false;
    auto live=[&] {return !finishing && app->window && app->activityState==APP_CMD_RESUME;};
    while (!app->destroyRequested) {
        android_poll_source* source=nullptr;
        ALooper_pollOnce(live()?0:-1,nullptr,nullptr,reinterpret_cast<void**>(&source));
        if (source) source->process(app,source);
        if (!live() || app->destroyRequested) continue;
        try {
            if (!demo.player.window) {
                ANativeWindow_acquire(app->window);
                demo.player.open(app->window,lesson);
            }
            float time=std::chrono::duration<float>(Clock::now()-start).count();
            demo.player.draw(time,demo.x,demo.y,demo.press);
        } catch (const std::exception& e) {
            LOG("error: %s",e.what());
            finishing=true;
            ANativeActivity_finish(app->activity);
        }
    }
}
#else
// 编辑器预览入口。Java 将 open、draw、close 排到同一条 GPU 工作线程。
static Session preview;
static string quote(const string& value) {
    string result="\"";
    for (unsigned char c:value) {
        if (c=='"' || c=='\\') result+='\\';
        result+=c<32?' ':char(c);
    }
    return result+"\"";
}
static jstring error(JNIEnv* env,const std::exception& e) {
    LOG("error: %s",e.what());
    preview.close();
    return env->NewStringUTF(("{\"error\":"+quote(e.what())+"}").c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_vklab_lab_CoursePreview_open(JNIEnv* env,jclass,jobject surface,jint stage) {
    try {
        ANativeWindow* window=surface?ANativeWindow_fromSurface(env,surface):nullptr;
        if (env->ExceptionCheck()) return nullptr;
        preview.open(window,stage);
        auto& c=*preview.course;
        auto version=c.properties.apiVersion;
        string api=to_string(VK_VERSION_MAJOR(version))+"."+to_string(VK_VERSION_MINOR(version))+"."+
                   to_string(VK_VERSION_PATCH(version));
        string info="{\"ok\":true,\"deviceName\":"+quote(c.properties.deviceName)+
            ",\"vulkanVersion\":"+quote(api)+",\"stage\":"+to_string(stage)+",\"family\":"+to_string(c.family)+
            ",\"samples\":"+to_string(c.samples)+",\"mipLevels\":"+to_string(c.mipLevels)+
            ",\"vertices\":"+to_string(c.vertexCount)+",\"indices\":"+to_string(c.indexCount)+
            ",\"width\":"+to_string(c.extent.width)+",\"height\":"+to_string(c.extent.height)+
            ",\"depth\":"+(c.depth()?"true":"false")+",\"compute\":"+(c.compute()?"true":"false")+
            ",\"warning\":"+quote(c.warning)+"}";
        return env->NewStringUTF(info.c_str());
    } catch (const std::exception& e) { return error(env,e); }
}

extern "C" JNIEXPORT jstring JNICALL
Java_dev_vklab_lab_CoursePreview_draw(JNIEnv* env,jclass,jfloat seconds,jfloat x,jfloat y,jfloat press) {
    try {
        if (!std::isfinite(seconds) || !std::isfinite(x) || !std::isfinite(y) || !std::isfinite(press))
            throw std::runtime_error("无效的时间或触点");
        VkResult result=preview.draw(seconds,std::clamp(x,0.f,1.f),std::clamp(y,0.f,1.f),std::clamp(press,0.f,1.f));
        string info="{\"ok\":true,\"frameId\":"+to_string(preview.frameId)+
                    ",\"submitResult\":0,\"presentResult\":"+to_string(result)+"}";
        return env->NewStringUTF(info.c_str());
    } catch (const std::exception& e) { return error(env,e); }
}

extern "C" JNIEXPORT void JNICALL
Java_dev_vklab_lab_CoursePreview_close(JNIEnv*,jclass) {
    preview.close();
}
#endif
