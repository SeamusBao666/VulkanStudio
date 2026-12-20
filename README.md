# Vulkan Studio

在 Android 16 手机上编辑、编译和运行 C++17 与 Vulkan 工程。预览版 **0.8.1** 提供 26 个原生示例。打开「纹理立方体」，可以直接读写网格数据、着色器和录制绘制命令的 C++，再点「运行」观察变化。首次运行会解压 SDK。安装完成后，编译和运行可以离线进行。

## 代码和运行

图形视窗固定在上方，底部的「工程」「示例」「代码」「AI」切换下方内容。切页不打断绘制。横屏时工程名与运行按钮合为一行，AI 操作区和输入区并排。

代码页默认只显示当前文件，打开工程时从 `main.cpp` 开始。左侧点「文件」展开目录树，右侧依次是当前文件、控制台、撤销和保存。选择文件夹后点「＋」导入多个文件或新建目录。长按条目可改名、移动或删除。移动资源后需同步更新引用路径和 C++ 资源名。

- PNG/JPEG 可预览。GLB、glTF、BIN、KTX 和 KTX2 可查看路径和大小、替换文件、复制 C++ 资源名，暂不提供三维预览。
- 「运行」编译当前工程，紫色边光表示编译，绿色边光表示正在运行，旁边显示实际运行时长。点「暂停」保留状态，点「继续」恢复，点方形按钮结束当前进程。切后台或收起图形视窗时自动请求暂停，回到前台手动继续。修改代码、切换工程、系统回收进程或失去绘图表面会结束本次执行。
- 点视窗标题栏或全屏左上角的 FPS 按钮，选择 30、60、90、120 FPS 或跟随屏幕刷新率。默认 60，自动记住上次选择。运行中可以直接切换。旁边的「预览」统计每秒实际收到的不同时间戳的画面数，可能低于绘制循环速度和目标档位。
- 21 个连续绘制示例会在自己的 C++ 循环中读取目标值。单帧三角形只画一次。旧工程不会被改写。自写或已有工程可包含 `studio_input.hpp` 或 `studio_assets.hpp`，每帧读取 `studio::target_fps()` 得到正整数，跟随模式返回屏幕刷新率的近似整数。例如在帧首记录单调时钟，在呈现后等待到帧首加上 `std::chrono::nanoseconds(1000000000LL / studio::target_fps())`。应用不拦截 Vulkan 调用，也不替工程驱动渲染循环。
- 在控制台点「清空日志」，可清除旧输出、诊断和 AI 页的日志勾选。程序继续运行，后续输出从空白控制台开始。即使程序已达到一轮 65,536 个字符的转发上限，清空后也能继续接收新输出。此前已截断的部分不会补发。
- 执行期间保持屏幕常亮，前台不设运行时限。编译与进程启动仍有超时保护。程序可自行退出，结束时能保留最后画面。已有工程里的时间限制仍由自身代码决定。
- 暂停通过 Clang 在工程代码中插入的检查点实现，不改写 Vulkan API。外部库、阻塞调用和已提交的 GPU 任务可能继续到返回。程序使用的系统时钟仍会前进，持续运行时请控制帧率。

## 工程和示例

- 纯计算使用 `int main()`。运行前可填写标准输入，输出显示在控制台。
- 图形工程定义 `VK_USE_PLATFORM_ANDROID_KHR`，包含 `<android/native_window.h>` 和 `<vulkan/vulkan.h>`，入口为 `extern "C" int studio_main(ANativeWindow* window)`。窗口由宿主管理，只在调用期间借用。工程自行创建、使用并销毁 instance、surface、device、swapchain、pipeline、command buffer 及同步对象。触摸可从 `studio::touch()` 读取。
- 22 个窗口示例中包含三角形、可拖动的纹理立方体、霓虹弹球和 13 个 Vulkan 教学工程。其余 4 个工程使用 `main`，包括 Vulkan 资源读回。
- 示例原件只读。点开就创建可编辑副本，点「保存」后出现在「工程」中。再打开同一示例会从原件开始，自动避开已保存的同名副本。切换前请保存想保留的改动。点「Vulkan 教程」筛出 13 节系列课，点「小游戏」切换到 4 款 Vulkan 小游戏。
- 在「示例」或已保存的「工程」中，点条目旁的「＋标签」或长按条目，输入 `work` 并保存。自定义标签可以叠加筛选，只列出同时匹配的条目。点「全部」清空筛选。长按顶部标签可重命名或删除。标签只保存在本机，两个列表分别记住筛选条件。
- 点「工程 → 本地工程」中某一行右侧的「⋮」，可以分享或删除该存档。确认删除会一并移除它和标签的关联，保留标签、其他工程和内置示例。删除正在编辑的存档后，编辑内容仍为未保存的草稿，可以再次保存。草稿和「恢复上一个工作区」都不是回收站，请先导出要保留的版本。
- 旧版的框架工程可保留、导出源码。要继续运行，请先将旧接口迁移为直接 Vulkan 调用。

## AI 和工程交换

「当前代码」「当前截图」「运行日志」可以独立勾选。代码含工程资源，日志可能含输入和出错位置的源码。发出前请检查内容。

- 勾选「当前截图」时立即截取运行画面，不包含应用菜单。画面会继续运行，已选图片保持不变。点缩略图放大，点「重截」更新，取消勾选移除。没有图形画面时可手动选图。切换工程会移除附件。
- 「外部 AI」不附图时复制文字，附图时打开 Android 分享面板。部分接收应用只保留图片，请在发送前核对文字。大型工程可通过「更多操作」分享整个文件。
- 内置 ChatGPT 只有一个登录入口。选好运行截图后可以先停止程序再登录，已选图片会保留。响应按实际内容解析，兼容流式事件和完整的 Responses JSON，缺失完成标记的回复不会作为代码使用。出现异常时可查看 HTTP 状态和简化请求 ID。不会自动重复提交。

在「AI → 外部 AI」勾选「当前代码」复制工程规范和当前源码，让助手返回一个完整的 UTF-8 JSON 文件，扩展名为 `.vkstudio`。从其他应用将文件分享到 Vulkan Studio，核对代码后手动运行。最小文件如下。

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

所有工程共用 `mode: "cpp"`。路径相对工程根目录，用 / 分隔，最多 8 层目录，每段 64 字符，总路径 200 字符，可选 `folders` 数组保存空目录。最多 32 个文件，必须包含 `main.cpp`，源码合计最多 256 KiB。`.vert`、`.frag`、`.comp` 由 shaderc 编译。PNG/JPEG 使用标准 Base64，单张最多 1 MiB，每边最多 1024 像素，图片合计最多 1.5 MiB 和 150 万像素。模型与其他二进制资源也用标准 Base64（包括 .gltf），合计最多 8 MiB。比如 `assets/box.glb` 对应 `studio::assets_box_glb` 原始字节数组，解析由工程负责。自动生成的 `studio_assets.hpp` 提供着色器、纹理数据和触摸入口。完整格式见 [SharePrompt.java](app/src/main/java/dev/vklab/lab/SharePrompt.java)。

**仅编译和运行可信代码。** 控制台使用隔离进程。图形进程与应用共享 UID，能访问应用的私有数据。导入后需要用户主动运行。内置 ChatGPT 已登录时禁止编译执行本机工程。本版未用真实 ChatGPT 账号验证线上推理，外部助手流程可独立使用。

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

0.8.1 在 Android 16 x86_64 模拟器上开启飞行模式，逐一通过 26 个示例和一个嵌套目录工程的应用内编译与运行检查。图形检查覆盖成功呈现和非单色画面。ARM64 仅做打包及静态检查，尚未验证真机驱动、长时间性能或所有交互路径。支持的 Vulkan 功能取决于设备和驱动。

以下测试会替换当前编辑内容并运行随包示例，请使用专用的空白测试模拟器，保持内置账号退出。验证环境为 1080 × 2280、420 dpi。

```powershell
if ((adb -s emulator-5566 emu avd name | Select-Object -First 1).Trim() -ne 'VulkanStudio_API36') { throw 'Unexpected emulator' }
adb -s emulator-5566 install -r .\app\build\outputs\apk\debug\app-debug.apk
adb -s emulator-5566 install -r .\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb -s emulator-5566 shell am instrument -w -e exercise true dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
```

## 依赖

构建工具从 [Termux 软件仓库](https://packages.termux.dev/apt/termux-main/) 获取 Android 版 Clang、LLD 和所需动态库。SDK 与 shaderc 来自 Android NDK。部分上游通知保存在 [licenses](licenses) 中。仓库不包含编译器二进制分发包、签名密钥或可安装 APK。公开分发 APK 前仍需核对所有第三方组件的许可、通知与对应源码提供要求。
