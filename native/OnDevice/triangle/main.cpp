// 这是整个原生程序。宿主只传入窗口，窗口在 studio_main 返回前有效。
// 每个窗口尺寸只画一帧。可从顶点颜色、清屏色或标出的两处管线状态开始改。
#ifndef VK_USE_PLATFORM_ANDROID_KHR
#define VK_USE_PLATFORM_ANDROID_KHR
#endif
#include <android/native_window.h>
#include <vulkan/vulkan.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <time.h>

// 顶点着色器通过 gl_VertexIndex 从推送常量取顶点。负 Y 在屏幕上方。
struct Vertex { float position[4], color[4]; };
const Vertex vertices[] = {
    {{ 0.00f, -0.87f, 0, 1}, {0.08f, 1.00f, 0.84f, 1}},
    {{-0.86f,  0.62f, 0, 1}, {0.48f, 0.18f, 1.00f, 1}},
    {{ 0.86f,  0.62f, 0, 1}, {1.00f, 0.26f, 0.39f, 1}}
};
const VkClearValue background = {{{0.035f, 0.05f, 0.10f, 1.0f}}};

#include "studio_assets.hpp"
constexpr bool watchResize = true; // 改成 false 恢复单帧绘制后立即返回

#define CHECK(call) do { \
    VkResult r = (call); \
    if (r != VK_SUCCESS) { \
        printf("line %d  %s  VkResult=%d\n", __LINE__, #call, int(r)); \
        return int(r); \
    } \
} while (0)

// 仅用于接收枚举查询结果，不需要 C++ 标准库。
template<class T> struct List {
    T* data = nullptr;
    bool allocate(uint32_t count) {
        free(data);
        data = static_cast<T*>(calloc(count, sizeof(T)));
        return data != nullptr;
    }
};

#pragma GCC visibility push(default)
extern "C" int studio_main(ANativeWindow* window) {
    if (!window) { printf("No Android window\n"); fflush(stdout); return 1; }

    VkInstance instance{};
    VkSurfaceKHR surface{};
    VkPhysicalDevice gpu{};
    VkDevice device{};
    VkQueue queue{};
    uint32_t family = 0;
    List<VkPhysicalDevice> devices;
    List<VkExtensionProperties> ext;
    List<VkQueueFamilyProperties> queues;
    List<VkSurfaceFormatKHR> formats;
    List<VkImage> images;

    // 把工作放在局部函数中，正常结束和中途出错都会走到末尾统一释放。
    auto initialize = [&]() -> int {
        // 1. 实例和 Android 表面
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName = "Vulkan Triangle";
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
        CHECK(vkEnumeratePhysicalDevices(instance, &count, nullptr));
        if (!count) { printf("No Vulkan GPU\n"); return 2; }
        if (!devices.allocate(count)) return VK_ERROR_OUT_OF_HOST_MEMORY;
        CHECK(vkEnumeratePhysicalDevices(instance, &count, devices.data));
        for (uint32_t i = 0; i < count && !gpu; ++i) {
            VkPhysicalDevice candidate = devices.data[i];
            VkPhysicalDeviceProperties props;
            vkGetPhysicalDeviceProperties(candidate, &props);
            if (props.apiVersion < VK_API_VERSION_1_1) continue;
            uint32_t n = 0;
            CHECK(vkEnumerateDeviceExtensionProperties(candidate, nullptr, &n, nullptr));
            if (!n) continue;
            if (!ext.allocate(n)) return VK_ERROR_OUT_OF_HOST_MEMORY;
            CHECK(vkEnumerateDeviceExtensionProperties(candidate, nullptr, &n, ext.data));
            bool hasSwapchain = false;
            for (uint32_t k = 0; k < n; ++k)
                if (strcmp(ext.data[k].extensionName, VK_KHR_SWAPCHAIN_EXTENSION_NAME) == 0)
                    hasSwapchain = true;
            if (!hasSwapchain) continue;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &n, nullptr);
            if (!queues.allocate(n)) return VK_ERROR_OUT_OF_HOST_MEMORY;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &n, queues.data);
            for (uint32_t k = 0; k < n; ++k) {
                if (!(queues.data[k].queueFlags & VK_QUEUE_GRAPHICS_BIT)) continue;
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
        return 0;
    };

    unsigned frame = 0;
    int result = initialize(), retries = 0, width = 0, height = 0;
    while (!result) {
        auto bounds = studio::window_size();
        if (bounds.width <= 0 || bounds.height <= 0) {
            timespec wait{0, 50000000};
            nanosleep(&wait, nullptr);
            continue;
        }
        if (bounds.width != width || bounds.height != height) retries = 0;
        width = bounds.width;
        height = bounds.height;
        // 复用实例和设备。下面的对象随窗口变化重新创建，每次只绘制一次。
        VkSwapchainKHR swapchain{};
        VkImageView imageView{};
        VkRenderPass pass{};
        VkFramebuffer framebuffer{};
        VkShaderModule vert{}, frag{};
        VkPipelineLayout layout{};
        VkPipeline pipeline{};
        VkCommandPool pool{};
        VkSemaphore available{}, rendered{};
        VkFence submitted{};
        VkExtent2D size{};
        auto draw = [&]() -> int {
            // 3. 采用 Surface 的像素大小，并限制在驱动支持的范围内。
            uint32_t count = 0;
            VkSurfaceCapabilitiesKHR caps{};
            CHECK(vkGetPhysicalDeviceSurfaceCapabilitiesKHR(gpu, surface, &caps));
            auto clamp = [](int n, uint32_t lo, uint32_t hi) {
                return uint32_t(n) < lo ? lo : (uint32_t(n) > hi ? hi : uint32_t(n));
            };
            size.width = clamp(bounds.width, caps.minImageExtent.width, caps.maxImageExtent.width);
            size.height = clamp(bounds.height, caps.minImageExtent.height, caps.maxImageExtent.height);
            if (!size.width || !size.height) { printf("Empty surface\n"); return 4; }
            CHECK(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, &count, nullptr));
            if (!count) { printf("No surface formats\n"); return 5; }
            if (!formats.allocate(count)) return VK_ERROR_OUT_OF_HOST_MEMORY;
            CHECK(vkGetPhysicalDeviceSurfaceFormatsKHR(gpu, surface, &count, formats.data));
            VkSurfaceFormatKHR format = formats.data[0];
            for (uint32_t i = 0; i < count; ++i) {
                auto f = formats.data[i];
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
            if (!images.allocate(count)) return VK_ERROR_OUT_OF_HOST_MEMORY;
            CHECK(vkGetSwapchainImagesKHR(device, swapchain, &count, images.data));
            printf("vkCreateSwapchainKHR=0 size=%ux%u images=%u format=%d\n", size.width, size.height, count, format.format);

            // 4. 渲染通道负责清屏。绘制结束后将颜色附件切换到可呈现布局。
            VkAttachmentDescription color{};
            color.format = format.format;
            color.samples = VK_SAMPLE_COUNT_1_BIT;
            color.loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR;
            color.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
            color.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
            color.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
            color.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
            color.finalLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
            VkAttachmentReference ref{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
            VkSubpassDescription sub{};
            sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
            sub.colorAttachmentCount = 1;
            sub.pColorAttachments = &ref;
            VkSubpassDependency dep{};
            dep.srcSubpass = VK_SUBPASS_EXTERNAL;
            dep.dstSubpass = 0;
            dep.srcStageMask = dep.dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            dep.dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
            VkRenderPassCreateInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
            rp.attachmentCount = rp.subpassCount = rp.dependencyCount = 1;
            rp.pAttachments = &color;
            rp.pSubpasses = &sub;
            rp.pDependencies = &dep;
            CHECK(vkCreateRenderPass(device, &rp, nullptr, &pass));

            // 5. 创建两个着色器模块和图形管线。三个顶点共占 96 字节推送常量。
            VkShaderModuleCreateInfo shader{VK_STRUCTURE_TYPE_SHADER_MODULE_CREATE_INFO};
            shader.codeSize = sizeof(studio::main_vert);
            shader.pCode = studio::main_vert;
            CHECK(vkCreateShaderModule(device, &shader, nullptr, &vert));
            shader.codeSize = sizeof(studio::main_frag);
            shader.pCode = studio::main_frag;
            CHECK(vkCreateShaderModule(device, &shader, nullptr, &frag));
            VkPipelineShaderStageCreateInfo stages[] = {
                {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, nullptr, 0, VK_SHADER_STAGE_VERTEX_BIT, vert, "main"},
                {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, nullptr, 0, VK_SHADER_STAGE_FRAGMENT_BIT, frag, "main"}
            };
            VkPushConstantRange range{VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof(vertices)};
            VkPipelineLayoutCreateInfo li{VK_STRUCTURE_TYPE_PIPELINE_LAYOUT_CREATE_INFO};
            li.pushConstantRangeCount = 1;
            li.pPushConstantRanges = &range;
            CHECK(vkCreatePipelineLayout(device, &li, nullptr, &layout));
            VkPipelineVertexInputStateCreateInfo input{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
            VkPipelineInputAssemblyStateCreateInfo assembly{VK_STRUCTURE_TYPE_PIPELINE_INPUT_ASSEMBLY_STATE_CREATE_INFO};
            assembly.topology = VK_PRIMITIVE_TOPOLOGY_TRIANGLE_LIST;
            float side = float(size.width < size.height ? size.width : size.height);
            VkViewport viewport{(size.width-side)/2, (size.height-side)/2, side, side, 0, 1};
            VkRect2D scissor{{0, 0}, size};
            VkPipelineViewportStateCreateInfo vp{VK_STRUCTURE_TYPE_PIPELINE_VIEWPORT_STATE_CREATE_INFO};
            vp.viewportCount = vp.scissorCount = 1;
            vp.pViewports = &viewport;
            vp.pScissors = &scissor;
            VkPipelineRasterizationStateCreateInfo raster{VK_STRUCTURE_TYPE_PIPELINE_RASTERIZATION_STATE_CREATE_INFO};
            raster.polygonMode = VK_POLYGON_MODE_FILL;
            raster.cullMode = VK_CULL_MODE_NONE;
            raster.lineWidth = 1.0f;
            // 实验 A：改成 VK_TRUE 会丢弃所有图元，画面只剩清屏色。
            raster.rasterizerDiscardEnable = VK_FALSE;
            VkPipelineMultisampleStateCreateInfo ms{VK_STRUCTURE_TYPE_PIPELINE_MULTISAMPLE_STATE_CREATE_INFO};
            ms.rasterizationSamples = VK_SAMPLE_COUNT_1_BIT;
            VkPipelineColorBlendAttachmentState write{};
            // 实验 B：恢复光栅化，下面的值改为 VK_COLOR_COMPONENT_R_BIT，只有红通道写入。
            write.colorWriteMask = VK_COLOR_COMPONENT_R_BIT | VK_COLOR_COMPONENT_G_BIT | VK_COLOR_COMPONENT_B_BIT | VK_COLOR_COMPONENT_A_BIT;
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
            pi.pColorBlendState = &blend;
            pi.layout = layout;
            pi.renderPass = pass;
            CHECK(vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, 1, &pi, nullptr, &pipeline));
            printf("vkCreateGraphicsPipelines=0 discard=%u colorWriteMask=0x%x\n",
                   raster.rasterizerDiscardEnable, write.colorWriteMask);
            fflush(stdout);

            // 6. 单帧示例只为实际获得的图像创建视图和帧缓冲。
            VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
            CHECK(vkCreateSemaphore(device, &sem, nullptr, &available));
            CHECK(vkCreateSemaphore(device, &sem, nullptr, &rendered));
            VkFenceCreateInfo fence{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
            CHECK(vkCreateFence(device, &fence, nullptr, &submitted));
            const uint64_t timeout = 3000000000ULL;
            uint32_t index = 0;
            VkResult acquired = vkAcquireNextImageKHR(device, swapchain, timeout, available, VK_NULL_HANDLE, &index);
            printf("vkAcquireNextImageKHR=%d index=%u\n", acquired, index);
            if (acquired != VK_SUCCESS && acquired != VK_SUBOPTIMAL_KHR) return acquired;
            VkImageViewCreateInfo view{VK_STRUCTURE_TYPE_IMAGE_VIEW_CREATE_INFO};
            view.image = images.data[index];
            view.viewType = VK_IMAGE_VIEW_TYPE_2D;
            view.format = format.format;
            view.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
            CHECK(vkCreateImageView(device, &view, nullptr, &imageView));
            VkFramebufferCreateInfo fb{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
            fb.renderPass = pass;
            fb.attachmentCount = 1;
            fb.pAttachments = &imageView;
            fb.width = size.width;
            fb.height = size.height;
            fb.layers = 1;
            CHECK(vkCreateFramebuffer(device, &fb, nullptr, &framebuffer));

            // 7. 分配命令缓冲，记录清屏、绑定管线、传顶点和绘制。
            VkCommandPoolCreateInfo cp{VK_STRUCTURE_TYPE_COMMAND_POOL_CREATE_INFO};
            cp.queueFamilyIndex = family;
            CHECK(vkCreateCommandPool(device, &cp, nullptr, &pool));
            VkCommandBufferAllocateInfo ai{VK_STRUCTURE_TYPE_COMMAND_BUFFER_ALLOCATE_INFO};
            ai.commandPool = pool;
            ai.level = VK_COMMAND_BUFFER_LEVEL_PRIMARY;
            ai.commandBufferCount = 1;
            VkCommandBuffer cmd{};
            CHECK(vkAllocateCommandBuffers(device, &ai, &cmd));
            VkCommandBufferBeginInfo begin{VK_STRUCTURE_TYPE_COMMAND_BUFFER_BEGIN_INFO};
            begin.flags = VK_COMMAND_BUFFER_USAGE_ONE_TIME_SUBMIT_BIT;
            CHECK(vkBeginCommandBuffer(cmd, &begin));
            VkRenderPassBeginInfo render{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
            render.renderPass = pass;
            render.framebuffer = framebuffer;
            render.renderArea.extent = size;
            render.clearValueCount = 1;
            render.pClearValues = &background;
            vkCmdBeginRenderPass(cmd, &render, VK_SUBPASS_CONTENTS_INLINE);
            vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
            vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_VERTEX_BIT, 0, sizeof(vertices), vertices);
            const uint32_t vertexCount = sizeof(vertices) / sizeof(Vertex);
            vkCmdDraw(cmd, vertexCount, 1, 0, 0);
            vkCmdEndRenderPass(cmd);
            CHECK(vkEndCommandBuffer(cmd));
            printf("frame=%u vkCmdDraw vertices=%u vkEndCommandBuffer=0\n", frame+1, vertexCount);

            // 8. 先等交换链图像可用，再写颜色。呈现操作等待绘制完成。
            VkPipelineStageFlags wait = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
            VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
            submit.waitSemaphoreCount = submit.commandBufferCount = submit.signalSemaphoreCount = 1;
            submit.pWaitSemaphores = &available;
            submit.pWaitDstStageMask = &wait;
            submit.pCommandBuffers = &cmd;
            submit.pSignalSemaphores = &rendered;
            CHECK(vkQueueSubmit(queue, 1, &submit, submitted));
            VkPresentInfoKHR present{VK_STRUCTURE_TYPE_PRESENT_INFO_KHR};
            present.waitSemaphoreCount = present.swapchainCount = 1;
            present.pWaitSemaphores = &rendered;
            present.pSwapchains = &swapchain;
            present.pImageIndices = &index;
            VkResult shown = vkQueuePresentKHR(queue, &present);
            printf("vkQueueSubmit=0 vkQueuePresentKHR=%d\n", shown);
            if (shown != VK_SUCCESS && shown != VK_SUBOPTIMAL_KHR) return shown;
            studio::frame_presented();
            CHECK(vkWaitForFences(device, 1, &submitted, VK_TRUE, timeout));
            return 0;
        };
        result = draw();
        if (!result) {
            if (++frame > 1)
                printf("resize frame=%u size=%ux%u presented\n", frame, size.width, size.height);
            fflush(stdout);
            retries = 0;
            // 画面静止时保留最后一帧，低频查看尺寸，不向 GPU 反复提交。
            while (watchResize) {
                timespec wait{0, 50000000};
                nanosleep(&wait, nullptr);
                auto next = studio::window_size();
                if (next.width != bounds.width || next.height != bounds.height) break;
            }
        }

        // 9. 等队列空闲后按依赖顺序销毁，再根据新尺寸重建交换链。
        VkResult idle = vkDeviceWaitIdle(device);
        if (idle != VK_SUCCESS) result = idle;
        vkDestroyCommandPool(device, pool, nullptr);
        vkDestroyFence(device, submitted, nullptr);
        vkDestroySemaphore(device, rendered, nullptr);
        vkDestroySemaphore(device, available, nullptr);
        vkDestroyFramebuffer(device, framebuffer, nullptr);
        vkDestroyImageView(device, imageView, nullptr);
        vkDestroyPipeline(device, pipeline, nullptr);
        vkDestroyPipelineLayout(device, layout, nullptr);
        vkDestroyShaderModule(device, frag, nullptr);
        vkDestroyShaderModule(device, vert, nullptr);
        vkDestroyRenderPass(device, pass, nullptr);
        vkDestroySwapchainKHR(device, swapchain, nullptr);
        if (result == VK_ERROR_OUT_OF_DATE_KHR && ++retries <= 4) {
            result = 0;
            continue;
        }
        if (!watchResize) break;
    }
    free(images.data);
    free(formats.data);
    free(queues.data);
    free(ext.data);
    free(devices.data);
    if (device) vkDestroyDevice(device, nullptr);
    if (surface) vkDestroySurfaceKHR(instance, surface, nullptr);
    if (instance) vkDestroyInstance(instance, nullptr);
    fflush(stdout);
    return result;
}
#pragma GCC visibility pop
