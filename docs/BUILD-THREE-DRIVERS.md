# 从源码构建 VicoFun 直装 APK

普通直装包可在 Android 14 及以上设备使用。默认驱动为 ADK，可在内置 AI 的模式按钮选择 Codex。下文默认直装基准使用内置 JNI。独立签名运行组件仅适用于[个人 CLI 候选配置](AGENT-DRIVERS.md#个人-arm64-候选包)。编译和运行 C++ 工程可以离线进行。模型请求需要本人配置有权使用的连接并承担相应费用。支持的协议见[驱动表](AGENT-DRIVERS.md)。

## 首次准备

- 主机使用 JDK 17、Python 3.13 和 Pillow、Git、Android SDK Platform 36 和 37.0、Build Tools 35.0.0 和 36.0.0、NDK 27.2.12479018、CMake 3.22.1。设置 `JAVA_HOME`、`ANDROID_HOME` 和 PATH，确保 Java 和 Python 可用。SDK 和源码目录建议使用无空格短路径。主机 SDK 组件及许可由构建者自行安装和确认。
- 构建 Codex 采用 x86_64 Ubuntu 24.04 和系统 Python 3.12。Windows 使用 WSL2 中的 `Ubuntu-24.04`，发行版名称不同可在 Windows 设置 `VICOFUN_WSL_DISTRO`。WSL 须可读写源码所在的 Windows 卷。Gradle、Android Studio 和 Android SDK 仍在 Windows 运行。
- 在 Linux 或 WSL 环境安装以下依赖。首次构建会下载固定版本的公开源码、许可原文、Rust 与 Linux NDK，需联网和可用的临时空间。建议 Linux 文件系统预留 25 GiB，另预留 Android SDK、Gradle 和 APK 空间。请在独立环境构建，避免向构建脚本暴露凭据。

```sh
sudo apt-get update
sudo apt-get install -y build-essential git curl ca-certificates cmake pkg-config perl unzip python3 python3-dev clang-18 libclang-18-dev libssl-dev libcap-dev zlib1g-dev
```

## 构建和复核

在仓库根目录执行一条构建命令。也可在 Android Studio 的 Gradle 工具窗口执行 `:app:assembleDebug`。首次双 ABI 编译耗时较长。

```powershell
.\gradlew.bat :app:assembleDebug
```

```sh
bash gradlew :app:assembleDebug
```

结果位于 `app/build/outputs/apk/debug/app-debug.apk`。包名 `dev.vklab.lab`，版本 0.19.1（72），由本机构建环境的调试证书签名，应用调试已关闭。覆盖更新需要包名和签名相同、版本码不降低。不要为解决签名冲突卸载原应用或清除数据。使用其他签名或包名前先单独备份工程。签名密钥、凭据和测试插件均不得随包分享。

```sh
python -B tools/codex_android/distribution.py --verify-only
python -B tools/verify_agent_preview.py --complete app/build/outputs/apk/debug/app-debug.apk
python -B tools/test_catalog.py app/build/outputs/apk/debug/app-debug.apk
python -B tools/verify_studio.py apk app/build/outputs/apk/debug/app-debug.apk
```

Linux 主机按环境将 `python` 换成 `python3`。核验工具需能找到 Android SDK 的 Build Tools。完整构建从 `build/codex-android/out` 复用两个 ABI 的已核验结果。可在同版本的其他构建主机上放入自己可信构建生成的这一目录，包括 macOS。每次构建均核对[文件摘要](../tools/codex_android/distribution-lock.json)，缺失或不符会报错。检查输入和版本后，将不匹配的目录移到仓外，再重新构建。不要为接受未知文件更改摘要。

原生构建在 Linux 使用当前用户独占的 `/tmp/vicofun-codex-0.180.0`，保留下载缓存和本地链接记录。若中断，先确认没有活动构建，再妥善移出残留的 `work` 目录。请勿复用他人提供的 Cargo 缓存。推荐使用默认自动解包的工具链，避免设置 `ANDROID_NDK_HOME` 或 `CODEX_RUST_HOME` 指向其他版本或路径。若设置了这些变量，仍须通过相同校验。Gradle 依赖和本地原生输入齐备后可加 `--offline`。

## ARM64 手机包

确认目标设备支持 `arm64-v8a` 后，可只打包这个 ABI 的原生库。构建仍校验 Codex 的两套原生输入与许可材料。以下命令从仓库根目录运行，Linux 下可将 `.\gradlew.bat` 换为 `bash gradlew`。

普通手机直装版使用 ADK 和内置 Codex JNI，通过 API 连接。下面两组命令仅针对这一构建系列。核验时同时指定构建类型和 ABI。

个人版 0.19.4（97）使用另一套[主包与组件构建流程](../tools/cli_runtime/PERSONAL.md)。主包自带 ADK，Codex CLI 和 DeepSeek Harness 各自按需安装同签名、独立 UID 的组件。首次发送时连接，断开后可重新连接，不重发在途任务。本版尚未部署 GitHub Release。Play 仅提供 ADK，不包含个人组件安装、GitHub 更新或套餐登录。

```powershell
.\gradlew.bat -PphoneArm64 :app:assembleDebug
python -B tools/verify_agent_preview.py --complete --phone-arm64 app/build/phone/outputs/apk/debug/app-debug.apk
```

具备资格的个人开发者可从源码生成非 Play debug 手机包，在本机验证 [Sign in with ChatGPT](AI-OPERATOR.md#本机-chatgpt-接入范围)。此包开启套餐入口，限个人使用。

```powershell
.\gradlew.bat -PphoneArm64 -PlocalCodex :app:assembleDebug
python -B tools/verify_agent_preview.py --local-codex --phone-arm64 app/build/phoneCodex/outputs/apk/debug/app-debug.apk
```

需单独签名时，在同一环境执行 `.\gradlew.bat -PphoneArm64 -PlocalCodex :app:assembleRelease`，生成 `app/build/phoneCodex/outputs/apk/release/app-release-unsigned.apk`。此文件禁用调试，不能直接安装。签名由发行人另行完成，签名后用上面的个人版校验命令检查最终 APK。密钥和密码不要写进源码、构建参数或日志。构建成功不代表获得第三方服务的公开分发资格。

个人手机包从本仓库 GitHub Releases 检查公开稳定版本。发布清单与更新 APK 必须同属一条稳定版发布记录。清单名为 `vicofun-update.json`，校验规则见 [GithubRelease](../app/src/github/java/dev/vklab/lab/GithubRelease.java)。更新只接受相同包名、相同单签名和严格增长的版本号。签名前分别规划直装版和 Play 版的证书及版本号。签名不同的安装不能相互覆盖，应用也不会自动卸载旧版本。迁移前先验证工程导出和重新导入。

上述两个普通手机构建与通用直装包同为 `dev.vklab.lab`，版本 0.19.1（72），不能并装。核验 APK 可检查签名、包名、功能开关、原生库及许可材料，不能验证登录资格、远端推理或真机行为。通用交付请使用前面的双 ABI 命令。不要在手机包上安装测试插件。

## 构建选项

| 入口 | 产物与可用功能 |
| --- | --- |
| 默认直装 | ADK、Codex JNI。Codex 使用兼容的 OpenAI、DeepSeek 和国内 GLM 普通 API 的 Responses 接口。 |
| 个人 ARM64 组件版 | ADK、按需安装的 Codex CLI 和 DSH。使用 `-PphoneArm64 -PlocalCodex -Plocal4b -PcliProduct` 和已签名组件的清单，按[配套说明](../tools/cli_runtime/PERSONAL.md)核验。 |
| `-PstudioLite` | `app/build/lite` 下的轻量版，只含 ADK。版本名带 `-lite`。 |
| `-PplayPreview :app:bundleRelease` | `app/build/play` 下的 Play 预览包（0.19.1-play-preview，版本码 73），只含 ADK。 |
| `-PdriverTest` | 独立包名的[设备测试](DRIVER-DEVICE-TESTS.md)，仅用于无账号、无个人数据的空白模拟器，不能与 `-PphoneArm64` 组合。 |
| `-PlocalCodex` | 限符合资格的个人使用，单独使用时产物在 `app/build/codex/outputs/apk/debug/app-debug.apk`，以 `--local-codex` 核验，使用常规包名，不得分享。 |

普通版、Lite 和 Play 均关闭 ChatGPT 套餐登录。免费分享、源码可见或订阅 ChatGPT 均不自动授予应用接入资格。请遵守 [Sign in with ChatGPT 条款](https://openai.com/policies/sign-in-with-chatgpt-terms/)和各服务商要求，不要复制桌面登录信息。测试插件不能随正式包分发。

## 原生输入和第三方材料

- [OpenAI Codex rust-v0.180.0](https://github.com/openai/codex/tree/rust-v0.180.0) 按 [Apache-2.0](https://github.com/openai/codex/blob/rust-v0.180.0/LICENSE) 提供。[Termux Android 补丁](https://github.com/termux/termux-packages/tree/a388fb4a9aa7c97e8cdef802f4ef769503266aa8/packages/codex)以源码应用。构建使用 Rust 1.99.1、Linux NDK r27c、Android API 34。完整配方见 [tools/codex_android](../tools/codex_android)。
- 普通直装版的 JNI 在隔离进程中承载上游 App Server。模型调用和工具经编辑器受控入口，所有驱动共用业务执行与本人审批。Android 适配不启用 Starlark 调试适配器及其 DAP 依赖。构建时按 Rust 类型路径排序 JNI 宏生成的检查。构建会检查依赖图、实际链接记录、ELF、变更标记和许可材料。
- 从「更多选项 → 关于 VicoFun → 许可与源码」离线查看署名、许可和对应源码说明。将 APK 作为 ZIP 打开，分别在 `assets/codex-licenses/arm64-v8a/`、`assets/codex-licenses/x86_64/` 获取原始 LICENSE、NOTICE、Cargo.lock、依赖清单、ELF 记录和 `notices.zip`。归档内 `SOURCE-CODE.txt` 和 `sources.json` 列出来源，`sources/` 免费提供对应 MPL 组件源码。`.crate` 使用 tar.gz 解包，`.tar` 使用 tar 解包。
- 编辑器工具链的 libiconv 1.19.1 源码及打包脚本在 `assets/licenses/sources/`，动态库替换说明见 [NATIVE-COMPONENTS.md](../licenses/NATIVE-COMPONENTS.md)。
- 分享原版或修改版须遵守 [LICENSE](../LICENSE)、[NOTICE](../NOTICE) 和各组件自身许可。VicoFun 自有代码适用 Apache-2.0。请保留与实物对应的材料及修改说明。第三方组件、SDK、示例素材和商标各按其原条款处理。

## 在 GP 分支核验两种构建

`GP` 与 `main` 的应用功能和构建参数一致。`GP` 提供额外的[本地产物核验工具](../tools/verify_android_artifacts.py)。使用当前检出版本的构建文件和可信的直装证书 SHA-256。以下命令在仓库根目录执行。

```powershell
.\gradlew.bat :app:assembleDebug
.\gradlew.bat -PplayPreview :app:bundleRelease
python -B tools/verify_android_artifacts.py --apk app/build/outputs/apk/debug/app-debug.apk --apk-cert-sha256 $env:APK_CERT_SHA256 --preview app/build/play/outputs/bundle/release/app-release.aab
```

工具只读检查包名、版本、隔离服务、驱动、套餐开关、双 ABI、ELF、直装 APK 对齐、签名和第三方材料。省略证书参数时只验证签名有效性。检查 `:app:assembleRelease` 生成的未签名 APK 时使用 `--unsigned-apk` 并传入对应文件。结果只覆盖本地产物，不代表商店审核或服务接入资格。
