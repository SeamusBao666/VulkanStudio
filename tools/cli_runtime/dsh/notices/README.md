# DSH 和 pi-ai 的离线许可包

适用范围为 DSH SDK 0.4.0-rc.2、原厂 dsh-llm-pi-ai 适配器、pi-ai 1.12.0 及锁定的 Android Node 依赖。生成器仅用 Python 3.12 或更高版本的标准库。它不会联网、运行依赖代码、调用签名工具或修改 SDK。

## 生成与复核

从本地集成工作树根目录运行。下例按现有私有实验目录布局定位本机缓存，其他机器可把参数换成等价的已审查目录。输出文件应在源码库外。若目标文件已存在，脚本只比对内容。更新依赖时请指定新输出文件并重新复核。

~~~powershell
$private = (Resolve-Path ..\..).Path
$bundle = Join-Path (Resolve-Path ..).Path 'lab\bundle'
$arguments = @(
    '-B', 'tools\cli_runtime\dsh\notices\bundle.py',
    '--sdk', "$private\DshPiQA88\lab\pi-root\sdk-0.4.0-rc.2-47a3ceb09639",
    '--native', "$private\QA87-ACP\qa92-check\native",
    '--runtime-notices', "$private\CodexFinish\round1\notices\runtime-notices.zip",
    '--output', "$bundle\dsh-notices.zip"
)
python @arguments
python @arguments --verify
~~~

默认选择 arm64-v8a。模拟器复核可传入 `--abi x86_64`，使用另一个输出文件名。两种 ABI 的索引不可混用。`--verify` 从原始依赖重算每个 ZIP 成员并逐字节比对解压内容。相同 Python 和 zlib 版本下文件次序、时间及压缩参数固定。

## 交付内容

把生成的 `dsh-notices.zip` 随对应 SDK、原生库分发，在许可页提供读取或导出入口。打开 ZIP 可从 README.txt、index.json 按模块安装路径和 ELF 名查找归属。texts 目录用 SHA-256 去重，同一份文本可以属于多个模块。声明包不含执行代码、账号、工程数据或本地绝对路径。

- 读取与生成器同一个工作树的两个锁，核验对应 node_modules 全树。共 238 个安装位置、17,806 个文件、127,432,902 字节。其中 MIT 181、Apache-2.0 37、BSD-3-Clause 13、ISC 6、0BSD 1。记录 240 份随包声明及 8 份补件引用。子模块独立归属，保留 TypeBox、tslib、undici 和 standardwebhooks 的附加声明。
- 对 7 个已固定摘要的 Termux 仓库包复核 10 个 ELF，记录原始仓库文件、版本、归档摘要和 ELF 摘要。系统提供 libc、libm 和 libdl。所用 Node.js 为 Termux 仓库的 Bionic 构建。SDK 执行无需从该仓库下载。Corepack 未计入这批 ELF。
- 读取 Node.js、c-ares 和 zlib 随包声明。ICU 79.1 的 deb 误附 404 页，采用 [Unicode 上游发布文件](https://github.com/unicode-org/icu/blob/release-79.1/LICENSE)。OpenSSL 4.1.1 使用[对应版本许可](https://github.com/openssl/openssl/blob/openssl-4.1.1/LICENSE.txt)。SQLite 采用[官方公共领域说明](https://www.sqlite.org/copyright.html)的固定快照，仅提取正文。
- 本机已审查运行时归档提供 Termux 补丁条款及 [Google NDK r30](https://dl.google.com/android/repository/android-ndk-r30-linux.zip) 的 NOTICE、NOTICE.toolchain、source.properties。生成时分别校验并复制，实际运行无需 Codex 组件。版本 30.0.16248370 的 NOTICE.toolchain 包含 libc++ 所用 LLVM 许可及例外。原生工具链的声明可能同时提及未交付的工具。

## 缺少根声明的八个安装位置

补件保留在原锁定目录之外，完整摘要固定于 bundle.py。

- pi-ai、pi-schema、pi-telemetry 共用 [pi v1.12.0](https://github.com/earendil-works/pi/blob/v1.12.0/LICENSE) 的 MIT 许可，原文在 upstream。
- credential-provider-http、credential-provider-login 和 nested-clients 使用 [AWS SDK v3.1200.0](https://github.com/aws/aws-sdk-js-v3/blob/v3.1200.0/LICENSE) 的 Apache-2.0 全文。锁定的 @aws-sdk/core 已含完全相同的文件。
- data-uri-to-buffer 4.0.1 的本地 [README](https://github.com/TooTallNate/node-data-uri-to-buffer/blob/85cd8c854aefbf1bb636789d80364cfac8ea1583/README.md#license) 包含 MIT 全文。
- proxy-agent-negotiate 1.1.0 的[原始清单](https://github.com/TooTallNate/proxy-agents/blob/b7e5f7ccce1a3ac5b339cc4c587974e8989cbc16/packages/negotiate/package.json) 标注 MIT。上游在 [#570](https://github.com/TooTallNate/proxy-agents/commit/1428e2994ed1b8344290732a1a22b088dae7169b) 补交该包的 LICENSE。两个提交的 packages/negotiate/src Git 树均为 `f6a1e91bccb048e46fa86ea1fa601bcbc1f014dd`。已在 upstream 保留补件原文。

## 复核边界

本工具消费已验证的来源缓存，按固定摘要校验输入。原始 npm、Debian 仓库签名和构建来源仍需在更新缓存时独立复查。声明仅覆盖这批锁定文件。实际打包后还需核对最终 SDK 树、ELF 集合、宿主及其他组件的许可、用户可访问的声明入口与分发要求。若更换运行时、移除模块或添加二进制文件，应同步更新索引和验收记录。
