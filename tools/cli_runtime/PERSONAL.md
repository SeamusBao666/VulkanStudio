# 个人 ARM64 候选版 97

主包为 dev.vklab.lab 0.19.4（97）。主包与组件都要求 Android 14 及以上，目标 API 36。组件由同一发行证书签名，使用各自的 UID。系统安装目录保存只读原生文件。主包负责账号、模型、工程、副作用审批及短期任务凭据。独立组件不接收账号密钥。没有 Termux 安装步骤。

| 选择 | 所需包 | 用途 |
| --- | --- | --- |
| ADK | 仅主包 | 默认 Agent，保留原有模型、工程终端与审批 |
| Codex CLI | .runtime 15 | Codex 0.180.0、ripgrep 16.0.0 和 PCRE2 10.50，使用系统 shell |
| DeepSeek Harness | .dsh 2 | Node Bionic、DSH SDK 0.4.0-rc.2 和 pi-ai 1.12.0，文本及工程工具 |

从 95 升级时先覆盖安装主包，再更新 Codex 运行组件至 15。已装的 Runtime 15 和 DSH 2 可原样使用。若以前安装了 Tools 1，管理组件将提供旧包的系统详情和许可导出，升级运行组件后可自行卸载旧包。没有安装过旧包时不显示这一行。

在编辑器保存工作并结束当前任务。打开“更多选项 → 管理组件”，查看安装状态和版本。可选择本地配套 APK，或在发行索引上线后检查下载。安装需本人确认。系统可能先要求允许此来源，用户也可以直接使用 Android 文件管理器安装。本候选版尚未发布到 GitHub Releases。

选择模式不会打开组件或修改模型。首次发送时连接所选组件，必要时 Android 会短暂显示组件窗口。组件连接失败后，可进入「管理组件」选择对应组件并点「重新连接」。重连不重发任务。检查草稿及上次操作的实际结果后再继续。

主包内的组件清单不含 URL。导入核对包名、签名、版本、ABI、协议、长度、SHA-256 和受保护入口。网络更新沿用签名与受保护服务检查以及配套发行索引。每次打开管理页都会重新查询 Android 包状态。系统接收安装会话不表示安装已完成。不做静默降级。签名不匹配时先核实来源，不能用 QA 包覆盖个人包。

“管理组件”提供许可导出、系统应用信息和安装缓存清理。单独卸载组件会清除该组件的私有数据。主包工程、账号及其他组件保留。用户手选的原 APK 仍在原目录。删除本地模型按该页引导使用模型设置。只卸载主包会留下其他 APK，如要全部移除请先逐项处理。卸载主包或旧 QA 前先导出需要保留的工程，安卓不会自动合并不同包名的应用数据。

## 构建和验收

准备已校验的 ARM64 编译工具链及本地推理库。分别按 [Codex 构建](README.md)、[检索工具与清单](TOOLS.md)、[DSH 构建](dsh/standalone/PACKAGING.md) 和 [DSH 许可](dsh/notices/README.md) 生成配套组件。先由本机获准的个人签名流程签署组件，再按实际成品生成清单。正式主包必须包含 runtime、dsh 两个条目。不要将密钥、签名输入或本地清单作为通用测试数据提交。

~~~powershell
$flags = @('-PphoneArm64','-PlocalCodex','-Plocal4b','-PcliProduct')
$catalog = (Resolve-Path $env:VICOFUN_COMPONENT_CATALOG).Path
.\gradlew.bat @flags "-PcomponentCatalog=$catalog" :app:assembleRelease
~~~

签名主包前核对 assets/vicofun-components.json 与输入完全一致。签名后复核 appId、版本、证书、ABI、16 KiB 对齐和 APK 摘要。每次更改或重新签署组件都要重新生成清单。QA 使用不同应用 ID 与证书，需单独生成 QA 清单。在专用模拟器使用 -PcliProof -PcliFlashProof -PdshStandalone 及 QA 清单构建测试 APK。cli-proof-components 只在未安装 DSH 且本应用外部 files 目录有匹配的 cli-proof-dsh-v2.apk 时执行真实导入并取消，其余情况只验离线状态与菜单。安装及权限确认留给用户。

DSH 支持 DeepSeek、OpenAI API、Claude、Gemini 和国内 GLM 普通 API。Codex 使用 Responses，支持 OpenAI、DeepSeek 和国内 GLM 普通 API。GLM Coding Plan 是独立接入方式。已接入的 ChatGPT 订阅授权由主包保管，使用 ADK 或 Codex，DSH 的订阅事件适配尚未完成。未知的模型能力需要通过实际厂商服务核对。不会把 API Key、订阅凭据或模型互换。

当前用途限个人验收。对外发布前应复核 Codex 清单中未关闭的分发项，以及实际 helper 静态链接来源和许可。正式分发索引与离线内置清单用途不同，生成方式见 [检索工具与清单](TOOLS.md)。
