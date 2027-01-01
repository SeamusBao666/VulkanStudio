# Android 可选运行组件

个人 ARM64 构建在编辑器之外单独安装一个 APK。本目录只包含传输、进程生命周期和暂存文件。上游 Codex 负责模型回合、工具调度与会话记录。账户、模型、前台授权、原子操作、撤销和可见历史留在编辑器。

## 本机生成与检查

使用 Python 3.11+、JDK 17+、Android SDK 36、build-tools 36.0.0 和 NDK 27.2.12479018。设置 JAVA_HOME、ANDROID_HOME。离线输入为 Termux aarch64 的 codex 0.180.0 归档和 openssl 1:4.1.1 归档，分别命名为 `codex.deb` 和 `openssl.deb`。只解出脚本固定的普通文件，校验两份归档、四个原生文件及授权文本的 SHA-256，不运行包内安装脚本。未将可执行代码放入应用可写目录。

此实验分支只允许私有签名 QA 宿主与 v9 测试组件。构建前核对上游归档，在签名前仅替换固定主程序只读数据中的同级资源名，使原厂 stdio 能找到安装目录里的 `libcodexmodehost0.so`。主程序前后摘要、辅助程序及其余代码段有独立核对。该方式仅用于定位，随包第三方许可仍需补齐，禁止作为发行包。需要现成的 QA 测试签名和新的输出文件名。

```powershell
python -B tools/cli_runtime/pack.py --input $inputs --out "$output/runtime-test.apk" --version 9 --host dev.vklab.lab.cliproof --debug-keystore $testKeystore
```

管道编解码的离线回归可以使用 JDK 单独执行。`WireCheck.java` 不打进 APK。测试涵盖超过 1 MiB 的源文件快照、目录和文件名、越界、重复、损坏输入及预算限制。它不验证实际 Binder 或 Android 进程行为。

```powershell
$classes = New-Item -Type Directory -Force "$output/wire"
$jar = "$env:ANDROID_HOME/platforms/android-36/android.jar"
& "$env:JAVA_HOME/bin/javac.exe" --release 17 -encoding UTF-8 -cp $jar -d $classes.FullName app/src/main/java/dev/vklab/lab/RuntimePeer.java tools/cli_runtime/WireCheck.java
if ($LASTEXITCODE) { throw 'javac' }
& "$env:JAVA_HOME/bin/java.exe" -cp "$($classes.FullName);$jar" dev.vklab.lab.WireCheck
if ($LASTEXITCODE) { throw 'wire' }
```

## 运行接口 v3

- 宿主声明对 `${applicationId}.runtime` 的可见性及其 `.BIND` 权限，使用 `RuntimePeer.intent` 从前台发起明确的 Activity 请求。组件核对调用方包与签名，仅返回此连接的 Binder。宿主确认声明权限的包、signature 级别、协议版本、签名和独立 UID。每笔调用都重新核对宿主 UID、唯一包名、签名权限和本次 owner。
- `START` 接收作用域标识、短期票据、本机端口和专用模型目录选择，传递两个 stdio 文件描述符和一条工程文件管道。组件从系统安装的只读 nativeLibraryDir 启动 app-server。响应包含 cwd 与本地状态的存在性。宿主仍需复核账号、工程指纹、线程 ID、环境根和实时 MCP。仅匹配 scope 不能授予操作权限。
- `SNAPSHOT` 返回暂存工作区的文本。`REPLACE` 收到期望文件和目标文件，先读回比对，再在同一文件系统切换暂存目录。前后不符就停止。快照通过长度前缀的 UTF-8 文件流传输，拒绝非法路径、无效编码、空字节、重复项和多余数据。私有文档、二进制资产及用户 Skill 留在宿主。组件提供 `vf-project` 作为内置工作区 Skill。永久发布、冲突、撤销与去重留在宿主。
- `KEEP` 是完成时的最后一笔同步调用。仅当前签名宿主可确认。组件等待下属进程退出、核实占用标记已消失，随后删除暂存工程，只把会话记录和状态数据库移动到当前随机标识对应的留存目录。成功后宿主才可保存恢复信息。关闭历史、任务取消或未收到 `KEEP` 时，回收后移除当前工作区和会话。异常终止时未能安全清理的暂存目录会在下次确认可启动后处理，不能直接恢复。宿主和组件均要求协议 v3。
- `CLOSE`、Binder 死亡或管道关闭都会中止本次连接。监督进程通过 `PR_SET_CHILD_SUBREAPER` 收养脱离原进程组的后代，只有 `waitid` 确认为自己未回收的直接子进程时才可终止。设备未提供子进程列表时，只将可见的数字目录名作为 waitid 候选，不打开其他进程文件。无法确认退出时等待内核 `ECHILD`。若监督进程本身被异常杀死，未完成标记会阻止新任务。可由本人在系统设置中强行停止该组件后重新打开，宿主会在启动前读取系统 `FLAG_STOPPED`，也支持设备重启后的新开机序号。

每次启动只可恢复同一作用域下已确认的记录，重新导出宿主当前快照，重新生成配置。不同账号、工程或会话需要新作用域。原生命令与 CLI 使用同一组件 UID，工作目录和环境变量过滤不能提供独立安全域。组件具有 INTERNET 权限，宿主的真实凭据不得进入组件。仍须使用原厂审批并在宿主核验所有高权限操作。挂起、系统冻结、断电、异常终止和前后台行为应在目标机型复测。

组件包内 `assets/runtime/MANIFEST.json` 记录 ABI 文件摘要、构建来源与工具能力。基础 Shell 使用 `/system/bin/sh`，依赖系统现有命令，QA 组件附带 Code Mode 辅助程序，Git 和 rg 尚未随组件提供。扩展时按 ABI、版本、摘要和依赖闭包去重，校验 SONAME、许可证和系统可执行路径。新的 CLI 可复用签名入口、生命周期与工作区接口，使用各自的原厂协议。不同供应商不能借此共享凭据。终端界面、PTY 和扩展运行时不在本目录内。

APK 含来自社区归档的 LICENSE、NOTICE 和 Apache-2.0 正文。配方固定在 [Termux 提交](https://github.com/termux/termux-packages/tree/a388fb4a9aa7c97e8cdef802f4ef769503266aa8/packages/codex)。这些材料只用于审查，正式分发前仍须复核二进制来源、静态依赖以及对应的授权和声明要求。


## 个人版构建与真机回归

宿主有两种身份。-PcliProduct 使用个人包名，不包含 JNI 引擎。再加 -PcliProof 就生成隔离 QA 包名、测试窗和单独的数据空间。两种身份的运行组件互不兼容。预先按个人版构建说明准备本地 4B 和编译器输入。构建生成的未签名 APK 应由有权使用对应包名的签名流程处理。正式证书不用于测试包。

```powershell
$flags = @('-PphoneArm64','-PlocalCodex','-Plocal4b','-PcliProduct')
.\gradlew.bat @flags -PcliProof :app:assembleDebug :app:assembleDebugAndroidTest
$probe = @('tools/cli_runtime/device.py','--serial',$serial,'--runtime',"$output/runtime-test.apk",'--log',"$output/device")
python -B @probe install absent pair sizes
python -B @probe astra-mode-surface astra-mode-wait astra-mode-child-read astra-mode-mcp astra-mode-resume
python -B @probe astra-mode-mismatch astra-mode-no-proof astra-mode-edit astra-native siwc-native
python -B @probe remove absent clean
```

在一个空闲 ARM64 设备上串行运行。初装需要没有同名 QA 包。脚本记录三个 APK 的 SHA-256，并在更新及卸载前重新检查已安装版本。refresh 只更新宿主和测试包，pair 只安装或更新运行组件。参数 screen 单独测试待机和唤醒，须在已获许可的空闲测试设备上执行，遇到系统锁屏由本人处理。Android 报告严重发热时停止测试，等待设备正常降温后再继续。sizes 通过单独测试入口取得应用字节数。记录的 df 峰值为分区全局采样，含系统噪声。

除显式启动的云验证外，模型事件来自合成夹具。实际启动的引擎、签名校验、工具、文件、界面、编译器、会话与 Android 生命周期均使用设备实现。工具请求需要人工许可时停止并记录，不替用户批准。child 和 returned 分别表示已收到子任务请求、结果已交还父线程。图片上传只核对字节。write 运行前核对固定示例，并从控制台返回代码页再撤销和重做。

## ChatGPT 订阅的离线回归

`astra-mode-*` 在 QA 中使用合成回复逐项固定脚本。嵌套 MCP 还要求独立预置的一笔操作，并核对当前线程与回合中真实启动事件、工具及完整参数。HTTP 早到最多等 500 毫秒，未匹配则拒绝。编辑遇到人工确认即停止并核对零改动。普通 `astra-native` 仍须拒绝自由脚本。上游嵌套事件未提供父调用身份，不能把该实验推及任意模型输出。

`astra-mode-child` 只验证消息往返。`astra-mode-child-read` 为临时头文件生成随机值，检查父子提示中不含答案，再验证子线程脚本、文件读取回执以及父线程收到的原值。仅 `childFileReceipt`、`childReturned` 及 `childWaitReceipt` 同时成立才算通过。

运行 `python -B tools/codex_android/test_transport.py --cli-plan-only` 验证合成事件、账户变化、调用身份、延迟发现和回执。设备回归沿用上面的独立 QA 包、空测试账号和已签名组件，使用发送按钮。以下场景均拦截模型目录与回复，不验证实际订阅权益。

| 构建 | device.py 场景 | 预期 |
|---|---|---|
| 原生 QA | `astra-native` | 未设置受控脚本时仍停止并显示 `CX-SSE-116`，不改模型或自动重发 |
| 原生 QA | `siwc-native`、`siwc-review` | 验证原厂搜索返回的当前 VicoFun MCP 声明、只读查询回执，以及需要人工确认时停止 |
| 仅限兼容验证 | `astra`、`astra-explicit` | 有无默认命名空间都应产生一次已授权的工程读取和一份回执 |
| 仅限兼容验证 | `astra-wrong`、`astra-duplicate`、`astra-foreign`、`astra-exec` | 错类型、重复调用、跨组和未声明工具均须拒绝，执行数为零 |

在 `-PcliProof` 构建上显式增加 `-PcliStudioProbe` 才能生成临时兼容验证包。此开关仅针对 0.180.0 内置目录明确标记为 `code_mode_only` 的订阅模型，在创建会话前选择原厂 `isolatedDynamicTools`。会话临时、原生工作区为空，工程操作沿用编辑器授权。该模式不提供原生 Shell、Skill、子 Agent、MCP 和持久恢复。其他模型及普通构建保留原生路径。升级引擎时重新核对目录与辅助程序的启动能力。

## 厂商与数据范围

OpenAI API、ChatGPT 订阅和 DeepSeek 使用宿主内已有账户设置及厂商连接。只有经签名核验的宿主可选择 DeepSeek V4 Pro 的文本目录，参数取自[厂商配置说明](https://api-docs.deepseek.com/quick_start/agent_integrations/codex/)。专用配置和 MCP 每次启动重新建立，不写电脑配置，不启用 Web、Computer Use、Alpha Search。普通 ADK 提供方不受此开关影响。Flash 的 Code Mode 依赖和 GLM Coding Plan 权益未纳入此版本。

cloud.ps1 仅供获授权的专用 Windows QA 账户使用。PowerShell 7 默认只传假值。使用 -Serial 与 -Receipt 指定受控真机和本轮 installed.json。显式 -ProtectedInput 才会从同一用户的临时 DPAPI 文件读入一次性凭据，逐包确认已安装摘要，使用本次测试进程生成的 RSA 公钥加密后传入内存。测试代码限定官方 DeepSeek Responses，拒绝重定向，最多两个请求，不记明文、不写登录存储。请勿向脚本传明文或把交接文件置于仓库。完成后按授权清除交接文件、移除临时应用并撤销一次性密钥。
