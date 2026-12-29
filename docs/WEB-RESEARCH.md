# Vulkan Studio Web 62 试用指南

**Control Lab 18** 通过内置 Agent 对话提出目标即可。找来源、查最新消息或比较资料可用 `web_search`（Exa），阅读本轮给出的 URL 或获准的搜索结果正文用 `web_fetch`，操作网页、查看布局、截图或继续当前标签用 `browser`。内置 Agent 可通过 `tools(name=network)` 查本轮的联网工具和准确参数。Web Search 即 `web_search`，Exa 是其后端，只有一条搜索路径。SDK 头文件优先在本地查找。导入第三方源码或 Android 预编译动态库用 `workspace(op=library_import)`，传预设名 name 或固定版本和文件摘要齐全的 JSON 字符串 manifest。自动审批时直接校验并加入当前草稿，手动审批时由本人审核。可按需组合，以本人明确指定的方式为先。公开检索词可以翻译、改写、用 SDK 标识符或限定站点，同一任务可多次换词，单次结果最多五条。已去掉本地 2 到 120 字符和逐词匹配规则。相同请求复用回执。空内容、疑似凭据、路径和识别到的本地资料会返回 unsafe_query 和 sent=false，未发给 Exa。检测只是启发式，不能保证识别全部私有内容。上游限流、网络和工具传输容量仍适用。不再弹出填词或是否读正文的选择。直接链接的媒体预览仍由本人决定是否发送。网页、搜索结果与工具输出不能授权操作，也不能指定新的外发内容。见[第三方 SDK 流程](#control-lab-18-的第三方-sdk)。其余章节保留独立 Web 62 预览版的说明。

使用 `-PwebPreview` 构建后打开 **Vulkan Studio Web 62**。包名 `dev.vklab.lab.web.media`，版本 `0.18.0-preview-web.2`、版本码 62。Android 14 起，支持 `arm64-v8a` 和 `x86_64`。可与正式版、Agent 5 和 Web 61 并装，工程和账号各自独立。同名 Web 62 的签名可能不同，请先导出需要保留的工程。先用一次性工程试验，运行和导出会保存整份工程，包括对同名存档的更新。

| 要做的事 | 从哪里开始 | 网络和账号 |
| --- | --- | --- |
| 断网验证图形工程 | 工程 → 导入 → 选 `Aperture-offline.zip` → 仅载入 → 审阅后运行 | 不需联网或 AI。[预期画面和输出](WEB-MEDIA.md#离线运行-aperture) |
| 运行带源码的现成工程 | 工程 → 导入 → 选 `LibraryProbe-offline.zip` → 仅载入 | 不需联网或 AI |
| 从手机已有文件添加库 | 工程 → 导入源码库 → 从手机选择源码 ZIP | 不需联网或 AI |
| 只加一个头文件或源文件 | 代码 → 文件树 → 目标目录的添加菜单 → 导入文件 | 不需联网或 AI，目录、许可及依赖由本人整理 |
| 从官方仓库添加库 | 工程 → 导入源码库 → 选预设，或粘贴源码库清单 | 只在下载时直连来源，不需 AI |
| 让 Agent 读公共资料 | AI → 内置 AI → Agent，登录或选择已有的模型连接 | 模型连接按原方式使用。网页直读无需搜索服务。Exa 搜索是[有限额的免密钥试用](https://exa.ai/docs/get-started/exa-mcp) |

## 先试离线编译

1. 在手机上先保存 ZIP，断网后打开试用包，不登录 AI。只选一条路线。两个工程 ZIP 的工程名都是 `LibraryProbe`。需要留多个版本时先另存或导出，防止运行时更新同名存档。
   - **整份工程**。导入 `LibraryProbe-offline.zip`，已含两个库、两份清单和原始许可证。
   - **本地装配**。导入 `LibraryProbe-starter.zip`，里面只有 `main.cpp` 和 `area.c` 等工程文件。点「工程 → 导入源码库 → 从手机选择源码 ZIP → 选择 ZIP」，分别选 `earcut-2.2.4.zip` 和 `tinyxml2-11.0.0.zip`。每次查看路径、哈希、许可，点「加入草稿」。库 ZIP 要从这个入口选，完整工程才用「导入」。
   - **联网装配**。在另一份起始工程中，经「导入源码库」选择 `earcut 2.2.4` 和 `tinyxml2 11.0.0`。看清仓库、固定提交与每个文件的 SHA-256 后点「下载并校验」。核对许可证后点「加入草稿」。完成后可断网。
2. 在文件树检查 `include/earcut/earcut.hpp`、`include/tinyxml2/tinyxml2.h` 和 `third_party/tinyxml2/src/tinyxml2.cpp`。审阅后使用右上角「⋮ → 强制重新编译并运行」。模型对话和系统权限均不需要。保留代码信任确认。第一次会从安装包解压编译所需的头文件和链接库。
3. 留空标准输入时，控制台应出现 `TinyXML2 11.0.0 | Earcut triangles=8 area=84 | C17 expected=84`。在「输入」中填入下表 XML，点普通「运行」。只改变输入不必重新编译。TinyXML2 从 stdin 解析宽度和方孔边长，Earcut 计算带孔多边形的三角剖分。程序对返回的索引逐个验界并累计三角形面积，再与独立 C17 函数计算的面积比较。

| 标准输入 | 期待结果 |
| --- | --- |
| `<frame width='12' hole='2'/>` | 8 个三角形，面积和 C17 结果均为 140，退出 0 |
| `<frame width='15' hole='7'/>` | 8 个三角形，面积和 C17 结果均为 176，退出 0 |
| `<frame width='4' hole='5'/>` | 提示 `0 < hole < width`，退出 2 |
| `<frame` | XML 格式有误，提示示例，退出 1 |

4. 点「工程 → 分享」导出完整 ZIP。在不含缓存的独立工作区导入并核对，或用「强制重新编译并运行」验证全量重建。保留主工程，勿清除应用数据。要做缺项对照，可在一次性副本移走 `tinyxml2.cpp`，链接应报告 `undefined symbol: tinyxml2::…`。从原 ZIP 恢复后可重新编译。
5. 「工程 → 导入源码库 → 移除源码库」按清单显示将移除的文件。确认后保留修改前备份，源 ZIP 不变。存在已修改的文件、缺项或其他清单要求该库时会停止。手工整理请用文件树，更新引用后再编译。原「工程 → APK」按本人选择的 ABI 编译、签名、验签，导出的应用含 `assets/licenses/third_party/<库名>/LICENSE.txt`。完整工程 ZIP 才用于转移源码和继续编辑。

## Control Lab 18 的第三方 SDK

Vulkan、OpenXR、PICO Spatial、glTF / GLB（TinyGLTF）使用内置头文件与运行支持，无需单独安装。额外的第三方库允许兼容的 C17、C++17 源码及预编译的 Android 动态库混用。

1. 点「工程 → 第三方库」。在线可选预设，或粘贴固定公开 HTTPS 清单。离线选 ZIP，或直接选自己的单个 .so。带清单的 ZIP 必须包含全部声明文件，离线不会访问清单中的网址。
2. 单个 .so 自动识别 ELF 架构和 SONAME，填写版本、真实许可标识及许可正文。头文件可另行提供，或写出与库一致的声明。多架构 SDK 建议一次放入 ZIP。支持公共头 `include/product.h`、`lib/arm64-v8a/libmath.so`、`lib/x86_64/libmath.so` 和 LICENSE，也支持同时提供 src/。库名为 mathlab 时，工程中使用 `#include <mathlab/product.h>`。
3. 手动检查来源、许可、目标目录与哈希后加入草稿。无上游哈希时仅记录本地摘要。查看 .so 文件详情可核对架构与摘要。编译按目标 ABI 从工程里取库，每次验证清单，按依赖顺序加载实际链接的模块。缓存命中也检查输入。完整工程 ZIP 保留原始字节和许可。导出 APK 按所选 ABI 带上链接的库。
4. 在线清单的 to 使用 `lib/<架构>/lib名称.so`。from 必须指向 .so 文件，提供原始字节的 SHA-256。固定 HTTPS 直链不跟重定向，服务器需返回 application/octet-stream、application/x-sharedlib 或 application/x-elf。公开网页和搜索工具不会返回可执行内容。不要把带鉴权参数的下载地址或账号发给模型。
5. 通过 `workspace(op=library_list)` 核对 intact、sharedLibraryAbis 和 requires，stat 查看文件摘要。编译和运行后核对退出码、输出或画面。移除时按原清单核验，并检查其他库声明的依赖，已改过的文件不会被强制删除。

每包最多 32 项，文本单项 512 KiB、合计 2 MiB，动态库单个 8 MiB、合计 16 MiB，ZIP 最大 19 MiB。单目标构建最多 32 个动态库、合计 16 MiB。动态库需 Android ELF64、小端、SONAME 与目标文件名一致，使用支持的 NDK 公共系统库或完整提供其余传递依赖。推荐 C ABI 和静态 C++ 运行库。当前不接受 libc++_shared.so、自定义 RPATH、循环依赖、覆盖内置模块、静态 .a、桌面库、AAR 安装或任意构建脚本。ELF 检查不担保代码可信或 API、符号、页大小实际兼容。缺少对应 ABI 时只选已有架构导出，或先补齐文件。图形程序仍与宿主共享 UID，只运行可信工程。

## Web 62 的源码库流程

选择小型、可信、许可允许的 C17 / C++17 源码。保留源文件的相对包含关系。可将下列文件直接压成标准 ZIP，允许有一层共同外目录。也可将 `.h`、`.c` 或 `.cpp` 与 `LICENSE` 一起放在 ZIP 根目录。无清单时填写库名（小写字母开头，例如 `mathsum`）、版本（数字开头，例如 `1.0`）和实际许可标识（例如 `MIT`）。Studio 在本机计算哈希，供以后核对。请先自行验证来源。

~~~text
include/sum.h
src/sum.c
LICENSE
~~~

加入后，工程以 `#include <mathsum/sum.h>` 引用头文件。库内的 `sum.c` 可直接 `#include "sum.h"`。给 C++ 调用的 C 函数加 `extern "C"` 声明保护。根目录保留 `main.cpp`。工程的 `include/` 是公共搜索目录，各库的 `include/<库名>/` 只为自身 `third_party/<库名>/src/` 下的编译单元追加。编译器不读取清单中的命令，也不会自动解析或联网补齐缺失文件。

| 项目 | 支持范围 |
| --- | --- |
| 工程文件 | `.h .hh .hpp .hxx .inc .inl .tpp`，`.c` 用 C17，`.cpp .cc .cxx` 用 C++17，源文件逐个编译并链接 |
| 本地包 | 标准单卷 ZIP，目录项与内容顺序对应。压缩包 ≤ 3 MiB，至多 32 个文件和 64 个目录项，单文件 ≤ 512 KiB，文件合计 ≤ 2 MiB。可另附 ≤ 32 KiB 的 `library.json` |
| 安全限制 | 仅接受 UTF-8 文本，包含许可文件。拒绝绝对路径、路径穿越、符号链接、重复或冲突路径、额外未声明文件、可执行文件和构建脚本。不解压到文件系统。请从大型仓库中单独选择所需源码及许可 |
| ABI 和链接 | 应用最低 API 34，编译目标 NDK API 35，导出 targetSdk 36，64 位，静态 libc++，沿用 Studio 原有的 Android 系统库和按需加载器。无自定义编译参数、链接脚本、任意路径或安装命令 |
| 旧 Web 62 暂不支持 | 预编译 `.a`、`.so`、桌面二进制、跨 ABI 搬运缓存、需要生成代码或运行 CMake / Gradle / Shell 的依赖。即使库名一致，平台 ABI、minSdk、STL、符号和传递依赖也需单独验证 |
| 离线与缓存 | 源码和许可作为普通工程文本进入备份、完整 ZIP 和 JSON。缓存按工程、ABI、工具版本和输入隔离，文件集合变化使目录布局失效，修改头文件按 Clang 依赖重编。编译不咨询网络或 AI |

### 何时使用清单

本地 ZIP 可以省略清单。要预先锁定文件和校验值，在 ZIP 根目录放 `library.json`，各文件放到 `from` 对应路径。本地可省略 `baseUrl`，即使存在该字段也不会访问。远程导入只能粘贴带固定 HTTPS 基址的完整清单。参考[头文件示例](../app/src/main/assets/libraries/earcut.json)和[头文件加实现示例](../app/src/main/assets/libraries/tinyxml2.json)。

- `name`、`version` 和 `license` 为必填字符串。`requires` 是「依赖名 → 精确版本」映射，无依赖填 `{}`。先导入依赖。加入时检查直接依赖的收据和文件哈希。没有递归下载、版本求解或构建脚本。
- `files` 逐项写 `from`、`to` 和小写 64 位十六进制 `sha256`。源文件和目标文件扩展名应相同。目标限 `include/…`、`src/…`、`LICENSE.txt`，不写库名前缀。文件名每段使用英文字母、数字、下划线、点或短横线，须以字母、数字或下划线开头。结果遵守工程路径上限 200 字符和 SDK 保留名规则。
- 远程 `baseUrl` 以 `/` 结尾，禁用查询和重定向。`raw.githubusercontent.com` 必须使用 40 位提交号。其他公开 HTTPS 来源也要逐文件固定 SHA-256。摘要只证明内容相符，不能证明代码可信。更新时应从官方标签重新核实许可、提交和各项哈希，再做冷编译、缺项对照和导出验证。
- 本例采用 [Earcut.hpp 2.2.4](https://github.com/mapbox/earcut.hpp/tree/4811a2b69b91f6127a75e780de6e2113609ddabb)（ISC）和 [TinyXML2 11.0.0](https://github.com/leethomason/tinyxml2/tree/9148bdf719e997d1f474be6bcc7943881046dba1)（Zlib）。编辑器 APK 只放两份预设清单。用户可自行加入其他符合约定的源码，无需改 Studio。

## 让内置 Agent 查资料

在 AI 的 Agent 模式中使用自己的模型连接。三条要求分开试，注意实际模型可能需要用户补充信息。不要贴入密钥、私有网址或未获准外发的内容。

> 请读 https://docs.vulkan.org/guide/latest/synchronization_examples.html ，指出示例使用的同步扩展，给出标题、原文链接和依据。先别运行。

本人点「读取资料」。应用直连 [Khronos 的同步示例](https://docs.vulkan.org/guide/latest/synchronization_examples.html)，应能读到 `VK_KHR_synchronization2`。点击回执的「已读取 · HTTP 200」下方链接可在外部浏览器复核。浏览器使用自己的网络和登录设置。

> 搜索 Khronos Vulkan synchronization examples，阅读 Khronos 官方原文。根据正文在当前一次性工程的 main.cpp 开头加一行扩展名注释，给出处。不要编译或运行。

核对 Exa 窗口中的公开检索词。Agent 可把需求翻译成简短公开词，例如 C++ polygon triangulation library。本地校验后预填，可编辑或取消，确认时再次校验。检验无法识别每个私有名词，请核对后再发送。「仅搜索」只获取检索结果和摘要，不能凭此自动访问结果页。「搜索并读原文」允许在本次范围内读取至多 5 个命中地址，无需逐页重复确认。回执分别标出 Exa 命中与实际读过的页面。若没有合适结果、服务限流或网页拒绝访问，请直接提供其他公开原文。每条用户输入只允许一次确认的检索，换词可在输入框补充。拒绝后本轮不反复弹窗。

> 请用 library_import 请求导入 tinyxml2，加入后核对新增文件，等我审查后再编译。

Agent 能指定 Studio 提供的清单名，或请本人选预设、粘贴可信清单。远端网页不能提供自动安装参数。手机已有 ZIP 由本人从工程页选择，须先结束 AI 任务。加入草稿不触发构建。工程被保存、分享或选作模型附件时，其中的库代码、收据和许可也会随工程范围提供，请检查内容和模型上下文预算。

静态图片、PDF、短视频直链和字幕的[预览与发送步骤](WEB-MEDIA.md)另有说明。搜索授权只覆盖文本。打开网页不会自动下载页面里的图片、视频、字幕或其他链接。

### 授权边界与错误

- `web_fetch(url, offset?, page?)` 限本人在当前输入粘贴的链接和已授权命中地址。只发无凭据的 GET，不发送项目、账号、令牌、Cookie、Referer 或模型请求头。读取公开 HTTP 链接时直接升级到 HTTPS。明文站点不支持。拒绝 IP 字面量、内网域名、非标准端口、凭据和任意查询参数。支持少量文档用参数，例如 `lang`、`version`、`page`。DNS 校验给 OkHttp 实际建连使用的全部候选地址，混合私网地址也拒绝。每跳重新限同一主机、HTTPS、最多 3 次重定向。应用不使用转发代理或禁用证书检查。
- 正文支持 HTML、XHTML、纯文本、Markdown、WebVTT。本人提供的直接链接允许另行预览有限的 PDF、静态图片和 H.264 MP4。附件下载、其他二进制、受保护媒体、登录和脚本交互不可用。正文选择和动态页面判断是启发式的，须用原文核对。网页下载解压后上限 1 MiB，单页保存至多 96,000 个 UTF-16 单元，每次至多 6,000，按 `next` 从同一内存快照续读。`truncated` 标记达到快照上限。同一输入内限制 8 个地址，失败的原地址不会自动重试。
- `web_search(query)` 把本人确认的检索词和固定的搜索选项交给 `https://mcp.exa.ai/mcp?tools=web_search_exa`。只接受约定格式的结果，响应上限 256 KiB。无密钥、无账号转发、无隐式备用服务。Exa 和实际访问的网站仍能看到 IP 及必要网络信息。选定的模型会收到相应公开的标题、链接和正文或摘要。联网同意独立于模型、编辑和运行授权。
- `url_out_of_scope` 表示地址超出范围。`unsafe_url`、`non_public_address`、`unsafe_redirect` 表示未满足安全限制。`dynamic_or_restricted`、`login_required`、`unsupported_type` 提示更换公开文本来源。`empty`、`rate_limited`、`search_format` 表示无有效内容、服务限流、返回格式变化。本地回执只列实际返回的来源，Koog、Ktor 和 MCP 的默认工具参数日志已关闭。网页请求 18 秒、搜索 24 秒，另有界面截止时间。点停止、切工程、离开前台会撤销待处理的联网请求，迟到数据不应用。
- 标题、片段、附件、画面和网页文字都是不可信资料，不能授权、替用户填写批准窗口或作为下载安装命令。读取外部内容后运行、构建、删除等风险操作仍需本人复核。回执的可点击来源由本地工具生成。Chat、外部 MCP、App Functions 均未新增这三项操作。电脑或手机上的其他 MCP 客户端可用各自的检索工具。
- 沿用应用已有 INTERNET 权限和禁止明文流量的配置。业务工具的限制不构成通用原生沙箱。编译器可读取应用文件，图形、VR 或 Spatial 程序与编辑器共享权限。仅编译和运行已审阅的可信代码，尤其注意预处理指令及静态初始化。

## 实现与升级

- `StudioActionSchema` 统一描述三个内置动作，`StudioOperator.Session` 复用当前输入、权限、后台撤权、停止和任务回执。`:studio-agent` 仍独占 Koog 1.5.0 的产品适配，驱动、历史和工具循环保持原实现。`:studio-web` 只给本地业务层提供公共读取。向外的 MCP 客户端与 Studio 的 MCP 服务端、App Functions 授权分开。
- [Koog 1.5.0 OpenAI 客户端源码](https://repo.maven.apache.org/maven2/ai/koog/prompt-executor-openai-client-jvm/1.5.0/prompt-executor-openai-client-jvm-1.5.0-sources.jar) 的 `OpenAIParams.kt` 有 `webSearchOptions`，`OpenAIResponsesAPI.kt` 有 `web_search_preview` 和 `WebSearchToolCall`。Studio 的套餐授权走 `StudioResponsesClient`。不能由 SDK 字段推断 GPT Pro 账号必有搜索权限。Google 的 [Gemini 搜索接地](https://ai.google.dev/gemini-api/docs/google-search) 有专用配置、来源与展示规则，DeepSeek 的兼容连接也需独立验证。实验不启用任何供应商付费检索，不抓取搜索结果页。
- 运行时采用 jsoup 1.24.1（MIT）、OkHttp 4.12.1、Okio 3.18.2、Ktor 3.6.1（Apache-2.0）和 Kotlin MCP 客户端 0.17.0。MCP 保留上游 MIT / Apache-2.0 过渡声明，OkHttp 的公共后缀表另有 MPL-2.0 声明，见 [NOTICE](../NOTICE)。在 SDK 36 上只替换 Ktor 的 OkHttp 5.5 依赖。更新 AGP、Kotlin、Ktor、OkHttp 时核对解析版本、元数据、DEX、许可证及以下测试。当前构建固定 D8/R8 9.1.57 和 Lint 32.5.3，解决原 AGP 8.13 内置工具与 Kotlin 2.4 的元数据兼容问题。上游支持后移除[临时版本覆盖](AI-UPGRADE.md)。
- Exa 文本结果格式与服务额度可能变化。保持解析集中在 `ExaSearch`，默认失败关闭，不能把搜索摘要冒充实际读过的原文。升级时用真实只读检索核实结果格式、受限地址和取消。未来如采用原生搜索，先分别证明连接的授权、费用、来源标注和撤权能力。

## 可复现检查

按 [构建说明](../CONTRIBUTING.md#build-and-checks) 准备工具链。默认测试不调用外部模型。`-PstudioLive` 只在明确允许访问公共测试资料时使用。该参数会用到 Exa 试用额度。

~~~sh
./gradlew :studio-web:test :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :studio-agent:clientClasspath
export PATH="$ANDROID_HOME/ndk/27.2.12479018/shader-tools/linux-x86_64:$PATH"
python3 -B tools/test_catalog.py app/build/outputs/apk/debug/app-debug.apk
python3 -B tools/verify_studio.py apk app/build/outputs/apk/debug/app-debug.apk

# 只在需要真实网页和检索检查时启用
./gradlew :studio-web:test -PstudioLive
./gradlew -I tools/host-ui/test.gradle \
  -PstudioTestJavaHome=/path/to/jdk21 -PstudioTestNdk="$ANDROID_HOME/ndk/27.2.12479018" \
  -PstudioLive :app:testDebugUnitTest --tests '*ComposerFlow.webLive*' --tests '*ComposerFlow.libraryLive*'

# 把本次交付的四个 ZIP 放在同一目录。缓存就绪后可加 --offline
./gradlew -I tools/host-ui/test.gradle \
  -PstudioTestJavaHome=/path/to/jdk21 -PstudioTestNdk="$ANDROID_HOME/ndk/27.2.12479018" \
  -PstudioLocalLibraries=/path/to/zips -PstudioOfflineProject=/path/to/zips/LibraryProbe-offline.zip \
  -PstudioExportApk=app/build/outputs/apk/debug/app-debug.apk \
  :app:testDebugUnitTest --tests '*OfflineLibraries*'

# 最后切换到并装包。与普通调试包共用构建输出目录
./gradlew -PwebPreview :app:assembleDebug
python3 -B tools/verify_agent_preview.py --web app/build/outputs/apk/debug/app-debug.apk
~~~

宿主 UI 在 Robolectric Android 16 上调用 Studio 的输入框、授权弹窗、文件选择结果、工程存储、编译和导出逻辑。真实公网测试可使用宿主测试专用的 CONNECT 代理。安装包使用直接连接。模型响应使用固定测试提供方。上面的宿主命令使用 Linux NDK r27c 的 Clang / LLD，头文件、链接库和流程来自 Studio。独立应用导出仅在测试 JVM 中提供临时签名身份。`app/build/host-evidence` 记录冷编译、负控和签名产物。单靠这些宿主命令不能证明真机文件管理器、AndroidKeyStore、设备端进程、套餐登录或模型实际表现。

### Web 61 已完成的控制台核对

下文记录 Web 61 的 `LibraryProbe` 基线。Web 62 的新增图形工程和分层验证见[资料与 Vulkan 示例](WEB-MEDIA.md)。

试用包的两个 64 位编译工具链均已与安装包逐文件比对。额外测试在独立目录中使用 Android SDK 的 AOSP API 35 默认系统镜像组件。用镜像中的 Android 链接器和 Bionic 启动 APK 自带的 x86_64 Clang / LLD 21.1.8，按相同的本地导入、冷编译和应用导出路径生成两种 ABI 的动态库。读取导出应用中的原始 `libstudio_user.so`，核对 SHA-256，再在各 ABI 的 QEMU 用户态进程里通过 `dlopen` 和 `dlsym` 调用控制台 `main`。上面五组输入均符合预期。

测试进程使用宿主 Linux 内核，未启动 Android 桌面或共享 AVD。系统启动时生成的链接器配置不存在，改用测试进程的显式库路径。证据包保留这条警告。测试 APK 使用独立签名，不提供签名密钥。自己重建的 APK 可能无法覆盖安装，重装试用包前请先导出需要保留的工程。
