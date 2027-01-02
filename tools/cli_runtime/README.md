# Android 可选运行组件

个人 ARM64 主包内置 ADK。Codex CLI 和 DeepSeek Harness 各自以独立 UID 安装。检索工具包含在 Codex Runtime 内。见[个人版交付与回收](PERSONAL.md)。以下说明针对 Codex Runtime。上游 Codex 负责模型回合、工具调度与会话记录。账户、模型、前台授权、原子操作、撤销和可见历史留在编辑器。

## 本机生成与检查

使用 Python 3.11+、JDK 17+、Android SDK 36、build-tools 36.0.0 和 NDK 27.2.12479018。设置 JAVA_HOME、ANDROID_HOME。离线输入为 Termux aarch64 的 codex 0.180.0 归档和 openssl 1:4.1.1 归档，分别命名为 `codex.deb` 和 `openssl.deb`。还需准备[检索工具输入](TOOLS.md)。只解出脚本固定的普通文件，校验两份归档、四个原生文件及授权文本的 SHA-256，不运行包内安装脚本。未将可执行代码放入应用可写目录。

从组件 10 开始，打包入口要求源码产物、独立复核的构建清单及声明包摘要。独立 QA 包使用专用测试签名，个人预览模式只生成未签名的指定包名。宿主拒绝 9 及更早组件。历史 v9 曾直接试改主程序同级资源名，仅作为设备行为对照，不再生成。固定 [Codex 0.180.0](https://github.com/openai/codex/tree/rust-v0.180.0) 和 Termux 补丁后，`android-apk-helper.patch` 仅对 Android 将安装目录内的同级 helper 名设为 `libcodexmodehost0.so`。原厂 stdio 和资源定位顺序不变。

`source_cli.py` 是离线重建配方。它要求已有原生 Linux x86_64 构建机、Python 3.12+、固定 Rust 1.99.1 与 Android ARM64 标准库、NDK r27c、审阅过的 archives 和 cargo 缓存。以上只用于构建。Android 端使用 Bionic。先验证目标依赖图、编译和链接输出、许可材料以及同版本 helper 的互通性，再由独立审核人锁定 provenance.json 的 SHA-256。缺少这些输入时应停止，不用旧二进制冒充重建结果。

```sh
python3 -B tools/cli_runtime/source_cli.py "$out" --cache "$cache" --audit "$audit" --jobs 8
```

```powershell
$packageArgs = @('--input',$inputs,'--source',$sourceOut,'--reviewed-provenance-sha256',$reviewedSha,
    '--notices',$noticesZip,'--reviewed-notices-sha256',$noticesSha,'--tools-cache',$searchInputs,'--version','15')
python -B tools/cli_runtime/pack.py @packageArgs --out "$output/runtime-test.apk" --host dev.vklab.lab.cliproof --debug-keystore $testKeystore
python -B tools/cli_runtime/pack.py @packageArgs --out "$output/runtime-unsigned.apk" --host dev.vklab.lab --personal-preview
```

输出与审计目录是同一父目录下的新路径。设置 CODEX_RUST_HOME、ANDROID_NDK_HOME，固定原生工具链绝对路径和工作目录。构建只读入校验过的上游归档，Cargo 使用本轮缓存且以 frozen 模式编译。缓存缺失时先在隔离目录对固定锁文件运行 cargo tree 和 cargo metadata，核对锁及归档后再离线编译。目标依赖树不等于最终链接结果。复核 metadata.json、cargo.jsonl、link.map 和 why.tsv，再核对实际目标段、标准库及工具链。完整链接材料保留在私有审计区，不能写入 APK。更改构建路径可能改变原生字符串和二进制摘要。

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

- 宿主声明对 `${applicationId}.runtime` 的可见性及其 `.BIND` 权限，仅在用户从前台发起任务时申请连接。组件核对调用方包与签名，每轮返回独立的 Binder。宿主确认声明权限的包、signature 级别、协议版本、签名和独立 UID。每笔调用都重新核对宿主 UID、唯一包名、签名权限和本次 owner。
- 宿主 74 起的基础协议要求组件 11 或更新版。组件 12 增加独立的 Flash 目录。旧组件在启动前拒绝新目录参数。宿主在任务期间绑定同进程、同一签名权限保护的 `RuntimeLease`，让 Android 在长推理或等待决定期间识别依赖。该服务不接收命令，不创建工作区，不提供后台启动入口。任务关闭或连接断开时解除绑定。
- 宿主 77 和组件 13 起，前台发送优先直绑。系统缓存的服务 Binder 只负责签发新端点，不复用工作区或 owner。组件 11、12，系统标记已停止，或直绑被拒绝、3 秒未连接时，宿主复核任务和前台状态后走原可见入口。仅在取得端点之前允许回退，身份校验失败、取消或已经开始的任务不会重放。直绑不能声明系统已强停。出现 CX-BIND-009 时通过系统应用信息强行停止运行组件，再从宿主打开，无须清除数据。
- `START` 接收作用域标识、短期票据、本机端口和专用模型目录选择，传递两个 stdio 文件描述符和一条工程文件管道。组件从系统安装的只读 nativeLibraryDir 启动 app-server。响应包含 cwd 与本地状态的存在性。宿主仍需复核账号、工程指纹、线程 ID、环境根和实时 MCP。仅匹配 scope 不能授予操作权限。
- `SNAPSHOT` 返回暂存工作区的文本。`REPLACE` 收到期望文件和目标文件，先读回比对，再在同一文件系统切换暂存目录。前后不符就停止。快照通过长度前缀的 UTF-8 文件流传输，拒绝非法路径、无效编码、空字节、重复项和多余数据。私有文档、二进制资产及用户 Skill 留在宿主。组件提供 `vf-project` 作为内置工作区 Skill。永久发布、冲突、撤销与去重留在宿主。
- `KEEP` 是完成时的最后一笔同步调用。仅当前签名宿主可确认。组件等待下属进程退出、核实占用标记已消失，随后删除暂存工程，只把会话记录和状态数据库移动到当前随机标识对应的留存目录。成功后宿主才可保存恢复信息。关闭历史、任务取消或未收到 `KEEP` 时，回收后移除当前工作区和会话。异常终止时未能安全清理的暂存目录会在下次确认可启动后处理，不能直接恢复。宿主和组件均要求协议 v3。
- `CLOSE`、Binder 死亡或管道关闭都会中止本次连接。监督进程通过 `PR_SET_CHILD_SUBREAPER` 收养脱离原进程组的后代，只有 `waitid` 确认为自己未回收的直接子进程时才可终止。设备未提供子进程列表时，只将可见的数字目录名作为 waitid 候选，不打开其他进程文件。无法确认退出时等待内核 `ECHILD`。若监督进程本身被异常杀死，未完成标记会阻止新任务。可由本人在系统设置中强行停止该组件后重新打开，宿主会在启动前读取系统 `FLAG_STOPPED`，也支持设备重启后的新开机序号。

同一账号的可见对话可以跨本地工程延续。CLI 每批操作只镜像一份已授权的工程文本，工具执行前再次核对工程标识与修订。本人切换工程时先读 `state`，在途旧操作返回错误，不会转到新工程。Agent 用 `workspace(op=open)` 或 `workspace(op=new)` 切换时自动同步，读取返回状态后再发起下一次调用。写入冲突不覆盖草稿，旧回执不授权新目标。

原生线程只在未切换工程且账号、会话、模型、工具范围、授权方式和快照仍匹配时恢复。每次启动都从宿主导出当前快照并重新配置 MCP。原生命令与 CLI 使用同一组件 UID，工作目录和环境变量过滤不能提供独立安全域。组件具有 INTERNET 权限，宿主的真实凭据不得进入组件。仍须使用原厂审批并在宿主核验所有高权限操作。挂起、系统冻结、断电、异常终止和前后台行为应在目标机型复测。

组件包内 `assets/runtime/MANIFEST.json` 记录 ABI 文件摘要、构建来源与工具能力。基础 Shell 使用 `/system/bin/sh`，依赖系统现有命令，QA 组件附带 Code Mode 辅助程序，Git 复用工程事务。组件 15 已包含 [rg 与 PCRE2](TOOLS.md)。扩展时按 ABI、版本、摘要和依赖闭包去重，校验 SONAME、许可证和系统可执行路径。新的 CLI 可复用签名入口、生命周期与工作区接口，使用各自的原厂协议。不同供应商不能借此共享凭据。终端界面、PTY 和扩展运行时不在本目录内。

APK 在 `assets/runtime/` 保留原版 LICENSE、NOTICE、修改说明、Apache-2.0 正文及 `runtime-notices.zip`。后者包含声明索引、组件和工具链条款及所需对应源码。可在宿主许可页搜索文本，或打开 APK 提取这个 ZIP 再按 README.txt 找到相应源文件。配方固定在 [Termux 提交](https://github.com/termux/termux-packages/tree/a388fb4a9aa7c97e8cdef802f4ef769503266aa8/packages/codex)。这些材料只用于审查，正式分发前仍须复核二进制来源、静态依赖以及对应的授权和声明要求。


## 个人版构建与真机回归

宿主有两种身份。-PcliProduct 使用个人包名，不包含 JNI 引擎。再加 -PcliProof 就生成隔离 QA 包名、测试窗和单独的数据空间。两种身份的运行组件互不兼容。预先按个人版构建说明准备本地 4B 和编译器输入。构建生成的未签名 APK 应由有权使用对应包名的签名流程处理。正式证书不用于测试包。

```powershell
$flags = @('-PphoneArm64','-PlocalCodex','-Plocal4b','-PcliProduct')
.\gradlew.bat @flags -PcliProof :app:assembleDebug :app:assembleDebugAndroidTest
$probe = @('tools/cli_runtime/device.py','--serial',$serial,'--runtime',"$output/runtime-test.apk",'--log',"$output/device")
python -B @probe install absent pair notices sizes
python -B @probe astra-mode-surface astra-mode-wait astra-mode-child-read astra-mode-mcp astra-mode-resume
python -B @probe astra-native astra-mode-multi astra-mode-no-proof astra-mode-edit siwc-native siwc-review
python -B @probe astra-mode-image astra-mode-write astra-mode-break recover
python -B @probe astra-decision-allow astra-decision-hold astra-decision-deny astra-decision-cancel astra-decision-stale astra-decision-recreate
python -B @probe astra-mode-edit-run astra-mode-edit-boundary astra-stream-native astra-stream-fast astra-stream-slow deepseek-delay
python -B @probe astra-stream-eof astra-stream-blank astra-stream-empty astra-stream-reasoning astra-stream-extra astra-stream-stop astra-stream-timeout
python -B @probe native draft resume steer shell cancel
python -B @probe remove absent clean
```

在一个空闲 ARM64 设备上串行运行。初装需要没有同名 QA 包。脚本记录三个 APK 的 SHA-256，并在更新及卸载前重新检查已安装版本。refresh 只更新宿主和测试包，pair 只安装或更新运行组件。参数 screen 单独测试待机和唤醒，须在已获许可的空闲测试设备上执行，遇到系统锁屏由本人处理。Android 报告严重发热时停止测试，等待设备正常降温后再继续。sizes 通过单独测试入口取得应用字节数。记录的 df 峰值为分区全局采样，含系统噪声。

除显式启动的云验证外，模型事件来自合成夹具。实际启动的引擎、签名校验、工具、文件、界面、编译器、会话与 Android 生命周期均使用设备实现。只有 astra-decision 系列在无账号、合成模型和固定临时工程中操作专属 QA 确认框。其余场景遇人工确认时停止并记录。child 和 returned 分别表示已收到子任务请求、结果已交还父线程。图片上传只核对字节。write 运行前核对固定示例，并从控制台返回代码页再撤销和重做。

## ChatGPT 订阅的离线回归

使用 `python -B tools/codex_android/test_transport.py` 回放合成响应。用 `python -B tools/codex_android/test_stdio.py --frames-only` 核对请求 ID 类型、重复请求及错误线程、服务或表单的拒绝。设备用例走现有模型选择和发送入口，拦截服务端响应。CLI、V8、MCP 服务、编辑器与编译运行均为本机代码。真实账户权益、服务端工具行为和识图效果需要单独验收。

| 场景 | 必查内容 |
|---|---|
| astra-native、astra-mode-wait | 普通发送经原厂 exec 计算，异步执行由 wait 回收结果 |
| astra-mode-child-read | 每次生成未知随机值。子线程实际读头文件，父线程收到相同结果。新建 provider 后原线程续聊，无工具重放 |
| astra-mode-mcp、astra-mode-multi | 实际查询临时工程。任意脚本内可多次调用，跨 yield 仍须逐项核验 |
| astra-mode-no-proof、astra-mode-edit | 缺少身份时报 CX-SSE-112。自动模式替换已授权工程中的唯一匹配，核对一次写入、撤销与重做 |
| astra-mode-edit-run、astra-mode-edit-boundary | 明确要求试跑时核对控制台输出。仅要求测试时，相同的复合操作须先确认且不得提前修改 |
| astra-mode-workspace-run | 同一原厂脚本依次列出工作区内容、编辑、试跑。自动模式对获准操作不弹窗，检查控制台 `VF_RUN_7` 和最终答复 |
| astra-decision-* | 手动模式核对允许、延后允许、拒绝、撤销、过期和窗口重建。`astra-decision-run` 只在编辑器确认一次。原厂审批另核对原类型 ID、resolved、实际工具回执、正文与转次结束 |
| projects、visit | Agent 修改并运行 A，新建 B 后写入并运行，再打开 A 核对。本人切换时拒绝旧编辑，读取 `state` 后修改并运行 B，核实 A 未变 |
| astra-stream-*、deepseek-delay | 流式进度、推理与空白、超时、用户中止、Code Mode 回执和第二次模型请求延迟。模型用量为固定回放值 |
| siwc-native、siwc-review | 延迟发现后直接调用 MCP，核对自动模式下查询与授权工程读取均只有一份回执 |
| astra-mode-write、astra-mode-break、recover | 原生命令写入、真实编译运行与撤销重做。仅在一次发布且后续合成请求挂起时中止 QA 宿主，新进程复核草稿及无重交 |
| astra-mode-resume、astra-mode-image | 核对原线程、作用域、根路径、第二次真实 MCP 回执及原始 PNG 字节 |

内部 `vf` MCP 使用本次任务的本机地址和短期票据，不需要开启外部 MCP。Codex 0.180.0 的 `thread/start` 和 `thread/resume` 使用 `approvalPolicy=on-request` 和 `sandbox=workspace-write`，核对返回的审核者为 `user`、工作区策略禁网。`turn/start` 不覆盖 `sandboxPolicy`。这些设置不提供 Android UID 隔离。

CLI 不为工具名或整组设置免审。签名 vf 组件的一次具体调用仅在当前线程、回合、唯一活动项和完整参数一致时交给编辑器。编辑器先解组并校验，再将终端命令、同名存档及组合操作还原为实际目标，复用 ADK 和外置 MCP 的原子策略。实际调用消费一次凭据，并复核任务、权限、工程修订及网页绑定。原厂明确要求本人输入的请求、原生 Shell 和其他服务独立核对。切换审批方式后旧授权失效。

原厂请求按线程、转次及原始请求 ID 应答。整数 ID 与同文字符串分别匹配，重复请求不重新执行。`serverRequest/resolved` 只表示审批请求已关闭，工具完成、写入和转次结果须单独核对。

签名组件上报的真实 `item/started` 与新鲜 SSE 调用共同建立关联。直接调用还须匹配原始参数与 call ID。嵌套调用用 `_meta.itemId` 找到对应 exec，并以独立的 `callId` 核验当前线程、回合、窗口、会话、名称和完整参数。HTTP 先到最多等待 500 ms，迟到、重放、缺失或有歧义的调用不执行。关联不授予操作权限。原厂审批和现有编辑器权限继续生效。已完成的子消息只在作用域、工程、线程及组件留存均匹配时按摘要恢复。

## 个人版更新

个人版沿用宿主的“检查更新”入口。安装或更新运行组件前，按实际版本核对宿主和运行组件的兼容顺序。详见[工具清单与更新兼容性](TOOLS.md)。

## 厂商与数据范围

OpenAI API、ChatGPT 订阅、DeepSeek 和智谱标准 API 沿用宿主的账号与连接。智谱普通 API 走 https://open.bigmodel.cn/api/v1/responses，按标准 API Key 的实际权益计费，不代用 Coding Plan。未核实智谱动态目录。解锁后提供默认 `glm-4.7-flash`、两个免费预设和手选自定义 ID。QA80 用户手机的 4.7 Flash 已取得工程工具结果。一次 HTTP 429 不能推断欠费或协议不兼容。其他厂商登录或配置 Key 后读取对应目录，手动刷新只查目录，不试发模型请求。初次默认按厂商明确推荐、默认或排名解析，缺少这些信息时取原始列表第一项作为应用兜底。底栏显示已解析型号，未解析时不虚构名称。打开选择器再关闭不改变默认状态，手选后可主动恢复默认。

切换 Agent 或刷新目录保留已解析的型号和推理强度，型号失效或不兼容时提示本人选择，不能自动转向其他价格档。记住登录时只保存按账号隔离的选择摘要与默认状态，目录中找不到原选择须重新确认。临时登录不持久保存型号。

- DeepSeek 的 V4 Pro 文本目录和 Flash Code Mode 目录依据[厂商说明](https://api-docs.deepseek.com/quick_start/agent_integrations/codex/)。Flash 的原厂 Code Mode 工具调用及最终答复已验证，要求同签 v12 或更高组件。v11 缺少 Flash 运行配置时提示升级或由本人选择其他型号。真实识图仍需单独验收。ADK 沿用原有能力。每次启动重建 MCP 和专用配置，不改桌面配置，不开启额外搜索、浏览器或 Node。
- 已接入 Responses 的 API 的其他合规型号可由本人显式试用。按所选账号核对工具、协议、输入和推理强度。保留厂商顺序。整条路由不可用时标明当前 Agent 不支持。仅缺图片能力时保留文本编程入口，有图才提示用户选择视觉模型或自行移除图片。未声明图片能力时保留附件并阻止提交。目录不接受可选默认强度时省略该参数，本人指定的强度不会被改写。未知型号使用 CLI 通用目录，传递用户选择的原始 ID，不套用其他型号参数。若厂商明确要求当前没有匹配目录的 Code Mode 专用模式，先拒绝。单次失败、超时或取消不改变后续模型选择。订阅使用独立登录目录。
- [DeepSeek 模型元数据](https://api-docs.deepseek.com/api/list-models/) 中的 Anthropic Messages 工具更新字段不授予 Responses 能力。CLI 目录反映本地配置，不能证明远端账号权限。不得将图像生成解释为图像输入，或用模型名代替工具授权。

生命周期回归在全新配套安装先运行 `resume steer pauseon cancel`。同会话恢复应验证原线程，第二轮不增加 gate 计数。后续热启动应为零。检查任务中的服务绑定及任务结束后的解绑，后台任务关闭时另测 pauseoff。系统回收组件后，部分设备仍要求前台连接。

本地回归用 `device.py --flash-proof` 指向隔离的 QA 输出，在同一组 `--serial --runtime --log` 参数后指定 `install pair model-switch astra-model-label catalog-default catalog-pro catalog-flash trial-deepseek trial-openai flash projects visit astra-mode-workspace-run astra-decision-run clean`。目录测试只请求本机 app-server。trial 与 flash 使用本地合成回复和真实工具。可另外换回同签 v11 复测 model-switch 的确认与取消。保持正式安装与 QA 安装分离。

使用 `-PcliProof -PcliFlashProof` 指定独立 QA 输出目录。产品与 QA 通过同一份运行组件版本和厂商能力检查。运行 `model-switch astra-model-label partial trial-deepseek trial-openai deepseek astra-mode-edit-run astra-decision-allow astra-decision-deny astra-decision-stale astra-decision-cancel astra-stream-stop astra-mode-image pauseon pauseoff cancel write`。partial 检查 ADK 和 CLI 的取消保图、本人明确选择移除图片发送时提示模型、可恢复的工具错误和后续原厂工具回合。测试回复均为本机模拟。

cloud.ps1 仅供获授权的专用 Windows QA 账户使用。PowerShell 7 默认只传假值。使用 -Serial 与 -Receipt 指定受控真机和本轮 installed.json。同一专用测试构建可指定 -Flash 验证 Flash。显式 -ProtectedInput 才会从同一用户的临时 DPAPI 文件读入一次性凭据，逐包确认已安装摘要，使用本次测试进程生成的 RSA 公钥加密后传入内存。测试代码限定官方 DeepSeek Responses，拒绝重定向，最多两个请求，不记明文、不写登录存储。请勿向脚本传明文或把交接文件置于仓库。完成后按授权清除交接文件、移除临时应用并撤销一次性密钥。
