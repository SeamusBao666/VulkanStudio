# 个人 ARM64 工具和组件更新

Codex Runtime 15 内置 ripgrep 和 PCRE2，无需另装搜索组件。主包 96 的安装清单只含 Codex Runtime 和 DSH。旧 Tools 1 通过已安装包名、版本、签名和 UID 检查后才显示，仅提供许可导出及系统应用信息。仍在使用 Runtime 14 时，先更新到 15 即可安全移除旧包。系统卸载由用户确认。

## 运行边界

工具与原厂 Codex 同属 .runtime 的只读原生库目录。RuntimeEndpoint 核对来源、权限与真实路径。RuntimeTools 仅在任务私有临时 HOME 的 bin 中提供 rg 命令别名，指向该 APK 的 libvfrg.so。子进程使用 /system/bin/sh。工程目录不增加二进制。运行组件不查询旧 Tools、其他 Agent 或宿主的工具路径。

编辑器和三条 Agent 共用的工程操作不变。StudioActions.find 对当前文本快照执行大小写敏感的字面匹配，返回上下文、UTF-16 位置和分页结果。ProjectFilters 的 terminal_grep 在受限工程内逐行匹配，支持目录范围和管线，保留预算和输出截断。CodeSearch 供用户查找和替换，支持 Unicode 大小写、文件名和文件夹。三者都能处理尚未写入磁盘的编辑。Codex 的原厂 shell 使用独立工作区中的文件，允许用 rg 搜索和 PCRE2 正则。

## 工具内容

| 输入 | 原生文件 | 原始字节 | 直接依赖 |
|---|---|---:|---|
| [ripgrep 16.0.0](https://packages.termux.dev/apt/termux-main/pool/main/r/ripgrep/ripgrep_16.0.0_aarch64.deb) | libvfrg.so | 5,007,208 | libpcre2-8.so、libdl.so、libc.so |
| [PCRE2 10.50](https://packages.termux.dev/apt/termux-main/pool/main/p/pcre2/pcre2_10.50_aarch64.deb) | libpcre2-8.so | 475,144 | libc.so |

只取这两个 ELF，保留原始字节。Android 提供 libc 和 libdl。运行组件 15 的 ARM64 签名成品为 158,102,928 字节，比 14 增加 2,293,972 字节。未引入 Bash、GNU coreutils、Git 二进制、Node、glibc 或用户态发行版。工程 Git 数据和授权不随工作区文本镜像提供。搜索命令可用 `rg --version` 和 `printf 'vf123\n' | rg -P '^vf(?=123)'` 校验。

## 离线构建

`toolpack.py` 复用 `pack.py` 的受限文件提取、对齐、QA 签名及复核。pack.py 直接复用受审的工具输入，--tools-cache 指向以下缓存。无需生成工具 APK。原生文件、归档及授权输入的 SHA-256 均固定，未执行包管理脚本。输入目录需包含上表两份 .deb 原名和下列文件。

- [ripgrep 源码](https://codeload.github.com/BurntSushi/ripgrep/tar.gz/refs/tags/16.0.0) 保存为 `rg-src.tar.gz`。按其 Cargo.lock 的名称、版本和 checksum 校验 crates.io 对应的 `name-version.crate`。平台排除项和沿用已审文本的四项见 `credits`。归档中的工作区 MIT 声明逐份比对。关联库许可取覆盖集合，未假定每一项均静态链接。
- [PCRE2 10.50](https://github.com/PCRE2Project/pcre2/tree/pcre2-10.50) 的 [SLJIT LICENSE](https://github.com/zherczeg/sljit/blob/23d64b71b8f5fa51d774a01459770f7e1b68d371/LICENSE) 保存为 `sljit-LICENSE`。PCRE2 BSD 声明和作者名单取自同一 .deb。
- [Rust](https://github.com/rust-lang/rust/tree/1.100.0) 标签 1.100.0 和 1.100.1 的 `library/Cargo.lock` 保存为 `std-版本-library-Cargo.lock`。1.100.0 根目录的 COPYRIGHT、LICENSE-APACHE 和 LICENSE-MIT 增加前缀 `std-1.100.0-`。比对两版锁和声明，使用已审的 1.100.1 标准库补充声明及 NDK r30 材料。包内 `assets/tools/NOTICE.txt` 可直接解压查看。上游预编译文件没有完整对象链接图。

## 定向设备复核

使用已隔离的 ARM64 QA 主包、测试包和 Runtime 15，确保未装旧 Tools。通过 StudioAiChecks 分别运行 cli-proof-components、cli-proof-shell、cli-proof-write、cli-proof-rg-snapshot。前两项核对无旧下载项、真实 CLI 解析到的 rg 安装路径和 PCRE2 命中。写入项验证编辑、运行、撤销和重做。快照测试仅限测试 APK，在同机对比工程查询与直接子进程的成本。分别使用内置 triangle 和生成的 96 个源文件，不读取用户工程。每组 7 次，输出微秒中位数。先测首个 rg --version，单独报告子进程取消耗时。切勿将测试 APK 的执行方式作为主包新增执行入口。

## 更新兼容性

个人版的“检查更新”沿用同一个稳定 Release 和只描述宿主的 `vicofun-update.json`。新增 `vicofun-components.json` 作为同一条发布记录中限 32 KiB 的可选索引。仅沿用原有 GitHub 资产地址和摘要。根字段为 `schema=1`、所选宿主的 `hostSha256`、`runtimeSupport`（含 min、max、protocol）与 `components`。每行包含 id、assetId、packageName、versionCode、versionName、signerSha256、sha256、size、abi、protocol、minHost、maxHost、requires 和 distribution。版本范围均含端点。

- 仅提供 runtime 与 dsh，匹配 VicoFun-Runtime-ARM64.apk、VicoFun-DSH-ARM64.apk。需要同签、同宿主包名前缀、独立 UID 和 vicofun-signed 标志。该标志不能替代发布前授权审查。
- 运行组件从 15 起使用内置检索工具，协议 3。DSH 限已验证的版本 2 和协议 1。旧索引中的 tools 元数据会被校验并跳过。缺少完整索引时不能只凭 APK 文件名推断版本。升级时先检查现有 Runtime 与新宿主是否兼容。必须先升级组件时只提供同时兼容两代宿主的版本。
- 由用户选择并确认下载。下载和提交安装前复核，安装由 Android 确认。任务活跃时不自动升级，取消后下次检查重新读取安装状态。普通 QA 不开启正式渠道，Play 仍走 Play。合成菜单仅限 -PcliProof -PcliUpdateFixture。离线 RuntimeUpdateTest 参数为 HostQA74 RuntimeQA15 临时目录 QASigner ToolsQA1 RuntimeQA14 QASigner 及可选 RuntimeQA10。

## 个人版离线安装清单

构建主 APK 前，运行 `tools/cli_runtime/component_catalog.py --host <宿主包名> --signer <宿主签名证书SHA256> --abi arm64-v8a --runtime <已签名APK> --dsh <已签名APK> --out <生成的assets目录>/vicofun-components.json`。脚本使用 Python 3.11+、JAVA_HOME、ANDROID_HOME 和 Android Build Tools 36.0.0。QA 可用独立的测试宿主包名、证书和 `--abi x86_64`，只传 `--dsh`。

随宿主签名的离线清单只有 `schema`、`hostPackage`、`components`。每条记录包含 id、packageName、versionCode、versionName、signerSha256、abi、size、sha256、protocol。它没有下载地址，不能上传充当同名 GitHub 发行索引。用户在系统文件选择器中选入配套 APK，宿主按清单及实际签名、包名、架构、版本和受保护入口核验，禁止覆盖同版本或降级。仅在用户确认后提交 Android 安装会话。取消或失败后清理临时副本，用户选择的源文件保持原样。

离线回归可使用 `ComponentCatalogTest <清单> <宿主包名> <签名证书SHA256> <组件id> <ABI> <APK> <临时目录>`。沿用 RuntimeUpdateTest 的 apksig、Gson 和 OkHttp 类路径，在 android.jar 之前放入桌面 org.json。GithubReleaseTest 使用合成索引，不发起公网请求。
