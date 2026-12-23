#pragma once
// Shared editable project source. All SDK calls run on the owning scene thread.
#include <studio_spatial.hpp>
#include <SpatialPackLoader.h>
#include "studio_assets.hpp"
#include <chrono>
#include <cmath>
#include <cstdio>
#include <mutex>
#include <functional>
#include <type_traits>
#include <unordered_map>
#include <vector>

namespace gallery {
using namespace spatialpack;
using Clock = std::chrono::steady_clock;

struct Model {
    const char* name;
    const unsigned char* glb;
    size_t bytes;
    float scale, tilt;
};
// Android notifications and SDK callbacks can arrive in either order.
// Only the entry thread calls the scene API, including during teardown.
enum class Event { Foreground, Destroyed };
std::mutex eventLock;
std::vector<std::pair<AppFormId, Event>> events;
// Resize can precede tryGetId or foreground. Coalesce by ID without changing lifecycle state.
std::unordered_map<AppFormId, Int3> pendingSizes;
void resizeVolume(AppFormId id, int width, int height, int depth) {
    if (width <= 0 || height <= 0 || depth <= 0) return;
    std::lock_guard<std::mutex> lock(eventLock);
    pendingSizes[id] = {width, height, depth};
}
void notify(AppFormId id, Event e) {
    std::lock_guard<std::mutex> lock(eventLock);
    if (e == Event::Destroyed) pendingSizes.erase(id);
    events.emplace_back(id, e);
}
void clearEvents() {
    std::lock_guard<std::mutex> lock(eventLock);
    pendingSizes.clear();
    events.clear();
}

// Volume 原点在背面中心，沿局部 +Z 向用户移动实际深度的一半。Stage 使用自己的世界坐标。
inline Vector3f volumeCenter(int depth, float factor) {
    return {0, 0, .5f * depth * factor};
}

struct Placement {
    Vector3f position;
    bool volume;
    void applyResize(AppFormId id, float factor) {
        if (!volume) return;
        std::lock_guard<std::mutex> lock(eventLock);
        auto it = pendingSizes.find(id);
        if (it == pendingSizes.end()) return;
        position = volumeCenter(it->second.z, factor);
        pendingSizes.erase(it);
    }
};

struct Display {
    Model model;
    AppForm* window;
    std::function<void()> release;
    Placement placement;
    Clock::time_point created = Clock::now();
    AppFormId id{};
    bool identified = false, bound = false;
    SceneEntity root;
    Vector3f center{};
    bool measured = false;

};

// GLB 的原点不一定在模型中间。让局部包围盒中心经过缩放和旋转后仍落在目标点。
inline Vector3f centeredPosition(Vector3f target, Vector3f center, float scale, Quaternionf q) {
    auto cross = [](Vector3f a, Vector3f b) -> Vector3f {
        return {a.y*b.z - a.z*b.y, a.z*b.x - a.x*b.z, a.x*b.y - a.y*b.x};
    };
    Vector3f axis{q.x, q.y, q.z};
    auto t = cross(axis, center);
    auto u = cross(axis, t);
    return {target.x - scale * (center.x + 2*(q.w*t.x + u.x)),
            target.y - scale * (center.y + 2*(q.w*t.y + u.y)),
            target.z - scale * (center.z + 2*(q.w*t.z + u.z))};
}

using Displays = std::vector<Display>;
template<class T>
bool track(Displays& items, AppScene* scene, T* form, Model model, Vector3f position = {0,0,0}) {
    if (!form) return false;
    items.push_back({model, form, [scene, form]{ scene->destroy(form); }, {position, std::is_same_v<T, WindowContainer>}});
    return true;
}

struct Program {
    std::vector<Model> models;
    std::function<bool(AppScene*, Displays&, float)> update;
    std::function<bool()> stopped = []{ return false; };
    std::function<void()> cleanup;
    float yaw = 0, pitch = 0;
};

bool attach(AppForm* window, SceneEntity entity) {
    if (!window->containsEntity(entity) && !window->addEntity(entity)) return false;
    if (!window->containsEntity(entity)) return false;
    for (auto child = entity.getFirstChild(); child.isValid(); child = child.getNextSibling())
        if (!attach(window, child)) return false;
    return true;
}

bool show(AppScene* scene, Display& v, jobject activity) {
    auto& m = v.model;
    // GLB is self-contained. The SDK's format string for binary glTF is "gltf".
    v.root = SceneEntity::loadFromMemoryNoExternalDependencies(scene, m.glb, m.bytes, "gltf");
    if (!v.root.isValid()) {
        fprintf(stderr, "GLB load failed: %s (%zu bytes)\n", m.name, m.bytes);
        return false;
    }
    auto transform = v.root.getOrAddTransformComponent();
    transform.setPosition(v.placement.position);
    transform.setScale({m.scale, m.scale, m.scale});
    AppForm::bindEntity(activity, v.root.getEntityUUID());
    v.bound = true;
    v.root.getOrAddEnvironmentLightingSettingsComponent().setScale(2.2f);
    if (!attach(v.window, v.root)) {
        fprintf(stderr, "addEntity failed: %s\n", m.name);
        return false;
    }
    printf("Spatial bound %s id=%llu bytes=%zu\n", m.name, (unsigned long long)v.id, m.bytes);
    return true;
}

bool render(const StudioSpatialContext* host, Session* session, Program& program) {
    auto* scene = session->getAppScene();
    if (!scene) { fprintf(stderr, "getAppScene failed\n"); return false; }
    clearEvents();
    WindowContainer::setOnResizeCallback(resizeVolume);
    WindowContainer::setOnForegroundCallback([](AppFormId id){ notify(id, Event::Foreground); });
    WindowContainer::setOnDestroyCallback([](AppFormId id){ notify(id, Event::Destroyed); });
    Displays volumes;
    std::unordered_map<AppFormId, jobject> activities;
    std::unordered_map<AppFormId, Event> states;
    auto env = host->env;
    auto close = [&](Display& v) {
        if (!v.window) return;
        auto it = activities.find(v.id);
        if (v.bound && it != activities.end()) AppForm::unbindEntity(it->second);
        if (v.root.isValid()) v.root.destroyRecursively();
        v.release();
        v.window = nullptr;
        if (v.identified && it != activities.end()) {
            env->DeleteGlobalRef(it->second);
            activities.erase(it);
        }
    };
    // Request an initial size only. The system supplies the actual depth via resize.
    const float factor = MeasureUtility::getPixelToMeterFactor();
    bool ok = std::isfinite(factor) && factor > 0;
    if (!ok) fprintf(stderr, "Invalid pixel-to-meter factor\n");
    const int side = ok ? int(.52f / factor) : 0;
    Int3 size{side, side, side};
    for (auto& m : program.models) {
        if (!ok || host->stop_requested()) break;
        WindowContainerCreateArgs args;
        args.setAndroidApplicationContext(host->application)
            .setActivityClass(host->activity_class).setName(m.name)
            .setStyle(WindowContainerStyle::VOLUMETRIC)
            .setSize(size);
        auto* window = scene->create(args);
        if (!window) {
            fprintf(stderr, "AppScene::create failed: %s\n", m.name);
            ok = false;
            break;
        }
        track(volumes, scene, window, m, volumeCenter(side, factor));
        printf("Spatial requested %s (%d px)\n", m.name, side);
    }
    auto start = Clock::now();
    int presented = 0;
    while (ok && !host->stop_requested() && !program.stopped()) {
        if (session->waitFrame(false) != SpatialResult::SUCCESS ||
            session->beginFrame() != SpatialResult::SUCCESS) {
            fprintf(stderr, "Spatial frame start failed\n");
            ok = false;
            break;
        }
        std::vector<std::pair<AppFormId, Event>> batch;
        { std::lock_guard<std::mutex> lock(eventLock); batch.swap(events); }
        for (auto [id, e] : batch) states[id] = e;
        while (auto activity = host->poll_activity()) {
            auto id = AppForm::getIdByActivityContext(activity);
            auto& ref = activities[id];
            if (ref) env->DeleteGlobalRef(ref);
            ref = env->NewGlobalRef(activity);
            env->DeleteLocalRef(activity);
            printf("Spatial Activity id=%llu\n", (unsigned long long)id);
        }
        float t = std::chrono::duration<float>(Clock::now() - start).count();
        int alive = 0, ready = 0;
        for (auto& v : volumes) {
            if (!v.window) continue;
            if (!v.identified) v.identified = v.window->tryGetId(v.id);
            if (v.identified && states.count(v.id) && states.at(v.id) == Event::Destroyed) {
                close(v);
                continue;
            }
            ++alive;
            if (v.identified) v.placement.applyResize(v.id, factor);
            if (!v.bound && v.identified && states.count(v.id) && activities.count(v.id)) {
                if (!show(scene, v, activities.at(v.id))) { ok = false; break; }
            }
            if (v.bound) {
                ++ready;
                // Keep the ring and both wings visible as the model turns.
                float yaw = 25.f + program.yaw + 18.f * std::sin(.75f * t);
                if (!v.measured) {
                    // Include child meshes. Query in root space, independently of the previous frame's pose.
                    auto box = BoundsUtility::getVisualBounds(v.root, &v.root, true);
                    auto h = box.halfExtent, c = box.center;
                    if (h.x + h.y + h.z > 0 && std::isfinite(c.x) && std::isfinite(c.y) && std::isfinite(c.z)) {
                        v.center = c;
                        v.measured = true;
                    }
                }
                auto q = Quaternionf::euler(v.model.tilt + program.pitch, yaw, 0);
                auto transform = v.root.getOrAddTransformComponent();
                transform.setRotation(q);
                transform.setPosition(centeredPosition(v.placement.position, v.center, v.model.scale, q));
            } else if (Clock::now() - v.created > std::chrono::seconds(20)) {
                fprintf(stderr, "Timed out: %s id=%llu foreground=%d activity=%d\n", v.model.name,
                        (unsigned long long)v.id, int(states.count(v.id)), int(activities.count(v.id)));
                ok = false;
            }
        }
        if (session->endFrame() != SpatialResult::SUCCESS) {
            fprintf(stderr, "Spatial endFrame failed\n");
            ok = false;
        }
        if (ok && ready != presented) {
            presented = ready;
            printf("Spatial presenting %d\n", presented);
        }
        if (!alive) break;
        if (ok && ready && program.update) ok = program.update(scene, volumes, t);
    }
    if (program.cleanup) program.cleanup();
    WindowContainer::setOnResizeCallback(nullptr);
    WindowContainer::setOnForegroundCallback(nullptr);
    WindowContainer::setOnDestroyCallback(nullptr);
    clearEvents();
    for (auto& v : volumes) close(v);
    for (auto [id, ref] : activities) env->DeleteGlobalRef(ref);
    return ok;
}

int run(const StudioSpatialContext* host, Program& program) {
    if (!host || !SpatialPackLoader::load(host->env, host->application)) {
        puts("此设备没有可用的 PICO Spatial 运行时，已跳过空间容器。");
        return 0;
    }
    auto* instance = SpatialInstance::createInstance();
    if (!instance) { fprintf(stderr, "createInstance failed\n"); return 2; }
    auto init = SpatialInstanceInitInfoBuilder::create();
    init.setJavaEnv(host->env).setAndroidContext(host->application).setInstanceName("Vulkan Studio");
    auto result = instance->initInstanceWithInfo(init.build());
    Session* session = nullptr;
    if (result == SpatialResult::SUCCESS) {
        auto info = SpatialSessionCreateInfoBuilder::create();
        info.setSessionName("Gallery");
        result = instance->createSessionWithInfo(info.build(), &session);
    }
    bool ok = false;
    if (session && result == SpatialResult::SUCCESS) {
        result = session->beginSession();
        if (result == SpatialResult::SUCCESS) {
            puts("Spatial session started");
            ok = render(host, session, program);
            session->endSession();
        }
    }
    if (result != SpatialResult::SUCCESS) fprintf(stderr, "Spatial init error %lld\n", (long long)result);
    if (session) instance->destroySession(&session);
    SpatialInstance::destroyInstance(instance);
    return ok ? 0 : 3;
}
} // namespace gallery
