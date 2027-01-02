# Agent · Antigravity

仅[个人 ARM64 CLI 版](AGENT-DRIVERS.md#个人-arm64-候选包)提供这个向导。它连接同一设备上由本人启动的 Google 原厂 Android CLI。编辑器、工程终端、ADK、Codex 和本地模型仍可独立使用。Antigravity 无需安装 Codex 组件或共享搜索工具。

## 第一次连接

在 VicoFun 的 AI 面板点模式，选择 **Agent · Antigravity**。向导只突出当前一步。若确实缺少 Termux，可点按打开 [F-Droid 0.118.3 官方 APK](https://f-droid.org/repo/com.termux_1002.apk)，或前往 [F-Droid 官网](https://f-droid.org/packages/com.termux/)，由本人在 Android 安装器确认。无需另装 F-Droid 客户端。首次打开 Termux 时等初始化完成，再回向导。若已有可用的同签名版本，直接继续。PICO 上拒绝本次 Termux 发送通知后仍可配对，Android 和原厂权限由本人选择。

### 一次授权，日常直接连接

本路径与 DeepSeek Harness 共用一份 Termux、外部配置和 Android 权限。直连目前仅核验过 F-Droid 签名的 Termux 0.118.3。其他通过签名检查的版本可用 Antigravity 手动连接。不要为了切换驱动卸载 Termux 或混装不同渠道。首次进入「设置直接操作」，看完风险说明后点「复制配置并打开 Termux」。本人核对、粘贴并运行界面中的配置命令，将 `allow-external-apps` 设为 `true` 并重新加载设置。已有相同配置可跳过。回 VicoFun 点「我已配置并了解风险，申请系统授权」，在 Android 中亲自授权。若拒绝过，后续可从系统应用权限设置中修改。授权不会启动 CLI。

**这项授权让应用能够以 Termux 身份执行任意命令，可能接触终端账号和文件。** 开启外部调用也会让其他已获该权限的应用具备这种能力。只授权可信应用。点击「仅使用手动方式」可停用向导的直接操作。完全撤销需在 Android 的 VicoFun 应用权限中收回运行 Termux 命令权限，在 Termux 将 `~/.termux/termux.properties` 中所有 `allow-external-apps` 改回 `false` 并执行 `termux-reload-settings`。先结束正在运行的任务。撤销不会删除已有文件或 Google 登录。

1. 首次点「安装或核验」，缺少匹配文件时才会下载约 90 MB。脚本在后台执行，不需要打开交互终端。向导显示实际阶段和经过时间，不把进度当作安装成功。系统退出回执最多等 7 分钟。停止等待会放弃本轮回执，无法结束已派发的下载。
2. 点「打开 Termux 登录 Google」。先在后台核对 CLI，最多等 45 秒。若退出 25，先点「安装或核验」。交互登录会打开前台终端，若提示悬浮窗权限，可手动切到 Termux 查看会话或选择「手动安装与登录」。仅本人在系统浏览器和原厂 CLI 完成[官方交互登录](https://antigravity.google/docs/ide/extensions/acp/)。有 `termux-open-url` 时将其提供给 CLI 作为 `BROWSER`。1.6.7 是否使用它未经确认。若未自动打开，请在终端打开官方链接，按 CLI 提示回填授权码。交互登录不附带结果回调，防止回传整段终端记录。打开登录窗口无法证明已登录。
3. 回 VicoFun 点「直接连接」。已登录时也可从「更多操作 / 手动方式」直接连接，等原厂核验账号和型号。以后可直接从此处连接。只有已声明的型号可在 VicoFun 内选择。连接失败不会触发重新下载。

### 手动方式

1. 在 **更多操作 / 手动方式** 里选 **手动安装与登录**，向导会复制准备命令。在同一设备的 Termux 里核对、粘贴并回车。已有匹配的 `agy` 会跳过下载。若缺少，输入 `y` 并回车才从 Google 下载约 90 MB。核验完成后，在登录提示处输入 `y` 并按 Google 提示操作。已有这个专用环境的有效登录时可回车跳过。此时无配对码、监听端口或下载回执，整个准备过程可以停留在 Termux。请勿分享 Google 验证码、令牌或密钥。
2. 看到 `[READY]` 后回到 VicoFun，选 **手动连接**。这次会复制配对命令并显示十位数字。两分钟内粘贴新命令并回车，等终端重新核对摘要和版本后输入配对码（保留开头的零，不含空格，输入时不显示）。回车后立即切回 VicoFun。此步骤不会安装或登录。
3. 保留 Termux 会话，回到 VicoFun 核对连接状态和实际型号。首次可用空白 C++ 工程和手动审批，发送“请用 vf 读取当前工程，把 main.cpp 改为打印 VF_OK，编译运行并报告输出”。核对控制台，再试撤销。任务、选中的附件和工具返回内容可能发送给 Google。使用额度和费用取决于原厂账号与所选型号。

**再次使用**　已有本向导专用环境的有效登录时，选手动连接，复制新命令并输入新配对码。校验通过的文件可复用，连接有效时可连续执行任务。要结束连接，先停止当前任务，再从模型或设置按钮选择断开连接。退出 Google 登录或撤销授权需要本人在同一专用环境或 Google 账号中操作。

## 连接有问题时

| 现象 | 下一步 |
| --- | --- |
| 安装取消或没有找到 Termux | 安装后先打开一次，返回向导检查。若被停用或暂停，先由本人在 Android 中处理。 |
| 提示版本来源或插件签名冲突 | 保留原安装和数据，查看下方渠道说明。不要混装、重签或为连接而直接卸载。 |
| 已有 agy，仍询问下载 | 只有与表中摘要完全相同的 Android ARM64 文件可复用。可同意另存固定版本，或拒绝下载并退出。现有安装不会被替换。 |
| 网络失败、空间不足、校验失败 | 确认能访问 Google 官方地址，下载及解压期间需要同时容纳约 90 MB 归档和 289 MB 文件，另留工作空间。重新从向导开始，不跳过校验。 |
| 旧版在输入 y 后出现 `[DOWNLOAD/WAIT]` | 丢弃旧命令，覆盖安装新版 VicoFun，再选「安装与登录」。原 Termux 和通过校验的 CLI 可保留。 |
| 准备期间编辑器被关闭或重建 | 准备命令不依赖编辑器。终端显示 `[READY]` 后重新进入向导选「已登录，连接」。若终端本身退出，重做准备。 |
| `[PROOF/WAIT]`、`[START/WAIT]` 或连接中断 | 保持终端会话开启，重新选择「连接」。输入新配对码后立即切回 VicoFun。 |
| 配对码错误、超时、取消、重启或终端退出 | 回向导重新连接，使用新命令和新配对码。核对工程进度，旧任务不会自动重发。 |
| `[DISCOVERY/AUTH]`，终端 `[ACP/AUTH] exit=0` | 本机配对和原厂初始化已通过，原厂在创建会话时要求认证。宿主关闭后正常退出 0 不代表已登录。 |
| `[DISCOVERY/MODEL]` | 已通过握手和版本核对。QA88 会因同一答复中的新旧型号字段不同而停止，后续版本优先使用原厂会话配置。无需重装或重复登录。若仍出现提示，请记录向导显示的阶段与原因，不要发送配对码或登录信息。 |
| `EOF` | 数据流已结束，没有完整回复。单看退出码无法判断是未登录还是连接中断。 |
| `CLI`、`TIMEOUT`、`RPC`、`PROTOCOL`、`LOST` | 分别表示先观察到进程退出、超时、原厂请求错误、协议错误、未收到结束回执。记录阶段及退出码即可，请勿发送终端全文、配对码或登录链接。时区初始化日志单独出现不代表连接异常。 |
| 要求认证 | 选择「打开 Termux 登录 Google」，完成后返回连接。在普通 Termux 主目录登录的账号可能不适用于这个独立环境。 |
| 工具被拒或型号变化 | 核对 Google 原厂权限和当前工程授权，仅按需要同意。意外换型导致停止时，重新连接并确认型号。 |

## 来源与权限

- **Termux 渠道。** 向导检查 Android 包 `com.termux` 当前签名、可启动状态和可见的同 UID 插件。只接受[官方列出的 F-Droid 版本签名](https://github.com/termux/termux-app/blob/master/termux-shared/src/main/java/com/termux/shared/termux/TermuxConstants.java#L458-L468)，证书 SHA-256 为 `228fb2cfe90831c1499ec3ccaf61e96e8e1ce70766b9474672ce427334d41c42`。插件须与主应用同源。GitHub 使用公开测试密钥，Google Play 使用其他签名，均不自动切换。详见 [Termux 官方安装说明](https://github.com/termux/termux-app#installation)。
- **终端权限。** 手动连接无需 [RUN_COMMAND](https://github.com/termux/termux-app/wiki/RUN_COMMAND-Intent)。可选直接连接仅向已验签服务发送固定参数，核验服务和权限声明者。后台安装和连接使用一次性私有回执，仅处理状态和退出码，登录无回执。登录与安装独立于配对监听。直接连接使用标准输入传入有效期 20 秒的单次随机值，手动连接使用 2 分钟配对码。请关闭详细调试日志，Termux 可能在详细日志或错误诊断中包含标准输入。两个通道绑定同一挑战值，ACP 流和退出状态分开。无需共享存储权限。[标准 Termux 初始化工具](https://github.com/termux/termux-packages/blob/master/scripts/generate-bootstraps.sh#L419-L445)包含 Bash、coreutils、curl、gzip 和 tar。用户粘贴执行的命令负责检查 PATH 中的 `agy`、`~/.local/bin/agy` 和专用缓存。下载内容只保存在 Termux 的 `~/.vf-acp` 下。无需更改原有 Shell 配置。
- **凭据与配对。** 只在可信终端粘贴向导刚生成的命令。配对码不在命令中，请勿转发。回环连接没有端到端加密，配对码不能保证终端环境完整。登录和连接使用同一个独立 HOME，即 `~/.vf-acp`，工作目录为其中的 `studio`。Google CLI 可在其内保留凭据和历史。VicoFun 不保存 Google 登录凭据。独立目录不会收回 Termux 已有的权限。
- **原厂进程。** 登录调用 `agy acp --login --disable-telemetry`，连接调用 `agy acp --stdio --sandbox --disable-telemetry`。向导仅使用个人 Google 登录，不传递已有 API Key，没有核实原生直连 DeepSeek 的路径。可另选[支持 DeepSeek 的驱动](AGENT-DRIVERS.md#供应商和接入方式)。若共享工具组件校验通过且当前环境能访问，可临时复用 `rg`。

## 核对官方版本

[Google 更新日志](https://antigravity.google/docs/changelog/)从 1.2.15 起记录了面向 Termux 的原生 Android 构建。[官方安装说明](https://antigravity.google/docs/getting-started/?tab=cli)引用的[安装脚本](https://antigravity.google/cli/install.sh)根据平台选择[Android ARM64 滚动清单](https://antigravity-cli-auto-updater-974169037036.us-central1.run.app/manifests/android_arm64.json)。清单会更新。此版本只接受下表中的 Bionic 构建。

| 检查项 | 固定值 |
| --- | --- |
| 原厂版本 | [1.6.7](https://antigravity.google/releases/?tab=cli&version=1.6.7) |
| [官方归档](https://storage.googleapis.com/antigravity-public/antigravity-cli/1.6.7-6098544143237120/android-arm/cli_android_arm64.tar.gz) | 89,879,892 字节 |
| 归档 SHA-512 | `e33d0dacd90c3eb0423e4cbab0fab9009c9a19c94ebf6f848af8b97cff81f4e3e3453eb65f03149ee6f8517f2873ce3828c0103d7e8fe1f341f7898cfcf294c1` |
| 归档中的 `antigravity` | 289,053,520 字节，保持内容不变，新增时存为 `~/.vf-acp/agy-1.6.7` |
| 可执行文件 SHA-256 | `fe315e1d117fcf52e03f611d521c2a30db47a0571123cc615c9fba408cdab0e7` |

核验时发现 Google 清单中的版本、下载地址与固定值相同，SHA-512 也与实测归档相符。向导命令分别核对归档与可执行文件的摘要。若版本或摘要不符请停止，不要修改校验条件。ELF 直接依赖 Android 系统的 `liblog`、`libc`、`libm`、`libdl`。具体工具调用还可能依赖其他程序。

[Google 附加条款第 6 条](https://antigravity.google/terms/)允许第三方界面通过 ACP、MCP 等受支持接口使用未修改的原厂运行时。禁止在原厂运行时外直接使用其登录权益或凭据、绕过运行时、改作原始模型代理或多人共享个人权益。[Google 通用条款](https://policies.google.com/terms?hl=en-US)限制复制和分发，未找到对整个 CLI 的再分发授权。VicoFun 的交付包不含此二进制。[Android 的执行限制](https://developer.android.com/about/versions/10/behavior-changes-10)也限制从应用可写目录直接启动下载的程序。用户需自行从官方来源合法安装和授权。

## 工程与审批

- **两层权限。** 每个任务单独建立本机 `vf` MCP 入口，使用新的临时授权，结束即关闭。工程操作复用 [ToolMenu、ActionPolicy 和工程事务](AI-ARCHITECTURE.md)，自动与手动审批沿用编辑器设置。原厂 CLI 还有[独立权限规则](https://antigravity.google/docs/permissions/)。客户端对 ACP `session/request_permission` 回答取消，不会替用户批准终端操作。如果 `vf` 被拦截，请亲自核对原厂规则，只考虑所需工具。不要全局跳过审批。原厂内建操作不受编辑器撤销机制保护。
- **跨工程与停止。** 同一连接可以继续处理不同的获授权工程。切换后先让 Agent 用 `state` 读取目标。执行前再次检查工程、修订和授权，拒绝过期目标。执行期间不支持追加指令。停止会撤销当前任务入口并尝试取消原厂请求，已经发生的操作仍需核对。编辑器撤销针对工程草稿，不回退外部终端、已保存版本或已发送的内容。仅收起面板可能保留连接。断线、切换驱动或进程重建后需本人重新配对，任务不会自动重发。

## 协议与验证范围

[官方 ACP 文档](https://antigravity.google/docs/ide/extensions/acp/)描述当前服务器能力。固定版以握手和会话答复为准。

- **真实原厂，无登录。** 在 PICO ARM64 的独立空白环境中，生产 `AcpClient` 使用上述连接参数成功初始化，服务器报告 `Antigravity ACP Server` 1.6.7、协议 1。空客户端能力下返回 `oauth-personal`、`gemini-api-key`、`agent-platform` 三种认证方式。向导仅引导本人使用原厂个人登录。声明了 HTTP MCP、图片、音频、嵌入上下文以及会话加载、恢复、列举、派生、关闭和附加目录。当前客户端发送文字和受支持的 PNG。空目录的 `session/new` 携带空的 `additionalDirectories` 和 `mcpServers`，返回 `-32000 Authentication required`。未触发登录或推理。
- **会话与型号。** 固定版没有声明 `session/options`。配对时仅发一次不附 MCP 或提示词的 `session/new`，首次任务另开带 `vf` 的会话。后续按声明使用 `session/resume` 或 `session/load`，不更换工作目录。仅在 `sessionCapabilities.additionalDirectories` 为对象时发送授权附加根，目前为空。
- **目录优先级。** [Google 官方说明](https://antigravity.google/docs/ide/extensions/acp/)将 `model` 列为型号选项。[ACP v1 会话配置](https://agentclientprotocol.com/protocol/v1/session-config-options)以 `currentValue` 表示当前值，使用 `session/set_config_option` 变更。VicoFun 优先读取 `configOptions` 中的型号选择器，按原厂 ID 和原值操作。仅当没有新选择器时才兼容旧 `models` 和 `session/set_model`。两套目录的 ID 不混用，不从 `_meta`、显示名或思考档位猜测型号。
- **确认与停止。** 未手选时跟随原厂当前值，允许目录先于或晚于开场答复、重排、更新默认项或在恢复时省略。缺失时显示“CLI 默认（未声明型号）”。手选只在目标会话中生效，若需要变更，必须获得成功回执和匹配的型号声明。型号被移除、请求被拒、确认缺失或正在执行的回合报告不同型号时停止，未自动重发。原厂未披露的内部路由无法核实。
- **QA88。** Android 16 单窗口模拟器实测 Termux 0.118.3 与合成 ACP 文本会话，明确认证拒绝、型号冲突和正常完成都可得到退出 0。另以实际编辑器和合成对端验证延迟目录、手选、编译运行、授权、撤销和跨工程目标。未在模拟器翻译层运行真实已登录 Google 推理。
- **QA87。** 原生 ARM64 PICO 上实际编辑器和 F-Droid Termux 0.118.3 验证了未授权时不发命令、手动下载安装、跳过登录、错误配对被拒、新配对启动初始化、未登录拒绝后宿主关闭和退出 0。另用 API 36 普通 x86_64 模拟器和真实 Termux 在配对回车后立即切回独立测试宿主，合成 ACP 认证、其他同号错误、流式任务和提前退出归因正确。真实 ARM64 原厂文件在该模拟器系统自带翻译层崩溃，识别为 CLI/139。未在用户手机验证故障原因。未更改外部调用开关、代授系统权限或登录账号。已获授权的官方 Intent、浏览器跳转、真实模型与推理仍待本人验证。
- **QA86 真机。** PICO B3110（Android 16、ARM64）的空白环境安装 [F-Droid Termux 0.118.3（1002）](https://verification.f-droid.org/com.termux_1002.apk.json)，APK SHA-256 为 `e6265a57eb5ca363808488e3b01955958bed93bc0c8a0d281849b363b11027ec`。实际编辑器向导、系统剪贴板、Google 下载、终端安装、摘要与版本校验通过。输入 y 后让编辑器留在后台 53 秒，跳过登录。错误配对码被拒，换用新命令后原厂 ACP 初始化成功，发现会话返回未登录的 -32000。未代办 Google 登录或认证后推理。
- **QA86 生命周期。** Android 16 x86_64 独立测试包使用生产连接类与同 UID 不同进程的合成终端。实测后台宿主被系统冻结，前台终端继续运行。切回后超过绝对截止时间的启动确认被拒绝。此现象不能确认某一部手机超时的具体原因。
- **合成 ACP 对端，真实编辑器。** [设备检查](../app/src/androidTest/java/dev/vklab/lab/AcpDeviceChecks.java)走实际型号选择、任务内 MCP、跨工程过期写拒绝、读写、编译运行、撤销和连续任务。自动模式运行提示 0 次，手动模式 1 次，非预期降级后连接失效。[协议检查](../tools/cli_runtime/AcpChecks.java)另覆盖客户端边界。这些证据不能确认真实用户在 Termux 中登录配对、登录后的模型目录、Google 推理、原厂工具权限与沙箱执行、附加目录或会话恢复。
