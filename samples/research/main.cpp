// Aperture. Build with aperture.comp, palette.hpp and the public earcut.hpp 2.2.4 library.
// See https://docs.vulkan.org/guide/latest/synchronization_examples.html for barrier examples.
#include "palette.hpp"
#include "studio_assets.hpp"
#include <vulkan/vulkan.h>
#include <array>
#include <cmath>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <stdexcept>
#include <vector>
#include <earcut/earcut.hpp>
#ifdef __ANDROID__
#include <android/bitmap.h>
#include <android/data_space.h>
#include <android/native_window.h>
#include <studio_files.hpp>
#include <thread>
#include <chrono>
#endif

constexpr int W=320, H=240;
using Frame=std::vector<uint32_t>;
using Point=std::array<float,2>;
using Triangles=std::array<Point,48>;
static_assert(sizeof(Triangles)==384);
void require(bool ok,const char* message) {
    if (!ok) throw std::runtime_error(message);
}
constexpr uint32_t rgba(uint32_t rgb) {
    // Little-endian storage, red in the low byte.
    return 0xff000000u | (rgb&255u)<<16 | (rgb&0xff00u) | (rgb>>16);
}
constexpr uint32_t colors[]={rgba(fillRGB),rgba(backgroundRGB)};

Triangles triangulate() {
    std::vector<std::vector<Point>> rings={
        {{40,40},{280,40},{280,100},{240,100},{240,140},{280,140},
         {280,200},{40,200},{40,140},{80,140},{80,100},{40,100}},
        {{160,70},{110,120},{160,170},{210,120}}
    };
    std::vector<Point> vertices;
    for (auto& ring:rings) vertices.insert(vertices.end(),ring.begin(),ring.end());
    auto indices=mapbox::earcut<uint32_t>(rings);
    Triangles tris;
    require(indices.size()==tris.size(),"expected 16 triangles from Earcut");
    float area=0;
    for (size_t i=0;i<tris.size();++i) {
        tris[i]=vertices.at(indices[i]);
        if (i%3==2) {
            auto a=tris[i-2],b=tris[i-1],c=tris[i];
            area+=std::abs((b[0]-a[0])*(c[1]-a[1])-(b[1]-a[1])*(c[0]-a[0]))*.5f;
        }
    }
    std::printf("Earcut 2.2.4 triangles=%zu area=%.0f\n",indices.size()/3,area);
    require(area==30200,"wrong polygon area");
    return tris;
}

#define VK(call) require((call)==VK_SUCCESS, #call)

struct Renderer {
    VkInstance instance{};
    VkDevice device{};
    VkQueue queue{};
    VkBuffer buffer{};
    VkDeviceMemory memory{};
    VkDescriptorSetLayout layout{};
    VkDescriptorPool pool{};
    VkDescriptorSet set{};
    VkShaderModule module{};
    VkPipelineLayout pipelineLayout{};
    VkPipeline pipeline{};
    VkCommandPool commands{};
    VkCommandBuffer cmd{};
    void* mapped{};
    static constexpr size_t bytes = sizeof(Triangles)+W*H*4;
    ~Renderer() {
        if (device) {
            vkDeviceWaitIdle(device);
            if (mapped) vkUnmapMemory(device,memory);
            vkDestroyCommandPool(device,commands,nullptr);
            vkDestroyPipeline(device,pipeline,nullptr);
            vkDestroyPipelineLayout(device,pipelineLayout,nullptr);
            vkDestroyShaderModule(device,module,nullptr);
            vkDestroyDescriptorPool(device,pool,nullptr);
            vkDestroyDescriptorSetLayout(device,layout,nullptr);
            vkDestroyBuffer(device,buffer,nullptr);
            vkFreeMemory(device,memory,nullptr);
            vkDestroyDevice(device,nullptr);
        }
        if (instance) vkDestroyInstance(instance,nullptr);
    }

    void init() {
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.apiVersion = VK_API_VERSION_1_1;
        VkInstanceCreateInfo ci{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        ci.pApplicationInfo = &app;
        VK(vkCreateInstance(&ci,nullptr,&instance));
        uint32_t n = 0;
        VK(vkEnumeratePhysicalDevices(instance,&n,nullptr));
        require(n,"Vulkan unavailable");
        std::vector<VkPhysicalDevice> devices(n);
        VK(vkEnumeratePhysicalDevices(instance,&n,devices.data()));
        auto gpu = devices.front();
        VkPhysicalDeviceProperties selected{};
        vkGetPhysicalDeviceProperties(gpu,&selected);
        std::printf("Vulkan %s\n",selected.deviceName);
        vkGetPhysicalDeviceQueueFamilyProperties(gpu,&n,nullptr);
        std::vector<VkQueueFamilyProperties> queues(n);
        vkGetPhysicalDeviceQueueFamilyProperties(gpu,&n,queues.data());
        uint32_t family = 0;
        while (family<n && !(queues[family].queueFlags & VK_QUEUE_COMPUTE_BIT)) ++family;
        require(family<n,"no compute queue");
        float priority = 1;
        VkDeviceQueueCreateInfo queueInfo{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        queueInfo.queueFamilyIndex=family;
        queueInfo.queueCount=1;
        queueInfo.pQueuePriorities=&priority;
        VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        di.queueCreateInfoCount=1;
        di.pQueueCreateInfos=&queueInfo;
        VK(vkCreateDevice(gpu,&di,nullptr,&device));
        vkGetDeviceQueue(device,family,0,&queue);

        VkBufferCreateInfo bi{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        bi.size=bytes;
        bi.usage=VK_BUFFER_USAGE_STORAGE_BUFFER_BIT;
        VK(vkCreateBuffer(device,&bi,nullptr,&buffer));
        VkMemoryRequirements req{};
        vkGetBufferMemoryRequirements(device,buffer,&req);
        VkPhysicalDeviceMemoryProperties props{};
        vkGetPhysicalDeviceMemoryProperties(gpu,&props);
        VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
        alloc.allocationSize=req.size;
        auto& type=alloc.memoryTypeIndex;
        constexpr auto flags=VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT;
        while (type<props.memoryTypeCount && (!(req.memoryTypeBits & (1u<<type)) ||
               (props.memoryTypes[type].propertyFlags & flags)!=flags)) ++type;
        require(type<props.memoryTypeCount,"no coherent buffer");
        VK(vkAllocateMemory(device,&alloc,nullptr,&memory));
        VK(vkBindBufferMemory(device,buffer,memory,0));
        VK(vkMapMemory(device,memory,0,bytes,0,&mapped));

        VkDescriptorSetLayoutBinding binding{0,VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,1,VK_SHADER_STAGE_COMPUTE_BIT};
        VkDescriptorSetLayoutCreateInfo li{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        li.bindingCount=1;
        li.pBindings=&binding;
        VK(vkCreateDescriptorSetLayout(device,&li,nullptr,&layout));
        VkDescriptorPoolSize size{VK_DESCRIPTOR_TYPE_STORAGE_BUFFER,1};
        VkDescriptorPoolCreateInfo pi{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        pi.maxSets=pi.poolSizeCount=1;
        pi.pPoolSizes=&size;
        VK(vkCreateDescriptorPool(device,&pi,nullptr,&pool));
        VkDescriptorSetAllocateInfo ai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        ai.descriptorPool=pool;
        ai.descriptorSetCount=1;
        ai.pSetLayouts=&layout;
        VK(vkAllocateDescriptorSets(device,&ai,&set));
        VkDescriptorBufferInfo data{buffer,0,bytes};
        VkWriteDescriptorSet write{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        write.dstSet=set;
        write.descriptorCount=1;
        write.descriptorType=VK_DESCRIPTOR_TYPE_STORAGE_BUFFER;
        write.pBufferInfo=&data;
        vkUpdateDescriptorSets(device,1,&write,0,nullptr);

        VkShaderModuleCreateInfo shader{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        shader.codeSize=sizeof(studio::aperture_comp);
        shader.pCode=studio::aperture_comp;
        VK(vkCreateShaderModule(device,&shader,nullptr,&module));
        VkPushConstantRange range{VK_SHADER_STAGE_COMPUTE_BIT,0,sizeof colors};
        VkPipelineLayoutCreateInfo pl{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        pl.setLayoutCount=pl.pushConstantRangeCount=1;
        pl.pSetLayouts=&layout;
        pl.pPushConstantRanges=&range;
        VK(vkCreatePipelineLayout(device,&pl,nullptr,&pipelineLayout));
        VkComputePipelineCreateInfo cp{VK_STRUCTURE_TYPE_COMPUTE_PIPELINE_CREATE_INFO};
        cp.stage={VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO};
        cp.stage.stage=VK_SHADER_STAGE_COMPUTE_BIT;
        cp.stage.module=module;
        cp.stage.pName="main";
        cp.layout=pipelineLayout;
        VK(vkCreateComputePipelines(device,VK_NULL_HANDLE,1,&cp,nullptr,&pipeline));
        VkCommandPoolCreateInfo poolInfo{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        poolInfo.queueFamilyIndex=family;
        VK(vkCreateCommandPool(device,&poolInfo,nullptr,&commands));
        VkCommandBufferAllocateInfo command{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        command.commandPool=commands;
        command.commandBufferCount=1;
        VK(vkAllocateCommandBuffers(device,&command,&cmd));
    }

    void render(const Triangles& tris,Frame& pixels) {
        std::memcpy(mapped,tris.data(),sizeof tris);
        // Host writes before queue submission are visible to the coherent buffer.
        VK(vkResetCommandPool(device,commands,0));
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        VK(vkBeginCommandBuffer(cmd,&begin));
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,pipeline);
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,pipelineLayout,0,1,&set,0,nullptr);
        vkCmdPushConstants(cmd,pipelineLayout,VK_SHADER_STAGE_COMPUTE_BIT,0,sizeof colors,colors);
        vkCmdDispatch(cmd,W/8,H/8,1);
        VkMemoryBarrier barrier{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        barrier.srcAccessMask=VK_ACCESS_SHADER_WRITE_BIT;
        barrier.dstAccessMask=VK_ACCESS_HOST_READ_BIT;
        vkCmdPipelineBarrier(cmd,VK_PIPELINE_STAGE_COMPUTE_SHADER_BIT,VK_PIPELINE_STAGE_HOST_BIT,
                             0,1,&barrier,0,nullptr,0,nullptr);
        VK(vkEndCommandBuffer(cmd));
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.commandBufferCount=1;
        submit.pCommandBuffers=&cmd;
        VK(vkQueueSubmit(queue,1,&submit,VK_NULL_HANDLE));
        VK(vkQueueWaitIdle(queue));
        std::memcpy(pixels.data(),static_cast<char*>(mapped)+sizeof tris,W*H*4);
    }
};

void verify(const Frame& pixels) {
    require(colors[0]!=colors[1],"fill and background must differ");
    unsigned covered=0;
    for (int y=0;y<H;++y) for (int x=0;x<W;++x) {
        bool inside=x>=40&&x<280&&y>=40&&y<200&&
            (y<100||y>=140||(x>=80&&x<240));
        bool hole=std::abs(x+.25-160)+std::abs(y+.5-120)<50;
        auto actual=pixels[y*W+x];
        require(actual==colors[inside&&!hole?0:1],"GPU readback differs from polygon");
        if (actual==colors[0]) ++covered;
    }
    require(covered==30200,"unexpected coverage");
    std::printf("GPU readback %dx%d fill=%u background=%u centre=#%06x\n",
                W,H,covered,W*H-covered,backgroundRGB);
}

#ifdef __ANDROID__
void output(const Frame& pixels,ANativeWindow* window) {
    FILE* file=std::fopen(studio::files::output("aperture.png").c_str(),"wb");
    require(file,"open output PNG");
    AndroidBitmapInfo info{W,H,W*4,ANDROID_BITMAP_FORMAT_RGBA_8888,ANDROID_BITMAP_FLAGS_ALPHA_OPAQUE};
    int result=AndroidBitmap_compress(&info,ADATASPACE_SRGB,pixels.data(),
        ANDROID_BITMAP_COMPRESS_FORMAT_PNG,100,file,
        [](void* f,const void* bytes,size_t n){return std::fwrite(bytes,1,n,static_cast<FILE*>(f))==n;});
    require(!std::fclose(file)&&result==ANDROID_BITMAP_RESULT_SUCCESS,"write PNG");
    std::puts("Saved aperture.png");
    if (!window||ANativeWindow_setBuffersGeometry(window,W,H,WINDOW_FORMAT_RGBA_8888)!=0) return;
    ANativeWindow_Buffer target{};
    if (ANativeWindow_lock(window,&target,nullptr)) return;
    if (target.width==W&&target.height==H&&target.format==WINDOW_FORMAT_RGBA_8888)
        for (int y=0;y<H;++y)
            std::memcpy(static_cast<uint32_t*>(target.bits)+y*target.stride,pixels.data()+y*W,W*4);
    ANativeWindow_unlockAndPost(window);
    std::this_thread::sleep_for(std::chrono::milliseconds(1600));
}
extern "C" int studio_main(ANativeWindow* window) {
#else
int main() {
#endif
    try {
        auto tris=triangulate();
        Frame pixels(W*H);
        Renderer gpu;
        gpu.init();
        gpu.render(tris,pixels);
        verify(pixels);
#ifdef __ANDROID__
        output(pixels,window);
#else
        auto* f=std::fopen("aperture.rgba","wb");
        require(f,"open readback");
        size_t count=std::fwrite(pixels.data(),4,pixels.size(),f);
        require(!std::fclose(f)&&count==pixels.size(),"write readback");
#endif
        std::puts("Aperture PASS");
        return 0;
    } catch (const std::exception& error) {
        std::fprintf(stderr,"Aperture failed: %s\n",error.what());
        return 1;
    }
}
