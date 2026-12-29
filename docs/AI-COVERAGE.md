# 四入口业务覆盖和本人操作边界

[Studio 动作明细](AI-ACTIONS.md) 按业务动作统计，列出内置 Agent、外部 MCP 和 Android 16 App Functions 的字段、枚举与入口。内置 Agent 的实际工具集取决于任务、模型和授权。直装设备工具只在已获单次授权的视觉任务中开放。Control Lab 的九个浏览器工具只供内置视觉 Agent 使用，明确的网页任务只注册它们和 `ask_user`。

下表列的是原子动作名。内置 Koog 普通任务默认列出 19 项，视觉浏览器或已授权设备任务 20 项，网页专项任务 10 项。外部 MCP 的 `tools/list` 默认有 20 项，包括 10 个直达工具、5 个分类工具和 5 个协议入口。通过 `op` 指定分类内的原子动作。内部用 `tools(name)`、外部用 `inspect` 查参数。旧桌面 1.0 保留八个入口。详见[工具调用和兼容性](AI-OPERATOR.md)。

内置入口同时提供两种模式。Agent 可执行操作，Chat 和手动分享同属非执行式协作。表中“对话 / 分享”列描述可交付内容。Chat 由 Studio 向所选模型发送，手动分享由用户指定接收方。它们都不能替用户操作编辑器。

## 从界面反查操作

| 手动流程与源码入口 | 内置 Agent | 外部 MCP | Android App Functions | 对话 / 分享 | 验收和仍需补齐 |
|---|---|---|---|---|---|
| AI → 通用设置 → Computer Use（DeviceAccess、DeviceExecutor） | `device_view device_tap device_swipe device_text device_key` | 无 | 无 | 无 | [私有屏与配对](DEVICE-CONTROL.md)。由本人核对至多两个应用、亲自配对及按任务授权。普通启动器应用、浏览器和导出程序共用帧与撤权规则。Play 无本机后端。 |
| Control Lab ⋮ → 浏览器（WebDock、PersonalWindow） | 仅能打开新的空窗口或操作本任务公开网页 | 无 | 无 | 无 | [统一网页窗口](DEVICE-CONTROL.md#统一网页窗口)。个人标签仅本人可用。检查独立配置、页面状态、任务暂停与恢复、收起和退出。 |
| Control Lab 内置浏览器 | browser_open、browser_navigate、browser_view、browser_click、browser_type、browser_scroll、browser_key、browser_tabs、browser_window | 无 | 无 | 无 | [实验版](DEVICE-CONTROL.md#control-lab-实验版)直接向视觉 Agent 发任务，无需打开设置。核对站点、静态来源与接收方。验证空窗口、模型自主选择网址、取消、同源、标签保持和画面过期。 |
| Control Lab 无线 ADB | 五项 device 工具，槽位由当次授权确定 | 无 | 无 | 无 | 配对后按本人当次文字匹配应用。成功后只保留短时前台连接。 |
| 右上角 ⋮ → Git（GitPanel、GitStore） | `git_status` 等 13 个本地动作及 `open_git` | 同名动作 | `gitStatus` 等本地动作及 `openGit` | 工程文件不含 Git 仓库 | [GitChecks](GIT.md) 核对本机状态与交接。读写按任务授权，身份、远程操作和删除历史由本人处理。 |
| 控制台 → 终端（StudioTerminal、TerminalActions、ProjectFilters） | 14 个 terminal_ 动作和 git_changes，复用文件、Git、构建、运行 | 同名工程工具 | 单独的查询、目录、保存和 gitChanges，无通用命令入口 | 不含终端历史 | 检查 [终端与工程工具](GIT.md#终端与工程工具)、按调用方隔离目录、私有文件拒绝、管道与标准输入分离。 |
| Control Lab 终端里的 Android sh | 无 | 无 | 无 | 无 | 仅限本人。核对应用 UID、伪终端、临时副本、Clang、Ctrl+C、退出与回收。 |
| 工程页新建、示例、打开存档、另存（ProjectPanel、Examples） | `new samples sample projects open save` | 同名动作 | 已授权的 Studio 控件 | 用户选择完整工程、确认载入 | 切换前保留草稿，存档列表和打开其他工程需要独立存档权限。校验另存名称冲突。 |
| 更新同名存档、恢复、丢弃、删除（ProjectPanel、StudioActivity） | `overwrite restore discard delete_saved` | 部分控件，未开放同组直达动作 | 授权控件，按范围分别批准 | 载入前对比与备份，不能指定覆盖存档 | 区分当前草稿和命名存档。破坏性动作需审查存档范围、界面确认和撤销能力后再扩大直达范围。 |
| 标签、过滤、排序、固定快捷方式（Tags、LibraryOrder、ProjectShortcuts） | `tag`、`projects(text)`，排序用控件 | 独立存档授权后可用 `tag` 查询、增减单项关联并用 `projects(text)` 筛选 | 默认不授予存档权限 | 不传标签或授权 | `projects` 按当前存档顺序分段检索，未命中也要检查 `next`。不会修改本人的界面筛选。排序仍靠界面。全局删除和重命名标签未加入外部工具。系统桌面固定步骤本人确认。 |
| 工程窗口设置（ProjectPanel、WindowSettings） | `state.windowDefaults`、`window` | 同左 | 控件 | 完整工程可带默认值 | 用 `target` 选择一项工程默认值，`old` 必须匹配现值，`text` 必须符合该项取值范围。复用工程草稿、备份和差异，不改系统设置。 |
| 文件树展开、增删、移动、读取、查找与替换（FileExplorer、CodeSearch） | `tree list stat mkdir move remove read find select edit write` | 同名动作 | `listFiles readFile edit` 及授权控件 | 版本化替换或完整工程 | 首次读、手改后重读、唯一匹配、错误路径、二进制和目录边界。不会模拟点击替换按钮绕过编辑校验。 |
| 选区、撤销重做、差异、任务前草稿（CodeEditor、FileDiff、TaskChanges、ChatFeed） | `selection undo redo diff`，整次任务撤销由用户点 | `selection`，`diff` 仅限当前工程和本次操作授权，重载清空 | 只读回当前内容或使用控件 | 导入前显示变动与缺失文件 | 整次还原前核对任务后快照。编辑器 undo/redo 可能涉及用户原有操作，保留在内置授权内。不能从外部查询内置对话历史。 |
| 图片、音频、资源名、导入或替换资源（FileExplorer、AudioPreview、AssetImport） | `image audio stat` 与 `handoff` | `image audio stat`，资源导入交接 | 部分控件 | 附图对照，正式资源随工程交付 | 资源名和可预览内容分开。系统文件选择、受保护资料和外发授权留给用户。 |
| 公共资料（WebResearch、studio-web） | `web_fetch web_search`，本人另行授权 | 客户端自行检索，不转发 | 不开放 | 无工具执行权 | 本人贴入直链可只读或预览，媒体另经本人决定是否发送。搜索只发送已确认的公开词，获准的命中只读正文。回执区分命中与已读，离开前台撤权。见[资料范围](WEB-MEDIA.md) |
| 工程 → 导入源码库（LibraryPanel、SourceLibrary） | `library_import` 只请求本人选库、核对、加入 | 可按既有权限处理工程中的普通源码 | 同左 | 本人可选带源码、清单及许可证的工程 | 本人可通过系统文件选择器离线添加源码 ZIP 或移除未修改的库。禁用工具代按授权。远端按固定来源和 SHA-256 校验，失败保留原稿。编译导出走原路径，见[实验指南](WEB-RESEARCH.md) |
| 文档、Skill、附加与分享范围（SkillPanel、ProjectSkills） | `skill_list skill_read`，选中的内容才能使用 | 只按已开放的外部范围 | `listSkills readSkill` | 用户可选择带哪些资料，冲突时决定保留或合并 | 区分普通源码、私有文档和被授权的正文。须核对文件树、选区、diff、压缩包和 UI，不能扩大资料范围。 |
| 帮助、SDK、Vulkan / OpenXR 能力、诊断（StudioActivity、SdkHeaders、CapabilityReport） | `help tools sdk_list sdk_search sdk_read capabilities log` | 同名动作和 `inspect` | `diagnostics` 和部分控件 | 用户选附日志、环境说明 | 只有 APK 内 SDK 搜索和读取能够重叠。设备报告、工程读取、控件和 Skill 查询均串行。 |
| 标准输入、帧率、保存编译、试跑及停止（StudioUi、DeviceRunner） | `input stdin fps build run play pause resume stop execution_status log` | 可设置输入和帧率、构建、运行、轮询、停止。不能读取完整标准输入 | `build run status diagnostics`，分别检查范围 | 无执行权 | 按 ID 核对草稿、存档读回、编译及是否真的执行。仅编译无程序退出码。 |
| 平面视口、全屏、触摸、画面、VR（Viewport、XrVisit） | `view tap frame`，VR 交接 | `view tap screenshot vr`，受头显和运行时约束 | `tap` 仅限当前运行视口，多指字段共用校验 | 用户可附图 | 外置 `run` 仅允许 `rebuild` 和通用说明。手势发送后以画面或日志验证，平面截图不能证明头显渲染正常。 |
| 输入副本、运行产物、另存（RunFilePanel、RunFiles、RunOutput） | `output_list output_image` | 同名动作 | 可按授权读诊断，无输出目录授权 | 用户主动交换 | 必须本人同意分享本任务最近一次成功运行的名称与缩略图。不能读取手动运行、输入目录、临时文件、链接或其他实例。非图片的内容检查待补。 |
| APK 配置、签名和安装（ApkManifestPanel、ApkExportPanel、ApkInstaller） | 工程文本编辑、`apk_status` | 同名动作 | 普通工程文本读取及局部替换 | 交换工程 | 可检查清单语法、声明权限及是否正在构建。导出进度阶段、普通配置预览仍待细化。密钥、签名身份、替换应用、平台许可和实际安装需本人。 |
| 应用语言、运行确认、账户、语音、隐私、问题上报（StudioActivity、AiMenus、PlayPrivacy） | 部分普通设置可用控件 | 同左 | 同左，按调用方范围 | 无控制指令 | 切语言会重建界面。审批、信任、登录、账号、系统授权、发出报告和隐私设置始终需要本人。不得用自动审批改变这些边界。 |
| AI 输入、附件、历史、语音和停止（CodexPanel、ChatFeed、OperatorPanel） | 本人启动或补充，`ask_user recall` 仅限本次任务和授权会话 | 客户端管理自己的对话 | 调用方管理自己的对话 | Chat 允许未应用草稿追问，分享用文件或文字交接 | 不允许工具操作自身或其他 AI 的账号、登录、同意、输入或发送。限额独立于审批，只能按用户明确要求调整下次任务预算。 |

## 接口约定

- `StudioActionSchema` 定义字段、可见性和并发属性。内置原生工具通过 `TaskActions` 直达 `StudioOperator.Session`，不建立 MCP 邀请、端点或本地网络连接。MCP 直达工具和 `operate` 走同一执行路径。客户端不能通过提供名称、额外字段或 URL 进入内部范围。外部配对、读取、执行与存档管理互不替代。
- `StudioFunctions` 保留 API 36 的平台服务和静态索引。参数仍是 Android 的 String / Long 单值数组，平台提供调用方身份，服务核对目标包、函数范围、界面授权、前台有效性和取消状态。普通读取和修改经 `StudioActions`。UI 和触摸额外校验当前界面目标或运行中的视口。适配层的单段输入文本上限为 1200，源码和日志按 1800 字符分段。修改只接受唯一匹配的局部草稿替换。构建和运行复用 `StudioActivity.startForAi`、`DeviceRunner`，手动审批对当次操作有效。
- `AiPackage` 和 `SharePrompt` 固定所选内容与开发规范。`Project.chatReply` 及 `Project.incoming` 校验回复，`Project.applyEdits` 先暂存全部修改，失败时保留原状。`previewImport` 和 `reviewImport` 共用缺项提示、差异、备份、版本与前台复核，确认后再载入。完整工程可另存。选择代码不等于授权发送私有文档。
- `StudioControls` 在列举和执行时复查窗口、控件及其父级、敏感输入、调用方和工作区。未知窗口返回 `userRequired`。手动审批中的风险窗口也要本人操作。已确认的普通操作应优先增加有参数校验的动作。账户、系统授权、运行信任、权限与跨应用选择不能通过注册更多窗口放开。
- 工具授权只约束 Studio 的操作接口。图形及 Spatial 程序运行后可访问应用数据和网络。必须保留执行前的信任与权限提示。当前验证不能证明对任意不可信本机代码的进程隔离。

## 缺口与优先级

1. **先验证设备行为**。在干净的 Android 16 环境执行 AppFunctionManager 的注册、独立调用包、后台撤权和运行。核对控制台输出及真实视口。宿主测试没有经过系统调用方认证，也无法证明 Gemini 语音联动。
2. **普通业务缺口**。排序和部分编辑器设置目前依赖受控控件。优先补可读取的 APK 构建阶段、非图片产物的有界检查，再评估面向平台的搜索和差异接口。当前只为已验证的普通窗口提供 `ui_list` 目标。遇到未知窗口先区分缺失业务映射和必须本人处理的弹窗。
3. **继续由本人完成**。批准连接、选择或切换登录、改变审批模式、系统文件选择或权限、签名安装、对外发送和更大隐私范围不做通用点击兜底。对外开放存档删除、覆盖和编辑器撤销前需先解决任务前操作历史、作用域和可恢复性。

## 验证证据

| 场景 | 本次已验证 | 设备验证入口 |
|---|---|---|
| 内置 Agent | `ComposerFlow` 从模式菜单发送。读 17、改 42、读回、保存并编译。单独检查手动拒绝、自动模式、登录代次、同名重载、后台暂停、补充、过时批次、Stop 和用户回答。 | `agent-permissions`、`agent-draft`、`agent-flow`、`agent-run`、`providers` |
| 公开图片、PDF 和短视频 | `PublicWebTest`、`ComposerFlow.webMedia*`、`ProviderContract`、`WebMediaChecks`，覆盖内容和字节限额、拒绝、撤权、仅文字及有选择的 Koog 附件。 | [平台测试](WEB-MEDIA.md)，系统解码服务和本人模型连接需设备核对 |
| 公共资料与工程源码库 | `ComposerFlow.web*`、`library*`、`OfflineLibraries`。合成模型请求与可选真实资料访问分别标识，覆盖无清单本地 ZIP、移除、哈希与归档拒绝。禁止公共读取后走本地预设文件、整份工程重导入、冷编译及错误对照。 | [试用步骤](WEB-RESEARCH.md)，套餐登录及设备运行另验 |
| 多图和运行产物 | 选择、删除、顺序、放大、初始及补充图片、工具调用 ID、非视觉本机预览、ZIP / JSON 和只读 URI。以合成的运行完成事件检查输出分享、拒绝、链接、错误后缀、实例切换。 | 运行一个生成两张 PNG 的临时工程，核对实际像素、运行 ID 和授权。 |
| 对话与手动交换 | `chat*`、`sharedRepliesAndManualImport` 经过实际服务、预览或粘贴。旧响应、过期补丁、失败原子性、私有文件保留、单独另存、备份、后台回复、拒绝权限指令。 | `preview`、`boundaries`，另用系统接收应用核验多图和 ZIP。 |
| MCP | `BridgeFlow` 使用 Studio 真实授权弹窗与回环 HTTP。一个会话先发字符串 ID，再发同值整数 ID，后者先返回，并发期间写入失败。直达图片、编辑与兼容读回、结束后拒绝写入。另有 Codex、Kotlin、Python 的本机客户端夹具。 | `mcp`、`mcp-scope`、`mcp-sdk`、`mcp-tasks`、`koog-mcp` |
| App Functions | `PlatformFlow` 调用 Android 16 服务方法，使用两个合成调用包。验证草稿修改不保存，构建后读回和状态，拒绝未知功能、权限参数、运行、取消及后台迟到响应。 | `functions`、`boundaries` 使用平台 API。应用自调用和独立调用方须分开记录。 |

仅在一次性、已签出且没有私人资料的测试设备运行上述 instrumentation。完整命令见[操作指南](AI-OPERATOR.md#验证)。在 JVM 测试环境设置 `STUDIO_WRITE_AI_MATRIX=1`，运行 `python3 -B tools/test_agent.py -v JVMTests.test_platform_projection` 更新 [AI-ACTIONS.md](AI-ACTIONS.md)。正常测试只比对文档与真实目录。
