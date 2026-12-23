// Paste into main.cpp of a new C++ project. No assets, Surface or VR entry.
#include <studio_spatial.hpp>
#include <SpatialPackLoader.h>
#include <atomic>
#include <chrono>
#include <cstdio>
#include <mutex>
#include <unordered_map>
using namespace spatialpack;

// One volume, one foreground event and one Android Activity, in either order.
static std::atomic<AppFormId> foreground, destroyed;
static std::atomic<bool> hasForeground, hasDestroyed;
static std::mutex sizeLock;
static std::unordered_map<AppFormId, int> depths;

static bool ring(const StudioSpatialContext* host, Session* session) {
    auto* scene = session->getAppScene();
    const float factor = MeasureUtility::getPixelToMeterFactor();
    if (!scene || !(factor > 0)) return false;
    hasForeground = hasDestroyed = false;
    { std::lock_guard<std::mutex> lock(sizeLock); depths.clear(); }
    WindowContainer::setOnResizeCallback([](AppFormId id, int w, int h, int d){
        if (w <= 0 || h <= 0 || d <= 0) return;
        std::lock_guard<std::mutex> lock(sizeLock);
        depths[id] = d;
    });
    WindowContainer::setOnForegroundCallback([](AppFormId id){ foreground = id; hasForeground = true; });
    WindowContainer::setOnDestroyCallback([](AppFormId id){ destroyed = id; hasDestroyed = true; });
    const int side = int(.50f / factor);
    Int3 size{side, side, side};
    WindowContainerCreateArgs args;
    args.setAndroidApplicationContext(host->application).setActivityClass(host->activity_class)
        .setName("Hello ECS").setStyle(WindowContainerStyle::VOLUMETRIC)
        .setSize(size);
    auto* volume = scene->create(args);
    auto* env = host->env;
    jobject activity = nullptr;
    SceneEntity entity;
    AppFormId id{};
    bool bound = false, ok = volume != nullptr;
    int frames = 0, depth = side;
    using Clock = std::chrono::steady_clock;
    auto start = Clock::now();
    while (ok && !host->stop_requested()) {
        if (session->waitFrame(false) != SpatialResult::SUCCESS ||
            session->beginFrame() != SpatialResult::SUCCESS) { ok = false; break; }
        bool identified = volume->tryGetId(id);
        bool closed = identified && hasDestroyed && destroyed == id;
        if (identified && !closed && !activity) {
            while (auto local = host->poll_activity()) {
                if (AppForm::getIdByActivityContext(local) == id) activity = env->NewGlobalRef(local);
                env->DeleteLocalRef(local);
                if (activity) break;
            }
        }
        if (!closed && !bound && activity && hasForeground && foreground == id) {
            entity = scene->createEntity();
            if (entity.isValid()) {
                entity.getOrAddTransformComponent().setRotation(Quaternionf::euler(55, 0, 0));
                auto model = entity.getOrAddModelComponent();
                model.setMesh(MeshResource::createTorus(.18f, .10f));
                auto material = UnlitMaterial::create();
                material.setBaseColor({1.f, .22f, .035f, 1.f});
                model.setMaterial(material.toMaterial());
                AppForm::bindEntity(activity, entity.getEntityUUID());
                bound = true;
                if (!volume->containsEntity(entity)) volume->addEntity(entity);
                ok = volume->containsEntity(entity);
            } else ok = false;
        }
        if (bound && identified && !closed) {
            // Consume early and subsequent resizes on the scene thread, in the volume's local +Z direction.
            int next = depth;
            {
                std::lock_guard<std::mutex> lock(sizeLock);
                auto it = depths.find(id);
                if (it != depths.end()) { next = it->second; depths.erase(it); }
            }
            if (!frames || depth != next) {
                depth = next;
                entity.getOrAddTransformComponent().setPosition({0, 0, .5f * depth * factor});
            }
        }
        if (session->endFrame() != SpatialResult::SUCCESS) ok = false;
        if (closed) break;
        if (ok && bound && ++frames == 2) printf("ECS ring presented id=%llu\n", (unsigned long long)id);
        if (!bound && Clock::now() - start > std::chrono::seconds(15)) ok = false;
    }
    WindowContainer::setOnResizeCallback(nullptr);
    { std::lock_guard<std::mutex> lock(sizeLock); depths.clear(); }
    WindowContainer::setOnForegroundCallback(nullptr);
    WindowContainer::setOnDestroyCallback(nullptr);
    if (bound) AppForm::unbindEntity(activity);
    if (entity.isValid()) entity.destroyRecursively();
    if (volume) scene->destroy(volume);
    if (activity) env->DeleteGlobalRef(activity);
    return ok;
}

int main() {
    auto* host = studio::spatial_context();
    if (!host || !SpatialPackLoader::load(host->env, host->application)) {
        puts("Spatial unavailable, skipping volume");
        return 0;
    }
    auto* instance = SpatialInstance::createInstance();
    if (!instance) return 1;
    auto init = SpatialInstanceInitInfoBuilder::create();
    init.setJavaEnv(host->env).setAndroidContext(host->application).setInstanceName("Hello");
    Session* session = nullptr;
    bool ok = false;
    if (instance->initInstanceWithInfo(init.build()) == SpatialResult::SUCCESS) {
        auto info = SpatialSessionCreateInfoBuilder::create();
        info.setSessionName("Hello ECS");
        if (instance->createSessionWithInfo(info.build(), &session) == SpatialResult::SUCCESS &&
            session && session->beginSession() == SpatialResult::SUCCESS) {
            ok = ring(host, session);
            session->endSession();
        }
    }
    if (session) instance->destroySession(&session);
    SpatialInstance::destroyInstance(instance);
    return ok ? 0 : 2;
}
