# 四入口业务覆盖和本人操作边界

[VicoFun 动作明细](AI-ACTIONS.md) 按业务动作统计，列出内置 Agent、外部 MCP 和 Android 16 App Functions 的字段、枚举与入口。内置 Agent 的实际工具集取决于任务、模型和授权。已停止提供跨应用设备控制。十一个浏览器工具只供内置视觉 Agent 使用，离线网页自测只注册它们和 `ask_user`。

下表列的是原子动作名。内置 Agent 普通任务默认列出 19 项，视觉浏览器任务 20 项，网页自测 12 项。外部 MCP 的 `tools/list` 默认有 20 项，包括 10 个直达工具、5 个分类工具和 5 个协议入口。通过 `op` 指定分类内的原子动作。内部用 `tools(name)`、外部用 `inspect` 查参数。旧桌面 1.0 保留八个入口。详见[工具调用和兼容性](AI-OPERATOR.md)。

内置入口同时提供两种模式。Agent 可执行操作，Chat 和手动分享同属非执行式协作。表中“对话 / 分享”列描述可交付内容。Chat 由 VicoFun 向所选模型发送，手动分享由用户指定接收方。它们都不能替用户操作编辑器。

## 本轮改动的权限与结果核对

| 操作 | 授权和范围 | 结果与失败处理 | 回归入口 |
|---|---|---|---|
| Android 16 App Functions 写入 | 保留 Android 调用资格及调用方授权。对同一工程版本再检查写入风险，已选 README、Skill 或不可信 Git 内容需要本次确认 | 未选文档拒绝。确认期间切换目标、撤权或取消不写入。单次批准不增加持久授权 | `LinkChecks.functions`、`ActionPolicyChecks` |
| 独立网页自测 | 仅单独输入“网页自测”或“browser demo”等本地练习指令时使用 12 项浏览器及提问工具。任务不发送工程快照、历史、日志或 Skill | Codex 使用只读空目录及临时线程。ACP 双向切换时新建会话，先验证本人的选型，禁止旧会话绑定。普通浏览和混合请求继续用完整授权菜单 | `cli-proof-browser-only`、`cli-proof-acp`、`cli-proof-dispatch-browser-openai`、`cli-proof-adk-gemini` |
| 资源预算与媒体 | `LocalContext.Budget` 限制已授权工具及其字段，在同一任务固定。文件输入由协议支持、模型声明、视觉能力和用户授权共同限制 | 缺少证据时禁用对应附件。发送前复核，能力变化中止。默认模型明确不支持工具时等待本人改选 | `LocalAtomicChecks`、`ProviderContract`、`ChatGptDriverChecks` |
| Termux 连接与下载 | 用户点击安装或在原厂终端确认。下载与配对独立。只从官方地址获取，校验压缩包、二进制和版本 | 握手或校验失败即停止，重连先核对已有文件。未完成 Google 授权不发起推理 | `AcpWizardChecks`、`AcpDeviceChecks`，另用真实终端验证 |
| 平面预览的 60 FPS 档位 | 复用已有运行、帧率、暂停、恢复、截帧和导出操作 | 不支持 VR 的预览按累计截止时间等待，暂停恢复或交换链重建后重新计时。支持 VR 的会话、空间面板和其他档位沿用原节奏。编辑器与导出 APK 分别核对实际呈现间隔 | `frames`、`viewport`、`glb`、`vr-rate`、`vr-switch`、`apk-xr`，另安装导出的 GLB 示例核对旋转和恢复 |
| 本地 4B 模型（含个人 ARM64 候选版） | 用户从内置 AI 菜单选用，无需 CLI 组件。在前台手动下载或导入指定 GGUF、调整窗口和删除。Agent 复用 ADK、审批及原子执行器。4K 提供 list、read、edit、build、log、run。首个请求附当前工程的文本源码路径首页，list、read 支持 offset 续读。8K 增加 state、find、write、execution_status。Chat 无工具。外部 MCP、分享和 App Functions 未增权 | 显式下载权重需要网络，推理无需云服务。完整验收包保留 INTERNET 并单独采集测试 UID 流量。拒绝图像、未就绪、超窗、重复 ID、截断和异常终态。停止取消本机推理，任务结束释放模型 | [安装、隔离与复验](../tools/local-llama/README.md)。主机合成测试、真实推理和未验组合分列 |
| 个人 ARM64 版安装和选用 Codex CLI | 使用 `-PphoneArm64 -Plocal4b -PlocalCodex -PcliProduct` 构建宿主。本人通过 Android 安装、升级或卸载独立组件，从前台启动任务。核对包名、签名级权限、同一签名、不同 UID 和协议版本 | 宿主不含 Codex JNI。组件缺失或校验失败时提示不可用，ADK 和本地 4B 仍可选。卸载清除组件会话，保留编辑器工程与已保存的对话 | [构建与协议](../tools/cli_runtime/README.md)、[设备脚本](../tools/cli_runtime/device.py)的 `absent`、`pair`、`remove` |
| CLI 工程读写与恢复 | 同账号可见会话支持多工程。原生镜像每批锁定具体工程和修订。只同步获准的工程文本，私有文档、二进制资产和用户 Skill 留在编辑器 | Agent 打开或新建工程后同步。本人切换工程须先读 `state`，拒绝旧回执、越界和冲突。核对新增、删除、改名、撤销重做、编译和运行。恢复时另核对工作目录与 MCP 注册 | `CliDraftChecks`、`CliDeviceChecks`、`CliCancelChecks`。设备场景含 `projects`、`visit`、`draft`、`native`、`resume`、`cancel`、`reap` |
| CLI 连接与模型 | 登录后按本人账号目录选择型号。切换 Agent 或刷新目录不自动换型号。个人版 Codex CLI 支持 OpenAI API、ChatGPT 订阅、DeepSeek 和 GLM 标准 API 的 Responses。GLM 配置并解锁 Key 后提供两个免费预设及手填型号，不探测推理 | ARM64 真机已单独验证 V4 Pro 文本与工程工具、Flash 原厂 Code Mode 和最终答复。Flash 需同签 v12 以上组件。模型缺视觉时保留文本编程能力，不静默移除附件 | `openai`、`deepseek`、`flash`、`image`、`child`、`shell` 为模拟响应入口。云端识图及订阅权益另验。[运行时与验证边界](../tools/cli_runtime/README.md#厂商与数据范围)包括系统 Shell 和 Code Mode 辅助程序，Git 复用工程事务，运行组件 14 可选[共享搜索包](../tools/cli_runtime/TOOLS.md) |
| [Antigravity](ANTIGRAVITY.md) | 本人授权的原厂 Android CLI。使用固定工作目录和每任务独立的 vf MCP 授权。模型变化停止，不回落到其他账号 | 原厂 1.6.7 已验证初始化和未授权返回。合成会话核对选型、自动和手动审批、修改编译运行、撤销、切换工程与过期请求 | `AcpChecks`、`AcpDeviceChecks`，不分发 Google 二进制，真实登录后另验 |
| 个人版手动更新 | 沿用宿主检查更新入口，宿主、运行组件及工具包按已装版本、签名、协议和依赖检查下一步 | 只展示兼容组合，取消重新读取。无授权不下载，系统确认安装。QA 默认隔离 | `GithubReleaseTest`、`RuntimeUpdateTest`、`cli-proof-update-menu` |
| ChatGPT 登录、动态注册、重新授权与退出 | 仅限启用套餐的非 Play 个人版。本人阅读说明后直接进入官方授权。应用只使用一个订阅账号，不列出其他注册 | 账号显示经验证的遮罩邮箱，无法取得时显示「已登录」。旧版其他注册和历史保留。登录不发草稿，未授予套餐不推理。退出仅清当前账号的凭据和历史，远端撤销未确认时到 ChatGPT 设置断开 | [离线身份测试](AI-UPGRADE.md#升级短测)、`login-stop`、`driver-account-read` 及[本人核对路径](AI-OPERATOR.md#本机-chatgpt-接入范围) |
| 套餐请求与后台同意 | 仅当前会话和本人选择的内容。本人在「后台继续任务」同一个开关中确认当前账号可后台传输，自动审批不会代为同意。计费不自动切到 API | 未授权时离开前台停止请求。在通用设置中明确授权当前账号后，可延续已启动任务的模型请求、工程读写和编译。网页、交互和审批仍限前台。关闭后释放后台服务，前台任务离开时停止传输，返回不自动重发。当前授权的选择在应用重启后保留，新的授权须重新同意 | `preview-foreground`、`driver-ui-plan-background`、`test_chatgpt_auth.py`、`test_chatgpt_responses.py` |
| [问题反馈](FEEDBACK.md) | 内置 Agent、MCP、AppFunctions 可按原有界面授权发现更多菜单并导航到空白表单。表单内容、提交、导出和系统确认只供本人操作。Chat 和分享不提交 | 只须描述，附件默认未选。预览并确认发送才检查服务。只有校验成功的回执显示编号。拒绝过期预览、占位响应和重复提交，取消不自动重发 | `feedback`、`feedback-frame`、`tools/test_feedback.py`、Worker 合成协议 |
| 标准 API 自定义模型 | 由本人从现有模型列表末项输入 ID。订阅无此入口，未授权 AI 代选付费渠道 | 确认不触发推理。按厂商与 Key 保留，刷新后采用明确的目录限制。未知图片能力、非生成模型和未支持的 Codex 组合拒绝发送。GLM 的「默认」仅用免费预设，过载不切换 | `driver-account-models`、`driver-ui-glm`、`ProviderContract` |
| 厂商选择、API Key 与历史 | 「内置 AI」选择厂商和接入方式，齿轮只显示当前厂商设置。每厂商一把 Key。OpenAI API 可与一个 ChatGPT 订阅账号并存。只有本人可登录、显示、复制、移除和解锁 | 系统验证完成后在本机加密保存。已登录密钥遮罩只读，移除后才能换 Key。主动复制标记敏感。历史、选中会话与待恢复回复按厂商和密钥组合或 OAuth 身份隔离，移除 Key 保留历史 | [账号合成测试](DRIVER-DEVICE-TESTS.md#隔离服务和模型连接) `driver-account-seed`、`driver-account-read`。实际设备保护与解锁另验 |
| 审批默认值和持久选择 | 新安装或没有明确选择时默认自动审批，已有选择保留。仅本人从 AI 顶栏「权限」改档。AI 工具无权列出、点击或修改审批选项 | 重启只恢复选择，不恢复旧任务授权。切换档位撤回旧执行权限。账号、系统权限、扩大数据共享和需要本人确认的高风险操作仍受保护 | 在[普通手机隔离包](DRIVER-DEVICE-TESTS.md#审批选择与重启)用 ActionPolicyChecks 核对全目录、别名和工具组，使用 cli-proof-dispatch-browser、cli-proof-dispatch-queries 及外部 mcp-scope 核对实际入口。依次运行 `approval-default`、`approval-manual`、`approval-auto` |
| 启用套餐的非 Play 个人版中 Codex 使用本人 ChatGPT 套餐 | 只在用户选择的套餐会话、模型目录、工具和前台授权内执行。与对话、ADK 复用连接，其他账号与外部入口不继承权限 | 模型按钮单行显示已解析的实际型号和本人选定的思考强度，展开菜单显示套餐及管理用量入口。明确授权后可在后台继续请求及已授权的非界面操作。HTTP 200 按正文识别事件流，完整结束并核对回执后才允许调用。拒绝网页、单段 JSON、错误流、截断、停止和过期请求，不自动重发。错误只显示本地分类 | `driver-ui-plan`、`driver-ui-plan-background`、`driver-auto-codex`（合成身份与响应）、`CodexTransportChecks`、[隔离构建](CODEX-ISOLATED-BUILD.md) |
| 运行中补充要求 | 本人在当前任务发送。图片须在模型能力和授权范围内，补充不扩大工具权限 | 编译运行期间保留原任务并核对后续请求。Codex 在原转次接收文字和图片，逐请求核对补充的顺序和次数，拒绝过期写入。原转次结束后未接收的补充留在输入框，等待主动发送。显式停止、撤权或手动换工程时拒绝旧调用 | [驱动设备测试](DRIVER-DEVICE-TESTS.md)中的 `driver-adk`、`driver-codex`。个人 CLI 另用 `cli-proof-steer` 检查文字补充 |
| Claude、Gemini API | ADK 使用本人所选的连接。纯对话无工具 | 双图按序返回，签名与调用 ID 配对。缺少必需签名、参数不完整或断流时禁止执行 | [供应商协议验证](PROVIDER-COMPATIBILITY.md)、`ProviderContinuationChecks` |
| 内置 Agent 驱动选择 | 默认 ADK。Koog 驱动和依赖已移除，旧 Koog 选择迁移到 ADK，保留审批选择与对话历史。内置 AI 菜单列出对话、Agent · Codex、Agent · ADK。在菜单查看当前选择及不可用原因。只在前台空闲时切换，不授予账号、工程或审批权限。MCP、AppFunctions 不继承驱动的会话 | 保留已选历史、附件和草稿。默认型号解析后显示原标识。两边兼容时沿用所选型号，改用其他型号须先确认。手选试用不触发额外推理。运行中先停止，加载或能力检查失败时明确拒绝。纯对话无动作接口 | `driver-picker`、`cli-proof-model-switch`、`cli-proof-astra-model-label`、`DriverChecks`、`AdkChecks`、[驱动与供应商](AGENT-DRIVERS.md) |
| 全局工程及标签管理 | 内置任务、MCP 执行、AppFunctions 界面授权涵盖全部本地工程。只读 MCP、对话和分享无管理权 | 免单独勾选。手动切换后 Agent 和 MCP 先查 `state`，AppFunctions 重新 `ui_list`。阻断旧操作，延续用量统计，后台或撤权后拒绝执行 | `ComposerFlow.mcpGlobalWorkspaceAndStaleCommands`、`PlatformFlow.uiWorkspaceScopeAndTargetRefresh`、`test_agent.py` |
| 示例源码与可编辑副本 | 共用 samples 只读示例，Agent 与 MCP 另用 sample 建立副本。AppFunctions 的 samples 单独授权。Chat 不调用工具 | 只接受当前包的目录 ID 和实际文本路径。拒绝私有稿、文档、越界与二进制。分页不会解除工程手改保护。未变示例副本可直接返回，暂存期间保护同名目标与唯一恢复副本 | StudioContractChecks、ActionPolicyChecks、FunctionContractChecks、LocalAtomicChecks、cli-proof-samples、mcp-scope、functions |
| 工具操作与回执摘要 | ToolSummary 只在编辑器内显示，按已有调用 ID 或回执关联，MCP 和 AppFunctions 各有独立记录 | 仅展示受限对象名、数量、位置和结构化结果。省略源码、替换原文、搜索词、命令正文、URL 和错误原文。摘要不写入模型消息 | TaskActionChecks、DocumentChecks、并行 SDK 与合成任务 |
| 登录目录变动 | 同一登录刷新失败提示并保留上次完整目录，换登录清空。分页冲突优先遵守明确限制 | 默认或推荐型号缺失时不补位。等待期间目录变动拦截旧请求。手选未知工具能力与图片附件权限分别判定 | CatalogChecks、ProviderContract、cli-proof-model-switch、test_chatgpt_responses.py |
| 暂存 B、查看 A、返回 B 合并 | 内置 Agent 和已获执行授权的 MCP 用 `open`。AppFunctions 由同一调用方通过已授权的工程列表操作。三者共用 `ProjectVisit` 校验 | 通过 `returnProject` 定位原工程，恢复手改和标准输入。存档冲突时停在 A，保留恢复副本。返回后先重读手改文件，拒绝盲写和其他调用方接管 | Robolectric 合成调用。MCP 回环 `mcpUnsavedDraftRoundTrip`、`mcpRejectsChangedSavedProject`，Android 16 服务 `uiDraftRoundTripAndCallerIsolation`、`uiDraftConflictAndRevocation`。独立应用的系统授权另验 |
| 新名称、桌面启动和升级 | 保持原安装身份。原工程、协议及历史记录沿用原键 | 核对中英名称、示例和生成物。错误包名、错标签或缺 ABI 时校验失败 | `verify_studio.py apk`、`verify_play.py`、`upgrade-seed`、`upgrade`、`play` |
| 任务持续执行 | 内置 Agent、MCP 和 AppFunctions 均不读取旧限额，也不提供调整工具 | 旧配置不能中断任务。后台、撤权、取消仍执行各入口的检查。只返回实际用量 | `SharedChecks`、`PlatformFlow.oldTaskPreferencesCannotEndAnAuthorizedSession`、`ComposerFlow` |
| 改名与删除 | 遵守当前范围和本人选择的审批模式。自动审批也要核对操作及目标 | 否定、询问或歧义无法直接执行。改名回滚先校验清单、草稿及目录，提交后如收尾失败则保留新名并提示重试 | `SharedChecks`、`runtime-rename` |
| 分享 ZIP 和带原生库的工程 | 导入沿用用户选择及预览校验。文档和运行文件不因导入进入模型上下文 | 核对单层目录和根目录的库字节、ABI 和移除结果。过期编辑拒绝覆盖 | `AiPackageChecks`、`skills`、`boundaries` |
| 纯对话未读工程恢复 | ChatGPT 与各 API 账号的待恢复记录由原账号读取。启动清理只检查记录是否存在 | 有待恢复记录时暂缓清理，避免丢失未读工程引用的资源。记录处理完后，下次启动可清理过期且无引用的对象 | `PlatformFlow.pendingChatAssetsSurviveStartupCleanup` |
| Agent、纯对话及人工接力 | 只延续当前账号选中的文字会话。纯对话不执行工具。撤回限当前内容仍匹配的任务 | 核对代码附件、真实发送内容、草稿变动、撤回和 ZIP 重建。旧回复不能静默覆盖新工程 | `preview`、`runtime-handoff` |
| 浏览器续看、书签、清理 | 只在内置浏览器授权范围。逐一核对意图、动作及书签编号，续看还需同一会话、接收方和页面 | 关闭共享页不能直接读私人回落页，目标或文档变化后重新核对。敏感页拒绝 | `ControlLabChecks`、`BrowserLaunchChecks` |
| 工程终端、运行文件和个人 sh | MCP 和 Agent 共用工程动作。AppFunctions 按调用方和函数授权。个人终端不开放，审批始终本人操作 | 核对命令目录、日志和输入隔离。冷启动只回收可辨认的过期工作目录，保留输出和链接目标 | `terminal`、`runtime-documents`、`runtime-recovery`、`boundaries` |
| MCP 分类与平台映射 | 维持原协议名和旧调用兼容。不向外部发布内置专属动作 | 核对 5 个分类与原子动作映射，拒绝错误分类和未知授权字段。平台声明逐项解析 | `test_agent.py`、`codex_mcp_check.py`、`boundaries` |

回归入口包括合成请求、设备测试及静态校验。用旧版偏好验证长任务时，分别检查内置 Agent、MCP 和 AppFunctions 的操作能否继续、用户是否仍能停止或撤权。详见[用量与执行边界](AI-LIMITS.md)。

## 从一句话验收整个界面

[界面源码清单和复跑方法](CONTROL-COVERAGE.md)逐类列出普通操作、回执、必须本人处理的部分和未测项。

用户只在对话框输入或口述要求。每个常规 UI 操作都应有可发现的等价动作。先查分类工具，缺少直达动作时用 editor 的 ui_list 查找控件，按 next 传 offset 翻页。每次只用最新一页的 target。执行后读回状态，异步任务等到结果可核对。受保护的审批、权限与系统确认始终由本人完成。没有可用路径的普通按钮必须登记为缺口，不能把展示一个页面当作完成操作。

| 操作 | 入口和验收 |
|---|---|
| 页面导航与工具栏 | editor 的 view 和 ui_list、ui_click、ui_long、ui_scroll、ui_input。内置 Agent 可用 view 的 terminal、console 切换终端与程序输出，state 返回 terminalVisible。任务终端只显示本任务产生的工程命令结果，不能回读个人终端。 |
| 浏览器窗口和标签 | browser_window 控制全屏、小窗、收起、恢复、移动、前进、后退、电脑版、手机版、声音、关闭、请求清除数据。browser_tabs 查询、新建、切换、关闭、全部关闭。browser_bookmarks 收藏、查看、在新标签打开、移除。授权窗禁止工具点击。 |
| 地址与内容 | browser_navigate 执行地址输入及前往，browser_reload 刷新。浏览器内可用截图、点按、长按、滑动、输入、键盘和缩放，查看新画面核对。 |
| 仍需逐窗核验 | 个人终端的交互式 sh 会话、Git 远端管理、运行文件面板及部分设置仍有只能人工完成的流程。系统选择器、身份验证和审批不由通用控件替代。 |

## 从界面反查操作

| 手动流程与源码入口 | 内置 Agent | 外部 MCP | Android App Functions | 对话 / 分享 | 验收和仍需补齐 |
|---|---|---|---|---|---|
| AI → 通用设置 | 后台继续任务、AI 任务常亮 | 仅本人 | 无 | awake、driver-ui-plan-background、cli-proof-astra-background | 登录、旧默认值和自动审批不授予后台使用套餐的权限。显示当前账号实际选择。 |
| ⋮ → 浏览器（WebDock、PersonalWindow） | 新开窗口、操作任务标签或申请继续当前标签 | 无 | 无 | 无 | [统一网页窗口](DEVICE-CONTROL.md#统一网页窗口)。本人授权前不得读取现有标签。检查独立配置、手机和电脑布局、共享标签的直接输入、旧画面失效、任务暂停与恢复、收起和退出。 |
| 内置浏览器 | browser_open、browser_navigate、browser_reload、browser_view、browser_click、browser_type、browser_scroll、browser_key、browser_tabs、browser_window、browser_bookmarks | 无 | 无 | 无 | [内置浏览器](DEVICE-CONTROL.md#构建和权限)可直接向视觉 Agent 发任务，无需打开设置。手动审批时核对站点、会话网络与接收方。验证自动审批公开网址、可拖动小条、跨任务续看、同源、文档变化和旧画面失效。 |
| 工程 → 当前名称或列表菜单 → 重命名 | rename_project(name,to) | 无 | 无 | 无 | 保留存档与工作稿差异、标签、排序、运行文件、Git 目录与已有快捷方式标识。冲突停止。 |
| 右上角 ⋮ → Git（GitPanel、GitStore） | `git_status` 等 13 个本地动作及 `open_git` | 同名动作 | `gitStatus` 等本地动作及 `openGit` | 工程文件不含 Git 仓库 | [GitChecks](GIT.md) 核对本机状态与交接。读写按任务授权，身份、远程操作和删除历史由本人处理。 |
| 控制台 → 终端（StudioTerminal、TerminalActions、ProjectFilters） | 14 个 terminal_ 动作和 git_changes，复用文件、Git、构建、运行 | 同名工程工具 | 单独的查询、目录、保存和 gitChanges，无通用命令入口 | 不含终端历史 | 检查 [终端与工程工具](GIT.md#终端与工程工具)、按调用方隔离目录、私有文件拒绝、管道与标准输入分离。 |
| 终端里的 Android sh | 无 | 无 | 无 | 无 | 仅限本人。核对应用 UID、伪终端、临时副本、Clang、Ctrl+C、退出与回收。 |
| 工程页新建、示例、打开存档、另存（ProjectPanel、Examples） | `new samples sample projects open save` | 同名动作 | `ui_list` 后 `ui_click` 对应工程行，按回执重新获取控件 | 用户选择完整工程、确认载入 | 已有存档可暂存一份草稿，返回时校验存档版本。手切后先刷新状态，拒绝旧目标。校验另存名称冲突。 |
| 更新同名存档、恢复、丢弃、删除（ProjectPanel、StudioActivity） | `overwrite restore discard delete_saved` | 部分控件，未开放同组直达动作 | 授权控件，保留危险操作核对 | 载入前对比与备份，不能指定覆盖存档 | 区分当前草稿和命名存档。破坏性动作需审查存档范围、界面确认和撤销能力后再扩大直达范围。 |
| 标签、过滤、排序、固定快捷方式（Tags、LibraryOrder、ProjectShortcuts） | `tag`、`projects(text)`，排序用 `order` | 获准操作后可用 `tag` 查询、增减单项关联并用 `projects(text)` 筛选 | 界面操作授权覆盖全库，换工程须重新列控件 | 不传标签或授权 | `projects` 按当前存档顺序分段检索，未命中也要检查 `next`。不会修改本人的界面筛选。按名称或示例 ID 排序后读取 movedTo 和 items。全局删除和重命名标签未加入外部工具。系统桌面固定步骤本人确认。 |
| 工程窗口设置（ProjectPanel、WindowSettings） | `state.windowDefaults`、`window` | 同左 | 控件 | 完整工程可带默认值 | 用 `target` 选择一项工程默认值，`old` 必须匹配现值，`text` 必须符合该项取值范围。复用工程草稿、备份和差异，不改系统设置。 |
| 文件树展开、增删、移动、读取、查找与替换（FileExplorer、CodeSearch） | `tree list stat mkdir move remove read find select edit write` | 同名动作 | `listFiles readFile edit` 及授权控件 | 版本化替换或完整工程 | 首次读、手改后重读、唯一匹配、错误路径、二进制和目录边界。不会模拟点击替换按钮绕过编辑校验。 |
| 选区、撤销重做、差异、任务前草稿（CodeEditor、FileDiff、TaskChanges、ChatFeed） | `selection select_range undo redo diff`，整次任务撤销由用户点 | `selection`，`diff` 仅限当前工程和本次操作授权，重载清空 | 只读回当前内容或使用控件 | 导入前显示变动与缺失文件 | 整次还原前核对任务后快照。各入口的编辑按工程共用历史，确认应用的同工程回复、还原草稿和多文件变更均可撤销。内置 undo/redo 逐路径核对手改，拒绝跨到文档、资源或设置。外部无权读历史。见 `draft-undo`、`editorHistory*`、`uiDraftRoundTripAndCallerIsolation`、`mcpPairingConcurrencyAndReadback`。 |
| 图片、音频、资源名、导入或替换资源（FileExplorer、AudioPreview、AssetImport） | `image audio stat` 与 `handoff` | `image audio stat`，资源导入交接 | 部分控件 | 附图对照，正式资源随工程交付 | 资源名和可预览内容分开。系统文件选择、受保护资料和外发授权留给用户。 |
| 公共资料（WebResearch、studio-web） | `web_fetch web_search`，内置 Agent 通过 `tools(name=network)` 发现并选择 | 客户端自行检索，不转发 | 不开放 | 无工具执行权 | 本人贴入直链可只读或预览，媒体另经本人决定是否发送。可按任务改写公开词并多次检索，继续读命中正文。回执区分命中与已读，离开前台撤权。见[资料范围](WEB-MEDIA.md) |
| 工程 → 第三方库 | library_list、library_import、library_remove、stat | 查询清单和文件 | 无库专用映射 | 支持随工程包传递 | 固定 HTTPS 清单或本人选 ZIP、.so。按源字节校验哈希和 ABI，导出按实际依赖打包。详见[操作指南](WEB-RESEARCH.md)。 |
| 文档、Skill、附加与分享范围（SkillPanel、ProjectSkills） | `skill_list skill_read`，选中的内容才能使用 | 只按已开放的外部范围 | `listSkills readSkill` | 用户可选择带哪些资料，冲突时决定保留或合并 | 区分普通源码、私有文档和被授权的正文。须核对文件树、选区、diff、压缩包和 UI，不能扩大资料范围。 |
| 帮助、SDK、Vulkan / OpenXR 能力、诊断（StudioActivity、SdkHeaders、CapabilityReport） | `help tools sdk_list sdk_search sdk_read capabilities log` | 同名动作和 `inspect` | `diagnostics` 和部分控件 | 用户选附日志、环境说明 | 只有 APK 内 SDK 搜索和读取能够重叠。设备报告、工程读取、控件和 Skill 查询均串行。 |
| 标准输入、帧率、保存编译、试跑及停止（StudioUi、DeviceRunner） | `input stdin fps build run play pause resume stop execution_status log` | 可设置输入和帧率、构建、运行、轮询、停止。不能读取完整标准输入 | `build run status diagnostics`，分别检查范围 | 无执行权 | 内置 Agent 新任务开始先保存，任务内的编译试跑仅用草稿，autoSaved 为 false。按 ID 核对草稿、存档读回、编译及是否真的执行。仅编译无程序退出码。 |
| 平面视口、全屏、触摸、画面、VR（Viewport、XrVisit） | `view tap frame`，VR 交接 | `view tap screenshot vr`，受头显和运行时约束 | `tap` 仅限当前运行视口，多指字段共用校验 | 用户可附图 | 外置 `run` 仅允许 `rebuild` 和通用说明。手势发送后以画面或日志验证，平面截图不能证明头显渲染正常。 |
| 输入副本、运行产物、另存（RunFilePanel、RunFiles、RunOutput） | `output_list output_image output_stat` | 同名动作 | 可按授权读诊断，无输出目录授权 | 用户主动交换 | 必须本人同意分享本任务最近一次成功运行的名称与缩略图。不能读取手动运行、输入目录、临时文件、链接或其他实例。可读回字节数与 SHA-256，未开放任意文件正文。 |
| APK 配置、签名和安装（ApkManifestPanel、ApkExportPanel、ApkInstaller） | 工程文本编辑、`apk_status` | 同名动作 | 普通工程文本读取及局部替换 | 交换工程 | 可检查清单语法、声明权限及是否正在构建。可核对导出阶段，最终签名预览由本人检查。密钥、签名身份、替换应用、平台许可和实际安装需本人。 |
| 应用语言、运行确认、账户、语音、隐私、问题上报（StudioActivity、AiMenus、PlayPrivacy） | settings、conversation 和普通控件 | settings 和普通控件 | 同左，按调用方范围 | 无控制指令 | 切语言后重新检查 activeLocale 与 applied。审批、信任、登录、账号、系统授权、发出报告和隐私设置始终需要本人。不得用自动审批改变这些边界。 |
| 内置 Agent 驱动和模型选择 | 本人选择。默认 ADK。普通直装版保留 Codex JNI 回退构建，个人 `-PcliProduct` 版仅通过可选组件运行 Codex。Lite 与 Play 均不含 Codex | 外部客户端自行选择 | 调用方自行选择 | Chat 沿用原连接。手动分享不启动驱动 | 工具不能替本人更改账号或代理。运行中锁定，拒绝不支持的连接、过期调用和断流。回执含驱动、模型和用量。见 [驱动说明](AGENT-DRIVERS.md) |
| AI 输入、附件、历史、语音和停止（CodexPanel、ChatFeed、OperatorPanel） | 本人启动或补充，`ask_user recall conversation` 仅限本次任务和授权会话 | 客户端管理自己的对话 | 调用方管理自己的对话 | Chat 允许未应用草稿追问，分享用文件或文字交接 | 不允许工具操作自身或其他 AI 的账号、登录、同意、输入或发送。厂商 API 图片不适用时，可取消保留原图或本人明确移除并在同型号下继续，告知模型未发送图片。可恢复工具错误交回驱动，已提交的请求不隐式重发。见 `cli-proof-partial`。统计用量，不提供任务上限设置。 |

## 接口约定

- `StudioActionSchema` 定义字段、可见性和并发属性。内置原生工具通过 `TaskActions` 直达 `StudioOperator.Session`，不建立 MCP 邀请、端点或本地网络连接。MCP 直达工具和 `operate` 走同一执行路径。客户端不能通过提供名称、额外字段或 URL 进入内部范围。外部配对、读取、执行与存档管理互不替代。
- `StudioFunctions` 保留 API 36 的平台服务和静态索引。参数仍是 Android 的 String / Long 单值数组，平台提供调用方身份，服务核对目标包、函数范围、界面授权、前台有效性和取消状态。普通读取和修改经 `StudioActions`。UI 和触摸额外校验当前界面目标或运行中的视口。适配层的单段输入文本上限为 1200，源码和日志按 1800 字符分段。修改只接受唯一匹配的局部草稿替换。构建和运行复用 `StudioActivity.startForAi`、`DeviceRunner`，手动审批对当次操作有效。
- `AiPackage` 和 `SharePrompt` 固定所选内容与开发规范。`Project.chatReply` 及 `Project.incoming` 校验回复，`Project.applyEdits` 先暂存全部修改，失败时保留原状。`previewImport` 和 `reviewImport` 共用缺项提示、差异、备份、版本与前台复核，确认后再载入。完整工程可另存。选择代码不等于授权发送私有文档。
- `StudioControls` 在列举和执行时复查窗口、控件及其父级、敏感输入、调用方和工作区。未知窗口返回 `userRequired`。手动审批中的风险窗口也要本人操作。已确认的普通操作应优先增加有参数校验的动作。账户、系统授权、运行信任、权限与跨应用选择不能通过注册更多窗口放开。
- 工具授权只约束 VicoFun 的操作接口。图形及 Spatial 程序运行后可访问应用数据和网络。必须保留执行前的信任与权限提示。当前验证不能证明对任意不可信本机代码的进程隔离。

## 缺口与优先级

1. **先验证设备行为**。在干净的 Android 16 环境执行 AppFunctionManager 的注册、独立调用包、后台撤权和运行。核对控制台输出及真实视口。宿主测试没有经过系统调用方认证，也无法证明 Gemini 语音联动。
2. **普通业务缺口**。排序和部分编辑器设置目前依赖受控控件。优先补可读取的 APK 构建阶段、非图片产物的有界检查，再评估面向平台的搜索和差异接口。当前只为已验证的普通窗口提供 `ui_list` 目标。遇到未知窗口先区分缺失业务映射和必须本人处理的弹窗。
3. **继续由本人完成**。批准连接、选择或切换登录、改变审批模式、系统文件选择或权限、签名安装、对外发送和更大隐私范围不做通用点击兜底。对外开放存档删除、覆盖和编辑器撤销前需先解决任务前操作历史、作用域和可恢复性。

## 验证证据

个人版可选 CLI 的[验收场景](../tools/cli_runtime/README.md)覆盖同签名升级、无组件、配对与移除、原厂 Code Mode、子线程读取及恢复、嵌套 MCP、附件原文、编译撤销与中断恢复。验证时分别记录设备上真正执行的操作和合成的模型回复。外部 MCP、AppFunctions 与手动分享不新增权限。历史回放不能产生工具授权。组件 10 及以后的宿主验收还须检查对应的 CLI 链接图、许可搜索和未配对时的 ADK 入口。

| 场景 | 本次已验证 | 设备验证入口 |
|---|---|---|
| 内置 Agent | `ComposerFlow` 从模式菜单发送。读 17、改 42、读回、保存并编译。单独检查手动拒绝、自动模式、登录代次、同名重载、后台暂停、补充、过时批次、Stop 和用户回答。 | `agent-permissions`、`agent-draft`、`agent-flow`、`agent-run`、`providers` |
| 公开图片、PDF 和短视频 | `PublicWebTest`、`ComposerFlow.webMedia*`、`ProviderContract`、`WebMediaChecks`，覆盖内容和字节限额、拒绝、撤权、仅文字及经核准的 ADK 附件。 | [平台测试](WEB-MEDIA.md)，系统解码服务和本人模型连接需设备核对 |
| 公共资料与工程源码库 | `ComposerFlow.web*`、`library*`、`OfflineLibraries`。合成模型请求与可选真实资料访问分别标识，覆盖无清单本地 ZIP、移除、哈希与归档拒绝。禁止公共读取后走本地预设文件、整份工程重导入、冷编译及错误对照。 | [试用步骤](WEB-RESEARCH.md)，套餐登录及设备运行另验 |
| 多图和运行产物 | 选择、删除、顺序、放大、初始及补充图片、工具调用 ID、非视觉本机预览、ZIP / JSON 和只读 URI。以合成的运行完成事件检查输出分享、拒绝、链接、错误后缀、实例切换。 | 运行一个生成两张 PNG 的临时工程，核对实际像素、运行 ID 和授权。 |
| 对话与手动交换 | `chat*`、`sharedRepliesAndManualImport` 经过实际服务、预览或粘贴。旧响应、过期补丁、失败原子性、私有文件保留、单独另存、备份、后台回复、拒绝权限指令。 | `preview`、`boundaries`，另用系统接收应用核验多图和 ZIP。 |
| MCP | `BridgeFlow` 使用 VicoFun 真实授权弹窗与回环 HTTP。一个会话先发字符串 ID，再发同值整数 ID，后者先返回，并发期间写入失败。直达图片、编辑与兼容读回、结束后拒绝写入。另有 Codex、Kotlin、Python 的本机客户端夹具。 | `mcp`、`mcp-scope`、`mcp-sdk`、`mcp-tasks`、`adk-mcp` |
| App Functions | `PlatformFlow` 调用 Android 16 服务方法，使用两个合成调用包。验证草稿修改不保存，构建后读回和状态，拒绝未知功能、权限参数、运行、取消及后台迟到响应。 | `functions`、`boundaries` 使用平台 API。应用自调用和独立调用方须分开记录。 |

仅在一次性、已签出且没有私人资料的测试设备运行上述 instrumentation。完整命令见[操作指南](AI-OPERATOR.md#验证)。在 JVM 测试环境设置 `STUDIO_WRITE_AI_MATRIX=1`，运行 `python3 -B tools/test_agent.py -v JVMTests.test_platform_projection` 更新 [AI-ACTIONS.md](AI-ACTIONS.md)。正常测试只比对文档与真实目录。

手动运行的源码和输入授权只由本人确认。复用范围限定于前台的同一工程、完整版本、标准输入、受审来源及核对过内容的输入树。输入超过 64 项或 1 MiB、不可完整读取或含链接时不复用。AI 运行不继承手动副本授权，编译发现隔离范围扩大的入口需另外确认。见 `manual-run`。

## 厂商选择与本机登录

不支持套餐登录且尚未选择 API 连接时，发送、设置和历史会打开供应商菜单。厂商切换、计费选择和清除旧登录均由本人操作。清除旧套餐登录不解锁连接，不能代替线上撤销。保留 API 账号的历史及设置。内置 Agent、MCP、AppFunctions 和分享导入均不能代办授权。

## 许可与源码

所有构建均可从「更多选项 → 关于 VicoFun → 许可与源码」离线查阅 VicoFun 的 Apache-2.0 原文、NOTICE 与随包第三方许可。内置 Codex 的构建还可查阅当前 ABI 的第三方许可、署名、变更与同版源码地址。无需账号或套餐。打开 APK 内 `assets/codex-licenses/<ABI>/notices.zip`，从 `sources/` 提取对应 MPL 源码，按 `sources.json` 核对哈希。网址仅作文本展示，可由本人选择复制。查看和检索不会启动浏览器、上传资料或读写工程。

内置 Agent、手机和桌面 MCP、App Functions 均沿用前台界面授权。用 `ui_list` 找到入口，`ui_click` 打开条目、翻页或关闭，`ui_input` 输入检索词后点击搜索，`ui_scroll` 滚动。每步重新 `ui_list`，用 `licensePage` 核对当前页原文、加载、无匹配或读取失败。只读正文来自随包资料，不返回搜索框输入或其他窗口文本。离开前台、撤权、切换工程或关闭窗口后原目标失效。个人 CLI 构建仅在组件通过校验后读取该组件随包的 `LICENSE`、`NOTICE` 与 `MANIFEST.json`。卸载组件后重新打开页面即省略对应条目。设备用例 `driver-licenses` 从更多选项进入，核对源码路径、上下页、OpenAI 声明、Apache 许可、变更、检索失败和 MPL 原文。

## 从审批窗口反查执行入口

顶栏审批模式决定已授权任务如何执行。首次连接、认证、扩大共享范围、第三方权限和操作系统界面仍由用户决定。通用设置保留后台运行和任务活跃期间常亮。外部 MCP 不继承内置授权。

| 调用方 | 操作和决策路径 | 手动回应的归属 |
| --- | --- | --- |
| Gemini 等 ADK 客户端 | 厂商解析 → AdkDriver → StudioAgent → TaskActions.call → ToolMenu.bind → Session.decide → ActionPolicy.review | 当前 StudioOperator.Session |
| Codex 原厂表单 | WorkingCopy.prepare 先绑定工具和目标，使用相同的 decide。分派时 recheck 已核对版本，无匹配的原厂请求不得套用工程授权 | 同一 Session |
| Antigravity 的 vf 工具 | AcpDriver → WorkingCopy.invoke → TaskActions.call → 同一决策。原厂 ACP 权限请求在客户端返回取消 | 同一 Session |
| 外部 MCP | Assistant.control → StudioOperator.external → Session.command。外部动作同样规范化、检查项目版本和范围 | 同一 Session |
| Android AppFunctions | 平台调用方、作用域、一次风险审核和既有授权由 ActionPolicy.function 判定，执行前再次核验 | StudioFunctions.class |
| 旧本地桥接导入、模拟点击运行 | 超出普通任务授权。ActionPolicy.required(false) 固定要求本人授权，不接受自动点击 | incomingProject、uiRunConsent 分开撤销 |

每个活动由一个 AiApprovals 管理请求号、所有者、显示、应答、取消和关闭。ALLOW 不创建窗口。Session 仍负责页面、来源、附件、输出及工程版本检查。重复点击、切换工程或离开前台均不能续用旧确认。可恢复的本地请求回到前台后重新核对相同工程、版本、输入、标签页、帧率和风险说明，产生新请求，仍须用户再次确认。普通编辑器对话框、连接配对、账户登录及 Android 权限不走此操作审批窗口。

运行 python -B tools/cli_runtime/check_approvals.py 核对上述代码路径，再运行 tools/test_agent.py 的 JVMTests.test_action_policy 检查映射、独立断言、同一组合指令的两个操作和越界反例。静态检查只覆盖已知结构。真机的 adk-gemini 用合成 FunctionCall 驱动实际输入框、工程、浏览器和暂停恢复，dispatch-browser 与 dispatch-browser-boundary-openai 核对授权和否定输入。acp 使用合成协议端和实际工程。空白 Android 16 模拟器另验 mcp、mcp-scope、adk-mcp 和 functions。

## Antigravity 安装和配对

仅独立 ARM64 CLI 渠道提供[安装和连接向导](ANTIGRAVITY.md)。安装 Termux、核验来源、在终端确认下载、配对、原厂账号和工作区授权由本人操作。内置 Agent、MCP、App Functions 和分享导入均没有代办入口。编辑器向导由 StudioControls 保护，配对码不写入命令或用户偏好。终端内的文件由已确认的固定命令核验。VicoFun 工程动作继续经 vf 和同一审批决策，未增加原子工具。

设备测试 acp 从模式菜单进入向导。AcpWizardChecks 与 TermuxPackageChecks 覆盖缺包、签名与插件冲突、停用、无票据准备、分开复制、错误配对码、取消、安装变化、旧回执拒绝、后台丢失连接和恢复。状态变化使用替身包信息和本机协议对端。AcpDeviceChecks 仅以合成 ACP 会话验证真实工程操作，原厂账号登录和授权后推理须另行核对。

[DeepSeek Harness](../tools/cli_runtime/dsh/README.md) 在个人 CLI 构建中复用已授权的 Termux，按需核验独立 SDK。只使用 VicoFun 的官方 DeepSeek 账号、目录型号及原有工具审批。未启用通用 Shell。

QA87 的可选直接操作限定本人发起、F-Droid 签名 0.118.3 和 RUN_COMMAND 服务。需本人设置并授权，安装与连接不收集输出，登录不挂回执。手动方式无须授权。配对码及自动握手一次性值均不写入偏好或命令行。ACP 结束时单独核对退出回执。非 CLI 和 Play 构建没有该权限和接收器。

QA86 的「安装与登录」仅复制本人可检查的命令。下载、双摘要校验和原厂登录全程在 Termux 内进行，回到编辑器后另行点击「连接」发起限时握手。取消、重建及超时都使旧票据失效。准备进度以终端为准，编辑器不声称读取私有文件。见[真实与合成验收范围](ANTIGRAVITY.md)。OpenCode 2.7.0 的错型合成响应可在原厂 ACP 报告前触发工具调用。限定供应商的原厂响应插件在 Windows 合成试验中过滤了错型流，但未经验证其在设备上和插件失效时仍能阻止操作。这条路线未启用。
