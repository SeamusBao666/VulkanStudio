# DeepSeek Harness

## 当前个人版

当前个人版在与主包同签名、独立 UID 的 [DSH 组件](standalone/PACKAGING.md) 中提供 DeepSeek SDK 和四家 API 扩展。安装、更新和回收见[个人版交付与回收](../PERSONAL.md)。不依赖 Termux。ChatGPT 订阅仍需单独适配，详见[协议验证边界](siwc/README.md)。

账号和协议见[驱动表](../../../docs/AGENT-DRIVERS.md#供应商和接入方式)。选择模式时不启动组件，首次发送时才连接。失败后可在「管理组件」中重新连接，之前的任务不会自动重发。

> 以下内容记录历史实验，不适用于当前个人版。请勿按下面的步骤安装终端或配置外部命令。

## 历史实验

### 历史 QA88 可选多账号扩展

在个人 CLI 版的账号页绑定 API Key，选择账号和型号后点 Agent · DeepSeek Harness。首次使用以下四家时按提示安装或核验同一份官方 pi-ai 组件。DeepSeek 仍使用原有小组件。两套安装回执独立绑定 Termux 更新版本，停用时一起撤销，组件文件仍保留。选择模型、工具审批、停止及查看结果都在 VicoFun 内完成。模型目录缺少工具或协议声明时显示试用状态。收到明确否定时仅拦截相关型号或选项。

| 现有 API 账号 | 固定官方请求 | 回复中核对的字段 |
| --- | --- | --- |
| OpenAI 平台 | api.openai.com/v1/responses，Bearer，store 为 false | response.model |
| Claude | api.anthropic.com/v1/messages，x-api-key | message_start 中的 message.model |
| Gemini | generativelanguage.googleapis.com/v1beta/models/{id}:streamGenerateContent?alt=sse，x-goog-api-key | modelVersion |
| 智谱国内通用 API | open.bigmodel.cn/api/paas/v4/chat/completions，Bearer | Chat Completions 分块的 model |
| DeepSeek | api.deepseek.com/anthropic/v1/messages，x-api-key | message_start 中的 message.model |

OpenAI、Claude 和 Gemini 沿用现有账号的动态目录。智谱沿用本地预设及用户手填的精确型号，不推断 Coding Plan 或国际站授权。ChatGPT 订阅的 SIWC 接口使用独立工具契约，当前未核实 pi-ai 的平铺函数及输入格式，保留待验证提示，未接入私有服务。没有账号或型号回退。扩展沿用用户选定的思考等级，未选时使用服务默认。Claude 显式等级使用 adaptive，Gemini 显式等级使用 thinkingLevel。

扩展启动时只注册一个 vfroute 账号、一个型号和对应协议。进程只获得本次回环授权，无厂商密钥。DshPiRequest 核验出站系统提示、历史摘要、回执和完整工具目录的协议投影。Claude 及 Gemini 的 schema 转换仅用于发往模型的声明。编辑器执行前仍核验原始参数、草稿、范围和审批。ApiProvider 使用当前账号请求固定厂商，忽略终端的请求头和目的地。DshPiReply 在放行每次原始 SSE 前核验响应型号、工具、参数和完整结束事件，DshClient 另核验 SDK 事件。返回不同快照或未证实别名、缺失型号、截断或取消均不得执行该回复声明的工具。型号只代表厂商响应中的声明。SDK 的默认模型名不能单独证明实际使用的型号。

在下方离线命令增加 `--pi-root "$piRoot"` 可同时验证扩展。该目录包含经 install-pi 安装的独立 SDK 目录。Windows 桌面使用打包启动脚本和原厂 SDK，模拟 HTTPS、授权宿主及 Termux 管道。四家均覆盖读取、修改、回执、最终正文、错型零工具、取消后不写入及拒绝修改。另覆盖 OpenAI 的 none 及 Claude、Gemini 的 high。测试不代表真实账号权限、手机可用性或服务返回精确型号。合并后需在个人 CLI 版复验授权与安装、目录和实际服务响应。

### QA87 原有 DeepSeek 小组件

仅面向个人 CLI 构建。QA87 已合并基于 QA86 的共享 Termux 和 DSH 改动。共享侧已提供以下接口，无需另改启动器或粘贴命令。

* TermuxRunner.startDsh(Activity, Mode, AcpLink, Consumer<Result>) 复用安装签名、前台、系统授权、直接操作偏好、PendingIntent 和退出回执。只接受 INSTALL 或 CONNECT。DshSetup.direct 提供固定参数；没有第三方账号登录入口。
* AcpLink(true).pairing() 返回通过一次性随机值、双向挑战和 OK START 的原始套接字。TermuxCommand.pairing(port, proof, true) 和 TermuxCommand.run(fixed) 负责终端一侧的配对与退出通知。
* 认证后的第一行是本轮回环端口、两个随机令牌和目录型号的 JSON。启动器确认 VF DSH 0.4.0-rc.2 后，DshClient 使用官方 SDK JSON-RPC 的 initialize、session/prompt、session/wait 和 shutdown。不要调用 ACP initialize、启动 CLI 登录或恢复前次 SDK 进程。

### 用户入口

在 VicoFun 绑定 DeepSeek API 账号，刷新官方目录，选择可用型号。在模式菜单点 Agent · DeepSeek Harness，按提示初始化可信的 F-Droid Termux 0.118.3 并授权直接调用。授权只打开系统权限。再次点该模式才可安装或核验。已有共享授权时直接提供安装或核验。安装回执只对当前 Termux 安装版本生效，发送时仍离线核对完整依赖树。停用 DSH 不卸载组件或撤销其他引擎的共享权限。

选择模型和思考强度后发送文本任务。新任务新建内存会话；停止、换账号、进程退出都不自动重放。仅支持 ask_user 文本回答，不支持在途追加、图片、SDK 持久化恢复、原厂 CLI 的本地 Shell、文件系统、PTY、第三方插件或任意联网。编辑器仍按用户的历史设置准备和保存对话。Termux 能看到随附的上下文和授权结果，不能把同 UID 内的恶意进程视为已隔离。请关闭 Termux 详细日志，避免暴露短期配对信息。

### 安全边界

- 模型及额度归现有 ApiVendor.DEEPSEEK。UI 与发起调用都要求 /models 目录中存在精确 ID，拒绝仅手填的 ID、明确禁止工具或 Messages 的记录。目录只列 ID 时可尝试，不能据此宣称模型已可用。明确的目录默认思考强度会在发送前固定；没有声明且用户未选强度时用 high。none 映射到 SDK off。未适配的强度直接停止。
- 账号密钥仅供编辑器的固定 HTTPS 连接使用，禁止重定向。DSH 只收到本轮 127.0.0.1 Messages 与 MCP 能力。DshWire 检查整个请求的系统说明、初始提示、历史、思考签名、工具定义和回执，再经 ApiProvider 发往 https://api.deepseek.com/anthropic/v1/messages。无 SDK 遥测、插件清单、会话日志或本地请求头转发。SDK 仅加载固定官方模块，不修改上游、文件锁、fsync 或 V8 私有接口。
- 每轮最多请求 8192 个输出 token，并服从模型声明的更低上限。先完整核验原始 UTF-8 SSE，最大 8 MiB 且服从现有内存预算。要求 message_start 的真实响应模型字段与选择一致，输出截断、错型、身份缺失或未知事件都停止。字段证明仅限服务端声明。为在工具前完成核验，当前不流式展示正文。
- 原始 tool_use、SDK 事件、MCP 调用须匹配并只能消费一次。执行走 StudioOperator 的同一 Workspace.prepare、草稿版本、审批和 TaskActions 路径。新批次要核对上一批回执。撤权或断线会关闭端点及配对，迟到的批准无效。工具的原始媒体不发往文本会话。
- 详见 [组件锁与许可](package_README.md)。QA87 的 APK 个人版增加三份启动和安装资产共 33,503 字节，另有 Java 和文案。用户确认后才安装官方包。已有兼容 Node 时约 11 MB 下载、68 MB 占用。PICO 上 Node 与 6 个依赖额外下载 24,175,956 字节，私有目录占 105,558 KiB。SDK 目录 65,876 KiB。两者合计约 167.4 MiB，不含 Termux、索引和临时缓存。安装先尝试已有可执行的兼容 Node。若不可用，使用签名仓库索引和 apt-get download 取 nodejs-lts、libc++、openssl、c-ares、libicu、libsqlite、zlib，逐包核对架构、版本和 SHA-256，再由 dpkg-deb -x 在临时目录完整解包。验证 Node 后原子发布到 ~/.vf-dsh/node-aarch64，仅 Node 进程使用独立的动态库路径。未替换用户原有安装或执行系统升级。不对其他 CLI 设置动态库路径。不依赖 npm、pnpm、原生插件或 VM。Node 权限和 TCP 限制是纵深校验，不能抵御已攻陷的 Termux。
- 上游提供适用的 Android 官方宿主、可强制限定工具与持久化的配置，以及工具执行前可核验的响应型号时，可逐项撤掉启动器、依赖安装器和双重校验。版本升级要重审锁文件、许可证、默认插件和实际载荷，不能仅更新版本字符串。

### 离线复验

Python 3.13、JDK 17+、Android 36 SDK、build-tools 36.0.0、Bash、Windows Node 24.24.0。使用项目 JVM 测试的 org.json 与 Gson，已编译的个人 CLI classes 和按组件锁安装的 SDK 父目录。合并后可省略 --bridge，拆分时指定共享 Termux 源码根目录。TMP 为已存在的临时父目录。示例使用 PowerShell。

~~~powershell
python tools/cli_runtime/dsh/android_check.py --bridge "$bridge" --classes "$classes" --bash "$bash" --node "$node" --sdk-root "$sdkRoot" --jars "$jsonJar;$gsonJar" --tmp "$tmp"
~~~

脚本编译资源及受影响的个人 CLI 和非 CLI 源文件，用原有 classes 补齐其他类型。它不生成应用 APK，也没有验证完整 Gradle 变体。仅测试 SDK 时可用 check.py 并去掉 --bridge、--bash。测试使用本地 HTTPS 替身和临时工作区，不使用真实密钥、网络或 Android 设备。

2027-01-02 的实测包括共享 Bash 命令 22 组、JSON-RPC 23 组、线协议 93 项、账号及目录 96 项、菜单与分发条件 17 项。正式 DshDriver.run 调用实际 sdk.mjs 和原厂 SDK，复用真实文本 Agent 工具目录及 ApiProvider，10 个合成场景通过。手工和自动允许后读改成功并核对两个回执。拒绝、跨工程、取消、批准迟到均无写入。Pro 请求返回 Flash 时零工具。另覆盖 off、low、max。桌面启动到首请求 303–377 ms，手工允许读改到总结 446 ms，不含安装、验树和配对。检查每次新目录只产生配置、Cordis 辅助文件及匿名 ID，无提示、回执或能力令牌留存。

QA87 实际 PICO 菜单在合成 DeepSeek 目录选中 deepseek-flash/high。独立 Termux 手动夹具完成 ARM64 Node、官方 SDK 下载、初始化和关闭。Windows 生产 ApiProvider 与 DshDriver 加原厂 SDK 经官方 /models 和 Messages 完成一次只读工具真实闭环，两次响应均声明 deepseek-flash，结束后清除测试凭据。两项验证分开进行。未验证真实 Android RUN_COMMAND 授权后全链路、手机端真实模型或长期稳定性。遇到不返回精确型号的情况保持拒绝。

### QA88 状态和时序

安装的阶段消息仅供显示。由固定 Bash 启动器将枚举值发送到本机临时 UDP 端口，独立随机值只经标准输入传递。状态丢失不影响安装，无权确认安装成功、发送命令或接受账号。正式结果继续由一次性系统 PendingIntent 和经过配对的双通道返回。

直连在发出命令后立即接收握手，握手期限 20 秒。每次启动离线验树，不联网重装。SDK 就绪、初始化与 prompt 各有 45 秒等待。模型请求仍保留长任务所需的空闲超时。传输只有完整结束并验证型号和工具后才能交给 SDK。接收字节可能包含心跳。只有最终正文已通过校验且没有待执行工具时，才为 SDK 本地确认单独计 45 秒。失败时不显示未确认的正文，不重放。

本机等待超过 8 秒显示后台限制排查提示。仅用单调时钟观察已有 SDK 事件，记录切回编辑器前后收到事件的时间关系，不推断手机冻结。查看 Termux 任务通知及 Android 应用电池设置由本人决定。外部切换可能影响仅前台允许的传输或审批。未自动修改系统设置，不调用额外唤醒服务。

沿用 check.py 的既有参数。环境变量 DSH_TEST_DELAY_SECONDS 可将合成等待设成 26 秒。测试包括同一任务 4 次请求、图形试跑文字摘要、画面本机预览、拒绝后查看输出、延迟 EOF、异常尾帧、错型、403、取消和最终回复。实际 Android 设备验证范围见本轮报告。
