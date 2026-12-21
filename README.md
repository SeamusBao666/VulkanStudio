# Vulkan Studio

在 Android 16 手机上编辑、编译和运行 C++17 与 Vulkan 工程。预览版 **0.9.3** 提供 26 个原生示例。打开「纹理立方体」，可以直接读写网格数据、着色器和录制绘制命令的 C++，再点「运行」观察变化。首次运行会解压 SDK。安装完成后，编译和运行可以离线进行。

## 0.9.3 更新

- 工程按 UTF-8 字节数计算源码容量。粘贴或替换会使工程超出 256 KiB 时，编辑器保留原文并提示。导入时会拒绝重复的文件路径和类型错误的工程字段。
- 等待 AI 回复时可以切换工程。原提问只在同名工程恢复，其他工程收到回复时会标明来源。基于预览多次修改后，如果编辑器里的代码已变化，应用预览前仍会询问。
- 「保持登录」补齐了系统认证权限。工程和偏好不参与应用自动备份或设备迁移，换机前请先导出工程。
- 持续绘制的示例在低帧率下仍会推进动画。向其他设备分享这些新版示例时，接收方需要 0.9.3 或更新版本。已有存档保持原样。

## 代码和运行

图形视窗固定在上方，底部的「工程」「示例」「代码」「AI」切换下方内容。切页不打断绘制。横屏时工程名与运行按钮合为一行，AI 操作区和输入区并排。

右上角「⋮」可查看「关于 Vulkan Studio」和「设备兼容性」。兼容性按设备列出 API、驱动、功能支持、队列族、主要上限和内存堆，底部列出实例与常用扩展。点「复制报告」可复制全部表格。结果来自驱动的只读查询，未创建窗口测试呈现。点「工程 → 运行前确认」设置何时弹出提示。点控制台的错误摘要打开本次诊断。代码页默认只显示当前文件，打开工程时从 `main.cpp` 开始。点代码栏左侧文件夹图标，从左下方展开目录。点源码文件、空白遮罩或返回键关闭，编辑器占满整行。拖动代码右侧滑块可跳到长文件任意位置，拖动时显示当前行号。点放大镜可在「当前文件」里查找和替换一处，或选「整个工程」查找目录、文件路径和所有文本文件里的内容。搜索不区分大小写，包含还没保存的编辑，跳过二进制内容。点结果可直接定位，右侧还有控制台、撤销、重做和保存。左右箭头分别撤销和重做当前文件的编辑。选择文件夹后点「＋」导入多个文件或新建目录。长按条目可改名、移动或删除。移动资源后需同步更新引用路径和 C++ 资源名。

- PNG/JPEG 可预览。GLB、glTF、BIN、KTX 和 KTX2 可查看路径和大小、替换文件、复制 C++ 资源名，暂不提供三维预览。
- 「运行」编译当前工程，紫色边光表示编译，绿色边光表示正在运行，旁边显示实际运行时长。点「暂停」保留状态，点「继续」恢复，点方形按钮结束当前进程。切后台或收起图形视窗时自动请求暂停，回到前台手动继续。修改代码、切换工程、系统回收进程或失去绘图表面会结束本次执行。
- 点视窗标题栏或全屏左上角的 FPS 按钮，选择 30、60、90、120 FPS 或跟随屏幕刷新率。默认 60，自动记住上次选择。运行中可以直接切换。「提交 FPS」按工程调用 `studio::frame_presented()` 的次数统计，实际屏幕显示帧率可能更低。没有上报的旧工程只显示运行时间。
- 21 个连续绘制示例会在自己的 C++ 循环中读取目标值。静态三角形在首次显示和窗口尺寸变化时绘制。旧工程不会被改写。自写或已有工程可包含 `studio_input.hpp` 或 `studio_assets.hpp`，每帧读取 `studio::target_fps()` 得到正整数，跟随模式返回屏幕刷新率的近似整数。建议使用单调时钟，按目标间隔累加下一帧的时间，避免逐帧累积睡眠误差。应用不拦截 Vulkan 调用，也不替工程驱动渲染循环。
- 在控制台点「清空日志」，可清除旧输出、诊断和 AI 页的日志勾选。程序继续运行，后续输出从空白控制台开始。即使程序已达到一轮 65,536 个字符的转发上限，清空后也能继续接收新输出。此前已截断的部分不会补发。
- 执行期间保持屏幕常亮，前台不设运行时限。编译与进程启动仍有超时保护。程序可自行退出，结束时能保留最后画面。已有工程里的时间限制仍由自身代码决定。
- 暂停通过 Clang 在工程代码中插入的检查点实现，不改写 Vulkan API。外部库、阻塞调用和已提交的 GPU 任务可能继续到返回。程序使用的系统时钟仍会前进，持续运行时请控制帧率。
- 图形程序每次从暂停恢复，`studio::resume_count()` 增加一次。可以在循环开始前记下计数，每帧比较并更新它。计数发生变化时跳过该帧的时间增量，其他帧按实际间隔推进动画。参见[立方体的主循环](native/OnDevice/cube/main.cpp)。

## 工程和示例

- 「＋ 新建」从 Hello World 控制台开始，隐藏图形视窗。需要窗口时可直接打开「示例 → 第一个三角形」的副本，或在当前工程写入图形入口再点「运行」。
- 纯计算使用 `int main()`。运行前可填写标准输入，输出显示在控制台。
- 图形工程定义 `VK_USE_PLATFORM_ANDROID_KHR`，包含 `<android/native_window.h>` 和 `<vulkan/vulkan.h>`，入口为 `extern "C" int studio_main(ANativeWindow* window)`。窗口由宿主管理，只在调用期间借用。工程自行创建、使用并销毁 instance、surface、device、swapchain、pipeline、command buffer 及同步对象。可在 `studio_input.hpp` 或 `studio_assets.hpp` 中使用窗口和输入接口。
- 22 个窗口示例中包含三角形、可拖动的纹理立方体、霓虹弹球和 13 个 Vulkan 教学工程。其余 4 个工程使用 `main`，包括 Vulkan 资源读回。
- 示例原件只读。点开就创建可编辑副本，点「保存」后出现在「工程」中。再打开同一示例会从原件开始，自动避开已保存的同名副本。切换前请保存想保留的改动。点「Vulkan 教程」筛出 13 节系列课，点「小游戏」切换到 4 款 Vulkan 小游戏。
- 在「示例」或已保存的「工程」中，点条目旁的「＋标签」，输入 `work` 并保存。自定义标签可以叠加筛选，只列出同时匹配的条目。点「全部」清空筛选。长按顶部标签可重命名或删除。标签只保存在本机，两个列表分别记住筛选条件。
- 点「工程 → 本地工程」中某一行右侧的「⋮」，可以分享或删除该存档。确认删除会一并移除它和标签的关联，保留标签、其他工程和内置示例。删除正在编辑的存档后，编辑内容仍为未保存的草稿，可以再次保存。工程名、文件名和包含改动的文件夹名前的 `*` 表示相对本地存档有变化。点当前工程卡片上的「丢弃」，可直接丢弃尚未保存的示例副本或修改。优先回到同名存档，其次恢复上一个工作区，均不可用时打开空白工程。草稿和「恢复上一个工作区」都不是回收站，请先导出要保留的版本。
- 旧版的框架工程可保留、导出源码。要继续运行，请先将旧接口迁移为直接 Vulkan 调用。

## AI 和工程交换

「当前代码」「当前截图」「运行日志」可以独立勾选。代码含工程资源，日志可能含输入和出错位置的源码。发出前请检查内容。

- 内置 ChatGPT 可以回复文字、生成完整工程或给出基于所附源码的修改片段。应用先在本地生成预览，只有点「应用到编辑器」才会替换编辑内容。登录授权用于请求模型。「运行前确认」只影响手动点「运行」后的提示，任何档位都不会让内置模型自己操作编辑器或执行工程。
- 「外部 AI → 更多操作 → 连接本机智能体」是单独的可选功能，默认关闭。开启并交出会话令牌后，本机客户端可以读取当前需求、工程、诊断和预览，停止运行或提交待确认的工程。只向可信客户端提供令牌。导入和运行仍需手动操作，离开前台就会断开。
- 勾选「当前截图」时立即截取运行画面，不包含应用菜单。画面会继续运行，已选图片保持不变。点缩略图放大，点「重截」更新，取消勾选移除。没有图形画面时可手动选图。切换工程会移除附件。
- 「外部 AI」不附图时复制文字，附图时打开 Android 分享面板。部分接收应用只保留图片，请在发送前核对文字。大型工程可通过「更多操作」分享整个文件。
- 登录 ChatGPT 后，点「模型」可查询此账号支持的选项。查询只读取目录，不发送工程。选定模型后，如目录提供思考档位，可以继续选择深度。自动模式优先适合编程的模型，结果上方显示服务返回的模型名或请求的模型名称。手选项目失效时会停止提交，请重新选择。退出登录会清除本机账号和对话记录，保留工程。
- 「记住对话」默认开启。每个工程名分别记住当前对话。成功后用 Android Keystore 加密保留本机文字问答，后续请求带入最近问答，最多约 32,000 个字符，受当前工程上下文剩余容量影响。最新回复太长时会节选。直接粘到输入框的源码或报错、AI 在文字回复中引用的片段也算问答。「继续提问」默认只带最近问答和本次问题。原始截图、日志、工程文件和生成的补丁不会作为历史附件重发。要基于源码修改，勾选「当前代码」，或点「继续修改」默认附带「预览代码」。取消或失败的轮次不写入历史。
- 点「新对话」从空白上下文开始。「历史对话」可回看、继续、单独删除，或点「清空全部历史 → 确认清空」。关闭「记住对话」后新请求不读取或写入问答，已有历史保留。删除只影响本机记录，已提交的请求无法撤回。外部 AI 分享不含这些历史。
- 发送后，AI 页显示当前阶段、用时、已上传或接收的数据量、距上次收包的时间。收到回复文字后另计字符数。保活消息会更新收包时间，不能据此推算完成百分比。只有服务端报告排队或思考时，页面才显示对应状态。允许系统通知后也可从通知查看进度并返回 AI 页。
- 前台服务负责传输。切到后台、熄屏或从最近任务移除界面不会主动取消。服务仍在运行时，重开 AI 页可继续查看进度、取消或查看结果。发送前检测到离线会等待网络恢复。提交后即使网络状态变化也会等待原连接，不自动重发。
- 「记住对话」开启时，本机加密暂存提问和最近的传输状态。进程中断后，用同一账号重新进入 AI 页可查看最后记录，在原工程且输入框为空时可恢复提问。重发前请重新核对附件。收到完整回复后，暂存内容替换为未读回复和工程预览，读取后清除暂存。回复不会自动应用。
- 生成不设总时长。建连超时 30 秒，模型目录读取超时 60 秒，推理连接连续 15 分钟没有读到数据会报超时。登录授权有单独时限。断网、服务端失败、系统休眠限网、强行停止或进程回收可能中断传输。当前 [ChatGPT 登录通道](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) 不支持按任务 ID 查询已断开的生成请求。再次发送会创建新请求。
- 从运行画面转到内置 AI 时，可以先勾选截图，然后点「停止并发送」。已选图片会保留。响应按实际内容解析，兼容流式事件和完整的 Responses JSON，缺失完成标记的回复不会作为代码使用。出现异常时可查看 HTTP 状态和简化请求 ID。不会自动重复提交。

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

## 窗口与多指输入

SurfaceView 负责窗口布局，其下的独立图层在临时切后台时保留。进入全屏、恢复小窗或旋转后，`studio::window_size()` 返回当前目标像素宽高。持续运行的程序每帧读取 `width` 和 `height`，等待非零尺寸，按尺寸变化和 Vulkan 返回值处理交换链重建。重建时同步处理深度附件、帧缓冲、投影和视口，见 [立方体](native/OnDevice/cube/main.cpp)。宿主不接管工程的 Vulkan 对象。成功呈现后可以调用一次 `studio::frame_presented()`。旧工程需自行适配这些接口。

每帧只读取一次多指快照。下面的代码可放入渲染循环，让左侧持续按住与右侧按下独立生效。

```cpp
auto fingers = studio::touches();
bool forward = false, jump = false;
for (const auto& p : fingers) {
    if (p.x < 0.5f && p.down) forward = true;
    if (p.x >= 0.5f && p.pressed) jump = true;
}
```

- `id` 在同一次接触期间保持不变，抬起后可被系统复用。`x` 和 `y` 从左上角到右下角分别为 0 到 1。按 ID 追踪拖动，参考[触摸小球](native/OnDevice/touch/main.cpp)。
- `down` 表示当前按住。`pressed`、`released` 和 `tapped` 表示两次读取之间发生过按下、抬起、短点。短点要求 300 毫秒内松开且移动未超过系统触摸阈值。同一 ID 的重复事件在一次快照里合并。取消、暂停和调整尺寸时重置输入。旧接口 `studio::touch()` 只跟踪第一根手指。

## 运行前确认和账号

**仅编译和运行可信代码。** 控制台程序在隔离进程运行。编译器可读应用文件，图形进程与应用共享 UID，可读写工程并使用网络。「工程 → 运行前确认」只控制手动点「运行」后的提示。选择一项后点「确定」生效。

- 「首次或改动后确认」为默认选项。首次运行、工程有改动或切回应用后会再次询问。
- 「每次都确认」在工程没有改动时也会询问。
- 「当前工程暂不确认」包括后续修改，仅对当前工程有效。切换工程或离开前台后恢复默认。请只对可信工程使用。

账号保护和程序入口检查仍会单独提示。例如登录后需转入内存会话，或编译后才发现图形入口。

- 在「AI → ChatGPT → 账号设置 → 保持登录」完成一次系统验证。此后即使试跑过工程，重启时也可点「解锁 ChatGPT」，通过强生物识别或锁屏凭据恢复会话。已过期且无法续期的会话、移除安全锁屏或密钥失效仍需重新登录。锁定时仅清除本机登录不能撤销服务端授权。
- 未开启保持登录时，登录后第一次确认运行，会把登录会话从本机加密记录转到主进程内存，进程结束后要重新登录。未设置安全锁屏时沿用此模式。开启后，Android Keystore 要求每次解封会话密钥时进行系统验证，刷新后的凭据仍以加密形式保存。此措施无法隔离恶意同 UID 代码。登录、模型查询和推理请求期间需等候或取消，发送新请求前请停止本机程序。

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
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
if ($LASTEXITCODE) { throw 'Gradle build failed' }
python -B .\tools\test_catalog.py .\app\build\outputs\apk\debug\app-debug.apk
```

调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。另可运行 `python -B tools/native_lessons.py --check` 检查教学源码和着色器。安装 Pillow 后可运行 `python -B tools/verify_studio.py apk app/build/outputs/apk/debug/app-debug.apk` 核对两套编译工具、SDK 和立方体资源。安装 Android SDK Sources 后，运行 `python -B tools/test_chatgpt_responses.py` 可离线测试模型列表、指定模型、思考深度、流式回复和错误处理。

## 验证范围

0.9.3 在开启飞行模式的 Android 16 x86_64 专用模拟器上，通过 26 个示例和一个嵌套目录工程的应用内编译与运行检查。22 个窗口工程均成功呈现并取得非单色截图。图形专项覆盖双指按放、轻点、取消、切换窗口尺寸、旋转、暂停和恢复。立方体与极光的测试副本插入了 130 毫秒慢帧，验证动画仍然前进。立方体从后台恢复时另行验证跳过暂停间隔。

对话检查使用合成账号、内存 HTTPS 与模拟网络状态，覆盖离线等待、传输计数、取消、流中断、本机状态恢复、切换工程与多轮预览。未请求线上模型，真实网络切换与系统身份验证仍待实测。ARM64 仅做打包和静态检查。支持的 Vulkan 功能取决于设备及驱动。

专项检查可将下面的 `-e exercise true` 分别替换为 `-e exercise confirmation`、`-e exercise capabilities`、`-e exercise editor`、`-e exercise window`、`-e exercise frames`、`-e exercise chat` 或 `-e exercise chat-long`。窗口测试覆盖持续按住并重复轻点。帧率对照需先设为 60 FPS，以相同图层去重时间戳对照立方体和极光，分段记录 CPU 等待与提交。对话测试仅在无锁屏密码、无账号和无历史的专用离线 AVD 上运行，使用内存 HTTPS 替身，长测试中会熄屏并移除最近任务，等待超过 180 秒后验证结果。

以下测试会替换当前编辑内容并运行随包示例，请使用专用的空白测试模拟器，保持内置账号退出。验证环境为 1080 × 2280、420 dpi。

```powershell
if ((adb -s emulator-5566 emu avd name | Select-Object -First 1).Trim() -ne 'VulkanStudio_API36') { throw 'Unexpected emulator' }
adb -s emulator-5566 install -r .\app\build\outputs\apk\debug\app-debug.apk
adb -s emulator-5566 install -r .\app\build\outputs\apk\androidTest\debug\app-debug-androidTest.apk
adb -s emulator-5566 shell am instrument -w -e exercise true dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks |
    Set-Content -Encoding utf8 .\app\build\catalog-run.txt
python -B tools/test_catalog.py --results .\app\build\catalog-run.txt
if ($LASTEXITCODE) { throw 'Incomplete or failed example run' }
```

## 依赖

构建工具从 [Termux 软件仓库](https://packages.termux.dev/apt/termux-main/) 获取 Android 版 Clang、LLD 和所需动态库。SDK 与 shaderc 来自 Android NDK。部分上游通知保存在 [licenses](licenses) 中。仓库不包含编译器二进制分发包、签名密钥或可安装 APK。公开分发 APK 前仍需核对所有第三方组件的许可、通知与对应源码提供要求。
