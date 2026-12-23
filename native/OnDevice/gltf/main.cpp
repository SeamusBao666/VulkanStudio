// 生成热气球。balloon.hpp 负责建模，model.hpp 写文件和读回，下面只显示读回的模型。
// 拖动改变角度，点 GLB 或 glTF 选择系统保存位置。取消仍保留本次输出。
#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR
#endif
#include <android/native_window.h>
#include <android/input.h>
#include <vulkan/vulkan.h>
#include <stddef.h>
#include <stdio.h>
#include <string.h>
#include <time.h>
#include <errno.h>
#include <cmath>
#include "model.hpp"
#include "studio_assets.hpp"

namespace {
using balloon::Vertex;
namespace files=studio::files;
constexpr double duration = 0.0; // 0 表示持续运行，也可指定秒数
constexpr float spin = -0.32f;      // 每秒旋转的弧度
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
    float yaw = -.5f, pitch = -.075f;
    float width{}, height{}, button{}, time{};
    int32_t srgbTarget{}, pressed{}, status{};
};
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

struct Preview {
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

    Buffer vertices;
    uint32_t vertexCount{};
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
        app.pApplicationName = "Balloon glTF";
        app.apiVersion = VK_API_VERSION_1_1;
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
        fence.flags = VK_FENCE_CREATE_SIGNALED_BIT; // 首帧没有上一笔提交。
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

    int upload() {
        try {
            auto model=balloon::build();
            vertexCount=uint32_t(model.size());
            CHECK(buffer(vertices,VK_BUFFER_USAGE_VERTEX_BUFFER_BIT,model.data(),model.size()*sizeof(Vertex)));
        } catch(const std::exception& e) {
            fprintf(stderr,"glTF: %s\n",e.what());
            return 1;
        }
        VkPushConstantRange range{both, 0, sizeof(Camera)};
        VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
        li.pushConstantRangeCount = 1;
        li.pPushConstantRanges = &range;
        CHECK(vkCreatePipelineLayout(device, &li, nullptr, &layout));
        VkShaderModuleCreateInfo sh{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
        sh.codeSize = sizeof(studio::main_vert);
        sh.pCode = studio::main_vert;
        CHECK(vkCreateShaderModule(device, &sh, nullptr, &vert));
        sh.codeSize = sizeof(studio::main_frag);
        sh.pCode = studio::main_frag;
        CHECK(vkCreateShaderModule(device, &sh, nullptr, &frag));
        return 0;
    }

    int makeTargets(int width, int height) {
        // 6. 选择表面支持的图像尺寸、颜色格式与透明度模式，使用 FIFO 呈现。
        VkSurfaceCapabilitiesKHR caps{};
        CHECK(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu, surface, &caps));
        // Android 窗口可能仍报告上一张缓冲区的尺寸。依据 Surface 的像素大小重新选择。
        auto clamp = [](int n, uint32_t lo, uint32_t hi) {
            return uint32_t(n) < lo ? lo : (uint32_t(n) > hi ? hi : uint32_t(n));
        };
        size.width = clamp(width, caps.minImageExtent.width, caps.maxImageExtent.width);
        size.height = clamp(height, caps.minImageExtent.height, caps.maxImageExtent.height);
        if (!size.width || !size.height) { printf("Empty surface\n"); return 4; }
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
        camera.width=float(size.width);
        camera.height=float(size.height);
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
        VkVertexInputBindingDescription binding{0, sizeof(Vertex), VK_VERTEX_INPUT_RATE_VERTEX};
        VkVertexInputAttributeDescription attrs[] = {
            {0, 0, VK_FORMAT_R32G32B32_SFLOAT, offsetof(Vertex, position)},
            {1, 0, VK_FORMAT_R32G32B32_SFLOAT, offsetof(Vertex, normal)},
            {2, 0, VK_FORMAT_R32G32B32_SFLOAT, offsetof(Vertex, color)}
        };
        VkPipelineVertexInputStateCreateInfo input{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
        input.vertexBindingDescriptionCount = 1;
        input.pVertexBindingDescriptions = &binding;
        input.vertexAttributeDescriptionCount = 3;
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
        VkDeviceSize offset = 0;
        vkCmdBindVertexBuffers(cmd, 0, 1, &vertices.handle, &offset);
        vkCmdPushConstants(cmd, layout, both, 0, sizeof(camera), &camera);
        vkCmdDraw(cmd, 3, 1, 0, 1);            // 背景
        vkCmdDraw(cmd, vertexCount, 1, 0, 0);  // glTF 网格
        vkCmdDraw(cmd, 3, 1, 0, 2);            // 自绘按钮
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
            printf("frame=1 vkCmdDraw=%u acquire=%d vkQueueSubmit=0 vkQueuePresentKHR=%d\n",
                   vertexCount, acquired, shown);
            fflush(stdout);
        }
        // VK_SUBOPTIMAL_KHR 仍可呈现。下一帧使用宿主报告的尺寸判断是否重建。
        return 0;
    }

    // 10. 拖动时接管角度，松开后按单调时钟自转，旋转速度与帧率无关。
    int run() {
        CHECK(initialize());
        CHECK(upload());
        files::document_request saving;
        bool pending=false;
        double feedback=0;
        int width = 0, height = 0, retries = 0;
        double previous = now(), deadline = previous, elapsed = 0;
        unsigned resumes = studio::resume_count();
        int dragging = -1;

        float lastX = 0, lastY = 0;
        while (duration <= 0 || elapsed < duration) {
            // 键盘可能只改变显示区域。这里选择由合成器处理旋转，按目标像素更新投影。
            auto bounds = studio::window_info();
            if (bounds.width <= 0 || bounds.height <= 0) {
                timespec wait{0, 16000000};
                nanosleep(&wait, nullptr);
                previous = deadline = now();
                continue;
            }
            // 只换窗口相关对象，保留场景、计时和交互状态。
            bool changed = width != bounds.width || height != bounds.height;
            if (changed) retries = 0; // 连续调整窗口时，不把不同尺寸的过期次数相加
            if (changed || retries) {
                width = bounds.width;
                height = bounds.height;
                int rebuilt = resize(width, height);
                if (rebuilt == VK_ERROR_OUT_OF_DATE_KHR && ++retries <= 4) continue;
                CHECK(rebuilt);
                previous = deadline = now();
            }
            unsigned generation = studio::resume_count();
            double t = now();
            // 只跳过跨越暂停的间隔，慢帧仍推进动画。
            float dt = generation == resumes ? float(t - previous) : 0.f;
            resumes = generation;
            elapsed += dt;
            previous = t;
            camera.time=float(elapsed);
            camera.button=fminf(46.f*bounds.density_dpi/160.f,fminf(width*.158f,height*.153f));
            if(changed||!bounds.focused){dragging=-1;camera.pressed=0;}
            auto hit=[&](float x,float y) {
                float u=(x-width*.5f)/camera.button, v=(height-y)/camera.button;
                if(v<.30f || v>1.30f || fabsf(fabsf(u)-1.47f)>1.34f)return 0;
                return u<0?1:2;
            };
            if(pending&&saving.poll()){
                auto result=saving.wait();
                pending=false;
                camera.status=result?2:result.cancelled()?0:3;
                feedback=elapsed+2;
                printf("export %s errno=%d\n",result?"saved":result.cancelled()?"cancelled":"failed",result.error);
                fflush(stdout);
            }
            if(!pending&&elapsed>feedback)camera.status=0;
            studio::MotionEvent event;
            while(studio::poll_motion(event)){
                if(event.action==AMOTION_EVENT_ACTION_CANCEL||event.action==AMOTION_EVENT_ACTION_POINTER_DOWN){
                    dragging=-1;camera.pressed=0;continue;
                }
                if(pending||!event.count||event.action_index<0||event.action_index>=event.count)continue;
                auto& point=event.points[event.action_index];
                if(event.action==AMOTION_EVENT_ACTION_DOWN){
                    dragging=point.id;
                    camera.pressed=hit(point.x,point.y);
                    lastX=point.x; lastY=point.y;
                }else if(event.action==AMOTION_EVENT_ACTION_MOVE&&point.id==dragging){
                    if(camera.pressed){
                        if(hit(point.x,point.y)!=camera.pressed){dragging=-1;camera.pressed=0;}
                    }else{
                        camera.yaw+=(point.x-lastX)*5/width;
                        camera.pitch=std::clamp(camera.pitch+(point.y-lastY)*4/height,-1.48f,1.48f);
                        lastX=point.x;lastY=point.y;
                    }
                }else if(event.action==AMOTION_EVENT_ACTION_UP&&point.id==dragging){
                    if(camera.pressed&&hit(point.x,point.y)==camera.pressed){
                        auto path=files::output(camera.pressed==1?"Balloon.glb":"Balloon.gltf");
                        saving=files::request_save(path);
                        printf("export request %s\n",path.c_str());fflush(stdout);
                        pending=true; camera.status=1;
                    }
                    dragging=-1;camera.pressed=0;
                }
            }
            if(dragging<0)camera.yaw+=dt*spin;
            int result = draw();
            if (result == VK_ERROR_OUT_OF_DATE_KHR && ++retries <= 4) continue;
            CHECK(result);
            if ((changed || retries) && frames > 1) {
                printf("resize frame=%u size=%ux%u presented\n", frames, size.width, size.height);
                fflush(stdout);
            }

            retries = 0;
            // 从上次计划时间累加，睡眠误差不带入下一帧。长时间落后则重新对齐。
            double rest = 1.0 / studio::target_fps();
            deadline += rest;
            double end = now();
            if (deadline < end - rest) deadline = end;
            if (deadline > end) {
                time_t sec = time_t(deadline);
                timespec wake{sec, long((deadline - sec) * 1e9)};
                while (clock_nanosleep(CLOCK_MONOTONIC, TIMER_ABSTIME, &wake, nullptr) == EINTR) {}
            }
        }
        printf("elapsed=%.2fs yaw=%.3f pitch=%.3f\n", elapsed, camera.yaw, camera.pitch);
        return frames ? 0 : VK_ERROR_OUT_OF_DATE_KHR;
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
    Preview preview;
    preview.window = window;
    int status = preview.run();
    int idle = preview.finish();
    fflush(stdout);
    return status ? status : idle;
}
