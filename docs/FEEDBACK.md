# 问题反馈

右上角 ⋮ → 问题反馈。选“问题报告”或“功能建议”，填写描述和可选的复现步骤。与 Play 版本的内容举报分开。用户无需 GitHub 或 Cloudflare 账号。只有主动按发送才会联网。服务未配置或返回占位页时没有上传正文，也不会显示已送达。

当前构建默认连接 VicoFun 的反馈服务。独立发行衍生版本时，请配置自己的服务地址、接收方和隐私说明，或关闭发送。

## 发送前检查

所有附件默认关闭。预览中展示实际 JSON 的文字字段和编码后的图片，发送和导出使用同一份字节。下方确认框与发送按钮是两个动作，双击预览不会发送。返回修改会丢弃旧预览及同意状态。

| 可选项 | 包含内容 | 排除与失败 |
| --- | --- | --- |
| 软件状态 | 应用版本、Android API、首选 ABI、驱动、公开的预设模型、任务忙闲、显示过的本地诊断码 | 未知模型、外部连接等只给空值或 UNKNOWN。没有账号、系统标识、完整异常、请求或网络日志 |
| 当前文件 | 当前编辑器中的一个文本文件，包括未保存编辑。文件名替换为通用别名。最多 24,000 个 UTF-16 单元 | 拒绝空文件、二进制、资源、Skill、超限或无法确认的编辑器内容，不收整个工程 |
| AI 上下文 | 当前对话里最后一条已显示的用户气泡，经脱敏后取前 4,000 个 UTF-16 单元 | 不查询历史库，不附整个聊天、助手回答、工具、浏览器内容、系统提示或图片。超长原文或没有可用文字时不可附 |
| 渲染画面 | 仅正在运行的应用图形缓冲区，经 PixelCopy 复制，最长边 768 像素，PNG 上限 384 KiB | 不采集编辑器、系统屏幕、终端、相机或其他应用。模型与渲染内容仍可能由工程自行绘制在画面中 |

某项选中但不能生成时会说明原因，请取消该项或更换内容。工程、当前文件、选中上下文或运行实例不再匹配时需重新核对。描述和步骤各最多 3,000 个 UTF-16 单元，整个请求上限 768 KiB。应用按行遮盖常见凭据、地址、联系方式、路径和授权字段，移除控制字符。自动检测可能遗漏敏感信息，也可能遮掉正常内容。图片不做文字识别或自动打码。请逐行复核，必要时返回修改、取消附件或关闭。不要提交未获授权的源码、个人信息或保密资料。

表单和预览只留在当前应用窗口的内存里。使用私有安全窗口，不向内置 Agent、MCP、AppFunctions 或网页提供正文、附件、授权和发送控件。受控菜单只能打开空白表单。停止、离开前台或关闭会取消当前网络操作，不会主动重试，也不能撤回已经送达的内容。失败后可返回修改或导出原始 JSON。导出通过系统文档选择器，注意所选位置可能是云盘。关闭窗口、进程结束或系统重建可能丢失未导出的内容。

## 服务和回执

每份表单随机生成一个 nonce，和设备、用户、账号无关。同一份预览重试沿用原始字节，服务器在保留期内去重。先核对固定 HTTPS 服务的就绪响应，成功后才提交。禁重定向、自动重试、账号认证和 Cookie。只有回执内容类型、状态码、随机编号和原文 SHA-256 全部正确才显示成功。没有回执时不能推定发件失败，尤其是停止或网络中断后。HTTP 409 表示待核查，禁止重复发送该版本。

服务只将编号交给私有 GitHub Issue 通知。报告加密存放，VicoFun 维护者可在 7 天内获取。到期后无法通过管理接口获取，清理可能延后，平台备份及已下载的副本可能保留更久。连接必经的平台仍会处理网络元数据。维护者凭独立授权通过管理工具下载或删除报告。详见[部署、权限和删除流程](../tools/feedback-worker/README.md)。收到报告编号证明服务器已接受并确认工单，不能证明邮件已投递或开发者已阅读。

## 本地验收

```powershell
.\gradlew.bat -PfeedbackTest :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug
python -B tools/test_feedback.py
python -B tools/check_control_coverage.py
.\gradlew.bat -I tools/host-ui/test.gradle :app:testDebugUnitTest --tests "*PlatformFlow.uiFeedbackExport*"
Push-Location tools/feedback-worker
node --test
Pop-Location
```

仅在已核实的空白 x86_64 模拟器、未登录的独立测试包上执行。先检查 `adb devices -l`、`adb -s $serial emu avd name`、`adb -s $serial shell getprop ro.kernel.qemu` 和已有安装。不得覆盖已有用户安装。测试使用独立包名 `dev.vklab.lab.feedback`。测试包与完整直装版均含锁定的 Codex 原生库，关闭 ChatGPT 套餐入口。请单独使用该测试参数。

```powershell
adb -s $serial install app/build/feedback/outputs/apk/debug/app-debug.apk
adb -s $serial install -t app/build/feedback/outputs/apk/androidTest/debug/app-debug-androidTest.apk
$runner = 'dev.vklab.lab.feedback.test/dev.vklab.lab.StudioAiChecks'
foreach ($case in 'feedback','feedback-frame') {
    $r = adb -s $serial shell am instrument -w -e exercise $case $runner
    if (!($r -match '^INSTRUMENTATION_CODE: -1') -or !($r -match 'RESULT: .*PASS')) { throw $case }
    $b64 = ($r -match '^INSTRUMENTATION_RESULT: fixture=') -replace '^INSTRUMENTATION_RESULT: fixture=', ''
    if (!$b64) { throw 'Expected synthetic fixture' }
    $env:FEEDBACK_FIXTURE = [IO.Path]::GetTempFileName()
    [IO.File]::WriteAllBytes($env:FEEDBACK_FIXTURE, [Convert]::FromBase64String($b64[0]))
    Push-Location tools/feedback-worker
    try { node --test; if ($LASTEXITCODE) { throw 'Worker test failed' } }
    finally { Pop-Location; Remove-Item -LiteralPath $env:FEEDBACK_FIXTURE; Remove-Item Env:FEEDBACK_FIXTURE }
}
adb -s $serial uninstall dev.vklab.lab.feedback.test
```

`feedback` 走实际菜单、窄屏表单和预览。在网络请求离开进程前使用合成拦截器并禁用 DNS。覆盖附件默认值、当前文件、消息和状态白名单、控制权限、错误占位响应、过期预览、限流、取消与回执。`feedback-frame` 编译运行普通三角形工程，核对 PNG 帧及移除后的报告。Node 测试用内存 SQLite、真实加解密和模拟 GitHub 验证匿名字节、编号、重复、授权、删除与过期，不访问线上账号。主机测试用模拟文档流核对导出取消、未授予写入、回到前台时的工程与消息校验、过期回调和成功时的逐字节一致性，不操作真实系统授权。模拟响应和真实部署结果必须分开记录。
