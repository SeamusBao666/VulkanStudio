# Android 版 Codex 的源码与构建输入

VicoFun 0.19.0（versionCode 70）的个人自构建通过 `-PlocalCodex` 引入双 ABI 隔离服务。按[隔离服务构建说明](CODEX-ISOLATED-BUILD.md)生成和验证 JNI 库与许可材料，再按[设备回归](DRIVER-DEVICE-TESTS.md)区分个人包和测试包。公开仓库提供构建配方。常规构建和 Play 构建不包含原生 Codex。

下表列出 JNI 库与早期独立 PIE 探针共用的上游输入。探针只用于追溯源码与 ELF 检查，不安装、不启动，也不进入 APK。三种驱动的可用范围见[内置 Agent 驱动](AGENT-DRIVERS.md)。

## 可复核的输入

| 输入 | 本次固定值与来源 |
| --- | --- |
| [OpenAI Codex 源码](https://github.com/openai/codex/tree/rust-v0.180.0) | `rust-v0.180.0`，tag ZIP 注释指向 `cc8ab2ea5654c15673ca3095fee461c88429a0c3`。实际构建用 tar.gz，SHA-256 为 `fe7c2c5b7f594c902a23098c88529020372ad0f48227b2a01c16a15c7a6d115d`，与 Termux 配方一致。 |
| [Termux 源码配方和补丁](https://github.com/termux/termux-packages/tree/a388fb4a9aa7c97e8cdef802f4ef769503266aa8/packages/codex) | `a388fb4a9aa7c97e8cdef802f4ef769503266aa8`，脚本核对 ZIP 的 SHA-256 和提交注释。只读取补丁文本，不执行包脚本。 |
| [Android NDK](https://dl.google.com/android/repository/android-ndk-r27c-linux.zip) | Linux x86_64 r27c，`27.2.12479018`。本次下载 663987688 字节，SHA-256 为 `59c2f6dc96743b5daf5d1626684640b20a6bd2b1d85b13156b90333741bad5cc`。已对照 [Google SDK 索引](https://dl.google.com/android/repository/repository2-3.xml) 的长度和 SHA-1。 |
| [Rust](https://github.com/openai/codex/blob/rust-v0.180.0/codex-rs/rust-toolchain.toml) | `1.99.1`，编译器提交 `58cf8f9c35b355199727627d07ae34a4e2846d67`。保留上游 toolchain。两个 target 都以 API 34 为下限，与 app 的 minSdk 一致。 |
| [Google protobuf v31.1](https://github.com/protocolbuffers/protobuf/releases/tag/v31.1) | 上游 `code-mode-protocol/build.rs` 使用锁定的 `protoc-bin-vendored-linux-x86_64 3.2.0` 主机工具。本次对照官方 `protoc-31.1-linux-x86_64.zip` 的 `bin/protoc`，二者 SHA-256 均为 `caaf8517e57c57d34a7d6f0544172d9051abf58556aa35c70d3fb0d824b8cfbb`。工具只在 Linux 主机构建时使用。 |
| [V8 元数据来源](https://github.com/openai-oss-forks/rusty_v8/tree/90a65f887a0c0f048f3784afbcb320b373c8a2e0) | Cargo 解析 workspace 时要读取锁定版本的清单。脚本校验该提交的源码归档，为 Cargo 指向独立目录，省去 Chromium 子模块。构建前检查依赖树，V8 进入目标依赖时停止。 |

### 相对于上游的改动

[prepare.py](../tools/codex_android/prepare.py) 在新的解包目录中完成下面的通用准备。[isolate.py](../tools/codex_android/isolate.py) 另在独立目录中加入 Android JNI 和专用管道。升级时重新核验提交和归档哈希，逐处审查补丁并复测上游模型循环和工具协议。

1. 发布 tag 的清单已更新版本，但原 `Cargo.lock` 中有 182 个 workspace 包仍为 `0.0.0`。仅将这些版本改成 `0.180.0`，前后各核对整份锁文件的 SHA-256。第三方版本、来源和校验值不变。
2. 应用 `android-daemon-auto-start`、`android-managed-daemon`、`android-mxc-sdk-unsupported`、`core-config-disable-update-check` 四个补丁。前两项适配本 tag 的 `audience` 字段及更新逻辑上下文。Android 托管 daemon 的特权 socket 路径直接返回不支持，避免依赖 Termux 前缀。移除可选网络代理里对 Termux 证书文件的回退。
3. 独立构建遇到 `openssl-sys` 缺少 Android libssl。复用上游已锁定的 `openssl-src 300.6.1+3.6.3`，只对 Android 的 app-server-transport 启用 vendored。这样无需外部 Termux libssl。
4. 只构建 `codex-app-server`。没有引入 Termux 的可执行文件重定向、V8 或 cc 源码补丁。C/C++ 选项按目标三元组传入，避免污染主机构建。编译依赖树仍包含 Codex 核心、MCP 和扩展模块，不能由裁剪 CLI 推断这些能力已被隔离。

## 历史配方与当前构建的区别

早期使用 `build.sh` 的双参数路径编译独立 PIE，检查 Bionic 强导入符号、ABI、RELRO 和 16 KiB 页对齐。该模式不能提供 Android 应用间隔离，也不能证明 TLS 可用。当前构建运行 `isolate.py` 后将 `--isolated` 传给 `build.sh`，只打包经验证的 `libcodex_app_server.so`。具体命令、依赖清单、许可复核及各 ABI 结果见[隔离服务构建说明](CODEX-ISOLATED-BUILD.md)。

独立探针的证书发现依赖会探测 Termux 路径。当前隔离服务使用独立 UID，不能直接访问模型网络。编辑器负责[HTTPS、平台信任库和凭据](CODEX-RESPONSES.md)，并在授权范围内核对工具调用。临时线程的 `isolatedDynamicTools` 限制模型可见工具，操作系统隔离由 Android 服务提供。详见[管道协议](CODEX-RPC.md)和[证书测试](DRIVER-DEVICE-TESTS.md#android-tls-夹具)。
