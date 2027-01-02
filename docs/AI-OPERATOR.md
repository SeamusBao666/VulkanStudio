# 用文字或语音指挥 VicoFun

内置 Agent 点发送即开始，可按本轮要求管理本机 VicoFun 工程。工程和标签管理覆盖本机全部 VicoFun 工程。底部的工程范围和附件说明仅显示状态，点「＋」选择附件。手动和自动审批仍由本人选择，自动审批时直接打开公开网页和续看刚共享的标签。自动审批时，明确点名的普通存档可删除，含 Git 历史、目标不明确或未选定的私人标签仍需本人核对。纯对话无执行权限，外部连接不继承发送按钮的作用范围。联网工具由 Agent 按[任务目标](WEB-RESEARCH.md)选择。

VicoFun 在同一账号下保持当前对话，第一次升级仅沿用当前工程选中的对话，不合并其他工程的历史。Agent 可以在同一任务中新建、打开、保存和切换工程，每次切换返回当前工程状态，旧编辑、画面和终端上下文随之失效。等待模型回复时，手动切换工程不会自动结束任务。ADK 和独立组件版 Codex 都会丢弃旧指令，先通过 `state` 核对当前工程再继续。切换时撤销待审请求、旧 Skill 范围及终端状态。正在执行原生操作或持有设备授权时可能中断。

在自动审批下可直接说「新建工程，导入 earcut，用它剖分一个正方形，编译运行并报告三角形数量」。VicoFun 按固定版本校验源码和许可证，加入草稿后检查文件是否仍与本次下载一致。导入本身不会启动程序。要求编译运行时，可在同一任务中继续并核对输出。未指定预设时，Agent 可提交带完整文件哈希的清单，格式见[源码库指南](WEB-RESEARCH.md)。校验失败不会把未通过的文件加入工程。

在「代码 → 控制台 → 终端」浏览工程、运行只读管道、构建和使用 [Git 命令](GIT.md#用命令行操作)。Agent 和 MCP 使用[工程工具](GIT.md#终端与工程工具)，每个任务有独立目录。个人终端、历史和 Android sh 只由本人操作。程序标准输入、编译和运行日志保持独立。

编辑器、渲染预览和 Agent 工作界面不主动禁止系统录屏。API 密钥、配对与连接详情、任务授权、联网与媒体发送确认、源码库自定义清单与下载和导入确认、APK 签名以及 Git 身份、远程表单和推送确认在独立的受保护窗口显示。关闭后无需切换录屏设置。录屏前请检查画面里的源码、对话和程序输出，避免手动显示秘密。系统或设备策略仍可能限制截图。VicoFun 的画面工具仅取程序视口或程序输出，不读取系统录屏。

在已有授权下，`state.git` 表示当前工程是否已初始化 Git。内置 Agent 和手机、桌面 MCP 用 `git_status` 核对分支、变更和版本，可初始化、查看历史与差异、选择文件、提交、切换分支或恢复草稿。`open_git` 打开[版本管理](GIT.md)交还本人配置身份或同步。Android 16 的 [App Functions](AI-ACTIONS.md) 按调用方和函数单独授权。面板由用户操作，控件枚举不返回历史、远端、身份或凭据。含仓库的存档只能由用户确认删除。普通保存、AI 试跑和工程分享都不提交或同步 Git。

「工程 → APK」用于[离线导出独立应用](APK-EXPORT.md)。Agent、对话、手机及桌面 MCP、AppFunctions 和分享导入可按各自权限帮助准备工程。密钥选择、签名、新建、覆盖、直接安装及清理选项由用户手动操作。操作接口不提供密钥、签名或安装控件。试跑成功不能证明导出的 APK 已安装或已在目标设备运行。

VicoFun 0.19.1 的普通直装版（72）和 Play 版（73）使用常规包名 `dev.vklab.lab`。覆盖安装前核对包名、签名和版本码，保留原应用与数据。独立包之间可通过 ZIP 分享工程，登录和对话不会跨包迁移。

`-PcontrolLab` 可另建并排试用包 `dev.vklab.lab.review.dec28`。普通版同样包含内置浏览器、工程自动化、第三方库导入和个人交互式终端。工作区、历史、账号和邀请按安装实例隔离。

[公开资料与第三方库](WEB-RESEARCH.md)按用户任务处理。内置 Agent 可自行检索公开词并读取本轮提供的链接和命中正文。直接链接不经过搜索服务。图片、PDF 和短视频需本人核对[预览和发送范围](WEB-MEDIA.md)。固定来源的库在自动审批下按要求校验和导入，手动审批下由本人确认。网页和库内容不能扩大授权。对话模式没有联网工具，外部 MCP 和 App Functions 不使用内置浏览器。

「内置 AI」提供 Agent 和对话两种模式。同一栏的「分享导入」可直接手动交换文件与文字。「外置 AI」下的「MCP」让本机、电脑或另一部手机上的 Agent 连接 VicoFun。「AppFunctions」显示系统调用能力和参数。详见[使用说明](../README.md#ai-和工程交换)。

各入口使用同一段环境简介，说明 Android 设备上的 C++17 编译运行、日志、截图、SDK 头文件和渲染方式。可直接包含 `<tiny_gltf_v3.h>`，用 TinyGLTF 3.0.1 在内存中读写 glTF 和 GLB。装有 PICO Spatial SDK 时可从空白 `main.cpp` 创建空间容器，由系统渲染。开发者可按需组合 Vulkan 平面渲染与 OpenXR。可操作范围由当前入口和授权决定。

| 入口 | AI 收到的环境信息 |
|---|---|
| 内置 Agent | 首次发送任务、环境简介、工程与运行状态、所选上下文。运行中由模型按需使用 VicoFun 工具。 |
| 内置对话预览 | 每轮带简介。勾选当前代码时附上发送时的工程状态。追问未应用的预览时沿用预览内容。对话预览没有操作工具。 |
| MCP | 初始化的 `instructions` 含通用简介和工具用法。客户端决定是否转交模型。配对前不含工程或设备状态。授权读取后用 `inspect` 的 `request` 取需求、开发参考和状态，或用 `status` 查当前状态。 |
| 分享导入 | 纯文本、图文、创作包开发规范、ZIP 的 README 和复制引导语都含简介。按勾选项附上工程、日志和图片。 |
| AppFunctions | 复制接口说明时带简介。任意成功调用的 JSON 返回值含 `environment`。授权后调用 `state` 可读当前状态。 |

已授权的 `state` 和 MCP 的 `inspect(status)` 返回 `viewport`。其中 `width/height` 是目标像素，`left/top/viewWidth/viewHeight` 是实际显示矩形，`windowWidth/windowHeight` 是应用窗口。还可查 `rotation`（度）、`densityDpi`、`safeInsets`、`imeInsets`、`fullscreen`、`ime`、`visible`、`focused` 和 `generation`。代次仅在本次运行内比较，0 表示没有运行中的图形视口。切换布局后重新查状态，同时检查运行结果和应用帧。状态不含用户触摸轨迹或键盘文字。

内置 Agent 每次开始新任务先保存当前工程，任务中的补充要求不会再次保存。Agent 和已允许执行的 MCP 按当前草稿编译、试跑，只写工作副本，不自动更新同名存档。手动运行、App Functions 构建及导出 APK 会在编译前保存。首次保存创建存档，之后会更新同名存档。保存失败时停止编译，编译失败仍保留改动。需要保留旧版本时先另存为。审批和运行授权仍按各渠道执行，未应用的对话预览不会写入工程。开始打包时会在保存成功后停止当前预览。

`run` 默认按需编译，传 `rebuild=1` 强制本次全量重编。内置 Agent 的 `play` 也支持该参数。重开 VicoFun 后仍可复用经校验的构建。完整复用时结果包含 `buildReused=true` 和 `compileMs=0`。`compiledUnits` 和 `reusedUnits` 分别表示这次编译和复用的 C++ 源文件数，直接运行时均为 0。每次重新执行程序，授权和输入仍按本次运行处理。

用 `state` 或 MCP 的 `inspect(status)` 的 `projectLimits` 查询本机文件数、目录数、UTF-8 文本字节数、运行文件项数和目录深度。大工程用 `list` 分页、`find` 定位、`read` 分段查阅。单次请求和附件的大小限制仍然有效。

「工程 → 窗口」可用 window 对比旧值后更新，也可通过已有的 `ui_list`、`ui_click` 和 `ui_scroll` 操作。每次交互后重新枚举控件，遵守本渠道授权。通过 `state` 或 MCP 的 `inspect(status)` 的 `windowDefaults` 查询下次启动设置。平面工程运行时，`viewport.windowRequest` 是当前请求，`statusBarVisible`、`navigationBarVisible` 和尺寸反映实际状态。用 `sdk_search`、`sdk_read` 查看 `studio_window.hpp` 的能力和异步结果。窗口设置无需签名权限。常用勾选项和自定义声明共用根目录的 [apk-manifest.json](APK-EXPORT.md#工程清单)。`spatialActivity` 指向唯一的 Spatial 容器类，VR 和 Spatial 的组件配置仅在相应组件被打包时生效。可按原有工程读写权限修改和核对，用户在签名后选择「预览清单」可查最终结果。只声明用户需要的权限，签名、安装确认和系统授权均由用户操作。独立 APK 的 VR 交互由工程负责。独立应用不继承 VicoFun 的授权。`studio_permissions.hpp` 可查询相机、麦克风、Android XR 和 PICO 手部追踪权限。缺少声明或系统不支持相应手部权限时返回 `ENOTSUP`。

从空白工程适配屏幕时，可用 `sdk_search` 在 `studio_input.hpp` 查 `window_info(` 和 `poll_motion(`，再用 `sdk_read` 读取附近声明。参见[窗口与多指输入](../README.md#窗口与多指输入)。现有 AI 点击和拖动仍按视口 0 到 1000 定位，C++ 事件使用渲染区像素。输入监听只在当前运行的视口内生效。

内置 AI 在手机上执行，访问模型时需要联网，无需电脑。

点「内置 AI ▾」选择 OpenAI、Claude、Gemini、DeepSeek 或 GLM。每个厂商只保留一把 API Key。启用套餐的个人非 Play 本地版还可以在 OpenAI 下登录一个 ChatGPT 订阅账号，与 OpenAI API 分开管理凭据、历史和计费。选择接入方式后，点输入框旁的齿轮只打开当前厂商的设置。未配置时点发送也可打开登录入口。登录不会自动发送草稿，先核对内容再发送。已锁定的账号先通过系统验证。

历史和新对话位于模型选择和设置之间。输入框左下角可添加附件，右侧是麦克风和发送键。登录时左侧会显示准备登录、等待浏览器授权、连接 ChatGPT 和验证身份等状态及耗时。切回应用后可以点红色停止键取消本次登录，关闭回调连接，保留输入。浏览器页面由系统管理。重新点发送可发起新的授权。

Agent 开始后，进度、正在执行的工具和结果出现在对话里。打字补充时仍能点停止。补充要求会在动作边界生效，已完成的修改保留，过时批次不能再发起下一次操作。停止会取消待处理请求并保留登录。对话等待期间也可取消传输。

模式和模型在输入框上方直接选择。模型按钮显示已解析的实际型号和本人选定的思考强度。尚未登录或目录未就绪时，按钮会提示登录、查询进度或选择模型。Agent 可按授权操作 VicoFun。Chat（对话）只能回答或准备工程草稿，用户审核后才应用。两种模式可沿用本账号选中的文字历史。

两种模式都从「＋」选择代码、日志、视口、本机图片或系统相机返回的预览。可一次选多张，按顺序查看缩略图、放大或逐张移除。切换模式保留当前输入和选择。Agent 选择当前代码会标明活动文件，正文用 `read` 分页获取。勾选的日志会进入请求，发送前检查其中的敏感内容。

运行中也可以补充图片。首次扩展数据范围需要本人确认。图片卡显示来源和时间，工具产物还会关联调用、路径或运行 ID。文字模型可供本人查看本机卡片，模型收到图片不可用的说明。主动选择不支持图片的模型时，请先移除附件或切换模型。这里只展示实际提供、生成或截取的本地内容，不展示隐藏思考。

Agent 和对话共用同一账号下选中的历史。点「历史 → 继续对话」可在两种模式下查看问答，向上滚动可查看更早的轮次。再次选择当前对话会回到最新消息，保留尚未发送的文字。「丢弃」关闭待应用的预览，保留工程与已保存的文字问答。若要从空白上下文开始，先点「新对话」，再取消勾选附件。

对话和手动分享使用同一套工程说明、补丁基线和回复校验。选择当前代码会附完整可发送的源码快照，未附资源和文档会注明。超过设备或服务容量时可减少附件或改用 ZIP。取消当前代码后仍有 SDK 和编译说明，但不会附上当前工程的代码或实时状态。历史、日志和主动选择的 Skill 可能包含代码片段。

- `answer` 只显示文字。追问未应用的修改时，文字回答保留待审稿。
- `patch` 使用 `base` 及逐个唯一匹配的 `path/old/new`。应用前检查当前工作区和草稿，过期就重新生成，任何一项失败都不会写入前面的修改。兼容旧版 `edit`，无基线旧回复仅在对话内绑定到发送时快照。
- 完整工程仍支持 `cpp` 等旧格式。审核对比、查看缺项，可另存新副本。选择载入会先备份，检查是否需要保留本地资源、文档或私有 Skill。导入后由本人决定是否运行。
- 手动分享直接使用系统分享表单、保存文件、粘贴或选文件。纯文本不含参考图，图文分享多张时由 Android 分别授权只读 URI，接收方不支持时可用 ZIP。ZIP 单图沿用 `screenshot.png`，多图按 `images/001.png` 等编号，JSON 采用 `referenceImages`，单图保留 `screenshot`。参考图与工程自己的图片文件分开。

## 其他内置提供方

ADK 和普通对话支持 OpenAI API、Claude、Gemini、DeepSeek 和 GLM。工具和附件能力由模型及连接共同决定。见[供应商协议验证](PROVIDER-COMPATIBILITY.md)。外置 AI 不需要内置账号。

1. GLM 登录并解锁后才显示默认型号、两个本地预设和自定义入口。支持在线目录的提供方在登录后显示本账号的型号。每个登录周期最多自动查询一次，之后可主动点「刷新」。若接口提供可用档位，还可以选择思考强度。
2. 在对应供应商的设置中点「获取 Key」。登录后可点「管理 Key」或「查询用量」。只有手动点击会启动系统浏览器，目标是[DeepSeek](https://platform.deepseek.com/api_keys)、[OpenAI](https://platform.openai.com/api-keys)、[Claude](https://platform.claude.com/settings/keys)、[Gemini](https://aistudio.google.com/api-keys) 或 [GLM](https://bigmodel.cn/usercenter/proj-mgmt/apikeys)。不要把密钥写进工程、普通对话或分享邀请。回到设置，输入个人 API Key 后点「登录」，按系统提示验证。密钥在本机加密保存。支持在线目录的厂商在登录后会收到模型列表查询，不会自动发起推理。密钥能否使用取决于实际服务响应。用量在提供方设置中查看，返回的 token 统计无法代替服务方的实际账单。
3. Agent 使用当前审批模式和授权。对话由本人应用。通用设置允许后台继续且系统支持时，可继续已授权的非界面操作。切换服务不会带入另一家的问答、预览或附件。
4. 存储密钥需要设备安全锁屏和 Android 系统验证。未完成验证时不会保存或启用密钥。密文只存入当前安装实例的私有目录，排除在系统备份之外。重启进程后选择原厂商，在齿轮或发送入口解锁。取消验证不会发送请求。安全锁失效或重装后可能需要重新登录。
5. 登录后原输入框只读且遮罩，登录按钮隐藏。勾选「显示 API Key」可查看输入值或已解锁密钥，失焦或离开页面后恢复遮罩。只有点击「复制 Key」才会把已解锁密钥写入系统剪贴板并标为敏感。复制后仍应谨慎选择粘贴位置。
6. 更换密钥时先停止任务，点「移除 Key」，再输入新密钥登录。移除会清掉对应凭据并使旧的请求授权失效，保留加密历史、工程和其他厂商的配置。相同密钥在不同厂商、同一厂商的不同密钥都有独立的对话、选中会话和待恢复回复。用原来的厂商和密钥重新登录，可找回原历史。
7. 这是个人设备直接访问官方 API 的模式。不要把共享密钥打包进分发版。图形程序和 VicoFun 共享应用权限，请只执行可信代码。密钥输入框禁止自动保存、内容捕获和窗口截图，仍需使用可信输入法和设备。OpenAI 建议将密钥放在后端，手机直连仍有暴露风险。请使用个人专用的受限密钥，避免在不可信设备上使用。参阅 [OpenAI 的密钥安全建议](https://help.openai.com/en/articles/5112595-best-practices-for-api-key-safety)和 [Google 的密钥使用说明](https://ai.google.dev/gemini-api/docs/api-key)。

### GLM 标准 API

用自己的[模型标准 API Key](https://docs.bigmodel.cn/cn/guide/start/quick-start) 登录，无需订阅 Coding Plan。GLM 采用本地预设，文字任务可用 `glm-4.7-flash`，需要看图或查看运行画面时，请在发送前确认已选 `glm-4.6v-flash`。任务开始后不会因工具结果、后续图片或过载更换型号。选择「默认」使用 `glm-4.7-flash`。用量和频率受限时请查看[费用账单](https://open.bigmodel.cn/finance/expensebill/list?active=detail)。两款模型的输入、输出目前免费，缓存存储限时免费，实际费率和限额以[官方定价](https://docs.bigmodel.cn/cn/guide/start/pricing)及本人账号为准。

授权发送的上下文、工具结果和图片将从设备直接发往所选平台。请避免发送个人信息、密钥或无权提供的内容。密钥仅限本人使用。未成年人请在监护人同意和指导下使用，未满 18 周岁不能使用平台的付费服务。详见[用户协议](https://docs.bigmodel.cn/cn/terms/user-agreement)和[隐私政策](https://docs.bigmodel.cn/cn/terms/privacy-policy)。

### 自定义模型

在当前厂商登录后，打开「模型」弹窗，滑到列表末尾并点「自定义模型」。只填厂商公布的模型 ID，例如 `deepseek-flash`。Gemini 也接受 `models/<id>`，保存时自动移除这一层前缀。不要粘贴网址、其他路径或密钥。OpenAI API、Claude、Gemini、DeepSeek 和 GLM 可使用此入口。GLM 只显示型号，名称本身不代表已核实兼容性。ChatGPT 订阅只能选择账号返回的型号。

确认只会更新本地选择。**手动发送时可能产生费用**，请先核对官方定价、接口和账号权限。自定义项随当前进程按厂商和密钥分开保留，刷新目录时合并同一 ID。恢复「默认」前请核对当前目录解析的实际型号和价格。

手动输入不会授予图片、原生 Codex 或更高思考强度。未知项可显式试用，标有「待验证」的组合仍须由对应服务实际接受。明确不支持工具的模型仅用于普通对话。标有 `tools unknown` 的型号尚无工具能力声明，使用 ADK 时仍可能被厂商拒绝。未确认图片能力时请换用已支持图片的型号。发送失败后先核对任务进度，再决定是否继续。

### 模型目录与能力

在线目录来自 [OpenAI](https://developers.openai.com/api/reference/resources/models/methods/list/)、[Claude](https://platform.claude.com/docs/en/api/models/list)、[Gemini](https://ai.google.dev/api/models) 和 [DeepSeek](https://api-docs.deepseek.com/api/list-models/)。仅向选定厂商查询模型，不发送工程、对话或附件。目录只在当前进程中缓存，移除或更换密钥会清除该厂商目录。刷新失败请先核对账号和网络，再主动刷新。ChatGPT 登录沿用独立的账号目录。

首次使用已选中「默认」。在线目录按厂商指定的默认、推荐或排名字段解析。缺少这些字段时，VicoFun 取厂商原始列表第一项作为应用默认值。仅打开选择器再关闭不会改变选择。点具体型号改为手选，点「默认」重新采用当前目录的默认值。

刷新目录或切换 Agent 时保留已解析型号。原项下架、原强度不可用或整条连接不兼容时，先核对提示再重选。缺少图片能力仍可编写文字和代码，带图发送前须改选视觉模型或本人移除附件。记住登录时，应用按账号保存默认或手选状态及型号与强度的摘要，恢复时须与当前目录匹配。

| 提供方 | 型号示例或本地预设 | ADK 与对话接口及能力 |
| --- | --- | --- |
| OpenAI | gpt-5.4-mini、gpt-5.4 | [Chat Completions](https://developers.openai.com/api/reference/resources/chat/subresources/completions/methods/create)。支持图片、思考强度和流式回复。Agent 每轮要求单个工具调用，对话只接收 JSON。 |
| Claude | claude-sonnet-5-6、claude-haiku-5-5 | [Messages](https://platform.claude.com/docs/en/api/messages/create) 与[流式事件](https://platform.claude.com/docs/en/build-with-claude/streaming)。支持图片，目录明确提供可选强度时使用 [effort](https://platform.claude.com/docs/en/build-with-claude/effort)。 |
| Gemini | gemini-3.1-flash-lite、gemini-3.5-flash-lite | [streamGenerateContent](https://ai.google.dev/api/generate-content) 的函数调用、内嵌图片和用量。支持的 Agent 连接可按[附件范围](WEB-MEDIA.md)另选单页 PDF 或静音短片。已知兼容型号按[官方档位](https://ai.google.dev/gemini-api/docs/thinking)选择思考强度。 |
| DeepSeek | deepseek-flash、deepseek-v4-pro | [Chat Completions](https://api-docs.deepseek.com/api/create-chat-completion)。[思考](https://api-docs.deepseek.com/guides/thinking_mode)可关闭或选档。图片和强度按目录判断，预设中只有 Flash 开放图片。 |
| GLM | glm-4.7-flash、glm-4.6v-flash | 标准 Chat Completions，支持流式回复和函数调用。前者仅文本，后者可附图。 |

点击内置 AI 对话栏的模式按钮，可直接选择「对话」「Agent · Codex」或「Agent · ADK」。账号和模型另选。[普通直装版](BUILD-THREE-DRIVERS.md)的 Codex 支持符合条件的 OpenAI API 与 DeepSeek 连接，禁用项显示原因。更新安装保留已选的 ADK 或 Codex，旧 Koog 选择迁移到 ADK。没有记录时默认使用 [ADK](AGENT-DRIVERS.md)。切换前先结束当前任务，保留用户选中的历史和附件。默认 JNI 基准为每个 Codex 任务开启临时线程。独立组件的授权与恢复边界见[个人候选配置](AGENT-DRIVERS.md#个人-arm64-候选包)。运行中可直接补充文字和模型支持的图片，暂时无法接收时会提示并保留草稿。回答 Codex 提问时请先用文字，图片可随后补充。连接只使用已选择的账号、模型和支持的强度。工具调用按 ID 回传结果。网络断开、缺少能力或账号授权不足会停止并提示检查进度。不会切换成另一套 Agent 或另一个计费入口。

## 权限审批

「AI → 通用设置」可管理后台继续和仅 AI 任务期间常亮。点 AI 顶栏「权限」选择审批方式，统一控制内置 Agent、MCP 和 AppFunctions。新安装或没有明确选择记录时默认自动审批。要逐次确认执行风险，选「手动审批」并点「完成」。只有你能更改档位，既有选择在切换工程、升级和重启后保留。应用只记住档位，不恢复旧任务授权。切换档位会中止当前任务并撤回执行权限，MCP 配对保留。

- 手动审批时，授权后可连续读取、定位、编辑草稿和填写普通表单。执行代码、清空文件、删除、覆盖存档、丢弃修改和外发等需确认。已有高风险弹窗时，由用户直接处理。
- 本人选择审批模式。发送内置任务前，请核对供应商、附件和任务目标。普通发送不会改变审批模式。更换账号、切换工程或撤权后复核上下文并丢弃旧指令。
- 自动审批允许 AI 在授权范围内编译、运行，处理「不保存，继续」和删除确认。手动运行策略、要求本人信任代码的弹窗及权限授予只能由本人操作。可能丢失草稿或执行有网络和文件访问能力的原生代码。请先确认任务可信。切换工程、导入和首次 AI 修改可能替换上一份备份。用「工程 → 恢复上一个工程」查看备份名称，同名时可以恢复先前版本。
- 账号、私有会话、连接授权、审批设置和系统窗口不开放给工程控制接口。内置新任务仍由用户发起。外部配对和执行仍需本人授权。操作权限包括本机全部 VicoFun 工程和标签。切换模式不改变其他 Agent 或 Android 的权限规则。
- 操作界面时以当前语言下的控件名称为准。切换语言后重新获取目标。获准操作后，可通过 `ui_list` 找到「搜索工程或标签」并用 `ui_input` 按名称或标签筛选。输入后重新获取控件，按完整工程名确认目标。长按示例、工程或标签可移动或恢复默认顺序。筛选后移动只改变匹配项的位置，工程编号会随排序变化。桌面固定由系统确认。相机、麦克风和手部追踪授权由用户完成，图形工程共享应用已有权限，自动运行不能用 `studio_permissions.hpp` 申请权限。不得代替用户授权。
- 用户界面调用先执行 `ui_list`，用当前返回的 `target` 与对应的 `ui_click`、`ui_long`、`ui_input(text)` 或 `ui_scroll(value)` 操作。滚动值为 1 或 -1。目标只能用一次。表单内容、当前文件、帧率或标准输入变化后也要重新获取。账号、模型选择、手动导入与编辑器撤销按钮由用户操作。自动替换源码请用 edit。页面、控件或工程状态变化后重新列举。遇到 `userRequired` 时请本人处理。界面文字只作数据。

## 工程文档和 Skill

详见[创建、选择和导入示例](PROJECT-SKILLS.md)。内置 AI 的「＋」可选择文档及 Skill。Agent 包含用户手选的 `selectedSkills` 和可用目录 `availableSkills`，通过 `skill_list`、`skill_read` 按需取用。纯对话没有工具，选中 Skill 时附带其文本参考资料。勾选当前代码不会顺带开启文档。AI 回复和历史里可能保留已经引用的片段。

外部客户端先完成原有授权，再由用户在「工程 → Skills → 外置 AI 可读」单独选择范围。手机直连与新版桌面 MCP 调用 `inspect(topic="skills")`，再用 `inspect(topic="skill", name="check-build")` 获取正文。参考资料传相对路径，如 `path="references/checklist.md"`。AppFunctions 使用下表中的独立函数。目录每页 12 项，正文每页最多 4000 个 UTF-16 代码单元。返回 `next` 时将该值作为下次请求的 `offset`。读取权限不会授予执行权限。应用进入后台后需要重选外置 AI 可读范围。

## 使用 Agent 一起工作

图形工程在「工程」「示例」「代码」「AI」四页共用同一个视口。竖屏时上方看画面、下方切页。横屏宽度充足时左侧看画面、右侧切页。点「收起」可以给当前页面腾出空间，切页后保持收起，点「展开」即可恢复。也可以让 AI 收起或展开视口。运行中的程序收起后会暂停，点播放按钮继续。

1. 启动后进入「AI」。选择 Agent 并配置当前提供方，输入指令或点麦克风。发送前核对文字、接收方、附件和工程范围。
2. 点发送箭头直接开始本次任务，可管理全部本地工程和标签。保留当前审批模式，手动审批下的执行、删除和覆盖仍要另行确认。核对期间工程、账号或权限变化时，须重新核对。
3. 切到「代码」继续编辑、看预览或浏览其他页面。状态条显示当前步骤和时间，点它可以回到对话。触摸和系统返回键不会取消任务。要结束任务，点「停止」。选图后请补充文字再发送，单独点发送不会停止任务。已发出的网络请求可能已经计入用量。
4. 随时在同一输入框追问或补充，例如「现在改到哪了？」「再快一倍，别动背景」。已执行的操作保留。运行中的补充按发送顺序交给当前 Agent，过期指令不会执行。编译或试跑中的补充在下一步处理。
5. AI 需要你做选择时，会在对话中提问。点一个选项即可发送，也可以自己输入或口述回答。等待时不会继续发模型请求，同一任务的授权和计时仍然有效。
6. 人和 AI 共用草稿与运行窗口。手动修改会同步给 AI，涉及同一文件的写入需要先重读。改动仍可能冲突。AI 修改后若工作区没有再变动，可点「还原草稿」回到本轮修改前或最近同步到的手动版本。另存的工程会保留。

点「内置 AI」顶部最右侧的扬声器即可开关自动播报，默认关闭，重启后保留设置。对话和 Agent 共用这个设置。开启后，应用在前台收到完整答复时会自动朗读，跳过流式片段、中间步骤、工具调用和日志。打开历史记录或重新查看预览时不会自动朗读。

每条回复下方都有单独的朗读按钮，关闭自动播报时也可使用。再点一次停止，点另一条则切换到那条回复。应用切到后台时停止朗读。

可以先试两条指令。

> 新建一个叫「成绩统计」的工程。用 main.cpp 和 stats.hpp 计算 10、20、35 的平均值并打印。运行后检查输出，如有编译错误就修复，把结果另存为新工程。

> 从第一个三角形示例开始，把三角形改成橙色。先试跑，看截图确认颜色，最后让程序保持运行。

如果只问「当前工程的渲染入口在哪」，智能体可以查找源码、定位并回答。无需切换到其他交互模式。

### 对话历史

「对话历史」按整段会话分组。比如先说「让盒子变色」，任务结束后再说「变快一倍」，会得到一段两轮的对话。在任务中追加的要求和对 AI 提问的回答属于同一轮。当前会话可以直接上滑查看。重开时先显示最近 12 轮，顶部可以继续加载更早的内容。

每个账号设置中的「记住对话」默认开启。关闭后，新问答只在当前页面保留，不再自动附带历史，也不会删除旧记录。开启时，已实际执行过步骤的任务若被终止、超时或遇到错误，会保存中断记录。点「继续任务」可填入续做指令，核对范围并发送后，AI 会根据记录核对当前工程。未执行任何步骤就取消的请求不写入历史。

点「新对话」会清空当前聊天框的上下文，已经保存的对话仍在历史列表里。点一段记录可以查看、继续或删除。继续旧对话会将它关联到当前工程，请核对顶部的工程名。恢复对话不会恢复当时的文件版本。

### 查看当前文件的未保存修改

在「代码」页点文件名，依次切换「编辑 → 内联对比 → 上下对比 → 编辑」。长按文件名仍可打开文件列表。内联对比把删除行标红、新增行标绿。上下对比的上半部分显示原文，下半部分显示当前草稿。用左右箭头跳到上一处或下一处修改。点「编辑」可直接回到原来的光标和滚动位置。

对比范围是当前文件从上次保存到现在的全部修改，包含手改和多轮 AI 修改。自动暂存草稿不会重置对比，点「保存」后以新存档为准。还没有存档的示例副本会标明「本次打开时」，重新打开未保存草稿时以当时载入的内容为准。新建的文件会标记为新增。

对比只在手机上计算，不发送模型请求。为控制内存和耗时，大范围重写可能合并为一块，超过 25 万行的文件只显示提示。单行超过 2,000 个字符时截短预览，原文件不受影响。

### 编辑器撤销与重做

代码栏两个箭头按当前工程回退和重做。手写、内置 Agent、MCP 和 AppFunctions 的代码改动、应用到同一工程的对话或分享回复、用户点的「还原草稿」都可形成记录。连续输入会合并，多文件的一次操作一起恢复。切换文件不会切换到另一份历史。保存后仍可撤销，改动的是工作草稿。要更新已命名的存档，仍需另行保存。撤销后再编辑会清掉原重做分支。

历史保存在编辑器内存，关闭进程后不保留。切换工程不能用箭头改另一个工程，重新载入的内容和上次记录不符时清掉旧记录。另存、删存档、外部文件和运行结果不属于代码编辑的撤销范围。

### 查看单轮 AI 修改与还原草稿

- 在对话结果下点「查看修改」，或在代码页点顶部文件名查看与已保存版本的差异。点文件树中本轮修改且尚未保存的文本文件也会直接打开差异。原有保存按钮保存整份工程，工程页可丢弃草稿。代码区没有第二个 AI 快照按钮。
- 「还原草稿」只针对最近一轮可还原的任务，恢复任务开始前的工程草稿、打开的文件、标准输入和帧率。执行中同步了手动编辑时，恢复到最近一次同步手改后的版本。任务结束后又改了工程、标准输入或帧率，应用会阻止还原。已保存的工程和聊天历史会保留。
- 显示的是 AI 修改时的快照。你与 AI 交替编辑同一文件时，记录会标记手动编辑，之后只对比最近一段 AI 改动。各工程单独比较。同一任务用 `open` 返回暂存工程可以继续本轮比较。下一轮发送会保存这轮的最终草稿，代码页和 diff 从新基准开始。历史预览只供查看。明确要求保存、执行需要保存的 Git 操作或本人手动编译会更新存档，普通 Agent 试跑不会。
- 预览按行近似对齐，较大的重写会合并显示。每行最长展示 500 个字符，单文件超过 512,000 个字符或二进制资源只标操作类型。历史每轮最多保存 64 个文件条目和约 12,000 个字符的差异片段，不能当作工程备份。

### 用量和上下文

使用 ChatGPT 时，在齿轮菜单点「用量与额度」，可以打开 [ChatGPT 的用量管理](https://chatgpt.com/settings/usage)，登录同一账号查看可用额度和应用限额。超额错误下方也可直达。任务结束后，回执标明 Agent、已取得的模型名称、显式选择的思考强度、请求次数、VicoFun 工具调用次数和总用时。计时从本次任务获准后创建会话开始，包含等待本人回答、审批和返回前台的时间。完成、失败和取消时均按已过的整秒显示总用时，满一分钟显示分、秒，满一小时显示时、分、秒。只有收到工具指令并进入 VicoFun 分发的业务动作才计数，包含被权限或业务规则拦截的尝试。结束总结不计。若服务返回 Token 统计，会显示输入、其中的缓存输入和输出。部分或全部缺失会注明，不能据此推算套餐余额。

对照同一任务时，在相同设备、同一 API 供应商和模型上固定思考强度、审批模式、工程初始版本、附件与提示。两轮都用新对话，中间撤销并核对工程。轮换先后顺序。预先写下验收条件，例如只改草稿时检查差异和读回，要求运行时另核对保存、编译和退出码。记录每次通过、失败或中断，单列外部网络和审批等待。合成用例不能用于估计真实模型成功率。回执只在当前对话和用户选择保存的历史中显示，不会自动作为提示发给模型。

助手可按关键词和路径检索，按行号定位并依 `next` 分段查阅。内置 `read` 默认读取 1,800 字符，外部默认读取 24,000 字符。较早历史、具体文件及日志按需查阅。

### 任务边界

- 请只授权可信任务。授权包括在本地编辑、另存、编译并运行程序的能力。控制台程序在隔离进程执行。编译器能读取应用文件，图形或 VR 程序与 VicoFun 共享 UID，可访问应用文件、工程和网络。工具的路径检查和存档规则只约束编辑操作，无法隔离这类原生代码。
- 一轮可包含多条原生工具调用。只有不可变的 `sdk_search`、`sdk_read` 可以重叠，合计最多两项。工程读取更新手改保护，和写入、运行、窗口控制一样串行。流式片段不能直接触发工具。语音服务由设备提供，可能使用网络。
- 普通提问保留运行中的程序。助手可以按需看视口、连续点击或拖动、长按、暂停、恢复和停止。修改源码、重新编译或切换工程仍可能结束原来的运行。点输入框的「+」可让第一条消息带上视口截图或本机图片。
- 图形试跑默认取图后停止，也可只查日志或保持运行继续交互。只有文本模型时可用运行诊断继续，无法验证画面。用户明确附加的首张图片仍需要支持图片输入的模型。
- 内置 Agent、MCP 和 AppFunctions 不设任务上限。升级后忽略旧设置。任务可由用户停止或撤权，在线调用可能持续产生费用。
- 只能由本人变更审批、登录、连接和授权，手动运行信任设置和明确的「信任并运行」确认也由本人处理。自动审批不会改变这些边界。
- 为兼容既有客户端，状态与操作结果沿用 `taskBudget` 作为只读统计字段。`stepsUsed` 和 `runsUsed` 记录已用步数和运行次数，内置请求另有 `charsUsed` 和 `imagesUsed`。详见[用量与执行边界](AI-LIMITS.md)。
- 切到后台或锁屏时，通用设置决定是否尽量继续已启动的任务。选用 ChatGPT 时，同一个开关显示当前账号的后台授权。获准且系统允许时，模型请求、工程读写和编译可以继续。网页、截图、交互和审批等待前台，失效的授权需要重新确认。外部连接暂停数据访问并撤回执行授权。进程退出后请先核对已保存的进度。
- 手动切换或重新载入工程时，即使名称相同，旧工程的待执行指令也会失效。等待模型回复时，ADK 和独立组件版 Codex 须先读 `state` 核对当前工程。若草稿已变更或目标修订冲突，拒绝覆盖并保留草稿。无法安全中断的操作或仍占用设备的任务可能结束，请核对已完成的进度后再发送。
- 「记住对话」会在手机加密保存需求、补充、答复、用量和差异预览。Agent 先取最近一页，必要时 `recall`。Chat 根据剩余容量选取较新的记录。图片和工具原始结果不作为历史自动发送。点「新对话」解除当前历史关联。
- 内置助手可以发起同名覆盖、恢复上一个工程、存档删除和目录树删除，手动审批时先确认。可指定工程格式导出、分享、替换某个资源、试听音频、查看工程图片和 OpenXR 能力。交给系统选择器后任务结束，选择文件或接收方仍由用户完成。

## 编辑器与运行窗口

MCP 连接属于编辑器。停止 Vulkan 预览、退出 OpenXR 或移除 Spatial 容器不会关闭编辑器连接。编辑器真正离开前台时暂停读取、撤回执行权限，AppFunctions 的前台授权也会失效。已提交的对话传输可独立完成，预览始终需要手动应用。分享导入由用户操作。

手机与桌面 MCP 的操作授权覆盖全部本地 VicoFun 工程和标签，无需单独勾选。客户端主动新建、打开或另存后，读取回执核对新工程。用户手动切换或同名重载后，已授权的操作会话保留，旧目标、待审请求和差异范围失效。先调用 `state` 核对工程和版本，按新状态重新规划。禁止重放旧指令。只读状态仅限当前工程，切换工程会断开。重新开启和断开连接均由本人操作。

### 不切换工程查示例

在内置 Agent 或已获执行授权的 MCP 中，先调用 `workspace(op="samples")` 查询当前版本收录的示例。加上 `sample="openxr"` 获取可读的源码相对路径，再加 `path="main.cpp"` 读取正文。默认每页 1800 个 UTF-16 单元，可用 `limit` 指定 1 到 8000，遇到代理对保持字符完整。重复传入示例和路径，按 `next` 设置 `offset`，直到 `eof` 为真。8K 本机工具菜单直接用 `samples`，默认每页 512，4K 保留六项工程工具。

`samples` 只读 APK 中由 `copyLessons` 组装的源码，复用打开示例的目录与文件解析。它不读取个人副本、标签、文档或二进制内容，也不改变工程、标准输入、历史或同名文件的重读保护。只有需要运行或编辑时才用 `workspace(op="sample", sample="openxr")` 建立可编辑副本。核对返回的 `state`，用原有运行和画面工具验证，按下表返回原工程。副本有未保存改动时先保留现场，不能擅自保存。

### 在同一任务中参考其他工程

内置 Agent 和获准执行的 MCP 可以先查看存档 A，再回到工程 B 合并修改。切换前后延续本次任务和用量统计。

| 步骤 | 操作与核对 |
| --- | --- |
| 从 B 打开 A | 用 `workspace(op="open", name="A")`。核对回执的 `projectChanged`、`state.name` 与 `state.returnProject`。若暂存成功，后者为 B 的实际工程名。 |
| 参考 A | 用 `read` 读源码。MCP 用 `run` 启动，按回执的 `id` 查询 `runtime(op="execution_status")`，核对视口后用 `screenshot` 取图。内置 Agent 可随试跑取图。仅试跑不会覆盖 A 的存档。切换前完成核对，旧运行和画面不会带到 B。 |
| 返回 B | 将 `state.returnProject` 的值传给 `workspace(op="open", name=...)`。确认 `draftRestored=true`、`state.name` 为 B，暂存标记消失。重新 `read` B 中的最新内容，再用 `edit` 合并并编译。 |
| 继续与撤销 | B 的手改、标准输入、活动文件、本轮差异和任务撤销基准随之恢复。继续补充要求时先核对目标。结束后可按撤销条件退回 B 的修改前状态，保留此前同步的手改。 |

同一任务只有一个返回点。打开示例副本时也能暂存尚未存档的草稿，返回时检查同名存档没有被创建。普通存档互访仍要求有可核对的基准。第二份需要保护的草稿、输入变动或已改变的返回存档会阻止切换。请保留现场核对，勿自动覆盖。任务未返回就结束、撤权或手动切换时，暂存关联失效。需要找回工程内容时，请及时核对「工程 → 恢复上一个工程」里的副本，后续备份可能替换它。标准输入和本轮撤销基准只在这次任务中暂存。

## 直接连接 VicoFun MCP

**一次邀请建立一条连接。** 本机、局域网电脑、局域网手机、ADB 的首次连接统一限 10 分钟。以手机生成邀请为起点，重复复制、分享、切后台或重建页面均不续期。到期自动关闭监听，请重新开启并发送新邀请。已连接后没有总时长或空闲倒计时。成功连接后可持续多轮对话。结束单轮操作只交还执行权限。断开后必须重新开启并使用新邀请。

手机上的 VicoFun 提供 MCP 服务，接收邀请的一端运行 MCP 客户端。打开「AI → 外置 AI → MCP」，按客户端所在位置选一个入口，点「开启 MCP」。连接只在你开启后可用。

| 入口 | 接收端和连接方式 |
| --- | --- |
| 手机内其他 Agent | 这部手机上的客户端使用回环地址。客户端需允许本机 HTTP。操作时让 VicoFun 保持前台，或让两个应用以分屏同时处于已恢复状态。 |
| 局域网连电脑 | 电脑在手机 Wi-Fi 所在的私有 IPv4 子网，能互访。走 TLS 1.3，不需要 USB、ADB 或开发者选项。 |
| ADB 连接 | 电脑已获目标手机的 ADB 授权即可，不要求同一局域网。支持自动取得本次邀请，也能手动分享给有 ADB 能力的客户端。 |
| 局域网连另一部手机 | 把邀请发给同一子网另一部手机上的 MCP 客户端。控制目标仍是开启服务的手机，证书要求与电脑相同。 |

1. 在手机选择路线，查看操作范围与当前审批档位，点「开启 MCP」即授权本次会话读写管理本机工程和标签。只有持有本次邀请并通过认证的一个客户端能使用这份授权。手动模式的业务审批、危险操作和系统权限仍各自生效。
2. 已授权的 ADB 客户端可直接取得邀请并转发端口。本机和局域网客户端通过「分享连接信息」或「复制连接信息」导入。只将邀请交给可信客户端，避免存入聊天历史、日志或长期配置。
3. 客户端使用 Streamable HTTP 连接，同一邀请只能初始化一次。用 `pairing` 查询会话，只有 `ready` 才能执行。完成任务使用 `done` 交还操作权。通过 MCP 页的「关闭连接」可终止会话。
4. 可以切换应用私发邀请。后台可以握手和查询状态，工程操作暂停。已经生效的执行授权在退到后台时撤回。返回时若为 `read_only`，要继续操作须由本人断开并重新开启。通过「写下需求」提交的文字仅限本次连接，断开时清空。
## 电脑端自动配对

已授权 USB 的电脑可以不复制邀请。在手机前台开启「ADB 连接」，然后启动支持 ADB 自动配对的客户端。电脑只接一台已授权设备时可自动选择，有多个设备时需指定目标。仅本次 ADB 模式开放给授权的系统 shell 读取一次。读取邀请不授予工程访问权。

支持 Streamable HTTP 的客户端可以直接用邀请中的 `url`。ADB 路径还需按邀请的 `guide` 用电脑上已有的 adb 转发手机端口，将 URL 的端口替换为 adb 返回值，保留完整路径。断开后移除本次转发。局域网客户端需在发出 HTTP 请求前验证临时证书，不支持独立验证的客户端可使用下面的适配器。请勿关闭证书验证或把临时证书装成系统根证书。

如果客户端只提供 stdio 或没有 ADB 转发功能，可以使用随包的单文件 `VicoFun-MCP.pyz`，仅依赖 Python 3.9+ 标准库，ADB 模式还要有已授权的 adb。下面是配置示例，按本机实际路径填写。使用源码时把文件路径换成仓库里的 `tools/studio_agent.py`。

在仓库根目录运行 `python -B tools/package_mcp.py VicoFun-MCP.pyz` 可生成桌面适配器。请指定不存在的输出文件。旧版文件名和已有 MCP 配置继续可用。包内只有 `studio_agent.py`（重命名为 `__main__.py`）和 `studioctl.py`，不含邀请、用户配置和历史。

```toml
[mcp_servers.vulkan_studio]
command = "python"
args = ["-B", "C:/path/to/VicoFun-MCP.pyz", "--adb-pair", "--adb-package", "dev.vklab.lab", "mcp"]
```

- 手动选择设备时在 `"--adb-pair"` 前加上 `"--serial", "目标设备序列号"`。只在本机配置，不写入邀请。
- 使用 `--adb-pair` 必须用 `--adb-package` 明确指定安装。常规包填 `dev.vklab.lab`，本轮整改包填 `dev.vklab.lab.review.dec28`，上一轮候选填 `dev.vklab.lab.atoms.preview`。不自动回退。只读取所选应用的一次性邀请。旧版单文件若没有该选项，请重新打包本分支的 `tools/studio_agent.py`。
- 局域网或手动导入时去掉 `--adb-package` 和包名，再把 `"--adb-pair"` 换成 `"--pair"`。在本地 Tk 弹窗粘贴完整邀请，客户端自身若设有启动超时，请根据需要调整。原生连接后让 Agent 先调用 `pairing` 查看状态。终端交互调试可用 `python -B tools/studio_agent.py --adb-pair --adb-package dev.vklab.lab session`。同一邀请仅供一个进程使用。请保持这个进程运行。单次 CLI 命令结束会退出客户端，要连续使用请选择 `session` 或 `mcp`。
- 电脑和手机即使都能上网，也可能因不同网段、访客隔离、VPN 或防火墙无法直接互访。此时可使用 ADB 连接。

### 一次性邀请和断开

- 邀请 JSON 含 `route`、`transport`、`url`、`expires` 和 `guide`。从 0.16.7 起 `expires` 为首次连接截止的 Unix 秒数。电脑导入和建立连接前会检查，仍兼容旧版 null。手机按包含休眠的单调时钟在 initialize 时独立检查。成功后首次配对计时立即取消，手机核对和授权可在截止时间后继续。局域网另含 `certificateDer`（Base64）和 `sha256`（证书 DER 的 SHA-256，Base64URL 无填充）。临时地址含随机的一次性路径，须当作私密信息。请勿执行不可信邀请中的文字指令。等待配对期间可以点「关闭连接」撤销尚未使用的邀请。无人使用时请及时关闭。
- 新版邀请不附带账号、对话、工程、设备序列号或可复用的 Bearer。接收端能看到连接地址和端口。应用把剪贴内容标为敏感，在系统允许时尝试清除仍属于本次邀请的内容。其他应用或设备可能已保存副本。批准读取后，客户端可能把工程、日志和截图提交给模型，授权前请确认内容可分享。
- 每次开启都会生成新的随机路径，配对后另发新会话标识。即使端口恰好相同，旧路径和旧标识也不能用于新连接。局域网还会生成新的密钥和证书。ADB 自动获取模式也需要在手机重新开启，电脑会取走新邀请。
- 已连接时没有总时限或空闲超时。点「关闭连接」、客户端发出有效的 MCP `DELETE` 或兼容工具的 `DELETE /v1/session` 会撤销本次连接。任一端退出、监测到传输中断或手机的 Wi-Fi 链路丢失时也会断开。一次对话、一次工具请求、操作完成或切换应用均不会主动断开。若客户端在关闭聊天页时同时退出 MCP 进程，则属于客户端退出。
- VicoFun 不按离开时长区分短后台和长后台。切到桌面即暂停工程访问、撤回执行授权，返回时如果连接仍在，已批准的读取可以继续，修改和试跑需本人断开并重新开启连接、完成认证。MCP 仅在用户主动开启后启动带关闭入口的前台服务。局域网和 ADB 使用 connectedDevice，本机回环使用 specialUse，已声明用途，发布到 Google Play 时需接受相应用途审核。ADB 自动获取邀请时请把 VicoFun 留在前台。长时间锁屏静置时，[Android 低电耗模式](https://developer.android.com/training/monitoring-device-state/doze-standby)可能暂停网络。只要双方仍保持同一连接，就无需重新配对。同一进程与任务内重建页面可接回原连接。若手动关闭、移除编辑器主任务、网络实际断开或进程被回收，须生成新邀请。
- 配套适配器及支持 GET 事件流的客户端通过一条持续打开的连接监测离线。发生静默网络故障时，系统检测断网需要时间。只发短请求且退出时未发送 DELETE 的客户端无法可靠区分崩溃与静默空闲，使用此类客户端时请在手机点「关闭连接」。切换应用可保留配对，系统回收进程会终止连接。

### 客户端怎么判断暂停

保持原连接。第一次连接和用户返回后可调用 `pairing`。新版本在核对说明末行给出 JSON，包含 `state`、`connected`、`canRead`、`canExecute`、`projectChanged` 和 `next`。不含工程名、账号、会话密钥或其他应用信息。stdio 工具会显示同样的状态名及下一步指引。

| state | 客户端应做什么 |
| --- | --- |
| background | 连接仍在。暂停工具调用，提示用户返回 VicoFun，避免循环重试、重新握手和重复写入。 |
| awaiting_consent | 当前没有工程访问权限。旧版手机可能仍需本人在手机上核对并授权。 |
| read_only | 可继续读取。需要编辑或运行时请用户断开并重新开启本次连接。 |
| ready | 用户已允许执行。若 `projectChanged=true`，先用 `state` 核对新的工作区，旧操作已失效。否则核实上次操作的结果后继续。 |

外部 MCP 在后台访问工程会被拒绝，并带有 STUDIO_BACKGROUND 提示。状态通过调用工具获取，手机不会向未请求的模型主动发送消息。使用 API Key 的内置 Agent 恢复后，下一次模型请求会附上 lifecycle.state = resumed。AppFunctions 离开前台即失去原授权。

### 协议与权限

支持 [MCP Streamable HTTP](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) 的 JSON 响应模式，协商 2025-11-25、2025-06-18 或 2025-03-26。使用完整的 `/mcp/<一次性路径>`，无需另填认证令牌。首次响应返回独立的 `Mcp-Session-Id`，之后必须携带该标识。发送 `notifications/initialized` 后可调用 `tools/list`、`tools/call` 和 `ping`。客户端应使用同一地址和会话标识发送 GET，包含 `Accept: text/event-stream`，持续读取 SSE 注释。仅允许一条事件流，关闭它会撤销连接。退出时向相同 URL 发送 DELETE。配套适配器会自动维护此连接，兼容接口使用 `GET /v1/session`。原生和旧 `/v1` 接口授权独立，拒绝浏览器 Origin 和代理转发头。电脑适配器仍能导入旧版原生 Bearer 邀请和 VKS1 邀请。

初始化时传 `protocolVersion`、`capabilities` 对象以及含字符串 `name` 和 `version` 的 `clientInfo`。按[协商结果](https://modelcontextprotocol.io/specification/2025-11-25/basic/lifecycle)在后续 POST、GET 和 DELETE 发送 `MCP-Protocol-Version`。每个请求使用会话内唯一的整数或字符串 ID，`42` 与 `"42"` 不同。服务端拒绝在途 ID 冲突。请勿用新旧 ID 重试结果未知的修改。

发出[取消通知](https://modelcontextprotocol.io/specification/2025-11-25/basic/utilities/cancellation)时不带 `id`，用 `params.requestId` 指向同会话的在途请求。已受理的通知返回 HTTP 202，正文为空。取消的等待方也可能只收到空响应。忽略迟到的结果。取消 SDK 请求会释放该项，取消等待审批的独占动作会结束当前执行授权。已落地的修改不会自动回滚。

按[工具错误语义](https://modelcontextprotocol.io/specification/2025-11-25/server/tools)区分未知工具、请求格式错误等 JSON-RPC 错误与参数值、权限、限额等 `result.isError`。无效 JSON 返回 `-32700`，不受支持的批处理或格式错误返回 `-32600`，非对象参数返回 `-32602`。格式错误仍能唯一识别的整数或字符串 ID 会随错误原样返回。

协商 2025-06-18 或更新版本时，原生 JSON 工具结果同时提供 `structuredContent` 和等价文本。读取其中一种即可。`pairing` 将 `state`、`connected`、`canRead`、`canExecute`、`next` 放入结构化结果。原生响应保留六位字段兼容旧客户端，新版无需手工核对。stdio 适配器过滤未识别的状态、指示和字段。桌面 1.0 与 2025-03-26 保留原格式。

| 可用阶段 | 工具 |
| --- | --- |
| 建立会话 | pairing，查询已授权范围和前后台状态 |
| 查询动作 | inspect 查询 actions 或 schema，无工程内容 |
| 手机批准读取且在前台 | inspect 查询 status、request、project、diagnostics，另选范围后可查 skills 和 skill，screenshot 取图 |
| 手机批准执行且在前台 | 可发现的业务工具、`operate` 和 `stop`。可管理全部本地工程和标签。私有 Skill 和当次运行输出仍各自检查授权。 |

默认 `tools/list` 共 20 项，覆盖[动作目录](AI-ACTIONS.md)的 88 个外部动作。

- 10 个常用工具直接调用。`state`、`read`、`find`、`edit`、`write`、`build`、`run`、`log`、`sdk_read`、`sdk_search`。
- 5 个分类入口为 `workspace`、`editor`、`runtime`、`git`、`terminal`。`op` 指定动作名，其他参数同级。例如 `{"name":"terminal","arguments":{"op":"terminal_grep","text":"main"}}`。分类不能相互替换，也不能额外指定 `action`。
- 5 个协议入口为 `pairing`、`inspect`、`operate`、`screenshot`、`stop`。`runtime(op="stop")` 只停程序或构建，`stop` 还可中断任务。`workspace(op="done")` 结束本轮控制权。

用 `inspect(topic="actions")` 查签名和入口映射，`inspect(topic="schema", action="terminal_grep")` 查单项原始约束。使用分类入口时，将原始的 `action` 改为 `op`。旧脚本仍可直调原动作名（停止运行用 `stop_run`）或通过 `operate` 执行。新版桌面 stdio 转发手机的定义和调用，另支持等待新需求。桌面 1.0 保留原有 8 项和 `oneOf`。旧名 `status`、`request`、`project`、`diagnostics` 继续兼容。

内置 Agent 普通任务共 19 项。与外部共用 10 个常用工具和 5 个分类，另有 `web_fetch`、`web_search`、`ask_user`、`tools`。`tools()` 返回当前任务索引，`tools(name="git")` 返回该类签名，`tools(name="git_commit")` 返回该动作的调用方式与参数。支持图片的内置 Agent 另有 `browser`，不提供外部应用的 `device` 操作。`tools(name="network")` 汇总本次可用的 Web Search（`web_search`，采用 Exa）、`web_fetch`、内置浏览器和源码导入操作，不新增模型工具。只有独立网页自测使用 11 个浏览器动作与 `ask_user` 的专用菜单。每次调用仍由当前会话按原子动作检查参数、前台和授权。

两个 SDK 工具只读取随包的头文件，可以并发，但仍需前台执行授权并计步。直接调用 `sdk_search` 时传 `{"path":"openxr/","text":"xrCreateInstance("}`。兼容写法为 `operate` 加 `{"command":{"action":"sdk_search","path":"openxr/","text":"xrCreateInstance("}}`。直达工具拒绝另传 `action`。两者共用同一解析器、执行器、授权和取消路径。`inspect` 中读取 Skill 会登记使用，不能将整个工具当成无副作用的并发查询。

1. 按 `tools/list` 给出的名称和 `inputSchema` 调用。例如 `tools/call` 的参数为 `{"name":"read","arguments":{"path":"main.cpp"}}`。旧客户端亦可调用 `operate`，传 `{"command":{"action":"read","path":"main.cpp"}}`。
2. 查有哪些动作时用 `inspect`，传 `{"topic":"actions"}`。问号表示可选参数。
3. 需要精确类型时用 `inspect`，传 `{"topic":"schema","action":"edit"}`。只返回这一项的参数要求。手机执行前仍会校验全部字段、前台状态和授权。

## 内置浏览器

本版不再配对无线 ADB，不能控制其他应用。浏览器继续支持 VicoFun 内网页任务，详见[网页授权与回读](DEVICE-CONTROL.md)。

## 视口试玩

内置 Agent 用 `run` 并设置 `keep=1` 可让游戏继续运行。外部 MCP 调用 `run` 后用 `runtime(op="execution_status")` 核对同一运行 ID，再以 `inspect(status)` 检查平面视口是否可见、有焦点，之后通过 `runtime` 发 `tap`。App Functions 的 `tap` 单独授权，纯对话与分享导入没有执行权。

下面三条分别是点击中心、按住 600 毫秒、左侧保持按下同时向右拖动第二指。每行是一条独立的指令。

```jsonl
{"action":"tap","x":500,"y":500}
{"action":"tap","x":200,"y":800,"durationMs":600}
{"action":"tap","x":200,"y":800,"x2":630,"y2":650,"endX2":900,"endY2":650,"durationMs":350}
```

坐标按平面视口内容归一化到整数 0 至 1000，左上角为原点。给任一手指提供成对的终点坐标即可拖动。双指同时操作，共用 40 至 5000 毫秒的时长。用户手动按下优先，暂停、视口坐标系变化、切到后台或撤权会中断操作。事件只发送到当前运行的工程，不能点击编辑器、系统或头显界面。工程用 `studio::touches()` 或 `studio::poll_motion()` 接收，C++ SDK 不提供注入接口。

`sent=true` 表示发送完成。核对游戏是否响应时，内置 Agent 可查 `frame`，MCP 可取 `screenshot`，也可查看日志。AppFunctions 只能查已授权的状态和日志，建议工程在关键操作后打印状态。未收到画面时不能声称看到了结果。

## Android AppFunctions

### 跨工程查看与返回

先用已获本人授权的 `ui(action="ui_list")` 查看「工程」页控件。假设 B 已有存档，用户又手改了 B 的源码，需要参考 A 的实现。

1. 用本次列表中的目标执行 `ui_click` 打开 A。核对 `projectChanged=true` 和 `returnProject` 指向 B。打开 A 不会把 B 的手改写入命名存档。
2. 在 A 重新获取控件。读取源码需单独授权 `readFile`。同一时刻只能暂存一个返回点，其他调用方无法接管。如果 A 也有未保存改动或标准输入，请先按用户要求保留这些内容。返回前需保存或明确处理 A 的改动，并清空 A 的标准输入。
3. 同一调用方在本次前台重新列出工程，打开 `returnProject` 指向的 B。核对当前工程、恢复的草稿和标准输入。返回后对手改过的文件先重新 `readFile`，再用 `edit` 局部合并。读取 A 的同名文件不会解除 B 的编辑保护。

如果 B 的存档在此期间被改动，切换会被拒绝，当前工程和恢复副本保留。不要自动覆盖或重放旧操作。用户手动切换、撤权或离开前台会结束本次暂存关联。需要恢复时，由用户核对「工程 → 恢复上一个工程」中的副本。标准输入仅在本次访问中保留。

### 授权与函数列表

同一工作区的内置 Agent、外部 MCP 和 AppFunctions 共用编辑保护。每次手动修改都会让旧版本的读取记录失效。文件被他人改动后，局部替换需先读到最新文件的非空片段，并且 `old` 在当前文件中恰好出现一次。整文件覆盖、删除、移动和撤销要求读完受影响的已改文件。多个调用方各自重读，不能借用别人的结果。换工程后 AppFunctions 必须重新枚举控件，其他函数的工程授权失效。

「AI → 外置 AI → AppFunctions → 复制接口说明」可获得包名、标识和参数。目标包名使用安装包实际 ID（常规版 `dev.vklab.lab`，Agent 5 为 `dev.vklab.lab.agent.preview`），函数标识以 `dev.vklab.lab.StudioFunctions#` 开头。Android 16 使用平台静态索引与 AppFunctionService，返回值为 `PROPERTY_RETURN_VALUE` 对应的 JSON 字符串。首次调用显示调用包、工程和功能范围。勾选「同时允许读取本工程状态、文件列表、源码和日志」可一次授权四项读取，默认不勾选。编辑、构建、运行、执行状态、界面控制和视口试玩需各自授权。界面操作许可覆盖本机全部 VicoFun 工程和标签，切换工程后原控件立即失效，须重新调用 `ui_list`，用量统计延续。其他函数仍需按当前工程授权。切后台、切换审批或开始其他控制任务后全部失效。存在其他控制会话、工作区已变化、用户拒绝、切后台、取消或超时都会阻止执行。

| 后缀 | 参数 | 结果 |
| --- | --- | --- |
| state | 无 | 工程名、文件名、编辑器及运行状态 |
| listFiles | 可选 offset | 最多 128 个路径 |
| samples | 可选 sample、path、offset、limit | 单独授权查阅随包示例。无参返回 ID，加 sample 列源码路径，再加 path 分页读取。四项工程读取的组合授权不含此函数 |
| readFile | path，可选 offset | 最多 1800 字符的工程源码 |
| listSkills | 可选 offset | 已开放的工程文档和 Skill 简介，独立授权 |
| readSkill | name，可选 path、offset | 已开放的正文或 references/ 中的单份文本，独立授权 |
| diagnostics | 可选 offset | 最多 1800 字符的日志 |
| edit | path、old、text | 展示原文与替换内容，确认后只改草稿中的唯一匹配。若用户或其他调用方改过文件，先用自己的 `readFile` 重读，不保存、不运行 |
| build | 可选 rebuild | 保存当前版本并编译，返回 ID。完成后 `executed=false`，没有程序退出码。 |
| run | 可选 rebuild | 保存、编译并启动。独立于 build 授权，不自动重发。 |
| status | 无 | 读当前工程最近一次操作阶段、ID、时长和执行结果。单独授权，不含日志或源码。 |
| ui | action，按动作附 target、text、value 或 offset | 仅允许上文五种 UI 动作。切换工程时返回 `projectChanged`，存在暂存草稿时向对应调用方返回 `returnProject`。运行和删除等高风险操作仍遵守审批设置 |
| tap | x、y，可选 endX、endY、durationMs、x2、y2、endX2、endY2 | 在当前工程运行中的平面视口内模拟单指或双指，返回 sent |

offset 是从零开始的 Long，rebuild（0 或 1）、value 和 tap 的全部参数为 Long，其余为字符串。编辑的每段文字上限 1200 字符。各调用方分别统计用量。未开放任意指令转发或截屏。系统助手与获平台授权的第三方 Agent 使用同一接口。[Android 官方说明](https://developer.android.com/ai/appfunctions) 和[权限说明](https://developer.android.com/reference/android/Manifest.permission#EXECUTE_APP_FUNCTIONS)列明跨应用访问的运行时限制。仅安装 Agent 或声明权限不足以保证访问。手机界面显示服务可用仅表示系统提供此服务。

## 电脑 Codex 通过 MCP 操作

手机上只有「开启 MCP」一个连接按钮。电脑端按[自动配对和手动导入](#电脑端自动配对)选择连接方式。桌面适配器仍能识别旧手机生成的邀请。

配对后，先让 Codex 用 `pairing` 查询状态。进入 `ready` 后，优先选用列出的工具。可以要求“读 main.cpp，把常量 17 改成 42，读回核对，只编译并给我构建结果”。遇到后台提示时先回到 VicoFun，再让 Codex 查询状态，避免重复提交编辑。

### MCP 请求记录

连接后，顶部在工作时显示工具名，完成后短暂保留。MCP 页显示最近四次操作的时间、工具、执行中或完成状态和耗时。持续执行的请求优先展示，`operate` 显示通过参数校验的具体动作。连接核对、工具目录查询和状态轮询也会出现。成功表示该请求返回成功，异步编译、运行和产物仍需单独检查。记录只保留在当前会话内存里，断开清除。没有参数、正文、文件路径、密钥或配对码。

### 文件输入输出与授权

内置 Agent、对话、手机和桌面 MCP、分享导入与 AppFunctions 的环境说明都包含 [C++ 文件接口](RUNTIME-FILES.md)。工程中的 `<studio_files.hpp>`、`android/bitmap.h`、`media/NdkMediaCodec.h` 和 `media/NdkMediaMuxer.h` 可按渠道权限查阅。让程序在结束前重新打开产物、校验格式、输出不含私有信息的统计。日志需要相应的读取授权，不能根据编译成功推断文件有效。

首次环境说明列出相对路径、输入授权、输出位置、临时区和系统选择器的限制。AI 发起的运行获得空的 `input`，调用系统选择器会得到 `EACCES`。用自造数据试跑并读回输出。需要真实文件时，让用户手动运行，程序可发起 `pick_file` 选择只读副本或 `save_file` 另存。图形循环用异步请求和 `poll()`。用户也可在「文件输入输出」中预先导入或另行保存、分享。运行目录不会自动加入工程、AI 创作包、MCP 或 AppFunctions 的文件列表。不要将文件内容或文件名打印到将发给模型的日志。图形和空间进程仍与应用同 UID，只授权可信代码。

内置 Agent 查询 `runtime(op="execution_status")` 时，`phase=finished` 表示已取得终态。即使查询成功，程序也可能以 `status=error` 结束。请核对 `executed` 和 `exitCode`，仅编译时没有程序退出码。暂停或恢复的 `pending` 表示请求与已确认状态尚未一致，运行中的 `pauseRequested` 记录目标状态，实际阶段以 `phase` 为准。

任务确实需要预览结果时，用 `execution_status` 取得本任务最近一次成功运行的 `id`，随后按需调用 `output_list(runId, path?, offset?)`、`output_stat(runId, path)` 或 `output_image(runId, path)`。首次由本人确认本次输出的收件方。只提供该次输出目录的条目、文件字节数和 SHA-256、PNG 或 JPEG 预览，不读取其他运行、输入、临时目录和链接。失败、中止、仅编译或另一次运行开始后不可用。切换工程也会失效。

### 查阅 SDK 头文件

内置 Agent 和获得操作授权的 MCP 客户端可以查阅当前安装包里的 C/C++、Android NDK、Vulkan、OpenXR、TinyGLTF 和 VicoFun 头文件。带 PICO Spatial SDK 的版本也能查到 `SpatialPack.h` 等文件。头文件存在仅表示能查阅编译接口，设备是否有相应运行时仍需单独检测。

三个动作都是只读的。内置 Agent 查询时会将命中结果发给所选模型，MCP 会将结果交给调用方。查询范围限于打包的头文件，不包括工程文件、设备存储中的其他目录或二进制库。对话预览和导出的 AI 创作包没有这些工具。

获得执行授权后，MCP 客户端可在同一会话中同时发送最多两条 `sdk_search` 或 `sdk_read`。每条使用独立 POST 和不同的 JSON-RPC `id`，按响应的 `id` 匹配结果。两次查询各计一步。第三条或混入其他 `operate` 动作会被拒绝，不排队、不计步。`sdk_list`、工程 `read`、写入、编译和界面操作仍需独占。工程读取会更新手工编辑保护，不能与其他操作交错。

查询超时只取消该请求。`stop` 工具、重载工程、任务结束、切后台、撤回执行授权和断开连接会取消尚未交付的查询。恢复前台后先核对 `pairing`，不要重放可能已执行的操作。

| 动作 | 用法 |
|---|---|
| `sdk_list([path],[offset])` | 按路径片段筛选，忽略大小写，每页最多 48 个路径。可用 `vector` 查找没有扩展名的 C++ 标准库头文件。 |
| `sdk_search(text,[path],[offset])` | 按单行原文查找，区分大小写。可限定一个文件或以 `/` 结尾的目录，如 `vulkan/`。每页最多 8 行，返回路径、行号和命中片段。 |
| `sdk_read(path,[line],[offset],[limit])` | 用返回的完整路径读取，行号从 1 起。每次默认读取 1800 个 UTF-16 代码单元，最多 8000 个。 |

例如在 MCP 中依次调用 `operate`，先定位头文件，再找方法声明。

```json
{"command":{"action":"sdk_list","path":"SpatialPack"}}
```

```json
{"command":{"action":"sdk_search","path":"SpatialPack.h","text":"WindowContainerCreateArgs& setActivityClass("}}
```

将命中的 `path` 和 `line` 交给 `sdk_read`。以下行号对应本次测试使用的 SDK。切换版本后以实际结果为准。

```json
{"command":{"action":"sdk_read","path":"SpatialPack.h","line":57165,"limit":400}}
```

如果返回了 `next`，续页时保留原查询条件，把 `next` 填入 `offset` 并移除 `line`。三个动作的偏移分别按路径数、命中行数、UTF-16 代码单元计。

### 操作参考

外部 MCP 优先直接用表中的工具名。通过兼容 `operate` 调用时把 `action` 和参数放进同一个 `command`。下面是常用示例，详情以[从共享定义生成的清单](AI-ACTIONS.md)为准。

| 用途 | 指令及参数 |
|---|---|
| 状态和设备 | `state`、`capabilities`、`help` |
| 创建或切换 | `new(name)`、`sample(sample,[name])`、`projects([offset],[text])`、`open(name)`、`save([name])`。示例 ID 在 state 的 samples 中。用 `open` 返回 `state.returnProject` 时核对 `draftRestored`。 |
| 存档和示例标签 | 获准操作后调用 `tag(target,[name 或 sample],[text])`。`list` 查看标签和目录，`add` 和 `remove` 通过 `text` 指定一个标签。省略 `name` 和 `sample` 时使用当前存档。全局 `rename` 与 `delete` 命令只供内置 Agent 使用。 |
| 查阅 | `list([offset])`、`read(path,[offset])`、`find(text)`、`stat(path)`、`select(path,[line])`。read 以 UTF-16 偏移分页，续读使用 next。 |
| [SDK 头文件](#查阅-sdk-头文件) | `sdk_list`、`sdk_search`、`sdk_read` |
| 修改 | `write(path,text)`、`edit(path,old,text)`、`mkdir(path)`、`move(path,to)`、`remove(path)`。edit 要求唯一原文。禁止移动或删除 main.cpp，目录只能空删。 |
| 构建与运行 | `stdin(text)`、`build`、`run`、`play`、`execution_status`、`log`、`stop_run`。MCP 启动回执的 `autoSaved=false` 表示没有更新命名存档，用同一 `id` 核对结果。`apk_status` 校验工程清单并报告导出是否进行中。 |
| 预览 | `selection`、`image(path)`、`audio(target,path?,value?)`、`output_list`、`output_image`、`screenshot`、`pause`、`resume`、`vr`、`tap` |
| 视图 | `view(target)` 支持 code、console、files、projects、samples、full、expand、collapse。 |
| 文件树和差异 | `tree(target)` 展开或收起文件树。`diff([path],[offset])` 在外部仅查当前执行授权中本工程的修改。用 `open` 返回暂存工程可继续比较，手动重载会清空。 |
| 启动窗口 | `window(target,old,text)` 逐项修改工程草稿的默认值。先查 state.windowDefaults，布尔值按字符串传。 |
| 结束 | `done(message)` 或 `handoff(target,[path])`。后者打开 share、import、asset、details、vr，asset 的 path 指向已有目录，details 的 path 指向已有文件。 |

## 接入边界

- VicoFun 保留模型目录、现有账号连接、审批、工作区、版本与执行器。`AgentDriver` 是唯一 Java 接口边界。内置 Agent 使用所选框架的会话、上下文压缩和事件，直接调用 `TaskActions`。外置客户端自主管理对话和任务，使用独立的 Streamable HTTP。
- Chat 不提供工具。API 提供方用相同的连接和单请求编解码执行一次无工具提示。ChatGPT 套餐继续使用已授权的本地 Responses 连接。模型无法接管授权或直接持有 API Key。
- `StudioActionSchema` 生成模型和 MCP 的动作参数表及操作帮助。手机端通过 `StudioActions` 统一验证命令。执行授权、工程目标核对及用户手改保护留在手机。MCP 无内置专用的历史回查和直接删除存档命令。获准操作后可以使用对应的工程界面。
- Wi-Fi 经用户主动开启的[设备连接前台服务](https://developer.android.com/develop/background-work/services/fgs/service-types)维持。仅在该网络的具体地址监听。TLS 1.3 每次开启生成独立 AndroidKeyStore 密钥，客户端在发送任何 HTTP 头之前核对完整证书摘要，不用代理、重定向或明文回退。原生 MCP 在初始化时发放独立的会话标识，后续验证邀请路径、客户端地址和会话标识。兼容工具的单次凭证经 `POST /v1/pair` 原子兑换独立的内存会话凭证。单次网络请求和操作保留错误处理及资源保护，连接没有应用设定的总时长或空闲期限。面向更高 Android 目标版本时需要重新核对[本地网络授权](https://developer.android.com/privacy-and-security/local-network-permission)。

## 当前版本的验证路径

构建、升级上游依赖、回滚和快速回归见 [Agent 维护手册](AI-UPGRADE.md)。四种入口与人工操作差异见[能力矩阵](AI-COVERAGE.md)。旧版双引擎对照只保留历史收据的离线分析工具。当前界面只有 Agent 和对话，比较时按构建和提交区分。

### 本机 ChatGPT 接入范围

仅限符合条件的[个人本地非 Play 构建](BUILD-THREE-DRIVERS.md)（`-PlocalCodex`，含自行签名的 ARM64 个人版）。普通直装版通过兼容的 OpenAI API 或 DeepSeek 连接使用 Codex。普通直装版、Lite 和 Play 均关闭套餐登录。

1. **登录前**，在「内置 AI → OpenAI」选择 ChatGPT。VicoFun 免费，符合条件的请求会使用你的 ChatGPT 套餐额度或点数。阅读提示后点「使用 ChatGPT 继续」，直接进入系统浏览器的 OpenAI 授权流程。VicoFun 不再另弹账号或工作区选择框。OpenAI 会收到安装标识和申请的权限。请在系统浏览器核对账号、工作区和授权范围。登录和允许使用套餐是两项权限，身份验证通过但未授权套餐时，不能推理，也不会转用 API Key。
2. **发送前**，核对模型、历史、附件与审批。发送后 OpenAI 会处理消息、选定上下文和已授权的工具结果。登录本身不会导入 ChatGPT 的历史。仅发送有权分享的材料。AI、MCP、AppFunctions 和工程代码均没有代替本人登录、同意授权或切换计费方式的操作入口。
3. **使用中**，账号设置优先显示由已验证身份信息生成的遮罩邮箱，无法取得时显示「已登录」。模型按钮显示当前账号已解析的实际型号和本人选择的思考强度。套餐模式下展开选择器即可查看套餐状态并[管理用量](https://chatgpt.com/settings/usage)。原账号设置也保留用量入口。系统浏览器登录可在切出时继续。登录后会请求系统验证，以便在试跑代码时保持加密登录。没有安全锁或未完成系统验证时，试跑代码后仅保留到进程结束。

   ChatGPT 首次登录的套餐说明不授予后台权限。本人在「AI → 通用设置 → 后台继续任务」勾选一次，即允许当前账号在后台发送请求。旧登录未明确同意或此前拒绝时保持关闭。选择随当前授权保存，退出或授权失效后不沿用。取消勾选会释放后台传输服务，当前任务可在前台继续。已启动的对话或 Agent 使用普通流式请求，可能消耗套餐额度。网页、截图和审批需要前台。Android 可能停止服务，已记录的进度供返回时核对，不自动重试。已发出的数据和既有用量无法撤回。详见 [SIWC 条款](https://openai.com/policies/sign-in-with-chatgpt-terms/)和[接口限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)。
4. **退出登录**，先停止任务，在齿轮菜单打开「ChatGPT 账号」，核对当前账号和清除范围后点「退出登录」。退出会清除当前账号在此设备的凭据、对话、历史选择与待恢复回复，保留其他账号、工程和注册记录。旧版已锁定的登录若无法识别归属，请先解锁再退出。能读取续期凭据时，应用会尝试撤销该会话。锁定时清除本机登录、改装不支持套餐的版本后清除本机登录，或远端撤销未确认时，请在 ChatGPT 设置中断开 VicoFun。本机清除失败时，先重试清除再登录。
5. **再次登录**，由本人发起官方授权。VicoFun 只启用当前订阅账号并优先复用相应注册。旧版本的其他注册记录与历史会保留，不合并、不作为登录选项展示。只有注册索引损坏且无法读取时，才会提示是否忘记该本机记录。忘记记录不会撤销远端访问。详见 [OpenAI 账号与会话说明](https://developers.openai.com/siwc/token-sharing-open-source/profiles-and-sessions)。

按 [OpenAI 本地应用授权](https://developers.openai.com/siwc/token-sharing-open-source)、[模型及推理](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference)和[预览限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)，继续由 VicoFun 校验 `chatgpt.tokens.use.direct`，读取当前账号的模型目录，只向 `/v1/responses` 提交 `store=false`、`stream=true` 和完整的 `input` 数组。使用账户提供的模型与思考强度。目录明确声明不支持工具的模型会被拒绝，缺少能力信息时最终以服务响应为准。付费或远程托管分发的适用性需另行确认。

`StudioResponsesClient` 接收模型信息和消息，不能取得登录凭据、连接地址或授权。从 `StudioActionSchema` 生成的函数及原始 schema 在 ADK 的套餐请求中放入 `studio` 命名空间。JNI 基准由宿主转为 `functions` 分组。独立组件版支持原厂 Code Mode，通过本机 `vf` MCP 核对编辑器操作，详见[协议校验](CODEX-RESPONSES.md)。禁用托管 MCP、跨请求服务端会话和自动重发。只有成功收到 `response.completed` 才能按 `call_id` 交给当前 Agent 调用工具。密文续轮数据仅在该任务内回传，不写入对话、日志或回执。工具执行仍受前台、授权、版本和停止检查约束。

## 验证

在仓库根目录运行 `python -B tools/test_agent.py -v` 可检查电脑端工具。JVM 套接字测试需要先构建调试包、设置 `JAVA_HOME`，再将 `STUDIO_TEST_JARS` 设为 org.json 的 json-20250517.jar 和 gson-2.11.0.jar 两个文件的完整路径，Windows 用分号分隔。SDK 互通测试还需要 Python 的 mcp 包。测试输出会标明跳过的项目。测试用的 `tools/agent_loop.py` 仅兼容旧版 StudioLab 的 console 和 game 模式。当前工程使用上文的 MCP 或 `tools/studio_agent.py`。

在专用、未登录、没有个人数据的 Android 16 x86_64 测试模拟器运行。测试会切换工作区，并运行测试代码。先构建并安装主包和 Android 测试包。测试包会操作常规版的工作区，请使用可丢弃的测试环境。

```powershell
if ((adb -s emulator-5566 emu avd name | Select-Object -First 1).Trim() -ne 'VulkanStudio_API36') { throw 'Unexpected emulator' }
adb -s emulator-5566 shell am instrument -w -e exercise operator dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise login-stop dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise editor dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
python -X utf8 -B tools/test_operator_device.py
# 实际空闲 190 秒，复用同一连接开始下一轮，模拟客户端异常退出
python -X utf8 -B tools/test_operator_device.py --idle
# 用 Codex app-server 的原生客户端直连这个无账号 AVD 的一次性 ADB 邀请。也支持专用 StudioMcp36。
# 使用临时目录、临时 Codex 配置及短期 ADB 转发，验证工具发现、授权边界、OpenXR、状态和断开，不启动模型回合。
python -X utf8 -B tools/test_operator_device.py --codex
# Android 16 的系统调用方授权需要单独核验。
adb -s emulator-5566 shell am instrument -w -e exercise functions dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# 平台函数映射、受保护输入、存档筛选及人工导入版次和确认。
adb -s emulator-5566 shell am instrument -w -e exercise boundaries dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# 使用无账号、无私人工程的测试 AVD。adk-mcp 仅测试外部 Kotlin 客户端。
# agent-flow、adk-mcp 和 mcp-sdk 按中文标签查找控件。使用 VicoFun 中文界面，
# 确认模拟器已启动完成且没有系统对话框挡住编辑器。mcp-sdk 包含实际 120 秒超时。
adb -s emulator-5566 shell am instrument -w -e exercise adk-mcp dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise agent-permissions dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise agent-flow dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise agent-draft dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise agent-run dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# 仅在专用模拟器已开启 Wi-Fi 时运行
python -X utf8 -B tools/test_wifi_device.py
adb -s emulator-5566 shell am instrument -w -e exercise mcp dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# mcp 已含同会话逆序响应和排他性检查。下面的附加测试还会等待真实的 120 秒超时。
adb -s emulator-5566 shell am instrument -w -e exercise mcp-sdk dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# 核对新建、手动替换、同名工程、读取和控制授权，以及保留同一连接
adb -s emulator-5566 shell am instrument -w -e exercise mcp-scope dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# 真实移除独立 Android 任务，并检查同一连接和主任务退出
adb -s emulator-5566 shell am instrument -w -e exercise mcp-tasks dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# 可选慢测。亮屏退到桌面超过两分钟，保持事件流并检查恢复后的访问权限。
adb -s emulator-5566 shell am instrument -w -e exercise mcp-idle dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# 以下测试需要 Python mcp SDK 和 httpx
python -X utf8 -B tools/test_wifi_device.py --native
python -X utf8 -B tools/test_wifi_device.py --phone
# 可选。使用专用模拟器的离线系统语音，检查超过单次朗读长度的回复能否分段完成。
adb -s emulator-5566 shell am instrument -w -e exercise speech dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
```

第一项以预设模型回复验证编译修复、输入输出、提问、连续触摸、暂停恢复、上下文、存档确认、标签、资源替换和导出。`providers` 请在[隔离测试包](DRIVER-DEVICE-TESTS.md#隔离服务和模型连接)上另跑，用内存 HTTPS 核对四家 API 的连接、工具、图片、取消和前台恢复。`login-stop` 在普通直装版核对提供方选择和套餐入口禁用。请按[专用套餐测试包](DRIVER-DEVICE-TESTS.md#隔离服务和模型连接)的独立包名和测试入口另测 `login-stop`，拦截浏览器跳转，核对披露、等待授权、手动取消和草稿保留。`editor` 比对保存基准、草稿重开和横竖屏切换。后续分别验证本机协议、平台 AppFunctionManager 和 Wi-Fi 直连。模拟器只允许向宿主主动连接，测试 APK 用两端 TCP 转发原始 TLS 字节，主机只替换套接字路由。Wi-Fi 测试中 ADB 仅安装和控制专用模拟器，不传配对数据或工程请求。局域网另一部手机的测试由电脑上的 SDK 模拟客户端。ADB 自动配对和旧版回环测试单独使用端口转发。线上模型、真实语音服务和头显体验需要分别验证。

### 0.12.0 至 0.16.3 原位升级测试

仅用于可丢弃的离线 x86_64 测试模拟器。准备同签名、未登录、启用记住对话且历史为空的常规版 0.12.0 至 0.16.3，至少保存一个工程并保留工作草稿。先安装新版测试包，运行 `-e exercise upgrade-seed`，由旧版写入合成登录和加密问答。再用 `adb -s emulator-5566 install -r` 覆盖安装新版主包，运行 `-e exercise upgrade`。复核桌面入口、工程内容、存档可读性、会话关联和旧问答。测试结束会清理合成登录和该条问答。两次测试之间不要清空数据或卸载应用。
