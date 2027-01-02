# DSH 0.4.0-rc.2 可选组件

个人 CLI 构建的 app/src/cliProduct/assets/dsh 下有 install.mjs、lock.json 和启动用的 sdk.mjs，三项共 33,503 字节，未包含第三方运行时代码。普通版本不应打包这些文件。未启用时无需 Termux、Node 或下载。安装前应展示用途、空间和网络消耗，由用户主动确认。运行环境需独立核实 Termux 来源、Node 及启动脚本可信性。

## 接线

从已验证的 APK 资产通过已认证的通道将安装器与锁文件放进同一个私有临时目录。传输过程中保持字节不变，执行前由调用方核验。使用干净的环境，禁止继承项目配置、Node 预加载、代理、额外证书或 TLS 降级变量。提前准备当前 Termux UID 独占的 ROOT 目录，权限为 0700。脚本仅操作自己的临时目录与版本子目录，允许 ROOT 同时存放其他任务目录。

~~~sh
# 仅在用户已确认安装时执行第一条。以后每次启动使用第二条离线核验。
node --no-addons "$tmp/install.mjs" install "$ROOT"
node --no-addons "$tmp/install.mjs" verify "$ROOT"
~~~

也可在受信任的本地启动器中调用 await ensureSdk(root, install=false, signal)。成功时只返回规范化后的 SDK 绝对路径，命令行输出一行。外层任务启动器及配置必须放在版本目录之外。将 Node 读取权限限于已验证的 SDK 和本次任务目录，并仅允许写入独立任务目录。绝不可把真实账号密钥传入安装器或 Termux。

| 退出码 1 的 stderr | 处理 |
| --- | --- |
| DSH_SDK_MISSING | 未安装，提示显式安装 |
| DSH_SDK_INVALID | 目录、内容、权限或哈希异常，停止，不覆盖旧目录 |
| DSH_SDK_RUNTIME | Node 低于 24.24 或 TLS 验证被禁用，停止 |
| DSH_SDK_DOWNLOAD | 下载拒绝或失败，保留现有安装 |
| DSH_SDK_CANCELLED | 已取消，不自动续装 |
| DSH_SDK_IO | 文件访问或设备存储异常，停止 |

- install.mjs 的 SHA256 为 28c859b0a6320db1bb061e4a9fc317bdcf07e1171ac9d50a48dd25b1fe9dd641。lock.json 为 6ecfa6506aaf5a9b21906546f2eb552de201252b870dbeb7cbb25ce27bde1b2b。
- 锁文件的 packages 每行依次记录 node_modules 下的相对安装位置、版本、授权标识、压缩字节数和 SHA512 的 Base64。仅访问 https://registry.npmjs.org 官方归档，不接受重定向或其他目的地。每个归档在解压前核验精确大小和 SHA512。使用 Node 内置 zlib 和固定 USTAR 子集，不运行安装钩子、原生扩展、外部解压工具或包代码。最多四个并发下载，每个 60 秒，整体下载上限 300 秒。
- 151 包共 10,982,723 字节下载、48,507,354 字节解包，6,106 个文件在 QA85 PICO 实验中实际分配 64,794,624 字节。还需目录空间和独立的 Node 环境。Termux 的 nodejs-lts 24.24.0-1 通过 openssl 依赖 ca-certificates，无需 npm、pnpm 或 tar。
- 版本目录 sdk-0.4.0-rc.2-78204550d14c 仅含固定的 package.json 和 node_modules。在当前文件系统的临时版本目录完成验证再改名发布。重用前重新核对全部内容、数量和大小，拒绝异常路径、空目录、符号链接、硬链接和被篡改文件。树摘要按相对路径排序，依次加入 UTF-8 路径、零字节与文件的 SHA256 二进制摘要。失败清理本次临时目录，断电或强杀可能遗留暂存数据，永不从暂存目录启动。
- 这些检查无法防止同一 Termux UID 内恶意进程在核验之后替换文件。无法确认外围环境可信时应停止。正式安装过程中须保留每个上游包完整许可与声明，无权通过脚本变更系统权限或静默提升授权。

## 离线复核

在仓库根目录使用 Python 3.13（需 cryptography）和已验证的 Node 24.24.0。R3LAB 指向原 R3 实验缓存，含 android-arm64/package-lock.json、android-arm64/dry-run.json、npm-cache/_cacache。LAB 为仅供本测试使用、已存在的临时目录。

~~~sh
python -B tools/cli_runtime/dsh/package_lock.py "$R3LAB"
node --no-addons tools/cli_runtime/dsh/package_checks.mjs "$R3LAB" "$LAB"
~~~

1. package_lock.py 从原 Android 安装计划提取 14 个直接依赖及其完整依赖图，并核对已审查的锁文件。使用与 Node Corepack 0.34.6 一致的 npm 公钥离线验证 name@version:integrity 的仓库签名与 SHA512。135 包使用现行公钥，16 个较早的包使用已到期公钥，缓存登记的发布时间均早于 2025-01-29。该日期是仓库元数据，无加密时间戳保证。仓库签名无法单独证明作者或构建来源。默认只比对已有锁文件，--write 用于显式重生成，变更后需复审全部摘要和相应脚本校验。
2. 151 份软件包清单与许可文件一致。MIT 141、ISC 6、BSD-3-Clause 2、Apache-2.0 1、0BSD 1。全部保留 154 份许可与声明，包括 tslib 的 CopyrightNotice.txt、undici 的 lib/web/fetch/LICENSE 和 lib/milo/LICENSE.md。APK 不分发这些归档，用户安装时从上游下载。若改为离线打包，另审分发义务。
3. Windows x64 实测使用缓存原始 tgz 模拟网络，完成安装和重用、命令行入口、权限限制下的官方 boot 模块导入。覆盖归档损坏、重定向、意外目的地、取消、锁被改动、授权文件篡改、空目录和软硬链接拒绝。一次缓存安装约 2.0 秒，全量复核约 0.45 秒。未连接真实 npm、DeepSeek 或 Android 设备，未验证 Termux TLS、实际下载耗时和手机端安装脚本性能。
