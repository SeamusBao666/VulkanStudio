# Codex 隔离服务的 Android 原生构建

本页记录 2026-12-30 的本地构建。公开仓库只保留代码和构建配方。个人本地调试包只加载一种桥接实现，即 Android 隔离服务中的 `libcodex_app_server.so`。上次的 [PIE 探针](CODEX-ANDROID.md) 仅用于追溯构建输入。服务加载、模型请求和工具成功执行要分别验证。

## 复现

输入沿用 [原生构建实验的版本、下载哈希和补丁清单](CODEX-ANDROID.md#可复核的输入)。包括 [OpenAI Codex rust-v0.180.0](https://github.com/openai/codex/tree/rust-v0.180.0)、[Termux 配方 a388fb4](https://github.com/termux/termux-packages/tree/a388fb4a9aa7c97e8cdef802f4ef769503266aa8/packages/codex)、Rust 1.99.1、Linux NDK r27c 和 API 34。用 Linux x86_64 或 WSL2，从仓库根目录执行。需要 Python 3.12、Git、C/C++ 工具链、CMake、Perl、make、pkg-config 和 libclang。先将 `ANDROID_NDK_HOME` 指向核验过的 Linux NDK。在不携带密钥的独立环境中构建。

```bash
set -eu
rustup toolchain install 1.99.1 --profile minimal \
    --target x86_64-linux-android,aarch64-linux-android
trial=$(mktemp -d)
export CODEX_LICENSE_CACHE="$trial/license-inputs"
python3 -B tools/codex_android/license_inputs.py "$CODEX_LICENSE_CACHE"
python3 -B tools/codex_android/prepare.py "$trial/cache" "$trial/work"
python3 -B tools/codex_android/isolate.py "$trial/work"
bash tools/codex_android/build.sh "$trial/work" "$PWD/build/cx30/out" --isolated
```

如已运行 `prepare.py`，可直接对同一工作目录运行一次 [isolate.py](../tools/codex_android/isolate.py)。它检查锁文件和待修改文件的 SHA-256，在新目录 `isolated` 应用改动，拒绝覆盖。更换源码时新建目录重做。首次联网获取原始归档、锁定依赖和额外的上游许可原文，完整缓存可设 `CARGO_NET_OFFLINE=true`。本次用已有缓存离线构建原生库，另从公开上游补查许可。用 `cargo tree --locked` 核对依赖，再用 `--frozen` 构建单个 App Server 库。没有打包 TUI、V8、CLI 或 Termux 程序。

个人构建显式使用 `-PlocalCodex` 构建双 ABI debug 变体，禁止用于 Play 和对外分发。Gradle 核对每个 ABI 的 `elf.txt`、库文件长度、SHA-256 和 [固定哈希](../tools/codex_android/android-lock.json)，再把库和许可材料打进 APK。必须使用可信的本地构建输出。APK 签名、库哈希、包内许可文件和 ZIP 页对齐需要独立复核。仅限已退出账号的测试模拟器可另加 `-PdriverTest` 使用并排包名。

## Android 适配范围

* [studio_jni.rs](../tools/codex_android/studio_jni.rs) 给上游 `codex-app-server` 增加 Android 专用 `cdylib` 入口。每个进程只允许调用一次 `CodexIsolation.start(stdin, stdout, request, response)`。四个整数是宿主移交的匿名管道端，前两个成为标准输入和输出，后两个供模型请求写出、响应读入。JNI 不接收命令行、路径、令牌或配置文件。上游仍由 `run_main_with_transport_options` 启动 stdio RPC，并负责模型循环、工具调用和响应解析。
* 使用只读的 `/system` 作为 Codex 主目录。上游要求绝对可执行路径，传入不存在的 `/system/vicofun-no-exec`。跳过用户和工程配置、持久历史、插件启动任务及信号处理，关闭更新、遥测、反馈、远程控制、Shell、插件、Hooks 和网络搜索等功能。严格配置解析失败时终止。安装 ID 只在进程内生成，SQLite 复用上游的单连接内存池和原有表迁移。上游其他模块仍可能探测系统路径，文件与网络隔离依赖 Android 的受限 UID。
* [studio_pipe.rs](../tools/codex_android/studio_pipe.rs) 替换 Android 的 `ReqwestTransport` 出口。非流请求拒绝。仅接受固定的 `studio` 提供者发往占位地址 `POST https://vicofun.invalid/v1/responses` 的流请求。只有单行 JSON 请求体进入管道，不传 URL、标头或凭据。禁用 WebSocket、请求重试和断流重连。实际目标、授权、外发数据校验和 TLS 都由编辑器负责。Rust 库不需要 Termux 证书，测试宿主证书信任仍是独立验收项。
* 每个 SSE 事件的 JSON 数据独占一行，结尾是状态为 `completed` 的 `response.completed` 和一个空行。收齐一轮后才交给原版 SSE 解码器。非法事件、失败、提前断流或缺失终止标记时废弃通道。该做法增加单轮峰值内存和首段可见延迟，避免向工具循环交付半轮参数。调用 ID、推理状态及工具回传沿用上游序列化。

## 隔离与生命周期要求

只允许非导出的 `android:isolatedProcess` 服务在核对受限 UID、编辑器私有目录不可访问及 IPv4/IPv6 建连权限受限后装载库。JNI 本身不能建立系统沙箱。禁止在编辑器进程或同 UID 子进程调用。宿主只提供本轮所选上下文和获准调用的工具，拒绝其他 RPC 及模型请求。使用 [实验性 isolatedDynamicTools](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/app-server/README.md#isolated-dynamic-tools-experimental)，同时要求 `ephemeral: true`、`environments: []`、显式指令及无额外能力根。回包确认隔离后才可开始任务。实际动作始终由 Studio 的统一执行器核对授权、工程与版本。受管 Hooks 与本地禁用项冲突时由上游拒绝启动。

工具集在单个线程内固定。停止、撤权、切换模型或任务结束时关闭管道，销毁服务进程。新任务由宿主重新装入所选历史，不调用 `thread/resume`。禁止复用上一任务的凭据或外发授权。没有 SIWC 准入、无可用协议、无法确认 UID 隔离或缺少签名库时应明确不可用。

JNI 返回值 0 表示正常停止，1 表示重复调用或无效 fd，2 表示标准流重定向失败，3 表示模型通道已被占用，4 表示工作线程未成功完成，5 表示运行时启动失败，6 表示强制退出。7、8、9 和 10 分别表示输入无效、权限不足、找不到资源和其他错误。进程异常退出也可能没有返回值。

## 原生产物

[check_elf.py](../tools/codex_android/check_elf.py) 要求 ELF 类型为 DYN、无解释器、仅导出指定 JNI 入口和已核对的依赖回调，核对 PT_LOAD 至少 16 KiB 对齐、RELRO、立即绑定、非可执行栈、无可写代码段、动态依赖和 API 34 强导入。两种 ABI 都只依赖 `libc.so`、`libdl.so`、`libm.so`。导出回调来自 bzip2-sys 0.1.13 和 arm64 的 blake3 1.8.2。静态检查不能代替在 16 KiB 页系统上的运行验证。

另以 NDK 最小 C 共享库验证检查器。两个 ABI 的正确入口与 16 KiB 对齐样本都通过。入口名错误、额外导出、仅 4 KiB 对齐、ABI 传反四种样本在两个架构均被拒绝。在同一份已准备的上游源码上重跑 `isolate.py` 至独立目录，逐文件比较结果一致，再对该目录运行时拒绝覆盖。

| 选项 | ABI | 字节 | SHA-256 | 强导入 |
| --- | --- | ---: | --- | ---: |
| 基线 | x86_64 | 373329832 | `55948e5d19a76b2d7fb189e441f6390a419ca0d828efc2c7828776815f23a462` | 243 |
| 基线 | arm64-v8a | 310726968 | `d777dd7e9ad8adc5c10281228fec3260c43e75617a0d55aa1ab7486a679bc1c5` | 242 |
| RELR | x86_64 | 342814704 | `4a935ca0b14e7c155f0a8dfbb01f7ca18cb94224d32b10e3d1d663f27f25b87b` | 243 |
| RELR | arm64-v8a | 302961024 | `9e8c82af9380737405e7afabe97700e914bbf446d30ae0f096e8dd19fdc4f609` | 242 |

隔离服务默认使用 RELR。两组都用 `opt-level=0`、32 个 codegen units、关闭 LTO 并剥离符号。默认链接时增加 `--pack-dyn-relocs=relr` 和 `--icf=safe`，两个库合计减少 38281072 字节。设 `CODEX_RELR=0` 可在独立输出目录复测基线。全量 `opt-level=s` 试验因主机内存压力提前终止，没有产出计入本表。以上为库文件大小，APK 实际结果须以签名包为准。路径或构建环境不同可能改变哈希。

## 许可材料

每个 ABI 的 `assets/codex-licenses/<abi>/` 保留上游 `LICENSE`、`NOTICE`、`Cargo.lock`、`dependencies.txt`、`elf.txt` 和 `notices.zip`。x86_64 和 arm64 的普通及构建依赖清单各 966 和 965 行，含主机工具。不能将这份清单直接当作最终链接清单。

[license_inputs.py](../tools/codex_android/license_inputs.py) 只下载固定提交的公开文本和锁定的 Ratatui crate，检查 SHA-256。[notices.py](../tools/codex_android/notices.py) 离线验证 crate 和 Git 来源，保留原有 `index.tsv` 及 `texts/` 下 498 份直接命中的声明，补完后共 508 个去重文本。两种 ABI 的 `missing-originals.txt` 各保留 72 项原始缺口，`supplements.json` 逐项记录来源和证据。此前未解决的 18 项中，17 项现已找到对应版本的上游原文，包括 9 个 `protoc-bin-vendored` 主机构建依赖。

| 数量 | 补充依据和限制 |
| ---: | --- |
| 60 | `upstream-revision` 逐项对照 Cargo 仓库地址及 crate 的干净提交，读取 24 个提交上的固定许可文件。包括 [Inflector 的 BSD-2-Clause 原文](https://github.com/whatisinternet/inflector/blob/a4a95eac75043f4bffb127c7c8ec886b5b106053/LICENSE.md) 和 [schemafy 的 MIT 声明](https://github.com/Marwes/schemafy/blob/5f835025d16d691f168315dda93efc52ae1e4e5e/LICENSE)。 |
| 11 | `standard-form` 使用声明允许的 Apache-2.0 标准正文和附录。仍须确认这些项目的专有声明和 NOTICE。 |
| 1 | `review-needed.txt` 保留 [debugserver-types 0.5.0](https://github.com/Marwes/debugserver-types/tree/d444f163123af5b4fbce7375d1afead7e9b8a224)。该提交有 MIT 声明和作者信息，没有 Rust 封装部分的独立许可全文。它通过 starlark、codex-execpolicy 进入依赖图。须核对最终链接范围，必要时向上游取得明确的版权和许可文本。 |

该 crate 内 `src/schema.json` 统一 CRLF 为 LF 后与 [Microsoft DAP v1.34.0](https://github.com/microsoft/debug-adapter-protocol/blob/a62c4164506dad981bbccd4d278c584255f1b5b8/debugAdapterProtocol.json) 完全相同。保留原始与归一化哈希、[该版许可](https://github.com/microsoft/debug-adapter-protocol/blob/a62c4164506dad981bbccd4d278c584255f1b5b8/License.txt) 和 [Microsoft 提供的 MIT 文本](https://github.com/microsoft/debug-adapter-protocol/blob/331d48971b70b3e5c825760b43e389ca5671d347/License-code.txt)，区分代码和文档。该材料只用于追溯协议部分。另将 OpenAI NOTICE 所引 Ratatui 的 MIT 原文按锁文件校验后记录在 `ratatui.json`。

12 个明确声明 MPL-2.0 的包对应 11 个源码归档。`sources.json` 记录包名、来源和哈希。解开 `notices.zip` 后，在 `sources/` 中可直接取得未经修改的十个 .crate（按 tar.gz 解包）及 nucleo 两个包共享的固定提交 tar。再分发前应向接收方明确说明源码获取方式，并核实实际编译源码、修改、版权声明及适用范围。依据见 [MPL 2.0 第 3 节](https://www.mozilla.org/en-US/MPL/2.0/)、[Apache 2.0 第 4 节](https://www.apache.org/licenses/LICENSE-2.0)、[MIT](https://opensource.org/license/mit) 和 [BSD-2-Clause](https://opensource.org/license/bsd-2-clause)。还需核对内嵌代码、Rust/NDK 运行时、上游修改标记和 NOTICE。**本轮不对外分发原生库或含库 APK。**

只更新许可时，沿用原构建目录中的 Cargo 缓存，保持上面的 `CODEX_LICENSE_CACHE` 已准备并导出。缺少该环境变量时只能生成旧的离线证据集，不能复现下表。以下命令不编译或改写原生库。

```bash
export CARGO_HOME="$trial/work/cargo"
for abi in x86_64 arm64-v8a; do
    python3 -B tools/codex_android/notices.py "$PWD/build/cx30/out/$abi"
done
python3 -B tools/codex_android/verify_notices.py build/cx30/out
```

[verify_notices.py](../tools/codex_android/verify_notices.py) 对照 `android-lock.json` 核对六个文件的哈希，并检查 CRC、直接命中的索引和正文、补充引用、源码成员及哈希。本次从空缓存重新获取公开许可输入，在独立目录离线重生成两份归档，结果与下表完全相同。Windows 和 WSL 校验均通过。改动 ZIP 单个字节或输入错误的许可文本均被拒绝。ZIP 压缩工具版本变化可能影响整个归档的哈希，重新固定前应先核对差异。

| ABI | notices.zip 字节 | SHA-256 |
| --- | ---: | --- |
| x86_64 | 1400857 | `2413e1d85b15303e7d0bb4035b053938e7d0d6554d0b52a6c94a263c15773600` |
| arm64-v8a | 1400837 | `4180c71616a1056733a8c638a2d3d30dca665c98b32e3d6d3e06550331fbd793` |
