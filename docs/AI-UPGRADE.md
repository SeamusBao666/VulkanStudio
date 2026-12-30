# 维护内置 Agent

每个普通界面动作必须能从一条语音转文字指令出发完成。核对 AI 如何发现、执行和读回结果，如何处理延迟、取消、任务切换及失败。按 [能力矩阵](AI-COVERAGE.md) 登记缺口并补测。禁止用通用点击、输入或命令间接触发审批与授权。

修改前对照 [AI 架构与边界](AI-ARCHITECTURE.md)，先判断业务归属、渠道和授权，再决定是否需要修改驱动。

## 先确定修改位置

[内置 Agent 驱动](AGENT-DRIVERS.md)保留单一执行器。VicoFun 负责业务、权限和手机交互，所选框架负责会话、提示历史、策略运行、原生工具调用及事件。添加业务能力时先改 `StudioActionSchema` 和共用执行器，声明适用渠道、副作用、校验和并发。在 `ToolMenu` 核对分类与按需查询，保留完整动作参数和授权校验。随后运行 [入口对照测试](AI-COVERAGE.md#验证证据)。无须改 Koog、逐家写工具列表或为 MCP 写第二个业务函数。

| 位置 | 只处理这些职责 |
|---|---|
| `app/src/main/java/dev/vklab/lab/AgentDriver.java` | Java 接口。应用类加载器的 `ServiceLoader` 对所选接口必须恰好找到一个实现。Koog 和纯对话沿用原接口，ADK 使用 `AgentDriver.Adk`，直装版的 Codex 显式绑定未导出的隔离服务。Agent 使用限本任务的 Host。Chat 只取得 Transport，没有 Actions。对外不可指定加载类或服务地址。 |
| `StudioOperator.Session`、`TaskActions`、`StudioActions`、`EditGuard`、`TaskUsage` | 授权、范围、前台、取消、修改保护、用量统计和执行。工具调用直到落地仍复核。Java 业务层不依赖 Koog 类型。 |
| `studio-agent/src/main/kotlin/dev/vklab/lab/agent/` | `StudioProvider.kt` 共用已授权连接的消息编解码。两种框架分别由 `AdkDriver.kt`、`KoogDriver.kt` 对接，工具来自同一份声明。 |
| `ApiProvider`、`ChatGptProvider`、`ChatGptResponses`、`StudioAi` | 模型目录和能力、原有认证及固定端点、传输生命周期、用量、Chat 的输入和回复。仅个人非 Play 本地 debug 启用的 ChatGPT 套餐连接与 OpenAI API 分离。没有密钥转交、自动改用付费 API 或旧 Agent 回退。 |
| `McpServer`、`StudioFunctions`、`AiPackage` 和 `Project.incoming` | 外部由客户端管理自己的 Agent。App Functions 保留 Android 调用者权限。手工分享使用选定快照和本机审核，不发模型请求。修改 Koog 不应改变三条入口的权限。 |

## 升级依赖

先核对 [ADK 版本、变体与依赖排除](ADK-DRIVER.md) 和 [Codex 隔离构建与验收](CODEX-ISOLATED-BUILD.md)。编辑器使用 compileSdk 37，targetSdk 保持 36。0.19.1 未保存驱动时默认 ADK，已有选择保持不变。Koog 已弃用，仍可选择。下列 Koog 回归在保留兼容驱动和共用消息编解码期间仍需执行。

1. 在独立分支记录当前提交、已签 APK 的包名、版本和公开证书指纹。先用现有基线跑下面短测，可将结果与候选版本对照。
2. 查 [上游发行说明](https://github.com/JetBrains/koog/releases)、[客户端接口](https://docs.koog.ai/llm-providers/) 和 [Maven Central 稳定产物](https://repo.maven.apache.org/maven2/ai/koog/agents-core/1.5.0/)。只在 `studio-agent/build.gradle` 调整 `koogVersion`，本轮为 1.5.0。五个模块同步升级。禁止静默跟随动态或预览版。
3. `./gradlew :studio-agent:dependencies --configuration runtimeClasspath` 检查实际解析的版本，尤其是 Kotlin、序列化与 Ktor。基线 Gradle 8.13、AGP 8.13.0、JDK 17、Kotlin 2.4.21、Ktor BOM 3.6.1。AGP 内附的 D8 8.13.6 报 Kotlin 元数据改写错误，按 [Android 兼容表](https://developer.android.com/build/kotlin-support) 在 settings.gradle 单独指定 D8/R8 9.1.57（仅构建用，BSD-3-Clause / Apache-2.0）。AGP 自带兼容版本时移除。默认 Lint 也无法读取 Kotlin 2.4 元数据，暂以 `android.experimental.lint.version=9.5.3` 切换到 Lint 32.5.3。该开关属于 AGP 实验选项，升级后一起移除并重跑 `:app:lintDebug`。必要时单独提交兼容修改。Kotlin MCP SDK 0.17.0 在 `:studio-agent` 仍仅用于客户端测试。在独立的 `:studio-web` 中它只连接固定的 Exa 搜索工具，不能向 Koog 注册远端工具或影响 VicoFun MCP 服务端。
4. 依次检查下表。升级时先尝试删除已经由上游覆盖的适配。每删一处先验证当年需要它的场景。不要复制 Koog 源码、另维护规划器或通过另一套工具表适配。
5. 对照 DEX、ServiceLoader 和两个 ABI，执行设备验收。升级和无关业务改动分开提交。确认成功前保留原包和源码。

### 1.5.0 的适配和退出条件

| 接触点 | 原因 | 何时可删 |
|---|---|---|
| `StudioAgent.studioRun` | 使用 `AIAgent.createSession`、`strategy`、`ToolRegistry`、`nodeExecuteTools` 和 `EventHandler`。内置统一并行开关不能同时表达两项 SDK 查询并发和其余操作串行。补充消息到达后要丢弃尚未执行的旧批次，并拦截重复或缺失的工具 ID。 | 上游策略可根据工具声明选择并发、在落地前接收补充并保持工具调用与结果成对后，用预置策略通过并发、停止、追问和重放测试。VicoFun 执行器仍做最终互斥。 |
| `nodeLLMCompressHistory` | 1.5.0 的历史压缩预设在压缩后可能丢掉最新一组结果。目前把上游压缩节点的输出送入下一轮，使用 `WholeHistory`，阈值来自所选模型窗口和 token 用量。节点上限显式设为 `Int.MAX_VALUE`，避免默认 50 个节点提前终止，费用风险见[任务边界](AI-LIMITS.md)。 | 预置策略压缩后工具 ID、结果和下一轮提示一致，且长任务不会因默认节点数中断。保留停止和撤权检查。 |
| `Tool.encodeResultToParts` | 结果保留请求 ID。图片按工具名和 ID 附在普通结果之后的 user 消息中，兼容只接受用户图片的连接。用户补充单独排序。 | 各客户端原生支持工具图并通过两张不同图片、逆序响应、非视觉模型、本机显示和取消用例后简化。 |
| `StudioChatClient.kt`、`KoogDriver.kt` | OpenAI 兼容和 Anthropic 使用上游客户端。保留 VicoFun schema 条件约束、选中强度、输出上限与流终止检查。DeepSeek 连续工具的 `reasoning_content` 仅在任务内按协议回传，不交给界面、日志和持久历史。 | 上游直接保留完整约束、思考设置、流式多工具和中断语义，断流测试证明不会执行半条指令。应用始终控制实际账号和网络连接。 |
| `ClaudeContinuation.kt` | 在任务内保留 Claude 签名与密文块，标注失败的工具结果。 | 上游完整保留块顺序、签名、错误标记，通过[供应商协议回归](PROVIDER-COMPATIBILITY.md)。 |
| `GeminiClient.kt` | 该版本 Google 客户端仍为预览，流式调用未保留所需的 `thoughtSignature`。当前兼容 GenerateContent 有 ID 和无 ID 的工具调用，复用 Koog `LLMClient`。 | 稳定 Google 客户端在合成的有签名、无 ID、多工具、图片、用量和取消用例全部通过，并可沿用当前认证。 |
| `AgentDriver.Model`、`StudioTool` 与 `GeminiClient` | Koog 1.5.0 的 `LLMCapability` 和 `AttachmentSource` 表达图片、PDF、视频。VicoFun 先核验所选模型与端点，用户核对附件，现有 Gemini 适配只把标准二进制部分投射为 `inlineData`。 | 优先切换到能保留签名、工具顺序、原生附件和撤权行为的上游实现。移除适配前核对 `ProviderContract`、`ComposerFlow.webMedia*`、[功能及费用边界](WEB-MEDIA.md)。禁止根据 SDK 字段自动开启托管搜索。 |
| `:studio-web` 的 `PublicWeb`、`ExaSearch` | jsoup 1.24.1 提取正文。Ktor 3.6.1 的 OkHttp 引擎显式搭配 OkHttp 4.12.1，默认 5.5.x Android 组件要求 SDK 37。服务返回文本格式有变时安全失败。 | 先看 `:app:dependencies --configuration debugRuntimeClasspath`。升级 SDK / AGP 后重新评估默认传输和原生搜索授权，保留实际套接字地址检查、取消和结果来源。检查 APK 的 `simplelogger.properties`，确保 Koog、Ktor 和 MCP 不在默认日志中输出工具参数。用[分层验证](WEB-RESEARCH.md)检查服务协议，禁止在 CI 自动联网检索。 |
| `StudioResponsesClient.kt` | 套餐登录沿用用户选择的 VicoFun 授权和 Responses 通道。保留 `studio` 命名空间、工具 ID、必要的不透明延续字段和完成事件。 | 官方支持的等价绑定满足现有登录范围，并通过 `ChatGptDriverChecks` 和本人登录的设备冒烟。不能用 API Key 机制替换订阅。 |

## 升级短测

按 [构建说明](../CONTRIBUTING.md#build-and-checks) 准备工具链、JDK 17、SDK 36 和 37.0、Android SDK Sources（离线 Responses 测试）、NDK 27.2.12479018、CMake 3.22.1 和 Python。下面以 Linux 为例，将路径替换为本机依赖。测试使用合成响应，无需模型账号。

~~~sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest :studio-agent:clientClasspath :studio-web:test
export STUDIO_TEST_JARS="/path/json-20250517.jar:/path/gson-2.11.0.jar"
export STUDIO_TEST_KOOG=1
export STUDIO_TEST_ADK=1
python3 -B tools/test_agent.py -v JVMTests.test_platform_projection JVMTests.test_action_contract \
  JVMTests.test_task_koog JVMTests.test_provider_contract JVMTests.test_chatgpt_koog \
  JVMTests.test_task_adk JVMTests.test_driver_adk JVMTests.test_provider_adk JVMTests.test_chatgpt_adk \
  JVMTests.test_shared_limits_and_edits
python3 -B tools/test_chatgpt_auth.py
python3 -B tools/test_chatgpt_responses.py
~~~

离线 SIWC 测试还需 Android SDK Sources 和 API 36 的 `android.jar`。`test_chatgpt_auth.py` 使用合成令牌、本地回环和内存公钥，覆盖注册、旧记录迁移、身份与授权校验、续期、撤销重试及清理失败。`test_chatgpt_responses.py` 检查模型目录和流式传输。两者不能证明系统浏览器、Android Keystore、真实账号或用量可用。

检查每项都是 `ok`，不要把缺依赖的 `skipped` 计为通过。完整互通检查先安装 Python 的 `mcp` 和 `jsonschema`，准备支持 app-server 的 Codex，再运行 `STUDIO_TEST_CODEX=1 python3 -B tools/test_agent.py -v`。Codex 检查用隔离的空配置，仅连接本机桥接，不调用模型。检查发现列表、授权前后差异、工具参数、读写互斥、同值不同类型 ID、取消和旧 `inspect/operate`。

宿主 UI 使用 Linux x86_64，Gradle 保持 JDK 17，单独给 Robolectric 测试进程 JDK 21。需要的 JAR 可在线解析或用 `-PstudioTestAndroid=/path/to/cache` 指定本地 Robolectric Android 16 缓存目录。省略 `--tests` 可执行全部宿主 UI 场景。下列 ComposerFlow 用例模拟套餐状态，仅在符合资格的个人本地测试环境中使用。不访问真实账号。普通直装环境的 API 选择、禁用套餐与合成发送验证见[设备回归](DRIVER-DEVICE-TESTS.md)。

~~~sh
./gradlew -I tools/host-ui/test.gradle -PlocalCodex \
  -PstudioTestJavaHome=/path/to/jdk21 -PstudioTestNdk="$ANDROID_HOME/ndk/27.2.12479018" \
  :app:testDebugUnitTest --tests '*ComposerFlow.scope*' --tests '*ComposerFlow.toolCardsBeforeNextAnswer' \
  --tests '*ComposerFlow.chatPatchAndFollowUp' --tests '*ComposerFlow.agentBuildFromComposer' \
  --tests '*PlatformFlow.*'
~~~

核对 `app/build/host-evidence/` 中对应场景生成的截图和 ELF 检查记录。宿主机用真实 NDK 编译 Android 目标，不在宿主执行 Android 程序。平台服务的合成调用包无法证明系统授权。常规包的专用设备命令见[操作指南](AI-OPERATOR.md#验证)。禁止对本人使用中的工程或账号运行自动化设备测试。

## 设备验收

直装版检查 APK 不含无线 ADB 配对、连接类或其本地库。检查浏览器授权前后的工具、过期帧、私密窗口和撤权。桌面 MCP 独立验证。

1. 先按[界面回归](CONTROL-COVERAGE.md)核对公开检索、本轮差异、丢弃、保存、拒绝和过期回执。[独立测试包](DRIVER-DEVICE-TESTS.md)仅用于空白模拟器和合成账号。本人验证真实服务时，另选无测试插件的应用和有权使用的账号，先确认计费渠道。在一次性控制台工程写入以下内容，先由本人保存。

~~~cpp
#include <cstdio>
int main() {
    int value = 17;
    std::printf("AGENT-%d\n", value);
    return 0;
}
~~~

2. 仅在符合条件的[个人非 Play debug 版](BUILD-THREE-DRIVERS.md)中，通过「内置 AI → OpenAI」选择 ChatGPT，阅读披露后点「使用 ChatGPT 继续」，使用系统浏览器本人登录，选择 Agent、可用模型和强度。要求“先读 main.cpp，只把 17 改成 42，读回，保存并运行。报告实际输出、退出码和用量”。核对回执为 Agent 与 ChatGPT 和所选模型，检查差异、重开已保存工程、控制台 `AGENT-42` 和退出码 0。编译完成、口头答复或返回值 42 都不能代替输出。对有授权和额度的其他账户重复同一任务，记录实际模型、强度、次数、耗时、可见 token 及结果。不同供应商不作同模型基准。
3. 手动模式拒绝一次试跑，再由本人切到自动审批，确认原范围内只需主动点发送。切账号、同名重载、扩大范围均重新核对。工具不能切审批或登录。补充指令、回答追问、Home 再返回、停止后迟到的结果不得覆盖新操作。
4. 在有视觉能力的模型选择两张易区分的图，追问再附图。工具返回时点开图片，核对来源、调用和运行记录。拒绝一次输出访问，再允许当前任务自己的试跑。非视觉模型应明确提示。Chat 同样测试多图、取消、继续修改、过期补丁和完整工程另存。用实际接收应用核对多图分享，接收方不支持时另存 ZIP。
5. 用真实 MCP 客户端从配对到授权读写和状态查询，再撤权。Android 16 专用环境核对序列号后用 `adb -s "$SERIAL" shell cmd app_function help` 判断平台工具能力。按系统支持情况检查注册，另用有平台权限的独立应用在用户授权下调用 `dev.vklab.lab.StudioFunctions#state` 和草稿编辑、构建、状态。应用自调用、第三方调用和系统助手语音三项分别记录。

## 签名与回滚

`-PwebPreview` 生成 `dev.vklab.lab.web.media`，版本码 62。用 `python3 -B tools/verify_agent_preview.py --web "$CANDIDATE" --alongside "$WEB61_APK"` 检查并装、权限、解码进程和签名。用[媒体测试](WEB-MEDIA.md#复现命令)复核预览、原件勾选、文本降级和离线工程。

`-PagentPreview` 使用独立 ID `dev.vklab.lab.agent.preview`。构建任务沿用 debug 变体名称，预览包关闭调试和备份。Gradle 本机自动签名不能证明能覆盖已交付的包。发布测试包前，用拥有者保管的同一测试证书对已对齐的 APK 签名。测试签名不能用作正式版签名。运行以下两项分别检查并排安装和将来的同包升级。更新名称时同步核对验证脚本中预期的标签。

~~~sh
python3 -B tools/verify_agent_preview.py "$CANDIDATE" --alongside "$V4_APK"
python3 -B tools/verify_agent_preview.py "$NEXT" --upgrade-from "$CANDIDATE"
~~~

测试签名由项目所有者在受控密钥库保管。使用独立的密码管理服务和加密备份。签名前后核对公开证书指纹，验证备份恢复和同包升级。仓库、日志及源码包不得包含私钥、口令或个人配置。签名不可恢复时保留旧包及数据，不能用不同证书原位覆盖。

回滚时从最后通过的提交开新分支，或只撤回升级提交，重跑短测。需替换已安装的新版时使用相同包名、相同签名并递增 versionCode。不要降级、清除数据或卸载。旧 Agent 只能从历史提交找回。第 4 版独立包保留自己的数据和登录状态，不会从第 5 版继承任何授权。
