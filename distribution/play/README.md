# VicoFun · Google Play 构建

[中文商店页](listing/zh-CN) · [英文商店页](listing/en-US)

本分支的[普通直装版](../../docs/BUILD-THREE-DRIVERS.md)包含 ADK 和 Codex JNI，Play 构建只含 ADK。`GP` 分支另保留 Android 产物核验脚本。Play 构建不含 Codex、DeepSeek Harness、ChatGPT 套餐登录或 GitHub 更新客户端。个人 ARM64 候选版、常规直装版和离线预览包不适用于商店上传。

| 构建选择 | 产物目录 | 用途 |
| --- | --- | --- |
| 无额外参数 | app/build/outputs | 常规渠道 |
| `-PplayPreview` | app/build/play/outputs | 本地 Play 预览。隐私正文可离线阅读，举报发送按钮禁用 |
| `-PplayStore` | app/build/store/outputs | 正式配置。必须有公开邮箱和 HTTPS 根地址 |

Play 的两种构建共用 `dev.vklab.lab`，正式版版本名为 `0.19.1`，预览版为 `0.19.1-play-preview`，版本码均为 73。普通直装版版本码为 72。`-PphoneArm64`、`-PlocalCodex` 和 `-PdriverTest` 均不用于 Play。保留 arm64-v8a 和 x86_64，关闭语言拆分，在基础模块保留两种界面语言。Play 包提供 33 个示例，不包含横版示例及其资源，不修改用户自己的工作区和存档。

## 本地验证

按[主项目说明](../../README.md)准备 JDK、SDK、Python 和工具链后，从仓库根目录执行以下命令。

```powershell
.\gradlew.bat -PplayPreview :app:assembleDebug :app:assembleDebugAndroidTest :app:bundleRelease :app:lintRelease
python -B tools/test_catalog.py app/build/play/outputs/apk/debug/app-debug.apk
python -B tools/verify_spatial.py --apk app/build/play/outputs/apk/debug/app-debug.apk
python -B tools/verify_studio.py apk app/build/play/outputs/apk/debug/app-debug.apk
python -B tools/verify_play.py app/build/play/outputs/bundle/release/app-release.aab --preview
node --test distribution/play/server.test.mjs
```

仅在已核对的空白 x86_64 手机测试 AVD 上运行 `-e exercise play`。该检查会加载示例、保存测试草稿和生成屏幕截图，不能用于个人设备。先核对测试模拟器的序号、名称、ABI 和已安装包。

```powershell
adb devices -l
$serial = Read-Host "输入独立测试模拟器的序号"
if ($serial -notmatch "^emulator-[0-9]+$") { throw "Expected an emulator" }
adb -s $serial emu avd name
adb -s $serial shell getprop ro.product.cpu.abi
adb -s $serial shell pm list packages dev.vklab.lab
```

仅在确认名称和 ABI 正确且没有同名安装后执行。

```powershell
adb -s $serial install -t app/build/play/outputs/apk/debug/app-debug.apk
adb -s $serial install -t app/build/play/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s $serial shell am instrument -w -e exercise play dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
```

检查结果必须含 `play=PASS`。两种应用语言各执行一次。商店截图来自模拟器系统合成画面，独立的 PixelCopy 检查读取 Vulkan 视口并比较飞船的两帧。控制台通过测试入口运行随包的 Hello World。未替用户操作任何授权提示。

## 隐私网页和举报服务

[服务源码](server.mjs)使用 Node.js 24 内置 HTTP 和 [SQLite](https://nodejs.org/api/sqlite.html)。网页和应用共用 [中文](privacy-zh.txt)及[英文](privacy-en.txt)正文。正式部署使用同一个公开邮箱，应用文件内由构建配置替换联系信息，网页在进程启动时替换。更换正文后需重启服务并更新应用。

- 服务端配置 `PLAY_CONTACT` 为公开支持邮箱，`PLAY_DB` 为私有持久化存储的绝对数据库文件路径。目录仅供服务账号读写，置于网站公开目录以外。启动命令为 `node distribution/play/server.mjs`。请由进程管理器托管，监听本机 127.0.0.1 的 8787 端口。
- 在同一主机配置 HTTPS 反向代理、有效证书和请求限速。只转发下表路径，限制正文为 8 KiB，转发 Content-Length 及回执响应头。关闭正文日志、缓存和不必要的地址记录。不要暴露源文件、数据库、目录索引或管理接口。单实例服务全局每分钟最多接受 60 条，每 24 小时 2000 条，公网入口还需按来源限速。
- 表单默认不附回复和私有数据。只有用户点“插入回复片段”才复制至可编辑的输入框，确认后只发送原因和至多 1000 个 UTF-16 单元的正文。服务端不接受额外字段。服务重启和每分钟清理满 30 天的记录。限制数据库和备份访问，并确保保留期覆盖备份及日志。
- 处理人员在私有管理环境按回执检索 `reports` 表的 `id, created, reason, details`。把内容当作不可信文本，不运行附带代码。核实问题，按用户请求提前删除对应记录，并仅用去标识化的复现步骤改进防护和回归测试。没有公开的举报查询接口。

| 路径 | 行为 |
| --- | --- |
| GET /privacy/en 或 /privacy/zh | 无需登录的隐私网页。商店可使用英文页，两种语言可互相切换 |
| POST /reports | application/json，字段为 reason 和 details。成功时返回 201 与 X-Studio-Report 回执头，失败不显示发送成功 |

## 正式构建与签名

确认服务已上线且隐私政策与实际处理一致。以下变量只填写公开值，服务根地址不带路径、端口或结尾斜杠。正式生成时不能同时传入 playPreview 或 spatialPreview。

```powershell
.\gradlew.bat -PplayStore "-PplayOrigin=$env:PLAY_ORIGIN" "-PplayContact=$env:PLAY_CONTACT" :app:bundleRelease :app:lintRelease
```

由持有人用上传密钥在本地签名，保留未签名原件。下例在命令行交互输入密码，输出文件请使用未占用的新路径。Play App Signing 的应用签名证书与上传证书作用不同。

```powershell
$bundle = 'app/build/store/outputs/bundle/release/app-release.aab'
if (Test-Path -LiteralPath $env:SIGNED_AAB) { throw 'Choose a new output path' }
& "$env:JAVA_HOME\bin\jarsigner.exe" -keystore $env:UPLOAD_STORE -signedjar $env:SIGNED_AAB $bundle $env:UPLOAD_ALIAS
if ($LASTEXITCODE) { throw 'Signing failed' }
python -B tools/verify_play.py $env:SIGNED_AAB
```

比对输出证书 SHA-256 与 Play Console 上传证书。用 [bundletool](https://developer.android.com/tools/bundletool) 校验成品和下载体积。签名校验只验证包和公开证书，不能证明开发者身份、授权或 Google 审核结果。
