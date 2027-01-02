# Codex App Server 协议与回归

以下运行边界对应 JNI 基准。独立签名的 CLI 配置保留原厂 Code Mode 和项目 MCP，详见[工作区、审批与回归](../tools/cli_runtime/README.md)。

JNI 基准固定使用[Codex 0.180.0 的实验性动态工具模式](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/README.md#isolated-dynamic-tools-experimental)。每个新任务启动一个临时线程和一个转次，运行中的补充沿用该转次。模型请求、工具选择、工具结果回传、上下文和最终回复由上游管理，一个转次可以包含多次模型请求。每次新任务重新取得编辑器选中的账号、模型、历史和附件。没有按次数、用量或时长结束任务的本地策略。

## 运行边界

1. [CodexDriver](../app/src/main/java/dev/vklab/lab/CodexDriver.java) 在 Android 隔离服务中启动 JNI App Server。RPC 和 Responses 各占一对匿名管道。应用保管凭据，按编辑器选择的通道投递请求。RPC 固定指定提供方 `studio`，不会启动桌面登录或访问桌面凭据。Android 的进程及权限边界另见[构建说明](CODEX-ISOLATED-BUILD.md)。动态工具设置本身不能建立操作系统沙箱。
2. [CodexStdio](../app/src/main/java/dev/vklab/lab/CodexStdio.java) 仅发起 `initialize`、`initialized`、`thread/start`、`turn/start` 和 `turn/steer`，其余出站帧是已核对的动态工具回执。按换行读取完整 UTF-8 JSON 帧，检查重复键、响应 ID、协议错误及单帧内存预算。线程请求包含显式基础指令、开发者指令及 `TaskActions` 生成的函数目录。将任务正文和 PNG 附件放在 `turn/start`，先核对服务版本、模型、隔离确认、临时线程、空环境、空工程根和指令来源、只读与禁网策略。
3. [上游转次处理器](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/src/request_processors/turn_processor.rs) 提交转次后才返回请求确认。`turn/started` 及后续通知可能先于 `turn/start` 确认到达。按内存预算暂存这些通知，取得确认后依次核对线程 ID、转次 ID 和状态。拒绝重复开始或身份不匹配的通知。未确认前不执行工具。
4. 只接受当前转次的 `dynamicToolCall`。将 `item/started`、`item/tool/call` 和 `item/completed` 的 ID、函数名、参数、状态关联。独立记录 RPC 请求 ID，拒绝重放。应用端在模型流正常完成后按 `call_id`、名称与参数核销一次调用，再交给同一 `TaskActions` 及 `StudioOperator`。拒绝额外命名空间、内置命令、宿主文件操作、委派、审批请求和未知事件。用户审批与撤权沿用编辑器，RPC 不提供修改授权的入口。
5. 文字、错误和用户允许的本地 PNG 按上游动态工具格式回传。拒绝远程图片、非视觉模型图片、错误中的图片及未支持的文件类型。OpenAI 加密延续字段由上游随上下文保留。DeepSeek 的明文思考字段由 [CodexResponses](../app/src/main/java/dev/vklab/lab/CodexResponses.java) 按同一任务的调用 ID 复原，仅回传到原通道。任务统计沿用供应商用量。上游压缩上下文时可在已锁定菜单的基础上发出一轮空工具目录、非并行的摘要请求，宿主和解析器均不准该请求调用函数。后续恢复原始目录。流式文字仅作预览，最终要同时匹配已完成消息与成功的转次摘要。

## 停止与继续

* [官方隔离测试](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/tests/suite/v2/dynamic_tools.rs) 覆盖环境变更与指定 rollout 路径的恢复拒绝。本地另测向活跃临时线程 ID 发出 `thread/resume`，得到 `-32600`。产品不发送恢复、分叉、委派或重配请求。升级前重新核对这些约束。
* 运行中的补充通过 `turn/steer` 绑定当前 `threadId` 和 `expectedTurnId`，可附上已获准的图片。回执只确认排队。模型管道逐次传输，当前关闭上游 [即时抢占](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/core/src/session/mod.rs)，让在途请求正常收尾。升级时若默认行为能通过连续追问、停止、撤权和旧指令拒绝测试，可移除此配置。[CodexImages](../app/src/main/java/dev/vklab/lab/CodexImages.java) 逐次核对模型请求中的补充文字、图片顺序和所属消息。按包含补充序号的完整文本核对，每条在单次请求中只出现一次。用户主动重复同一句话各有序号，允许保留在后续请求的历史中。摘要请求不能确认新补充，压缩后允许省略旧历史。过期指令不执行。等待 `ask_user` 时通过原工具回执回答文字，图片可随后补充。
* 当前线程的工具列表固定。用户手动换工程、工具目录变化或原上下文失效时，停止旧任务，核对草稿后重新发送。已授权的跨工程工具访问仍通过原工程访问与冲突校验。撤销和已执行的编辑以编辑器实际状态为准，停止不会自动撤销。
* 取消时关闭管道和隔离服务。调用前后重新检查宿主是否仍有效。拒绝未完成模型流、截断的 RPC、过期输入和未核对的最终答案。出错不切换驱动或模型，不自动重试已执行的编辑。

## 主机复验

先按[升级短测](AI-UPGRADE.md#升级短测)准备 Android debug 类、SDK 36、JDK 17 及以上、Python 3.11 及以上和 `STUDIO_TEST_JARS`。可用 `python -B tools/codex_android/test_stdio.py --frames-only` 单独跑跨平台 JVM 帧测试。

在 Windows 使用分号分隔 `json-20250517.jar` 和 `gson-2.11.0.jar`。使用[已核验的官方 Windows 0.180.0 工具](DRIVER-DEVICE-TESTS.md)，脚本另核对可执行文件 SHA-256。以下命令假设工具已解包到当前工作树的测试目录。

~~~powershell
$exe = (Resolve-Path build/probes/package/vendor/x86_64-pc-windows-msvc/bin/codex.exe).Path
$signature = Get-AuthenticodeSignature -LiteralPath $exe
if ($signature.Status -ne 'Valid' -or $signature.SignerCertificate.Subject -notlike '*OpenAI OpCo*') {
    throw 'Unexpected signer'
}
python -B tools/codex_android/test_stdio.py $exe
python -B tools/codex_android/test_transport.py --codex $exe
~~~

* [CodexRpcChecks](../tools/codex_android/CodexRpcChecks.java) 在内存中构造 Android RPC 帧。覆盖正常与拒绝回执、多图、追加输入的转次及回执校验、错误版本或提供方、错误隔离与网络设置、通知早到和身份错配、重放、内置动作、伪造工具回执、停止、输入变化、未完成帧等。此层不启动 JNI。
* [test_stdio.py](../tools/codex_android/test_stdio.py) 运行真实 Windows 上游循环，使用 `fixture` 提供方、临时目录、本机回环地址和合成 Responses。分别用 `gpt-5.4-mini` 的 `high`、`none` 和 `deepseek-v4-pro` 的 `high`、`max` 检查参数往返。每例 19 个工具、6 次请求、5 次调用，顺序为读、写、读回、改、再读回，合成用量 300。只改内存工程。此处统一用合成加密字段测试上游透传，真实协议差异由 [test_transport.py](../tools/codex_android/test_transport.py) 的独立测试覆盖。
* Windows 可能报告系统托管钩子，临时目录无法隔离系统策略。Windows 测试只用合成数据，不能代表 APK 的权限边界。产品拒绝钩子事件。Android 的 [CodexUiChecks](../app/src/androidTest/java/dev/vklab/lab/CodexUiChecks.java) 仅供未登录的独立预览模拟器，使用合成账号与内存 HTTPS 响应，检查编辑器切换、停止、重新发送、读回与统计。上述测试均不证明真实模型可用。
