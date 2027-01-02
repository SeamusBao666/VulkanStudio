# 个人 ARM64 工具和组件更新

手机与头显继续使用 Android 提供的 `/system/bin/sh` 和系统命令。工程终端、GitActions、审批和工程回写接口保持不变。原厂 Codex 运行组件 13 能独立运行。14 起可选用同签名的 Tools 1，无需在各 CLI 重复打包。工具包可单独安装。没有工具包时仍可用系统命令。不同设备的 toybox 命令以设备实测为准。

## 工具内容

独立包名为宿主包名加 `.tools`，最低 API 34，目标 API 36，协议 `toolsProtocol=1`。包内只有 ARM64 原生工具、授权文件和清单，无 DEX、网络权限、服务或启动器。`NativeTools` 核对包、签名、独立 UID、版本、协议及只读路径。Codex 的子 Shell 仅在临时工作区添加指向系统安装文件的 `rg` 名称，采用系统目录优先的 PATH。工程目录中没有执行文件。工具包可通过 Android 独立更新或卸载，建议先结束活动任务。新任务重新检查安装状态。工具包不保存工程、账号或历史。

| 输入 | 原生文件 | 原始字节 | 直接依赖 |
|---|---|---:|---|
| [ripgrep 16.0.0](https://packages.termux.dev/apt/termux-main/pool/main/r/ripgrep/ripgrep_16.0.0_aarch64.deb) | libvfrg.so | 5,007,208 | libpcre2-8.so、libdl.so、libc.so |
| [PCRE2 10.50](https://packages.termux.dev/apt/termux-main/pool/main/p/pcre2/pcre2_10.50_aarch64.deb) | libpcre2-8.so | 475,144 | libc.so |

只取这两个 ELF，保留原始字节。Android 提供 libc 和 libdl。QA 工具 APK 为 2,302,582 字节，加上系统提取的 ELF 共 7,784,934 字节，安装峰值、分配块和系统记账另计。未引入 Bash、GNU coreutils、Git 二进制、Node、glibc 或用户态发行版。工程 Git 数据和授权不随工作区文本镜像提供。搜索命令可用 `rg --version` 和 `printf 'vf123\n' | rg -P '^vf(?=123)'` 校验。

## 离线构建

`toolpack.py` 复用 `pack.py` 的受限文件提取、对齐、QA 签名及复核。仅允许独立 QA 包名或未签名个人预览。原生文件、归档及授权输入的 SHA-256 均固定，未执行包管理脚本。输入目录需包含上表两份 .deb 原名和下列文件。

- [ripgrep 源码](https://codeload.github.com/BurntSushi/ripgrep/tar.gz/refs/tags/16.0.0) 保存为 `rg-src.tar.gz`。按其 Cargo.lock 的名称、版本和 checksum 校验 crates.io 对应的 `name-version.crate`。平台排除项和沿用已审文本的四项见 `credits`。归档中的工作区 MIT 声明逐份比对。关联库许可取覆盖集合，未假定每一项均静态链接。
- [PCRE2 10.50](https://github.com/PCRE2Project/pcre2/tree/pcre2-10.50) 的 [SLJIT LICENSE](https://github.com/zherczeg/sljit/blob/23d64b71b8f5fa51d774a01459770f7e1b68d371/LICENSE) 保存为 `sljit-LICENSE`。PCRE2 BSD 声明和作者名单取自同一 .deb。
- [Rust](https://github.com/rust-lang/rust/tree/1.100.0) 标签 1.100.0 和 1.100.1 的 `library/Cargo.lock` 保存为 `std-版本-library-Cargo.lock`。1.100.0 根目录的 COPYRIGHT、LICENSE-APACHE 和 LICENSE-MIT 增加前缀 `std-1.100.0-`。比对两版锁和声明，使用已审的 1.100.1 标准库补充声明及 NDK r30 材料。包内 `assets/tools/NOTICE.txt` 和 `assets/tools/MANIFEST.json` 可直接解压查看。上游预编译文件没有完整对象链接图。

```powershell
python -B tools/cli_runtime/toolpack.py --input $inputs --runtime-notices $noticesZip --debug-keystore $testKeystore --out "$output/tools-test.apk"
python -B tools/cli_runtime/check_layout.py "$output/tools-test.apk"
```

## 更新兼容性

个人版的“检查更新”沿用同一个稳定 Release 和只描述宿主的 `vicofun-update.json`。新增 `vicofun-components.json` 作为同一条发布记录中限 32 KiB 的可选索引。仅沿用原有 GitHub 资产地址和摘要。根字段为 `schema=1`、所选宿主的 `hostSha256`、`runtimeSupport`（含 min、max、protocol）与 `components`。每行包含 id、assetId、packageName、versionCode、versionName、signerSha256、sha256、size、abi、protocol、minHost、maxHost、requires 和 distribution。版本范围均含端点。

- 仅接受 runtime、tools 和 dsh，分别匹配 VicoFun-Runtime-ARM64.apk、VicoFun-Tools-ARM64.apk 和 VicoFun-DSH-ARM64.apk。要求同签、同宿主包名前缀、独立 UID 和 `vicofun-signed` 标志。该标志不能替代发布前授权审查。Antigravity 只走 Google 官方渠道，不进入组件目录。
- 三个包均可声明空依赖。DSH 仅接受已核验的版本 2、协议 1，独立于 Codex。工具行也可明确要求运行组件最低版本（runtime ≥14）。QA13 不消费该搜索工具。宿主升级时先检查现有 Runtime 是否被新版接受，兼容则只提供宿主。必须先升级 Runtime 时，只提供同时兼容两代宿主的版本。无法确认安全顺序时不提供升级。没有索引时可在当前宿主手动选择缺失的旧版运行组件，不猜测其他版本关系。
- 手动选择并确认后才下载。下载和提交安装前复核，安装由 Android 确认。任务活跃时不自动升级，取消后下次检查重新读取安装状态。QA 合成菜单仅限 `-PcliProof -PcliUpdateFixture`，不提供 APK 数据。普通 QA 不开启正式渠道，Play 仍走 Play。离线测试见 `RuntimeUpdateTest`，在原 QA74 与 Runtime 11 参数及旧版反例后追加 Runtime 14 和 Tools 1 的 APK 路径。

## 个人版离线安装清单

构建主 APK 前，运行 `tools/cli_runtime/component_catalog.py --host <宿主包名> --signer <宿主签名证书SHA256> --abi arm64-v8a --runtime <已签名APK> --tools <已签名APK> --dsh <已签名APK> --out <生成的assets目录>/vicofun-components.json`。脚本使用 Python 3.11+、JAVA_HOME、ANDROID_HOME 和 Android Build Tools 36.0.0。QA 可用独立的测试宿主包名、证书和 `--abi x86_64`，只传 `--dsh`。

随宿主签名的离线清单只有 `schema`、`hostPackage`、`components`。每条记录包含 id、packageName、versionCode、versionName、signerSha256、abi、size、sha256、protocol。它没有下载地址，不能上传充当同名 GitHub 发行索引。用户在系统文件选择器中选入配套 APK，宿主按清单及实际签名、包名、架构、版本和受保护入口核验，禁止覆盖同版本或降级。仅在用户确认后提交 Android 安装会话。取消或失败后清理临时副本，用户选择的源文件保持原样。

离线回归可使用 `ComponentCatalogTest <清单> <宿主包名> <签名证书SHA256> <组件id> <ABI> <APK> <临时目录>`。沿用 RuntimeUpdateTest 的 apksig、Gson 和 OkHttp 类路径，在 android.jar 之前放入桌面 org.json。GithubReleaseTest 使用合成索引，不发起公网请求。
