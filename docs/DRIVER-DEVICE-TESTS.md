# VicoFun 0.19.1 多驱动设备回归

只在已核对的独立 x86_64 模拟器上使用。本组测试会启动编辑器、写入随机名称的临时工程、使用编辑器的恢复槽，结束时恢复原示例。测试的存档和帧保留在测试包内。请使用全新的 `dev.vklab.lab.drivers.lab30` 数据目录，保持未登录、默认手动审批和初始示例。已有同名安装时先核对用途，无法确认就换空白测试 AVD，保留原包与数据。

## 运行

按[完整构建说明](BUILD-THREE-DRIVERS.md)准备环境。Gradle 自动构建或校验两个 ABI 的 JNI 库与许可材料。以下命令从仓库根目录运行，使用 Windows PowerShell。版本为 0.19.1，versionCode 72。

```powershell
# 普通直装包使用标准包名 dev.vklab.lab，可能与现有安装冲突。只构建和校验。
.\gradlew.bat :app:assembleDebug
python -B tools/verify_agent_preview.py --complete app/build/outputs/apk/debug/app-debug.apk

# 仅将下列独立包及同签名的测试插件用于空白模拟器。
.\gradlew.bat -PdriverTest :app:assembleDebug :app:assembleDebugAndroidTest
python -B tools/verify_agent_preview.py --driver-test app/build/driverTest/outputs/apk/debug/app-debug.apk
```

先在设备清单中选出独立测试模拟器，再核对名称、ABI、系统版本和已安装包。任一信息与预期不符时停止。

```powershell
adb devices -l
$serial = Read-Host "输入已核实的测试模拟器序号"
if ($serial -notmatch "^emulator-[0-9]+$") { throw "Expected an Android emulator" }
adb -s $serial emu avd name
adb -s $serial shell getprop ro.product.cpu.abi
adb -s $serial shell getprop ro.build.version.sdk
adb -s $serial shell pm list packages dev.vklab.lab.drivers.lab30
```

首次安装时只使用以下两个并装产物。对每个目标设备重复核对步骤。测试会按真实任务产生本地构建与运行日志，不需 API Key、OAuth 登录或修改系统权限。

```powershell
adb -s $serial install -t app/build/driverTest/outputs/apk/debug/app-debug.apk
adb -s $serial install -t app/build/driverTest/outputs/apk/androidTest/debug/app-debug-androidTest.apk
$runner = 'dev.vklab.lab.drivers.lab30.test/dev.vklab.lab.StudioAiChecks'
foreach ($case in 'driver-licenses','driver-picker','draft-undo','driver-compact-codex','driver-codex','driver-render-codex','driver-ui-openai','driver-ui-deepseek','driver-ui-flash','driver-ui-claude','driver-ui-gemini','driver-koog','driver-adk','driver-render-koog','driver-render-adk') {
    $output = adb -s $serial shell am instrument -w -e exercise $case $runner
    $output
    if ($LASTEXITCODE -ne 0 -or !($output -match 'INSTRUMENTATION_RESULT: .*PASS') -or !($output -match 'INSTRUMENTATION_CODE: -1')) {
        throw "Failed $case"
    }
}
```

## 隔离服务和模型连接

测试插件含可写工程的合成夹具，仅供无账号的空白模拟器使用。若还要运行下方的 TLS 测试，请保留插件直到该测试结束。其余情况下，用 `adb -s $serial uninstall dev.vklab.lab.drivers.lab30.test` 移除本次测试插件，保留编辑器与数据。测试插件和并装测试包都不要对外分发。

`driver-ui-*` 用编辑器中的账号、预设、驱动和发送入口。API Key 路径经由 ApiProvider，套餐路径经由 ChatGptProvider。网络末端是内存 HTTPS 夹具。

`login-stop`、`preview-foreground`、`driver-ui-plan`、`driver-auto-codex` 和 `driver-compact-plan-codex` 仅在无登录数据的空白模拟器运行。用 `-PdriverTest -PlocalCodex` 重新构建上述两个测试产物，仍从 `app/build/driverTest/` 取包，将校验参数改为 `--codex`。这组测试使用合成身份，不启用 `-PphoneArm64`，禁止在本人使用的安装上运行。

沿用上面核对过的 `$serial` 和 `$runner`，可单独运行无工具的套餐对话检查。使用中文界面、无安全锁的 x86_64 测试模拟器，不得有已保存的登录、API Key、对话或待处理请求。

```powershell
adb -s $serial shell am instrument -w -e exercise preview-foreground $runner
```

`preview-foreground` 用合成身份和内存 HTTPS，模拟对话面板暂停与恢复，检查断开、保留登录且不自动重发。再发起一次前台请求，检查无工具、预览未自动应用、编辑器内容未改变。此项未实际切换系统前后台，不能代替真机生命周期验证。另可用 `preview` 核对前台传输、历史与断流恢复。API 连接的前后台检查使用独立的 `providers` 用例。

`login-stop` 拦截浏览器启动，检查披露和取消，不完成 OAuth。`driver-ui-plan` 在测试进程中拦截 HTTP(S)，只在内存提供合成身份、模型目录和响应。验证自动选模、发送、停止和响应分类。Claude 和 Gemini 用例核对 ADK、Koog 的发送路径，并检查 Codex 选项明确不可用。见[驱动能力矩阵](AGENT-DRIVERS.md)。

`driver-codex` 使用同一真实上游及合成 Responses，直接走 StudioOperator 和业务执行器。中途切工程时，Codex 拒绝旧调用并结束，另外两个驱动继续检查新工程。

Windows 端另用官方 [0.180.0 win32-x64 npm 包](https://registry.npmjs.org/@openai/codex/-/codex-0.180.0-win32-x64.tgz)，本次校验 registry integrity、Authenticode 的 OpenAI OpCo, LLC 签名和脚本内固定 SHA-256。按照[升级短测](AI-UPGRADE.md#升级短测)设置 `STUDIO_TEST_JARS` 后，运行 `python -B tools/codex_android/test_stdio.py <已核验的 codex.exe 路径>`。命令行程序用 `app-server --listen stdio://`，Android 使用隔离 UID 的 JNI 入口。普通工具用例核对合成请求、内存工程读写和用量。另见[传输复测](CODEX-RESPONSES.md#复测)。测试脚本的超时只用于判定回归挂起。

## 如何判断结果

[DriverChecks.java](../app/src/androidTest/java/dev/vklab/lab/DriverChecks.java) 只进入测试 APK。它在 `AgentProvider` 上提供合成 Responses 流，通过 `ChatGptResponses.parse` 或 `CodexResponses.forward` 处理终止事件与用量。工具请求由所选上游驱动自行调度。调用和回执经过 `StudioOperator.Session`、`TaskActions`、`ToolMenu` 和当前工作区的业务校验。测试使用独立的任务级合成 Grant，不改用户的审批设置，不代替用户批准。

| 场景 | 核对内容 |
| --- | --- |
| `driver-licenses` | 在关于页离线打开许可、署名和源码说明，核对筛选和分页。 |
| `driver-picker` | 打开真实驱动菜单，核对 Codex 选择状态和 Koog 弃用标记。切换 ADK 与 Koog，经过纯对话再返回，复核历史显示、两张附件、草稿和模型选择，最后恢复原驱动。测试临时历史只在内存中传给 ChatFeed 和原 Chat 传输接口，检查模型收到的消息、图片顺序和本地回执隔离。 |
| `driver-compact-codex` | 用放大的合成用量触发上游压缩。只有摘要请求可以使用空目录。验证历史替换及原始工具目录恢复。 |
| `driver-codex`、`driver-koog`、`driver-adk` | 对同一空白 C++ 工程依次读、写、读、改、读、强制重编并运行。输出必须含 `AGENT-42` 且退出码为 0。核对两张选定图片、每轮调用 ID、不透明延续字段、七次合成请求、六次工具调用、合成用量、草稿和撤销。 |
| 同一任务访问 A 与 B | 在 B 操作期间用编辑器手改未保存内容。通过工具打开 A 并按顺序获取两张 PNG，解码核对绿色、黄色像素并读取 A 的源码。返回 B 后，旧编辑应被拒绝，须读回最新文本后再执行替换。复查两份存档未改，撤销保留手改。 |
| 中止和越权 | 拒绝审批字段和伪造的审批按钮目标。手动模式等待试跑确认并取消。让迟到的修改分别遭遇停止、合成账号失效和手动切换到 C，检查无迟发写入、运行中驱动按钮不可用，以及切换工程后由 ADK、Koog 先用 `state` 重新核对。Codex 则停止。额外核对 Codex 遇到补充输入、断流、迟到的错误、非目录工具、漏图、调序、换图或错误图片归属时拒绝继续。 |
| `driver-render-codex`、`driver-render-koog`、`driver-render-adk` | 让驱动对普通 Vulkan 三角形工程执行 `run`，在下一轮请求解码工具返回的 PNG，比较中心和边角像素。结果包含运行 ID、尺寸和像素。应用帧保存在实验包的 `files/driver-frame-<驱动名大写>.png`。 |

`compileMs` 来自主机应用内的构建报告，`elapsedMs` 从任务开始计至控制台回执完成。`requestBytes` 是合成模型请求体的 UTF-8 总字节数。合成 token 仅用于检查计数，不能推算实际费用。某个 checkpoint 成功不代表后续检查通过。缺少最终 PASS 或最终状态码为 0 时按失败记录。

这些测试只覆盖应用内编辑、执行、协议和生命周期，不证明已接入真实供应商、持久历史跨账号恢复、系统授权、外部 MCP 配对或实体头显效果。XR 与 Spatial 另行记录。对已核对的模拟器，可将上述 exercise 参数换成 `xr-sdk` 和 `spatial-sdk` 检查头文件和链接。只有存在对应运行时才测试 [OpenXR 眼图](RUNTIME-FILES.md#授权与验证) 的 `runtime-xr` 或 [PICO 容器](PICO-SPATIAL.md#真机和普通-android-模拟器检查) 的 `spatial-single` 等项目，遇到系统授权界面须交还本人。

## Android TLS 夹具

可在以上已核实的空白 lab30 模拟器上额外执行。只为测试 APK 生成一天有效的回环测试证书，不需要系统安装证书。以下命令使用前述 `$serial` 和 `$runner`。测试不改应用或设备默认信任。只向本机 127.0.0.1 的临时端口发出空白 GET，断言不受信证书和错误主机名均不能发送 HTTP 数据。

```powershell
$ErrorActionPreference='Stop';$fixtures=New-Item -ItemType Directory -Path "build/tls-$([Guid]::NewGuid().ToString('N'))"
foreach ($name in 'match','wrong'){
    $ip=if ($name -eq 'match'){'127.0.0.1'}else{'127.0.0.2'}
    & "$env:JAVA_HOME/bin/keytool.exe" "-J-Dkeystore.pkcs12.legacy" -genkeypair -alias loopback -keyalg RSA -keysize 2048 -dname "CN=fixture.invalid" -ext "SAN=IP:$ip" -validity 1 -storetype PKCS12 -storepass fixture-only -keystore "$($fixtures.FullName)/$name.p12"
    if($LASTEXITCODE){throw 'fixture'}
}
.\gradlew.bat --offline -PdriverTest "-PstudioMediaFixtures=$($fixtures.FullName)" :app:assembleDebugAndroidTest
adb -s $serial install -r -t app/build/driverTest/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s $serial shell am instrument -w -e exercise driver-tls $runner
adb -s $serial uninstall dev.vklab.lab.drivers.lab30.test
```

测试夹具不得进入交付 APK，最终产物检查会拒绝测试类和 p12 文件。

## 0.19.0 本地回归

独立测试包在 x86_64 Android API 36 模拟器通过 20 项检查，在 x86_64 Android XR API 34 模拟器通过同一组及 xr-sdk、runtime-xr 共 22 项。包含旧测试包覆盖升级后检查选择和历史。两台的安装文件均与本地测试包哈希一致。只用合成模型数据，账号和 API 设置通过不联网的测试进程核对。

- 三个上游驱动分别从空白 C++ 工程编辑、读回、编译和执行。每次 7 请求、6 工具，标准输出 `AGENT-42`，退出码 0。分别验证应用 Vulkan 帧，普通模拟器 1080×644，XR 792×1192，三者中心像素均为 `ff778bc0`。XR 另核对双眼输出和帧变化。
- 验证未授权拒绝、工程切换和手改冲突、两图来源、停止、撤权、TLS 正反例、合成自动选模、20 次工具调用的长任务、手动继续。执行保存、还原、撤销、重做并读回多文件内容。Claude 和 Gemini 各用 ADK 和 Koog 分别通过 2 请求、1 工具的实际菜单测试。
- 未用真实模型账号、ARM、16 KiB 运行环境、PICO 设备或实体头显复测。个人标准包名的 APK 只做静态检查。测试插件只装入独立包，复测后已移除。
