# Vulkan Studio 整改与实测 · 2026-12-28

**建议先并装验收，保留原安装和工程。** 本地分支 `review/authorized-targets-20261228`，基点 `cbc480fb70fd07cbe458dfb80ca22b58fa41ef06`。业务改动、测试与文档均未提交，未合并、推送或发布。原两份周末复盘仍保持原始字节。配套[新版验收单](ACCEPTANCE-REVIEW-FIXES-2026-12-28.md)可单独使用。

## 先看这次能做到什么

- **应用控制**　过去只选导出程序。现在本人可以指定一个或两个可启动应用，包括默认浏览器。每个任务核对目标、签名和图片接收方。本人选自动审批后，已授范围内可连续启动、查看、点按、滑动、输入公开文字、导航和切换。手动审批仍逐步询问。红色按钮用于停止。
- **实测上限**　在未登录的专用 Android 16 x86_64 模拟器，从真实 AI 设置入口填入 Chrome 和计数器，核对后在配对前取消。另用 Android 仪器测试替代无线传输，真实启动独立 WebView 应用，访问 [IANA Example Domains](https://www.iana.org/help/example-domains)，输入 `Example`、回车页内查找、滚动、读回截图，再验证安全窗口拒绝。真实导出程序从 00 变 01。两目标切换使用测试会话。**Chrome 自身停在首次使用页**，没有代点同意，未证实 Chrome 正常标签页或搜索引擎交互。
- **开发流程**　修正 R1–R12 涉及的授权、来源、取消、恢复、回执、包选择及提示，保留 Git 12 动作和 `open_git`、命令与日志分离、Exa 预填、源码库及媒体路径。真实 Koog 与 JGit 经合成供应商完成仅提交 `main.cpp` 的任务。没有使用个人登录、真实模型、真实 Exa 搜索或个人远端。
- **仍需本人**　实机无线配对、已完成首次使用的干净浏览器、GPT Pro / DeepSeek、真实外部客户端和 PICO 均待验。模拟器上的工具、显示、输入及恢复证据不能替代这些结论。不要在含私人资料的日常浏览器上试。

## 交付物和核验

目录 `C:/VulkanStudio/dist/Review-Fixes-20261228/`。下文的 `evidence/` 均相对这个目录。旧 `.atoms.preview`、`.device.trial` 及常规包都不用于这次验收。

|项目|实际读回|
|---|---|
|APK|`VulkanStudio-Review.apk` · Vulkan Studio Review · `dev.vklab.lab.review.dec28` · `0.18.0-preview-review.1` (56) · 189,088,651 字节 · min 34 / target 36|
|SHA-256|`b483e0a59506c965e7b2385517f97d6a8077893389a0e14e1c2a9ddfd27973bd`。与模拟器实际安装的 base.apk 相同|
|证书|本地测试签名，APK v2 通过，证书 SHA-256 `c8dd3d7d0b750ac2a6093125371c8e320d71cf8f8f3fead8e9da83b622ca8698`。应用关闭 debuggable，16 KiB 对齐检查通过|
|完整 direct|读取 DEX class_defs 核对 `AdbClient / LocalAdb / AdbPolicy / AdbControl / DeviceTarget / PrivateScreen`，同时有 `GitJournal / GitActions / WebResearch / StudioTerminal / StudioFunctions / McpServer`。ServiceLoader 指向唯一 `dev.vklab.lab.agent.KoogDriver`。arm64-v8a 与 x86_64 各有 libspake2、libconscrypt_jni 和 10 个已核工具。Play 对照构建缺少这 6 个后端类和两种 JNI 库，保留共用接口及占位入口。见 `apk.txt / dex.txt / studio.txt / spatial.txt`|
|桌面 MCP|`VulkanStudio-MCP.pyz`，SHA-256 `40f82ec9d2406902459cae22b66fc367c77914bd14eda17b7dcc19e1b9785edc`。--adb-pair 要求明确包名。与手机内置无线配对是两条独立路径|
|变更|`changes.patch` 相对基点，含新增文件，排除旧两份只读基线。以临时 Git 索引从基点应用后逐字节复核差异，见 `patch-check.txt`。`review.gradle` 只设置并装标识和调试属性。`check_dex.py` 用于复核 direct 和 Play。`SHA256SUMS.txt` 列出校验值|

## 与电脑 ADB 的距离

|能力|本轮实现与取舍|
|---|---|
|选应用|主用户的主、次两个槽位。本人填入包名或点默认浏览器，可给主目标指定一个无参数公开 HTTPS 起始页。普通应用允许符合条件的系统浏览器或拆分安装。复核 UID、版本、更新时间、签名和入口。平台签名、共享 UID、Studio、识别出的系统敏感组件等不接入。导出程序保留更严格的运行库、权限和组件检查。|
|控制|`device_view` 启动或切换，返回 720 × 480 图片。`device_tap / device_swipe / device_text / device_key` 每次消费最新已交给模型的单次帧，最长 45 秒。公开 ASCII 1–120 字符，包含有限标点。导航仅返回、回车、Tab、删除、翻页。执行后须重新查看，派发成功不保证效果。|
|停止|配对后 3 分钟内发起任务，任务授权最长 15 分钟。退出前台、锁屏、任务结束、授权变化、停止或断连时撤销。切换关闭旧屏，不保留后台控制。配对码和临时身份不进入模型。本人可在无线调试移除 Studio-Device。|
|安全界限|仅私有屏，拒绝系统确认、账户、密码、付款、安装与锁屏操作。没有全局屏幕、任意 shell、无限键码、剪贴板、静默配对或权限提升。系统拒绝私有显示、窗口身份不符、保护窗口、解析失败时停止。普通应用只派发请求手势。未聚焦的严格导出程序仍有已披露的 (60,72) 按下与取消动作，按下可能触发处理。|
|已知局限|私有显示不能隔离既有登录态、联系人或网页历史。窗口标志、组件名和输入类型无法证明任意同 Activity 网页、自绘输入或下一瞬间画面安全。浏览器可重定向，起始页不限制后续域名。动态画面、厂商诊断字段、输入法和多窗口策略也可能导致拒绝。停止无法撤回已经发送的图片或已经落地的输入。|

系统无线调试配对和私有显示的启动限制由 Android 控制。[无线调试](https://developer.android.com/tools/adb#connect-to-a-device-over-wi-fi)和 [AOSP 多显示规则](https://source.android.com/docs/core/display/multi_display/activity-launch)。显示使用独占内容、非安全的虚拟屏，遵守安全窗口保护。[DisplayManager](https://developer.android.com/reference/android/hardware/display/DisplayManager#VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)和 [FLAG_SECURE](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_SECURE)。

## 架构变化

~~~text
用户 → 编辑器 / 工程命令行 → GitStore / DeviceRunner
内置 Agent → Koog 1.5.0 → TaskActions → StudioOperator
外部 MCP → 已配对的 StudioOperator
Android App Functions → StudioFunctions
这三条工具路径共用 StudioActionSchema 与业务校验
    ├─ StudioActions → DeviceRunner + runId
    └─ GitActions → GitStore + GitJournal
Chat / 分享导入 → 快照与变更校验 → 本人预览和应用

仅直装视觉 Agent 且本人已选择、配对并批准本任务
  DeviceSetup → DeviceTarget → DeviceAccess → DeviceExecutor
    → DeviceControlBackend → LocalAdb → AdbControl / AdbPolicy → PrivateScreen
~~~

Koog 保持唯一的模型工具循环，没有内置 MCP 中转。工具公开由 `StudioActionSchema` 生成，当前可用集还取决于授权、视觉和版本。默认内置 81，直装授权增加 5，外部 MCP 69，其中 68 同名，平台 25 个函数映射 29 种动作。Git 面板和命令行直接复用存储，不依赖模型。公开 Web 读取、源码库与 Computer Use 各自授权。项目内已更新 `AGENTS.md`、`README.md`、`docs/AI-ARCHITECTURE.md`、`AI-COVERAGE.md`、`AI-ACTIONS.md`、`AI-OPERATOR.md`、`AI-UPGRADE.md`、`DEVICE-CONTROL.md` 与 `GIT.md`。

## R1–R12 对照

原发现位置按 `cbc480fb` 的 `WEEKEND-REVIEW-2026-12-28.md` 编号。R4 有旧版实际失败，其他原风险以代码审查为基线。下面分别记录整改后的回归，构造中断状态或合成模型均不代表旧版曾发生用户事故。

|编号与原风险|落点与整改|实际检查和剩余缺口|
|---|---|---|
|R1 P1 自动审批漏讲 Git|`AiMenus.approval` 复用 `OperatorPanel.scope`，在选择时说明历史、差异、初始化、提交、切换、恢复和本人边界|`review-recovery.log` 检查真实说明控件和窗口，取消后仍为手动。没用真人账号切自动|
|R2 P1 不可信标记未参与后续判断|`GitActions.observe/needsReview`、`StudioOperator`、`StudioFunctions` 把历史、差异、应用画面与实际引入的源码纳入风险判断。跨任务保留工程待复核标志。构建与运行核对版本，另一个删除目标不能借用同名确认|`review-recovery.log` 验证来源和版本、跨任务、同名删除。合成自动范围依次请求 git_log 和 run，出现私密复核窗，取消后未启动。未用真实恶意网页或供应商|
|R3 P1 删除或推进引用途中中断|`GitJournal` 先原子发布旧工作清单、存档清单和旧引用，再保存与更新 HEAD。启动按引用选择回滚或保留。删除使用可定位的临时名。`ProjectStorage.init` 在待恢复时暂停清理。旧 removed-* 保留|`review-recovery.log` 在真实 JGit 双提交库重建引用前、引用后、删除改名后三种盘面并读回。未模拟物理断电、存储损坏或文件系统失效，恢复失败保留材料|
|R4 P1 桌面预览包被拒或选错|`studio_agent.py`、`test_operator_device.py`、`ApkExport` 增加精确包选择与保留包名。缺包名和未知包拒绝，不探测其他安装|`before-adb-package.txt / after-adb-package.txt` 及 `pyz-*.txt`。新旧候选解析通过，漏填及未知实测分别退出 1 和 2。邀请 URI 用 mock 验证，没有消费真邀请|
|R5 P2 撤权后仍占 Git 队列|`GitActions.Job` 处理排队、运行中断和过期回调，`StudioFunctions` 传播取消。`GitStore` 遍历及分块读检查中断，弱引用复用不可变二进制对象 ID，提交前在工作线程准备对象|`git.log / git-boundaries.log / git-wide.log` 验证撤销初始化和提交不发布、平台取消、工作线程中断后仍能继续查询。最终清单、恢复记录和引用仍在前台发布阶段完成，未测大库峰值和尾延迟，已生成无引用对象可能留存|
|R6 P2 首轮失败清空输入|`CodexPanel.Retry` 只在内存暂存文字，失败时检查同工作区和账号，输入为空才恢复。图片提示本人重选，不重发|`review-recovery.log` 使首次合成调用报错，原文字回到输入框。未恢复供应商流，杀进程后不承诺重填|
|R7 P2 私密窗覆盖不全|`StudioUi.protectWindow` 共用于审批模式、追加图片授权、配对及敏感对话框。普通编辑器可截图|`capture.log / review-entry.log / review-recovery.log` 检查普通窗与受保护窗、取消恢复。追加图片路径做代码核对，未用真实个人相册或逐机录屏|
|R8 P2 帮助超出注册集|`StudioActionSchema.guide`、`StudioActions` 与 `StudioOperator.deviceTools` 按授权及视觉过滤|`StudioContractChecks / device-tools.log / dex.txt` 核对默认、授权、撤权和 Play 排除。Play 未装机|
|R9 P2 放弃拉取后默认上游发生变化|`GitRemote.fetch` 只取对象和跟踪引用，`GitPanel` 在应用成功后记住地址。临时克隆仅携带自己的配置|`https.log` 以旧地址和回环新端点对照，fetch 后旧 URL 不变，推进后显式记住新 URL。含拒错凭据、非快进拒绝、桌面 fsck 及文件读回。未连接真实远端|
|R10 P2 旧任务可能拿到新运行日志|`DeviceRunner.ownsReport` 核对当前对象或完成时的完整 runId。`StudioOperator.waitForRun/collect` 发现错配只报替换|`GitChecks.editor` 同工程连续真实运行，分别检查运行中和结束后的归属，旧 token 不通过。未声称复现旧版特定轮询间隙|
|R11 P2 未知工具支持与支持混同|`ApiCatalog / ChatGptResponses / ModelProvider.toolTitle` 区分 `tools unknown`、`chat only` 和已声明支持。未知仍可尝试，不换供应商|`review-recovery.log / resp-review.log` 验证标题、目录、请求和故障路径，未验证真人模型能力|
|R12 P2 工程元数据单文件恢复只报通用错|`GitActions.status` 给出 `restorable`。`project.json` 提示核对设置或整版恢复，单文件操作不改草稿|`GitChecks.atoms` 改窗口设置，检查状态、拒绝理由和原草稿，并对照正常源文件恢复。|

## 证据分层和失败记录

|类别|通过的检查|不能据此推断|
|---|---|---|
|最终安装，UI 与实际显示|`open-review.txt` 记录最终包冷启动。`review-entry.log` 检查 AI → 通用设置 → Computer Use，Chrome 预填、第二目标、签名和取消。`review-browser.log` 有固定启动与输入的回执，`web-before.png → web-typed.png → web-find.png → web-scroll.png` 人眼核对查找高亮及滚动。`review-counter.log` 与 `counter-before.png / counter-after.png` 核对 00、01。计数器由同一工作树的先前测试迭代通过 ApkExport 实际编译和签名，x86_64，见 `review-export.log`|没有同机无线 TLS 配对、真实供应商图片上传或 Chrome 正常页证据|
|模拟授权与传输|`review-switch.log` 两个实际安装目标在替代会话及真实显示切换，拒绝旧帧、第三目标、错包与错显示，停止后无法再次查看。`device-tools.log` 用合成视觉模型和内存后端验证一次性帧和撤权。`device-input.log` 用仪器传输验证三次观察、滑动及 Hi42|未实测真机配对、厂商字段和真实 IME，未替本人同意系统或模型授权。替代会话未覆盖 LocalAdb 真连接下切换|
|真实执行器与合成供应商|`review-agent.log` 由 Koog 连续 7 次合成请求发起状态、初始化、选文件、提交和复核。夹具仅在初始化后设置本地虚构作者。独立重开 JGit，HEAD `99e6a16c386537e3462ee2890ac1a9e9ac07cabc` 只含 main.cpp，唯一差异为 other.cpp。`review-images.log` 验证两张纯色图片随一次合成请求按顺序解码且像素正确。`preview-foreground.log` 经 Chat 界面发合成 SSE，未带工具，生成草稿且未改原文|未用真实 GPT Pro 或 DeepSeek，也没有用户 Git 身份、远端或付费请求|
|平台和外部边界|`boundaries.log` 在真实索引逐项解析 25 个函数，验证手动导入、旧预览失效、编辑一致性及禁止授权。`git-boundaries.log` 通过未授权 MCP 拒绝、5 个平台 Git 请求取消、Exa 建议预填可改及取消、源码库确认撤回|未用真实外部 MCP 邀请、独立授权的 App Functions 客户端、Gemini 或真实 Exa 配额|
|本地开发|`git.log / git-wide.log / terminal.log` 走 Git 面板、控制台下拉、键盘及标准输入、选择性提交、分支、冲突与回读。`git-catalog.log` 和 `git-catalog-wide.log` 在竖屏和横屏分别完成 34 个示例 Git → ZIP → 编译或复用 → 运行。横屏 29 个图形工程中 1 个呈现回执为 0，28 个为 1000001003，另 5 个走非图形判据。图形看 vkQueuePresentKHR 成功，控制台看退出码，输入例另查 42|不代表每个示例均做了冷编译、全部交互或 ARM64 实机运行|
|源码库与媒体|固定地址下载 TinyXML2 11.0.0 与 Earcut 2.2.4 的 5 份源码和许可证，逐文件比对应用内 SHA-256 后组成本地 ZIP。`runtime-web-libraries.log` 断开对在线库接口的依赖，导入、冲突、错误哈希、移除与 Git/ZIP 往返，C17/C++17 输出面积 140，Aperture GPU 读回与独立参考全部 76,800 像素一致。`web-media.log` 真实 FD/IPC、合成 PNG、PDF、三个 MP4 帧及静音片段。`skills.log` 验证隔离、归档、预览和运行|未重测应用内在线下载全流程、任意大库、登录页或其他编解码器|
|构建及桌面|`agent-review.log` 47 项中 46 通过，未启用 Codex app-server。`resp-review.log` 离线 Responses 通过。`review-web.log` 强制重跑后 PublicWebTest 14 通过，LiveWebTest 4 跳过。`review-lint.log` 与 `lint-results-debug.txt` 为 0 错误、35 警告。`acceptance-probe.txt` 用 NDK 27.2.12479018 把验收单源码及加入 Earcut 头文件的版本分别编译链接至 ARM64 和 x86_64，核对 ELF 架构|未跑完整 Robolectric、线上 CI、真机 ARM64、三星无线、PICO 平面或沉浸双目|

### 没有算作通过的过程

- `review-chrome.log` 显示 `FirstRunActivity`。安全拒绝符合预期，Chrome 公共网页交互本身仍未通过。没有对首次启动流程继续点击或截图。
- `focus-experiment.log` 记录早期实验去掉聚焦预备动作后，导出程序第一次点按未改变计数。最终版本只在严格导出程序上恢复该动作。普通应用测试不使用它。
- `git-before-retry.log` 初次在横屏等待 3 个同时可见的复选框超时。`git-diagnostic.png` 显示已有 3 项改动，首屏只显示一行。改为查适配器数量并按路径滚动勾选，`git-wide.log` 横屏通过，回环 HTTPS 在竖屏复测。夹具恢复旋转方向。
- `boundaries-initial.log` 旧断言只接受 9 个函数，已补齐并按函数解析到实际动作。`preview-initial.log` 在英文镜像找中文「对话」失败，改用本地化入口并另测前台预览。旧长流程的后台、锁屏与重登未计通过。
- `git-catalog-initial.log` 和 `git-catalog-wide-initial.log` 曾将横屏首个 GLB 判成 run=false。实测日志 `glb-wide-present.log` 为 `1000001003`，`glb-wide-render.png` 可见飞船、帧率和原始回执。按 [Khronos VkResult](https://docs.vulkan.org/refpages/latest/refpages/source/VkResult.html)，VK_SUBOPTIMAL_KHR 表示仍能呈现，交换链与表面属性不完全匹配。原测试只接受 0，现精确接受这两种成功回执并记录实际返回值。保留原始失败，不改渲染代码。`catalog-prior-iteration.log` 仅作前一迭代对照。

### 重跑与交接

在独立基点应用补丁，准备仓库规定的公开 SDK、工具链与 Gradle 缓存。使用交付目录的 `review.gradle` 运行 `gradlew.bat --offline -I <目录>/review.gradle :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug :studio-web:test`。测试包另用 `-PstudioMediaFixtures=<媒体目录> -PstudioLocalLibraries=<本地库目录>`。这次媒体取仓库的 `tools/web-fixtures/generate.py`，Windows 上适配 FFmpeg 和字体路径。Play 对照独立用 `-PplayPreview :app:assembleDebug`。不同本地测试签名或重建不会保证 APK 哈希相同。复核本次交付请使用上表实际文件。

仅在空白无账号 AVD 执行仪器测试。测试入口为 `adb -s <已核序列号> shell am instrument -w -e exercise <模式> dev.vklab.lab.review.dec28.test/dev.vklab.lab.StudioAiChecks`，模式见同名日志及 `tools/review-fixtures/README.md`。HTTPS 用 `python -B tools/check_git_https.py <已核模拟器> --package dev.vklab.lab.review.dec28`。不在现有正式安装或私人设备运行自动化夹具。

下一步优先用本人干净浏览器和无线调试验证真实目标切换与撤权，再验证真实模型单文件提交、多图与真机运行。横屏交换链匹配与大库取消延迟保留为性能复核项。
