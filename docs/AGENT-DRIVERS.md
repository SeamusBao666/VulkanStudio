# 内置 Agent 驱动

在内置 AI 的模式按钮选择 **对话**、**Agent · Codex** 或 **Agent · ADK**。账号和模型另选。驱动没有保存记录时默认 ADK。旧版 Koog 选择迁移到 ADK，已有 ADK、Codex 选择及对话模式沿用。共享会话、工程、账号与审批选择不随迁移清除。若保存的驱动无法加载、渠道不允许或所选连接不匹配，会显示原因，需本人切换可用组合。不会自动换账号、模型或驱动。

请先等待当前任务完成或停止，再切换。切换保留所选历史、附件和输入，清除上一任务的自动授权范围。有待处理的预览时请先应用或丢弃。对话没有工具执行权。授权、审批模式、系统确认均由本人操作，外部客户端不继承内置授权。

个人 ARM64 版还有 [Agent · Antigravity](ANTIGRAVITY.md)。它通过 ACP 连接本机由本人授权的原厂进程。登录、模型和会话归该 CLI，工程事务与其他驱动共用。

## 个人 ARM64 版与桌面工具的差异

以本仓库接入的版本为准。默认安装保留 ADK。原厂的登录资格、模型配额和 Android 权限各自生效，安装可选组件不会扩展工程授权。

| 能力 | ADK | Codex CLI | Antigravity |
| --- | --- | --- | --- |
| 部署 | 应用内 Kotlin Runner，支持已接入的 API 与可选本地模型 | 按需安装同签名、独立 UID 的 Runtime，使用上游 App Server | 本人选用 Termux 与原厂 CLI，经 ACP 配对，登录留在原厂 |
| 工程与工具 | 直接调用任务的原子工具 | VicoFun 任务 MCP 与限范围的工作副本 | 按上游支持向会话提供同一任务 MCP |
| 并行与子任务 | 框架调度受限的并行只读查询，未提供通用子 Agent 入口 | 上游 multi_agent 能力受任务配置与授权约束，独立网页自测禁用 | 只采用协商成功的功能，未承诺子 Agent |
| 连续工作 | 当前任务的内存会话、编辑器历史和中断后核对 | 在身份、型号和工作区满足续接条件时恢复线程 | 依上游声明和连接状态加载会话，断开后重新配对 |

三者复用编辑器 Git、本人选中的文档与文本 Skill、工程终端及示例源码。终端的工程命令不等同于可任意执行的系统命令。应用不安装桌面插件、执行 Skill 附带脚本或借用其他调用方的 MCP 凭据。原厂工具的初始化、合成推理和真实账号任务分别验收。更换运行时前先核对 Android 原生依赖、安装体积、可用会话与撤权，不为补齐桌面功能引入虚拟机、root 或另一个工具循环。

## 供应商和接入方式

OpenAI 的订阅与 API Key 各有授权、配额和计费方式。下表列出应用接入的协议。合成测试使用模拟账号、目录、供应商回复和用量，不能据此判断线上配额、计费或模型质量。媒体和推理参数还须通过模型能力检查。

| 供应商和连接 | ADK Kotlin 2.2.0 | Codex App Server 0.180.0 |
| --- | --- | --- |
| OpenAI · ChatGPT 套餐 | Responses | Responses |
| OpenAI · API Key | Chat Completions | Responses |
| DeepSeek · API Key | Chat Completions | Responses |
| Google · Gemini API | GenerateContent | VicoFun 尚未接入 Codex |
| Anthropic · Claude API | Messages | [厂商不支持 Responses](https://platform.claude.com/docs/en/cli-sdks-libraries/libraries/openai-sdk) |
| GLM · 标准 API Key | Chat Completions | [Responses](https://docs.bigmodel.cn/cn/guide/develop/responses/introduction)（个人 CLI，4.7 Flash 有手机工具调用证据，其他账号和型号分开核对） |
| 本地 4B | 本机 llama.cpp | 不支持 |

- [Claude、Gemini 与 GLM 续接](PROVIDER-COMPATIBILITY.md)覆盖调用 ID、签名、工具结果、图片、错误和截断。个人 CLI 仅用既有官方 Responses 路由。未确认的合法 API 型号可由本人手选试用，不会自动探测、切换模型或增加权限。目录和测试边界见[可选组件](../tools/cli_runtime/README.md#厂商与数据范围)，参见 [DeepSeek 官方说明](https://api-docs.deepseek.com/quick_start/agent_integrations/codex/)。
- ChatGPT 套餐仅用于符合资格的[非 Play 个人本地构建](BUILD-THREE-DRIVERS.md)（`-PlocalCodex`，含自行签名的 ARM64 个人版）。按 [OpenAI 资格说明](https://developers.openai.com/siwc/token-sharing-open-source)复核用途和许可。仓库可以公开查看不代表已获得发行资格。普通直装版、Lite 和 Play 不使用套餐。不要复制其他应用的登录信息或在代码中放入凭据。
- 默认直装基准保留 ADK 和原有 Codex JNI。Lite 与 Play 只含 ADK。渠道限制优先于表中的协议支持。

## 个人 ARM64 候选包

使用 `-PphoneArm64 -PlocalCodex -Plocal4b -PcliProduct` 构建。该配置排除宿主内的 Codex JNI，改为前台显式连接同签名、不同 UID 的 VicoFun Runtime。组件另由 Android 安装、更新与卸载。未安装或签名不匹配时不启动 Codex，宿主可使用 ADK、对话及已配置的本地 4B。

CLI 在同一可见对话中可操作多个已授权本地工程，每批只接收一个工程的代码快照。Agent 打开或新建工程后自动同步，本人切换后先读 `state`。编辑器的 MCP 共用任务工具和授权，执行时核对工程、修订及调用身份，拒绝失效操作和重复写入。手动模式的编译运行只在编辑器确认一次。原厂需要本人确认时不能由模型或测试自动同意。上表的协议支持不等于当前账号已获授权。真实账号、图片和多文件恢复验收完成前，候选包只供个人测试。以下 JNI 描述适用于默认直装基准。

## 运行和编辑边界

1. 编辑器按选择只启动一个上游循环。[ADK](ADK-DRIVER.md) 使用原生 Runner、Model 和 BaseTool。ADK 通过唯一的 `AgentDriver$Adk` 服务加载。Chat 只借用单请求编解码，无工具与循环。
2. [Codex](CODEX-ISOLATED-BUILD.md) 由不导出的 Android 隔离服务加载。四条匿名管道分开处理 RPC 和模型传输。编辑器掌握账号、HTTPS 和工具执行，服务没有编辑器 UID 的私有目录、网络或凭据权限。仅注册受控动态工具，不开启自带 shell、文件工具、插件或内部 MCP 转发。不能把工具隔离当作操作系统沙箱。
3. Codex 每个新任务开启临时线程，工具集合固定，不恢复旧线程。运行中通过 `turn/steer` 在原任务补充文字和获准的图片。停止或中断后核对草稿再由本人继续。仅在完整收到模型终态、校验调用 ID、参数和权限后才交给共用执行器。停止或撤权关闭传输并使旧任务失效。流内失败、断开和缺少终态分别提示 CX-SSE-106、102 和 107，不自动重发。见 [RPC](CODEX-RPC.md) 和 [传输](CODEX-RESPONSES.md)。
4. StudioOperator、TaskActions、ToolMenu、ProjectVisit 和 EditGuard 共用业务动作、工程版本和前台授权。任务保留驱动、模型、请求、调用和实际返回的用量。未收到用量时不编造数值。不额外限制任务时长、步数或 token。外部 MCP、AppFunctions、Chat 预览和分享导入保留各自的授权入口。
5. 编辑器内存中的撤销和重做按工程记录。连续输入可以合并，多文件编辑、应用预览和还原草稿按实际逻辑操作记录。保存更新存档基线，不清空草稿历史。新编辑截断重做，冲突时拒绝覆盖。回退本身不改已保存版本，需再次保存才更新存档。历史不跨进程，最多保留八个工程，受内存预算和每工程最近 128 步限制。运行时输出、账号和外部文件系统不在撤销范围内。

## 构建、验证与升级

按[完整 APK 构建](BUILD-THREE-DRIVERS.md)准备主机。普通构建不需要模型账号，首次构建会从固定上游源码生成两个 ABI 并核验材料。APK 使用 `dev.vklab.lab`，签名匹配才可更新。按[设备回归](DRIVER-DEVICE-TESTS.md)使用 `-PdriverTest` 在空白模拟器测试独立包名。不要把 instrumentation 装到个人安装上。

升级任一上游时按[清单](AI-UPGRADE.md)逐项复查版本、平台变体、锁文件、许可和依赖树。Codex 还须重新验证 Android 补丁、模型目录、RPC、隔离 UID、取消、TLS、双 ABI 和 16 KiB 对齐。用相同空白工程对照两个驱动的真实编辑、读回、编译、stdout 和渲染帧，检查跨工程冲突、停止、任务统计和手动审批，再核对[能力矩阵](AI-COVERAGE.md)。

## QA88 个人版 Termux 入口

| 操作 | 授权和边界 | 可核验结果 | 验证 |
| --- | --- | --- | --- |
| Antigravity 和 [DSH](../tools/cli_runtime/dsh/README.md) 安装 | 共用 F-Droid 签名检查和一次直接调用授权，必须本人点选。Agent 不可设置外部命令或代同意 | 仅本次有效的本机状态帧显示阶段。最终以系统退出回执为准，等待可取消。缺少软件包才显示商店 | PICO 编辑器两入口的缺失和未授权检查。独立夹具执行固定脚本。Android 派发用替身 |
| Google 登录 | 先做本机只读核验。本人完成交互，登录记录不回传 | 缺失或版本错误显示 25 并指向安装按钮。账号状态由 ACP 确认 | CHECK 失败和缓存复用。Google 认证后未实测 |
| DSH 文本任务及停止 | 每次新会话。共用工程工具、审批和账号，不向 Termux 发送模型密钥 | 区分网络响应、等待 SDK、工具回执和任务总耗时。只观察现有 SDK 事件，未添加保活。停止不重发 | 原厂 SDK 合成四轮、延迟流、错误尾帧和取消。用户手机后台情况仍需复核 |
| 纯文本浏览器 | 共享浏览器组按模型能力给出 9 项操作。用户明确要求时可以打开空白窗口。当前标签另需本人确认，操作须使用有效帧和控件编号 | 不外发截图，不开放坐标盲点、按键或移动设备权限 | 编辑器实际点击发送并打开窗口。五路 DSH 官方 SDK 通过合成服务核对同一工具目录 |
| DSH 可选扩展 | DeepSeek 沿用原组件。OpenAI API、Claude、Gemini 和国内智谱共用按需扩展，继续使用所选账号和型号 | 账号凭据留在宿主。只发文字，原始回复和工具调用需匹配，未核验 ChatGPT 订阅方式 | 真实 ARM64 安装与本地模拟回复，厂商账号及计费请求未测 |
