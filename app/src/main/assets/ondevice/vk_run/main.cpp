// 星轨跑酷 · 点击起跳，跟随箭头越过尖塔、断轨，集齐 50 枚星晶。失败后轻触重试。
// 宿主只提供窗口、输入和资源数据。全部 Vulkan 对象、同步与绘制都在这里。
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
#include <algorithm>
#include "studio_assets.hpp"
#include "sound.hpp"

namespace {
constexpr double duration = 0.0; // 0 表示持续运行，也可指定秒数
constexpr uint64_t timeout = 3000000000ULL;

double now() {
    timespec t{};
    clock_gettime(CLOCK_MONOTONIC, &t);
    return t.tv_sec + t.tv_nsec * 1e-9;
}

struct Push {
    float width,height,time,srgb;
    float travel,feet,phase,score;
    float lastGem,flash,grounded,best;
};
float clockTime;
constexpr int target = 50;
constexpr float speed = 294, gravity = 1540, impulse = 650;
constexpr float span = 680, left = -172, right = 392;
enum Phase { Ready, Running, Crashed, Won };
Phase phase;
int score, best, lastGem=-1;
float travel, feet, vy, grace=.09f, queued, flash, rest;
bool grounded=true;

// 世界坐标以第一块平台为零高度，向下为正。每一段有一座尖塔和一道缺口。
float level(int i) {
    constexpr float heights[] = {0, -22, 5, -10, -32, 0};
    return heights[i % 6];
}
float tower(int i) { return 126 + (i % 3) * 11; }
float tip(int i) { return 46 + (i % 4) * 4; }
float gemX(int i, int j) { return i * span + (j ? 450 : tower(i)); }
float gemY(int i, int j) {
    return (j ? (level(i) + level(i + 1)) * .5f : level(i)) - 161
           + 4 * sinf(clockTime * 4 + i + j);
}

void resetRun() {
    phase = Ready;
    travel = feet = vy = queued = flash = rest = 0;
    grace = .09f;
    grounded = true;
    lastGem = -1;
    score = 0;
}

void finishRun(bool win) {
    phase = win ? Won : Crashed;
    if(win)audio::win(); else audio::boom();
    if (score > best) best = score;
    rest = 0;
    printf("%s  星晶 %d  最佳 %d  /  点击重试\n", win ? "抵达终点！" : "脱离星轨", score, best);
}

void advance(float dt) {
    // 提前轻触会在落地时起跳，刚踏出平台边缘也有短暂宽限。
    if (queued > 0 && grace > 0) {
        vy = -impulse;
        audio::tone(240,695,.19f,.15f);
        grounded = false;
        queued = grace = 0;
    }
    travel += (speed + fminf(travel * .003f, 48.f)) * dt;
    float old = feet;
    vy += gravity * dt;
    feet += vy * dt;
    int i = int((travel - left) / span);
    float x = travel - i * span, y = level(i);
    grounded = x <= right + 8 && vy >= 0 && old <= y && feet >= y;
    if (grounded) { feet = y; vy = 0; }
    grace = grounded ? .09f : grace - dt;
    queued -= dt;
    flash = fmaxf(0, flash - dt);

    float dx = fabsf(x - tower(i));
    float danger = tip(i) * (1 - fmaxf(dx - 12, 0.f) / 25);
    if (feet > 125 || (danger > 0 && feet > y - danger + 4)) {
        finishRun(false);
        return;
    }
    for (int j = 0; j < 2; ++j) {
        int id = 2 * i + j;
        if (id > lastGem && hypotf(travel - gemX(i,j), feet - 28 - gemY(i,j)) < 56) {
            lastGem = id;
            audio::reward(j?880:660);
            flash = .28f;
            ++score;
            if (score == 1 || score % 10 == 0) printf("星晶 +1  /  %d\n", score);
            if (score == target) finishRun(true);
        }
    }
}

void simulate(float dt,bool pressed) {

    rest += dt;
    if (phase == Crashed || phase == Won) {
        if (!pressed || rest < .25f) return;
        resetRun();
    }
    if (pressed) { phase = Running; queued = .14f; }
    // 拆分较长帧，避免一步穿过台面。
    while (phase == Running && dt > 0) {
        float step = fminf(dt, 1.f / 120);
        advance(step);
        dt -= step;
    }
}


void update(Push& p,studio::Touch,bool pressed,float dt){
    clockTime=p.time;
    simulate(dt,pressed);
    p.travel=travel; p.feet=feet; p.phase=float(phase); p.score=float(score);
    p.lastGem=float(lastGem); p.flash=flash; p.grounded=grounded; p.best=float(best);
}
static_assert(sizeof(Push) <= 128);
struct Target { VkImageView view{}; VkFramebuffer fb{}; VkSemaphore rendered{}; };

#define CHECK(call) do { \
    int code = (call); \
    if (code != 0) { \
        fprintf(stderr, "line %d: %s result=%d\n", __LINE__, #call, code); \
        return code; \
    } \
} while (0)

struct StarRun {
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
    Push state{};
    uint32_t frames{};

    int initialize() {
        // 1. 实例和 Android 表面
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName = "StarRun";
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
        fence.flags = VK_FENCE_CREATE_SIGNALED_BIT;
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

    // 3. GLSL 编译出的 SPIR-V 与片元着色器的推送常量。
    int shaders() {
        VkPushConstantRange range{VK_SHADER_STAGE_FRAGMENT_BIT, 0, sizeof(Push)};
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
        state.width = float(size.width);
        state.height = float(size.height);
        state.srgb = format.format == VK_FORMAT_R8G8B8A8_SRGB ||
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

    // 5. 一张颜色附件，渲染结束后自动切到可呈现布局。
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

    // 6. 顶点着色器通过 gl_VertexIndex 生成覆盖屏幕的三角形。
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
        printf("vkCreateGraphicsPipelines=0 push=%zu B\n", sizeof(Push));
        return 0;
    }

    // 7. 等围栏后重新录制命令。呈现操作使用每张交换链图像各自的信号量。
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
        VkRenderPassBeginInfo render{VK_STRUCTURE_TYPE_RENDER_PASS_BEGIN_INFO};
        render.renderPass = pass;
        render.framebuffer = target.fb;
        render.renderArea.extent = size;
        render.clearValueCount = 1;
        render.pClearValues = &clear;
        vkCmdBeginRenderPass(cmd, &render, VK_SUBPASS_CONTENTS_INLINE);
        vkCmdBindPipeline(cmd, VK_PIPELINE_BIND_POINT_GRAPHICS, pipeline);
        vkCmdPushConstants(cmd, layout, VK_SHADER_STAGE_FRAGMENT_BIT, 0, sizeof(state), &state);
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
            printf("frame=1 vkCmdDraw vertices=3 acquire=%d vkQueueSubmit=0 vkQueuePresentKHR=%d\n",
                   acquired, shown);
            fflush(stdout);
        }
        // VK_SUBOPTIMAL_KHR 仍可呈现。下一帧使用宿主报告的尺寸判断是否重建。
        return 0;
    }

    // 8. 每帧读一次触摸并更新游戏。第一帧已按当前 Surface 尺寸设置好宽高。
    int run() {
        CHECK(initialize());
        CHECK(shaders());
        int width = 0, height = 0, retries = 0;
        double previous = now(), deadline = previous, elapsed = 0;
        unsigned resumes = studio::resume_count();
        bool held = false, logged = false;
        while (duration <= 0 || elapsed < duration) {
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
            auto point = studio::touch();
            if (!logged && point.down) {
                printf("touch x=%.3f y=%.3f frame=%u\n", point.x, point.y, frames);
                logged = true;
            }
            state.time = float(elapsed);
            update(state, point, point.down && !held, fminf(.075f, dt));
            held = point.down;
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
        printf("elapsed=%.2fs score=%d\n", elapsed, score);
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
    audio::Player player;
    StarRun game;
    game.window = window;
    int status = game.run();
    int idle = game.finish();
    fflush(stdout);
    return status ? status : idle;
}
