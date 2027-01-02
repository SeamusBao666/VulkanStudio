# 可选本地模型

在独立 ARM64 候选包打开 AI 面板，点内置厂商名称，选择「本地模型」。点模型或设置，下载指定权重，或从系统文件选择器导入。下载会连接 Hugging Face，推理只使用私有目录中的核验文件。下载中可隐藏进度、重新打开或取消，失败后重新发起会从头校验。未安装、校验失败、存储或内存不足时先解决相应问题。没有云端兜底。选择其他厂商须由用户操作。

仅支持 Qwen3.5-4B Q4_K_M 文本版。Agent 仅开放 ADK，已有驱动选择不会自行改变。Chat 复用现有消息编解码，不启用工具。首版不输入图像，不启用系统朗读，不加载视觉投影。模型调用由应用进程内的 llama.cpp CPU 完成。现有任务、前后台、审批、工程状态和原子操作仍由 VicoFun 管理，历史按模型指纹隔离。停止不会自动重发或回滚已完成的编辑，恢复后先检查工程。模型每个任务结束后释放，删除文件另需在模型设置中确认。

## 文件和依赖

- [Unsloth 固定量化](https://huggingface.co/unsloth/Qwen3.5-4B-GGUF/tree/e87f176479d0855a907a41277aca2f8ee7a09523) 的 `Qwen3.5-4B-Q4_K_M.gguf` 为 2,740,937,888 字节，SHA-256 为 `00fe7986ff5f6b463e62455821146049db6f9313603938a70800d1fb69ef11a4`。[Qwen 官方许可](https://huggingface.co/Qwen/Qwen3.5-4B/blob/851bf6e806efd8d0a36b00ddf55e13ccb7b8cd0a/LICENSE) 为 Apache-2.0。该许可快照并不证明量化时使用的精确基座提交。模型和凭据均不进入仓库。
- 流式复制或下载到同目录临时文件，校验后原子安装。需可用空间至少为文件大小加 128 MiB，约 2.88 GB。直接下载只存一份。从本机导入时保留外部原件和私有副本，合计约 5.48 GB。崩溃残留可从设置删除或重试清理。重启检查私有凭据和文件属性，不匹配时须重新核验。
- [llama.cpp v1.2.0 固定源码](https://github.com/ggml-org/llama.cpp/tree/7b923e60af99239b876f33c192b736623ab573cf) 由构建脚本校验，使用 NDK 27.2.12479018 和 CMake 3.22.1。应用要求 API 34 及以上。CPU 需要 ARM64、FP16、点积和 I8MM。正式兼容范围需逐机型检查。[许可和版权声明](notices/LocalLlama-NOTICES.txt) 随引擎打包，入口在模型设置。
- JNI 薄封装在进程内调用上游 `post_chat_completions`，不启动端口。4 线程，单槽，批量 96，单检查点，开启任务内前缀缓存，不转交媒体、文件地址或服务器扩展。模板关闭 thinking 和并行工具，单次最大生成 768 token。并非 Responses 协议，不为本地启用 Codex。升级上游时复查三处链接包装、模型模板、取消和阶段。上游提供同等 Android 加载、取消和阶段接口后可删除包装。
- 4K 提供 list、read、edit、build、log、run。请求附当前工程可读文本路径首页，list 和 read 可按 next 返回的 offset 续读。每页至多 10 条路径，按 320 字节预算分段，单个长路径保持完整。8K 增加 state、find、write、execution_status 和只读 samples（默认每页 512 字符，不开放切换工程）。模型读取日志时优先给出至多两条结构诊断和约 512 字符相关片段，编辑器保留完整结果。本机 Agent 历史摘要按剩余空间缩减，4K 和 8K 分别至多 1,024 和 2,048 个 UTF-8 字节。增设的历史预算不裁剪新指令与附件。短窗口和工具子集属于本组合的约束，未修改全局工具上限。

## 构建和隔离

在独立工作树根目录执行。先按项目说明准备编译器 JNI、Codex 和 Android SDK，设置 ANDROID_HOME 和 JAVA_HOME。使用 Windows PowerShell、curl.exe、tar.exe 和 Python 3.11 及以上。工作树上一级为本实验独占目录，首次构建时 apks 为空。准备好固定依赖后可在 Gradle 命令加入 --offline。仅在首次构建引擎时运行 build.ps1。

~~~powershell
New-Item -ItemType Directory -Force ..\apks, ..\results
.\tools\local-llama\build.ps1 -Sdk $env:ANDROID_HOME -Jobs 3
.\gradlew.bat --max-workers=3 -Plocal4b -PphoneArm64 -PlocalCodex -PlocalLab :app:assembleDebug :app:assembleDebugAndroidTest :studio-agent:clientClasspath
Move-Item app\build\localDevice\outputs\apk\debug\app-debug.apk ..\apks\local4b.apk
Copy-Item app\build\localDevice\outputs\apk\androidTest\debug\app-debug-androidTest.apk ..\apks\local4b-test.apk
.\gradlew.bat --max-workers=3 -Plocal4b -PphoneArm64 -PlocalCodex -PlocalLab -PlocalLabOffline :app:assembleDebug
Move-Item app\build\localDevice\outputs\apk\debug\app-debug.apk ..\apks\local4b-no-network.apk
.\gradlew.bat --max-workers=3 -Plocal4b -PphoneArm64 -PlocalCodex -PlocalWithoutEngine :app:assembleRelease
Move-Item app\build\localPersonal\outputs\apk\release\app-release-unsigned.apk ..\apks\personal-noengine.apk
.\gradlew.bat --max-workers=3 -Plocal4b -PphoneArm64 -PlocalCodex :app:assembleRelease :app:bundleRelease
Move-Item app\build\localPersonal\outputs\apk\release\app-release-unsigned.apk ..\apks\personal-unsigned.apk
Copy-Item app\build\localPersonal\outputs\bundle\release\app-release.aab ..\apks\personal.aab
python -I -B tools/local-llama/verify_packages.py
python -I -B tools/local-llama/audit_native.py ../apks/personal-unsigned.apk ../apks/personal.aab
~~~

每条命令成功后再继续。对照包仅用于比对体积。personal 使用正式包名，须按私有流程签名，验收脚本只认隔离包。R2 在完整个人功能基础上使用 localLab、独立包名 dev.vklab.lab.local4br2 和测试签名。实验包保留 INTERNET 和各云端功能，显式下载会联网。虽然 Gradle 任务名为 Debug，应用不可调试。实验包增加测试导入及指标，限定在隔离的合成工程中使用。禁用签名发布、商店上传和覆盖安装正式应用。旧版 localOfflineTest 变体与本轮脚本不通用。

只测 x86_64 界面时，改用 -Plocal4b -PlocalCodex -PlocalLab -PlocalEmulator 和 localSim 目录，包名追加 .sim。该变体没有 ARM 引擎。通过 Android instrumentation 的 case 参数调用 vendors、picker、store-fault 或 xr-sim-nohands，不可由此推断模型性能。仅在可用的 XR 运行时测试双目输出。可选的 nohands 项目不注册手势扩展，不修改应用权限。

## 主机回归

先生成完整实验包和 clientClasspath。按 [升级短测](../../docs/AI-UPGRADE.md) 设置 STUDIO_TEST_JARS，使用 JDK 17 及以上版本运行 python -I -B tools/local-llama/host_checks.py。复用原子工具和 ADK 的 JVM 夹具，检查合法的短参数、重复绑定、越界工具、窗口、日志、低内存与热状态判断、存储中断与重试。另跑原有供应商和驱动回归。主机夹具没有加载权重，不能代表模型成功率。

## 真机复验

仅对已授权且已释放的 B3110 执行。核对 ANDROID_SERIAL，确认无同名临时包，不与其他采样并发。每个有意强停的 arm 测试预期以中断结束，核对 interruption 和实际现场后再单独执行对应恢复步骤，不能计为普通通过。仅在允许联网取模型时执行 download 系列。

~~~powershell
function Invoke-LocalProbe([string]$Case) {
    python -X utf8 -I -B tools\local-llama\probe.py $Case --serial $env:ANDROID_SERIAL
    if ($LASTEXITCODE -ne 0) { throw "Check result for $Case" }
}
Invoke-LocalProbe check
Invoke-LocalProbe install
Invoke-LocalProbe vendors
Invoke-LocalProbe picker
Invoke-LocalProbe store-fault
Invoke-LocalProbe download-cancel
Invoke-LocalProbe download-arm
~~~

确认 download 中断标志后依次执行 partial-safe、download、restart。picker 只验证系统选择器启动和返回，不选取用户文件。直接下载无需外部副本。若改测已有权重，确保未安装模型，设置 VICO_LOCAL_MODEL_DIR 后依次执行 stage、cancel-import、import。stage 将核验过的文件写入测试包专属目录，和真实 SAF 授权分开统计。store-fault 仅模拟短流和容量不足。

逐项确认空闲和温控 0 或 1 后再测 discover（无文件名、无日志的多文件费率修改、运行与撤销）、multi、undo、cancel-loading、cancel、cancel-decode、overflow、background、flat、xr-nohands、long-pair。低内存、过热或系统提示时停止，不改变保护和权限。crash-arm 后检查 agent 中断标志并执行 restart-safe。用 window8、restart、chat、window4、restart 验证上下文切换和持久性。重建测试程序后可用 update 更新已校验的实验包。结束时执行 delete、uninstall、check 和 python -I -B tools/local-llama/summarize.py。私有结果在上一级 results。

完整隔离包成功安装权重后，可执行 update --no-network，保留原模型，改用仅清单移除 INTERNET 的实验包。后续每个用例继续带 --no-network，端侧会核对该权限被拒绝。用 update 切回原完整实验包。仅在独占、无安全锁、确认允许短暂熄屏的 PICO 上运行 screen --exclusive-screen。探针核对当前焦点，熄屏约 3 秒再唤醒，不尝试解锁。

UID 收发统计覆盖模型请求至释放窗口，包含同 UID 的其他进程，负值表示不可用，不能替代物理断网测试。模型加载与原生 TTFT 分开记录。上游 prompt_ms 覆盖实际预填至首 token，屏幕等完整回复和工具参数通过校验才显示。long-pair 比较同进程、同源码的前后两次任务，每次重新加载权重，系统页缓存不强制清理。cache_n 是本任务上一轮可复用的前缀 token 数。温控未知记录为 -1。主机热级覆盖整个测试用例，应用热级只覆盖当前试次。主机检测到 3 级会停止专用包，本次验收不通过。PSS 按采样峰值报告，RSS 高水位、进程分摊、剩余内存和图形指标不得混加。
