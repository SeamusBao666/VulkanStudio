# 内置 Agent 驱动

在「AI → 内置 AI」的模式菜单选择对话或一个 Agent。个人 ARM64 版提供 **Agent · ADK**（默认）、**Agent · Codex** 和 **Agent · DeepSeek Harness**。旧 Koog 选择迁移到 ADK，保留其他已保存的模式、对话历史和审批选择。账号和模型另选。遇到渠道、协议或账号限制时提示原因，不自动换账号、型号或驱动。

请先等待当前任务完成或停止，再切换。切换保留所选历史、附件和输入，清除上一任务的自动授权范围。有待处理的预览时请先应用或丢弃。对话没有工具执行权。授权、审批模式、系统确认均由本人操作，外部客户端不继承内置授权。

## 个人 ARM64 版与桌面工具的差异

首次发送时连接所选组件。选模式不启动服务，也不扩大授权。组件无法连接时，可在「更多选项 → 管理组件」选择对应组件 →「重新连接」。重连只检查连接，继续工作前先核对草稿和上次执行结果。

| 能力 | ADK | Codex CLI | DeepSeek Harness（DSH） |
| --- | --- | --- | --- |
| 部署 | 主包内 Kotlin Runner | 独立安装 Codex Runtime，内含 App Server、ripgrep 和 PCRE2 | 独立安装 DSH，内含 Node.js、原厂 SDK 和 pi-ai 扩展 |
| 工程与工具 | 原生工具调用编辑器原子动作 | 任务 MCP 和获授权的工作副本 | SDK 工具通过任务 MCP 调用同一组动作，只接收文字结果 |
| 并行与子任务 | 框架调度受限的并行只读查询 | 原厂多 Agent 能力受任务配置与授权约束，独立网页自测禁用 | 仅开放当前任务工具，不提供额外的系统命令入口 |
| 连续工作 | 当前任务的内存会话、编辑器历史和中断后核对 | 身份、型号和工作区满足条件时可恢复线程 | 每次发送新建 SDK 内存会话，可沿用编辑器已保存的对话 |

三者复用编辑器 Git、本人选中的文档与文本 Skill、工程终端及示例源码。终端的工程命令不等同于可任意执行的系统命令。应用不安装桌面插件、执行 Skill 附带脚本或借用其他调用方的 MCP 凭据。原厂工具的初始化、合成推理和真实账号任务分别验收。更换运行时前先核对 Android 原生依赖、安装体积、可用会话与撤权，不为补齐桌面功能引入虚拟机、root 或另一个工具循环。

## 供应商和接入方式

下表是个人版的协议范围。能使用哪些型号还取决于所选账号、上游目录、工具和输入能力。五种 DSH API 已用原厂 SDK 和模拟应答核对请求、工具回执及收尾。真实 DeepSeek 手机任务只验证对应的账号和型号，不能证明全部服务、图片、配额或订阅可用。

| 供应商和连接 | ADK Kotlin 2.2.0 | Codex App Server 0.180.0 | DSH SDK 0.4.0-rc.2 |
| --- | --- | --- | --- |
| OpenAI · ChatGPT 套餐 | Responses | Responses | 尚未接入订阅认证 |
| OpenAI · API Key | Chat Completions | Responses | Responses |
| DeepSeek · API Key | Chat Completions | Responses | 原厂 DeepSeek API Key 插件，Messages |
| Google · Gemini API | GenerateContent | 尚未接入 | streamGenerateContent |
| Anthropic · Claude API | Messages | [兼容层未提供 Responses](https://platform.claude.com/docs/en/cli-sdks-libraries/libraries/openai-sdk) | Messages |
| 国内 GLM · 标准 API Key | Chat Completions | [Responses](https://docs.bigmodel.cn/cn/guide/develop/responses/introduction) | Chat Completions |
| 本地 4B | 本机 llama.cpp | 未接入 | 未接入 |

- DSH 使用[原厂 DeepSeek 插件](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.4.0-rc.2/packages/llm/llm-deepseek-api-key/README.md)。其余四种 API 使用[原厂 pi-ai 插件](https://github.com/deepseek-ai/deepseek-harness/blob/dsh-v0.4.0-rc.2/packages/llm/llm-pi-ai/README.md)和 [pi-ai 1.12.0](https://github.com/earendil-works/pi/blob/v1.12.0/packages/ai/README.md#supported-providers)。国内 GLM 使用定制端点配置，标准 API 与 Coding Plan 不通用。DSH 按当前账号目录选型，GLM 可使用登录后提供的两项预设或自填型号。
- 登录、重新授权或解锁后按接入方式使用官方目录和缓存。切换驱动或刷新目录保留用户手选的型号。能力声明缺失和厂商明确拒绝分开提示。已接入且可选择的型号允许本人试用，附件另行核对授权和能力。参见[兼容性复核](PROVIDER-COMPATIBILITY.md)、[Codex 组件](../tools/cli_runtime/README.md#厂商与数据范围)和 [DeepSeek 官方说明](https://api-docs.deepseek.com/quick_start/agent_integrations/codex/)。
- ChatGPT 套餐仅用于符合资格的[非 Play 个人本地构建](BUILD-THREE-DRIVERS.md)（`-PlocalCodex`，含自行签名的 ARM64 个人版）。按 [OpenAI 资格说明](https://developers.openai.com/siwc/token-sharing-open-source)复核用途和许可。仓库可以公开查看不代表已获得发行资格。普通直装版、Lite 和 Play 不使用套餐。不要复制其他应用的登录信息或在代码中放入凭据。
- 本分支的默认直装基准保留 ADK 和原有 Codex JNI。Lite 与 Play 只含 ADK。独立维护的 GP 分支以该分支的构建和商店说明为准。

## 个人 ARM64 候选包

使用 `-PphoneArm64 -PlocalCodex -Plocal4b -PcliProduct` 和配套签名清单构建，具体见[个人版安装与回收](../tools/cli_runtime/PERSONAL.md)。主包排除 Codex JNI，按需连接同签名、独立 UID 的组件。账号和请求凭据留在主包。Android 负责安装、更新和卸载。组件缺失或身份核验失败时只影响所选路径，ADK、对话和已配置的本地 4B 仍可用。

Codex CLI 在同一可见对话中可操作多个已授权本地工程，每批只接收一个工程的代码快照。Agent 打开或新建工程后自动同步，本人切换后先读 `state`。编辑器的 MCP 共用任务工具和授权，执行时核对工程、修订及调用身份，拒绝失效操作和重复写入。手动模式的编译运行只在编辑器确认一次。原厂需要本人确认时不能由模型或测试自动同意。上表的协议支持不等于当前账号已获授权。真实账号、图片和多文件恢复验收完成前，候选包只供个人测试。

DSH 校验原厂请求与工具调用身份后，由编辑器复核任务授权、工程及修订。未知工具不执行，可向模型返回文字纠正信息。截断时不执行不完整的调用，有限次纠正后仍失败则保留已确认进度。工具已落地但结果未确认时先检查工程，不能通过重连重放操作。图片不发往这条文字通道。

## 运行和编辑边界

1. 编辑器按选择只启动一个上游循环。[ADK](ADK-DRIVER.md) 使用原生 Runner、Model 和 BaseTool。ADK 通过唯一的 `AgentDriver$Adk` 服务加载。Chat 只借用单请求编解码，无工具与循环。
2. 默认直装基准的 [Codex](CODEX-ISOLATED-BUILD.md) 由不导出的 Android 隔离服务加载。四条匿名管道分开处理 RPC 和模型传输。编辑器掌握账号、HTTPS 和工具执行，服务没有编辑器 UID 的私有目录、网络或凭据权限。仅注册受控动态工具，不开启自带 shell、文件工具、插件或内部 MCP 转发。不能把工具隔离当作操作系统沙箱。
3. 上述 JNI 版 Codex 每个新任务开启临时线程，工具集合固定，不恢复旧线程。运行中通过 `turn/steer` 在原任务补充文字和获准的图片。停止或中断后核对草稿再由本人继续。仅在完整收到模型终态、校验调用 ID、参数和权限后才交给共用执行器。停止或撤权关闭传输并使旧任务失效。流内失败、断开和缺少终态分别提示 CX-SSE-106、102 和 107，不自动重发。见 [RPC](CODEX-RPC.md) 和 [传输](CODEX-RESPONSES.md)。
4. StudioOperator、TaskActions、ToolMenu、ProjectVisit 和 EditGuard 共用业务动作、工程版本和前台授权。任务保留驱动、模型、请求、调用和实际返回的用量。未收到用量时不编造数值。不额外限制任务时长、步数或 token。外部 MCP、AppFunctions、Chat 预览和分享导入保留各自的授权入口。
5. 编辑器内存中的撤销和重做按工程记录。连续输入可以合并，多文件编辑、应用预览和还原草稿按实际逻辑操作记录。保存更新存档基线，不清空草稿历史。新编辑截断重做，冲突时拒绝覆盖。回退本身不改已保存版本，需再次保存才更新存档。历史不跨进程，最多保留八个工程，受内存预算和每工程最近 128 步限制。运行时输出、账号和外部文件系统不在撤销范围内。

## 构建、验证与升级

按[完整 APK 构建](BUILD-THREE-DRIVERS.md)准备主机。普通构建不需要模型账号，首次构建会从固定上游源码生成两个 ABI 并核验材料。APK 使用 `dev.vklab.lab`，签名匹配才可更新。按[设备回归](DRIVER-DEVICE-TESTS.md)使用 `-PdriverTest` 在空白模拟器测试独立包名。不要把 instrumentation 装到个人安装上。

升级任一上游时按[清单](AI-UPGRADE.md)逐项复查版本、平台变体、锁文件、许可和依赖树。Codex 还须重新验证 Android 补丁、模型目录、RPC、隔离 UID、取消、TLS、双 ABI 和 16 KiB 对齐。在相同空白工程中，用本渠道提供的各个驱动核对真实编辑、读回、编译、stdout 和渲染帧，检查跨工程冲突、停止、任务统计和手动审批，再核对[能力矩阵](AI-COVERAGE.md)。
