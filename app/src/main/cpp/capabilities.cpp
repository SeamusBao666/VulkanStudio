// Called synchronously on Renderer.gpu. No surface, logical device or preview state is needed.
#include <jni.h>
#include <sys/prctl.h>
#include <vulkan/vulkan.h>

#include <algorithm>
#include <cstring>
#include <sstream>
#include <stdexcept>
#include <string>
#include <vector>

// Additional barrier against peer-process inspection, not a sandbox for same-UID code.
extern "C" JNIEXPORT jboolean JNICALL
Java_dev_vklab_lab_ChatGptAuth_limitInspection(JNIEnv*, jclass) {
    return prctl(PR_SET_DUMPABLE, 0, 0, 0, 0) == 0 &&
           prctl(PR_GET_DUMPABLE, 0, 0, 0, 0) == 0;
}

namespace {
using std::string;
using std::to_string;
using std::vector;

string version(uint32_t v) {
    return to_string(VK_API_VERSION_MAJOR(v)) + "." + to_string(VK_API_VERSION_MINOR(v)) +
           "." + to_string(VK_API_VERSION_PATCH(v));
}

void check(VkResult result, const char* action) {
    if (result != VK_SUCCESS)
        throw std::runtime_error(string(action) + "失败，VkResult = " + to_string(result));
}

// Layer and tool lists can change between the two calls. Never consume a partial list.
template<class T, class Query>
vector<T> enumerate(const char* action, Query query, T initial = {}) {
    for (int attempt = 0; attempt < 3; ++attempt) {
        uint32_t n = 0;
        check(query(&n, nullptr), action);
        if (!n) return {};
        vector<T> items(n, initial);
        VkResult result = query(&n, items.data());
        if (result == VK_INCOMPLETE) continue;
        check(result, action);
        items.resize(n);
        return items;
    }
    throw std::runtime_error(string(action) + "时列表持续变化，请重试");
}

using Extensions = vector<VkExtensionProperties>;
bool has(const Extensions& extensions, const char* name) {
    return std::any_of(extensions.begin(), extensions.end(), [name](const auto& e) {
        return std::strcmp(e.extensionName, name) == 0;
    });
}

const char* vendor(uint32_t id) {
    switch (id) {
        case 0x5143: return "Qualcomm";
        case 0x13b5: return "Arm";
        case 0x1010: return "Imagination";
        case 0x144d: return "Samsung";
        case 0x1ae0: return "Google";
        case 0x1002: return "AMD";
        case 0x10de: return "NVIDIA";
        case 0x8086: return "Intel";
        case VK_VENDOR_ID_MESA: return "Mesa";
        default: return "其他";
    }
}

const char* deviceType(VkPhysicalDeviceType t) {
    switch (t) {
        case VK_PHYSICAL_DEVICE_TYPE_DISCRETE_GPU: return "独立 GPU";
        case VK_PHYSICAL_DEVICE_TYPE_INTEGRATED_GPU: return "集成 GPU";
        case VK_PHYSICAL_DEVICE_TYPE_VIRTUAL_GPU: return "虚拟 GPU";
        case VK_PHYSICAL_DEVICE_TYPE_CPU: return "CPU";
        default: return "其他类型";
    }
}

const char* yes(bool flag) { return flag ? "是" : "否"; }

void describeInstance(std::ostream& out) {
    auto layers = enumerate<VkLayerProperties>("枚举实例层", vkEnumerateInstanceLayerProperties);
    bool validation = false;
    out << "\n可见实例层 " << layers.size() << " 个";
    for (const auto& layer : layers) {
        out << "\n  " << layer.layerName;
        if (std::strcmp(layer.layerName, "VK_LAYER_KHRONOS_validation") == 0) validation = true;
    }
    out << "\n验证层 VK_LAYER_KHRONOS_validation " << (validation ? "可见" : "不可见");
    auto ext = enumerate<VkExtensionProperties>("枚举实例扩展", [](auto n, auto list) {
        return vkEnumerateInstanceExtensionProperties(nullptr, n, list);
    });
    out << "\n全局实例扩展 " << ext.size() << " 个，常用项如下";
    for (auto name : {VK_KHR_SURFACE_EXTENSION_NAME, "VK_KHR_android_surface",
                      VK_EXT_DEBUG_UTILS_EXTENSION_NAME, VK_EXT_DEBUG_REPORT_EXTENSION_NAME})
        out << "\n  " << name << "  " << yes(has(ext, name));
}

void describeTools(std::ostream& out, VkInstance instance, VkPhysicalDevice device,
                   uint32_t api, const Extensions& ext) {
    out << "\n设备工具  ";
    if (api < VK_API_VERSION_1_3 && !has(ext, VK_EXT_TOOLING_INFO_EXTENSION_NAME)) {
        out << "无工具查询接口";
        return;
    }
    // Do not hard-link 1.3 entry points on a 1.1 loader.
    const char* name = api >= VK_API_VERSION_1_3 ? "vkGetPhysicalDeviceToolProperties"
                                               : "vkGetPhysicalDeviceToolPropertiesEXT";
    auto query = reinterpret_cast<PFN_vkGetPhysicalDeviceToolProperties>(
        vkGetInstanceProcAddr(instance, name));
    if (!query) {
        out << "无法取得 " << name;
        return;
    }
    VkPhysicalDeviceToolProperties initial{};
    initial.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_TOOL_PROPERTIES;
    try {
        auto tools = enumerate<VkPhysicalDeviceToolProperties>("枚举设备工具", [&](auto n, auto list) {
            return query(device, n, list);
        }, initial);
        out << tools.size() << " 个";
        for (const auto& tool : tools) out << "\n  " << tool.name << "  " << tool.version;
    } catch (const std::runtime_error& error) {
        out << error.what();
    }
}

void describeQueues(std::ostream& out, VkPhysicalDevice device) {
    uint32_t n = 0;
    vkGetPhysicalDeviceQueueFamilyProperties(device, &n, nullptr);
    vector<VkQueueFamilyProperties> queues(n);
    if (n) vkGetPhysicalDeviceQueueFamilyProperties(device, &n, queues.data());
    out << "\n\n队列族 " << n << " 个（未创建窗口，未测呈现）";
    for (uint32_t i = 0; i < n; ++i) {
        auto flags = queues[i].queueFlags;
        out << "\n  #" << i << " × " << queues[i].queueCount;
        if (flags & VK_QUEUE_GRAPHICS_BIT) out << "  图形";
        if (flags & VK_QUEUE_COMPUTE_BIT) out << "  计算";
        if (flags & (VK_QUEUE_TRANSFER_BIT | VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT))
            out << "  传输";
        if (flags & VK_QUEUE_SPARSE_BINDING_BIT) out << "  稀疏绑定";
        if (flags & VK_QUEUE_PROTECTED_BIT) out << "  受保护";
        out << "  [0x" << std::hex << flags << std::dec << "]";
    }
}

void describeFeatures(std::ostream& out, VkPhysicalDevice device, uint32_t api,
                      const Extensions& ext) {
    VkPhysicalDeviceFeatures2 features{};
    features.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_FEATURES_2;
    VkPhysicalDeviceDynamicRenderingFeatures dynamic{};
    dynamic.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DYNAMIC_RENDERING_FEATURES;
    VkPhysicalDeviceTimelineSemaphoreFeatures timeline{};
    timeline.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_TIMELINE_SEMAPHORE_FEATURES;
    VkPhysicalDeviceSynchronization2Features sync{};
    sync.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_SYNCHRONIZATION_2_FEATURES;
    // Use each promoted feature's individual structure, valid for both KHR and core paths.
    auto add = [&](auto& item, uint32_t core, const char* extension) -> const char* {
        if (api < core && !has(ext, extension)) return nullptr;
        item.pNext = features.pNext;
        features.pNext = &item;
        return api >= core ? "核心" : extension;
    };
    out << "\n\n功能支持（按版本、扩展和特性位查询）";
    if (api >= VK_API_VERSION_1_1) {
        auto renderingPath = add(dynamic, VK_API_VERSION_1_3, VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);
        auto timelinePath = add(timeline, VK_API_VERSION_1_2, VK_KHR_TIMELINE_SEMAPHORE_EXTENSION_NAME);
        auto syncPath = add(sync, VK_API_VERSION_1_3, VK_KHR_SYNCHRONIZATION_2_EXTENSION_NAME);
        vkGetPhysicalDeviceFeatures2(device, &features);
        auto line = [&](const char* name, const char* path, VkBool32 flag) {
            out << "\n" << name << "  ";
            if (path) out << yes(flag) << "（" << path << "，特性位 " << flag << "）";
            else out << "无对应核心版本或扩展";
        };
        line("动态渲染 dynamicRendering", renderingPath, dynamic.dynamicRendering);
        line("时间线 timelineSemaphore", timelinePath, timeline.timelineSemaphore);
        line("同步 synchronization2", syncPath, sync.synchronization2);
    } else {
        vkGetPhysicalDeviceFeatures(device, &features.features);
        out << "\n设备低于 1.1，仅查基础特性";
    }
    const auto& f = features.features;
    out << "\n各向异性过滤 " << yes(f.samplerAnisotropy) << "  逐样本着色 " << yes(f.sampleRateShading)
        << "\n几何着色器 " << yes(f.geometryShader) << "  曲面细分 " << yes(f.tessellationShader)
        << "\n纹理压缩  ETC2 " << yes(f.textureCompressionETC2) << "  ASTC LDR "
        << yes(f.textureCompressionASTC_LDR) << "  BC " << yes(f.textureCompressionBC)
        << "\n着色器  Int64 " << yes(f.shaderInt64) << "  Float64 " << yes(f.shaderFloat64);
}

uint32_t maxSamples(VkSampleCountFlags flags) {
    for (uint32_t samples = 64; samples; samples >>= 1)
        if (flags & samples) return samples;
    return 0;
}

void describeLimits(std::ostream& out, VkPhysicalDevice device, const VkPhysicalDeviceLimits& l) {
    out << "\n\n主要上限"
        << "\n2D 图像边长 " << l.maxImageDimension2D << "  颜色附件 " << l.maxColorAttachments
        << "\n推送常量 " << l.maxPushConstantsSize << " B  UBO 范围 " << l.maxUniformBufferRange << " B"
        << "\nSSBO 范围 " << l.maxStorageBufferRange << " B"
        << "\n计算工作组总调用数 " << l.maxComputeWorkGroupInvocations
        << "\n帧缓冲 MSAA  颜色 " << maxSamples(l.framebufferColorSampleCounts)
        << "×  颜色与深度共有 "
        << maxSamples(l.framebufferColorSampleCounts & l.framebufferDepthSampleCounts)
        << "×\n实际采样数还受图像格式与用途限制。";
    VkPhysicalDeviceMemoryProperties memory{};
    vkGetPhysicalDeviceMemoryProperties(device, &memory);
    out << "\n\n内存堆 " << memory.memoryHeapCount << " 个（容量，非空闲量）";
    for (uint32_t i = 0; i < memory.memoryHeapCount; ++i) {
        auto& heap = memory.memoryHeaps[i];
        uint32_t types = 0, visible = 0;
        for (uint32_t j = 0; j < memory.memoryTypeCount; ++j) {
            const auto& type = memory.memoryTypes[j];
            if (type.heapIndex != i) continue;
            ++types;
            if (type.propertyFlags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) ++visible;
        }
        out << "\n  #" << i << "  " << heap.size / (1024 * 1024) << " MiB  "
            << (heap.flags & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT ? "设备本地" : "非本地")
            << "  主机可见类型 " << visible << "/" << types;
    }
}

void describeDevice(std::ostream& out, VkInstance instance, VkPhysicalDevice device, uint32_t appApi) {
    VkPhysicalDeviceProperties p{};
    vkGetPhysicalDeviceProperties(device, &p);
    const uint32_t api = std::min(p.apiVersion, appApi);
    auto ext = enumerate<VkExtensionProperties>("枚举设备扩展", [&](auto n, auto list) {
        return vkEnumerateDeviceExtensionProperties(device, nullptr, n, list);
    });
    out << p.deviceName << "（" << deviceType(p.deviceType) << "）"
        << "\n设备 API " << version(p.apiVersion)
        << "\n厂商 " << vendor(p.vendorID) << "  0x" << std::hex << p.vendorID
        << "  设备 ID 0x" << p.deviceID
        << "\n驱动版本原值 0x" << p.driverVersion << std::dec;
    if (api >= VK_API_VERSION_1_2 || (api >= VK_API_VERSION_1_1 && has(ext, VK_KHR_DRIVER_PROPERTIES_EXTENSION_NAME))) {
        VkPhysicalDeviceDriverProperties driver{};
        driver.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES;
        VkPhysicalDeviceProperties2 props{};
        props.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        props.pNext = &driver;
        vkGetPhysicalDeviceProperties2(device, &props);
        out << "\n驱动 " << driver.driverName << "  " << driver.driverInfo;
    }
    out << "\n设备扩展 " << ext.size() << " 个  VK_KHR_swapchain " << yes(has(ext, VK_KHR_SWAPCHAIN_EXTENSION_NAME));
    describeTools(out, instance, device, api, ext);
    describeQueues(out, device);
    describeFeatures(out, device, api, ext);
    describeLimits(out, device, p.limits);
}

string report() {
    auto getVersion = reinterpret_cast<PFN_vkEnumerateInstanceVersion>(
        vkGetInstanceProcAddr(VK_NULL_HANDLE, "vkEnumerateInstanceVersion"));
    uint32_t loader = VK_API_VERSION_1_0;
    if (getVersion) check(getVersion(&loader), "读取加载器版本");
    if (loader < VK_API_VERSION_1_1)
        throw std::runtime_error("加载器 " + version(loader) + " 低于探测所需的 Vulkan 1.1");
    VkApplicationInfo app{};
    app.sType = VK_STRUCTURE_TYPE_APPLICATION_INFO;
    app.pApplicationName = "StudioLab";
    app.apiVersion = std::min(VK_API_VERSION_1_3, VK_MAKE_API_VERSION(
        0, VK_API_VERSION_MAJOR(loader), VK_API_VERSION_MINOR(loader), 0));
    VkInstanceCreateInfo create{};
    create.sType = VK_STRUCTURE_TYPE_INSTANCE_CREATE_INFO;
    create.pApplicationInfo = &app;
    VkInstance instance = VK_NULL_HANDLE;
    check(vkCreateInstance(&create, nullptr, &instance), "创建探测实例");
    struct Lifetime {
        VkInstance handle;
        ~Lifetime() { vkDestroyInstance(handle, nullptr); }
    } lifetime{instance};

    std::ostringstream out;
    out << "Vulkan 加载器 " << version(loader) << "  探测 API " << version(app.apiVersion)
        << "\n只读查询。功能状态表示驱动报告的支持情况。";
    describeInstance(out);
    auto devices = enumerate<VkPhysicalDevice>("枚举物理设备", [&](auto n, auto list) {
        return vkEnumeratePhysicalDevices(instance, n, list);
    });
    if (devices.empty()) throw std::runtime_error("未发现 Vulkan 物理设备");
    for (size_t i = 0; i < devices.size(); ++i) {
        out << "\n\n设备 " << i + 1 << "/" << devices.size() << "  ";
        describeDevice(out, instance, devices[i], app.apiVersion);
    }
    return out.str();
}

// Driver strings use standard UTF-8. NewStringUTF takes modified UTF-8 instead.
jstring json(JNIEnv* env, const char* prefix, const string& text) {
    string data(prefix);
    for (unsigned char c : text) {
        if (c == '\n') data += "\\n";
        else if (c < 32) data += ' ';
        else {
            if (c == '"' || c == '\\') data += '\\';
            data += static_cast<char>(c);
        }
    }
    data += "\"}";
    const auto size = static_cast<jsize>(data.size());
    jbyteArray bytes = env->NewByteArray(size);
    if (!bytes) return nullptr;
    env->SetByteArrayRegion(bytes, 0, size, reinterpret_cast<const jbyte*>(data.data()));
    if (env->ExceptionCheck()) return nullptr;
    jclass cls = env->FindClass("java/lang/String");
    if (!cls) return nullptr;
    jmethodID init = env->GetMethodID(cls, "<init>", "([BLjava/lang/String;)V");
    if (!init) return nullptr;
    jstring charset = env->NewStringUTF("UTF-8");
    if (!charset) return nullptr;
    return static_cast<jstring>(env->NewObject(cls, init, bytes, charset));
}
}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_dev_vklab_lab_StudioActivity_capabilitiesJson(JNIEnv* env, jclass) {
    try {
        return json(env, "{\"ok\":true,\"report\":\"", report());
    } catch (const std::runtime_error& e) {
        return json(env, "{\"error\":\"", e.what());
    } catch (...) {
        return env->NewStringUTF("{\"error\":\"Vulkan 能力查询失败\"}");
    }
}
