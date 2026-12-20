# Vulkan Studio

在 Android 16 手机上编辑、编译和运行 C++17 与 Vulkan 工程。预览版 **0.6.0** 把 26 个示例放进同一个列表。打开「纹理立方体」，可以直接读写网格数据、着色器和录制绘制命令的 C++，再点「运行」观察变化。首次运行会解压 SDK。安装完成后，编译和运行可以离线进行。

## 工程和示例

- 纯计算使用 `int main()`。运行前可填写标准输入，输出显示在控制台。
- 图形工程定义 `VK_USE_PLATFORM_ANDROID_KHR`，包含 `<android/native_window.h>` 和 `<vulkan/vulkan.h>`，入口为 `extern "C" int studio_main(ANativeWindow* window)`。窗口由宿主管理，只在调用期间借用。工程自行创建、使用并销毁 instance、surface、device、swapchain、pipeline、command buffer 及同步对象。触摸可从 `studio::touch()` 读取。
- 22 个窗口示例中包含三角形、可拖动的纹理立方体、霓虹弹球和 13 个 Vulkan 教学工程。每个示例的代码和 GLSL 都可单独编辑。其余 4 个工程使用 `main`，包括 Vulkan 资源读回。
- 在「示例」或已保存的「工程」中，点条目旁的「＋标签」或长按条目，输入 `work` 并保存。多选标签时，只列出同时匹配的条目。点「全部」清空筛选。长按顶部标签可重命名或删除。标签只保存在本机，两个列表分别记住筛选条件。
- 旧版的框架工程可保留、导出源码。要继续运行，请先将旧接口迁移为直接 Vulkan 调用。

## 和外部编程助手交换工程

在「AI」页复制工程规范和当前源码，让助手返回一个完整的 UTF-8 JSON 文件，扩展名为 `.vkstudio`。从其他应用将文件分享到 Vulkan Studio，核对代码后手动运行。最小文件如下。

```json
{
  "format": "vkstudio",
  "version": 1,
  "name": "Hello",
  "mode": "cpp",
  "files": {
    "main.cpp": "#include <cstdio>\nint main(){puts(\"Hello World\");return 0;}\n"
  }
}
```

所有工程共用 `mode: "cpp"`。单层目录，最多 32 个文件，必须包含 `main.cpp`，源码合计最多 256 KiB。`.vert`、`.frag`、`.comp` 由 shaderc 编译。PNG/JPEG 使用标准 Base64，单张最多 1 MiB，每边最多 1024 像素，图片合计最多 1.5 MiB 和 150 万像素。自动生成的 `studio_assets.hpp` 提供着色器、纹理数据和触摸入口。完整格式见 [SharePrompt.java](app/src/main/java/dev/vklab/lab/SharePrompt.java)。

**仅编译和运行可信代码。** 控制台使用隔离进程。图形进程与应用共享 UID，能访问应用的私有数据。导入后需要用户主动运行。内置 ChatGPT 已登录时禁止编译执行本机工程。单次运行上限 120 秒，进入后台或修改代码会停止运行。内置 ChatGPT 真实登录尚未验证成功，外部助手流程可独立使用。

## 在 Windows 构建

使用短路径。准备 JDK 17 或兼容版本、Python 3.13、curl、Android SDK Platform 36、Build Tools 36.0.0、NDK 27.2.12479018 和 CMake 3.22.1。设置 `JAVA_HOME` 和 `ANDROID_HOME`，将 Python 与 SDK platform-tools 加入 PATH。构建脚本使用 NDK 的 Windows 预编译工具和 API 35 头文件。第一次恢复依赖需要联网。

在仓库根目录打开 PowerShell，依次执行以下命令。工具链下载按两个架构的锁文件校验 SHA-256。若上游不再提供对应版本，可把与锁文件一致的 deb 文件放在 `native/Experiment/toolchain/downloads` 再重试。

```powershell
Push-Location .\native\Experiment\toolchain
try {
    python -B download.py
    if ($LASTEXITCODE) { throw 'Toolchain download failed' }
    foreach ($arch in 'x86_64', 'aarch64') {
        python -B extract.py $arch
        if ($LASTEXITCODE) { throw "Extraction failed for $arch" }
    }
    python -B pack.py
    if ($LASTEXITCODE) { throw 'Toolchain packaging failed' }
} finally { Pop-Location }

git diff --exit-code -- native/Experiment/toolchain/manifest-*.json
if ($LASTEXITCODE) { throw 'Check toolchain manifests before continuing' }
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest
if ($LASTEXITCODE) { throw 'Gradle build failed' }
python -B .\tools\test_catalog.py .\app\build\outputs\apk\debug\app-debug.apk
```

调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。另可运行 `python -B tools/native_lessons.py --check` 检查教学源码和着色器。安装 Pillow 后可运行 `python -B tools/verify_studio.py apk app/build/outputs/apk/debug/app-debug.apk` 核对两套编译工具、SDK 和立方体资源。

## 验证范围

0.6.0 在 Android 16 x86_64 模拟器上开启飞行模式，逐一通过 26 个示例的应用内编译与运行检查。图形检查覆盖成功呈现和非单色画面。ARM64 仅做打包及静态检查，尚未验证真机驱动、长时间性能或所有交互路径。支持的 Vulkan 功能取决于设备和驱动。

以下测试会替换当前编辑内容并运行随包示例，请使用专用的空白测试模拟器，保持内置账号退出。验证环境为 1080 × 2280、420 dpi。

```powershell
if ((adb -s emulator-5566 emu avd name | Select-Object -First 1).Trim() -ne 'VulkanStudio_API36') { throw 'Unexpected emulator' }
adb -s emulator-5566 install -r .\app\build\outputs\apk\debug\app-debug.apk
adb -s emulator-5566 install -r .\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb -s emulator-5566 shell am instrument -w -e exercise true dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
```

## 依赖

构建工具从 [Termux 软件仓库](https://packages.termux.dev/apt/termux-main/) 获取 Android 版 Clang、LLD 和所需动态库。SDK 与 shaderc 来自 Android NDK。部分上游通知保存在 [licenses](licenses) 中。仓库不包含编译器二进制分发包、签名密钥或可安装 APK。公开分发 APK 前仍需核对所有第三方组件的许可、通知与对应源码提供要求。
