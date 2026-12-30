# Web 62 · 公开资料与 Vulkan 示例

**VicoFun Web 62** 使用独立包名 `dev.vklab.lab.web.media`。Android 14 起支持 `arm64-v8a`、`x86_64`。可保留正式版、Agent 5 和 Web 61，工程用 ZIP 转移。实验不发布、无新系统权限、不依赖 ADB。源码库、网络设置和操作限制另见[试用指南](WEB-RESEARCH.md)。

## 手机试用

在「AI → 内置 AI → Agent」选择已有连接。网页直读不用搜索账号。请求仍使用你选择的模型，可能消耗该连接的用量。先用一次性工程，分开发送下列请求。只提交有权共享的公开资料，尤其注意原始 URL、隐藏文本、二维码、元数据和人像。

1. **文档**　`读 https://docs.vulkan.org/guide/latest/synchronization_examples.html#_cpu_read_back_of_data_written_by_a_compute_shader ，指出计算着色器写完后 CPU 读取所需的同步步骤，引用实际代码和原文。暂不编辑。` 在「读取资料」核对网址。查看工具回执的「已读取」链接和正文中的主机读取屏障。
2. **图片**　`只看这张图 https://docs.vulkan.org/guide/latest/_images/queues_cmd_draw.png ，说明命令和队列的关系。不能看图请直说。` 首次只同意打开，看到 500 × 270 的预览后再选「附预览」「仅文字」或取消。支持视觉的连接才显示「附预览」。
3. **PDF**　`读 https://www.w3.org/WAI/ER/tests/xhtml/testfiles/resources/pdf/dummy.pdf 第一页，列出实际文字和页数。` 正常提取时应见 `Dummy PDF file`。可在预览里核实文字。没有文字层时，可选发本页预览给支持图像的模型。
4. **短片**　`我有权使用 MDN 的公开样片。只取 https://developer.mozilla.org/shared-assets/videos/flower.mp4 的三个画面，按时间说变化，不传视频文件。` 核对从花苞到开放的三幅画面，再选「附预览」。来自 [MDN 视频示例](https://developer.mozilla.org/en-US/docs/Web/HTML/Reference/Elements/video)。有公开 WebVTT 或简介时可先让 Agent 只读文字。
5. **搜索**　`搜索 Khronos Vulkan synchronization examples ，打开 Khronos 的说明，给出使用的同步扩展和可点出处。` 本人核对检索词，选「搜索并读原文」。只选「仅搜索」就只给摘要。Exa 托管 MCP 是[限额试用](https://exa.ai/docs/get-started/exa-mcp)。遇到限流可直接贴文档链接，无需手动填搜索密钥。

查阅网页不会自动打开其中的嵌入内容。需要某张图、某份 PDF 或某段视频时，由本人把安全直链贴入当前消息。网址或检索词会随任务交给所选模型。网站仅接收直接请求和常规连接信息，搜索服务仅接收确认过的公开词、固定的检索参数和连接信息。不要在 URL、输入框或批准框填私有内容。应用只提供本地回执的可点击链接，打开时由本人转到外部浏览器。模型写出的链接需另行核对。

## 离线运行 Aperture

1. 保存 `Aperture-offline.zip`。断网，在 Web 62 里选择「工程 → 导入 → 仅载入」。不用 AI 登录。先浏览 `main.cpp`、`aperture.comp`、`palette.hpp`、`include/earcut/earcut.hpp` 和 `third_party/earcut/` 下的许可与来源。工程是普通 C++17 工程，不需要再安装任何依赖。
2. 只运行已审阅的可信源码。点击运行，保持前台，等待冷编译完成。需要 Vulkan 1.1、计算队列和可供主机访问的一致性内存。深蓝底上应显示青绿色凹多边形，左右各有缺口，中央是菱形孔。窗口短暂停留后退出，检查运行文件 `aperture.png`。
3. 观察输出。`Earcut 2.2.4 triangles=16 area=30200`，`GPU readback 320x240 fill=30200 background=46600 centre=#0b1727`，`Saved aperture.png`，最后 `Aperture PASS`。可换一份副本修改调色板，重新构建观察结果。工程内有逐像素校验，驱动、编译和程序错误请按日志分开排查。
4. 联网时，也可先让 Agent 根据第 1 项文档核对这份工程的缓冲区同步，确认来源后才允许修改、构建和运行。要从空白工程开始，可附上验收包中的 `aperture.png`，说明目标为 320 × 240、中心菱形孔、两侧缺口，要求通过 `library_import` 加入 Earcut 2.2.4。本人检查清单和文件后批准，单独审阅代码并批准构建。模型产生的实现可能与示例不同。

示例用 Earcut 在 CPU 上剖分带孔轮廓，在 Vulkan 计算着色器中读取 16 个三角形并写入 RGBA 缓冲区，等待完成后读回。轮廓面积为 `240 × 160 − 2 × 40 × 40 − 100 × 100 / 2 = 30,200`。运行文件来自计算结果。宿主验证另行比较全部像素，不涉及设备屏幕截图。

## 读取与发送的边界

| 来源 | 应用处理 | 能发送给所选模型的内容 |
| --- | --- | --- |
| HTML、XHTML | jsoup 提取主文和章节锚点、标题、层级、列表、引用、代码块与表格。忽略脚本、表单、框架和标记为隐藏的区域。保留原始及最终 URL。 | 正文和编号引用。至多 20 个可用引用，其中普通链接至多 12 个。`references` 只是线索。复杂表格、布局和动态内容可能缺失。 |
| 纯文本、Markdown、WebVTT | 保留换行、代码缩进和字幕时间。 | 经确认的文字。网页或文本解压后最多 1 MiB，快照 96,000 个 UTF-16 单元，每次最多 6,000，按 `next` 续读。 |
| 静态 PNG、JPEG、WebP | 同时核对 MIME、文件签名和系统解码结果。源图至多 1,200 万像素，最长边 8,192。解码到 sRGB 预览，长边不超过 1,280。 | 文字及来源信息，或另外附重新编码的 PNG。无原图、EXIF 或远程图片请求。 |
| 公开 PDF | `page` 从 1 开始，只打开指定页，文档 1 至 200 页。Android 15 起或 Android 14 已有 S 扩展 13 的设备可用系统文字接口，每页至多 24,000 个 UTF-16 单元。其余设备或扫描件保留页面预览，不做本机 OCR。 | 本页文字、页码和总页数，可附本页 PNG。仅当支持 PDF、本机判定单页无表单、无保护且不超过 1 MiB 时，另可勾选完整原件。原件可能有预览未显示的隐藏信息。 |
| 公开 H.264 MP4 | 限 0.3 至 20 秒、最长边 1,920、总像素不超过 2,073,600，最多 1,200 个视频样本。允许一条可选 AAC 音轨。按时长 1/6、1/2、5/6 取最近帧，合成三联图。 | 资料信息和目标采样时间，可附一张三联图。支持原生视频且可安全封装时可另选静音开头片段，上限为 3 秒、全长一半、180 样本和 1 MiB。不会发送整个 MP4、源音频或视频链接给托管文件服务。 |

直接预览的媒体每份上限 4 MiB。每次用户输入至多 8 个访问地址、4 次媒体页或预览尝试，接纳的媒体快照共 8 MiB。重复读取已审阅页只返回缓存文字及元数据。PDF 翻页复用已下载的文件。各页另行确认，未批准内容不传给模型。原生 PDF 或 MP4 文件每个任务合计最多一份，须本人明确勾选。默认不勾选。文件替代该次 PNG。已确认附件可能随 Koog 的本次任务上下文在后续请求中重复发送，计入用量和内存预算。取消无法收回已经完成的发送。

`web_fetch(url, offset?, page?)` 的 `originalUrl`、`url`、`httpStatus`、`title`、`mime`、`references`、`truncated`、`next` 用于核对来源和范围。媒体另有来源文件的 `sha256`、字节数及页码或目标采样时间。`imageAttached`、`fileAttached` 描述本轮附件，`imageUnavailable` 表示只有文字或元数据。回执记录用户选择，模型的回答或处理结果另行确认。没有视觉附件时不得推断图片内容。

`direct_url_required` 要求本人单独贴入链接。`invalid_page` 可改正页码。`preview_limit`、`video_limit`、`too_large`、`attachment_budget` 请缩小资料。`protected_media`、`invalid_media`、`preview_unavailable` 请改用公开说明、字幕或静态图。应用不播放视频，不采集麦克风或屏幕，不执行网页脚本，不读取登录后或受保护的内容，不跟随跨站跳转。在线播放器、DRM、直播列表和交互页面不在支持范围内。

## 模型连接与费用

VicoFun 只调用当前用户选择的连接。上游 [Koog 参数](https://docs.koog.ai/llm-parameters/)、[模型能力](https://docs.koog.ai/model-capabilities/)和[附件类型](https://docs.koog.ai/prompts/prompt-creation/multimodal-content/)说明 SDK 能表达的内容。端点、目录、模型和用户授权还要逐一满足。

| 连接 | 视觉输入 | 搜索决策 |
| --- | --- | --- |
| ChatGPT 套餐的 VicoFun Responses 连接 | 登录后目录明确列出 `image` 才允许 PNG。没有原生 PDF 或 MP4 通路。 | 不推断 Pro 权益。现有请求只接受 VicoFun 工具，不能从 API 文档推断套餐可用托管检索。 |
| OpenAI API | 使用已有 Chat Completions 通路和模型目录的图像能力，只发 PNG。 | [官方检索](https://platform.openai.com/docs/guides/tools-web-search)在 Responses 和 Chat Completions 的模型、调用形式和费用不同。Koog 1.5.0 有 `webSearchOptions` 和 Responses 工具类型，当前普通预设不自动切换搜索模型。 |
| Claude API | 只在现有图像连接允许时发 PNG。 | 服务端检索涉及额外工具、计费和引用规则，未接入。 |
| Gemini API | `generateContent` 端点支持 PNG，已核对的 `gemini-3.1-flash-lite` 和 `gemini-3.5-flash-lite` 预设还可选择[视频](https://ai.google.dev/gemini-api/docs/video-understanding)或 [PDF](https://ai.google.dev/gemini-api/docs/document-processing)。新目录须明确支持相应类型，目录收窄时跟随收窄。 | [Google 搜索接地](https://ai.google.dev/gemini-api/docs/google-search)有独立计费和展示约束。当前不配置 `googleSearch`。 |
| DeepSeek API | 依据[官方视觉说明](https://api-docs.deepseek.com/guides/vision/)和当前目录，`deepseek-flash` 预设允许图片，`deepseek-v4-pro` 预设按纯文本处理。没有原生 PDF 或视频。 | 不从 OpenAI 兼容性推断托管搜索可用。 |

未知能力优先返回文字。上述矩阵描述 VicoFun 已实现的连接，服务方可能按模型、权限、地区或配额拒绝请求，需本人真机确认。当前只有一条搜索路径 `web_search → ExaSearch → web_search_exa`，不会同时触发供应商检索。代理连接、Cookie、登录态、工程文件或 API 密钥不会传给 Exa。未配置模型连接也能离线导入和运行工程。

`:studio-agent` 用 Koog 1.5.0 的 `LLMCapability.Vision.Image`、`Vision.Video` 和 `Document` 描述能力，用 `AttachmentSource.Image`、`Video`、`File` 表达已确认的二进制内容。工具结果先和工具 ID 配对，再按当前供应商规则附上内容。只有当前确认的 `web_fetch` 才能返回 PDF 或视频附件。现有 Gemini 适配映射为 `inlineData`，不构造文件托管 URL。序列化和发送前再次核对格式及模型。禁止用第二个工具循环、通用系统操控或隐式账号切换绕过这些边界。各入口职责见[架构](AI-ARCHITECTURE.md)，依赖与许可证见[升级清单](AI-UPGRADE.md)、[联网指南](WEB-RESEARCH.md)和 [NOTICE](../NOTICE)。

## 实现与验证

- 继续使用 jsoup 1.24.1、OkHttp 4.12.1、Ktor 3.6.1 和 Kotlin MCP 客户端 0.17.0。此次没有新应用依赖、通用浏览器、播放器或原生解码库。使用系统 `ImageDecoder`、`PdfRenderer`、`PdfRendererPreV`、`MediaExtractor`、`MediaMetadataRetriever` 和 `MediaMuxer`。设备更新、支持的编解码器和文档字体会影响结果。
- 限制 HTTPS、DNS 候选地址、同主机跳转、类型、解压后大小和格式签名。图片及文档交给非导出的独立 UID 服务。视频服务 `:webFrames` 也不导出，因 Android 媒体服务访问限制，使用本应用 UID 的单独进程。它与主应用共享权限，不能视为强安全隔离。只传已打开且无目录项的只读 FD，不向解码器传 URL。Binder 返回有界只读共享内存。没有系统解码能力时安全失败。
- HTTP 总期限 18 秒，搜索 24 秒，系统解码服务连接最多 5 秒、单次解码 10 秒，整次资料任务另有 35 秒截止。进入人工预览后不占用网络计时。取消和失去前台会撤销待审权限、关闭连接、解绑解码服务并丢弃迟到回复。每次网络批准、选发内容、源码库导入、构建和运行的权限分别校验。审批开关只供本人操作。
- 真实公网测试由 `-PstudioLive` 显式启用。宿主可通过测试专用 CONNECT 代理，APK 固定直连。`ComposerFlow` 走 Android 16 Robolectric 的实际输入框、弹窗、Koog 与业务工具。供应商响应为确定性夹具，未调用付费模型。真实文档取自 Khronos、W3C、MDN。网络示例在执行外部解码器前按固定 SHA-256 核对 PDF、MP4。自制媒体通过测试拦截器供给，不声称是线上服务。
- `webLiveDocumentAndReferenceToAperture` 要求收到 Khronos 的真实屏障说明、自制设计 PDF 的正文和实际 PNG 像素。夹具从预览像素取得两种颜色，控制既有工具导入官方 Earcut 2.2.4（ISC）、写入受审样例、保存、编译及核查状态。代码来自 `samples/research`，没有用真实模型推理生成。断网后换新应用沙箱，从工程导入入口读回导出的 ZIP，验证冷编译和删除所附头文件后的失败。
- 宿主媒体测试用 Robolectric 原生图像解码、Poppler 和 FFmpeg。独立的 Android 系统 PDFium 测试只证明原生库提取能力。Linux Vulkan 软件驱动使用相同源码实际运行，`spirv-val` 验证着色器，并与参考图逐像素核对。Android Vulkan 硬件、系统选择器、绑定服务、登录与真实供应商、付费账单及真机显示均需另验。

### 复现命令

按[构建指南](../CONTRIBUTING.md#build-and-checks)准备 JDK 17、JDK 21、NDK r27c 和 Android SDK 36。额外宿主工具为 Python 3、ReportLab、Liberation 字体、Poppler、FFmpeg、Vulkan 头文件及 ICD、shaderc 和 SPIR-V Tools。下列例子使用 Linux。`WORK` 是工作目录，`JDK21` 是 JDK 21 根目录，`NDK` 是 NDK 路径。需要显式提供用于测试的工程和库 ZIP。

~~~sh
mkdir -p "$WORK/media" "$WORK/jni"
python3 tools/web-fixtures/generate.py "$WORK/media"
g++ -std=c++17 -O2 -fPIC -shared -Wl,-z,defs \
  -I"$JDK21/include" -I"$JDK21/include/linux" \
  -I"$NDK/sources/third_party/shaderc/libshaderc/include" \
  app/src/main/cpp/native_glsl.cpp -l:libshaderc.so.1 -o "$WORK/jni/libstudio.so"

./gradlew :studio-web:test :app:assembleDebug :app:lintDebug \
  -PstudioMediaFixtures="$WORK/media" :app:assembleDebugAndroidTest
# ComposerFlow 模拟套餐状态，仅限符合资格的个人本地实验环境。
./gradlew -I tools/host-ui/test.gradle -PlocalCodex -PstudioTestJavaHome="$JDK21" \
  -PstudioTestNdk="$NDK" -PstudioMediaFixtures="$WORK/media" \
  -PstudioShaderJni="$WORK/jni" -PstudioResearchProject="$WORK/Aperture-offline.zip" \
  :app:testDebugUnitTest --tests '*ComposerFlow.webMedia*' \
  --tests '*OfflineLibraries.apertureReimportAndCompileCold'

# 仅在有权访问公开示例时使用，以下筛选不会调用搜索或付费模型
./gradlew -I tools/host-ui/test.gradle -PlocalCodex -PstudioLive -PstudioTestJavaHome="$JDK21" \
  -PstudioTestNdk="$NDK" -PstudioMediaFixtures="$WORK/media" \
  -PstudioShaderJni="$WORK/jni" :app:testDebugUnitTest \
  --tests '*ComposerFlow.webMediaPublicPdfAndOpenClip' \
  --tests '*ComposerFlow.webMediaNativeImageFromPublicKhronos' \
  --tests '*ComposerFlow.webLiveDocumentAndReferenceToAperture'

# 只验证仓库中的受审样例。使用与 JNI 同版的 glslc 可逐字节核对 SPIR-V
python3 tools/web-fixtures/verify_vulkan.py "$WORK/Aperture-offline.zip" \
  "$WORK/media/aperture.png" "$WORK/readback.png" \
  --studio-shader app/build/host-evidence/media/aperture.spv
~~~

`-PstudioMediaFixtures` 仅将测试输入放在测试 APK。`StudioAiChecks` 的 `exercise=web-media` 可在独立测试设备核对真实绑定、FD 读取、PDF 页码、视频采样与静音片段。发布给体验者的并装包不含这些测试文件。验收包中的记录标明实际执行过的检查，编出测试 APK 不算跑过设备测试。

### 在专用 Android 16 模拟器复测

普通调试包和测试包使用同一工作树构建。为测试 APK 指定 `-PstudioMediaFixtures=<媒体目录>` 和 `-PstudioLocalLibraries=<源码库目录>`。前者包含上面生成的素材，后者包含 `earcut-2.2.4.zip` 和 `tinyxml2-11.0.0.zip`。两个源码包的清单必须与应用内固定版本一致。只使用空白、未登录的测试 AVD，先核对 `adb -s "$SERIAL" emu avd name`。

在安装两个包后运行 `adb -s "$SERIAL" shell am instrument -w -e exercise "$CASE" dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks`。每次只选择一项，核对 PASS 和 `INSTRUMENTATION_CODE: -1`。

| CASE | 验证内容 |
| --- | --- |
| `web-media` | 离线核对系统解码、页码、三帧及静音片段 |
| `git-boundaries` | 核对未配对 MCP、App Functions 取消、检索词审阅与撤权、Git 面板打开时中止源码库导入。全程保留手动审批 |
| `runtime-web-libraries` | 断网后分别从 ZIP 组装库，拒绝冲突和错误哈希。普通工程经本地 Git、工程 ZIP 回读后运行 C17 和 C++17，核对面积 140 及 Vulkan 输出 PNG 的全部像素 |
| `web-live` | 仅在允许联网时执行。直读 Khronos 文档和图片、W3C PDF、MDN 公开视频，核对三帧差异与两个库的固定源文件和许可哈希 |
| `web-search` | 另行使用 Exa 免费额度检索 Vulkan 同步并读取 Khronos 命中。遇到限流应记录为未通过，即使直接读取已成功 |

以上测试不使用模型账号，也不替用户操作审批。Git、本机文件选择器、外部调用者和真实模型的验证范围分别记录。
