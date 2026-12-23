// Save as main.cpp with video.hpp and frame.comp. The viewport is unused.
// Each frame comes from a Vulkan compute dispatch into host-visible storage.
#include "video.hpp"
#include "studio_assets.hpp"
#include <android/native_window.h>
#include "picture.hpp"
#include <vulkan/vulkan.h>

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
    static constexpr size_t bytes = W*H*4;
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
        shader.codeSize=sizeof(studio::frame_comp);
        shader.pCode=studio::frame_comp;
        VK(vkCreateShaderModule(device,&shader,nullptr,&module));
        VkPushConstantRange range{VK_SHADER_STAGE_COMPUTE_BIT,0,4};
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

    void render(int t, Frame& pixels) {
        VK(vkResetCommandPool(device,commands,0));
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        VK(vkBeginCommandBuffer(cmd,&begin));
        vkCmdBindPipeline(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,pipeline);
        vkCmdBindDescriptorSets(cmd,VK_PIPELINE_BIND_POINT_COMPUTE,pipelineLayout,0,1,&set,0,nullptr);
        vkCmdPushConstants(cmd,pipelineLayout,VK_SHADER_STAGE_COMPUTE_BIT,0,4,&t);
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
        std::memcpy(pixels.data(),mapped,bytes);
    }
};

extern "C" int studio_main(ANativeWindow*) {
  try {
    Renderer gpu;
    gpu.init();
    Encoder{}.encode("vulkan.mp4", [&](int t, Frame& rgba) {
        gpu.render(t,rgba);
        if (!t) png(rgba);
    });
    return 0;
} catch(const std::exception& e) {
    std::fprintf(stderr, "Vulkan: %s\n", e.what());
    return 1;
  }
}
