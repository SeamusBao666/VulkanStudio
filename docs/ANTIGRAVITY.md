# Agent · Antigravity

[个人 ARM64 版](AGENT-DRIVERS.md#个人-arm64-候选包)可通过 ACP v1 连接同一设备上由本人启动的 Google 官方 Android CLI。使用这项功能需要独立的 Termux Bash 和固定版 `agy`。VicoFun 不安装它们，不需要 Codex 组件，也不会借用编辑器里其他供应商的凭据。该驱动没有原生直连 DeepSeek 的路径。要用 DeepSeek，请自行选择[支持它的驱动](AGENT-DRIVERS.md#供应商和接入方式)。

## 在手机上试一次

首次请使用无敏感内容的空白 C++ 控制台工程。任务、选中的附件和工具返回的内容可能发送给 Google。先阅读下方条款和配对风险。

1. 在本人可信的本机 Termux 中，从[版本表](#核对官方版本)中的 Google 链接获取 Android ARM64 归档。校验后把其中的 `antigravity` 原样安装为 Bash 能找到的可执行文件 `agy`。用 Bash 确认 `command -v agy` 指向可执行文件，`agy --version` 显示 `1.6.7`。只装 Antigravity Mobile 或 Android Studio 无法完成这一步。
2. 在 VicoFun 的 AI 面板点模式，选择 **Agent · Antigravity**，点 **复制登录命令**。在 Bash 中核对并执行，按 Google 官方提示亲自授权。已有该专用目录下的有效登录可跳过。不要把授权信息粘贴到编辑器或对话中。
3. 回到模型或设置按钮，点 **复制连接命令**。在两分钟内把命令粘贴到同一台设备的 Bash 中执行，在终端的 `VicoFun PIN` 提示处手输面板显示的数字。保留终端进程，回到编辑器。超时或输错后重新复制连接命令，用新配对码。
4. 核对面板显示的默认型号，或在型号列表中手选。先用手动审批发送“用 vf 工具读取当前工程，把 main.cpp 改为打印 VF_OK，编译运行并报告输出”。确认目标工程和运行请求，检查输出后试用撤销。若收到 `-32000` 授权提示，请先回到第 2 步。若工具访问被拒，见下方“两层权限”。
5. 结束时先停止当前任务，再从模型或设置按钮点 **断开连接**。如需退出 Google 登录或撤销授权，请在原厂 CLI 的同一专用环境或 Google 的授权管理中另行处理。断开连接不会删除原厂登录和会话记录。

## 核对官方版本

[Google 更新日志](https://antigravity.google/docs/changelog/)从 1.2.15 起记录了面向 Termux 的原生 Android 构建。[官方安装说明](https://antigravity.google/docs/getting-started/?tab=cli)引用的[安装脚本](https://antigravity.google/cli/install.sh)根据平台选择[Android ARM64 滚动清单](https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json)。清单会更新。此版本只接受下表中的 Bionic 构建。

| 检查项 | 固定值 |
| --- | --- |
| 原厂版本 | [1.6.7](https://antigravity.google/releases/?tab=cli&version=1.6.7) |
| [官方归档](https://storage.googleapis.com/antigravity-public/antigravity-cli/1.6.7-6098544143237120/android-arm/cli_android_arm64.tar.gz) | 89,879,892 字节 |
| 归档 SHA-512 | `e33d0dacd90c3eb0423e4cbab0fab9009c9a19c94ebf6f848af8b97cff81f4e3e3453eb65f03149ee6f8517f2873ce3828c0103d7e8fe1f341f7898cfcf294c1` |
| 归档中的 `antigravity` | 289,053,520 字节，保持内容不变，安装名为 `agy` |
| 可执行文件 SHA-256 | `fe315e1d117fcf52e03f611d521c2a30db47a0571123cc615c9fba408cdab0e7` |

核验时发现 Google 清单中的版本、下载地址与固定值相同，SHA-512 也与实测归档相符。可用 `sha512sum cli_android_arm64.tar.gz` 和 `sha256sum "$(command -v agy)"` 分别核对。若版本或摘要不符请停止，不要修改校验条件。ELF 直接依赖 Android 系统的 `liblog`、`libc`、`libm`、`libdl`。具体工具调用还可能依赖其他程序。

[Google 附加条款第 6 条](https://antigravity.google/terms/)允许第三方界面通过 ACP、MCP 等受支持接口使用未修改的原厂运行时。禁止在原厂运行时外直接使用其登录权益或凭据、绕过运行时、改作原始模型代理或多人共享个人权益。[Google 通用条款](https://policies.google.com/terms?hl=en-US)限制复制和分发，未找到对整个 CLI 的再分发授权。VicoFun 的交付包不含此二进制。[Android 的执行限制](https://developer.android.com/about/versions/10/behavior-changes-10)也限制从应用可写目录直接启动下载的程序。用户需自行从官方来源合法安装和授权。

## 配对、授权与撤销

- **先检查命令。** 使用标准 Termux 的 Bash，需能使用 `sha256sum`、`cut`、`mkdir` 及 Bash 的 TCP 重定向。面板提供完整命令。登录和连接分别调用 `agy acp --login --disable-telemetry` 和 `agy acp --stdio --sandbox --disable-telemetry`。两者都会校验文件摘要、对当前子进程关闭自动更新，使用 Termux 默认主目录下独立的 `.vf-acp` 作为 HOME，固定工作目录为其中的 `studio`。直接在默认环境里登录可能不会被该连接识别。不要在暂存目录放私人文件或不可信脚本。
- **仅配对可信终端。** 编辑器只在本机回环地址接受一次连接。配对码不写入复制的命令，终端以隐藏输入读取。不要转发命令或配对码。文件校验在终端里执行，编辑器再核对服务器名称和版本。本机回环没有端到端加密。配对码不能证明另一应用的签名或终端完整性。专用 HOME 也不会隔离 Termux 本身已有的权限。可选共享工具组件通过编辑器签名等检查后，命令可临时加入已安装的 `rg`，不改用户 Bash 配置。
- **两层权限。** 每个任务单独建立本机 `vf` MCP 入口，使用新的临时授权，结束即关闭。工程操作复用 [ToolMenu、ActionPolicy 和工程事务](AI-ARCHITECTURE.md)，自动与手动审批沿用编辑器设置。原厂 CLI 还有[独立权限规则](https://antigravity.google/docs/permissions/)。客户端对 ACP `session/request_permission` 回答取消，不会替用户批准终端操作。如果 `vf` 被拦截，请亲自核对原厂规则，只考虑所需工具。不要全局跳过审批。原厂内建操作不受编辑器撤销机制保护。
- **跨工程与停止。** 同一连接可以继续处理不同的获授权工程。切换后先让 Agent 用 `state` 读取目标。执行前再次检查工程、修订和授权，拒绝过期目标。执行期间不支持追加指令。停止会撤销当前任务入口并尝试取消原厂请求，已经发生的操作仍需核对。编辑器撤销针对工程草稿，不回退外部终端、已保存版本或已发送的内容。仅收起面板可能保留连接。断线、切换驱动或进程重建后需本人重新配对，任务不会自动重发。

## 协议与验证范围

[官方 ACP 文档](https://antigravity.google/docs/ide/extensions/acp/)描述当前服务器能力。固定版以握手和会话答复为准。

- **真实原厂，无登录。** 在 PICO ARM64 的独立空白环境中，生产 `AcpClient` 使用上述连接参数成功初始化，服务器报告 `Antigravity ACP Server` 1.6.7、协议 1。空客户端能力下返回 `oauth-personal`、`gemini-api-key`、`agent-platform` 三种认证方式。面板只提供原厂交互登录命令。声明了 HTTP MCP、图片、音频、嵌入上下文以及会话加载、恢复、列举、派生、关闭和附加目录。当前客户端发送文字和受支持的 PNG。空目录的 `session/new` 携带空的 `additionalDirectories` 和 `mcpServers`，返回 `-32000 Authentication required`。未触发登录或推理。
- **会话与型号。** 固定版没有声明 `session/options`。每次配对仅用一次无编辑器工具授权的 `session/new` 发现目录，不发送提示词。首次任务新建带 `vf` 的会话，后续按声明用 `session/resume` 或 `session/load`，保持工作目录不变。仅在 `sessionCapabilities.additionalDirectories` 为对象时发送全部授权附加根，目前为空。工程数据通过编辑器工具读取。只显示服务器报告的型号，缺失时标明“CLI 默认（未声明型号）”。手选须由服务器回执确认。若 `config_option_update` 显示意外换型或推理档位变化，或实际型号与预期冲突，客户端停止并要求重连。无法识别上游未披露的内部路由。顶层 CLI 的 `--model`、`--effort`、`--mode`、`--settings` 未出现在本版 `acp --help`，`models --help` 也未声明 JSON 输出。
- **合成 ACP 对端，真实编辑器。** [设备检查](../app/src/androidTest/java/dev/vklab/lab/AcpDeviceChecks.java)走实际型号选择、任务内 MCP、跨工程过期写拒绝、读写、编译运行、撤销和连续任务。自动模式运行提示 0 次，手动模式 1 次，非预期降级后连接失效。[协议检查](../tools/cli_runtime/AcpChecks.java)另覆盖客户端边界。这些证据不能确认真实用户在 Termux 中登录配对、登录后的模型目录、Google 推理、原厂工具权限与沙箱执行、附加目录或会话恢复。
