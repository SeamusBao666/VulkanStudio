# Vulkan Studio

在 Android 16 设备上编辑、编译和运行 C++17、Vulkan、OpenXR 与 AAudio 工程。预览版 **0.17.1** 在手机和头显上提供相同的 30 个示例。首次运行会解压 SDK。安装完成后，编译和运行可以离线进行。

Studio 提供编译器、SDK、Android 窗口和运行控制。开发者和 AI 都可以从空工程写原生代码，自行管理 Vulkan 和 OpenXR 的初始化、渲染循环、输入与资源回收。每个内置示例都提供可编辑的完整工程。

## 升级与 AI 对话

**Vulkan Studio 0.17.1-preview**（版本码 49）沿用常规版包名 `dev.vklab.lab`。同签名的 0.12.0 至 0.16.0 常规版可直接覆盖安装，保留工作区、存档、资源、标签和本机对话。请勿先卸载或清除应用数据。若系统提示签名不一致，请保留原应用，先导出工程。

独立实验版 `dev.vklab.lab.operator` 仍可并排使用。要带回实验版工程，请在实验版「工程 → 分享」导出 ZIP，再用常规版打开，核对后另存。两个应用的登录和对话记录各自独立。

「工程」「示例」「代码」「AI 对话」共用一个 Vulkan 视口。竖屏时视口在上方，横屏有足够宽度时视口在左侧。顶部标题靠左，播放控件和间距随窗口宽度调整。切页不会重建运行中的画面，也会保留收起状态。可点「收起」或「展开」，也可以直接告诉 AI「收起视口」或「展开视口」。

从桌面打开应用即进入「AI 对话」。登录 ChatGPT 后，输入或口述目标，点「发送」并允许执行。例如「把盒子改成渐变色，运行并检查画面」。执行期间可以在同一输入框追问「现在改到哪了？」或补充「再快一倍，别改背景」。也可以随时去看代码、改文件、操作预览。状态条会显示进度，点「终止」并确认才会主动取消任务。

「AI 对话」有四个入口。无需登录即可使用分享导入、MCP 和 AppFunctions。

| 入口 | 用法 |
| --- | --- |
| 内置 AI | 用「Agent」编辑和运行工程，或用「对话」生成回复，审阅后手动应用。 |
| 分享导入 | 自选文字、工程、日志或截图，分享给外部 AI 后手动导入回复。 |
| MCP | 安卓本机和电脑 Wi-Fi 客户端可直连手机的 MCP 服务。保留旧工具、回环和 ADB 连接。 |
| AppFunctions | 系统助手和获平台授权的第三方 Agent 可逐次请求状态、文件列表、源码、日志与局部修改。 |

完整的任务边界、模拟器验证和电脑 Codex 接入方式见[AI 对话指南](docs/AI-OPERATOR.md)。

## 音频与交互

打开「示例 → #音频」可找到 10 个带声音的工程。升级前保存的副本保持原样，重新打开示例可得到带音效的新副本。

| 示例 | 体验方式 |
| --- | --- |
| 超级玛丽 第一关 | 左右键移动，长按 JUMP 跳得更高。右上角暂停，RESET 重开。跳跃、金币、顶砖、踩敌、道具、受伤与过关各有反馈。[music.hpp](native/OnDevice/mario/music.hpp) 写出 16 小节原创循环，修改 `transpose` 可按半音移调，`volume` 控制伴奏音量。 |
| 移动靶 | 打开「文件 → assets → click.wav」试听命中声，或替换同名素材再运行。随包文件为 140 毫秒的单声道 PCM。示例的 [wav.hpp](native/OnDevice/target/wav.hpp) 解析 8 位或 16 位整数 PCM WAV，支持单声道和立体声。 |
| 极光、触摸小球 | 横向划过极光可演奏音阶。两颗小球按位置发出不同音高和声像。 |
| 漫画爆破、霓虹弹球、星轨跑酷、星港 | 触发爆炸、击碎砖块、跳跃或拾取能晶，听代码实时合成的音效。 |
| 星环立方体、曙光号 | 触摸、画内 VR 按钮和手指捏合有立体声反馈，捏合需要有效的手部追踪。 |

**导入素材**　在文件夹菜单中导入 WAV、MP3、OGG、FLAC、AAC、M4A 或 Opus。点文件可试听、暂停、拖动进度条、复制 C++ 资源名或替换同格式文件。试听使用设备上的系统解码器，实际支持取决于文件编码。工程始终保留原始字节。在 C++ 中包含 `"studio_assets.hpp"`，用 `studio::assets_click_wav` 和 `sizeof(studio::assets_click_wav)` 取得数据与字节数。文件头和压缩数据由工程解析或解码。

**直接编程**　在图形工程中包含 `<aaudio/AAudio.h>` 即可使用系统 AAudio，无需自行加载动态库。LLD 仅在引用 API 时添加依赖。示例在独立 C++ 线程分块写入双声道 PCM，按设备采样率计算音高。暂停时线程在工程检查点挂起，设备可播放完已缓冲的少量数据。设备断开时，示例保持画面运行并尝试重连。构建时将 [sound.hpp](native/Audio/sound.hpp) 复制进各个音频示例，导出工程时可一并编辑。空工程可自行管理 AAudio 流。

## 曙光号 · GLB 飞船

首次安装默认打开示例列表第一项「曙光号 · GLB 飞船」的副本。已有工作区继续恢复上次的草稿。点「运行」后，在手机上拖动飞船可旋转观察，松手后继续缓慢自转。在支持 OpenXR 的头显里点 VR，左右眼会按各自的视角和位置绘制同一个模型。平面窗口会切换为移动摇杆。

头显启用手部追踪后，任一只手的拇指和食指捏合即可旋转飞船，无需先选中。指尖变金色时，飞船周围显示红、绿、蓝三条轴环。左右移动手改变朝向，上下移动改变俯仰。松手后轴环消失，飞船保留当前角度。[pinch.hpp](native/OnDevice/glb/pinch.hpp) 复用 [hands.hpp](native/OnDevice/openxr/hands.hpp) 的捏合状态，两眼共用每帧一次的手势更新。

![飞船的 Android Vulkan 平面预览](app/src/main/res/drawable-nodpi/glb_preview.png)

[模型文件](native/OnDevice/glb/assets/dawn.glb) 由 [dawn_glb.py](tools/dawn_glb.py) 生成。示例运行时直接读取 GLB 的 JSON 和 BIN 块。[glb.hpp](native/OnDevice/glb/glb.hpp) 读取首个网格的第一组三角形，使用 float VEC3 的位置、法线和顶点色，以及 16 或 32 位无符号索引。节点变换需烘焙进模型，示例未实现动画、压缩网格和材质贴图。[mesh.hpp](native/OnDevice/glb/mesh.hpp) 创建顶点与索引缓冲、深度附件并调用 `vkCmdDrawIndexed`。构建 APK 时复用[星环的窗口与 OpenXR 源码](native/OnDevice/openxr)，打开示例后得到可独立编辑、导出和运行的完整工程。

文件管理器可导入、替换、重命名和查看 GLB 文件信息。模型解析和渲染完全由示例源码实现。PNG 和 JPEG 文件信息中保留图片预览，缩略图按显示尺寸采样。

## 轰！· 漫画爆破

从「示例」打开 [轰！· 漫画爆破](native/OnDevice/comic) 并运行。点击引爆粒子，长按慢放，拖动旋转视角。爆炸的时间轴、网格、着色器和纹理都在工程里，手机与头显的平面窗口均可运行。

## 在头显上开发 OpenXR

在手机上打开「示例 → #OpenXR → 星环立方体」，点「运行」可预览平面场景。工具栏、全屏和运行画面中都能看到 VR 入口。没有检测到系统 OpenXR 运行时入口时，点 VR 会显示头显体验说明和「查看 OpenXR 能力」，平面预览继续运行。

在支持 OpenXR 的头显上，「运行」编译并启动工程。顶部播放／暂停按钮右侧的「VR」用来开关专用 Activity。灰色表示未进入，紫色亮点表示窗口已就绪。VR 期间按钮边光静止，减少编辑器重绘。再次点击或按返回关闭 VR。帧率、全屏和收起属于平面预览窗口，进入全屏后也可使用浮动的 VR 按钮。即使没有运行工程、没有写回调，也可以开关这个窗口。此时没有 OpenXR 帧，能否看见普通 Android 窗口取决于头显系统。进出窗口不会触发编译、切换工程、暂停或重新启动主循环。

### 游戏内开关

平面图形工程可以把开关放进自己的 UI。它和工具栏共用一个 VR 窗口。调用是异步的，在点击事件里请求一次，用实际状态绘制按钮。`studio::vr_available()` 表示能否发现系统运行时入口。它返回 `false` 时仍可调用 `studio::enter_vr()` 显示使用说明。示例见 [preview.cpp](native/OnDevice/openxr/preview.cpp) 和 [vr_button.frag](native/OnDevice/openxr/vr_button.frag)。

```cpp
#include <studio_vr.hpp>

void onVrButtonClicked() {
    if (studio::vr_active()) studio::exit_vr();
    else studio::enter_vr();
}
```

### 窗口回调与播放

在 [studio_vr.hpp](app/src/main/assets/toolchain/studio_vr.hpp) 中声明了两个可选回调。可以只写其中一个，也可以两个都不写。下面的代码可以直接加入已有的 `studio_main` 工程，不依赖 OpenXR。

```cpp
#include <studio_vr.hpp>
#include <atomic>

std::atomic<bool> inVr{false};
extern "C" void studio_vr_enter(const StudioVrContext*) { inVr.store(true); }
extern "C" void studio_vr_exit(const StudioVrContext*)  { inVr.store(false); }
```

- 保留 `mode="cpp"`。窗口主循环和回调在同一图形进程的不同线程运行，共享同一份全局状态。两个回调在同一工作线程依次执行，进入回调返回后仍可留在 VR。长循环要检查 `host->stop_requested()` 并及时返回，退出回调才能继续。调用 `host->request_exit()` 可主动关闭窗口。`host->activity` 只在本次访问期间有效，退出回调返回前应释放资源并结束引用它的线程。
- `host->vm` 和 `host->activity` 可传给 `XrInstanceCreateInfoAndroidKHR`。`host->env` 只用于收到回调的线程。其他图形工程线程可通过 `studio::java_vm()` 获取 VM，附加线程后用 `studio::vr_activity(env)` 获取当前窗口的局部引用。检查空值，用完调用 `DeleteLocalRef`。不要把旧窗口的引用留到下一次访问。
- 工程暂停时，Studio 在项目代码的检查点暂停执行。关闭窗口时允许 VR 回调完成清理。暂停期间开窗会等到继续运行才派发进入事件。终止会结束运行进程，若 VR 仍开着，Studio 尝试重建空窗口。重新运行时应获取新的 Activity 实例。
- 只有回调的工程也可点「运行」先加载。普通控制台 `main()` 始终使用隔离进程。图形进程与应用共享 UID，能访问文件和网络，只运行可信工程。未发现标准 OpenXR Broker 或服务时，双模式工程仍可平面运行。仅有 VR 回调的工程可以编译，运行时会提示需要头显。

### 星环立方体

打开「星环立方体」时，视窗先显示随包示例的平面渲染截图。点「运行」后可与场景交互。截图仅用于内容与随包示例一致的工程，不加入工程文件。已保存的副本保留原代码，升级应用不会替换副本。可从画面右上角的头显按钮进入，用顶部 VR 按钮退出，也可以反过来。两个按钮在窗口打开时都会变成紫色。

- 在 2D 画面拖动橙色摇杆，沿头部朝向在水平面上平移，松手停止。可在 [settings.hpp](native/OnDevice/openxr/settings.hpp) 修改速度。窗口能否同时显示和接收触摸取决于头显系统。
- [hands.hpp](native/OnDevice/openxr/hands.hpp) 按需启用标准 `XR_EXT_hand_tracking`，仅绘制有效关节。左手青绿，右手紫色，拇指和食指捏合会显示金色。追踪不可用时保留双目和摇杆。
- 通用 APK 同时声明 [Android XR](https://developer.android.com/develop/xr/permissions) 的 `android.permission.HAND_TRACKING` 和 [PICO](https://developer.picoxr.com/zh/document/spatial-sdk/hand-tracking/) 的 `com.picovr.permission.HAND_TRACKING`。声明本身不会授予权限。Studio 和星环不会自动弹出授权请求。工程需要手部数据时，可通过 Activity 的 JNI 接口查询系统支持的权限，按需调用 `checkSelfPermission` 和 `requestPermissions`。系统是否提供手部数据取决于设备能力、授权和当前追踪状态。检查 `xrLocateHandJointsEXT` 的返回值及 `isActive`，再检查各关节的位置有效位。
- [进入回调](native/OnDevice/openxr/main.cpp) 调用工程自己的 [xr_device.hpp](native/OnDevice/openxr/xr_device.hpp) 初始化 Khronos Loader。工程直接调用 `xrEndFrame`，可在 [exit_panel.hpp](native/OnDevice/openxr/exit_panel.hpp) 修改低头退出层。低头约 20° 对准按钮 1.5 秒可退出，移开取消。其他工程不会自动插入图层。旧工程若显式包含 `studio_xr.hpp` 仍可初始化 Loader，旧的面板参数不再改变帧提交，可使用 VR 按钮或返回键退出。
- [示例](native/OnDevice/openxr/xr_device.hpp) 使用 `XR_KHR_android_create_instance` 和 `XR_KHR_vulkan_enable2` 创建实例、Vulkan 设备与会话。`XR_SESSION_STATE_STOPPING` 也可能来自短暂的焦点切换。示例调用 `xrEndSession` 后保留窗口并继续轮询，在 `READY` 恢复绘制。OpenXR 的 `xrRequestExitSession()` 请求结束会话，Studio 的 `host->request_exit()` 请求关闭本次 VR 窗口。

### 真机日志

`adb -s <序列号> logcat -s VS` 可同时查看编辑器和运行进程。标签 `[C]` 表示编译，`[O]` 表示标准输出，`[E]` 表示标准错误流，`[S]` 表示运行状态，`[XR]` 表示 VR 窗口状态。输出流只能说明消息来源。排查时结合 API 返回值、帧计数与生命周期，分别验证工程源码、Studio 框架和系统运行时。不要向控制台写入密钥或令牌。

### 构建与复核

Gradle 从 Maven Central 获取 Khronos `org.khronos.openxr:openxr_loader_for_android:1.1.65`，校验 AAR 摘要后将官方头文件打入端侧 SDK。离线构建也可用 `-PopenxrAar=本地AAR绝对路径`。参见 [OpenXR 许可](licenses/OpenXR.txt) 和 [Khronos hello_xr](https://github.com/KhronosGroup/OpenXR-SDK-Source/tree/release-1.1.65/src/tests/hello_xr)。

手机和头显安装同一个 `dev.vklab.lab` APK。用 `gradlew.bat :app:assembleDebug` 构建，启动时自动检测 OpenXR。

正常关闭 VR 窗口时，`[XR]` 日志输出窗口存续时长 `windowMs`，以及这段时间内编辑器和图形进程各自累计的 CPU 毫秒数 `editorCpuMs`、`graphicsCpuMs`。图形进程包含工程代码，多线程累计时间可以超过窗口时长。这里只在窗口开关时采集，头显提交帧率需要结合工程的 `xrEndFrame` 记录判断。

自动化测试仅在未登录的测试设备上安装配套的 Android 测试包。执行 `adb -s <序列号> shell am instrument -w -e exercise vr-events dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks` 检查空窗口、无 OpenXR 回调与主循环计数。在 Android 模拟器上用 `xr-sdk` 检查手部权限声明、从空工程直接链接标准 OpenXR、仅包含头文件及旧工程兼容性，用 `vr-switch` 检查画内与顶部开关交替操作，`vr-playback` 检查暂停、恢复、终止与 JNI 上下文，`vr-rate` 检查 C++ 接收的帧率档位和紧循环暂停，`glb-pinch` 检查飞船捏合、旋转、松手和追踪丢失，`xr-stick` 检查摇杆和模拟关节，`xr-flat` 检查平面显示，`xr-unavailable` 检查无运行时的回退。佩戴头显时用 `xr` 连续进入两次，每次 90 帧，或用 `xr-edit` 修改试验副本的距离后每次运行 24 帧。帧数上限只写入内存里的测试副本。

## 0.9.4 更新

在「AI 对话 → 分享导入」点「分享给 AI」可选 `.vkstudio`、`.json`、`.zip`、纯文本或图文，点「导入回复」可粘贴回复或选择文件。详见[外部 AI 创作与回传](#外部-ai-创作与回传)。

## 0.9.3 更新

- 工程按 UTF-8 字节数计算源码容量。粘贴或替换会使工程超出源码容量时，编辑器保留原文并提示。导入时会拒绝重复的文件路径和类型错误的工程字段。
- 「保持登录」补齐了系统认证权限。工程和偏好不参与应用自动备份或设备迁移，换机前请先导出工程。
- 持续绘制的示例在低帧率下仍会推进动画。向其他设备分享这些新版示例时，接收方需要 0.9.3 或更新版本。已有存档保持原样。

## 代码和运行

竖屏时上方是图形视窗，下方是工作区。用底部的「工程」「示例」「代码」「AI 对话」切换页面，切页不打断绘制。

横屏可用宽度达到 560 dp 时，导航移到最左侧，图形视窗和工作区左右并排，工程名和运行按钮合为一行。点「收起」可把视窗空间留给工作区，点「展开」恢复。宽度足够时，工程管理、示例筛选和搜索替换也会分栏。横屏输入时临时隐藏顶栏和导航，收起键盘后自动恢复。窄窗口沿用上下布局。

点右上角「⋮」，选择「Vulkan 兼容性」或「OpenXR 兼容性」。每个入口只查询并显示所选报告，点「复制报告」可复制完整内容。

- Vulkan 页列出 API、驱动、功能支持、队列族、主要上限、内存堆、实例与常用扩展。
- OpenXR 页分别显示系统入口、随包 SDK 和加载器、运行时状态及手部追踪权限。运行时允许查询时，还会列出运行时名称与版本、头显、双目视图、推荐分辨率、追踪和扩展。检测仅创建临时实例，不启动 VR 会话或申请权限。未检测到运行时或未能完成查询时，会说明原因。真实双目显示和追踪仍需运行工程验证。

点当前文件名循环切换「编辑 → 内联对比 → 上下对比 → 编辑」，长按打开文件列表。对比从上次明确保存算起，包含手改和 AI 修改，自动暂存草稿不会改变存档基准。没有存档的文件以本次打开时为准。文件名旁的「AI」和聊天里的「查看修改」展示单轮 AI 快照，保存后仍可查看。

点「工程 → 运行前确认」设置何时弹出提示。点控制台的错误摘要打开本次诊断。代码页默认只显示当前文件，打开工程时从 `main.cpp` 开始。点代码栏左侧文件夹图标，从左下方展开目录。点源码文件、空白遮罩或返回键关闭，编辑器占满整行。拖动代码右侧滑块可跳到长文件任意位置，拖动时显示当前行号。点放大镜可在「当前文件」里查找和替换一处，或选「整个工程」查找目录、文件路径和所有文本文件里的内容。搜索不区分大小写，包含还没保存的编辑，跳过二进制内容。点结果可直接定位，右侧还有控制台、撤销、重做和保存。左右箭头分别撤销和重做当前文件的编辑。选择文件夹后点「＋」导入多个文件或新建目录。长按条目可改名、移动或删除。移动资源后需同步更新引用路径和 C++ 资源名。

- PNG/JPEG 可预览。GLB、glTF、BIN、KTX 和 KTX2 可查看路径和大小、替换文件、复制 C++ 资源名，暂不提供三维预览。
- 「运行」编译当前工程，紫色边光表示编译，绿色边光表示正在运行，旁边显示实际运行时长。点「暂停」保留状态，点「继续」恢复，点方形按钮结束当前进程。切后台或收起图形视窗时自动请求暂停，回到前台手动继续。修改代码、切换工程、系统回收进程或失去绘图表面会结束本次执行。
- 点视窗标题栏或全屏左上角的 FPS 按钮，选择 30、60、90、120 FPS 或跟随屏幕刷新率。默认 60，自动记住上次选择。运行中可以直接切换。「平面 FPS」按工程调用 `studio::frame_presented()` 的次数统计，实际屏幕显示帧率可能更低。没有上报的旧工程只显示运行时间。
- 档位只控制平面视窗的目标帧率。进出 VR 保留当前选择，只有手动选择「跟屏」时才跟随 Android 屏幕刷新率。星环和曙光号的平面摇杆也使用所选档位，运行中切换立即生效。编辑器不可见或工程暂停时，停止定时上报。
- OpenXR 由工程调用 `xrWaitFrame` 和 `xrBeginFrame` 控帧。VR 窗口就绪后，普通与全屏模式的平面档位下方都显示 VR 提交速率。纯 VR 工程在运行时间下方显示。两个计数器每秒一起采样，等待采样或工程没有上报时显示「VR — FPS」。平面与双目独立提交，两路实际帧率可能不同。
- 星环与曙光号在 `xrEndFrame` 成功提交双目投影后调用一次 `studio::vr_frame_presented()`，左右眼合计一帧，空层帧不计数。其他工程可包含 `<studio_vr.hpp>` 使用同一接口。计数只用于显示，不会改变渲染节奏。示例控制台还会报告每 300 个有效提交间隔的平均速率。升级应用会保留旧工程的控帧代码。要体验新版示例，请从示例列表重新打开副本。
- 连续绘制的示例会在自己的 C++ 循环中读取目标值。静态三角形在首次显示和窗口尺寸变化时绘制。旧工程不会被改写。自写或已有工程可包含 `studio_input.hpp` 或 `studio_assets.hpp`，每帧读取 `studio::target_fps()` 得到正整数，跟随模式返回屏幕刷新率的近似整数。建议使用单调时钟，按目标间隔累加下一帧的时间，避免逐帧累积睡眠误差。应用不拦截 Vulkan 调用，也不替工程驱动渲染循环。
- 在控制台点「清空日志」，可清除旧输出、诊断和 AI 页的日志勾选。程序继续运行，后续输出从空白控制台开始。即使程序已达到一轮 65,536 个字符的转发上限，清空后也能继续接收新输出。此前已截断的部分不会补发。
- 执行期间保持屏幕常亮，前台不设运行时限。编译与进程启动仍有超时保护。程序可自行退出，结束时能保留最后画面。已有工程里的时间限制仍由自身代码决定。
- 本机编译使用 Clang `-O2` 和链接时优化。Clang 在循环优化后插入暂停检查点，链接时内联检查逻辑。正常运行时检查共享状态，暂停后用条件变量等待唤醒。外部库、阻塞调用和已提交的 GPU 任务可能继续到返回。程序使用的系统时钟仍会前进，持续运行时请控制帧率。
- 图形程序每次从暂停恢复，`studio::resume_count()` 增加一次。可以在循环开始前记下计数，每帧比较并更新它。计数发生变化时跳过该帧的时间增量，其他帧按实际间隔推进动画。参见[立方体的主循环](native/OnDevice/cube/main.cpp)。

## 工程和示例

- 「＋ 新建」从 Hello World 控制台开始，隐藏图形视窗。需要窗口时可直接打开「示例 → 第一个三角形」的副本，或在当前工程写入图形入口再点「运行」。
- 纯计算使用 `int main()`。运行前可填写标准输入，输出显示在控制台。
- 图形工程定义 `VK_USE_PLATFORM_ANDROID_KHR`，包含 `<android/native_window.h>` 和 `<vulkan/vulkan.h>`，入口为 `extern "C" int studio_main(ANativeWindow* window)`。窗口由宿主管理，只在调用期间借用。工程自行创建、使用并销毁 instance、surface、device、swapchain、pipeline、command buffer 及同步对象。可在 `studio_input.hpp` 或 `studio_assets.hpp` 中使用窗口和输入接口。
- 24 个常规窗口示例中包含三角形、可拖动的纹理立方体、霓虹弹球和 13 个 Vulkan 教学工程。星环立方体和曙光号飞船支持平面窗口与 VR，以及 4 个使用 `main` 的工程，包括 Vulkan 资源读回。
- 示例原件只读。点开就创建可编辑副本，点「保存」后出现在「工程」中。再打开同一示例会从原件开始，自动避开已保存的同名副本。切换前请保存想保留的改动。「OpenXR」「Vulkan 教程」「小游戏」「音频」可直接切换。点「OpenXR」筛出星环和飞船示例，点「Vulkan 教程」筛出 13 节系列课，点「小游戏」切换到 5 款 Vulkan 小游戏。
- 在「示例」或已保存的「工程」中，点条目旁的「＋标签」，输入 `work` 并保存。自定义标签可以叠加筛选，只列出同时匹配的条目。点「全部」清空筛选。长按顶部标签可重命名或删除。标签只保存在本机，两个列表分别记住筛选条件。
- 点「工程 → 本地工程」中某一行右侧的「⋮」，可以分享或删除该存档。确认删除会一并移除它和标签的关联，保留标签、其他工程和内置示例。删除正在编辑的存档后，编辑内容仍为未保存的草稿，可以再次保存。工程名、文件名和包含改动的文件夹名前的 `*` 表示相对本地存档有变化。点当前工程卡片上的「丢弃」，可直接丢弃尚未保存的示例副本或修改。优先回到同名存档，其次恢复上一个工作区，均不可用时打开空白工程。草稿和「恢复上一个工作区」都不是回收站，请先导出要保留的版本。
- 旧版的框架工程可保留、导出源码。要继续运行，请先将旧接口迁移为直接 Vulkan 调用。

## AI 和工程交换

点「内置 AI ▾」选择提供方，目前可用 GPT。输入框上方可切换模式和模型，Agent 还可选择审批方式。点齿轮打开当前提供方的设置。GPT 设置提供 ChatGPT 账号、用量与额度和记住对话。

### Agent

- 每轮先授权。默认「手动审批」在修改草稿和编译运行之前分别询问。「自动审批」允许在本轮授权范围内直接执行，覆盖、删除存档或丢弃草稿仍需确认。退出账号或重新启动应用后恢复手动审批。
- 点输入框底部的麦克风可把语音转为文字。执行中可补充要求、暂停、继续或终止任务。暂停时，已开始的请求或编译可以完成，下一步等待你点「继续」。暂停期间仍计时。
- 单次授权允许多步操作，使用套餐额度或点数。普通提问保留运行中的程序。改源码、重新编译或切换工程可能结束原来的运行。可以点输入框的「+」指定图片。未选图时，AI 也能按需查看保留的 Vulkan 视口画面。模型可按任务需要读取源码、文件清单、运行日志、试跑截图，访问其他本地存档需要另外勾选。
- 可以新建、打开示例、查找和编辑源码，操作文件与目录、设置输入和帧率，试跑后根据编译诊断及截图继续修改。首次改动前会备份工作区。默认另存新工程。请只授权可信任务，图形代码与 Studio 共享文件和网络权限。
- 内置任务限 20 次模型请求、5 次运行和 15 分钟。切到后台或手动打开另一工程后会等待回到原工作区。人和 AI 共用文件和运行窗口，修改可能冲突。手动改过的文件，AI 需要重读后才能再改。
- 本机默认加密保存成功任务的文字需求、补充、答复、用量和差异预览，以及已有执行进度的中断记录，可在「GPT 设置 → 记住对话」关闭。AI 需要你做决定时会在对话里等候，点选项或输入自己的回答就能继续。「对话历史」按会话分组，可以回看、继续或删除记录。「新对话」会开始一组空白上下文。
### 外部 AI

- 「分享导入」由用户决定发送哪些内容，导入时确认改动。
- 「MCP」提供 Streamable HTTP。安卓本机走回环，电脑走同网 Wi-Fi。客户端需支持临时 Bearer 和会话标识，电脑还需校验当次证书。读取和执行分别授权，离开前台保留配对并撤回执行。详见[直连指南](docs/AI-OPERATOR.md#直接连接-studio-mcp)。
- 「AppFunctions」可复制函数标识和参数。每次操作都需你确认。跨应用调用受 Android 平台权限限制。

### 对话与后台传输

在「内置 AI」下点输入框上方的模式菜单，选择「对话」，点发送箭头提问或生成工程。只有点「应用到编辑器」才会替换内容。等待期间可以切换工程，原提问只在同名工程恢复。点「继续修改」能基于上次预览追问。如果期间编辑器内容变了，应用前仍会询问。

「当前代码」「当前截图」「运行日志」可独立勾选。未勾选的内容不会自动作为附件发送。日志可能含输入和出错位置的源码。以下传输和恢复规则适用于「对话」。

- 勾选「当前截图」时立即截取运行画面，不包含应用菜单。画面会继续运行，已选图片保持不变。点缩略图放大，点「重截」更新，取消勾选移除。没有图形画面时可手动选图。切换工程会移除附件。
- 登录 ChatGPT 后，点「模型」可查询此账号支持的选项。查询只读取目录，不发送工程。选定模型后，如目录提供思考档位，可以继续选择深度。自动模式优先适合编程的模型，结果上方显示服务返回的模型名或请求的模型名称。手选项目失效时会停止提交，请重新选择。退出登录会清除本机账号和对话记录，保留工程。
- 「记住对话」默认开启。每个工程名分别记住当前对话。成功后用 Android Keystore 加密保留本机文字问答，后续请求带入最近问答，最多约 32,000 个字符，受当前工程上下文剩余容量影响。最新回复太长时会节选。直接粘到输入框的源码或报错、AI 在文字回复中引用的片段也算问答。「继续提问」默认只带最近问答和本次问题。原始截图、日志、工程文件和生成的补丁不会作为历史附件重发。要基于源码修改，勾选「当前代码」，或点「继续修改」默认附带「预览代码」。取消或失败的轮次不写入历史。
- 点「新对话」从空白上下文开始。「对话历史」可回看、继续、单独删除，或点「清空全部历史 → 确认清空」。关闭「记住对话」后新请求不读取或写入问答，已有历史保留。删除只影响本机记录，已提交的请求无法撤回。外部 AI 分享不含这些历史。
- 发送后，AI 页显示当前阶段、用时、已上传或接收的数据量、距上次收包的时间。收到回复文字后另计字符数。保活消息会更新收包时间，不能据此推算完成百分比。只有服务端报告排队或思考时，页面才显示对应状态。允许系统通知后也可从通知查看进度并返回 AI 页。
- 前台服务负责传输。切到后台、熄屏或从最近任务移除界面不会主动取消。服务仍在运行时，重开 AI 页可继续查看进度、取消或查看结果。发送前检测到离线会等待网络恢复。提交后即使网络状态变化也会等待原连接，不自动重发。
- 「记住对话」开启时，本机加密暂存提问和最近的传输状态。进程中断后，用同一账号重新进入 AI 页可查看最后记录，在原工程且输入框为空时可恢复提问。重发前请重新核对附件。收到完整回复后，暂存内容替换为未读回复和工程预览，读取后清除暂存。回复不会自动应用。
- 生成不设总时长。建连超时 30 秒，模型目录读取超时 60 秒，推理连接连续 15 分钟没有读到数据会报超时。登录授权有单独时限。断网、服务端失败、系统休眠限网、强行停止或进程回收可能中断传输。当前 [ChatGPT 登录通道](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) 不支持按任务 ID 查询已断开的生成请求。再次发送会创建新请求。
- 从运行画面转到内置 AI 时，可以先勾选截图，然后点「停止并发送」。已选图片会保留。响应按实际内容解析，兼容流式事件和完整的 Responses JSON，缺失完成标记的回复不会作为代码使用。出现异常时可查看 HTTP 状态和简化请求 ID。不会自动重复提交。

### 外部 AI 创作与回传

从「工程 → 分享」或「分享导入 → 分享给 AI → 导出工程文件」可以直接分享或保存工程。工程文件包含源码、目录和资源，也能作为外部 AI 续写的上下文。需要同时附上创作需求、开发规范、交付说明、截图或日志时，请选择 AI 创作包。

| 后缀 | 工程文件 | 勾选「当前工程」的 AI 创作包 |
| --- | --- | --- |
| `.vkstudio` | 完整工程 JSON，图片、音频和模型使用 Base64 | 工程放在 `project` 字段，其他字段记录本次需求、说明和所选附件 |
| `.json` | 与同一入口的 `.vkstudio` 内容一致 | 与同一入口的 `.vkstudio` 内容一致，便于只识别 JSON 的应用接收 |
| `.zip` | 根目录为工程，含 `project.json` 清单及各个文件 | `project/` 内为工程，需求与说明等放在外层。图片、音频和模型保持原始字节 |

两个导入入口共用同一套检查。导回含工程的 AI 创作包时，仅提取工程文件，忽略需求和诊断附件。没有附工程的创作包不能还原工程。

1. 在「AI 对话 → 分享导入」填写需求。续写时勾选「当前工程」，附上当前编辑的全部文件、目录和资源。也可从「工程 → 分享 → 制作 AI 创作包，附上需求」进入并预选工程。截图和日志单独勾选。输入框支持最多 16,000 个字符，超出时会提示并拒绝本次输入。
2. 点「分享给 AI」检查将要发出的内容，按格式查看可接收的应用。只有一个候选时，面板会先显示名称，确认分享后系统可能直接打开它。实际可选对象由系统决定。应用没有注册所选格式时，可以换格式、复制文本或保存文件后上传。
3. 分享含音频、模型或大贴图的工程，优先选 `.zip`。请对方解压并阅读 README 和交付说明。若对方只接收 JSON 附件，可选择 `.json`。接收应用无法获取引导语时，可以点「复制引导语」后粘贴到对话中。
4. 纯文本不带单独勾选的截图，也可在「分享导入」直接点「复制文本」。图文支持从文件选图或截取运行画面，部分应用可能忽略附带的文字。文字超过 29 万字符时会提示改用文件。分享内容不含内置对话历史。
5. 将返回文件从外部应用分享到 Vulkan Studio，也可在「分享导入 → 导入回复」点「导入文件」或「粘贴回复」。文字回复带说明时可以识别单个完整代码块。若有多段，请只复制所需的完整代码块。核对修改预览，确认后手动运行。「工程 → 恢复上一个工作区」可切回导入前的版本。载入不会覆盖已保存的同名存档。

发出的说明请 AI 按改动规模选一种交付方式。以下大小是建议，具体由外部 AI 决定。

| 任务 | 推荐交付 | 导入检查 |
| --- | --- | --- |
| 已有工程的少量文本修改 | 单个 JSON 代码块或 `edits.json` | 核对工程版本及每处唯一原文，全部成功才显示修改预览 |
| 新建或整体修改小工程 | 完整 `.vkstudio` 或 `.json`，也可粘贴完整 JSON | 比较文件清单，提示缺少的原文件 |
| 整体交付含二进制资源、至少 6 个文件或源码达到 64 KiB 的工程 | 流式工程 ZIP，需留足解压空间 | 根目录或单层外目录中应有 `project.json`、`main.cpp` 和全部工程文件，去掉创作说明和调试附件 |

局部修改示例中的 `base` 须照抄当次交付说明。可按顺序修改 1 至 64 处已有文本，原文需包含准确的缩进和换行。切换工程或修改代码后版本不符时，请切回原版本或重新分享。单独的完整 C++ 程序会作为新工程载入。

```json
{"action":"edit","base":"填写当次版本标识","edits":[{"path":"main.cpp","old":"int score=0;","new":"int score=1;"}]}
```

单个 `.vkstudio` 或 `.json` 工程文件使用 UTF-8 JSON。最小工程如下。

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

所有工程共用 `mode: "cpp"`。文件路径相对工程根目录，用 / 分隔，最多 32 层目录，每段 64 字符，总路径 200 字符。可用 `folders` 数组保存空目录。工程最多包含 4096 个文件和 4096 个目录，必须包含 `main.cpp`。源码合计最多 16 MiB，按 UTF-8 计算。`.vert`、`.frag`、`.comp` 由 shaderc 编译。完整格式见 [SharePrompt.java](app/src/main/java/dev/vklab/lab/SharePrompt.java)。

- ZIP 以原始字节保存 PNG、JPEG、GLB、glTF、BIN、KTX、KTX2 和音频文件。模型和图片取消固定文件大小及像素上限，ZIP 也取消原有 12 MiB 限制。导入时按可用空间动态计算预算，按 64 MiB 和可用空间的 10% 两者中的较大值预留余量。运行前还需为编译产物和解码后的 RGBA8 纹理留出空间。内存、图形驱动、GPU 和存储容量仍会限制实际规模。
- 本机工作区、历史工作区和存档采用内容摘要索引。重复内容共享同一份文件，自动保存只写入新内容和索引。旧版内嵌 JSON 存档在下次保存时转换。间隔一天以上的未引用文件会在后续启动时回收，有未读的本地 AI 回复时暂缓回收。
- 包含 `studio_assets.hpp` 后，可用 `studio::assets_box_glb` 和 `sizeof(studio::assets_box_glb)` 读取 `assets/box.glb`。小资源可直接嵌入程序，较大的资源单独打包并由运行进程只读映射，PNG 和 JPEG 按条带解码成 RGBA8。音频、模型和压缩纹理的解析由工程完成。
- `.vkstudio` 和 `.json` 的导入上限为 28 MiB。较大的工程使用流式 `.zip`。内置 AI 可以按需列出工程文件、分页读取文本和查看资源信息。外部 AI 的 JSON 附件采用流式 Base64，完整工程优先分享 ZIP。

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

- 在「内置 AI → 齿轮 → ChatGPT 账号 → 保持登录」完成一次系统验证。此后即使试跑过工程，重启时也可点「解锁 ChatGPT」，通过强生物识别或锁屏凭据恢复会话。已过期且无法续期的会话、移除安全锁屏或密钥失效仍需重新登录。锁定时仅清除本机登录不能撤销服务端授权。
- 未开启保持登录时，登录后第一次确认运行，会把登录会话从本机加密记录转到主进程内存，进程结束后要重新登录。未设置安全锁屏时沿用此模式。开启后，Android Keystore 要求每次解封会话密钥时进行系统验证，刷新后的凭据仍以加密形式保存。此措施无法隔离恶意同 UID 代码。登录、模型查询和「对话」传输会要求停止运行或等待。已授权的 Agent 任务可以在程序运行期间继续。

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

在 JDK 17 或更新版本中可单独验证文件标签的行差异算法。

```powershell
javac -encoding UTF-8 -d build/diff-checks app/src/main/java/dev/vklab/lab/LineDiff.java tools/LineDiffChecks.java
java -cp build/diff-checks dev.vklab.lab.LineDiffChecks
```

## 验证范围

0.15.0 在开启飞行模式的 Android 16 x86_64 专用模拟器上，通过 30 个示例和一个嵌套目录工程的应用内编译与运行检查。星环在模拟器上验证平面渲染、两个 VR 开关、摇杆和模拟关节。OpenXR 能力页验证了无运行时的提示及报告复制。头显上的设备报告、真实双目输出与手部追踪需要在支持相应功能且已授权的头显上单独验证。0.10.10 的四种外部 AI 分享格式通过独立接收应用核对，未调用真实 AI 客户端。

0.16.0 在 Android 16 x86_64 专用模拟器上从 0.15.1 原位升级，核对了工作区、存档和合成的加密对话记录。竖屏宽度 320dp 和 360dp 下检查了完整标题和底部 AI 控件。使用模拟账号和预设回复验证了手动与自动审批、暂停、继续及手动应用。MCP 测试覆盖后台配对、前台授权及连续三次连接。短暂切换应用保留本次需求，关闭或到期会清除需求和编号。

AI 对话测试使用 Android 16 x86_64 专用模拟器。内置流程用预设指令和内存 HTTPS 模拟模型，调用设备上的真实编译器和运行器。外部操作通过 HTTP、WebSocket 和 MCP 验证。未使用真实 ChatGPT 账号。系统语音识别、朗读、真机和头显仍需单独验证。

可使用 `-e exercise audio` 检查音频资源的 ZIP 和 JSON 往返、试听面板、WAV 采样和 AAudio 写入，以及关卡内与 Studio 的暂停恢复。专用模拟器关闭外放，检查通过音频流实际接受的非零 PCM 样本判断播放状态。

可使用 `-e exercise large` 检查含 24 MiB GLB 测试文件、2K 纹理、超过 1 MiB 源码和 126 个文件的工程保存、AI 局部修改、ZIP 往返与隔离进程读取。`-e exercise large512` 将测试数据块增至 512 MiB，用来验证文件传输和内存映射，不会增加模型的几何复杂度。`-e exercise glb` 检查飞船解析、运行、拖动旋转和无运行时的提示。

下方命令中的 `-e exercise true` 可换成 `-e exercise operator`，验收诊断、修复、截图、并行修改与撤销。使用 `-e exercise chat` 检查合成账号、模拟 HTTPS、实时对话、执行中补充、对话历史与取消。使用 `-e exercise preview` 检查手动预览、后台传输、中断恢复和覆盖确认。使用 `python -B tools/test_operator_device.py` 检查外部操作。后者限定名为 VulkanStudio_API36 的 emulator-5566。其他专项检查有 layout、confirmation、capabilities、editor、window、frames。

以下测试会替换当前编辑内容并运行随包示例，请使用专用的空白测试模拟器，保持内置账号退出。常规验证环境为 1080 × 2280、420 dpi。布局检查还覆盖 900 × 1600、400 dpi，包含横竖屏切换、全屏、文件、控制台、AI 草稿和分享面板。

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
