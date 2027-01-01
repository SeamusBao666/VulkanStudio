# VicoFun

**体验 Vibe Coding 的乐趣**

[完整 APK 构建](docs/BUILD-THREE-DRIVERS.md) · [Agent 驱动与供应商](docs/AGENT-DRIVERS.md) · [许可](LICENSE) · [第三方声明](NOTICE)

`main` 为常规开发分支，`GP` 使用相同的 APK 构建方式，并提供 Android 产物核验工具。内置 Agent 默认使用 ADK。普通直装 APK 保留内置 Codex，个人 ARM64 候选版可另装 [Codex CLI 运行组件](tools/cli_runtime/README.md)。手机无需安装 Termux 或虚拟机。使用云模型需自行配置有权使用的连接。

个人手机直装版在前台空闲时检查本仓库的公开 GitHub Releases，成功后一天内不重复自动检查。也可从右上角「检查更新」手动查询。检查只请求公开版本信息，GitHub 会收到网络地址，应用不附带账号凭据、工程或历史。下载和安装分别由本人选择，Android 负责最终安装授权。只接受同包名、同一签名、版本号递增且架构和摘要匹配的安装包。签名不同的版本请先导出工程和运行文件。Play 构建不包含此更新客户端。

VicoFun 的自有代码和文档在 Seamus Bao 有权授权的范围内采用 [Apache License 2.0](LICENSE)，允许商用、修改和再分发。再分发时请遵守许可第 4 节，保留适用的版权、许可与 [NOTICE](NOTICE)，并标明修改。第三方代码、SDK、工具、素材和商标各归原权利人，雇主所有或权属未明的内容不在本次授权范围内。模型服务与套餐需另行取得相应使用权。

VicoFun（原 Vulkan Studio）沿用原应用 ID 和工程格式。更新时请保留原安装和数据，已有工程名、桌面工程快捷方式和 MCP 配置无需改名。

Google Play 的[构建说明](distribution/play/README.md)单独维护。商店版保留包名和离线工具链，提供 33 个示例。以下常规版说明和构建命令仍适用原有分发渠道。

在 Android 14 及以上设备上编辑、编译和运行 C++17、Vulkan、OpenXR 与 AAudio 工程。**0.19.1** 默认提供 34 个示例，含 3 个使用[公开版 PICO Spatial Pack Native SDK](docs/PICO-SPATIAL.md) 的可编辑空间工程。首次运行会解压 SDK。安装完成后，编译和运行可以离线进行。

VicoFun 提供编译器、SDK、Android 窗口和运行控制。开发者和 AI 都可以从空工程写原生代码，自行管理 Vulkan、OpenXR 和 PICO Spatial 的初始化、渲染循环、输入与资源回收。每个内置示例都提供可编辑的完整工程。

[AI 架构与边界](docs/AI-ARCHITECTURE.md)记录业务能力与授权入口的分工。[内置 Agent 驱动](docs/AGENT-DRIVERS.md)说明如何切换 ADK 与 Codex。个人版 CLI 的授权与测试范围见[能力矩阵](docs/AI-COVERAGE.md#本轮改动的权限与结果核对)。[Web 62 资料与图形示例](docs/WEB-MEDIA.md)说明 PDF、图片、字幕和短片的本地预览、模型支持与离线 Vulkan 验收。

[VicoFun 联网与依赖指南](docs/WEB-RESEARCH.md) 介绍内置 Agent 读取公共网页、检索技术资料以及「工程 → 第三方库」。源码、清单和许可随普通工程 ZIP 保存，可离线编译。常规版和 Play 版均提供这些能力，也可用独立的 `-PwebPreview` 包并装测试。

## 界面语言和桌面快捷方式

- 从右上角「⋮ → 语言 · Language」选择跟随系统、简体中文或 English。默认跟随系统，其他语言回退到英文。通过 [Android 应用语言](https://developer.android.com/guide/topics/resources/app-languages) 同步系统设置。语言切换保留当前代码、撤销历史和运行窗口。项目名、源码、自定义标签、已有对话和日志保留原文。部分 SDK 诊断、设备报告、AI 工具提示和示例内的文字仍使用原语言。
- 在「工程 → 本地工程」点某个已保存工程右侧的「⋮ → 添加到桌面」，由你在系统桌面确认。每个工程有独立图标。仅支持[允许固定快捷方式的桌面](https://developer.android.com/develop/ui/views/launch/shortcuts/creating-shortcuts)。快捷方式在 VicoFun 中打开该工程，不会自动运行代码，也不会生成独立 APK。
- 「工程」和代码区的「保存」都会保存整个工程。手动编译运行和导出 APK 前也会执行同一操作。内置 Agent 在每轮任务开始时先保存，任务中编译运行只用草稿。点文件名查看未保存差异，满意后保存或继续发下一轮，不满意可丢弃或从对话还原。首次保存会创建工程存档，之后更新全部文件和工程设置。即使编译失败，改动也会保留。要保留原版本，请先「另存为」。
- 默认按需编译。关闭 VicoFun 后再打开，工程输入、编译环境和已校验的本机产物都没变时可以直接运行。修改源文件或头文件后按依赖重编，再重新链接。增删或重命名文件可能触发全量编译。每次运行都启动新进程，使用当次输入和窗口设置。右上角「⋮ → 强制重新编译并运行」只对这一次生效。
- 导出 APK 会先保存整个工程，成功后停止本地预览。默认按目标架构复用编译产物，也可勾选「本次导出强制重新编译」。每次都会按当前配置打包、签名和验签。缓存保存在 VicoFun 私有目录，不随工程交付。更新 VicoFun、系统清理缓存或校验失败后会按需重建。
- 「工程 → APK」里的常用权限勾选和自定义权限、元数据、调用限制共用 [apk-manifest.json](docs/APK-EXPORT.md#工程清单)。它只影响导出的独立 APK。签名后可点「预览清单」核对实际打包的组件、权限和元数据。未用到的 VR 或 Spatial 组件配置保留在工程中。独立应用中的 VR 按钮和交互由工程实现。
- 实验功能「工程 → APK」可在本机离线编译、签名并保存当前工程的[独立安装包](docs/APK-EXPORT.md)。可新建或确认覆盖已有 APK。直装版还可直接安装，默认清理临时 APK，取消清理可选新建或覆盖。默认勾选本机架构，可单选 arm64-v8a 或 x86_64，也可两项都选生成一个通用包。升级时请保留原设备上的签名密钥。
- 再次点击当前工程的图标会回到现有编辑器，保留未保存修改。点击另一个工程的图标时，如果当前草稿有未保存的修改，可选「保存并继续」「不保存，继续」或「取消」。取消保留当前草稿。继续切换只保留一份临时备份，重要版本请先保存。删除存档会使对应图标失效，即使之后创建同名工程也不会打开它。

## 终端和程序输出

在「代码」页点控制台 `>_ ▾`，选「终端」。在最后一行提示符处输入命令，按回车执行。点同一菜单里的「程序输出」可回到编译和运行日志。两边分别保留滚动位置，切换时保留工程命令草稿。程序的标准输入与终端分开。

- 输入 `help` 或 `git help` 查用法。用 `pwd`、`ls`、`cd` 浏览当前草稿，`cat main.cpp` 读源码，`open main.cpp` 回到编辑器。根目录 `/` 代表当前工程。路径有空格时请加引号。二进制文件只显示大小。
- `status` 查看工程状态，`save` 保存整个工程，`build` 只编译，`run` 走平时的运行确认流程，`stop` 停止任务。编译和运行会先保存工程，再切到程序输出。
- 在终端输入 `tree` 查看目录树，`grep return` 跨文件查找，`head -n 5 main.cpp` 查看开头，`tail` 查看结尾，`wc` 统计文本，`diff` 比较两个文件。可用 `tree | grep cpp | wc -l` 或 `cat main.cpp | sort | uniq | head` 组合只读操作。直接读取当前草稿。
- ↑ ↓ 回看常用工程命令，`clear` 清屏，`exit` 回到程序输出。退出、离开代码页、切换工程或退到后台时清空会话。
- 本人可在终端输入 `sh` 启动 Android 自带的交互式命令解释器。查看[终端模式和临时文件说明](docs/GIT.md#终端与工程工具)。

## Git 版本管理

打开右上角「⋮ → Git · 版本管理」。从空白工程开始时，点「初始化仓库」，勾选 `main.cpp` 和需要的文件，再填提交说明、作者和邮箱。点文件名可看差异或恢复单个文件。保存和运行都不会自动提交或推送。

也可以在控制台按顺序输入 `git init`、`git add main.cpp`、`git diff --staged`、`git commit -m "首次提交"`，按提示确认。勾选仅在当前命令行会话内有效。详见[可用的 Git 命令](docs/GIT.md#用命令行操作)。

也可在「本地提交身份」先填作者和邮箱，再请获授权的 Agent「初始化本地仓库，检查差异，只提交 main.cpp，不要联网」。初次配置身份及远端同步仍由本人操作。

「分支」可以新建和切换本地分支。「历史」能把旧版本恢复为草稿。「远程」提供 HTTPS 克隆、快进拉取和普通推送。也可在首次打开 Git 时直接克隆到新工程。仓库根目录需要 `main.cpp`。详见 [Git 使用说明与限制](docs/GIT.md)。

## 升级与 AI 对话

**VicoFun 0.19.1** 沿用常规包名 `dev.vklab.lab`，常规构建版本码 72，Play 构建版本码 73。覆盖安装前核对包名、签名和版本码。请勿先卸载或清除应用数据。若签名不一致，请保留原应用，先导出工程。

独立实验版 `dev.vklab.lab.operator` 仍可并排使用。要带回实验版工程，请在实验版「工程 → 分享」导出 ZIP，再用常规版打开，核对后另存。两个应用的登录和对话记录各自独立。

「工程」「示例」「代码」「AI」共用一个 Vulkan 视口。竖屏时视口在上方，宽度占满可用区域。底部导航的图标与文字并排，高度从 58 dp 减至 48 dp，节省的空间留给工作区。顶部标题靠左，播放控件和间距随窗口宽度调整。横屏有足够宽度时视口在左侧，工程信息移到顶栏。切页不会重建运行中的画面，也会保留收起状态。可点「收起」或「展开」，也可以直接告诉 AI「收起视口」或「展开视口」。

从桌面打开应用即进入「AI」。配置所选模型的连接后，输入或口述目标，点「发送」并允许执行。例如「把盒子改成渐变色，运行并检查画面」。执行期间可以在同一输入框追问「现在改到哪了？」或补充「再快一倍，别改背景」。也可以随时去看代码、改文件、操作预览。输入框左下角会显示进度，输入为空时点右下角的停止键即可结束任务。

「AI」顶部是「内置 AI」「外置 AI」「分享导入」「通用设置」「权限」。选择内置 AI 时，最右侧还有自动播报开关。分享导入可直接打开。外置 AI 下有 MCP 和 AppFunctions。三种外部使用方式均无需登录 ChatGPT。

| 入口 | 用法 |
| --- | --- |
| 内置 AI | 用「Agent」编辑和运行工程，或用「对话」生成回复，审阅后手动应用。 |
| 分享导入 | 自选文字、工程、日志或截图，分享给外部 AI 后手动导入回复。 |
| MCP | 选「手机内其他 Agent」「局域网连电脑」「ADB 连接」或「局域网连另一部手机」。每次只配对一个客户端。连接状态、写下需求、清空当前需求、授权与关闭均在 MCP 页。 |
| AppFunctions | 系统助手和获平台授权的第三方 Agent 可申请读取工程信息、局部修改和操作 VicoFun 界面。 |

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

## 相机、麦克风和文件权限

文件导入、另存和目录选择继续使用 [Android 系统文件选择器](https://developer.android.com/training/data-storage/shared/documents-files)。无需读取整个存储空间。编辑器的语音输入调用系统识别界面，播放声音不需要录音权限。

直接采集时可包含 [studio_permissions.hpp](app/src/main/assets/toolchain/studio_permissions.hpp)。手动运行的图形工程可在 VicoFun 位于前台时[按需申请权限](https://developer.android.com/training/permissions/requesting)。例如在用户点击工程中的录音按钮时调用一次下面的函数。

~~~cpp
#include <studio_permissions.hpp>

int begin_recording_request() {
    return studio::request_permission(studio::permission::microphone);
}
~~~

返回 0 表示 Android 已授权。返回 `EINPROGRESS` 时继续绘制，在后续帧调用 `studio::check_permission(studio::permission::microphone)` 查询。使用 `studio::permission::camera` 可查询或申请相机权限。授权后仍要检查设备和实际打开结果，可直接使用 `<aaudio/AAudio.h>` 和 `<camera/NdkCameraManager.h>`。同一轮运行每项最多发起一次系统申请。未获授权返回 `EACCES`，其他请求尚未完成时可能返回 `EBUSY`。回到前台时应重新查询，权限可能被撤销。

Android 授权由应用共享。已授予的相机、麦克风权限也可能被其他使用同一应用身份的图形、VR 和空间工程使用，请只运行可信代码。可在 Android 应用设置中撤销。自动运行调用申请接口返回 `EPERM`，隔离控制台查询或申请均返回 `ENOTSUP`。编辑器不会在启动时申请这些权限，系统授权只能由用户完成。

## C++ 文件输入输出

- 在控制台点「文件输入输出」（窄屏显示「文件 I/O」），或从文件栏「⋯ → 文件输入输出」进入。导入的文件和整目录会保留原始字节和相对路径，用户手动运行时确认读取副本。运行结束后点「输出」，可以保存或分享单个文件、整目录或 ZIP。同名工程共用本机记录，输入输出和工程附件分开管理。
- 点「在系统文件管理中打开」并选择输入或某次输出，可只读浏览该目录。保存到手机后可尝试「定位上次保存的位置」。系统组件对跳转的支持因设备和存储位置而异。
- 在空白 C++ 工程里包含 `<studio_files.hpp>`。手动运行的控制台可以用 `studio::files::pick_file("image/*")` 选图，写入 `output()` 后调用 `save_file(path)` 让用户选择另存位置。Vulkan 可以在工程自己的按钮事件里发出 `request_save(path)`，逐帧查询结果。AI 运行时输入为空，选文件和另存请求会被拒绝。详见[文件接口和最小示例](docs/RUNTIME-FILES.md)及[媒体测试工程](samples/runtime)。

## glTF · 生成热气球

公开版示例前七项依次为曙光号、PICO Spatial 平面交互、漫画爆破、超级玛丽、生成热气球、第一个三角形和 Hello World。「#glTF」可以筛选热气球和曙光号。升级保留已编辑的示例副本。

新建 C++ 工程，包含 `<tiny_gltf_v3.h>` 即可使用 [TinyGLTF 3.0.1](https://github.com/syoyo/tinygltf/tree/v3.0.1)。构建 VicoFun 时使用 NDK 将[上游源码](native/TinyGLTF)分别编译成 arm64-v8a 和 x86_64 的静态库，端侧按需链接。无需定义实现宏，无需图形窗口或 PICO 设备。许可见 [TinyGLTF.txt](licenses/TinyGLTF.txt)。

- [热气球](native/OnDevice/gltf/main.cpp) 在运行时用[几何代码](native/OnDevice/gltf/balloon.hpp)生成气囊、吊索和吊篮。[模型读写](native/OnDevice/gltf/model.hpp)用 TinyGLTF 写出 `Balloon.glb`、自包含的 `Balloon.gltf` 和引用 `scene/data/mesh.bin` 的 `scene/Balloon.gltf`，再逐份读回校验。Vulkan 只上传从磁盘 GLB 解析的顶点。示例没有预制网格。
- 拖动热气球旋转，点视口下方的 GLB 或 glTF 按钮选择保存位置。取消仍保留输出。若只需要控制台，在空白工程里复制这两个头文件，包含 `"model.hpp"`，在 `int main()` 里调用 `balloon::build();` 即可。
- 导入自包含模型后可在工程里包含 `"studio_assets.hpp"`，将资源数组和 `sizeof` 传给 SDK。外部资源可由工程实现 `tg3_fs_callbacks` 解析相对引用。此构建使用默认的内存和回调接口，不自动读取本机文件夹或解码纹理。
- 内置 Agent 和获操作授权的 MCP 可用 `sdk_search`、`sdk_read` 查阅 `tiny_gltf_v3.h`。Android 测试参数 `-e exercise gltf-sdk` 会实际编译运行热气球的控制台版本并检查飞船网格。

## 曙光号 · GLB 飞船

首次安装默认打开示例列表第一项「曙光号 · GLB 飞船」的副本。已有工作区继续恢复上次的草稿。点「运行」后，在手机上拖动飞船可旋转观察，松手后继续缓慢自转。在支持 OpenXR 的头显里点 VR，左右眼会按各自的视角和位置绘制同一个模型。平面窗口会切换为移动摇杆。

头显启用手部追踪后，任一只手的拇指和食指捏合即可旋转飞船，无需先选中。指尖变金色时，飞船周围显示红、绿、蓝三条轴环。左右移动手改变朝向，上下移动改变俯仰。松手后轴环消失，飞船保留当前角度。[pinch.hpp](native/OnDevice/glb/pinch.hpp) 复用 [hands.hpp](native/OnDevice/openxr/hands.hpp) 的捏合状态，两眼共用每帧一次的手势更新。

![飞船的 Android Vulkan 平面预览](app/src/main/res/drawable-nodpi/glb_preview.png)

[模型文件](native/OnDevice/glb/assets/dawn.glb) 由 [dawn_glb.py](tools/dawn_glb.py) 生成。示例用 [glb.hpp](native/OnDevice/glb/glb.hpp) 调用 TinyGLTF 解析 GLB，读取首个网格的第一组三角形，使用 float VEC3 的位置、法线和顶点色，以及 16 或 32 位无符号索引。节点变换需烘焙进模型，示例未实现动画、压缩网格和材质贴图。[mesh.hpp](native/OnDevice/glb/mesh.hpp) 创建顶点与索引缓冲、深度附件并调用 `vkCmdDrawIndexed`。构建 APK 时复用[星环的窗口与 OpenXR 源码](native/OnDevice/openxr)，打开示例后得到可独立编辑、导出和运行的完整工程。

文件管理器可导入、替换、重命名和查看 GLB 文件信息。模型解析和渲染完全由示例源码实现。PNG 和 JPEG 文件信息中保留图片预览，缩略图按显示尺寸采样。

## 轰！· 漫画爆破

从「示例」打开 [轰！· 漫画爆破](native/OnDevice/comic) 并运行。点击引爆粒子，长按慢放，拖动旋转视角。爆炸的时间轴、网格、着色器和纹理都在工程里，手机与头显的平面窗口均可运行。

## 在 PICO 上开发空间容器

打开「示例 → PICO Spatial」。控制台示例以普通 `int main()` 创建飞船 Volume，约 3 秒后动态打开带星球的 Stage。运行前在「输入」填 `volume` 可只看飞船，填 `two` 可同时打开两个独立 Volume。平面交互示例使用 Vulkan 2D 滑块控制飞船。混合渲染示例点「VR」后同时运行平面摇杆、OpenXR 双目场景和飞船 Volume。后两个示例均只使用 Volume。三个示例都监听系统返回的实际尺寸，按容器 ID 将模型的旋转中心放到对应 Volume 的半深处。Stage 仍使用独立坐标。

开发者或 AI 可以从空工程调用 `studio::spatial_context()`，直接使用 Spatial Pack 的 C++ API。VicoFun 提供 [JNI 上下文](app/src/main/assets/toolchain/studio_spatial.hpp) 和 [透明 Activity](app/src/main/java/dev/vklab/lab/SpatialContainerActivity.java)。初始化、帧循环、实体和资源管理都在工程中。详见[使用说明与真机验证](docs/PICO-SPATIAL.md)。

## 在头显上开发 OpenXR

在手机上打开「示例 → #OpenXR → 星环立方体」，点「运行」可预览平面场景。工具栏、全屏和运行画面中都能看到 VR 入口。没有检测到系统 OpenXR 运行时入口时，点 VR 会在状态和日志中说明原因。平面预览继续运行，可从「⋮ → OpenXR 兼容性」查看设备支持情况。

在支持 OpenXR 的头显上，「运行」编译并启动工程。顶部播放／暂停按钮右侧的「VR」用来开关专用 Activity。灰色表示未进入，紫色亮点表示窗口已就绪。VR 期间按钮边光静止，减少编辑器重绘。再次点击或按返回关闭 VR。帧率、全屏和收起属于平面预览窗口，进入全屏后也可使用浮动的 VR 按钮。程序启动后才能进入 VR。空闲、编译或等待启动时，工具栏和全屏预览的 VR 按钮均置灰。工程没有 VR 回调时，窗口不会提交 OpenXR 帧。进出窗口不会触发编译、切换工程、暂停或重新启动主循环。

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
- 工程暂停时，VicoFun 在项目代码的检查点暂停执行。关闭窗口时允许 VR 回调完成清理。暂停期间开窗会等到继续运行才派发进入事件。手动停止、程序正常结束或异常终止时，VicoFun 会退出本次运行打开的 VR 窗口，包括工程主动进入的窗口。重新运行时应获取新的 Activity 实例。
- 只有回调的工程也可点「运行」先加载。未使用空间上下文的普通控制台 `main()` 使用隔离进程。图形和空间进程与应用共享 UID，能访问文件和网络，只运行可信工程。未发现标准 OpenXR Broker 或服务时，双模式工程仍可平面运行。仅有 VR 回调的工程可以编译，运行时会提示需要头显。

### 星环立方体

打开「星环立方体」时，视窗先显示随包示例的平面渲染截图。点「运行」后可与场景交互。截图仅用于内容与随包示例一致的工程，不加入工程文件。已保存的副本保留原代码，升级应用不会替换副本。可从画面右上角的头显按钮进入，用顶部 VR 按钮退出，也可以反过来。两个按钮在窗口打开时都会变成紫色。

- 在 2D 画面拖动橙色摇杆，沿头部朝向在水平面上平移，松手停止。可在 [settings.hpp](native/OnDevice/openxr/settings.hpp) 修改速度。窗口能否同时显示和接收触摸取决于头显系统。
- [hands.hpp](native/OnDevice/openxr/hands.hpp) 按需启用标准 `XR_EXT_hand_tracking`，仅绘制有效关节。左手青绿，右手紫色，拇指和食指捏合会显示金色。追踪不可用时保留双目和摇杆。
- VicoFun 同时声明 [Android XR](https://developer.android.com/develop/xr/permissions) 的 `android.permission.HAND_TRACKING` 和 [PICO](https://developer.picoxr.com/zh/document/spatial-sdk/hand-tracking/) 的 `com.picovr.permission.HAND_TRACKING`。声明本身不会授予权限。[导出 APK](docs/APK-EXPORT.md#vr-窗口和权限) 时可勾选手部追踪。独立应用单独授权。工程可用 `studio_permissions.hpp` 查询 `studio::permission::android_hand_tracking` 和 `studio::permission::pico_hand_tracking`，按需在平面前台由用户操作触发申请，也可通过 VR Activity 的 JNI 接口查询和申请。设备的 XR 运行时也可能在启用追踪时提示授权。系统是否提供手部数据取决于设备能力、授权和当前追踪状态。检查 `xrLocateHandJointsEXT` 的返回值及 `isActive`，再检查各关节的位置有效位。
- [进入回调](native/OnDevice/openxr/main.cpp) 调用工程自己的 [xr_device.hpp](native/OnDevice/openxr/xr_device.hpp) 初始化 Khronos Loader。工程直接调用 `xrEndFrame`，可在 [exit_panel.hpp](native/OnDevice/openxr/exit_panel.hpp) 修改低头退出层。低头约 20° 对准按钮 1.5 秒可退出，移开取消。其他工程不会自动插入图层。旧工程若显式包含 `studio_xr.hpp` 仍可初始化 Loader，旧的面板参数不再改变帧提交，可使用 VR 按钮或返回键退出。
- [示例](native/OnDevice/openxr/xr_device.hpp) 使用 `XR_KHR_android_create_instance` 和 `XR_KHR_vulkan_enable2` 创建实例、Vulkan 设备与会话。`XR_SESSION_STATE_STOPPING` 也可能来自短暂的焦点切换。示例调用 `xrEndSession` 后保留窗口并继续轮询，在 `READY` 恢复绘制。OpenXR 的 `xrRequestExitSession()` 请求结束会话，VicoFun 的 `host->request_exit()` 请求关闭本次 VR 窗口。

### 真机日志

`adb -s <序列号> logcat -s VS` 可同时查看编辑器和运行进程。标签 `[C]` 表示编译，`[O]` 表示标准输出，`[E]` 表示标准错误流，`[S]` 表示运行状态，`[XR]` 表示 VR 窗口状态。输出流只能说明消息来源。排查时结合 API 返回值、帧计数与生命周期，分别验证工程源码、VicoFun 框架和系统运行时。不要向控制台写入密钥或令牌。

### 构建与复核

Gradle 从 Maven Central 获取 Khronos `org.khronos.openxr:openxr_loader_for_android:1.1.65`，校验 AAR 摘要后将官方头文件打入端侧 SDK。离线构建也可用 `-PopenxrAar=本地AAR绝对路径`。参见 [OpenXR 许可](licenses/OpenXR.txt) 和 [Khronos hello_xr](https://github.com/KhronosGroup/OpenXR-SDK-Source/tree/release-1.1.65/src/tests/hello_xr)。

手机和头显安装同一个 `dev.vklab.lab` APK。用 `gradlew.bat :app:assembleDebug` 构建，启动时自动检测 OpenXR。

正常关闭 VR 窗口时，`[XR]` 日志输出窗口存续时长 `windowMs`，以及这段时间内编辑器和图形进程各自累计的 CPU 毫秒数 `editorCpuMs`、`graphicsCpuMs`。图形进程包含工程代码，多线程累计时间可以超过窗口时长。这里只在窗口开关时采集，头显提交帧率需要结合工程的 `xrEndFrame` 记录判断。

自动化测试仅在未登录的测试设备上安装配套的 Android 测试包。执行 `adb -s <序列号> shell am instrument -w -e exercise vr-events dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks` 检查空窗口、无 OpenXR 回调与主循环计数。在 Android 模拟器上用 `xr-sdk` 检查手部权限声明、从空工程直接链接标准 OpenXR、仅包含头文件及旧工程兼容性，用 `vr-switch` 检查画内与顶部开关交替操作，用 `vr-panel` 检查曙光号摇杆窗口的帧率（单屏手机 AVD 在开发者选项模拟第二屏，附加 `-e xrDisplay <副屏编号>`，使两个窗口同时可见），`vr-playback` 检查暂停、恢复、终止与 JNI 上下文，`vr-rate` 检查 C++ 接收的帧率档位和紧循环暂停，`glb-pinch` 检查飞船捏合、旋转、松手和追踪丢失，`xr-stick` 检查摇杆和模拟关节，`xr-flat` 检查平面显示，`xr-unavailable` 检查无运行时的回退。佩戴头显时用 `xr` 连续进入两次，每次 90 帧，或用 `xr-edit` 修改试验副本的距离后每次运行 24 帧。帧数上限只写入内存里的测试副本。

## 0.9.4 更新

在「AI → 分享导入」点「分享给 AI」可选 `.vkstudio`、`.json`、`.zip`、纯文本或图文，点「导入回复」可粘贴回复或选择文件。详见[外部 AI 创作与回传](#外部-ai-创作与回传)。

## 0.9.3 更新

- 工程按 UTF-8 字节数计算源码容量。粘贴或替换会使工程超出源码容量时，编辑器保留原文并提示。导入时会拒绝重复的文件路径和类型错误的工程字段。
- 「保持登录」补齐了系统认证权限。工程和偏好不参与应用自动备份或设备迁移，换机前请先导出工程。
- 持续绘制的示例在低帧率下仍会推进动画。向其他设备分享这些新版示例时，接收方需要 0.9.3 或更新版本。已有存档保持原样。

## 代码和运行

竖屏时上方是图形视窗，下方是工作区。用底部的「工程」「示例」「代码」「AI」切换页面，切页不打断绘制。

横屏可用宽度达到 560 dp 时，导航移到最左侧，图形视窗和工作区左右并排，工程名和运行按钮合为一行。点「收起」可把视窗空间留给工作区，点「展开」恢复。宽度足够时，工程管理、示例筛选和搜索替换也会分栏。横屏输入时临时隐藏顶栏和导航，收起键盘后自动恢复。窄窗口沿用上下布局。

点右上角「⋮」，选择「Vulkan 兼容性」或「OpenXR 兼容性」。每个入口只查询并显示所选报告，点「复制报告」可复制完整内容。

- Vulkan 页列出 API、驱动、功能支持、队列族、主要上限、内存堆、实例与常用扩展。
- OpenXR 页分别显示系统入口、随包 SDK 和加载器、运行时状态及手部追踪权限。运行时允许查询时，还会列出运行时名称与版本、头显、双目视图、推荐分辨率、追踪和扩展。检测仅创建临时实例，不启动 VR 会话或申请权限。未检测到运行时或未能完成查询时，会说明原因。真实双目显示和追踪仍需运行工程验证。

点当前文件名循环切换「编辑 → 内联对比 → 上下对比 → 编辑」，长按打开文件列表。对比从上次明确保存算起，包含手改和 AI 修改，自动暂存草稿不会改变存档基准。没有存档的文件以本次打开时为准。文件名旁的「AI」和聊天里的「查看修改」展示单轮 AI 快照，保存后仍可查看。

在可信本地工程里点运行会先保存再执行。点控制台的错误摘要打开本次诊断。代码页默认只显示当前文件，打开工程时从 `main.cpp` 开始。点代码栏左侧文件夹图标，从左下方展开目录。点源码文件、空白遮罩或返回键关闭，编辑器占满整行。拖动代码右侧滑块可跳到长文件任意位置，拖动时显示当前行号。点放大镜可在「当前文件」里查找和替换一处，或选「整个工程」查找目录、文件路径和所有文本文件里的内容。搜索不区分大小写，包含还没保存的编辑，跳过二进制内容。点结果可直接定位，右侧还有控制台、撤销、重做和保存。左右箭头分别撤销和重做当前文件的编辑。选择文件夹后点「＋」导入多个文件或新建目录。长按条目可改名、移动或删除。移动资源后需同步更新引用路径和 C++ 资源名。

- PNG/JPEG 可预览。GLB、glTF、BIN、KTX 和 KTX2 可查看路径和大小、替换文件、复制 C++ 资源名，暂不提供三维预览。
- 「运行」编译当前工程，紫色边光表示编译，绿色边光表示正在运行，旁边显示实际运行时长。点「暂停」保留状态，点「继续」恢复，点方形按钮结束当前进程。切后台或收起图形视窗时自动请求暂停，回到前台手动继续。修改代码、切换工程、系统回收进程或失去绘图表面会结束本次执行。
- 点视窗标题栏或全屏左上角的 FPS 按钮，选择 30、60、90、120 FPS 或跟随屏幕刷新率。默认 60，自动记住上次选择。运行中可以直接切换。「平面 FPS」按工程调用 `studio::frame_presented()` 的次数统计，实际屏幕显示帧率可能更低。没有上报的旧工程只显示运行时间。
- 档位只控制平面视窗的目标帧率。进出 VR 保留当前选择，只有手动选择「跟屏」时才跟随 Android 屏幕刷新率。星环和曙光号的平面摇杆也使用所选档位，运行中切换立即生效。编辑器不可见或工程暂停时，停止定时上报。
- OpenXR 由工程调用 `xrWaitFrame` 和 `xrBeginFrame` 控帧。VR 窗口就绪后，普通与全屏模式的平面档位下方都显示 VR 提交速率。纯 VR 工程在运行时间下方显示。两个计数器每秒一起采样，等待采样或工程没有上报时显示「VR — FPS」。平面与双目独立提交，两路实际帧率可能不同。
- 星环与曙光号在 `xrEndFrame` 成功提交双目投影后调用一次 `studio::vr_frame_presented()`，左右眼合计一帧，空层帧不计数。其他工程可包含 `<studio_vr.hpp>` 使用同一接口。计数只用于显示，不会改变渲染节奏。示例控制台还会报告每 300 个有效提交间隔的平均速率。升级应用会保留旧工程的控帧代码。要体验新版示例，请从示例列表重新打开副本。
- 连续绘制的示例会在自己的 C++ 循环中读取目标值。静态三角形在首次显示和窗口尺寸变化时绘制。旧工程不会被改写。自写或已有工程可包含 `studio_input.hpp` 或 `studio_assets.hpp`，每帧读取 `studio::target_fps()` 得到正整数，跟随模式返回屏幕刷新率的近似整数。建议使用单调时钟，按目标间隔累加下一帧的时间，避免逐帧累积睡眠误差。应用不拦截 Vulkan 调用，也不替工程驱动渲染循环。
- 在控制台点「清空日志」，可清除旧输出、诊断和 AI 页的日志勾选。程序继续运行，后续输出从空白控制台开始。即使程序已达到一轮 65,536 个字符的转发上限，清空后也能继续接收新输出。此前已截断的部分不会补发。
- 手动运行采用系统熄屏策略。可见的 AI 任务默认保持屏幕常亮，等待审批或答复时仍然有效。任务结束、停止或应用退到后台时释放，锁屏不会被唤醒。可在「AI → 通用设置」关闭。前台运行不设时限，编译与进程启动仍有超时保护。
- 本机编译使用 Clang `-O2` 和链接时优化。Clang 在循环优化后插入暂停检查点，链接时内联检查逻辑。正常运行时检查共享状态，暂停后用条件变量等待唤醒。外部库、阻塞调用和已提交的 GPU 任务可能继续到返回。程序使用的系统时钟仍会前进，持续运行时请控制帧率。
- 图形程序每次从暂停恢复，`studio::resume_count()` 增加一次。可以在循环开始前记下计数，每帧比较并更新它。计数发生变化时跳过该帧的时间增量，其他帧按实际间隔推进动画。参见[立方体的主循环](native/OnDevice/cube/main.cpp)。

## 工程和示例

- 「＋ 新建」从 Hello World 控制台开始，隐藏图形视窗。需要窗口时可直接打开「示例 → 第一个三角形」的副本，或在当前工程写入图形入口再点「运行」。
- 纯计算使用 `int main()`。运行前可填写标准输入，输出显示在控制台。
- 图形工程定义 `VK_USE_PLATFORM_ANDROID_KHR`，包含 `<android/native_window.h>` 和 `<vulkan/vulkan.h>`，入口为 `extern "C" int studio_main(ANativeWindow* window)`。窗口由宿主管理，只在调用期间借用。工程自行创建、使用并销毁 instance、surface、device、swapchain、pipeline、command buffer 及同步对象。可在 `studio_input.hpp` 或 `studio_assets.hpp` 中使用窗口和输入接口。
- 24 个常规窗口示例中包含三角形、可拖动的纹理立方体、霓虹弹球和 13 个 Vulkan 教学工程。星环立方体和曙光号飞船支持平面窗口与 VR，以及 4 个使用 `main` 的工程，包括 Vulkan 资源读回。
- 示例原件只读。点开就创建可编辑副本，点「保存」后出现在「工程」中。再打开同一示例会从原件开始，自动避开已保存的同名副本。有未保存的修改时，打开其他工程、示例或新建工程会询问。可以取消、保存并继续，或不保存继续。「OpenXR」「Vulkan 教程」「小游戏」「音频」可直接切换。点「OpenXR」筛出星环和飞船示例，点「Vulkan 教程」筛出 13 节系列课，点「小游戏」切换到 5 款 Vulkan 小游戏。
- 在「示例」或已保存的「工程」中，点条目旁的「＋标签」，输入 `work` 并保存。自定义标签可以叠加筛选，只列出同时匹配的条目。点「全部」清空筛选。标签只保存在本机，两个列表分别记住筛选条件。
- 长按标签左右拖动，半透明预览会带着标签文字一起移动。示例和工程共用标签顺序。「全部」固定在最前，默认依次为 OpenXR、PICO Spatial、小游戏、Vulkan 教程、glTF、音频和自定义标签。按住后松开可重命名、删除或进入「调整顺序」。
- 在「工程」顶部输入工程名或标签的一部分，英文不区分大小写。搜索和已选标签同时生效。「本地工程 · 2/110」表示 110 个存档中有 2 个匹配。点「×」清空搜索词，点「全部」清空标签筛选。搜索只查已保存工程的名称和标签，不扫描源码和资源。
- 长按示例行或已保存工程的名称区上下拖动。靠近边缘时列表自动滚动。松手后本机记住顺序，工程编号随即更新，工程名和文件保持不变。新保存的工程排在最前面。长按后原地松手可逐项移动或恢复默认顺序。
- 搜索或筛选时保留工程在完整列表里的编号，拖动只调整匹配项。例如搜到 01、03，互换后清空搜索，原来的 02 仍在第 2 位。
- 点「工程 → 本地工程」中某一行右侧的「⋮」，可以分享或删除该存档。确认删除会一并移除它和标签的关联，保留标签、其他工程和内置示例。删除正在编辑的存档后，编辑内容仍为未保存的草稿，可以再次保存。工程名、文件名和包含改动的文件夹名前的 `*` 表示相对本地存档有变化。点当前工程卡片上的「丢弃」，可直接丢弃尚未保存的示例副本或修改。优先回到同名存档，其次恢复上一个工程，均不可用时打开空白工程。「恢复上一个工程」只保留一份快照。AI 修改或导入后可能是同一工程的旧版本，恢复时会显示名称。请单独保存重要版本。
- 旧版的框架工程可保留、导出源码。要继续运行，请先将旧接口迁移为直接 Vulkan 调用。

## 工程文档和 Skill

在「工程 → Skills」新建或导入一个 `SKILL.md`。在内置 AI 输入框键入 `$` 从工程技能中选择，或用「＋ → Agent 按需匹配」让模型先看已选简介。普通 `.md` 文件和 `AGENTS.md` 也可以在「＋ → Skill 与文档」中选择。导入后默认停用，外置 AI 和分享导入分别选择。详见[工程 Skill 使用说明与示例](docs/PROJECT-SKILLS.md)。

## AI 和工程交换

内置 Agent 和获操作授权的 MCP 客户端可以[查阅当前版本的 SDK 头文件](docs/AI-OPERATOR.md#查阅-sdk-头文件)。例如可以让 AI 先查 Spatial 容器的创建参数，再从空白 C++ 工程写起。查询使用本机安装包里的声明，无需先编译工程。

点「内置 AI ▾」选择提供方。Agent 默认使用 ADK。Koog 驱动已移除，旧版选择 Koog 的用户升级后改用 ADK，保留对话历史和审批选择。ADK 和普通对话均支持 OpenAI API、DeepSeek、Claude、Gemini 和 [GLM 标准 API](docs/AI-OPERATOR.md#glm-标准-api)。普通对话没有工具执行权。具体工具与图片能力取决于模型，参见[供应商兼容性](docs/PROVIDER-COMPATIBILITY.md)。使用 API 可能产生费用。

普通直装版的 Codex 支持兼容的 OpenAI API 和 DeepSeek 连接。ChatGPT 套餐和 API 独立授权与计费。普通版与 Play 版均关闭套餐登录，只有具备相应资格的个人本地实验构建可单独启用。通过「更多选项 → 关于 VicoFun → 许可与源码」离线查看原生组件的许可和源码获取方式。

个人 ARM64 候选版可直接使用 ADK，也可从「内置 AI」选择[本地 4B 模型](tools/local-llama/README.md)，下载或导入权重后离线推理。两者都无需安装 CLI。要使用「Agent · Codex」，请先通过 Android 安装与编辑器同签名的运行组件，再从前台发起任务。组件可独立升级或卸载。卸载会清除组件内的 CLI 会话，编辑器保留工程和已保存的对话历史。

该候选版在 ARM64 真机上运行 Codex CLI 0.180.0，已用 DeepSeek V4 Pro 官方 Responses 验证文字回复和原生 Shell 修改示例工程，编辑器实际编译运行。OpenAI 仅用回放测试协议。尚未验证 ChatGPT 订阅、云端识图或第三方套餐权益。DeepSeek Flash 和 GLM 暂未开放 CLI 接入，仍可在 ADK 中按模型能力使用。

点齿轮只查看当前厂商的设置。每家可保存一把 API Key。支持 ChatGPT 登录的个人构建中，OpenAI 还可同时保留一个订阅账号。由你在「内置 AI → OpenAI」选择接入方式，两边独立授权、计费和保存历史。

在 API 设置中输入密钥，点「登录」并通过 Android 系统验证。需要设备安全锁屏。VicoFun 会在本机加密保存密钥，登录仅完成本机设置，密钥是否有效要看服务商响应。进程重启后需解锁。已登录的密钥在原输入框中遮罩且只读，勾选「显示 API Key」查看，点「复制 Key」才会写入剪贴板。更换前先点「移除 Key」。移除只清当前厂商的凭据，保留工程与历史。详见[提供方设置与限制](docs/AI-OPERATOR.md#其他内置提供方)。

模型按钮显示「模型 · 默认」或具体型号，以及你选定的思考强度。点开可选择模型，厂商支持在线目录时，配置账号后可查询或刷新模型列表。GLM 使用预设或手动输入的模型 ID。查询不发送工程或图片。可用型号取决于账号权限和接口兼容性。查询失败时保留原选择，并标明上次查询结果或预设。

在支持套餐的个人构建中，选 ChatGPT 后点齿轮，可查看账号、用量与额度和对话保存设置。未登录时点发送箭头，阅读用量和数据说明后点「使用 ChatGPT 继续」，直接在系统浏览器完成 OpenAI 授权。账号栏显示经验证的遮罩邮箱，无法取得时显示「已登录」。登录不会发送草稿。核对内容后再发送。等待授权时点停止会关闭本次登录连接。任务中点停止只结束任务，保留登录。

「Agent」和「对话」（Chat）共用消息列表、附件和历史。点「＋」勾选代码、运行日志、文档或 Skill，也能添加多张本机图片、相机预览图和视口截图。Agent 通过工具分页读取需要的代码，Chat 使用本次附上的快照。模式和权限见[操作指南](docs/AI-OPERATOR.md)，维护者可查[四入口对照](docs/AI-COVERAGE.md)与[升级步骤](docs/AI-UPGRADE.md)。

在「内置 AI」页面，点顶部最右侧的扬声器可开关自动播报。默认关闭，应用会记住设置。开启后，对话和 Agent 只自动朗读本次收到的完整答复，跳过执行步骤和日志。点回复下方的扬声器可单独朗读或停止，历史回复也支持重播。

### 权限审批

新安装或没有明确选择记录时，默认使用**自动审批**。只给可信任务授权。可随时在「AI → 权限」切回手动审批。应用保留你明确选择的档位，重启后不会恢复旧任务授权。内置 Agent、MCP 和 AppFunctions 共用这一选择，AI 无法改动。切换档位会撤回旧执行授权，MCP 配对保留。分享导入和对话预览仍需你应用。

- **手动审批**允许查询、导航、填写表单、编辑草稿、调节帧率等连续执行。运行代码、清空文件、删除、覆盖存档、放弃未保存内容或向外分享等操作需要你确认。
- **自动审批**下，内置 Agent 可在已授权范围内按明确要求切换工程、导入固定来源的第三方库、编译、运行和检查结果。外置 AI 仍需单独授权。账号登录、系统权限、ChatGPT 后台同意、扩大数据分享范围和需要本人确认的高风险操作均由你决定。

### Agent

- 点发送即可开始。内置 Agent、获准操作的手机与桌面 MCP、获准使用界面操作的 AppFunctions 均可管理本机全部 VicoFun 工程和标签。切换工程后要先核对新目标。仅读取的连接不能切换工程。执行中点红色停止键结束任务并保留已完成的修改。可继续发送文字和多张图片补充要求。
- 单次授权允许多步操作，按当前账户计费或使用套餐额度。普通提问保留运行中的程序。改源码、重新编译或切换工程可能结束原来的运行。查看工程图片、视口和授权的本次运行图片时，聊天里会出现可放大的图片卡。模型不支持图片时会标明限制。运行输出的披露另行授权。
- 可以新建、打开示例、查找和编辑源码，操作文件与目录、设置输入和帧率，试跑后根据编译诊断及截图继续修改。新任务发送时保存一次工程，Agent 的编译试跑保留草稿。请只授权可信任务，图形代码与 VicoFun 共享文件和网络权限。
- 获授权的内置 Agent、手机和桌面 MCP、AppFunctions 可在运行中的平面视口里用 `tap` 点按、长按或拖动，支持同步双指。可让 AI 尝试「运行游戏，左手按住方向、右手点跳跃，检查画面或日志」。手动触摸优先。详见[试玩示例](docs/AI-OPERATOR.md#视口试玩)。
- 内置 Agent、MCP 和 AppFunctions 不设任务上限。旧版保存的步数、运行次数、时长等设置不再生效。持续使用在线模型可能产生费用，可查看用量、停止任务或撤销授权。详见[用量与执行边界](docs/AI-LIMITS.md)。
- 使用 API Key 的内置 Agent 切到后台后会暂停操作。手动打开另一工程时，按[驱动的工程切换规则](docs/AGENT-DRIVERS.md)处理。人和 AI 共用文件和运行窗口，修改可能冲突。手动改过的文件，AI 需要重读后才能再改。
- 本机默认加密保存成功任务的文字需求、补充、答复、用量和差异预览，以及已有执行进度的中断记录，可在当前提供方设置的「记住对话」中关闭。AI 需要你做决定时会在对话里等候，点选项或输入自己的回答就能继续。「对话历史」按会话分组，可以回看、继续或删除记录。「新对话」会开始一组空白上下文。
### 暂时离开 VicoFun

- 对话和 Agent 共用「AI → 通用设置 → 后台继续任务」。使用 ChatGPT 时，勾选框显示当前账号实际的后台授权。此前没有明确同意或曾关闭的账号，需要本人在这一个勾选框中开启。切换应用或锁屏后可能继续消耗套餐额度。取消勾选即撤回后台传输许可。系统允许时，已启动任务可继续请求模型、读写已授权工程或编译。网页、截图、交互和审批需要前台。服务被终止后先核对进度，不自动重放请求或工具。
- MCP 连接保留，工程访问暂停，执行授权立即撤回。返回后已允许读取的客户端可继续读取，编辑和运行需要由本人断开并重新开启连接、完成认证。客户端可通过原有的 `pairing` 工具查询状态。后台不会自动重放写入。
- 长时间锁屏、网络变化或系统回收进程可能使连接中断。断开后要发新邀请。切后台不会自行退出账号或改变审批档位。持久登录受设备安全锁和系统验证保护，重启后可能需要解锁或重新登录。

### 外部 AI

- 「分享导入」由用户决定发送哪些内容，导入时确认改动。输入框填满「复制文本」下方的可用空间，选择截图后自动让出预览位置，取消选择后恢复。
- MCP 连上后，顶部短暂显示当前工具。进入「外置 AI → MCP」查看最近四条请求、执行状态与耗时。请求内容和回复正文不会出现在记录里。
- 无线 ADB Computer Use 已下架。[内置浏览器](docs/DEVICE-CONTROL.md) 保留。用量、密钥管理和官方 API Key 获取入口在对应厂商的设置里。
- 「MCP」开启后可一键分享或复制完整邀请。已授权 ADB 的电脑可自动取得邀请，无需同一局域网。局域网客户端需验证当次 TLS 证书。本人点「开启 MCP」即授权持有本次邀请并通过认证的唯一客户端按当前审批档位管理本地工程和标签。请只向可信客户端交付邀请。已完成任务或撤回执行后需要重新开启才能再次操作。停止 Vulkan 预览或移除独立的 OpenXR、Spatial 任务会保留编辑器的 MCP 连接。移除编辑器主任务会断开。编辑器退到后台时保留配对并撤回执行。四种邀请生成后 10 分钟内只能首次连接一次。复制、分享、切后台和重建页面不会延长有效期。过期后请重新开启。连上后不限总时长和空闲时间，多轮对话共用连接。断开后请重新开启，分享新邀请。详见[直连指南](docs/AI-OPERATOR.md#直接连接-vicofun-mcp)。
- Android 16 的「AppFunctions」可复制函数标识和参数。读取、修改草稿、编译、运行、查询进度及界面控制等功能按调用方和操作范围检查。单独的编辑不会自动保存或试跑。切换工程或离开前台后需重新确认。跨应用调用受平台权限限制。

### 对话与后台传输

在「内置 AI」切换到「对话」。可以提问、生成完整工程或修改已选快照。点「继续修改」可针对未应用的草稿追问。回复不会自行写入或执行。先核对差异再应用。工作区已变化时，原补丁停止应用，请用新版本重新生成。完整工程可另存，或在核对提示后明确选择载入。

不勾选「当前代码」也能从零生成完整工程，模型会收到开发环境、入口要求、最小示例和预览交付规范。局部修改需要在「＋」里勾选当前代码或预览代码。未选中的内容不会自动作为附件发送。日志可能含输入和出错位置的源码。点「丢弃」可以关闭预览，原工程与已保存的问答保留。以下传输和恢复规则适用于「对话」。

- 每次截取一帧当前视口，画面不含应用菜单。可从文件多选图片或添加相机预览图。按顺序预览、放大和移除。切换工程会移除附件。
- ChatGPT 套餐模式下展开模型选择器可查看套餐状态和管理用量。手选型号失效时会停止提交，请重新选择。主动退出前先停止任务。退出会清除当前账号的本机凭据、对话、选中会话和待恢复回复，保留其他账号的历史、工程与注册记录。旧版多账号记录不会合并或自动删除，应用只使用当前账号。远端撤销未确认时，请在 ChatGPT 设置中断开 VicoFun。详见[登录、用量和权限](docs/AI-OPERATOR.md#本机-chatgpt-接入范围)。
- 「记住对话」默认开启。按厂商与密钥组合或 ChatGPT 授权身份分别保存会话。相同密钥在不同厂商、同一厂商的不同密钥均相互隔离，切回原组合可恢复选中的对话。同一账号可跨工程和驱动继续，切换厂商会清除附件。成功后用 Android Keystore 加密保留本机文字问答，后续请求带入最近问答，按当前请求的剩余容量选取并标明未附的轮数。直接粘到输入框的源码或报错、AI 在文字回复中引用的片段也算问答。「继续提问」默认只带最近问答和本次问题。原始截图、日志、工程文件和生成的补丁不会作为历史附件重发。要基于源码修改，勾选「当前代码」，或点「继续修改」默认附带「预览代码」。取消或失败的轮次不写入历史。
- 点「新对话」从空白上下文开始。「对话历史」可回看、继续、单独删除，或点「清空全部历史 → 确认清空」。关闭「记住对话」后新请求不读取或写入问答，已有历史保留。删除只影响本机记录，已提交的请求无法撤回。外部 AI 分享不含这些历史。
- 发送后，输入框下方用一行显示传输阶段、数据量与耗时。长按状态可查看详情，包括上次收包时间和已收到的回复字符数。保活消息会更新收包时间，不能据此推算完成百分比。只有服务端报告排队或思考时，页面才显示对应状态。允许系统通知后也可从通知查看进度并返回 AI 页。
- 允许后台继续任务且系统接受前台服务时，使用 API Key 的对话可在切换应用或熄屏后继续传输。服务仍在运行时，重开 AI 页可继续查看进度、取消或查看结果。发送前检测到离线会等待网络恢复。提交后即使网络状态变化也会等待原连接，不自动重发。
- 「记住对话」开启时，本机加密暂存提问和最近的传输状态。进程中断后，用同一账号重新进入 AI 页可查看最后记录，在原工程且输入框为空时可恢复提问。重发前请重新核对附件。收到完整回复后，暂存内容替换为未读回复和工程预览，读取后清除暂存。回复不会自动应用。
- 生成不设总时长。建连超时 30 秒，模型目录读取超时 60 秒，推理连接连续 15 分钟没有读到数据会报超时。登录授权有单独时限。断网、服务端失败、系统休眠限网、强行停止或进程回收可能中断传输。当前 [ChatGPT 登录通道](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) 不支持按任务 ID 查询已断开的生成请求。再次发送会创建新请求。
- 从运行画面转到内置 AI 时，可以先截取画面，然后点「停止并发送」。已选图片会保留。响应按实际内容解析，兼容流式事件和完整的 Responses JSON，缺失完成标记的回复不会作为代码使用。出现异常时可查看 HTTP 状态和简化请求 ID。不会自动重复提交。

### 外部 AI 创作与回传

从「工程 → 分享」可以直接分享或保存工程。完整工程文件包含源码、目录、资源、文档和全部 Skill。给旧版本使用时可以选「兼容导出 · 不含文档和 Skill」。「AI → 分享导入」用于准备 AI 创作包、复制或分享需求和导入 AI 回复。

| 后缀 | 工程文件 | 勾选「当前工程」的 AI 创作包 |
| --- | --- | --- |
| `.vkstudio` | 完整工程 JSON，图片、音频和模型使用 Base64 | 工程放在 `project` 字段，其他字段记录本次需求、说明和所选附件 |
| `.json` | 与同一入口的 `.vkstudio` 内容一致 | 与同一入口的 `.vkstudio` 内容一致，便于只识别 JSON 的应用接收 |
| `.zip` | 根目录为工程，含 `project.json` 清单及各个文件 | `project/` 内为工程，需求与说明等放在外层。图片、音频和模型保持原始字节 |

两个导入入口共用同一套检查。导回含工程的 AI 创作包时，仅提取工程文件，忽略需求和诊断附件。没有附工程的创作包不能还原工程。

1. 在「AI → 分享导入」填写需求。续写时勾选「当前工程」，附上当前工程的源码、目录和运行资源。文档及 Skill 请另点「Skills」勾选。也可从「工程 → 分享 → 制作 AI 创作包，附上需求」进入并预选工程。参考图和日志单独选择。
2. 点「分享给 AI」检查将要发出的内容，按格式查看可接收的应用。只有一个候选时，面板会先显示名称，确认分享后系统可能直接打开它。实际可选对象由系统决定。应用没有注册所选格式时，可以换格式、复制文本或保存文件后上传。
3. 分享含音频、模型或大贴图的工程，优先选 `.zip`。请对方解压并阅读 README 和交付说明。若对方只接收 JSON 附件，可选择 `.json`。接收应用无法获取引导语时，可以点「复制引导语」后粘贴到对话中。
4. 「复制文本」不附图。选图文可发送多张参考图。接收应用可能忽略文字或只接收一张，请核对数量，必要时保存 ZIP 手动上传。参考图不会自动成为工程资源。文字超过 29 万字符时提示改用文件。分享内容不含内置对话历史。
5. 将返回文件从外部应用分享到 VicoFun，也可在「分享导入 → 导入回复」点「选择回复文件」或「粘贴回复」。文字回复带说明时可以识别单个完整代码块。若有多段，请只复制所需的完整代码块。核对修改预览，确认后手动运行。「工程 → 恢复上一个工程」可切回导入前的版本。载入不会覆盖已保存的同名存档。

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

所有工程共用 `mode: "cpp"`。文件路径相对工程根目录，用 / 分隔，最多 32 层目录，每段 64 字符，总路径 200 字符。可用 `folders` 数组保存空目录。工程必须包含 `main.cpp`。文件数、目录数和 UTF-8 文本总量按 Android 分配给 VicoFun 的堆上限计算。在「⋮ → 关于 VicoFun」查看本机预算。例如堆上限 192 MiB 时可容纳 24,576 个文件、24,576 个目录和 24 MiB 文本。可用存储、编译和编辑所需的内存也会影响实际容量。大工程用 ZIP 导入导出，旧版 JSON 仍有 28 MiB 的传输限制。`.vert`、`.frag`、`.comp` 由 shaderc 编译。完整格式见 [SharePrompt.java](app/src/main/java/dev/vklab/lab/SharePrompt.java)。

- ZIP 以原始字节保存 PNG、JPEG、GLB、glTF、BIN、KTX、KTX2 和音频文件。模型和图片取消固定文件大小及像素上限，ZIP 也取消原有 12 MiB 限制。导入时按可用空间动态计算预算，按 64 MiB 和可用空间的 10% 两者中的较大值预留余量。运行前还需为编译产物和解码后的 RGBA8 纹理留出空间。内存、图形驱动、GPU 和存储容量仍会限制实际规模。
- 本机工作区、历史工作区和存档采用内容摘要索引。重复内容共享同一份文件，自动保存只写入新内容和索引。旧版内嵌 JSON 存档在下次保存时转换。间隔一天以上的未引用文件会在后续启动时回收，有未读的本地 AI 回复时暂缓回收。
- 包含 `studio_assets.hpp` 后，可用 `studio::assets_box_glb` 和 `sizeof(studio::assets_box_glb)` 读取 `assets/box.glb`。小资源可直接嵌入程序，较大的资源单独打包并由运行进程只读映射，PNG 和 JPEG 按条带解码成 RGBA8。音频、模型和压缩纹理的解析由工程完成。
- `.vkstudio` 和 `.json` 的导入上限为 28 MiB。较大的工程使用流式 `.zip`。内置 AI 可以按需列出工程文件、分页读取文本和查看资源信息。外部 AI 的 JSON 附件采用流式 Base64，完整工程优先分享 ZIP。

## 窗口与多指输入

在平面工程里包含 [`studio_input.hpp`](app/src/main/assets/toolchain/studio_input.hpp) 或生成的 `studio_assets.hpp`。可以完全忽略输入。键盘弹出时，VicoFun 将现有渲染面等比缩放、居中显示，留边不接收触摸。收起键盘后重新按可用空间布局。暂停期间的最后一帧也等比显示。旋转、全屏和分屏调整时，运行中的工程可以自行选择布局、镜头和手势。

### 工程的启动窗口

在「工程 → 窗口」设置平面窗口方向、显示方式、是否避开屏幕挖孔和保持常亮。默认跟随系统、普通窗口、避开挖孔、独立 APK 运行时常亮。工程的常亮选项只控制独立应用。编辑器的常亮由 AI 任务设置单独控制。方向可选跟随系统、传感器旋转、横屏、竖屏或锁定当前方向。普通窗口避开系统栏，边到边保留系统栏并允许内容延伸到下方，沉浸全屏请求隐藏系统栏。保存工程时保留这些设置，下一次预览或导出 APK 时使用。打开工程不会旋转编辑器。

从空白 `main.cpp` 开始时，按需包含 [`studio_window.hpp`](app/src/main/assets/toolchain/studio_window.hpp)。在 `studio_main` 内可以单独查询或请求任意一项。例如用户选择横屏后，可以发出一次请求。

```cpp
auto state = studio::window_state();
if (state.can_orient) {
    auto result = studio::set_orientation(studio::Orientation::Landscape);
    // Queued 表示已排队。后续按 window_info() 的实际尺寸处理。
}
```

- `window_state()` 提供宿主能力、当前请求值和系统栏可见性。收到系统边距后 `insets_known` 为真。可用 `set_display_mode`、`set_fullscreen`、`avoid_cutout`、`keep_screen_on` 动态调整。结果为 `Queued`、`Unavailable` 或 `Invalid`。同一项请求可能合并，切到后台或结束后可能失效。系统和多窗口模式可能限制方向或全屏。
- 运行时请求仅影响本次平面窗口，停止后恢复编辑器。用户手动退出全屏预览后，本次运行不能再主动打开，除非用户重新进入全屏。普通 `int main()` 控制台继续隔离，单独的 OpenXR 和 Spatial 入口无平面窗口。窗口设置不修改眼图、相机、画布比例、触控命中区或用户源码。

### 如何适配窗口

每帧读一次 `auto w = studio::window_info();`。同一快照内的尺寸均为像素，原点在左上。旧工程可继续用 `studio::window_size()`。

| 字段 | 含义 |
| --- | --- |
| `width, height` | 渲染目标尺寸，与 `window_size()` 含义一致。 |
| `view_left, view_top, view_width, view_height` | 图像在 Android 应用窗口内的显示矩形，可能因键盘或暂停缩放。 |
| `window_width, window_height` | 整个应用窗口。判断视窗宽高比用目标尺寸，判断应用横竖排版用窗口尺寸。 |
| `rotation, density_dpi` | Android 显示器相对自然方向的旋转角，取 0、90、180、270 度。每 dp 的像素数为 `density_dpi / 160.f`。 |
| `safe_insets, ime_insets` | 相对应用窗口四边的可见系统栏与异形屏避让量、输入法遮挡量。两者分别提供 `left, top, right, bottom`。结合显示矩形判断实际遮挡，已避开的边距无需重复扣除。全屏浮动按钮属于编辑器。 |
| `fullscreen, ime, visible, focused` | VicoFun 的展开预览或独立 APK 的沉浸全屏、输入法显示、视口可见、前台且有窗口焦点。系统栏可见性另查 `window_state()`。 |
| `generation` | 本次运行内状态改变时递增。等尺寸翻转或焦点变化也可能递增。 |

- 等待非零目标，按尺寸变化和 Vulkan 获取、呈现结果处理 `VK_ERROR_OUT_OF_DATE_KHR` 和 `VK_SUBOPTIMAL_KHR`。重建交换链时同步处理深度附件、帧缓冲、投影、视口和裁剪。仅显示比例、焦点等元数据变化时可复用交换链。呈现成功或次优时可调用一次 `studio::frame_presented()`。
- [纹理立方体](native/OnDevice/cube/main.cpp) 在支持时选用 `VK_SURFACE_TRANSFORM_IDENTITY_BIT_KHR`，按当前目标宽高更新投影。自行预旋转需根据 Vulkan 表面能力、`currentTransform` 与 `preTransform` 同步处理渲染和命中坐标，参见 [Android Vulkan 预旋转说明](https://developer.android.com/games/optimize/vulkan-prerotation)。不要把显示旋转角再直接套到已转正的画面或触点上。
- 宿主保留独立图层，管理布局和输入。已有工程若固定了交换链、投影或方向，需要在工程中更新。已保存的示例副本保持原样，可重新打开示例取得新版源码。

### 按顺序读事件

`studio::MotionEvent e;` 配合 `while (studio::poll_motion(e))` 逐条读取。用 `<android/input.h>` 的 `AMOTION_EVENT_ACTION_*` 常量判断 `e.action`。事件队列和快照独立消费。

- `points[0..count)` 保留 Android 指针顺序。用 `action_index` 找到本次按下或抬起的触点，后续按 `id` 追踪，移动时遍历所有点。`x, y` 是渲染区本地像素，系统已反算显示缩放。拖出边界时可为负或超过目标宽高。手势、相机和游戏响应由工程决定。
- 可读取 `time_ms, down_time_ms`（系统启动后的运行时间）、视口代次 `generation`、设备、来源、按键、修饰键、标志、工具类型、压力、接触尺寸、方向、倾角及滚轮轴。包含 Android 派送给视口的历史移动样本、悬停、滚轮和指针按钮。设备支持情况不同。系统拦截的手势、编辑器控件和键盘文字不会转发。
- 收到 `ACTION_CANCEL` 时结束手势。暂停、失焦、坐标系变化或队列溢出（256 个样本）可能用零触点取消事件替换未读输入。先判断取消，再访问指针，等待下一次 `DOWN`。单指被系统取消时还可检查抬起事件上的 `FLAG_CANCELED`。

### 读取快照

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

## 运行与账号

**仅编译和运行可信代码。** 普通控制台程序在隔离进程运行。编译器可读应用文件，使用 Spatial 上下文的程序和图形程序与应用共享 UID，可读写工程并使用网络。手动运行普通本地代码直接开始。外部源码审查和读取私有输入副本合并为一次确认。相同前台工程、源码、标准输入和可核实的输入副本可复用本次确认。更改工程、输入、审批模式或离开前台会撤销。无法完整核实的输入每次都需确认。编译后发现新图形等入口需要额外确认。账号保护失败时停止运行。

在工程页当前名称旁或存档操作菜单重命名。工程 → [第三方库](docs/WEB-RESEARCH.md) 可导入 C17、C++17 源码、头文件及兼容的 Android 动态库。Vulkan、OpenXR、PICO Spatial、glTF / GLB（TinyGLTF）沿用内置能力。普通版与 Review 共用的界面清单、限制和可复跑测试见[验收对照](docs/CONTROL-COVERAGE.md)。

运行前必须能保护账号凭据，否则取消运行。编译后发现需要额外权限的入口时仍会提示。

- 仅限启用套餐登录的个人构建。登录后默认请求一次系统验证以保持登录。未完成时也可在「内置 AI → 齿轮 → ChatGPT 账号 → 保持登录」重试。此后即使试跑过工程，重启时也可点「解锁 ChatGPT」，通过强生物识别或锁屏凭据恢复会话。已过期且无法续期的会话、移除安全锁屏或密钥失效仍需重新登录。锁定时仅清除本机登录不能撤销服务端授权。
- 无法持久保护登录时，第一次运行前，会把登录会话从本机加密记录转到主进程内存，进程结束后要重新登录。未设置安全锁屏时沿用此模式。开启后，Android Keystore 要求每次解封会话密钥时进行系统验证，刷新后的凭据仍以加密形式保存。此措施无法隔离恶意同 UID 代码。登录、模型查询和「对话」传输会要求停止运行或等待。已授权的 Agent 任务可以在程序运行期间继续。

## 在 Windows、Linux 和 macOS 构建

准备 JDK 17 或兼容版本、Python 3.13、Android SDK Platform 36 和 37.0、Build Tools 35.0.0 和 36.0.0、NDK 27.2.12479018 和 CMake 3.22.1。设置 `JAVA_HOME` 和 `ANDROID_HOME`（或 `ANDROID_SDK_ROOT`），将 Python 与 SDK platform-tools 加入 PATH。构建脚本会从当前主机自动选择 NDK 的 Windows、Linux 或 macOS 预编译工具，并统一使用 API 35 头文件。`tools/native_lessons.py`、`tools/prepare_native.py` 与 `tools/build_shaderc.py` 可在三端运行。

工具链的 22 个上游 Debian 原始包已保存在 `prebuilt/toolchain-debs`，`download.py` 会按两个架构的锁文件校验 SHA-256 并离线复制到 `native/Experiment/toolchain/downloads`，不依赖 Termux 仓库线上是否还保留旧版本。对应的第三方许可与 `libiconv`、`zstd` 源码归档保存在 `licenses/` 与 `prebuilt/sources`。

安装[主机依赖](docs/BUILD-THREE-DRIVERS.md)后，从仓库根目录构建完整包。普通直装配置保留 Codex JNI 作为回退构建。首次编译这个原生库需要 Linux x86_64 或 Windows 的 WSL2 Ubuntu 24.04。后续构建自动校验并复用本地产物。只给 ARM64 手机使用时，可按[手机构建说明](docs/BUILD-THREE-DRIVERS.md#arm64-手机包)加 `-PphoneArm64`，另行校验单 ABI 产物。macOS 可使用相同版本、经哈希检查的本地构建缓存，或选择明确不包含 Codex 的 `-PstudioLite`。

个人 ARM64 候选版一起使用 `-PphoneArm64 -Plocal4b -PlocalCodex -PcliProduct`。此配置不打包 Codex JNI，组件不可用时会提示原因。单独构建和核验组件见[运行组件说明](tools/cli_runtime/README.md)。该配置不适用于 Play。

```powershell
.\gradlew.bat :app:assembleDebug
```

```sh
bash gradlew :app:assembleDebug
```

`--generate` 等构建任务会按主机自动调用合适的 Python 可执行文件；如需显式指定，可传 `-Ppython=/path/to/python`。

调试包位于 `app/build/outputs/apk/debug/app-debug.apk`。另可运行 `python -B tools/native_lessons.py --check` 检查教学源码和着色器。安装 Pillow 后可运行 `python -B tools/verify_studio.py apk app/build/outputs/apk/debug/app-debug.apk` 核对应用 ID、桌面与中英名称、两套编译工具、SDK、立方体资源及双 ABI 的 ELF 对齐。请设置 `ANDROID_HOME` 或确保可从 `PATH` 找到 Android SDK 的 AAPT2。安装 Android SDK Sources 后，运行 `python -B tools/test_chatgpt_responses.py` 可离线测试模型列表、指定模型、思考强度、流式回复和错误处理。常规 CI 在 Ubuntu 和 Windows 检查 Lite 包，完整双 ABI 构建另有可选的 native 检查，工作流见 `.github/workflows/ci.yml`。

在 JDK 17 或更新版本中可单独验证文件标签的行差异算法。

```powershell
javac -encoding UTF-8 -d build/diff-checks app/src/main/java/dev/vklab/lab/LineDiff.java tools/LineDiffChecks.java
java -cp build/diff-checks dev.vklab.lab.LineDiffChecks
```

## 验证范围

0.18.0 在 Android 16 x86_64 模拟器通过 `skills` 和 `runtime-library`。用含无效示例源码和着色器的 Skill 验证了编译隔离、控制台预期输出、文档编辑、工程与创作包回读、默认不共享和受控读取。使用合成数据测试了 MCP 消息。未用真实账号、系统文件选择器或获授权的第三方 AppFunctions 客户端联调，未在 ARM 手机或头显验证本次更新。

0.17.7 在普通 Android 16 x86_64 模拟器上运行 `runtime-library`。使用 110 个临时存档验证工程编号、名称与标签搜索、组合筛选、筛选后排序和清空搜索。检查标签拖动预览中的文字、横竖屏软键盘、切换语言后的顺序和未保存草稿保护。未在 PICO 设备上验证。

0.17.6 使用普通 Android 16 x86_64 模拟器验证长按拖动、取消、筛选、横屏、应用语言切换、图形进程存续和快捷方式目标检查。运行 `runtime-library`、`runtime-permissions` 可分别验证界面和普通 C++ 工程。后者检查隔离控制台、无权限状态、自动申请受限和 NDK 相机及音频链接。未代替用户确认固定到桌面或授予相机、麦克风权限，未验证真实采集或 PICO 桌面。

0.17.5 在 Android 16 普通模拟器上检查文件选择、文件管理定位、控制台和 Vulkan 共用模型导出、横竖屏和系统保存取消。验证方法见[文件输入输出](docs/RUNTIME-FILES.md)。

0.17.4 在普通 Android 16 手机模拟器上用 `exercise common-settings` 验证 OpenAI 接入菜单、通用和厂商限制、旧值兼容。四家 API 的目录查询、可选思考强度和请求使用内存 HTTPS 模拟，未提交真实密钥或产生推理费用。

0.17.3 在普通 Android 16 x86_64 手机模拟器上用 `exercise common-settings` 验证 AI 顶栏、设置弹窗、取消保留原值、底栏和横屏切换，并用独立计数器测试默认值、自定义值和不限。测试不授予外部调用权限。另用 `exercise viewport` 从普通 C++ 工程读回单指、双指、取消、暂停与人工接管事件，复测键盘和旋转。用 `exercise spatial-centers` 模拟实际尺寸变化，验证飞船中心和三个示例在无 Spatial 运行时的行为。

0.17.2 在 Android 16 x86_64 手机模拟器上验证触摸小球的普通工程副本和纹理立方体。测试把方向标记分别从 Vulkan 表面和系统合成截图读回，核对 0°、90°、180°、270°、键盘输入与恢复、带键盘旋转、全屏、暂停、切后台再继续和触点位置。另从单文件工程验证头文件和旧接口，并检查多指移动、抬起、取消、同 ID 连点、历史样本、队列溢出、鼠标悬停和滚轮。可在安装测试 APK、启用软键盘的 1080×2400、420 dpi 专用普通手机 AVD 上用 `adb -s <已核对的模拟器序列号> shell am instrument -w -e exercise viewport dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks` 复测。未在真机或头显验证本版改动。

0.15.0 在开启飞行模式的 Android 16 x86_64 专用模拟器上，通过 30 个示例和一个嵌套目录工程的应用内编译与运行检查。星环在模拟器上验证平面渲染、两个 VR 开关、摇杆和模拟关节。OpenXR 能力页验证了无运行时的提示及报告复制。头显上的设备报告、真实双目输出与手部追踪需要在支持相应功能且已授权的头显上单独验证。0.10.10 的四种外部 AI 分享格式通过独立接收应用核对，未调用真实 AI 客户端。

0.16.6 把分享导入放在 AI 页顶部，增加前后台与权限状态反馈。MCP 会话在同一进程内跨界面重建保留，退出后旧邀请失效。

0.16.5 从 0.16.4 原位升级，模拟器上的 115 项工程、资源和偏好文件校验一致，合成加密对话可恢复。新增全局审批、未保存工程切换提示、应用控件操作和按需查询 MCP 参数。

0.16.4 从 0.16.3 原位升级，108 项工作区和存档相关文件校验保持一致。MCP 增加连接状态监测，已验证取消未使用的邀请、客户端退出、新旧邀请与会话标识交叉使用。0.16.7 起首次连接限 10 分钟，已经配对的会话可跨过原截止时间继续使用。

0.16.3 从 0.16.2 原位升级，核对工作区、存档和合成的加密对话。专用模拟器验证四种 MCP 入口、后台配对、读取和执行授权、断开失效，以及分享导入页添加和移除截图时的输入框高度与草稿。两条局域网路径由电脑客户端通过 TLS 1.3 验证，其中一条模拟第二部手机。另在 Android 真机上验证了 ADB 自动配对、读取授权与关闭后拒绝复用。

0.16.2 在 Android 16 x86_64 专用模拟器上从 0.16.1 原位升级，核对了工作区、存档和合成的加密对话记录。实测右上角的运行前确认、两份兼容性报告、工程按钮和 AI 输入框。登录测试拦截浏览器跳转，验证了取消时关闭本机回调连接、保留草稿和重新发起授权。使用模拟账号和预设回复验证了手动与自动审批、中途补充、停止及手动应用。MCP 测试覆盖后台配对、前台授权及连续三次连接。短暂切换应用保留本次需求，关闭或到期会清除需求和编号。

AI 对话测试使用 Android 16 x86_64 专用模拟器。内置流程用预设指令和内存 HTTPS 模拟模型，调用设备上的真实编译器和运行器。外部操作通过 HTTP、WebSocket 和 MCP 验证。未使用真实 ChatGPT 账号。系统语音识别、朗读、真机和头显仍需单独验证。

可使用 `-e exercise audio` 检查音频资源的 ZIP 和 JSON 往返、试听面板、WAV 采样和 AAudio 写入，以及关卡内与 VicoFun 的暂停恢复。专用模拟器关闭外放，检查通过音频流实际接受的非零 PCM 样本判断播放状态。

可使用 `-e exercise large` 检查含 24 MiB GLB 测试文件、2K 纹理、超过 1 MiB 源码和 126 个文件的工程保存、AI 局部修改、ZIP 往返与隔离进程读取。`-e exercise large512` 将测试数据块增至 512 MiB，用来验证文件传输和内存映射，不会增加模型的几何复杂度。`-e exercise glb` 检查飞船解析、运行、拖动旋转和无运行时的提示。

下方命令中的 `-e exercise true` 可换成 `-e exercise operator`，验收诊断、修复、截图、并行修改与撤销。使用[隔离测试包](docs/DRIVER-DEVICE-TESTS.md#隔离服务和模型连接)运行 `-e exercise providers`，检查 API 合成请求、前后台切换和手动预览。套餐登录、停止和前台对话需单独使用[空白模拟器套餐测试包](docs/DRIVER-DEVICE-TESTS.md#隔离服务和模型连接)。使用 `python -B tools/test_operator_device.py` 检查外部操作。后者限定名为 VulkanStudio_API36 的 emulator-5566。其他专项检查有 layout、confirmation、capabilities、editor、window、frames。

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

构建工具使用 Termux 的 Android 版 Clang/LLD 21.1.8-3 与动态库，其 Debian 原始包固定在 `prebuilt/toolchain-debs`，锁文件、清单和 SHA-256 校验保留在 `native/Experiment/toolchain`；SDK 与 shaderc 来自 Android NDK，Skill 元数据使用 SnakeYAML 2.7。项目根许可与第三方通知见 [LICENSE](LICENSE)、[NOTICE](NOTICE) 和 [licenses](licenses)。仓库不包含签名密钥、token 或可安装 APK。
