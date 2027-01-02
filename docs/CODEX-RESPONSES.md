# Codex 0.180.0 的 Responses 传输

VicoFun 0.19.1（versionCode 72）在普通直装版中启用 Codex。空白模拟器测试另加 `-PdriverTest`。参见[驱动范围](AGENT-DRIVERS.md)、[双 ABI 隔离构建](CODEX-ISOLATED-BUILD.md)和[设备回归](DRIVER-DEVICE-TESTS.md)。本页的供应商响应均由测试夹具合成，不能证明真实账号、额度或线上推理可用。

下表与 `isolatedDynamicTools` 约束描述上述 JNI 基准。[独立组件版](../tools/cli_runtime/README.md)另用原厂 Code Mode、项目 MCP 和受限的线程恢复。当前宿主按登录周期取得目录，每次发送前核对登录授权、型号和能力。仅刷新访问令牌时复用同一登录的目录，切换账号或重新登录会使原会话的请求授权失效。

## 四家供应商与两种 OpenAI 授权

| 供应商 | 用户选择 | Codex 的 HTTPS 目标与能力 | 已验证范围 |
| --- | --- | --- | --- |
| OpenAI | ChatGPT 套餐 | `api.openai.com/v1/models` 中允许显示的文本模型，按目录确认思考档位与图片支持。只发送到 `api.openai.com/v1/responses` | 真 CLI 与合成 SIWC，使用默认模型且不指定思考档位、显式 high。模拟换令牌、目录拒绝和撤权 |
| OpenAI | 用户 API Key | `api.openai.com/v1/responses`。仅 [gpt-5.4-mini](https://developers.openai.com/api/docs/models/gpt-5.4-mini) 与 [gpt-5.4](https://developers.openai.com/api/docs/models/gpt-5.4)，支持图片，none、low、medium、high、xhigh，未选时用 none | 真 CLI 与合成 mini/high、5.4/none，JDK 合成双图 |
| DeepSeek | 用户 API Key | `api.deepseek.com/responses`。[deepseek-flash 与 deepseek-v4-pro](https://api-docs.deepseek.com/guides/responses_api/)，仅 Flash 支持图片。none、low、high、max，未选时用 high | 真 CLI 与合成 Pro/high、Flash/max，JDK 合成 Flash/low 双图、Pro/max 与拒绝图片 |
| Google | Gemini API Key | 此版本的 Codex 无原生接入 | 拒绝，不发送 |
| Anthropic | Claude API Key | 此版本的 Codex 无原生接入 | 拒绝，不发送 |
| GLM | 标准 API Key | 两个免费 Flash 预设未验证标准 Responses 兼容性，不使用 Coding Plan 端点 | 拒绝，不发送 |

用户选择仍受实时目录和凭据约束。表中支持项不代表本人有额度、所在地区可访问或线上请求成功。未实现通用协议网关。不会自动改用其他驱动、账号或模型。

## ChatGPT 登录、身份与续期

VicoFun 自有代码采用 [Apache-2.0](../LICENSE)，第三方组件按其[原许可](../NOTICE)处理。OpenAI 的 [SIWC 说明](https://developers.openai.com/siwc/token-sharing-open-source)区分开源及本地运行的应用、收费或远程托管的应用。账号、工作区、地区、所选模型和套餐权限需分别满足服务条件。代码许可不授予模型使用权。请核对 [SIWC 条款](https://openai.com/policies/sign-in-with-chatgpt-terms/)及[界面指引](https://developers.openai.com/siwc/ui-ux-guidelines)。仅符合条件的个人本地非 Play 构建可启用套餐入口，参见[操作和权限](AI-OPERATOR.md#本机-chatgpt-接入范围)。

沿用编辑器的 [SIWC 动态注册与浏览器授权](https://developers.openai.com/siwc/token-sharing-open-source/sign-in)。应用名是 VicoFun，安装有独立的 `ext_agent_host_id`。首次注册用 `dynamic_agent_client`，后续使用返回的客户端 ID。原有 `ChatGptAuth` 负责 PKCE、身份校验、`chatgpt.tokens.use.direct` 范围、密钥存储和刷新轮换。本人须在浏览器同意套餐用量。仅登录身份、授权过期、权限失效或切换用户均不足以继续任务。

每次授权生成独立的 state、nonce 和 PKCE 参数，只监听本机回环地址。用 [OpenAI 发布的配置](https://auth.openai.com/.well-known/openid-configuration)核对固定端点，验证 ID 令牌的签名、签发方、目标客户端、时效和 nonce。注册记录按签发的客户端 ID 和已验证身份区分。重新授权核对原记录，退出后不再携带 ID 令牌提示。加密注册索引保留安装标识与注册映射，凭据单独保存。刷新按会话串行轮换，终态失效时停止使用旧令牌，网络故障不触发计费方式切换。退出、忘记与[远端撤销](https://developers.openai.com/siwc/token-sharing-open-source/profiles-and-sessions)各自独立。

官方 [app-server 示例](https://developers.openai.com/siwc/token-sharing-open-source/codex-app-server) 把令牌交给子进程。VicoFun 由 Android 宿主执行[官方 HTTPS 推理](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference)，在每轮 POST 前重新获取有效令牌并核对已选模型。宿主发送 VicoFun 的调用方名称与应用版本。隔离进程只收发管道上的请求体和已验证事件，无法取得 Android 宿主持有的 OAuth 令牌或 API Key。没有第二次 Codex 登录，也不读取桌面凭据。只有真实推理完成才能证明当次账户有权使用该模型。

`isolatedDynamicTools` 使用临时线程，工具目录固定，不能 `thread/resume`。换令牌且身份、目录与授权仍有效时，宿主可在当前线程执行下一次 POST。账号或模型变更、停止或授权失效都要结束原任务。后续新任务从用户选择的历史和附件开始，无法恢复已终止的原生执行栈。

## 校验与数据流

1. `CodexDriver` 校验同一份业务工具菜单及前台授权，`AgentProvider.streamCodex` 只接收请求体。宿主按用户选择拼出固定 HTTPS 地址，使用平台信任库和默认主机名校验，禁用跳转和缓存。请求限定 `store:false`、`stream:true`、`function` 工具、所选模型和思考档位。拒绝远端图片、文件引用、后台会话、托管工具及未配对的工具回执。只允许既有授权下的内联 PNG。
2. `CodexResponses` 校验 UTF-8、SSE 事件、重复 JSON 字段、响应 ID、结束状态、每个 `output_item.done` 的位置与最终 `response.output` 的逐项一致性。重复 item ID、重复 call ID、模型不符、截断和结束后多余事件都会停止。仅统计供应商上报的输入、缓存与输出 token。HTTP 错误不重试，原始错误体、思考正文、认证头不写入用户消息。
3. 宿主在完整读完并复查授权前缓存事件。仅接受本轮完整响应中登记的调用 ID、名称和参数，由统一的动作执行器处理。文本增量和半截参数没有执行权。撤权后即使重新输入相同 API Key，旧任务仍失效。同一有效 Key 重复填写不会打断任务。
4. OpenAI 的加密续接值按任务保留校验摘要。DeepSeek 的 [Responses 协议](https://api-docs.deepseek.com/api/create-response/) 以 `reasoning_text` 返回思考内容。适配器仅在宿主内存按调用 ID 临时保留，并在相同账号、模型和任务的下轮请求中恢复。给原生进程的输出不含该明文，日志和用户历史也不接收。沿用 [DeepSeek 官方 Codex 接口](https://api-docs.deepseek.com/quick_start/agent_integrations/codex/)，没有启用其托管搜索或系统操作。
5. 同一调用的名称和参数原始字符串必须与供应商返回的一致，最近一批工具回执必须全部配对。上游执行上下文压缩时，先用已有历史和工具回执取得纯文本总结，再把总结写入下一轮输入。仅在已建立完整菜单后接受 `tools=[]`、`tool_choice=auto`、`parallel_tool_calls=false` 的总结请求。此轮只接收思考项和非空助手文本，任何工具调用都会终止任务。后续工具请求仍须与最初目录一致。升级时若上游改变参数序列化或压缩协议，需要重新验证，否则可能明确中止。

### 套餐响应识别

ChatGPT 返回 HTTP 200 后，Codex 与 ADK 共用 `ChatGptResponses.envelope` 识别 UTF-8 正文。缺失或误标的媒体类型只作为诊断线索。正文必须包含完整事件流，包含工具的单段 JSON、HTML、截断或流内报错一律不交出工具。用量和授权错误复用固定的本地提示。OpenAI API Key 与 DeepSeek 的 Codex 请求仍检查事件流媒体类型。

### 工具声明和续接

`CodexWire` 处理固定版上游发送的两种工具声明。标准请求从顶层 `tools` 读取。部分套餐模型把 `additional_tools` 置于首个输入项。后一种仅允许 ChatGPT、developer 角色和单个 functions 组，转换后依次通过原目录、授权、图片和执行校验。声明混用、额外命名空间或初次压缩失败即停。压缩元数据只能缩减权限，摘要不授予任何工具。内部元数据、推理上下文配置不会发给供应商。自动档省略强度，显式档位按选中的值复核。

按 [SIWC 预览限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations)，HTTP 请求携带当前任务所需的 `input` 数组，省略 `previous_response_id`，将显式 `system` 消息转为 `developer`。Codex 的函数工具在出站请求中归入 `functions` 命名空间，返回时仅对已核对的函数调用还原格式。VicoFun 不开放托管 MCP、`tool_search`、原生计算机操作或远端代码执行。工具权限始终来自编辑器内本人批准的范围。

SSE 保留单个事件 8 MiB 的读取保护和待核验数据的内存保护，不再对已丢弃的进度片段累计计数。并非所有大回复都能载入。完整结束和工具配对仍是执行的前提。固定错误码区分登录、目录、启动、请求、回复和 RPC，不回显解析异常、供应商原文、URL 或请求标识。 复测入口见[模拟器测试](DRIVER-DEVICE-TESTS.md)。

## 复测

准备 [升级短测](AI-UPGRADE.md#升级短测) 所需的 JDK 17、已编译的标准 debug 类和 `STUDIO_TEST_JARS`。应用编译使用 Android SDK 37，主机脚本另从 `ANDROID_HOME` 读取 API 36 的 `android.jar`。Windows 类路径使用分号分隔。仅使用单独验证过签名且与 `test_stdio.py` 中固定 SHA-256 一致的 Windows 官方可执行文件。第二条命令覆盖第一条并加入真实上游循环。

~~~powershell
python -B tools/codex_android/test_transport.py
python -B tools/codex_android/test_transport.py --codex build/probes/package/vendor/x86_64-pc-windows-msvc/bin/codex.exe
~~~

2026-12-30 主机测试通过。单独 JVM 的 HTTPS 测试只监听 `127.0.0.1` 随机端口。临时测试证书仅含该 IP 的 SAN，测试客户端单独信任后能收到回复。默认信任库拒绝该证书，测试库信任但用 localhost 时主机名不符，两项反例均未到达 HTTP 处理器。没有改动系统信任库。这些证据限于 JDK，不能代替 Android 证书链验证。另见[模拟器回环证书正反例](DRIVER-DEVICE-TESTS.md#android-tls-夹具)。

加上 `--codex` 后，测试通过固定版 Windows App Server 调用合成供应商，核对默认模型、两种工具声明、媒体类型误标、用量缺项、令牌轮换与授权失效。普通回合对内存工程执行读、写、读、编辑、读，最终核对 `main.cpp` 的返回值由 17 变为 42。临时线程不支持恢复。

图片用例发送两张不同的 1×1 PNG，再由工具回传第三张，核对后续请求的内容和归属。主机测试不在设备上编译 C++。测试夹具不得随主 APK 打包。

压缩用例分别覆盖 ChatGPT 套餐、OpenAI API 与 DeepSeek。测试通过合成用量触发官方上下文压缩，核对原始工具目录、零工具文本总结、恢复目录后继续读写的顺序。首次空目录、并行空目录和夹带工具的总结都应被拒绝。合成用量仅用于检查协议，不能推断费用或真实长任务性能。
