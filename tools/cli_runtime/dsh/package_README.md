# DSH 0.4.0-rc.2 可选组件

个人 CLI 构建的 app/src/cliProduct/assets/dsh 下有 install.mjs、lock.json、pi-lock.json 和启动用的 sdk.mjs，未包含第三方运行时代码。普通版本不应打包这些文件。未启用时无需 Termux、Node 或下载。安装前应展示用途、空间和网络消耗，由用户主动确认。运行环境需独立核实 Termux 来源、Node 及启动脚本可信性。

## 接线

从已验证的 APK 资产通过已认证的通道将安装器与锁文件放进同一个私有临时目录。传输过程中保持字节不变，执行前由调用方核验。使用干净的环境，禁止继承项目配置、Node 预加载、代理、额外证书或 TLS 降级变量。提前准备当前 Termux UID 独占的 ROOT 目录，权限为 0700。脚本仅操作自己的临时目录与版本子目录，允许 ROOT 同时存放其他任务目录。

~~~sh
# 仅在用户已确认安装时执行第一条。以后每次启动使用第二条离线核验。
node --no-addons "$tmp/install.mjs" install "$ROOT"
node --no-addons "$tmp/install.mjs" verify "$ROOT"

# 仅在选择多厂商 SDK 时额外传入 pi-lock.json 并使用这组命令。
node --no-addons "$tmp/install.mjs" install-pi "$ROOT"
node --no-addons "$tmp/install.mjs" verify-pi "$ROOT"
~~~

也可在受信任的本地启动器中调用 await ensureSdk(root, install=false, signal, pi=false)。成功时只返回规范化后的 SDK 绝对路径，命令行输出一行。外层任务启动器及配置必须放在版本目录之外。将 Node 读取权限限于已验证的 SDK 和本次任务目录，并仅允许写入独立任务目录。绝不可把真实账号密钥传入安装器或 Termux。

| 退出码 1 的 stderr | 处理 |
| --- | --- |
| DSH_SDK_MISSING | 未安装，提示显式安装 |
| DSH_SDK_INVALID | 目录、内容、权限或哈希异常，停止，不覆盖旧目录 |
| DSH_SDK_RUNTIME | Node 低于 24.24 或 TLS 验证被禁用，停止 |
| DSH_SDK_DOWNLOAD | 下载拒绝或失败，保留现有安装 |
| DSH_SDK_CANCELLED | 已取消，不自动续装 |
| DSH_SDK_IO | 文件访问或设备存储异常，停止 |

- install.mjs 的 SHA256 为 3259b1387d94598c0dcc06c97e6f89eb63aaa4364cc34a07873bb78431e7cbc0。lock.json 为 6ecfa6506aaf5a9b21906546f2eb552de201252b870dbeb7cbb25ce27bde1b2b。pi-lock.json 为 c186736428f4bb0695edb706ef92382ae11b0c798e9a03a8eae2dd051edc4f14。
- 锁文件的 packages 每行依次记录 node_modules 下的相对安装位置、版本、授权标识、压缩字节数和 SHA512 的 Base64。仅访问 https://registry.npmjs.org 官方归档，不接受重定向或其他目的地。每个归档在解压前核验精确大小和 SHA512。使用 Node 内置 zlib 和固定 USTAR 子集，不运行安装钩子、原生扩展、外部解压工具或包代码。最多四个并发下载，每个 60 秒，整体下载上限 300 秒。
- 151 包共 10,982,723 字节下载、48,507,354 字节解包，6,106 个文件在 QA85 PICO 实验中实际分配 64,794,624 字节。还需目录空间和独立的 Node 环境。Termux 的 nodejs-lts 24.24.0-1 通过 openssl 依赖 ca-certificates，无需 npm、pnpm 或 tar。
- 版本目录 sdk-0.4.0-rc.2-78204550d14c 仅含固定的 package.json 和 node_modules。在当前文件系统的临时版本目录完成验证再改名发布。重用前重新核对全部内容、数量和大小，拒绝异常路径、空目录、符号链接、硬链接和被篡改文件。树摘要按相对路径排序，依次加入 UTF-8 路径、零字节与文件的 SHA256 二进制摘要。失败清理本次临时目录，断电或强杀可能遗留暂存数据，永不从暂存目录启动。
- 这些检查无法防止同一 Termux UID 内恶意进程在核验之后替换文件。无法确认外围环境可信时应停止。正式安装过程中须保留每个上游包完整许可与声明，无权通过脚本变更系统权限或静默提升授权。

## 多厂商 SDK

pi-lock.json 只列新增 87 个安装位置，文件总数、字节数和树摘要覆盖完整 238 包。普通安装和核验只读小锁。多厂商 SDK 使用独立目录 sdk-0.4.0-rc.2-47a3ceb09639。若原小组件已安装，逐文件核验并复制到临时目录，失败时丢弃临时目录，不回退下载或覆盖小组件。核验成功才下载扩展。若小组件不存在，直接一次性安装完整树。启动前核验所选整树，禁止从另一树补缺。

| 方式 | 从 npm 下载 | 新增文件分配估算 |
| --- | ---: | ---: |
| 已有小组件，再装多厂商 SDK | 13,676,072 B | 178,302,976 B |
| 首次直接安装多厂商 SDK | 24,658,795 B | 178,302,976 B |

完整树含 17,806 个文件，共 127,432,902 B。按每文件 4 KiB 向上取整估算。若两树共存约为 243,097,600 B，未包括目录、Node、Termux、临时文件和缓存。数据来自已签名归档与桌面文件计数，尚无设备端实测。

当前锁新增 @deepseek-ai/dsh-llm-pi-ai 0.4.0-rc.2 作为直接依赖，由其引入 @earendil-works/pi-ai 1.12.0。全量模式单归档解压上限 28 MiB，单文件 2 MiB，目录深度 10。处理 USTAR 前缀和两个 @types 包的根目录。只核对 buffer-equal-constant-time 的 PAX 重复路径和长度，不接受元数据覆盖。gaxios 下两个固定依赖包含 package/./dist/index.js 和紧邻的同内容标准路径，逐字节核对后只创建标准路径。protobufjs 7.6.6 声明仅提示依赖版本写法的 postinstall，安装过程不运行脚本。未发现原生扩展。

新增安装位置中 62 项使用现行签名公钥、25 项使用历史公钥。新增清单标注 MIT 40、Apache-2.0 36、BSD-3-Clause 11。保留所有归档文件。8 个上游包未在归档根目录提供许可声明，已在 package_lock.py 的 NO_ROOT_NOTICE 精确列出，已比对 npm 元数据、随包清单及上游精确版本。SPDX 标注不能替代授权文件。

* [pi 1.12.0](https://github.com/earendil-works/pi/blob/v1.12.0/LICENSE) 的 ai、schema、telemetry 均为 MIT。保留 schema 内的 TypeBox 声明。
* [AWS SDK v3.1200.0](https://github.com/aws/aws-sdk-js-v3/blob/v3.1200.0/LICENSE) 的 packages-internal 下 credential-provider-http 和 credential-provider-login 3.973.5、nested-clients 3.998.13 均为 Apache-2.0。
* [data-uri-to-buffer 4.0.1](https://github.com/TooTallNate/node-data-uri-to-buffer/blob/85cd8c854aefbf1bb636789d80364cfac8ea1583/README.md#license) 的 README 含 MIT 全文。
* [proxy-agent-negotiate 1.1.0](https://github.com/TooTallNate/proxy-agents/blob/b7e5f7ccce1a3ac5b339cc4c587974e8989cbc16/packages/negotiate/package.json#L28-L30) 标注 MIT 和 Nathan Rajlich，未找到独立许可全文。当前由用户直接从 npm 下载，APK 不含上游归档。如需转分发，先补核版权标识和完整授权文本。未安装 kerberos 可选依赖。

## 离线复核

在仓库根目录使用 Python 3.13（需 cryptography）和已验证的 Node 24.24.0。R3LAB 指向原 R3 实验缓存，含 android-arm64/package-lock.json、android-arm64/dry-run.json、npm-cache/_cacache。LAB 为仅供本测试使用、已存在的临时目录。

~~~sh
python -B tools/cli_runtime/dsh/package_lock.py "$R3LAB"
node --no-addons tools/cli_runtime/dsh/package_checks.mjs "$R3LAB" "$LAB"
~~~

1. package_lock.py 从原 Android 安装计划提取 14 个直接依赖及其完整依赖图，并核对已审查的锁文件。使用与 Node Corepack 0.34.6 一致的 npm 公钥离线验证 name@version:integrity 的仓库签名与 SHA512。135 包使用现行公钥，16 个较早的包使用已到期公钥，缓存登记的发布时间均早于 2025-01-29。该日期是仓库元数据，无加密时间戳保证。仓库签名无法单独证明作者或构建来源。默认比对两份已有锁文件，--write 只重生成 pi-lock.json，变更后需复审全部摘要和相应脚本校验。
2. 151 份软件包清单与许可文件一致。MIT 141、ISC 6、BSD-3-Clause 2、Apache-2.0 1、0BSD 1。全部保留 154 份许可与声明，包括 tslib 的 CopyrightNotice.txt、undici 的 lib/web/fetch/LICENSE 和 lib/milo/LICENSE.md。APK 不分发这些归档，用户安装时从上游下载。若改为离线打包，另审分发义务。
3. Windows x64 实测使用缓存原始 tgz 模拟网络，完成安装和重用、命令行入口、权限限制下的官方 boot 模块导入。覆盖归档损坏、重定向、意外目的地、取消、锁被改动、授权文件篡改、空目录和软硬链接拒绝。一次缓存安装约 2.0 秒，全量复核约 0.45 秒。未连接真实 npm、DeepSeek 或 Android 设备，未验证 Termux TLS、实际下载耗时和手机端安装脚本性能。
4. 使用缓存替代 npm 网络后，从已核验小组件安装扩展约 6.03 秒，完整首次安装约 6.22 秒，命令行核验约 1.37 秒。启用 Node 文件访问限制并禁用原生扩展时导入原厂 pi-ai 适配器，确认四个协议注册。覆盖基础树被改、扩展锁被改、下载损坏、中断及扩展树许可文件篡改。旧组件仍可独立核验。这些测试不调用付费 API，也不确认模型与协议的服务端兼容性。
