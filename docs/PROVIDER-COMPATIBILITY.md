# Claude、Gemini 与 GLM 兼容性复核

目录只在选定的登录范围内使用。标准 API 刷新失败时提示并保留同一登录的上一次完整结果，重登清空。跨页重复声明以明确限制为准。指定的默认或推荐型号不可用时由本人选择，等待期间目录替换会中止旧请求。五家标准 API 可手填型号，未知的工具支持允许手动试用，附件仍须有明确能力。GLM 登录后才提供两项预设与自定义入口。ChatGPT 套餐只按本人目录可见项选择。

默认使用 ADK，普通 Chat 走同一编解码的无工具入口。两者沿用原有账号、模型选择、附件检查和用量统计。[Claude 官方兼容层](https://platform.claude.com/docs/en/cli-sdks-libraries/libraries/openai-sdk)明确不支持 Codex 所需的 Responses。[Gemini 的兼容示例](https://aistudio.google.com/docs/openai)使用 Chat Completions，VicoFun 尚未接入 Gemini 的 Codex 路径。驱动和渠道见[内置 Agent 驱动](AGENT-DRIVERS.md)。

## Claude Messages

保留直连 `api.anthropic.com/v1/messages` 的 [2026-10-21 请求版本](https://platform.claude.com/docs/en/api/versioning)。[流式响应](https://platform.claude.com/docs/en/build-with-claude/streaming)中，思考块起始时的签名可以为空，完整值由后续 `signature_delta` 提供。返回工具结果时，原有的空思考块、含签名的思考块和加密的 `redacted_thinking` 需要按原序回传。[Claude 工具续接规则](https://platform.claude.com/docs/en/build-with-claude/thinking/reference/tool-use)

旧客户端曾在第二次发送时丢失签名。升级后继续验证整段续接。

`ClaudeContinuation.kt` 在当前任务的供应商连接内保存这些块，按原调用 ID 和位置复原。同一编解码器核对工具参数与完成事件。签名和思考内容不作为文本输出到界面，也不写入用户历史或提供给摘要模型。若已开始的思考块缺少完整签名，拒绝这次回复。没有思考块时继续按普通消息处理。失败的工具由已有执行状态标记 `is_error`，结果紧随对应的调用。[Claude 工具结果和错误格式](https://platform.claude.com/docs/en/agents-and-tools/tool-use/handle-tool-calls)

将来当稳定客户端能重放签名、密文和空块并正确标记工具错误时，先移除这层适配，再重跑以下用例。

Claude 直连 API 的单图编码上限为 10 MB，请求上限 128 MB。200k 上下文模型每次最多 100 张，其他模型 600 张。VicoFun 在检查图像数量前还会验证附件类型与授权。[Claude 视觉输入说明](https://platform.claude.com/docs/en/build-with-claude/vision)

## Gemini streamGenerateContent

保留 `generativelanguage.googleapis.com/v1beta/models/…:streamGenerateContent?alt=sse`，沿用 [GenerateContent 的消息和函数格式](https://aistudio.google.com/api-reference/generate-content/generate-content)。不切换到服务端托管会话。

Gemini 3 和 4 的首个函数调用需要带原始签名，多个调用依次排列，结果按原顺序返回。仅在上游提供了 ID 时回传相同 ID。没有 ID 时，本地关联标识不会发回模型。[Google 关于签名、并行调用和空文本流式块的说明](https://aistudio.google.com/docs/thought-signatures.md?generate-content=true)

`GeminiClient.kt` 在执行工具前检查已知系列的首个调用签名、可选 ID、候选角色和参数完整性。只接受完整的参数对象，拒绝将片段当成空参数。没有系统指令的内部摘要请求省略空的 `systemInstruction`。

Gemini 官方文件输入指南给出的内联请求预算为 100 MB，PDF 为 50 MB。VicoFun 沿用更小的 20 MB 请求预算和设备内存检查，不通过文件托管绕过预算。已有工具附件仍需用户核准，且每个二进制文件最多 1 MiB。[Google 文件输入说明](https://aistudio.google.com/docs/file-input-methods?generate-content=true)

## GLM 标准 API

个人 CLI 的 Codex 通过[智谱 Responses](https://docs.bigmodel.cn/cn/guide/develop/responses/introduction)向 `https://open.bigmodel.cn/api/v1/responses` 发送用户选定的型号。使用标准 API Key，按该账号与模型计费。[Coding Plan 的密钥和适用范围](https://docs.bigmodel.cn/cn/coding-plan/tool/codex)另行管理，应用不代切套餐。公开文档未列出通用账号模型查询接口，保留两款免费预设和自定义 ID。预设的 Chat 免费信息不保证可通过 Codex 调用。只读目录和合成测试都无法确认账号权益。

Responses 使用 `store=false`，核对 `response.completed` 和完整输出。工具续轮只在同一任务中按调用 ID 复原[智谱推理字段](https://docs.bigmodel.cn/openapi/openapi-responses.json)，不把原文交给 CLI 或写入历史。

### 对话与 ADK 的 Chat Completions

只向 `https://open.bigmodel.cn/api/paas/v4/chat/completions` 提交[所选模型](AI-OPERATOR.md#glm-标准-api)的请求。应用控制密钥、模型、图片和请求预算。`StudioChatClient` 只组装一次模型交换，ADK 使用现有本地函数定义。普通 Chat 不传工具。不发送 OpenAI 专用参数或平台托管工具。两款免费 Flash 预设关闭思考，省略推理内容。自定义型号使用服务默认设置，避免向[不支持关闭思考的型号](https://docs.bigmodel.cn/cn/guide/start/migrate-to-glm-new)发送禁用参数。按[交错思考要求](https://docs.bigmodel.cn/cn/guide/capabilities/thinking-mode)保留同一任务的工具续轮推理字段，界面和持久历史不显示这些字段。

[流式回复](https://docs.bigmodel.cn/cn/guide/capabilities/streaming)可能没有 `object`。仅在解码前补上事件类型，不推断完成状态。工具调用须有完整 ID、参数、匹配的结束原因和 `[DONE]`。用量按 `prompt_tokens`、`prompt_tokens_details.cached_tokens`、`completion_tokens` 统计，缓存命中已包含在输入中。缺少完整用量时不补估，断流、配额错误不会自动重发。[官方费用说明](https://docs.bigmodel.cn/cn/faq/fee-issues)

同为 HTTP 429 时按[业务码](https://docs.bigmodel.cn/cn/api/api-code)区分 1302 请求限流、1305 模型过载、1308 用量上限和 1113 余额不足。流式错误也按相同代码分类。只显示本地提示，避免把服务端正文带入历史。任务完成部分操作后遇到限流或过载，请先核对编辑和输出。启用历史时可点「继续任务」准备草稿，确认后手动发送。

## 验证

按照 [ADK 构建和复验](ADK-DRIVER.md#复验) 准备 Android 应用类、`clientClasspath` 和 `STUDIO_TEST_JARS`。在工作树根目录运行

```powershell
$env:STUDIO_TEST_ADK='1'
python -B tools/test_agent.py -v JVMTests.test_provider_adk
```

ADK 合成协议回归包含以下两个套件。

| 套件 | 覆盖与结果 |
| --- | --- |
| `ProviderContract` | Claude、Gemini、OpenAI API、DeepSeek、GLM 的合成 HTTPS 和流式回复通过。包括初始双图与工具双图顺序、普通 Chat 无工具、用量、HTTP 错误与取消。Gemini 另检查获准的 PDF 和视频字节。五家自定义 ID 分别测试 Chat、工具回传、账号边界、目录刷新和能力限制。 |
| `ProviderContinuationChecks` | Claude 的签名、空块与密文块按序续接，Gemini 的首项签名和有无 ID 的调用正确配对。每轮两个调用中一个工具失败，两个供应商均收到失败结果。缺签名、断流、Claude 重复 ID 或 Gemini 片段参数均只发起一次请求，工具执行次数为零。 |

证据为真实本地框架与合成协议。没有访问付费账号，未验证在线模型响应、账号资格、密文的服务端校验或真实图片理解质量。
