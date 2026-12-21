// Read-only probe on a background thread. No surface or logical device is needed.
#include <jni.h>
#include <dlfcn.h>
#define XR_USE_PLATFORM_ANDROID
#include <openxr/openxr.h>
#include <openxr/openxr_platform.h>
#include <sys/prctl.h>
#include <vulkan/vulkan.h>

#include <algorithm>
#include <cstring>
#include <initializer_list>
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

const char* support(bool flag) { return flag ? "支持" : "不支持"; }

string hexId(uint32_t value) {
    std::ostringstream out;
    out << "0x" << std::hex << value;
    return out.str();
}

string quote(const string& text) {
    string data = "\"";
    for (unsigned char c : text) {
        if (c == '\n') data += "\\n";
        else if (c < 32) data += ' ';
        else {
            if (c == '"' || c == '\\') data += '\\';
            data += static_cast<char>(c);
        }
    }
    return data + "\"";
}

// Keep cell boundaries independent of driver names, whitespace and translated labels.
// Both the on-screen tables and the plain text copy are built from these rows.
class Report {
    string data = "{\"ok\":true,\"sections\":[";
    bool started = false;
    bool hasRows = false;

    void cells(std::initializer_list<string> values) {
        data += '[';
        for (auto it = values.begin(); it != values.end(); ++it) {
            if (it != values.begin()) data += ',';
            data += quote(*it);
        }
        data += ']';
    }
public:
    void section(const string& title, const string& note = "", std::initializer_list<string> columns = {}) {
        if (started) data += "]},";
        started = true;
        hasRows = false;
        data += "{\"title\":" + quote(title) + ",\"note\":" + quote(note) + ",\"columns\":";
        cells(columns);
        data += ",\"rows\":[";
    }
    void row(std::initializer_list<string> values) {
        if (hasRows) data += ',';
        cells(values);
        hasRows = true;
    }
    string finish() const { return data + "]}]}"; }
};

void describeInstance(Report& out, uint32_t loader, uint32_t api) {
    out.section("Vulkan 实例", "仅查询驱动报告的能力，不创建窗口。");
    out.row({"加载器版本", version(loader)});
    out.row({"探测 API", version(api)});
    auto layers = enumerate<VkLayerProperties>("枚举实例层", vkEnumerateInstanceLayerProperties);
    bool validation = false;
    out.row({"可见实例层", to_string(layers.size()) + " 个"});
    for (const auto& layer : layers) {
        out.row({"实例层", layer.layerName});
        if (std::strcmp(layer.layerName, "VK_LAYER_KHRONOS_validation") == 0) validation = true;
    }
    out.row({"验证层\nVK_LAYER_KHRONOS_validation", validation ? "可见" : "不可见"});
    auto ext = enumerate<VkExtensionProperties>("枚举实例扩展", [](auto n, auto list) {
        return vkEnumerateInstanceExtensionProperties(nullptr, n, list);
    });
    out.section("常用实例扩展", "全局共 " + to_string(ext.size()) + " 个实例扩展。");
    for (auto name : {VK_KHR_SURFACE_EXTENSION_NAME, "VK_KHR_android_surface",
                      VK_EXT_DEBUG_UTILS_EXTENSION_NAME, VK_EXT_DEBUG_REPORT_EXTENSION_NAME})
        out.row({name, support(has(ext, name))});
}

void describeTools(Report& out, VkInstance instance, VkPhysicalDevice device,
                   uint32_t api, const Extensions& ext) {
    if (api < VK_API_VERSION_1_3 && !has(ext, VK_EXT_TOOLING_INFO_EXTENSION_NAME)) {
        out.row({"设备工具", "无查询接口"});
        return;
    }
    // Do not hard-link 1.3 entry points on a 1.1 loader.
    const char* name = api >= VK_API_VERSION_1_3 ? "vkGetPhysicalDeviceToolProperties"
                                               : "vkGetPhysicalDeviceToolPropertiesEXT";
    auto query = reinterpret_cast<PFN_vkGetPhysicalDeviceToolProperties>(
        vkGetInstanceProcAddr(instance, name));
    if (!query) {
        out.row({"设备工具", string("无法取得 ") + name});
        return;
    }
    VkPhysicalDeviceToolProperties initial{};
    initial.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_TOOL_PROPERTIES;
    try {
        auto tools = enumerate<VkPhysicalDeviceToolProperties>("枚举设备工具", [&](auto n, auto list) {
            return query(device, n, list);
        }, initial);
        out.row({"设备工具", to_string(tools.size()) + " 个"});
        for (const auto& tool : tools) out.row({tool.name, tool.version});
    } catch (const std::runtime_error& error) {
        out.row({"设备工具", error.what()});
    }
}

void describeQueues(Report& out, VkPhysicalDevice device) {
    uint32_t n = 0;
    vkGetPhysicalDeviceQueueFamilyProperties(device, &n, nullptr);
    vector<VkQueueFamilyProperties> queues(n);
    if (n) vkGetPhysicalDeviceQueueFamilyProperties(device, &n, queues.data());
    out.section("队列族 · " + to_string(n), "未创建窗口，未测试呈现支持。", {"编号", "数量", "能力", "标志"});
    for (uint32_t i = 0; i < n; ++i) {
        auto flags = queues[i].queueFlags;
        string kinds;
        auto add = [&](VkQueueFlags bits, const char* label) {
            if (!(flags & bits)) return;
            if (!kinds.empty()) kinds += " · ";
            kinds += label;
        };
        add(VK_QUEUE_GRAPHICS_BIT, "图形");
        add(VK_QUEUE_COMPUTE_BIT, "计算");
        add(VK_QUEUE_TRANSFER_BIT | VK_QUEUE_GRAPHICS_BIT | VK_QUEUE_COMPUTE_BIT, "传输");
        add(VK_QUEUE_SPARSE_BINDING_BIT, "稀疏绑定");
        add(VK_QUEUE_PROTECTED_BIT, "受保护");
        out.row({"#" + to_string(i), to_string(queues[i].queueCount), kinds.empty() ? "—" : kinds, hexId(flags)});
    }
}

void describeFeatures(Report& out, VkPhysicalDevice device, uint32_t api,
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
    out.section("功能支持", api >= VK_API_VERSION_1_1 ? "按版本、扩展和特性位查询。" : "设备低于 Vulkan 1.1，仅查基础特性。");
    if (api >= VK_API_VERSION_1_1) {
        auto renderingPath = add(dynamic, VK_API_VERSION_1_3, VK_KHR_DYNAMIC_RENDERING_EXTENSION_NAME);
        auto timelinePath = add(timeline, VK_API_VERSION_1_2, VK_KHR_TIMELINE_SEMAPHORE_EXTENSION_NAME);
        auto syncPath = add(sync, VK_API_VERSION_1_3, VK_KHR_SYNCHRONIZATION_2_EXTENSION_NAME);
        vkGetPhysicalDeviceFeatures2(device, &features);
        auto line = [&](string name, const char* path, VkBool32 flag) {
            if (path) name += "\n" + string(path) + " · 特性位 " + to_string(flag);
            else name += "\n无对应核心版本或扩展";
            out.row({name, support(path && flag)});
        };
        line("动态渲染\ndynamicRendering", renderingPath, dynamic.dynamicRendering);
        line("时间线信号量\ntimelineSemaphore", timelinePath, timeline.timelineSemaphore);
        line("同步 2\nsynchronization2", syncPath, sync.synchronization2);
    } else {
        vkGetPhysicalDeviceFeatures(device, &features.features);
    }
    const auto& f = features.features;
    out.row({"各向异性过滤", support(f.samplerAnisotropy)});
    out.row({"逐样本着色", support(f.sampleRateShading)});
    out.row({"几何着色器", support(f.geometryShader)});
    out.row({"曲面细分", support(f.tessellationShader)});
    out.row({"纹理压缩 · ETC2", support(f.textureCompressionETC2)});
    out.row({"纹理压缩 · ASTC LDR", support(f.textureCompressionASTC_LDR)});
    out.row({"纹理压缩 · BC", support(f.textureCompressionBC)});
    out.row({"着色器 · Int64", support(f.shaderInt64)});
    out.row({"着色器 · Float64", support(f.shaderFloat64)});
}

uint32_t maxSamples(VkSampleCountFlags flags) {
    for (uint32_t samples = 64; samples; samples >>= 1)
        if (flags & samples) return samples;
    return 0;
}

void describeLimits(Report& out, VkPhysicalDevice device, const VkPhysicalDeviceLimits& l) {
    out.section("主要上限", "实际采样数还受图像格式与用途限制。");
    out.row({"2D 图像边长", to_string(l.maxImageDimension2D) + " px"});
    out.row({"颜色附件", to_string(l.maxColorAttachments)});
    out.row({"推送常量", to_string(l.maxPushConstantsSize) + " B"});
    out.row({"UBO 范围", to_string(l.maxUniformBufferRange) + " B"});
    out.row({"SSBO 范围", to_string(l.maxStorageBufferRange) + " B"});
    out.row({"计算工作组总调用数", to_string(l.maxComputeWorkGroupInvocations)});
    out.row({"MSAA · 颜色", to_string(maxSamples(l.framebufferColorSampleCounts)) + "×"});
    out.row({"MSAA · 颜色与深度共有",
             to_string(maxSamples(l.framebufferColorSampleCounts & l.framebufferDepthSampleCounts)) + "×"});
    VkPhysicalDeviceMemoryProperties memory{};
    vkGetPhysicalDeviceMemoryProperties(device, &memory);
    out.section("内存堆 · " + to_string(memory.memoryHeapCount),
                "容量为总量。可见类型为主机可见类型数 / 总类型数。", {"编号", "容量", "位置", "可见类型"});
    for (uint32_t i = 0; i < memory.memoryHeapCount; ++i) {
        auto& heap = memory.memoryHeaps[i];
        uint32_t types = 0, visible = 0;
        for (uint32_t j = 0; j < memory.memoryTypeCount; ++j) {
            const auto& type = memory.memoryTypes[j];
            if (type.heapIndex != i) continue;
            ++types;
            if (type.propertyFlags & VK_MEMORY_PROPERTY_HOST_VISIBLE_BIT) ++visible;
        }
        out.row({"#" + to_string(i), to_string(heap.size / (1024 * 1024)) + " MiB",
                 heap.flags & VK_MEMORY_HEAP_DEVICE_LOCAL_BIT ? "设备本地" : "非本地",
                 to_string(visible) + "/" + to_string(types)});
    }
}

void describeDevice(Report& out, VkInstance instance, VkPhysicalDevice device, uint32_t appApi) {
    VkPhysicalDeviceProperties p{};
    vkGetPhysicalDeviceProperties(device, &p);
    const uint32_t api = std::min(p.apiVersion, appApi);
    auto ext = enumerate<VkExtensionProperties>("枚举设备扩展", [&](auto n, auto list) {
        return vkEnumerateDeviceExtensionProperties(device, nullptr, n, list);
    });
    out.row({"设备名称", p.deviceName});
    out.row({"设备 API", version(p.apiVersion)});
    out.row({"设备类型", deviceType(p.deviceType)});
    out.row({"厂商", string(vendor(p.vendorID)) + " · " + hexId(p.vendorID)});
    out.row({"设备 ID", hexId(p.deviceID)});
    out.row({"驱动版本原值", hexId(p.driverVersion)});
    if (api >= VK_API_VERSION_1_2 || (api >= VK_API_VERSION_1_1 && has(ext, VK_KHR_DRIVER_PROPERTIES_EXTENSION_NAME))) {
        VkPhysicalDeviceDriverProperties driver{};
        driver.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_DRIVER_PROPERTIES;
        VkPhysicalDeviceProperties2 props{};
        props.sType = VK_STRUCTURE_TYPE_PHYSICAL_DEVICE_PROPERTIES_2;
        props.pNext = &driver;
        vkGetPhysicalDeviceProperties2(device, &props);
        out.row({"驱动", driver.driverName});
        if (driver.driverInfo[0]) out.row({"驱动信息", driver.driverInfo});
    }
    out.row({"设备扩展", to_string(ext.size()) + " 个"});
    out.row({"VK_KHR_swapchain", support(has(ext, VK_KHR_SWAPCHAIN_EXTENSION_NAME))});
    describeTools(out, instance, device, api, ext);
    describeFeatures(out, device, api, ext);
    describeQueues(out, device);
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

    Report out;
    auto devices = enumerate<VkPhysicalDevice>("枚举物理设备", [&](auto n, auto list) {
        return vkEnumeratePhysicalDevices(instance, n, list);
    });
    if (devices.empty()) throw std::runtime_error("未发现 Vulkan 物理设备");
    for (size_t i = 0; i < devices.size(); ++i) {
        out.section("物理设备 · " + to_string(i + 1) + "/" + to_string(devices.size()));
        describeDevice(out, instance, devices[i], app.apiVersion);
    }
    describeInstance(out, loader, app.apiVersion);
    return out.finish();
}

// The editor queries its own instance. It never creates a session or shares the
// running project's instance, which belongs to the graphics process.
string xrVersion(XrVersion v) {
    return to_string(XR_VERSION_MAJOR(v)) + "." + to_string(XR_VERSION_MINOR(v)) +
           "." + to_string(XR_VERSION_PATCH(v));
}

struct NoXrRuntime {};
void xrCheck(XrResult result, const char* step) {
    if (XR_FAILED(result)) {
        if (result == XR_ERROR_RUNTIME_UNAVAILABLE) throw NoXrRuntime{};
        throw std::runtime_error(string(step) + " 返回 XrResult " + to_string(result));
    }
}

template<class T> T xrSymbol(void* library, const char* name) {
    auto fn = reinterpret_cast<T>(dlsym(library, name));
    if (!fn) throw std::runtime_error(string("加载器缺少接口 ") + name);
    return fn;
}

template<class T, class Query>
vector<T> xrList(const char* name, T initial, Query query) {
    for (int i=0; i<3; ++i) {
        uint32_t count=0;
        xrCheck(query(0, &count, nullptr), name);
        if (!count) return {};
        vector<T> values(count, initial);
        auto result=query(count, &count, values.data());
        if (result==XR_ERROR_SIZE_INSUFFICIENT) continue;
        xrCheck(result, name);
        if (count>values.size()) continue;
        values.resize(count);
        return values;
    }
    throw std::runtime_error(string(name) + " 列表持续变化，请重试");
}

struct XrProbe {
    // The loader retains the application context. Never store the Activity here.
    void* library=dlopen("libopenxr_loader.so", RTLD_NOW | RTLD_LOCAL);
    bool initialized=false;
    void init(JavaVM* vm, jobject context) {
        if (initialized) return;
        auto get=xrSymbol<PFN_xrGetInstanceProcAddr>(library,"xrGetInstanceProcAddr");
        PFN_xrVoidFunction fn=nullptr;
        xrCheck(get(XR_NULL_HANDLE,"xrInitializeLoaderKHR",&fn),"xrGetInstanceProcAddr");
        if (!fn) throw std::runtime_error("缺少 xrInitializeLoaderKHR");
        XrLoaderInitInfoAndroidKHR loader{XR_TYPE_LOADER_INIT_INFO_ANDROID_KHR};
        loader.applicationVM=vm;
        loader.applicationContext=context;
        xrCheck(reinterpret_cast<PFN_xrInitializeLoaderKHR>(fn)(
                reinterpret_cast<const XrLoaderInitInfoBaseHeaderKHR*>(&loader)), "xrInitializeLoaderKHR");
        initialized=true;
    }

    void device(Report& out, JavaVM* vm, jobject activity, bool hand) {
        const char* enabled[]={XR_KHR_ANDROID_CREATE_INSTANCE_EXTENSION_NAME, XR_EXT_HAND_TRACKING_EXTENSION_NAME};
        XrInstanceCreateInfoAndroidKHR android{XR_TYPE_INSTANCE_CREATE_INFO_ANDROID_KHR};
        android.applicationVM=vm;
        android.applicationActivity=activity;
        XrInstanceCreateInfo info{XR_TYPE_INSTANCE_CREATE_INFO};
        info.next=&android;
        strcpy(info.applicationInfo.applicationName, "Vulkan Studio");
        info.applicationInfo.apiVersion=XR_API_VERSION_1_0;
        info.enabledExtensionCount=hand?2:1;
        info.enabledExtensionNames=enabled;
        auto create=xrSymbol<PFN_xrCreateInstance>(library,"xrCreateInstance");
        struct Instance {
            PFN_xrDestroyInstance destroy;
            XrInstance value=XR_NULL_HANDLE;
            ~Instance(){ if(value) destroy(value); }
        } instance{xrSymbol<PFN_xrDestroyInstance>(library,"xrDestroyInstance")};
        auto result=create(&info,&instance.value);
        if (XR_FAILED(result)&&hand) {
            info.enabledExtensionCount=1;
            result=create(&info,&instance.value);
        }
        xrCheck(result,"xrCreateInstance");
        auto xr=instance.value;
        XrInstanceProperties runtime{XR_TYPE_INSTANCE_PROPERTIES};
        xrCheck(xrSymbol<PFN_xrGetInstanceProperties>(library,"xrGetInstanceProperties")(xr,&runtime),"xrGetInstanceProperties");
        out.section("运行时");
        out.row({"名称",runtime.runtimeName});
        out.row({"版本",xrVersion(runtime.runtimeVersion)});
        XrSystemGetInfo get{XR_TYPE_SYSTEM_GET_INFO};
        get.formFactor=XR_FORM_FACTOR_HEAD_MOUNTED_DISPLAY;
        XrSystemId system=XR_NULL_SYSTEM_ID;
        xrCheck(xrSymbol<PFN_xrGetSystem>(library,"xrGetSystem")(xr,&get,&system),"xrGetSystem");
        XrSystemHandTrackingPropertiesEXT hands{XR_TYPE_SYSTEM_HAND_TRACKING_PROPERTIES_EXT};
        XrSystemProperties p{XR_TYPE_SYSTEM_PROPERTIES};
        if (info.enabledExtensionCount==2) p.next=&hands;
        xrCheck(xrSymbol<PFN_xrGetSystemProperties>(library,"xrGetSystemProperties")(xr,system,&p),"xrGetSystemProperties");
        out.section("头显与追踪","系统能力不代表当前追踪有效。此检查不启动 VR 会话，也不申请权限。");
        out.row({"设备名称",p.systemName});
        out.row({"方向追踪",support(p.trackingProperties.orientationTracking)});
        out.row({"位置追踪",support(p.trackingProperties.positionTracking)});
        out.row({"手部追踪",p.next?support(hands.supportsHandTracking):hand?"未检测":"无标准扩展"});
        out.row({"最大合成层数",to_string(p.graphicsProperties.maxLayerCount)});
        out.row({"最大交换链图像",to_string(p.graphicsProperties.maxSwapchainImageWidth)+" × "+
                                      to_string(p.graphicsProperties.maxSwapchainImageHeight)});
        auto configs=xrSymbol<PFN_xrEnumerateViewConfigurations>(library,"xrEnumerateViewConfigurations");
        auto types=xrList("xrEnumerateViewConfigurations", XrViewConfigurationType{}, [&](auto n,auto count,auto data){
            return configs(xr,system,n,count,data);
        });
        bool stereo=std::find(types.begin(),types.end(),XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO)!=types.end();
        out.row({"双目视图",support(stereo)});
        if (!stereo) return;
        auto list=xrSymbol<PFN_xrEnumerateViewConfigurationViews>(library,"xrEnumerateViewConfigurationViews");
        auto views=xrList("xrEnumerateViewConfigurationViews",XrViewConfigurationView{XR_TYPE_VIEW_CONFIGURATION_VIEW},
            [&](auto n,auto count,auto data){return list(xr,system,XR_VIEW_CONFIGURATION_TYPE_PRIMARY_STEREO,n,count,data);});
        for (size_t i=0;i<views.size();++i)
            out.row({"视图 "+to_string(i+1)+" 推荐分辨率",to_string(views[i].recommendedImageRectWidth)+" × "+
                       to_string(views[i].recommendedImageRectHeight)});
    }

    string run(JavaVM* vm, jobject context, jobject activity) {
        Report out;
        out.section("本机开发环境");
        out.row({"OpenXR 头文件",xrVersion(XR_CURRENT_API_VERSION)});
        out.row({"Android 加载器",library?"已加载":"加载失败"});
        vector<XrExtensionProperties> props;
        try {
            if (!library) throw std::runtime_error("无法加载 libopenxr_loader.so");
            init(vm,context);
            auto list=xrSymbol<PFN_xrEnumerateInstanceExtensionProperties>(library,"xrEnumerateInstanceExtensionProperties");
            props=xrList("xrEnumerateInstanceExtensionProperties",XrExtensionProperties{XR_TYPE_EXTENSION_PROPERTIES},
                [&](auto n,auto count,auto data){return list(nullptr,n,count,data);});
            auto hasExt=[&](const char* name){
                return std::any_of(props.begin(),props.end(),[&](auto& p){return !strcmp(p.extensionName,name);});
            };
            out.section("常用扩展","扩展由运行时公布。设备功能和权限需要分别确认。");
            for (auto name:{"XR_KHR_android_create_instance","XR_KHR_vulkan_enable2","XR_KHR_vulkan_enable",
                           "XR_EXT_hand_tracking","XR_EXT_eye_gaze_interaction","XR_EXT_local_floor"})
                out.row({name,support(hasExt(name))});
            device(out,vm,activity,hasExt(XR_EXT_HAND_TRACKING_EXTENSION_NAME));
        } catch (const NoXrRuntime&) {
            out.section("头显能力","连接支持 OpenXR 的头显后，在头显上重新打开此页进行检测。");
            out.row({"OpenXR 运行时","未检测到"});
            out.row({"双目视图","未检测"});
            out.row({"方向与位置追踪","未检测"});
            out.row({"手部追踪","未检测"});
        } catch (const std::runtime_error& e) {
            out.section("检测结果",e.what());
            out.row({"头显能力","未能完整查询"});
        }
        if (!props.empty()) {
            out.section("全部扩展 · "+to_string(props.size()));
            std::sort(props.begin(),props.end(),[](auto& l,auto& r){return strcmp(l.extensionName,r.extensionName)<0;});
            for (auto& p:props) out.row({p.extensionName,"v"+to_string(p.extensionVersion)});
        }
        return out.finish();
    }
};

// Driver strings use standard UTF-8. NewStringUTF takes modified UTF-8 instead.
jstring json(JNIEnv* env, const string& data) {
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
        return json(env, report());
    } catch (const std::runtime_error& e) {
        return json(env, "{\"error\":" + quote(e.what()) + "}");
    } catch (...) {
        return env->NewStringUTF("{\"error\":\"Vulkan 能力查询失败\"}");
    }
}

// Java serializes probes so that only one temporary XrInstance exists at a time.
extern "C" JNIEXPORT jstring JNICALL
Java_dev_vklab_lab_OpenXrCapabilities_probe(JNIEnv* env, jclass, jobject context, jobject activity) {
    try {
        JavaVM* vm=nullptr;
        if (env->GetJavaVM(&vm)!=JNI_OK) throw std::runtime_error("VM unavailable");
        static XrProbe probe;
        // The loader can retain application context for the life of the process.
        // Give runtime worker threads a reference valid until xrDestroyInstance.
        static jobject app=env->NewGlobalRef(context);
        if (!app) return nullptr;
        struct ActiveWindow {
            JNIEnv* env;
            jobject value;
            ~ActiveWindow(){ if(value) env->DeleteGlobalRef(value); }
        } window{env,env->NewGlobalRef(activity)};
        if (!window.value) return nullptr;
        return json(env,probe.run(vm,app,window.value));
    } catch (...) {
        return json(env,"{\"error\":\"OpenXR 能力查询失败\"}");
    }
}
