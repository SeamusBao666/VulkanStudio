# DSH 与 ChatGPT 订阅的离线契约

**尚未接入订阅。** 这个实验只检验一条合成只读调用和下一轮回执的 JSON 形状。它没有登录、没有使用任何凭据、没有启动 SDK 或执行工具，也没有证明任何模型、套餐或账号可用。

## 复验

使用 JDK 17+、Python 3 及上一级 `check.py` 所用的 CLI 编译类和 JVM 测试依赖。从仓库根目录运行，`STUDIO_TEST_JARS` 包含 org.json 和 Gson，以系统 classpath 分隔符连接。编译临时目录在本目录下，退出时回收。

```
python tools/cli_runtime/dsh/siwc/run.py --classes <CLI编译类目录> --jars <org.json和Gson的classpath>
```

以 QA94 的 CLI 编译类复验时，脚本重新编译当前工作树的请求、回包及订阅校验类。默认和 high 共 50 条断言通过。样例复用 `PiRequestChecks` 中固定 DSH 0.4.0-rc.2、pi-ai 1.12.0 对应的 OpenAI Responses 请求形状。模型、工具、上限和回执均为夹具值，不能据此设置真实默认值。

## 证据和边界

1. 先由 `DshPiRequest` 验证原始请求和工具目录。原样请求在 `ChatGptResponses.stream` 中被拒绝。演示转换去掉 `max_output_tokens`，保留显式 effort，将消息整理成 developer/user 内容数组，按现有宿主契约将唯一函数置于 `studio` 命名空间。样例按宿主限制去掉 summary 请求和 include 字段，未验证推理历史的可重放性。订阅校验通过时，测试在 Admission 回调主动抛出停止信号，执行路径到此为止。测试进程也禁止打开 HTTP(S) URL。
2. 带命名空间的合成响应会被 `DshPiReply` 拒绝。样例逐一核对 added、done、completed 中的命名空间与函数名，再将单个函数还原为 DSH 形状。真实校验器核对事件、参数、模型及完整结束。下一轮保留调用标识和工具结果，重新附上命名空间。错工具、错命名空间、错模型、缺结束事件、篡改回执或历史调用标识均拒绝。
3. 生产仍需独立解决事件传递。`ChatGptResponses` 的现有 Agent 监听器只交付文本增量和去除部分推理字段的最终响应，不能充当完整 SSE。样例从结构化合成事件生成测试流，未解析真实网络帧。多工具并发、推理项历史、限额失败、取消和跨账号撤权均需另验。不可通过伪造事件补齐上游回包。
4. 仅宿主可在实际账号授权后使用公共 SIWC 用量权限和该账号的模型目录。API Key 路线与订阅路线必须区分。不得借用 Codex 登录数据、向 SDK 传入订阅凭据或降级成另一账号或模型。任何未来适配仍要执行现有工具身份、审批与回执检查。

原厂依据见 [SIWC 注册与授权](https://developers.openai.com/siwc/token-sharing-open-source/sign-in)、[模型与推理](https://developers.openai.com/siwc/token-sharing-open-source/models-and-inference)、[预览限制](https://developers.openai.com/siwc/token-sharing-open-source/preview-limitations) 和 [DSH pi-ai 插件](https://github.com/deepseek-ai/deepseek-harness/blob/master/packages/llm/llm-pi-ai/README.md)。插件网页指向上游最新分支，版本以本仓库 `pi-lock.json` 为准。
