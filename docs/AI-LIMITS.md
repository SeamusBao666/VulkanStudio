# Agent 用量与执行边界

内置 Agent、MCP 和 AppFunctions 均不设任务上限。用户可以补充要求、查看用量、停止任务或撤销授权。持续调用在线模型可能产生费用，请留意服务商的用量和账单。

## 从旧版本迁移

| 原有做法 | 当前决定与责任层 | 核验方法 |
|---|---|---|
| 编译运行次数、时长、步数、重复结果和连续失败 | 移除界面设置、调整工具与累计中断逻辑。升级后忽略历史偏好，无需手动清除。单次失败仍如实返回。 | 预置旧步数、重复和分钟数，再多次查询状态。确认授权仍有效且撤权后不能继续操作。 |
| 累计文本和带图请求次数 | 忽略旧全局及按供应商保存的上限。单次请求仍须满足模型、传输和设备容量要求。 | `SharedChecks` 检查连续调用后只累加统计值。 |
| 内置 3,000、外置 16,000、累计补充 12,000、单次 48,000 字符 | 删除这些输入门槛。保留用户原文和后续补充。过大时明确报错，绝不把截断的命令送给模型或工程。 | `scopeManualAutoAndUserReapproval` 通过发送框提交超过 18,000 字符的指令并核对尾部。 |
| 首轮代码 24,000、日志 6,000、历史 1,200 或 640、Skill 12,000 字符 | 删除旧规划器的拼接规则。Agent 首次给出工程状态、附件线索、明确所选日志和文档，按需通过 `read`、`skill_read`、`recall` 分页。历史使用最近一页，消息带下一页位置。Skill 受工程文本预算和显式授权约束。 | `ChatPlanner`、`OperatorContext` 不进 DEX。检查 `StudioOperator.ProviderTask.prepare` 和 `StudioActions` 的分页。 |
| 对话代码 320,000、请求 450,000、历史 32,000 字符 | Chat 没有工具，完整保留当前选择的源码快照和需求。附件不含未授权文档或未选二进制。较早历史按剩余预算选取，注明未附轮数。超出容量建议减少附件或使用 ZIP。 | `chatCompleteSourceAndNoPartialMutations` 验证超 50 万字符的代码和多处补丁原子性。 |
| 单动作 JSON、固定 50 轮换算图节点数 | 默认 ADK 关闭上游 500 次调用限制。Koog（已弃用）1.5.0 必须提供节点上限，默认 50 个节点约在 16 次读操作后停止。节点数随策略变化，当前传 `Int.MAX_VALUE`，不再另设低轮数。 | 驱动烟测校验长任务、原生压缩、多个工具和重复调用 ID。重复 ID 中止，合法轮询可用新 ID。 |
| 断线重试、隐藏失败、回退模型 | 只接受流式协议完整、ID 正确的回复。断线和不确定结果报告失败，用户核对工程、存档和运行 ID 后再继续。服务端上下文不足时不会偷偷切换计费路线。 | `ProviderContract` 和 `ChatGptDriverChecks` 使用合成服务检查错误、取消、权限和重放。 |

为兼容现有客户端，回执沿用 `taskBudget` 字段名，只报告实际用量。内置 Agent 每个出站请求计一步，同一轮从第二个工具开始再逐项计步。历史压缩会产生真实请求。MCP 统计收到的业务操作，AppFunctions 按前台调用方统计。`build` 和 `run` 启动后记录次数。步数和字符数不能代替服务方的 token 或费用统计。

## 保留的硬边界

| 项目 | 负责人和依据 |
|---|---|
| 工程、版本和授权 | VicoFun 维护 `EditGuard`、工作区身份、与调用方绑定的授权和差异。仅用户能改审批、选择账号、扩大披露范围和确认系统授权。手动重载同名工程也使旧任务失效。 |
| 执行顺序 | `SdkReads` 最多并行两项 SDK 只读查询，为 HTTP 事件和控制保留工作线程。工程 `read` 会更新手改保护，必须串行。写入、编译、界面和运行实例独占。 |
| 外部协议 | 每邀请一次初始化，未配对邀请 10 分钟。HTTP 请求体 2 MiB、头 8192 字节。桥接业务操作等待最多 120 秒，普通查询 15 秒。取消和超时不会撤销先前已完成的写入。内置直接工具不套用该网络等待时间。 |
| 运行与文件 | 工程依设备容量限制路径、文件与字节总量。保留编译实例、沙箱、文件选择、工作区备份和签名边界。输出预览限定当前任务成功结束的最近一次运行，另行授权。 |
| 模型窗口 | `ApiCatalog` 和套餐目录优先提供能力，缺项只回退到对应预设的已知容量。模型声明输入与输出窗口后，ADK 和 Koog 依据最新 token 统计在剩余空间不足时调用原生历史压缩。无法获得窗口或统计时不能保证主动压缩。供应商仍执行最终的分词和上下文检查。 |
| 设备内存 | 本地参考图最长边 1,280 像素，单 PNG 最多 8 MiB。附件及缩略图按进程堆的 1/32 管理，序列化请求至多占堆的 1/16，为解码、编码和序列化副本保留空间。超额的工具图片标明仅本机可见。外部视口截屏另有桥接像素与大小检查。 |
| 平台 | App Functions 在 Android 16 接收平台参数并校验类型、调用包、功能、前台和状态。输入文本及每个编辑片段至多 1,200 字符，源码和日志每页 1,800 字符。保留 IPC 和确认窗阅读边界。 |

## 实际 API 约束

以下是直接 API 端点的内联图片上限。仍需模型支持视觉，设备内存或模型上下文可能先达到上限。套餐登录沿用自己的模型目录和登录协议。没有自动外部图片上传、文件托管或网络图片下载。

| 官方资料 | 单次请求检查 | 内置预设的上下文与输出 |
|---|---|---|
| [DeepSeek 视觉](https://api-docs.deepseek.com/guides/vision/) · [模型](https://api-docs.deepseek.com/quick_start/pricing) | 48 MiB，600 张。Flash 可用，V4 Pro 仅文本。 | 1M、384K |
| [GLM 4.7 Flash](https://docs.bigmodel.cn/cn/guide/models/free/glm-4.7-flash) · [4.6V Flash](https://docs.bigmodel.cn/cn/guide/models/free/glm-4.6v-flash) | 应用内联请求预算 20 MB。仅视觉预设接收 PNG，单张小于 5 MB，最多 50 张。 | 文本 200K、128K。视觉 128K、32K。 |
| [OpenAI API 视觉](https://developers.openai.com/api/docs/guides/images-vision/) | 512 MB，1,500 张 | GPT-5.4 mini 为 400K，GPT-5.4 为 1.05M。输出 128K。 |
| [Claude 视觉](https://platform.claude.com/docs/en/build-with-claude/vision) · [模型](https://platform.claude.com/docs/en/about-claude/models/overview) | 128 MB，Base64 每张 10 MB。200K 窗口为 100 张，其他为 600 张。 | Sonnet 5.6 和 Haiku 5.5 为 1M、128K |
| [Gemini 视觉](https://ai.google.dev/gemini-api/docs/image-understanding) · [3.1](https://ai.google.dev/gemini-api/docs/models/gemini-3.1-flash-lite) · [3.5](https://ai.google.dev/gemini-api/docs/models/gemini-3.5-flash-lite) | 应用内联请求预算 20 MB，3,600 张，见[供应商边界](PROVIDER-COMPATIBILITY.md) | 两个 Flash Lite 预设为 1,048,576、65,536 |

检查入口见[升级和回滚](AI-UPGRADE.md)。本次没有向上述供应商发送真实账号请求。
