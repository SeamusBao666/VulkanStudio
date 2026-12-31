# 在 Android 接入 Google ADK Kotlin

0.19.1 未保存驱动时默认使用 ADK，已有选择保持不变。Koog 已弃用，仍可手动选用。两者均支持 OpenAI API、DeepSeek、[Claude、Gemini 与 GLM](PROVIDER-COMPATIBILITY.md)。ChatGPT 套餐连接仅开放给符合条件并从源码启用套餐的非 Play 个人版。详见[驱动与渠道](AGENT-DRIVERS.md)。

## 版本与依赖

`:studio-agent` 使用 Maven Central 发布的 `com.google.adk:google-adk-kotlin-core:2.2.0`。[源码标签 v2.2.0](https://github.com/google/adk-kotlin/tree/v2.2.0) 对应 `0d3fc81a4709ea54e3a07832ab9a271e0ab7c939`，采用 [Apache License 2.0](https://www.apache.org/licenses/LICENSE-2.0)。2026-12-29 查核的 [发布元数据](https://repo.maven.apache.org/maven2/com/google/adk/google-adk-kotlin-core/maven-metadata.xml) 中 latest 与 release 均为 2.2.0。升级时重新核对下表和 Gradle 的变体选择。

| 产物 | 字节 | 本地 SHA-256，已核对 Maven Central |
| --- | ---: | --- |
| [Android AAR](https://repo.maven.apache.org/maven2/com/google/adk/google-adk-kotlin-core-android/2.2.0/google-adk-kotlin-core-android-2.2.0.aar.sha256) | 5060456 | `f4340b2331c7913c01e952d87d9bd852647dd4a484c43e9e0e3894dc782b0ff1` |
| [JVM JAR](https://repo.maven.apache.org/maven2/com/google/adk/google-adk-kotlin-core-jvm/2.2.0/google-adk-kotlin-core-jvm-2.2.0.jar.sha256) | 5776646 | `267e1c3cc0e0f716b413dc118d391a2c259159301e8ef7ac15114819a87f144c` |

Android AAR 要求 compileSdk 37。targetSdk 仍为 36。JVM JAR 仅用于宿主测试，其日志、环境和部分网络依赖与 Android 实现不同。通过 `studio-agent/build.gradle` 仅引入 ADK core，排除不用的云存储、Google 身份、MCP、Room、AppSearch、Reactor 和网络引擎依赖。不会实例化这些可选服务。KSP、ADK OpenAI 集成包、宿主遥测导出器均无需引入。若将来开放其他 ADK 组件，先验证被排除的依赖，核查网络目标与用户数据边界。

## 请求与工具

- 每次 Agent 任务创建一个内存 `InMemoryRunner` 和 `LlmAgent`。ADK 生成后续请求、分派与等待原生 `BaseTool`、维护事件并压缩上下文。只在用户真的补充消息时开启同一会话的新一轮，丢弃尚未执行的旧回复。传输失败、审批拒绝和停止均不触发切换驱动。普通 Chat 继续由原工具关闭的入口处理。
- [2.2.0 的 OpenAI 集成](https://github.com/google/adk-kotlin/tree/v2.2.0/integrations/openai/src/commonJvmAndroidMain/kotlin/com/google/adk/kt/models/openai) 提供 Chat Completions。为保留 ChatGPT 授权下的 Responses、账号准入、停止和原有供应商协议，`StudioModel` 实现 ADK 的 `Model`，通过 `StudioProvider.kt` 共用原单请求编解码。应用中的 Koog 1.5.0 类型仍用于这层转换。ADK 不调用 Koog Agent。等稳定 ADK 客户端可完整支持现有授权、工具 schema、流完成校验、用量和下表各项时，逐家删除转换。
- `TaskActions` 给出同一组工具定义和最大并发度。ADK 启动工具调用。只有整批允许重叠时才并发，否则按声明顺序等待前一个操作完成。执行前后检查协程取消，设备操作仍经过宿主的权限、工程归属、冲突和前台校验。只在整条回复验证通过后发出 ADK 函数调用。不会注册 shell、文件、远程工具、改审批模式或代签授权入口。若上游支持按批次选择执行顺序，移除前序等待并重跑取消和次序测试。
- ADK 本地调用 ID 加前缀以避开其保留格式。向供应商和界面还原原 ID。未压缩的调用按 ID 关联原供应商响应，保留 Responses 的命名空间和加密续接项、Gemini 签名及 DeepSeek 的 `reasoning_content`。不把这些内容复制到用户历史、摘要或日志。已压缩的原始续接信息在 ADK 下次提交正式历史时清理，任务内记住已用 ID 以拒绝重放。
- 附件经宿主和所选模型核准后才转成 ADK 内联媒体。按 `FunctionResponse.parts` 还原到全部工具结果之后，保留工具 ID、顺序和原字节。仅获准的 Gemini `web_fetch` 可附带 PDF 或 MP4。模型看不到路径或持久文件句柄。
- `RunConfig(maxLlmCalls = 0)` 按上游约定关闭默认 500 次限制，保持 `maxSteps` 未设置。已知模型窗口与输出预算时，以两者之差触发上游 `LlmEventSummarizer`，保留最近四个事件并让 ADK 保持调用配对。摘要仍经同一账号，计入供应商用量，禁用工具。上游内存会话在任务结束前仍保留事件，长时间密集图片任务的峰值内存需要另测。没有跨进程恢复内存会话的能力。

## 复验

按[升级短测](AI-UPGRADE.md#升级短测)准备 JDK、Android 平台和 `STUDIO_TEST_JARS`。Windows 使用分号分隔 JAR 路径。先等 Gradle 完成，避免并发构建重写 JVM 测试所需的应用类。

```powershell
.\gradlew.bat :app:assembleDebug :app:assembleDebugAndroidTest :studio-agent:clientClasspath
.\gradlew.bat :app:dependencyInsight --configuration debugRuntimeClasspath --dependency google-adk-kotlin-core
$env:STUDIO_TEST_ADK='1'
$env:STUDIO_TEST_KOOG='1'
python -B tools/test_agent.py -v JVMTests.test_task_adk JVMTests.test_driver_adk JVMTests.test_chatgpt_adk JVMTests.test_provider_adk JVMTests.test_task_koog JVMTests.test_chatgpt_koog JVMTests.test_provider_contract
```

下表均为真实的本地驱动和合成的供应商回复。没有发起真实模型请求。模型、套餐和账号的实际可用范围以用户连接为准。

| 测试 | 核对内容 |
| --- | --- |
| `AdkChecks` | 192 MiB JVM 堆，503 轮、505 次工具调用，多次上游摘要后校验保留的调用结果与加密项。并发读、有序改读、停止阻止已排队编辑、抛错只报一次失败。 |
| `DriverProbe` | DeepSeek 80 轮工具调用、用户更正、附件与工具结果顺序、失败计数。OpenAI API 和 DeepSeek 在收到完整写操作参数后缺失结束帧或 `[DONE]`，均不得执行或重发。 |
| `ChatGptDriverChecks` | 模拟 HTTPS 和账号，5 次 Responses 请求，用户修正、问答、读改读、授权变化、预算、断流、重复 ID、命名空间、取消。 |
| `ProviderContract` | OpenAI API、Claude、Gemini、DeepSeek、GLM。模型列表、普通 Chat、工具结果和双图顺序、续接字段、用量、拒绝与停止。Gemini 的 PDF、视频只核对协议字节，媒体解码另验。 |

设备验收范围见[驱动说明](AGENT-DRIVERS.md)。供应商测试使用模拟认证，不代表真实订阅资格或真实模型质量。
