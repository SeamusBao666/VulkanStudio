# 在 Vulkan Studio 里使用 PICO Spatial Pack Native

在头显上打开 **Vulkan Studio → 示例 → PICO Spatial**，选一个工程后点「运行」。通用版包名为 `dev.vklab.lab`。示例按普通 C++ 工程复制到编辑器，修改后在设备上重新编译。PICO 系统决定 Volume 的初始位置，默认容器保持原样。

| 示例 | 操作 | 结果 |
| --- | --- | --- |
| 1 控制台 | 保持「输入」为空，点运行 | `int main()` 打开飞船 Volume。首帧提交约 3 秒后动态创建混合现实 Stage，在 Stage 中添加星球。无需 Vulkan、Surface 或 VR |
| 2 平面交互 | 左右拖动青色 YAW、橙色 PITCH 滑块 | Vulkan 绘制 2D 界面，同时控制 Volume 飞船的偏航和俯仰 |
| 3 混合渲染 | 点运行后再点 VR，拖动平面摇杆 | Vulkan 平面窗口显示摇杆，OpenXR 提交双目星环画面，Volume 飞船保持运行。退出 VR 后平面预览和 Volume 继续运行 |

只有示例 1 使用 Stage。它的 [main.cpp](../native/OnDevice/spatial/main.cpp) 还支持两种启动参数。在运行前通过「输入」填 `volume` 只开飞船，填 `two` 同时开飞船和星球两个独立 Volume。两个 Volume 初始位置可能重叠，关闭其中一个后另一个会继续运行。点 Studio 的停止按钮结束本次工程。

## 从普通 C++ 工程开始

新建工程，在 `main.cpp` 中编写代码，也可以让 AI 通过 Studio 的 `write` 或 `edit` 操作写入。需要直接试跑时，将 [单文件 ECS 圆环](../samples/spatial/volume.cpp) 的内容放入 `main.cpp`。这份独立测试代码不在应用示例列表中，不用 GLB、Vulkan 或 OpenXR，调用 `MeshResource::createTorus` 和 `UnlitMaterial` 创建实体。只检查设备支持情况时可以写以下代码。

```cpp
#include <studio_spatial.hpp>
#include <SpatialPackLoader.h>
#include <cstdio>

int main() {
    auto* host = studio::spatial_context();
    if (!host || !spatialpack::SpatialPackLoader::load(host->env, host->application)) {
        puts("Spatial unavailable, skipping volume");
        return 0;
    }
    puts("Spatial Pack loaded");
    return 0;
}
```

`studio::spatial_context()` 也可在 `studio_main(ANativeWindow*)` 和 `studio_vr_enter(const StudioVrContext*)` 内使用。无需切换工程模式。自建线程应先使用入口提供的 `JavaVM` 附加到 JVM，在线程内重新获取上下文，结束时分离线程。不要跨线程传递 `JNIEnv`。需要与 Vulkan 并行工作时可参照 [volume.cpp](../native/SpatialExamples/volume.cpp)。也可以单独导出 `extern "C" int studio_spatial_main(const StudioSpatialContext* host)`，它只在没有平面入口和 `main` 时作为主入口。

Studio 负责端侧编译、按需链接 Loader、[JNI 上下文](../app/src/main/assets/toolchain/studio_spatial.hpp)、[透明容器 Activity](../app/src/main/java/dev/vklab/lab/SpatialContainerActivity.java) 和运行控制。头文件与 Loader 必须在构建 Studio 时提供。用户工程可自行编写任意受设备支持的 Spatial API 调用，无需重新打包 APK。SDK 初始化、ECS、模型加载、会话和帧循环都由工程控制。

- 普通控制台在隔离进程执行。只包含头文件不会切换进程。程序实际引用 Spatial 上下文且设备支持时，纯 C++ 和图形程序都在单次运行的 `:graphics` 进程使用 `SpatialContainerActivity`。该进程与应用共享 UID，可访问应用文件和网络，务必只运行可信代码。纯 Spatial 无需平面窗口、Vulkan 或 OpenXR。每个 AppForm 可以创建独立的 Activity 实例，同一工程可同时使用多个容器。编辑器和独立 APK 共用入口判断。
- 未检测到可用的 `com.pico.spatial.runtime` 或缺少包内 Loader 时，`studio::spatial_context()` 返回空指针。示例 1 提示后正常结束，示例 2、3 保留平面绘制。独立的 `studio_spatial_main` 工程编译后跳过空间入口。设备检测是初筛，工程仍需检查 Loader、会话和每个 SDK 调用的结果。
- AI 的 `state` 包含 `spatialAvailable`，`help` 提供接口说明。`frame` 只获取平面画面，空间内容请同时核对容器日志和头显截图。

## 模型和帧循环

[gallery.hpp](../native/SpatialExamples/gallery.hpp) 作为可编辑源码随三个工程一起导出。把自包含的 GLB 导入 `assets`，然后向 `program.models` 添加一行。每一行会创建一个独立的 Volume，最后两个值是缩放和俯角。

Volume 背面的中心是局部原点。创建容器前注册 `WindowContainer::setOnResizeCallback`。回调按 `AppFormId` 暂存最新有效宽、高、深，可能早于前台通知和 Activity 到达。场景线程在绑定前和后续帧消费尺寸，按 `z = depth * MeasureUtility::getPixelToMeterFactor() / 2` 更新目标点。收到有效尺寸前暂用请求值。多次调整尺寸从实际深度重新计算，避免偏移累加。退出时注销回调。

三个示例使用 `BoundsUtility::getVisualBounds(root, &root, true)` 读取模型及其子节点在根节点坐标系中的包围盒。以 Dawn 为例，中心位于 `(0, 0.136, -0.06)`。示例把经过缩放和旋转的中心偏移量从目标位置扣除，飞船转动时仍以实际 Volume 的几何中心为轴。Stage 的目标位置由工程另行指定。示例只缓存静态模型的局部包围盒，动态变形的模型可按需重新测量。升级应用不会改写已保存的工程，重新打开示例可取得更新的源码。

```cpp
program.models.push_back({"Robot", studio::assets_robot_glb, sizeof(studio::assets_robot_glb), .25f, 20.f});
```

1. 使用应用 Context 加载 SDK，初始化 `SpatialInstance`、`Session` 和 `AppScene`。示例按 0.52 米估算初始请求，实际尺寸由系统决定。
2. 注册前台、销毁和尺寸回调，设置 `WindowContainerCreateArgs` 的应用 Context、Activity 类、名称、尺寸和 `VOLUMETRIC` 样式，调用 `scene->create(args)`。示例 1 在运行时另用 `StageCreateArgs` 和 `StageStyle::MIXED` 创建 Stage。
3. 在同一线程调用 `waitFrame(false)`、`beginFrame()`、`endFrame()`。用 `tryGetId`、回调中的 ID 和 `AppForm::getIdByActivityContext` 匹配容器与 `host->poll_activity()` 返回的 Activity。后者是 JNI 局部引用，跨帧保存需创建全局引用并删除局部引用。
4. 调用 `SceneEntity::loadFromMemoryNoExternalDependencies` 加载单文件 GLB，格式传 `"gltf"`。调用 `AppForm::bindEntity` 后，将模型节点递归加入对应容器。模型旋转和 Stage 模型坐标均由工程控制。
5. 关闭时按 ID 解除绑定，销毁实体和容器，清理 JNI 引用、回调、会话和实例。用户主动停止时宿主会解除暂停，设置 `host->stop_requested()`，并给单次运行进程约一秒清理时间。

## 构建

按 [构建说明](../README.md)准备 Android 16、NDK r27c 和两套端侧工具链。[native/Spatial](../native/Spatial) 收录了公开发行包 `public_loader.zip` 的以下五个原始文件。Gradle 按文件校验 SHA-256，打包时只取这五项。也可用 `-PspatialSdkDir=绝对路径` 指定同一公开包的解压根目录。

- `include/SpatialPack.h`、`include/SpatialPackLoader.h` 和 `include/SpatialPackValidator.h` 进入端侧 SDK 和 AI 只读头文件索引。
- `libs/release/arm64-v8a/libspatial_pack_loader.so` 和 `libs/release/x86_64/libspatial_pack_loader.so` 进入 APK 各自的 ABI 目录。`symbols/` 不参与构建。

### 复核 SDK 来源

Gradle 和 [核验脚本](../tools/verify_spatial.py) 共用[五个文件的 SHA-256 清单](../native/spatial-public.json)。把公开发行包留在仓库外。可在仓库根目录分别核对上游原件、构建产物和完整克隆中的分支历史。

```powershell
python -B tools/verify_spatial.py --public-zip "$env:USERPROFILE/Downloads/public_loader.zip"
python -B tools/verify_spatial.py --apk app/build/outputs/apk/debug/app-debug.apk
python -B tools/verify_spatial.py --history origin/main origin/vibelab-android-spatial
```

核对其他待发 APK 时替换 `--apk` 路径。基础版加 `--without-spatial`，要求 APK 和内嵌的 `assets/sdk.zip` 都不含 Spatial SDK。核验不会解压到工程目录或上传文件。

历史检查遍历指定引用的可达提交，检查 SDK 路径、常见误提交的归档名和 Vibe Lab 的预生成 `sdk.zip`。它不能覆盖已删除且本地没有记录的提交、任意改名的二进制或其他渠道分发的文件。校验和只说明字节一致，发布前还需核对发行来源与适用的分发条款。

### 构建和安装

```powershell
# 与原版并存的预览包，包名 dev.vklab.lab.spatial
.\gradlew.bat -PspatialPreview :app:assembleDebug :app:assembleDebugAndroidTest
# 保持原包名，默认启用公开版 Spatial
.\gradlew.bat :app:assembleDebug
# 基础版仍提供 TinyGLTF，省略 Spatial Loader、配套头文件和三个空间示例
.\gradlew.bat -PwithoutSpatial :app:assembleDebug
```

每次构建都写入同一输出目录。下面的安装命令对应第一种构建。请使用所选测试设备的序列号。

```powershell
$device = '设备序列号'
adb -s $device install -r -t app/build/outputs/apk/debug/app-debug.apk
adb -s $device install -r -t app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s $device shell am instrument -w -e exercise spatial dev.vklab.lab.spatial.test/dev.vklab.lab.StudioAiChecks
```

## 真机和普通 Android 模拟器检查

使用未登录的独立测试安装。测试会结束当前预览进程。上面的 `-e exercise` 参数可以替换为下表各项。

| exercise | 验证内容 |
| --- | --- |
| `spatial` | 控制台启动飞船 Volume，随后动态创建星球 Stage，两个 AppForm ID 和两个模型分别绑定 |
| `spatial-single`、`spatial-double`、`spatial-close` | 单 Volume 暂停与恢复、两个独立 Volume、关闭第一个后第二个继续提交 |
| `spatial-ui` | Vulkan 成功提交、Volume 就绪、模拟触摸控制滑块 |
| `spatial-xr` | 测试副本记录非空 `xrEndFrame` 成功后 2D、Volume 两条循环各自的后续提交，以及退出 VR 后的运行状态 |
| `spatial-console` | 启动 Hello World，用 AI 文件写入接口覆盖同一工程的 `main.cpp`，端侧编译并打开 ECS 圆环 |
| `spatial-mixed`、`spatial-vr` | 附加线程和 VR 事件线程分别取得本线程上下文，并创建圆环 |
| `spatial-sdk`、`spatial-fallback` | 头文件与链接隔离、独立入口、模拟无运行时时跳过并返回 0 |

上表为此前版本的测试记录，各项已在 PICO B3110、PICO OS 6.5.0、Android API 36、arm64-v8a 上验证。导出工程包含源码与资源，接收端需要带对应 SDK 的 Studio。

以下测试分别运行在普通 Pixel 6 模拟器的独立预览安装中。系统为 Android 16 Google APIs、API 36、x86_64，没有 PICO Spatial 和 OpenXR 运行时。

| exercise | 实测结果 |
| --- | --- |
| `spatial-centers` | 0.17.3 在普通模拟器中用实际 Dawn 模型中心、4 次模拟尺寸回调和 12 组旋转校验偏移，检查多容器、Stage、销毁和提前送达的回调。三个示例编译、链接并执行无运行时路径。未在 PICO 设备上验证本次回调的实际单位、方向和显示效果 |
| `spatial-phone` | 按系统实际检测结果运行三个原始示例。控制台跳过容器并返回 0。两个混合示例均成功提交 Vulkan 画面，关闭 VR 不支持提示后预览继续运行 |
| `spatial-phone-loader` | 仅在测试进程中跳过宿主预检，使用真实 JNI 上下文直接调用 `SpatialPackLoader::load`。SDK 记录找不到 `com.pico.spatial.runtime` 的日志，返回 false，无挂起的 JNI 异常，程序返回 0 |
| `sdk-headers` | 在未登录的模拟器上用脚本驱动内置 Agent，从最小 C++ 工程查找并读取 `WindowContainerCreateArgs::setActivityClass`，用实际 Clang 编译检查方法签名，运行控制台程序。另测 [SDK 查询](AI-OPERATOR.md#查阅-sdk-头文件)的分页、路径限制、C++、Vulkan 和 OpenXR 头文件。 |

未在普通 Android 实体手机或带 Spatial 运行时的 x86_64 设备上验证。工程需要在加载失败时停止调用后续 Spatial 接口。
