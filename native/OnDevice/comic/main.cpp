// 轰！· 漫画爆破
// 点击引爆，长按慢动作，拖动旋转。所有几何、动画和 Vulkan 绘制均由工程实现。
#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR
#endif
#include <android/native_window.h>
#include <vulkan/vulkan.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <errno.h>
#include <cmath>
#include "src/mesh.hpp"
#include "studio_assets.hpp"
#include "sound.hpp"

namespace {
constexpr float focal = 2.65f;
constexpr float cycleEnd = 2.48f;
constexpr float chargeTime = 1.08f;
constexpr uint64_t timeout = 3000000000ULL;
constexpr VkFormat depthFormat = VK_FORMAT_D16_UNORM;
constexpr VkShaderStageFlags both = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;

double now() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec * 1e-9;
}

// 和两个着色器的 push_constant 布局对应。角度、尺寸都可在帧间改变。
struct Camera {
    float scaleX{}, scaleY{}, srgbTarget{}, clock{};
    float age{}, flash{}, fire{}, speedLines{};
    float shakeX{}, shakeY{}, seed{}, shortSide{};
};
static_assert(sizeof(Camera)==48, "Push constants layout");
struct Buffer { VkBuffer handle{}; VkDeviceMemory memory{}; };
struct Image { VkImage handle{}; VkDeviceMemory memory{}; VkImageView view{}; };
struct Target { VkImageView view{}; VkFramebuffer fb{}; VkSemaphore rendered{}; };

#define CHECK(call) do { \
    int code = (call); \
    if (code != 0) { \
        fprintf(stderr, "line %d: %s result=%d\n", __LINE__, #call, code); \
        return code; \
    } \
} while (0)

struct Cube {
    ANativeWindow* window{};
    VkInstance instance{};
    VkSurfaceKHR surface{};
    VkPhysicalDevice gpu{};
    VkDevice device{};
    uint32_t family{};
    VkQueue queue{};
    VkCommandPool pool{};
    VkCommandBuffer cmd{};
    VkSemaphore available{};
    VkFence submitted{};

    Buffer vertices, indices, staging, instances;
    void* instanceMap{};
    uint32_t starts[PartCount+1]{};
    uint32_t indexCount{};
    Scene scene;
    Image texture;
    VkSampler sampler{};
    VkDescriptorSetLayout setLayout{};
    VkDescriptorPool setPool{};
    VkDescriptorSet set{};
    VkPipelineLayout layout{};
    VkShaderModule vert{}, frag{};

    VkSwapchainKHR swapchain{};
    VkExtent2D size{};
    std::vector<Target> targets;
    Image depth;
    VkRenderPass pass{};
    VkPipeline pipeline{};
    Camera camera;
    uint32_t frames{};

    int initialize() {
        // 1. 实例和 Android 表面
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName = "Comic Detonation";
        app.apiVersion = VK_API_VERSION_1_1;
        auto enumerateVersion = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
            vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceVersion"));
        uint32_t apiVersion = VK_API_VERSION_1_0;
        if (!enumerateVersion) return VK_ERROR_INCOMPATIBLE_DRIVER;
        CHECK(enumerateVersion(&apiVersion));
        if (apiVersion < VK_API_VERSION_1_1) return VK_ERROR_INCOMPATIBLE_DRIVER;
        uint32_t extCount=0;
        CHECK(vkEnumerateInstanceExtensionProperties(nullptr,&extCount,nullptr));
        std::vector<VkExtensionProperties> instanceExt(extCount);
        CHECK(vkEnumerateInstanceExtensionProperties(nullptr,&extCount,instanceExt.data()));
        bool hasSurface=false,hasAndroid=false;
        for(const auto& e:instanceExt){
            hasSurface |= strcmp(e.extensionName,VK_KHR_SURFACE_EXTENSION_NAME)==0;
            hasAndroid |= strcmp(e.extensionName,VK_KHR_ANDROID_SURFACE_EXTENSION_NAME)==0;
        }
        if(!hasSurface||!hasAndroid)return VK_ERROR_EXTENSION_NOT_PRESENT;
        const char* extensions[] = {VK_KHR_SURFACE_EXTENSION_NAME, VK_KHR_ANDROID_SURFACE_EXTENSION_NAME};
        VkInstanceCreateInfo ci{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        ci.pApplicationInfo = &app;
        ci.enabledExtensionCount = 2;
        ci.ppEnabledExtensionNames = extensions;
        CHECK(vkCreateInstance(&ci, nullptr, &instance));
        VkAndroidSurfaceCreateInfoKHR android{VK_STRUCTURE_TYPE_ANDROID_SURFACE_CREATE_INFO_KHR};
        android.window = window;
        CHECK(vkCreateAndroidSurfaceKHR(instance, &android, nullptr, &surface));
        printf("vkCreateInstance=0 vkCreateAndroidSurfaceKHR=0\n");

        // 2. 选择能绘图、支持交换链并可向此窗口呈现的设备和队列族。
        uint32_t count = 0;
        std::vector<VkPhysicalDevice> devices;
        std::vector<VkQueueFamilyProperties> queues;
        std::vector<VkExtensionProperties> ext;
        CHECK(vkEnumeratePhysicalDevices(instance, &count, nullptr));
        if (!count) { printf("No Vulkan GPU\n"); return 2; }
        devices.resize(count);
        CHECK(vkEnumeratePhysicalDevices(instance, &count, devices.data()));
        for (uint32_t i = 0; i < count && !gpu; ++i) {
            VkPhysicalDevice candidate = devices[i];
            VkPhysicalDeviceProperties props{};
            vkGetPhysicalDeviceProperties(candidate, &props);
            if (props.apiVersion < VK_API_VERSION_1_1) continue;
            if (props.limits.maxPushConstantsSize < sizeof(Camera) ||
                props.limits.maxVertexInputAttributes < 7 || props.limits.maxVertexInputBindings < 2) continue;
            VkFormatProperties depthProps{},textureProps{};
            vkGetPhysicalDeviceFormatProperties(candidate,depthFormat,&depthProps);
            vkGetPhysicalDeviceFormatProperties(candidate,VK_FORMAT_R8G8B8A8_UNORM,&textureProps);
            if (!(depthProps.optimalTilingFeatures & VK_FORMAT_FEATURE_DEPTH_STENCIL_ATTACHMENT_BIT)) continue;
            const VkFormatFeatureFlags needed = VK_FORMAT_FEATURE_SAMPLED_IMAGE_BIT |
                VK_FORMAT_FEATURE_SAMPLED_IMAGE_FILTER_LINEAR_BIT | VK_FORMAT_FEATURE_TRANSFER_DST_BIT;
            if ((textureProps.optimalTilingFeatures & needed) != needed) continue;
            uint32_t n = 0;
            CHECK(vkEnumerateDeviceExtensionProperties(candidate, nullptr, &n, nullptr));
            if (!n) continue;
            ext.resize(n);
            CHECK(vkEnumerateDeviceExtensionProperties(candidate, nullptr, &n, ext.data()));
            bool hasSwapchain = false;
            for (uint32_t k = 0; k < n; ++k)
                if (strcmp(ext[k].extensionName, VK_KHR_SWAPCHAIN_EXTENSION_NAME) == 0)
                    hasSwapchain = true;
            if (!hasSwapchain) continue;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &n, nullptr);
            queues.resize(n);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &n, queues.data());
            for (uint32_t k = 0; k < n; ++k) {
                if (!(queues[k].queueFlags & VK_QUEUE_GRAPHICS_BIT)) continue;
                VkBool32 present = VK_FALSE;
                CHECK(vkGetPhysicalDeviceSurfaceSupportKHR(candidate, k, surface, &present));
                if (!present) continue;
                gpu = candidate;
                family = k;
                printf("GPU=%s Vulkan=%u.%u.%u queue=%u presentSupport=%u\n", props.deviceName,
                       VK_VERSION_MAJOR(props.apiVersion), VK_VERSION_MINOR(props.apiVersion),
                       VK_VERSION_PATCH(props.apiVersion), family, present);
                break;
            }
        }
        if (!gpu) { printf("No Vulkan 1.1 graphics + present queue\n"); return 3; }

        float priority = 1.0f;
        VkDeviceQueueCreateInfo qi{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        qi.queueFamilyIndex = family;
        qi.queueCount = 1;
        qi.pQueuePriorities = &priority;
        const char* names[] = {VK_KHR_SWAPCHAIN_EXTENSION_NAME};
        VkPhysicalDeviceFeatures features{};
        VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        di.queueCreateInfoCount = 1;
        di.pQueueCreateInfos = &qi;
        di.enabledExtensionCount = 1;
        di.ppEnabledExtensionNames = names;
        di.pEnabledFeatures = &features;
        CHECK(vkCreateDevice(gpu, &di, nullptr, &device));
        vkGetDeviceQueue(device, family, 0, &queue);
        printf("vkCreateDevice=0 priority=%.2f\n", priority);
        fflush(stdout);

        VkCommandPoolCreateInfo cp{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
        cp.flags = VK_COMMAND_POOL_CREATE_RESET_COMMAND_BUFFER_BIT;
        cp.queueFamilyIndex = family;
        CHECK(vkCreateCommandPool(device, &cp, nullptr, &pool));
        VkCommandBufferAllocateInfo ai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
        ai.commandPool = pool;
        ai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
        ai.commandBufferCount = 1;
        CHECK(vkAllocateCommandBuffers(device, &ai, &cmd));
        VkFenceCreateInfo fence{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        CHECK(vkCreateFence(device, &fence, nullptr, &submitted));
        VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        CHECK(vkCreateSemaphore(device, &sem, nullptr, &available));
        return 0;
    }

    // 3. 使用资源本身的 memoryTypeBits 过滤内存类型。
    int allocate(VkMemoryRequirements req, VkMemoryPropertyFlags flags, VkDeviceMemory& memory) {
        VkPhysicalDeviceMemoryProperties props{};
        vkGetPhysicalDeviceMemoryProperties(gpu, &props);
        for (uint32_t i = 0; i < props.memoryTypeCount; ++i) {
            if (!(req.memoryTypeBits & (1u << i))) continue;
            if ((props.memoryTypes[i].propertyFlags & flags) != flags) continue;
            VkMemoryAllocateInfo info{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
            info.allocationSize = req.size;
            info.memoryTypeIndex = i;
            CHECK(vkAllocateMemory(device, &info, nullptr, &memory));
            return 0;
        }
        return VK_ERROR_FEATURE_NOT_PRESENT;
    }

    // 这个小模型使用主机可见、一致的缓冲区，映射后直接写入。
    int buffer(Buffer& b, VkBufferUsageFlags usage, const void* data, size_t bytes) {
        VkBufferCreateInfo ci{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        ci.size = bytes;
        ci.usage = usage;
        CHECK(vkCreateBuffer(device, &ci, nullptr, &b.handle));
        VkMemoryRequirements req{};
        vkGetBufferMemoryRequirements(device, b.handle, &req);
        CHECK(allocate(req, VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT | VK_MEMORY_PROPERTY_HOST_COHERENT_BIT, b.memory));
        CHECK(vkBindBufferMemory(device, b.handle, b.memory, 0));
        if (!data) return 0;
        void* dst = nullptr;
        CHECK(vkMapMemory(device, b.memory, 0, bytes, 0, &dst));
        memcpy(dst, data, bytes);
        vkUnmapMemory(device, b.memory);
        return 0;
    }

    int view(VkImage source, VkFormat format, VkImageAspectFlags aspect, VkImageView& result) {
        VkImageViewCreateInfo vi{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
        vi.image = source;
        vi.viewType = VK_IMAGE_VIEW_TYPE_2D;
        vi.format = format;
        vi.subresourceRange = {aspect, 0, 1, 0, 1};
        return vkCreateImageView(device, &vi, nullptr, &result);
    }

    int image(Image& dst, VkExtent2D extent, VkFormat format,
              VkImageUsageFlags usage, VkImageAspectFlags aspect) {
        VkImageCreateInfo ci{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        ci.imageType = VK_IMAGE_TYPE_2D;
        ci.format = format;
        ci.extent = {extent.width, extent.height, 1};
        ci.mipLevels = ci.arrayLayers = 1;
        ci.samples = VK_SAMPLE_COUNT_1_BIT;
        ci.tiling = VK_IMAGE_TILING_OPTIMAL;
        ci.usage = usage;
        CHECK(vkCreateImage(device, &ci, nullptr, &dst.handle));
        VkMemoryRequirements req{};
        vkGetImageMemoryRequirements(device, dst.handle, &req);
        CHECK(allocate(req, VK_MEMORY_PROPERTY_DEVICE_LOCAL_BIT, dst.memory));
        CHECK(vkBindImageMemory(device, dst.handle, dst.memory, 0));
        return view(dst.handle, format, aspect, dst.view);
    }

    void destroy(Buffer& b) {
        vkDestroyBuffer(device, b.handle, nullptr);
        vkFreeMemory(device, b.memory, nullptr);
        b = {};
    }

    void destroy(Image& im) {
        vkDestroyImageView(device, im.view, nullptr);
        vkDestroyImage(device, im.handle, nullptr);
        vkFreeMemory(device, im.memory, nullptr);
        im = {};
    }

    // 4. 顶点和索引来自 mesh.cpp，texture.png 已由宿主解码为 RGBA8。
    int upload() {
        Mesh mesh = makeSceneMesh();
        indexCount = uint32_t(mesh.indices.size());
        memcpy(starts,mesh.start,sizeof(starts));
        const VkDeviceSize instanceBytes=sizeof(Instance)*Scene::capacity;
        CHECK(buffer(instances,VK_BUFFER_USAGE_VERTEX_BUFFER_BIT,nullptr,size_t(instanceBytes)));
        CHECK(vkMapMemory(device,instances.memory,0,instanceBytes,0,&instanceMap));
        for(auto& batch:scene.batch)batch.reserve(128);
        CHECK(buffer(vertices, VK_BUFFER_USAGE_VERTEX_BUFFER_BIT, mesh.vertices.data(),
                     mesh.vertices.size() * sizeof(Vertex)));
        CHECK(buffer(indices, VK_BUFFER_USAGE_INDEX_BUFFER_BIT, mesh.indices.data(),
                     indexCount * sizeof(uint16_t)));
        VkExtent2D pixels{studio::assets_images_texture_png_width, studio::assets_images_texture_png_height};
        CHECK(buffer(staging, VK_BUFFER_USAGE_TRANSFER_SRC_BIT, studio::assets_images_texture_png,
                     sizeof(studio::assets_images_texture_png)));
        CHECK(image(texture, pixels, VK_FORMAT_R8G8B8A8_UNORM,
                    VK_IMAGE_USAGE_TRANSFER_DST_BIT | VK_IMAGE_USAGE_SAMPLED_BIT,
                    VK_IMAGE_ASPECT_COLOR_BIT));

        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        CHECK(vkBeginCommandBuffer(cmd, &begin));
        // 两道屏障分别在复制前与复制后改变布局，采样前必须让写入可见。
        VkImageMemoryBarrier barrier{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        barrier.image = texture.handle;
        barrier.srcQueueFamilyIndex = barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        barrier.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        barrier.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &barrier);
        VkBufferImageCopy copy{};
        copy.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        copy.imageExtent = {pixels.width, pixels.height, 1};
        vkCmdCopyBufferToImage(cmd, staging.handle, texture.handle, barrier.newLayout, 1, &copy);
        barrier.oldLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.newLayout = VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL;
        barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_SHADER_READ_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &barrier);
        CHECK(vkEndCommandBuffer(cmd));
        VkSubmitInfo si{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        si.commandBufferCount = 1;
        si.pCommandBuffers = &cmd;
        CHECK(vkQueueSubmit(queue, 1, &si, submitted));
        CHECK(vkWaitForFences(device, 1, &submitted, VK_TRUE, timeout));
        destroy(staging);
        printf("mesh vertices=%zu indices=%u texture.png=%ux%u RGBA8 upload=0\n",
               mesh.vertices.size(), indexCount, pixels.width, pixels.height);
        return 0;
    }

    // 5. 把采样器与图像视图写入片元着色器的 set=0, binding=0。
    int descriptors() {
        VkSamplerCreateInfo samplerInfo{VK_STRUCTURE_TYPE_SAMPLER_CREATE_INFO};
        samplerInfo.magFilter = samplerInfo.minFilter = VK_FILTER_LINEAR;
        samplerInfo.addressModeU = samplerInfo.addressModeV = samplerInfo.addressModeW =
                VK_SAMPLER_ADDRESS_MODE_CLAMP_TO_EDGE;
        CHECK(vkCreateSampler(device, &samplerInfo, nullptr, &sampler));
        const auto type = VK_DESCRIPTOR_TYPE_COMBINED_IMAGE_SAMPLER;
        VkDescriptorSetLayoutBinding binding{0, type, 1, VK_SHADER_STAGE_FRAGMENT_BIT, nullptr};
        VkDescriptorSetLayoutCreateInfo setInfo{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_LAYOUT_CREATE_INFO};
        setInfo.bindingCount = 1;
        setInfo.pBindings = &binding;
        CHECK(vkCreateDescriptorSetLayout(device, &setInfo, nullptr, &setLayout));
        VkDescriptorPoolSize poolSize{type, 1};
        VkDescriptorPoolCreateInfo poolInfo{VK_STRUCTURE_TYPE_DESCRIPTOR_POOL_CREATE_INFO};
        poolInfo.maxSets = poolInfo.poolSizeCount = 1;
        poolInfo.pPoolSizes = &poolSize;
        CHECK(vkCreateDescriptorPool(device, &poolInfo, nullptr, &setPool));
        VkDescriptorSetAllocateInfo ai{VK_STRUCTURE_TYPE_DESCRIPTOR_SET_ALLOCATE_INFO};
        ai.descriptorPool = setPool;
        ai.descriptorSetCount = 1;
        ai.pSetLayouts = &setLayout;
        CHECK(vkAllocateDescriptorSets(device, &ai, &set));
        VkDescriptorImageInfo sampled{sampler, texture.view, VK_IMAGE_LAYOUT_SHADER_READ_ONLY_OPTIMAL};
        VkWriteDescriptorSet write{VK_STRUCTURE_TYPE_WRITE_DESCRIPTOR_SET};
        write.dstSet = set;
        write.dstBinding = 0;
        write.descriptorCount = 1;
        write.descriptorType = type;
        write.pImageInfo = &sampled;
        vkUpdateDescriptorSets(device, 1, &write, 0, nullptr);

        VkPushConstantRange range{both, 0, sizeof(Camera)};
        VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        li.setLayoutCount = 1;
        li.pSetLayouts = &setLayout;
        li.pushConstantRangeCount = 1;
        li.pPushConstantRanges = &range;
        CHECK(vkCreatePipelineLayout(device, &li, nullptr, &layout));
        VkShaderModuleCreateInfo sh{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        sh.codeSize = sizeof(studio::shaders_main_vert);
        sh.pCode = studio::shaders_main_vert;
        CHECK(vkCreateShaderModule(device, &sh, nullptr, &vert));
        sh.codeSize = sizeof(studio::shaders_main_frag);
        sh.pCode = studio::shaders_main_frag;
        CHECK(vkCreateShaderModule(device, &sh, nullptr, &frag));
        return 0;
    }

    int makeTargets(int width, int height) {
        // 6. 选择表面支持的图像尺寸、颜色格式与透明度模式，使用 FIFO 呈现。
        VkSurfaceCapabilitiesKHR caps{};
        CHECK(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu, surface, &caps));
        if (!(caps.supportedUsageFlags & VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT))
            return VK_ERROR_FORMAT_NOT_SUPPORTED;
        if (!caps.maxImageExtent.width || !caps.maxImageExtent.height ||
            !caps.currentExtent.width || !caps.currentExtent.height)
            return VK_ERROR_OUT_OF_DATE_KHR;
        // Android 窗口可能仍报告上一张缓冲区的尺寸。依据 Surface 的像素大小重新选择。
        auto clamp = [](int n, uint32_t lo, uint32_t hi) {
            return uint32_t(n) < lo ? lo : (uint32_t(n) > hi ? hi : uint32_t(n));
        };
        size.width = clamp(width, caps.minImageExtent.width, caps.maxImageExtent.width);
        size.height = clamp(height, caps.minImageExtent.height, caps.maxImageExtent.height);
        if (caps.currentExtent.width != UINT32_MAX && caps.currentExtent.height != UINT32_MAX)
            size=caps.currentExtent;
        if (!size.width || !size.height) return VK_ERROR_OUT_OF_DATE_KHR;
        uint32_t count = 0;
        std::vector<VkSurfaceFormatKHR> formats;
        CHECK(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, &count, nullptr));
        if (!count) { printf("No surface formats\n"); return 5; }
        formats.resize(count);
        CHECK(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, &count, formats.data()));
        VkSurfaceFormatKHR format = formats[0];
        for (uint32_t i = 0; i < count; ++i) {
            auto f = formats[i];
            if (f.format == VK_FORMAT_R8G8B8A8_UNORM && f.colorSpace == VK_COLOR_SPACE_SRGB_NONLINEAR_KHR)
                format = f;
        }
        if (format.format == VK_FORMAT_UNDEFINED) format.format = VK_FORMAT_R8G8B8A8_UNORM;
        VkSwapchainCreateInfoKHR sc{VK_STRUCTURE_TYPE_SWAPCHAIN_CREATE_INFO_KHR};
        sc.surface = surface;
        sc.minImageCount = caps.minImageCount + 1;
        if (caps.maxImageCount && sc.minImageCount > caps.maxImageCount) sc.minImageCount = caps.maxImageCount;
        sc.imageFormat = format.format;
        sc.imageColorSpace = format.colorSpace;
        sc.imageExtent = size;
        sc.imageArrayLayers = 1;
        sc.imageUsage = VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
        sc.imageSharingMode = VK_SHARING_MODE_EXCLUSIVE;
        sc.preTransform = (caps.supportedTransforms & VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR)
                        ? VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR : caps.currentTransform;
        uint32_t alpha = caps.supportedCompositeAlpha;
        sc.compositeAlpha = VkCompositeAlphaFlagBitsKHR(alpha & (0u - alpha)); // 最低有效位优先
        sc.presentMode = VK_PRESENT_MODE_FIFO_KHR;
        sc.clipped = VK_TRUE;
        CHECK(vkCreateSwapchainKHR(device, &sc, nullptr, &swapchain));
        CHECK(vkGetSwapchainImagesKHR(device, swapchain, &count, nullptr));
        std::vector<VkImage> images(count);
        CHECK(vkGetSwapchainImagesKHR(device, swapchain, &count, images.data()));
        printf("vkCreateSwapchainKHR=0 size=%ux%u images=%u format=%d\n", size.width, size.height, count, format.format);
        float shortSide = float(size.width < size.height ? size.width : size.height);
        camera.scaleX = focal * shortSide / size.width;
        camera.scaleY = focal * shortSide / size.height;
        camera.shortSide = shortSide;
        camera.srgbTarget = format.format == VK_FORMAT_R8G8B8A8_SRGB ||
                            format.format == VK_FORMAT_B8G8R8A8_SRGB;
        CHECK(image(depth, size, depthFormat, VK_IMAGE_USAGE_DEPTH_STENCIL_ATTACHMENT_BIT,
                    VK_IMAGE_ASPECT_DEPTH_BIT));
        CHECK(renderPass(format.format));
        CHECK(makePipeline());

        // 每张交换链图像配一个呈现信号量。只有再次获得这张图后才复用它。
        targets.resize(count);
        VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        for (uint32_t i = 0; i < count; ++i) {
            Target& target = targets[i];
            CHECK(vkCreateSemaphore(device, &sem, nullptr, &target.rendered));
            CHECK(view(images[i], format.format, VK_IMAGE_ASPECT_COLOR_BIT, target.view));
            VkImageView attachments[] = {target.view, depth.view};
            VkFramebufferCreateInfo fb{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
            fb.renderPass = pass;
            fb.attachmentCount = 2;
            fb.pAttachments = attachments;
            fb.width = size.width;
            fb.height = size.height;
            fb.layers = 1;
            CHECK(vkCreateFramebuffer(device, &fb, nullptr, &target.fb));
        }
        return 0;
    }

    // 7. 两个附件。颜色保留到呈现，深度在本帧结束后就能丢弃。
    int renderPass(VkFormat colorFormat) {
        VkAttachmentDescription attachments[2]{};
        auto& color = attachments[0];
        color.format = colorFormat;
        color.samples = VK_SAMPLE_COUNT_1_BIT;
        color.loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR;
        color.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
        color.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        color.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
        color.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        color.finalLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        attachments[1] = color;
        attachments[1].format = depthFormat;
        attachments[1].storeOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
        attachments[1].finalLayout = VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL;

        VkAttachmentReference c{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        VkAttachmentReference z{1, VK_IMAGE_LAYOUT_DEPTH_STENCIL_ATTACHMENT_OPTIMAL};
        VkSubpassDescription sub{};
        sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
        sub.colorAttachmentCount = 1;
        sub.pColorAttachments = &c;
        sub.pDepthStencilAttachment = &z;
        VkSubpassDependency dep{};
        dep.srcSubpass = VK_SUBPASS_EXTERNAL;
        dep.dstSubpass = 0;
        dep.srcStageMask = dep.dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT |
                VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT;
        dep.dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT |
                VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
        VkRenderPassCreateInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
        rp.attachmentCount = 2;
        rp.pAttachments = attachments;
        rp.subpassCount = rp.dependencyCount = 1;
        rp.pSubpasses = &sub;
        rp.pDependencies = &dep;
        return vkCreateRenderPass(device, &rp, nullptr, &pass);
    }

    // 8. 顶点输入、视口、光栅化和深度测试。关掉深度写入可观察遮挡变化。
    int makePipeline() {
        VkPipelineShaderStageCreateInfo stages[] = {
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, nullptr, 0, VK_SHADER_STAGE_VERTEX_BIT, vert, "main"},
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, nullptr, 0, VK_SHADER_STAGE_FRAGMENT_BIT, frag, "main"}
        };
        VkVertexInputBindingDescription bindings[] = {
            {0, sizeof(Vertex), VK_VERTEX_INPUT_RATE_VERTEX},
            {1, sizeof(Instance), VK_VERTEX_INPUT_RATE_INSTANCE}
        };
        VkVertexInputAttributeDescription attrs[] = {
            {0, 0, VK_FORMAT_R32G32B32_SFLOAT, offsetof(Vertex, position)},
            {1, 0, VK_FORMAT_R32G32B32_SFLOAT, offsetof(Vertex, normal)},
            {2, 0, VK_FORMAT_R32G32_SFLOAT, offsetof(Vertex, uv)},
            {3, 1, VK_FORMAT_R32G32B32A32_SFLOAT, offsetof(Instance, center)},
            {4, 1, VK_FORMAT_R32G32B32A32_SFLOAT, offsetof(Instance, axisX)},
            {5, 1, VK_FORMAT_R32G32B32A32_SFLOAT, offsetof(Instance, axisY)},
            {6, 1, VK_FORMAT_R32G32B32A32_SFLOAT, offsetof(Instance, axisZ)}
        };
        VkPipelineVertexInputStateCreateInfo input{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        input.vertexBindingDescriptionCount = 2;
        input.pVertexBindingDescriptions = bindings;
        input.vertexAttributeDescriptionCount = 7;
        input.pVertexAttributeDescriptions = attrs;
        VkPipelineInputAssemblyStateCreateInfo assembly{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
        assembly.topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
        VkViewport viewport{0, 0, float(size.width), float(size.height), 0, 1};
        VkRect2D scissor{{0, 0}, size};
        VkPipelineViewportStateCreateInfo vp{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
        vp.viewportCount = vp.scissorCount = 1;
        vp.pViewports = &viewport;
        vp.pScissors = &scissor;
        VkPipelineRasterizationStateCreateInfo raster{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
        raster.polygonMode = VK_POLYGON_MODE_FILL;
        raster.cullMode = VK_CULL_MODE_NONE;
        raster.lineWidth = 1.0f;
        VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
        ms.rasterizationSamples = VK_SAMPLE_COUNT_1_BIT;
        VkPipelineDepthStencilStateCreateInfo ds{VK_STRUCTURE_TYPE_PIPELINE_DEPTH_STENCIL_STATE_CREATE_INFO};
        ds.depthTestEnable = VK_TRUE;
        ds.depthWriteEnable = VK_TRUE;
        ds.depthCompareOp = VK_COMPARE_OP_LESS;
        VkPipelineColorBlendAttachmentState write{};
        write.colorWriteMask = VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT |
                               VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT;
        VkPipelineColorBlendStateCreateInfo blend{VK_STRUCTURE_TYPE_PIPELINE_COLOR_BLEND_STATE_CREATE_INFO};
        blend.attachmentCount = 1;
        blend.pAttachments = &write;
        VkGraphicsPipelineCreateInfo pi{VK_STRUCTURE_TYPE_GRAPHICS_PIPELINE_CREATE_INFO};
        pi.stageCount = 2;
        pi.pStages = stages;
        pi.pVertexInputState = &input;
        pi.pInputAssemblyState = &assembly;
        pi.pViewportState = &vp;
        pi.pRasterizationState = &raster;
        pi.pMultisampleState = &ms;
        pi.pDepthStencilState = &ds;
        pi.pColorBlendState = &blend;
        pi.layout = layout;
        pi.renderPass = pass;
        CHECK(vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, 1, &pi, nullptr, &pipeline));
        printf("vkCreateGraphicsPipelines=0 depth=%d depthTest=%u depthWrite=%u\n",
               depthFormat, ds.depthTestEnable, ds.depthWriteEnable);
        return 0;
    }

    // 9. 同时只让一帧绘制在途。等待围栏后可以重录命令并复用深度图。
    int draw() {
        CHECK(vkWaitForFences(device, 1, &submitted, VK_TRUE, timeout));
        uint32_t index{};
        VkResult acquired = vkAcquireNextImageKHR(device, swapchain, timeout, available, VK_NULL_HANDLE, &index);
        if (acquired == VK_ERROR_OUT_OF_DATE_KHR) return VK_ERROR_OUT_OF_DATE_KHR;
        if (acquired != VK_SUCCESS && acquired != VK_SUBOPTIMAL_KHR) CHECK(acquired);
        Target& target = targets[index];

        // 上一帧围栏已经完成，此时可安全更新持久映射的实例数据。
        scene.build();
        uint32_t count=0;
        uint32_t first[PartCount]{};
        for(uint32_t k=0;k<PartCount;++k){
            const auto& list=scene.batch[k];
            first[k]=count;
            if(list.size()>Scene::capacity-count)return VK_ERROR_OUT_OF_HOST_MEMORY;
            if(!list.empty())memcpy(static_cast<Instance*>(instanceMap)+count,list.data(),list.size()*sizeof(Instance));
            count+=uint32_t(list.size());
        }
        camera.age=scene.age;
        camera.clock=scene.time;
        camera.seed=float(scene.seed%4096u);
        float t=scene.age;
        camera.flash=t>=0.0f?expf(-15.0f*t):0.0f;
        camera.fire=t>=0.0f?expf(-1.55f*t):0.0f;
        camera.speedLines=t>=0.0f?expf(-3.1f*t):0.0f;
        float shake=t>=0?0.047f*expf(-7.8f*t):0.0f;
        camera.shakeX=shake*(sinf(105.0f*t+0.3f)+0.35f*sinf(187.0f*t))*camera.scaleX/focal;
        camera.shakeY=shake*(cosf(117.0f*t)+0.33f*sinf(211.0f*t))*camera.scaleY/focal;
        CHECK(vkResetCommandBuffer(cmd, 0));
        VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
        begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
        CHECK(vkBeginCommandBuffer(cmd, &begin));
        VkClearValue clear[2]{};
        clear[0].color = {{0.032f, 0.059f, 0.125f, 1.0f}};
        if (camera.srgbTarget)
            clear[0].color = {{0.0025f, 0.0048f, 0.0143f, 1.0f}};
        clear[1].depthStencil = {1.0f, 0};
        VkRenderPassBeginInfo render{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        render.renderPass = pass;
        render.framebuffer = target.fb;
        render.renderArea.extent = size;
        render.clearValueCount = 2;
        render.pClearValues = clear;
        vkCmdBeginRenderPass(cmd, &render, VK_SUBPASS_CONTENTS_INLINE);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        VkBuffer buffers[]={vertices.handle,instances.handle};
        VkDeviceSize offsets[]={0,0};
        vkCmdBindVertexBuffers(cmd,0,2,buffers,offsets);
        vkCmdBindIndexBuffer(cmd, indices.handle, 0, VK_INDEX_TYPE_UINT16);
        vkCmdBindDescriptorSets(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, layout, 0, 1, &set, 0, nullptr);
        vkCmdPushConstants(cmd, layout, both, 0, sizeof(camera), &camera);
        // 所有火球、浓烟、碎片和火花按网格批量实例化绘制。
        for(uint32_t k=0;k<PartCount;++k){
            uint32_t n=uint32_t(scene.batch[k].size());
            if(n)vkCmdDrawIndexed(cmd,starts[k+1]-starts[k],n,starts[k],0,first[k]);
        }
        vkCmdEndRenderPass(cmd);
        CHECK(vkEndCommandBuffer(cmd));

        VkPipelineStageFlags wait = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.waitSemaphoreCount = submit.commandBufferCount = submit.signalSemaphoreCount = 1;
        submit.pWaitSemaphores = &available;
        submit.pWaitDstStageMask = &wait;
        submit.pCommandBuffers = &cmd;
        submit.pSignalSemaphores = &target.rendered;
        CHECK(vkResetFences(device, 1, &submitted));
        CHECK(vkQueueSubmit(queue, 1, &submit, submitted));
        VkPresentInfoKHR present{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
        present.waitSemaphoreCount = present.swapchainCount = 1;
        present.pWaitSemaphores = &target.rendered;
        present.pSwapchains = &swapchain;
        present.pImageIndices = &index;
        VkResult shown = vkQueuePresentKHR(queue, &present);
        if (shown == VK_ERROR_OUT_OF_DATE_KHR) return VK_ERROR_OUT_OF_DATE_KHR;
        if (shown != VK_SUCCESS && shown != VK_SUBOPTIMAL_KHR) CHECK(shown);
        studio::frame_presented();
        if (++frames == 1) {
            printf("Comic Detonation: instances=%u meshIndices=%u acquire=%d vkQueuePresentKHR=%d\n",
                   count, indexCount, acquired, shown);
            fflush(stdout);
        }
        if(acquired==VK_SUBOPTIMAL_KHR||shown==VK_SUBOPTIMAL_KHR)return VK_SUBOPTIMAL_KHR;
        return 0;
    }

    // 10. 时间轴、触摸引爆、慢动作和镜头控制。
    int run() {
        CHECK(initialize());
        CHECK(upload());
        CHECK(descriptors());
        int width=0,height=0;
        bool dirty=true;
        int64_t active=-1;
        float lastX=0,lastY=0,held=0;
        unsigned resumes=studio::resume_count();
        double previous=now(),deadline=previous;
        auto waitUntil=[](double value){
            time_t seconds=time_t(value);
            timespec wake{seconds,long((value-double(seconds))*1e9)};
            while(clock_nanosleep(CLOCK_MONOTONIC,TIMER_ABSTIME,&wake,nullptr)==EINTR){}
        };
        for(;;){
            int fps=studio::target_fps();
            double period=1.0/double(fps>0?fps:60);
            auto bounds=studio::window_size();
            auto fingers=studio::touches();
            if(bounds.width<=0||bounds.height<=0){
                active=-1;
                held=0;
                dirty=true;
                waitUntil(now()+0.035);
                previous=deadline=now();
                continue;
            }
            if(dirty||width!=bounds.width||height!=bounds.height){
                width=bounds.width;
                height=bounds.height;
                int result=resize(width,height);
                if(result==VK_ERROR_OUT_OF_DATE_KHR||result==VK_SUBOPTIMAL_KHR){
                    dirty=true;
                    active=-1;
                    held=0;
                    waitUntil(now()+0.025);
                    previous=deadline=now();
                    continue;
                }
                CHECK(result);
                dirty=false;
                previous=deadline=now();
            }
            double current=now();
            double delta=current-previous;
            previous=current;
            // 只跳过真正暂停的时间。低帧率设备仍能推进爆炸动画。
            unsigned next=studio::resume_count();
            float dt=next==resumes?float(fmax(0.0,delta)):0.0f;
            if(next!=resumes){resumes=next;active=-1;held=0;deadline=current;}
            bool down=false,trigger=false;
            for(const auto& p:fingers){
                int64_t id=static_cast<int64_t>(p.id);
                if(active<0&&(p.pressed||p.tapped)){
                    active=id;
                    lastX=p.x;
                    lastY=p.y;
                    held=0;
                    trigger=true;
                }
                if(id!=active)continue;
                if(p.down){
                    down=true;
                    if(!p.pressed){
                        scene.yaw+=(p.x-lastX)*5.7f;
                        scene.pitch+=(p.y-lastY)*3.8f;
                        scene.pitch=fmaxf(-1.18f,fminf(1.18f,scene.pitch));
                    }
                    lastX=p.x;
                    lastY=p.y;
                }
            }
            if(!down){active=-1;held=0;}
            else held+=dt;
            float speed=(down&&held>0.14f)?0.20f:1.0f;
            float before=scene.age;
            if(trigger){
                ++scene.seed;
                scene.age=0.018f;
            }else{
                scene.age+=dt*speed;
                if(scene.age>=cycleEnd){
                    scene.age=-chargeTime+fmodf(scene.age-cycleEnd,cycleEnd+chargeTime);
                    ++scene.seed;
                }
            }
            if(trigger||(before<0&&scene.age>=0)){
                float pan=trigger?lastX*1.6f-.8f:0;
                audio::boom(pan);
                audio::tone(1500,145,.109f,.19f,pan,0,.92f);
                audio::tone(610,215,.21f,.105f,-pan,.12f,.82f);
            }
            scene.time+=dt*speed;
            if(scene.time>1800.0f)scene.time-=1800.0f;
            if(!down)scene.yaw+=dt*speed*0.24f;
            scene.yaw=fmodf(scene.yaw,6.28318530718f);
            int result=draw();
            if(result==VK_ERROR_OUT_OF_DATE_KHR||result==VK_SUBOPTIMAL_KHR){
                dirty=true;
            }else{
                CHECK(result);
            }
            deadline+=period;
            double end=now();
            if(deadline<end-period)deadline=end;
            if(deadline>end)waitUntil(deadline);
        }
    }

    void releaseTargets() {
        for (const auto& target : targets) {
            vkDestroyFramebuffer(device, target.fb, nullptr);
            vkDestroyImageView(device, target.view, nullptr);
            vkDestroySemaphore(device, target.rendered, nullptr);
        }
        targets.clear();
        vkDestroyPipeline(device, pipeline, nullptr);
        vkDestroyRenderPass(device, pass, nullptr);
        destroy(depth);
        vkDestroySwapchainKHR(device, swapchain, nullptr);
        pipeline = VK_NULL_HANDLE;
        pass = VK_NULL_HANDLE;
        swapchain = VK_NULL_HANDLE;
    }

    int resize(int width, int height) {
        if (swapchain) {
            CHECK(vkDeviceWaitIdle(device));
            releaseTargets();
        }
        return makeTargets(width, height);
    }

    int finish() {
        VkResult idle = VK_SUCCESS;
        if (device) {
            idle = vkDeviceWaitIdle(device);
            vkDestroyCommandPool(device, pool, nullptr);
            vkDestroySemaphore(device, available, nullptr);
            vkDestroyFence(device, submitted, nullptr);
            releaseTargets();
            vkDestroyShaderModule(device, vert, nullptr);
            vkDestroyShaderModule(device, frag, nullptr);
            vkDestroyPipelineLayout(device, layout, nullptr);
            vkDestroyDescriptorPool(device, setPool, nullptr);
            vkDestroyDescriptorSetLayout(device, setLayout, nullptr);
            vkDestroySampler(device, sampler, nullptr);
            destroy(texture);
            destroy(staging);
            if(instanceMap){vkUnmapMemory(device,instances.memory);instanceMap=nullptr;}
            destroy(instances);
            destroy(indices);
            destroy(vertices);
            vkDestroyDevice(device, nullptr);
            printf("frames=%u vkDeviceWaitIdle=%d\n", frames, idle);
        }
        if (surface) vkDestroySurfaceKHR(instance, surface, nullptr);
        if (instance) vkDestroyInstance(instance, nullptr);
        return idle;
    }
};
} // namespace

extern "C" int studio_main(ANativeWindow* window) {
    if (!window) return 1;
    audio::Player player;
    Cube cube;
    cube.window = window;
    int status = cube.run();
    int idle = cube.finish();
    fflush(stdout);
    return status ? status : idle;
}
