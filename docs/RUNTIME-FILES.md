# 从空白 C++ 工程读写文件

## 手机上的工作流程

1. 在代码页打开控制台，点「文件输入输出」。也可以打开文件栏，点「⋯ → 文件输入输出」。窄屏控制台显示「文件 I/O」，旁边的「输入」仍用于 stdin。
2. 选择「导入单文件到输入」或「导入整目录到输入」。选择 `素材` 文件夹后，其中的 `数据/表.csv` 位于 `input/素材/数据/表.csv`。按字节复制，不解码图片、转码文本或扁平化目录。空文件和空目录也会保留。导入冲突会拒绝本次选择，可以先移除应用内的旧副本。
3. 手动运行时，若有输入，每次都要确认读取。程序应在返回前关闭文件、检查写入结果并读回校验。
4. 打开「文件输入输出 → 输出」。每次运行单独建目录，按时间倒序排列。可逐层查看名称、大小，保存文件或整目录。保存目录时选父文件夹，VicoFun 会在其中创建新目录。已有同名项目时换个位置。中止、崩溃、返回非零或主进程意外退出时，已有数据可能不完整。检查后再决定是否使用。
5. 显式点分享才会打开系统分享面板。单文件分享只读副本，目录按 ZIP 分享，接收方由用户选择。分享副本使用缓存，链接有效期最多一天。运行输入和历史输出按工程名保存在本机，同名工程共用。从工程管理中改名会一起迁移 Git 和运行目录。目标已存在时拒绝合并。若提示收尾未完成，重新打开应用并核对新名称、草稿和输出，勿自行删除旧目录。删除工程存档不会清理这些副本，可在「文件输入输出」中逐项删除。卸载前先导出需要保留的内容。

系统选择器返回的 `content://` URI 只交给 Android 内容解析器。导入先复制到暂存目录，成功后才发布。保存时按块写入提供方的流，无需目标支持 seek。取消或提供方断开时外部可能留下空文件或部分目录，VicoFun 不会擅自删除目标。选择文件时优先使用本地提供方，不需要全盘权限。

## 在系统文件管理中定位

「文件输入输出 → 在系统文件管理中打开」列出当前工程的输入和每次输出。选定目录后，由 Android 文档提供方只读展示该目录及其子目录。系统无法直接浏览应用私有路径。更换浏览目录、切换工程、开始新运行或关闭编辑器后，旧位置失效。需要长期使用时请另存文件。

同一编辑器会话内，最近一次保存成功的工程会出现「定位上次保存的位置」。VicoFun 将上次的文档 URI 作为系统文件选择器的初始位置，返回时不导入任何文件。设备或文档提供方可能忽略初始位置。系统目录打开方式不可用时会尝试使用选择器，缺失选择器时提示用户。

## 由 AI 检查试跑结果

Agent 和获操作授权的 MCP 可以通过 `execution_status` 核对运行 ID 和退出状态。需要检查输出时，由本人另外确认对本任务最近一次成功运行的访问。`output_list` 列举产物，`output_image` 预览对应图片。自动审批不会跳过该授权。输入目录、手动运行、其他实例、链接和临时文件均不在范围内。用新实例试跑后需重新核对，不能用旧图片证明新版本运行成功。完整原文件仍由本人另存。参见[四入口对照](AI-COVERAGE.md)。

## 程序主动选择和另存

仅用户手动启动并且编辑器在前台时可以弹出 Android 系统选择器。每次操作都由用户选择，程序只接触本次运行的文件副本。AI 发起的试跑仍可写输出和读回自造数据。系统选择器请求返回 `EACCES`，应保留文件供用户在「文件输入输出」中保存。

下面的普通控制台工程能选择一张 PNG，按原始字节复制，再让用户选保存位置。

~~~cpp
#include <studio_files.hpp>
#include <cstdio>
namespace f = studio::files;

int main() try {
    auto src = f::pick_file("image/png");
    if (!src) return src.cancelled() ? 0 : src.error;
    auto bytes = f::read_bytes(src.file);
    auto dst = f::output("copy.png");
    f::write_bytes(dst, bytes.data(), bytes.size());
    auto saved = f::save_file(dst);
    if (!saved) std::puts("本次输出仍可在文件输入输出中找到");
    return saved || saved.cancelled() ? 0 : saved.error;
} catch (const std::exception& e) {
    std::fprintf(stderr, "%s\n", e.what());
    return 1;
}
~~~

| 同步接口 | 逐帧接口 | 行为 |
|---|---|---|
| `pick_file(mime)` | `request_file(mime)` | 选一个文件，MIME 默认 `*/*` |
| `pick_files(mime)` | `request_files(mime)` | 支持多选，返回所选文件组成的目录 |
| `pick_folder()` | `request_folder()` | 选择一个目录，保留名称和层次 |
| `save_file(path)` | `request_save(path)` | 将本次输出文件另存，默认使用源文件名 |
| `save_folder(path)` | `request_save_folder(path)` | 选择父目录，创建同名子目录并保存目录树 |

- 同步接口返回 `document_result`。成功时可在布尔条件中使用，读取结果的 `.file` 是只读副本路径，保存成功时该字段为空。用 `.cancelled()` 区分取消，其他失败检查 `.error` 的 errno 值。选择的文件只在本次运行的 `picked/` 中可用，不改变下次运行的输入。
- 在按键或触摸事件中只发一次异步请求，跨帧保存 `document_request` 对象，每帧检查 `poll()`。它返回真时再调用 `wait()` 获取结果。一次运行仅有一个待处理请求，未取走上次结果时再次提交会得到 `EBUSY`。参考[热气球的触摸和导出](../native/OnDevice/gltf/main.cpp)。
- 保存前关闭来源文件，等待结果期间不要改写或删除。多选遇到重名时整批失败。导入先分块复制到暂存位置，再发布整个选择。停止时取消传输并清理临时副本，外部提供方可能已写入部分数据。没有自动获得下次访问同一位置的权限。
- `read_bytes` 默认最多读取 64 MiB，处理大文件应改用流或文件描述符。

## 最小工程

~~~cpp
#include <studio_files.hpp>
#include <cstdio>
namespace fs = std::filesystem;
namespace f = studio::files;
int main() try {
    size_t count = 0;
    for (const auto& e : fs::recursive_directory_iterator(f::input()))
        if (e.is_regular_file()) ++count;
    auto csv = f::output("reports/count.csv");
    f::write_text(csv, "files\r\n" + std::to_string(count) + "\r\n");
    auto bytes = f::read_bytes(csv);
    std::printf("CSV verified: %zu bytes\n", bytes.size());
    return 0;
} catch (const std::exception& e) {
    std::fprintf(stderr, "%s\n", e.what());
    return 1;
}
~~~

在 [studio_files.hpp](../app/src/main/assets/toolchain/studio_files.hpp) 查看完整接口。适用于 `main`、`studio_main`、OpenXR 回调和 Spatial 入口及其工作线程。进入工程入口后再打开文件，退出前结束工作线程。原有 `"studio_assets.hpp"` 继续提供着色器、已解码图片、音频和模型数组。运行输入不参与资源符号生成。

| 入口 | 用途 |
|---|---|
| `studio::files::input("目录/a.bin")` | 返回只读副本路径。AI 发起的运行得到空目录。 |
| `output("images/a.png")` | 返回本次输出路径。新一轮不会覆盖历史。 |
| `temp("scratch.bin")` | 返回本次临时路径。正常结束和停止后清理。若进程意外退出，下一次冷启动会异步清理可辨认的临时目录、临时选择和空输入目录。清理失败时下次冷启动重试，保留历史输出。 |
| `read_text(path)`、`read_bytes(path)` | 保留原始字节，默认一次最多 64 MiB，可传第二参数调整。 |
| `write_text(path,text)`、`write_bytes(path,ptr,n)` | 自动建父目录并截断本次同名文件。出错抛异常。 |
| `open_fd(path,flags)` | 返回调用者拥有的普通文件描述符，失败返回 -1 并设置 errno。支持 `O_RDONLY`、`O_WRONLY`、`O_RDWR`、`O_CREAT`、`O_EXCL`、`O_TRUNC`、`O_APPEND`。 |

路径是工程链接时识别的虚拟路径。使用 UTF-8 和正斜杠，每段至多 255 字节，最多 32 层，拒绝绝对路径、上级段、链接、反斜杠、冒号及控制字符。输入项数与本次输出和临时区合计新建的项数分别使用同一个上限。该值随应用堆上限调整，可通过「关于 VicoFun」或 `state.projectLimits.runtimeEntries` 查看。剩余空间和系统路径长度也会限制操作。大文件请使用流或 fd，检查短写、空间不足和关闭错误。

支持 `std::ifstream`、`std::ofstream`、`std::fstream`、`fopen(path.c_str(), "rb")`，以及 `directory_iterator`、`recursive_directory_iterator`、`create_directories`、`exists`、`file_size`、`remove` 等。直接用流或 fd 写文件时先创建父目录。目录枚举返回快照，遍历中避免增删。元数据仅保证基本类型与大小。未适配的系统调用、完整 POSIX 目录接口、独立动态库和系统 SDK 不会自动识别虚拟路径。

## SDK 回调和媒体

给 SDK 提供读写回调，或传真实 fd。例如先调用 `int fd = f::open_fd(f::output("clip.mp4"), O_CREAT | O_RDWR | O_TRUNC);`，检查返回值后再交给 `AMediaMuxer_new`。用 `pread`、`pwrite` 做分段操作，或用 `lseek` 定位。按 SDK 契约管理引用和缓冲区，结束封装并释放 muxer 后检查 `close(fd)`。fd 仅在当前进程和本次运行期间有效。使用 fd 不需要把 Android 路径暴露给工程。

- [TinyGLTF 示例](../native/OnDevice/gltf/main.cpp) 写出独立 GLB、自包含 glTF 和外部缓冲区版本。选择保存整个输出，再将该目录导入同名工程，手动授权重跑时应看到 `imported=3`。示例将模型的交错顶点与自己生成的热气球比对。其他模型需改验证条件。选择 GLB 或 glTF 按钮会打开另存窗口，取消后继续预览。
- [CPU 工程](../samples/runtime/cpu.cpp) 改名为 `main.cpp`，加上 `video.hpp` 和 `intra.hpp`。生成单声道 PCM WAV 和移动竖条 MP4。普通隔离进程可能无法访问系统编解码服务。API 36 测试机调用 `AMediaCodec_createEncoderByType` 时系统拒绝 `media.player`，Codec2 随后中止进程。默认示例在 C++ 内写 H.264 I_PCM 帧，用 `AMediaMuxer` 封装。文件较大，适合验证。宏 `TEST_SYSTEM_ENCODER` 只用于复现系统编码器探测。
- [Vulkan 工程](../samples/runtime/gpu.cpp) 改名为 `main.cpp`，加上 `frame.comp`、`picture.hpp` 和 `video.hpp`。工程用计算着色器离屏生成横向亮带，等待同步后读回每帧，用 `AndroidBitmap_compress` 写 PNG，用 MediaCodec 编码 AVC、MediaMuxer 封装 MP4。未向预览窗口绘图。示例假设紧密排列的 320×192 YUV420 输入，其他设备需检查格式、步长和返回值。
- [OpenXR 采集测试](../samples/runtime/stereo.hpp) 由 [RuntimeChecks.stereoProject](../app/src/androidTest/java/dev/vklab/lab/RuntimeChecks.java) 装配到可编辑星环工程的测试副本。申请交换链传输源用途，仅在等待成功至释放前复制各眼，恢复颜色附件布局。成功提交后采样，降采样为左右并排的 320×192，后台编码 24 帧并继续提交。画面只含应用的投影视图，不含系统合成、透视或独立叠加层。

编译器按引用链接 `libjnigraphics`、`libmediandk` 和 `libaaudio`。可查 `android/bitmap.h`、`android/imagedecoder.h`、`media/NdkMediaCodec.h`、`media/NdkMediaMuxer.h`。APK 仅提供 NDK 链接桩，实际能力取决于系统、设备和进程身份。端侧编译目标仍是 NDK API 35，API 34 设备应避开仅在更高版本提供的符号。

## 授权与验证

控制台仍使用隔离进程。宿主校验操作、路径和模式，通过本次运行专用 Binder 按需返回 fd，不把 SAF 授权、目录 fd 或文件内容作为消息传递。图形、OpenXR 和 Spatial 仍是受信任的同 UID 进程，编译器能读取应用文件。虚拟目录约束不能隔离这些进程的其他系统调用。仅运行已检查的代码。运行文件不随工程或 AI 请求自动上传。日志和截图可能包含程序自行公开的信息。

仅在专用模拟器执行 Android 测试。先核对 `adb -s <模拟器序列号> emu avd name`，再用同一序列号安装当前构建的主包与测试包。每项执行 `adb -s <模拟器序列号> shell am instrument -w -e exercise <名称> dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks`，检查结果含 PASS 和 `INSTRUMENTATION_CODE: -1`。运行 SAF 测试前，在模拟器的 Documents 中准备空的 StudioTests 目录，测试会在选择器中授予此目录权限。

| 环境 | 测试 |
|---|---|
| 普通 Android | `runtime-documents`、`runtime-balloon`、`runtime-panel`、`runtime-files`、`runtime-stop`、`runtime-saf`、`gltf-sdk`、`runtime-cpu`、`runtime-gpu`、`xr-unavailable` |
| 无 PICO 运行时 | `runtime-spatial` 检查公开 SDK 降级和测试强制选择的 Spatial 服务文件通路，不创建真实空间容器 |
| Android XR | `runtime-xr` 要求真实 OpenXR 会话和双目提交。模拟器可能给两眼相同位置，测试着色器添加一明一暗的校验块以确认来源，再验证两个半幅随时间变化。 |
| 两种模拟器 | 上述测试后运行 `runtime-export`，比较本地 SAF 导出再导入的文件字节。 |

### 本轮验证范围

- `runtime-documents` 用测试文件提供方核对字节、冲突、只读和撤销，在系统文件管理中验证目录定位，并用隔离进程验证自动运行不能选文件。`runtime-balloon` 测试两种格式的系统保存窗口、返回取消与横屏重建。两项均不提交系统授权。
- StudioPhone36（Android 16，x86_64）通过单文件和整目录往返、TinyGLTF 三角形及外部 BIN、32 MiB 分块文件、空目录、Unicode 文件名、拒绝写入与越界、取消和中止测试。分享仅检查应用内的只读 URI 和 ZIP，不发送给其他应用。
- 两个模拟器都解码了 CPU 和 Vulkan 生成的 320×192 AVC 视频。各有 24 个样本，检查了尺寸、时长、时间戳以及第 0、12、22 帧的亮条位置。CPU 使用工程内 I_PCM 编码，Vulkan 使用系统 MediaCodec。
- StudioAndroidXR（Android XR Preview，API 34，x86_64）使用 Android XR OpenXR 运行时创建了两条 2048×2048 交换链。SBS 图片和短片导出再导入后字节一致，编码后继续成功提交双目帧。左右眼位置的 x 坐标均为 0，标记只验证图像来自对应交换链，不证明头显上的实际视差。
- 文件和媒体验收限于上述两个模拟器。另在 arm64-v8a PICO 上用当前公开 SDK 实测了飞船 Volume 的局部包围盒中心和关闭容器后的 MCP 连接，未在头显上重复文件和媒体验收。
