// 普通 C++ 控制台工程，模型由 PICO 系统渲染。无需 Vulkan 或 VR。
// 默认先打开飞船 Volume，3 秒后动态创建带星球的 Stage。
// 在「输入」中填 volume 仅看飞船，填 two 则打开两个独立 Volume。
#include "gallery.hpp"
#include <string>

int main() {
    using namespace gallery;
    using namespace spatialpack;
    auto* host = studio::spatial_context();
    if (!host) {
        puts("此设备没有可用的 PICO Spatial 运行时，已跳过空间容器。");
        return 0;
    }
    char input[32]{};
    std::scanf("%31s", input);
    std::string mode(input);
    Model dawn{"Dawn", studio::assets_dawn_glb, sizeof(studio::assets_dawn_glb), .23f, 38.f};
    Model rhea{"Rhea", studio::assets_rhea_glb, sizeof(studio::assets_rhea_glb), .24f, 32.f};
    Program program;
    program.models.push_back(dawn);
    if (mode == "two") program.models.push_back(rhea);
    if (mode == "volume" || mode == "two") return run(host, program);

    float openAt = -1;
    bool requested = false;
    program.update = [&](AppScene* scene, Displays& items, float time) {
        if (openAt < 0) { openAt = time + 3.f; puts("Volume ready. Stage in 3 seconds."); }
        if (requested || time < openAt) return true;
        requested = true;
        Stage::setOnCreateCallback([](AppFormId id){ notify(id, Event::Foreground); });
        Stage::setOnDestroyCallback([](AppFormId id){ notify(id, Event::Destroyed); });
        StageCreateArgs args;
        args.setAndroidApplicationContext(host->application).setActivityClass(host->activity_class)
            .setName("Rhea Stage").setStyle(StageStyle::MIXED);
        // Stage 坐标系以米为单位。这里只设置模型位置，Volume 仍由系统摆放。
        rhea.scale = .48f;
        if (track(items, scene, scene->create(args), rhea, {.55f, 1.45f, -1.8f}))
            puts("Spatial requested Stage Rhea");
        else puts("Stage unavailable. Keeping Volume.");
        return true;
    };
    program.cleanup = [&]{
        if (!requested) return;
        Stage::setOnCreateCallback(nullptr);
        Stage::setOnDestroyCallback(nullptr);
    };
    return run(host, program);
}
