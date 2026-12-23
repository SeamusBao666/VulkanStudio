// 双指小球 · 同时拖动两个指尖，松开其中一个，另一个仍能单独控制自己的小球。
// 修改参数、管线配置或着色器，点击「运行」即可在设备上重新编译。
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
#include <vector>
#include "studio_assets.hpp"
#include "sound.hpp"
#if __has_include("pico_volume.hpp")
#include "pico_volume.hpp"
#endif

namespace {
constexpr double duration = 0.0; // 0 表示持续运行，也可指定秒数
constexpr uint64_t timeout = 3000000000ULL;
constexpr VkShaderStageFlags stagesUsed = VK_SHADER_STAGE_VERTEX_BIT | VK_SHADER_STAGE_FRAGMENT_BIT;

double now() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec * 1e-9;
}

// 推送常量由 vkCmdPushConstants 写入，成员顺序与着色器相同。
struct Ball {
    float x, y, goalX, goalY; // 归一化坐标，左上角为原点
    float radius = 0.084f, pressed = 0;
};
struct Push {
    float width{}, height{}, time{};
    int32_t srgbTarget{};
    Ball balls[2]{{.31f,.53f,.31f,.53f}, {.69f,.47f,.69f,.47f}};
};
static_assert(sizeof(Push) == 64);
struct Target { VkImageView view{}; VkFramebuffer fb{}; VkSemaphore rendered{}; };

#define CHECK(call) do { \
    int code = (call); \
    if (code != 0) { \
        fprintf(stderr, "line %d: %s result=%d\n", __LINE__, #call, code); \
        return code; \
    } \
} while (0)

struct TouchBall {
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

    VkPipelineLayout layout{};
    VkShaderModule vert{}, frag{};

    VkSwapchainKHR swapchain{};
    VkExtent2D size{};
    std::vector<Target> targets;
    VkRenderPass pass{};
    VkPipeline pipeline{};
    Push pc;
    uint32_t frames{};

    int owner[2]{-1, -1}; // 触点 ID 不随列表顺序变化

    void advance(float elapsed, float dt) {
        pc.time = elapsed;
        auto fingers = studio::touches();
        // 某个手指抬起后，另一个手指仍然控制原来的球。丢失的触点也应释放。
        for (int i = 0; i < 2; ++i) {
            if (owner[i] < 0) continue;
            bool active = false;
            for (auto& p : fingers) {
                if (p.id != owner[i]) continue;
                if (p.released) {
                    pc.balls[i].goalX = p.x;
                    pc.balls[i].goalY = p.y;
                }
                active = p.down;
            }
            if (!active) {
                printf("release id=%d ball=%d\n", owner[i], i);
                owner[i] = -1;
            }
        }
        // 首次按下选最近的空闲球。短按即使在两帧间完成也能留下目标点。
        for (auto& p : fingers) {
            if (p.tapped) printf("tap id=%d x=%.3f y=%.3f\n", p.id, p.x, p.y);
            if (!p.down && !p.pressed) continue; // 已处理的抬起事件不能重新绑定小球
            int i = owner[0] == p.id ? 0 : owner[1] == p.id ? 1 : -1;
            if (i < 0) {
#ifdef PICO_VOLUME_DEMO
                i = p.y < .5f ? 0 : 1;
                if (owner[i] >= 0) continue;
#else
                float nearest = INFINITY;
                for (int j = 0; j < 2; ++j) {
                    if (owner[j] >= 0) continue;
                    const auto& ball = pc.balls[j];
                    float d = hypotf((p.x - ball.x) * pc.width, (p.y - ball.y) * pc.height);
                    if (d < nearest) { nearest = d; i = j; }
                }
                if (i < 0) continue; // 已有两个手指在拖动
#endif
                owner[i] = p.id;
                float pitch=(i?660.f:440.f)*(1.2f-.4f*p.y);
                audio::tone(pitch*1.5f,pitch,.25f,.16f,2*p.x-1);
                printf("touch x=%.3f y=%.3f id=%d ball=%d active=%d\n", p.x, p.y, p.id, i,
                       int(owner[0] >= 0) + int(owner[1] >= 0));
            }
            pc.balls[i].goalX = p.x;
            pc.balls[i].goalY = p.y;
        }
        constexpr float follow = 12.0f;
        float weight = 1.0f - expf(-follow * dt);
        for (int i = 0; i < 2; ++i) {
            auto& b = pc.balls[i];
#ifdef PICO_VOLUME_DEMO
            b.goalX = fminf(.90f, fmaxf(.10f, b.goalX));
#endif
            b.pressed = owner[i] >= 0 ? 1.f : 0.f;
            b.x += (b.goalX - b.x) * weight;
            b.y += (b.goalY - b.y) * weight;
        }
    }

    int initialize() {
        // 1. 实例和 Android 表面
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName = "TouchBall";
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
        fence.flags = VK_FENCE_CREATE_SIGNALED_BIT; // 首帧可以立即开始。
        CHECK(vkCreateFence(device, &fence, nullptr, &submitted));
        VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        CHECK(vkCreateSemaphore(device, &sem, nullptr, &available));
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

    // 3. 使用编译得到的 SPIR-V 和推送常量，不依赖描述符集。
    int makeShaders() {
        VkPushConstantRange range{stagesUsed, 0, sizeof(Push)};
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
        // 4. 选择表面支持的图像尺寸、颜色格式与透明度模式，使用 FIFO 呈现。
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
        pc.width = float(size.width);
        pc.height = float(size.height);
        pc.srgbTarget = format.format == VK_FORMAT_R8G8B8A8_SRGB ||
                        format.format == VK_FORMAT_B8G8R8A8_SRGB;
        CHECK(renderPass(format.format));
        CHECK(makePipeline());

        // 每张交换链图像配一个呈现信号量。只有再次获得这张图后才复用它。
        targets.resize(count);
        VkSemaphoreCreateInfo sem{VK_STRUCTURE_TYPE_SEMAPHORE_CREATE_INFO};
        for (uint32_t i = 0; i < count; ++i) {
            Target& target = targets[i];
            CHECK(vkCreateSemaphore(device, &sem, nullptr, &target.rendered));
            CHECK(view(images[i], format.format, VK_IMAGE_ASPECT_COLOR_BIT, target.view));
            VkFramebufferCreateInfo fb{VK_STRUCTURE_TYPE_FRAMEBUFFER_CREATE_INFO};
            fb.renderPass = pass;
            fb.attachmentCount = 1;
            fb.pAttachments = &target.view;
            fb.width = size.width;
            fb.height = size.height;
            fb.layers = 1;
            CHECK(vkCreateFramebuffer(device, &fb, nullptr, &target.fb));
        }
        return 0;
    }

    // 5. 只使用一个颜色附件，结束时自动切换到呈现布局。
    int renderPass(VkFormat colorFormat) {
        VkAttachmentDescription color{};
        color.format = colorFormat;
        color.samples = VK_SAMPLE_COUNT_1_BIT;
        color.loadOp = VK_ATTACHMENT_LOAD_OP_CLEAR;
        color.storeOp = VK_ATTACHMENT_STORE_OP_STORE;
        color.stencilLoadOp = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
        color.stencilStoreOp = VK_ATTACHMENT_STORE_OP_DONT_CARE;
        color.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        color.finalLayout = VK_IMAGE_LAYOUT_PRESENT_SRC_KHR;
        VkAttachmentReference c{0, VK_IMAGE_LAYOUT_COLOR_ATTACHMENT_OPTIMAL};
        VkSubpassDescription sub{};
        sub.pipelineBindPoint = VK_PIPELINE_BIND_POINT_GRAPHICS;
        sub.colorAttachmentCount = 1;
        sub.pColorAttachments = &c;
        VkSubpassDependency dep{};
        dep.srcSubpass = VK_SUBPASS_EXTERNAL;
        dep.dstSubpass = 0;
        dep.srcStageMask = dep.dstStageMask = VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
        dep.dstAccessMask = VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT;
        VkRenderPassCreateInfo rp{VK_STRUCTURE_TYPE_RENDER_PASS_CREATE_INFO};
        rp.attachmentCount = 1;
        rp.pAttachments = &color;
        rp.subpassCount = rp.dependencyCount = 1;
        rp.pSubpasses = &sub;
        rp.pDependencies = &dep;
        return vkCreateRenderPass(device, &rp, nullptr, &pass);
    }

    // 6. 顶点着色器利用 gl_VertexIndex 生成三角形，不用单独上传顶点。
    int makePipeline() {
        VkPipelineShaderStageCreateInfo stages[] = {
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, nullptr, 0, VK_SHADER_STAGE_VERTEX_BIT, vert, "main"},
            {VK_STRUCTURE_TYPE_PIPELINE_SHADER_STAGE_CREATE_INFO, nullptr, 0, VK_SHADER_STAGE_FRAGMENT_BIT, frag, "main"}
        };
        VkPipelineVertexInputStateCreateInfo input{VK_STRUCTURE_TYPE_PIPELINE_VERTEX_INPUT_STATE_CREATE_INFO};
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
        pi.pColorBlendState = &blend;
        pi.layout = layout;
        pi.renderPass = pass;
        CHECK(vkCreateGraphicsPipelines(device, VK_NULL_HANDLE, 1, &pi, nullptr, &pipeline));
        printf("vkCreateGraphicsPipelines=0\n");
        return 0;
    }

    // 7. 同时只让一帧绘制在途。等待围栏后可以重录命令。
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
        VkClearValue clear{};
        clear.color = pc.srgbTarget ? VkClearColorValue{{0.0025f, 0.0048f, 0.0143f, 1}}
                                    : VkClearColorValue{{0.032f, 0.059f, 0.125f, 1}};
        VkRenderPassBeginInfo render{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        render.renderPass = pass;
        render.framebuffer = target.fb;
        render.renderArea.extent = size;
        render.clearValueCount = 1;
        render.pClearValues = &clear;
        vkCmdBeginRenderPass(cmd, &render, VK_SUBPASS_CONTENTS_INLINE);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        vkCmdPushConstants(cmd, layout, stagesUsed, 0, sizeof(pc), &pc);
        vkCmdDraw(cmd, 3, 1, 0, 0);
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
            printf("frame=1 vkCmdDraw=3 acquire=%d vkQueueSubmit=0 vkQueuePresentKHR=%d\n",
                   acquired, shown);
            fflush(stdout);
        }
        // VK_SUBOPTIMAL_KHR 仍可呈现。下一帧使用宿主报告的尺寸判断是否重建。
        return 0;
    }

    // 8. 使用单调时钟计算经过时间。刷新率变化时动画速度保持稳定。
    int run() {
        CHECK(initialize());
        CHECK(makeShaders());
        int width = 0, height = 0, retries = 0;
        double previous = now(), deadline = previous, elapsed = 0;
        unsigned resumes = studio::resume_count();
        while (duration <= 0 || elapsed < duration) {
#ifdef PICO_VOLUME_DEMO
            if (volume::stopping()) break;
#endif
            auto bounds = studio::window_size();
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
            advance(float(elapsed), dt);
#ifdef PICO_VOLUME_DEMO
            // 两条滑轨分别控制 Volume 飞船的偏航和俯仰。
            volume::rotate((pc.balls[0].x - .5f) * 450, (pc.balls[1].x - .5f) * 180);
#endif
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
        printf("elapsed=%.2fs\n", elapsed);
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
#ifdef PICO_VOLUME_DEMO
    volume::Worker volumeThread;
#endif
    audio::Player player;
    TouchBall scene;
#ifdef PICO_VOLUME_DEMO
    for(auto& knob : scene.pc.balls) knob.x = knob.goalX = .5f;
#endif
    scene.window = window;
    int status = scene.run();
    int idle = scene.finish();
    fflush(stdout);
    return status ? status : idle;
}
