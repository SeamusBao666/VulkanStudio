// 独立的 int main()。把像素从 CPU 上传到 Vulkan 图像，再拷回 CPU 逐个核对。
// 修改 seed 后重跑，观察回读的校验和。
#include <vulkan/vulkan.h>
#include <cstdio>
#include <vector>

constexpr uint32_t seed = 0x365ac12bu;
constexpr uint32_t width = 64, height = 32, pixels = width * height;
constexpr VkDeviceSize bytes = pixels * sizeof(uint32_t);
static uint32_t pattern(uint32_t i) { return (i * 0x9e3779b9u) ^ seed; }

#define CHECK(call) do { \
    VkResult result = (call); \
    if (result != VK_SUCCESS) { \
        std::fprintf(stderr, "line %d: %s VkResult=%d\n", __LINE__, #call, int(result)); \
        return int(result); \
    } \
} while (0)

int main() {
    VkInstance instance{};
    VkDevice device{};
    VkBuffer buffer{};
    VkImage image{};
    VkDeviceMemory hostMemory{}, imageMemory{};
    VkCommandPool pool{};
    VkFence fence{};
    void* mapped = nullptr;

    auto run = [&]() -> int {
        VkApplicationInfo app{VK_STRUCTURE_TYPE_APPLICATION_INFO};
        app.pApplicationName = "Vulkan resource probe";
        app.apiVersion = VK_API_VERSION_1_1;
        VkInstanceCreateInfo ci{VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO};
        ci.pApplicationInfo = &app;
        CHECK(vkCreateInstance(&ci, nullptr, &instance));
        uint32_t n = 0;
        CHECK(vkEnumeratePhysicalDevices(instance, &n, nullptr));
        if (!n) { std::puts("No GPU"); return 10; }
        std::vector<VkPhysicalDevice> devices(n);
        CHECK(vkEnumeratePhysicalDevices(instance, &n, devices.data()));

        // 图形队列也具备传输能力，不需要显示窗口或交换链。
        VkPhysicalDevice gpu{};
        uint32_t family = 0;
        for (auto candidate : devices) {
            VkPhysicalDeviceProperties props{};
            vkGetPhysicalDeviceProperties(candidate, &props);
            if (props.apiVersion < VK_API_VERSION_1_1) continue;
            uint32_t count = 0;
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &count, nullptr);
            std::vector<VkQueueFamilyProperties> queues(count);
            vkGetPhysicalDeviceQueueFamilyProperties(candidate, &count, queues.data());
            for (uint32_t i = 0; i < count; ++i) {
                if (!(queues[i].queueFlags & VK_QUEUE_GRAPHICS_BIT)) continue;
                gpu = candidate;
                family = i;
                std::printf("GPU=%s queue=%u\n", props.deviceName, family);
                break;
            }
            if (gpu) break;
        }
        if (!gpu) { std::puts("No Vulkan 1.1 graphics queue"); return 11; }
        float priority = 1.0f;
        VkDeviceQueueCreateInfo qi{VK_STRUCTURE_TYPE_DEVICE_QUEUE_CREATE_INFO};
        qi.queueFamilyIndex = family;
        qi.queueCount = 1;
        qi.pQueuePriorities = &priority;
        VkDeviceCreateInfo di{VK_STRUCTURE_TYPE_DEVICE_CREATE_INFO};
        di.queueCreateInfoCount = 1;
        di.pQueueCreateInfos = &qi;
        CHECK(vkCreateDevice(gpu, &di, nullptr, &device));
        VkQueue queue{};
        vkGetDeviceQueue(device, family, 0, &queue);
        std::puts("vkCreateInstance=0 vkCreateDevice=0");

        // 缓冲区前半段用于上传，后半段用于回读。图像单独分配内存。
        VkBufferCreateInfo b{VK_STRUCTURE_TYPE_BUFFER_CREATE_INFO};
        b.size = 2 * bytes;
        b.usage = VK_BUFFER_USAGE_TRANSFER_SRC_BIT | VK_BUFFER_USAGE_TRANSFER_DST_BIT;
        b.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        CHECK(vkCreateBuffer(device, &b, nullptr, &buffer));

        VkImageCreateInfo im{VK_STRUCTURE_TYPE_IMAGE_CREATE_INFO};
        im.imageType = VK_IMAGE_TYPE_2D;
        im.format = VK_FORMAT_R8G8B8A8_UNORM;
        im.extent = {width, height, 1};
        im.mipLevels = im.arrayLayers = 1;
        im.samples = VK_SAMPLE_COUNT_1_BIT;
        im.tiling = VK_IMAGE_TILING_OPTIMAL;
        im.usage = VK_IMAGE_USAGE_TRANSFER_SRC_BIT | VK_IMAGE_USAGE_TRANSFER_DST_BIT;
        im.sharingMode = VK_SHARING_MODE_EXCLUSIVE;
        im.initialLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        CHECK(vkCreateImage(device, &im, nullptr, &image));
        std::printf("vkCreateBuffer=0 vkCreateImage=0 RGBA8 %ux%u\n", width, height);

        VkPhysicalDeviceMemoryProperties memory{};
        vkGetPhysicalDeviceMemoryProperties(gpu, &memory);
        auto allocate = [&](bool host, VkDeviceMemory* out) -> int {
            VkMemoryRequirements req{};
            VkMemoryDedicatedAllocateInfo dedicated{VK_STRUCTURE_TYPE_MEMORY_DEDICATED_ALLOCATE_INFO};
            if (host) {
                dedicated.buffer = buffer;
                vkGetBufferMemoryRequirements(device, buffer, &req);
            } else {
                dedicated.image = image;
                vkGetImageMemoryRequirements(device, image, &req);
            }
            VkMemoryAllocateInfo alloc{VK_STRUCTURE_TYPE_MEMORY_ALLOCATE_INFO};
            alloc.pNext = &dedicated;
            alloc.allocationSize = req.size;
            for (uint32_t i = 0; i < memory.memoryTypeCount; ++i) {
                if (!(req.memoryTypeBits & (1u << i))) continue;
                auto flags = memory.memoryTypes[i].propertyFlags;
                if (flags & (VK_MEMORY_PROPERTY_PROTECTED_BIT | VK_MEMORY_PROPERTY_LAZILY_ALLOCATED_BIT)) continue;
                if (host && !(flags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT)) continue;
                alloc.memoryTypeIndex = i;
                CHECK(vkAllocateMemory(device, &alloc, nullptr, out));
                std::printf("vkAllocateMemory=0 %s type=%u flags=0x%x bytes=%llu\n",
                    host ? "buffer" : "image", i, flags, static_cast<unsigned long long>(req.size));
                return 0;
            }
            std::fprintf(stderr, "No memory type for %s\n", host ? "buffer" : "image");
            return 12;
        };
        if (int err = allocate(true, &hostMemory)) return err;
        if (int err = allocate(false, &imageMemory)) return err;
        CHECK(vkBindBufferMemory(device, buffer, hostMemory, 0));
        CHECK(vkBindImageMemory(device, image, imageMemory, 0));
        CHECK(vkMapMemory(device, hostMemory, 0, VK_WHOLE_SIZE, 0, &mapped));
        auto data = static_cast<uint32_t*>(mapped);
        for (uint32_t i = 0; i < pixels; ++i) {
            data[i] = pattern(i);
            data[pixels + i] = ~pattern(i); // 未执行拷贝时每个像素都将不匹配。
        }
        // 整块映射、刷新和失效，兼容没有 HOST_COHERENT 的可见内存。
        VkMappedMemoryRange range{VK_STRUCTURE_TYPE_MAPPED_MEMORY_RANGE};
        range.memory = hostMemory;
        range.size = VK_WHOLE_SIZE;
        CHECK(vkFlushMappedMemoryRanges(device, 1, &range));
        std::puts("vkBindBufferMemory=0 vkBindImageMemory=0 vkMapMemory=0 flush=0");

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

        VkImageMemoryBarrier barrier{VK_STRUCTURE_TYPE_IMAGE_MEMORY_BARRIER};
        barrier.image = image;
        barrier.subresourceRange = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 1, 0, 1};
        barrier.srcQueueFamilyIndex = barrier.dstQueueFamilyIndex = VK_QUEUE_FAMILY_IGNORED;
        barrier.oldLayout = VK_IMAGE_LAYOUT_UNDEFINED;
        barrier.newLayout = VK_IMAGE_LAYOUT_TRANSFER_DST_OPTIMAL;
        barrier.dstAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TOP_OF_PIPE_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &barrier);
        VkBufferImageCopy region{};
        region.imageSubresource = {VK_IMAGE_ASPECT_COLOR_BIT, 0, 0, 1};
        region.imageExtent = im.extent;
        vkCmdCopyBufferToImage(cmd, buffer, image, barrier.newLayout, 1, &region);

        // 布局转换保证传输写入对接下来的读取可见。
        barrier.oldLayout = barrier.newLayout;
        barrier.newLayout = VK_IMAGE_LAYOUT_TRANSFER_SRC_OPTIMAL;
        barrier.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        barrier.dstAccessMask = VK_ACCESS_TRANSFER_READ_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_TRANSFER_BIT,
                             0, 0, nullptr, 0, nullptr, 1, &barrier);
        region.bufferOffset = bytes;
        vkCmdCopyImageToBuffer(cmd, image, barrier.newLayout, buffer, 1, &region);
        VkMemoryBarrier readback{VK_STRUCTURE_TYPE_MEMORY_BARRIER};
        readback.srcAccessMask = VK_ACCESS_TRANSFER_WRITE_BIT;
        readback.dstAccessMask = VK_ACCESS_HOST_READ_BIT;
        vkCmdPipelineBarrier(cmd, VK_PIPELINE_STAGE_TRANSFER_BIT, VK_PIPELINE_STAGE_HOST_BIT,
                             0, 1, &readback, 0, nullptr, 0, nullptr);
        CHECK(vkEndCommandBuffer(cmd));

        VkFenceCreateInfo fi{VK_STRUCTURE_TYPE_FENCE_CREATE_INFO};
        CHECK(vkCreateFence(device, &fi, nullptr, &fence));
        VkSubmitInfo submit{VK_STRUCTURE_TYPE_SUBMIT_INFO};
        submit.commandBufferCount = 1;
        submit.pCommandBuffers = &cmd;
        CHECK(vkQueueSubmit(queue, 1, &submit, fence));
        CHECK(vkWaitForFences(device, 1, &fence, VK_TRUE, 3000000000ULL));
        CHECK(vkInvalidateMappedMemoryRanges(device, 1, &range));
        std::puts("vkQueueSubmit=0 vkWaitForFences=0 invalidate=0");

        uint32_t checksum = 0;
        for (uint32_t i = 0; i < pixels; ++i) {
            uint32_t value = data[pixels + i];
            if (value != pattern(i)) {
                std::fprintf(stderr, "FAIL pixel=%u expected=%08x actual=%08x\n", i, pattern(i), value);
                return 13;
            }
            checksum = checksum * 31u + value;
        }
        std::printf("PASS buffer -> image -> buffer: %u pixels, seed=%08x checksum=%08x\n",
                    pixels, seed, checksum);
        return 0;
    };

    int status = run();
    if (device) {
        VkResult idle = vkDeviceWaitIdle(device);
        if (idle != VK_SUCCESS) {
            std::fprintf(stderr, "vkDeviceWaitIdle=%d\n", int(idle));
            if (!status) status = int(idle);
        }
        if (mapped) vkUnmapMemory(device, hostMemory);
        vkDestroyFence(device, fence, nullptr);
        vkDestroyCommandPool(device, pool, nullptr);
        vkDestroyImage(device, image, nullptr);
        vkDestroyBuffer(device, buffer, nullptr);
        vkFreeMemory(device, imageMemory, nullptr);
        vkFreeMemory(device, hostMemory, nullptr);
        vkDestroyDevice(device, nullptr);
    }
    if (instance) vkDestroyInstance(instance, nullptr);
    return status;
}
