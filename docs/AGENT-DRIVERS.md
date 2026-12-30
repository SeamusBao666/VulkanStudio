# 内置 Agent 驱动

在内置 AI 的模式按钮选择 **对话**、**Agent · Codex**、**Agent · ADK** 或 **Agent · Koog（已弃用）**。账号和模型另选。驱动没有保存记录时默认 ADK。升级沿用明确选择的驱动和对话模式。若保存的驱动无法加载、渠道不允许或所选连接不匹配，会显示原因，需本人切换可用组合。不会自动换账号、模型或驱动。

请先等待当前任务完成或停止，再切换。切换保留所选历史、附件和输入，清除上一任务的自动授权范围。有待处理的预览时请先应用或丢弃。对话没有工具执行权。授权、审批模式、系统确认均由本人操作，外部客户端不继承内置授权。

## 四家供应商和接入方式

OpenAI 的订阅与 API Key 各有授权、配额和计费方式。下表记录合成协议验证覆盖的组合。框架使用真实上游，账号、目录、供应商回复和用量来自测试夹具，不能据此判断线上配额、计费或模型质量。媒体和推理参数还须通过模型能力检查。

| 供应商和连接 | ADK Kotlin 2.2.0 | Codex App Server 0.180.0 | Koog 1.5.0（已弃用） |
| --- | --- | --- | --- |
| OpenAI · ChatGPT 套餐 | Responses | Responses | Responses |
| OpenAI · API Key | Chat Completions | Responses | Chat Completions |
| DeepSeek · API Key | Chat Completions | Responses | Chat Completions |
| Google · Gemini API | GenerateContent | 不支持 | GenerateContent |
| Anthropic · Claude API | Messages | 不支持 | Messages |

- [Claude 与 Gemini 续接](PROVIDER-COMPATIBILITY.md)覆盖调用 ID、签名、工具结果、图片、错误和截断。Codex 仅开放通过检查的 Responses 组合，参见 [DeepSeek 官方说明](https://api-docs.deepseek.com/quick_start/agent_integrations/codex/)。
- ChatGPT 套餐仅用于符合资格的非 Play 个人本地 debug 构建。按 [OpenAI 资格说明](https://developers.openai.com/siwc/token-sharing-open-source)复核用途和许可。仓库可以公开查看不代表已获得发行资格。release 和 Play 不使用套餐。不要复制其他应用的登录信息或在代码中放入凭据。
- 标准构建包含 ADK 和 Koog。Codex 需要另按下文从源码构建。没有隔离库时仍显示 Codex 及禁用原因。渠道限制优先于表中的协议支持。

## 运行和编辑边界

1. 编辑器按选择只启动一个上游循环。[ADK](ADK-DRIVER.md) 使用原生 Runner、Model 和 BaseTool。ADK 与 Koog 各有唯一的 ServiceLoader 注册，仍共用已有供应商编解码。Koog 弃用后保留其驱动、依赖和历史兼容。Chat 使用原来的无工具接口。
2. [Codex](CODEX-ISOLATED-BUILD.md) 由不导出的 Android 隔离服务加载。四条匿名管道分开处理 RPC 和模型传输。编辑器掌握账号、HTTPS 和工具执行，服务没有编辑器 UID 的私有目录、网络或凭据权限。仅注册受控动态工具，不开启自带 shell、文件工具、插件或内部 MCP 转发。不能把工具隔离当作操作系统沙箱。
3. Codex 每次发送新建临时线程，工具集合固定，不恢复旧线程。停止或中断后核对草稿再由本人继续。仅在完整收到模型终态、校验调用 ID、参数和权限后才交给共用执行器。停止或撤权关闭传输并使旧任务失效。流内失败、断开和缺少终态分别提示 CX-SSE-106、102 和 107，不自动重发。见 [RPC](CODEX-RPC.md) 和 [传输](CODEX-RESPONSES.md)。
4. StudioOperator、TaskActions、ToolMenu、ProjectVisit 和 EditGuard 共用业务动作、工程版本和前台授权。任务保留驱动、模型、请求、调用和实际返回的用量。未收到用量时不编造数值。不额外限制任务时长、步数或 token。外部 MCP、AppFunctions、Chat 预览和分享导入保留各自的授权入口。
5. 编辑器内存中的撤销和重做按工程记录。连续输入可以合并，多文件编辑、应用预览和还原草稿按实际逻辑操作记录。保存更新存档基线，不清空草稿历史。新编辑截断重做，冲突时拒绝覆盖。回退本身不改已保存版本，需再次保存才更新存档。历史不跨进程，最多保留八个工程，受内存预算和每工程最近 128 步限制。运行时输出、账号和外部文件系统不在撤销范围内。

## 构建、验证与升级

标准 CI 使用公开依赖，构建标准 APK、测试和 lint，核对服务注册、许可与 ABI，不下载 Codex 预编译库。Play 另用 `-PplayPreview` 做本地渠道检查。构建标准包无需 Rust 环境或任何模型账号。

仅供个人本地使用的 Codex 构建先按[隔离服务说明](CODEX-ISOLATED-BUILD.md)准备两个 ABI 及其许可档案。Gradle 根据固定清单核验，不匹配即失败。

```powershell
python -B tools/codex_android/verify_notices.py build/cx30/out
.\gradlew.bat -PlocalCodex :app:assembleDebug :app:lintDebug
python -B tools/verify_agent_preview.py --local-codex app/build/codex/outputs/apk/debug/app-debug.apk
```

该包沿用 `dev.vklab.lab`，签名需匹配才可更新。原生依赖仍有许可材料待核实，**不得分发含库产物**。仅在无账号、无用户数据的独立模拟器上按[设备回归](DRIVER-DEVICE-TESTS.md)加 `-PdriverTest`，使用独立包名。不要把 instrumentation 装到个人安装上。

升级任一上游时按[清单](AI-UPGRADE.md)逐项复查版本、平台变体、锁文件、许可和依赖树。Codex 还须重新验证 Android 补丁、模型目录、RPC、隔离 UID、取消、TLS、双 ABI 和 16 KiB 对齐。用相同空白工程对照三个驱动的真实编辑、读回、编译、stdout 和渲染帧，检查跨工程冲突、停止、任务统计和手动审批，再核对[能力矩阵](AI-COVERAGE.md)。
