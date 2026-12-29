# Vulkan Studio 审核材料草稿

以下按免费、无广告、无内购的手机工具准备。提交前由发布者逐项核对真实配置、运营实体、审核访问范围和接收方的处理条款。不得提交虚假账号或尚未验证的测试结果。

## App access 英文说明

> No account is required for the local editor. On an Android 14 or newer phone, wait for the bundled SDK to finish unpacking. Tap Samples, choose Hello World, tap Run and review the native-code confirmation. Check the printed output, edit main.cpp in Code, and run it again. This works in airplane mode.
>
> For a graphics test on a Vulkan-capable device, open Samples and choose Dawn or First triangle. Run the project, inspect the viewport, then tap Stop. The editor and compiler remain usable without a headset. VR and spatial features require compatible hardware and runtimes.
>
> Clang, LLD and the SDK ship in the app. The compiler builds the selected project locally. The app loads the resulting native program on the device. Ordinary console programs use an isolated process. Graphics and spatial programs run under the app identity and may use app files, network access and previously granted permissions. Review code before running it. The editor does not update its own binaries from a separate server.
>
> The optional AI tab supports chat previews and an Agent. Chat previews require a user decision to apply changes. A user can authorize an Agent to read, edit and run a project. Manual approval is the default. A user can also choose automatic approval for authorized operations. To report a generated answer, tap Report reply, choose a reason, optionally enter or edit an excerpt, and submit the report. The privacy policy is available under About Vulkan Studio.

上文不含在线账号。另在 Play Console 的受限访问字段提供可复用、可跨地区使用、符合供应商条款的审核入口与英文说明。不能要求审核员自行付费或临时联系本人获取验证码。若没有合规测试方式，先解决该问题再送审。[登录要求](https://support.google.com/googleplay/android-developer/answer/15748846)

## 前台服务申报和录屏

视频展示真实操作、应用通知和停止方式。可用合成测试工程，遮住邮箱、配对码、邀请、密钥、设备地址和私人对话。链接须对审核员可访问。[官方申报说明](https://support.google.com/googleplay/android-developer/answer/13392821)

| 类型 | 英文用途与中断影响草稿 | 录屏过程 |
| --- | --- | --- |
| dataSync | The user sends a generation request and receives a streamed response. Interrupting the transfer may lose the pending result and require another request. The user can stop the transfer. | 自己发送合成问题，展示传输通知、切后台、回到应用收取结果，再启动一次并停止 |
| connectedDevice | A user pairs a computer or another phone for interactive project work over a network or ADB. Losing the connection interrupts the session and requires a new invitation. | 从应用的 MCP 页发起，另一设备连接，本人配对确认，演示授权内的查询，然后断开 |
| specialUse | The user starts a loopback MCP session with another app on the same phone. Switching apps is necessary to interact with the client. Closing the connection on every switch would prevent this workflow. Background project access is paused and execution permission is revoked. | 手机内客户端建立连接，切应用，展示后台访问暂停和通知，回到编辑器后由本人重新授权并关闭 |

## 数据安全核对表

下表是需要核实的处理路径。逐服务商判断收集、共享、临时处理和用户主动发起的例外。确认开发者与每个接收方的关系、用途、是否可选、传输加密、保留与删除。不能因开发者没有自建 AI 服务器而直接申报零收集。[数据安全表](https://support.google.com/googleplay/android-developer/answer/10787469) · [政策网页要求](https://support.google.com/googleplay/android-developer/answer/9859455)

| 路径 | 逐项检查 |
| --- | --- |
| 本地编译 | 工程、附件、运行副本和输出在设备上处理。SDK 随包交付。检查无联网时首次安装、拒绝权限和退出流程 |
| 用户发起的 Git 同步 | 自选 HTTPS 仓库收到版本协商数据和当次凭据，推送还包括提交历史、文件及作者信息。检查地址、认证失败、取消、远端留存与本地删除 |
| 公共资料与源码库 | 核对 Exa 检索词、网站请求、模型收到的文字和媒体范围。确认取消后不再发送、直接读取不经过 Exa、本地 ZIP 可离线导入。按手动和自动两种模式核对下载、加入草稿、动态库 ABI、许可证和哈希。 |
| 账号和模型 | 核对登录标识、邮箱、OAuth 端点、API 访问凭据和模型用量。核实是否实际提供 Studio 账号创建功能，并按实际情况确认账号删除要求 |
| 内置浏览器 | 分开核对本人浏览和启动视觉 Agent 时网站及模型接收的内容。验证私人标签授权、书签、清理和停止后的撤权。 |
| AI 请求 | 消息、历史、代码、日志、技能文档、截图和图片。分别检查无附件、用户选中、Agent 按任务读取三种路径。核实各服务商的数据使用与保留条款 |
| 文件和外部助手 | 区分用户指定的系统分享、同设备 AppFunctions、局域网 TLS、ADB 与回环连接。核实接收方权限和断开后的留存 |
| 相机、语音和空间输入 | 核实手动运行中的授权与撤销，系统听写、系统朗读及特定项目可能发出的数据。不要把权限声明直接作为数据收集结论 |
| 内容举报 | 用户主动提交的原因与可选文本、随机回执、服务器接收时间、代理处理的网络信息。确认 30 天删除任务与托管商日志配置 |
| 安全和内容 | 对话提示约束和举报入口已接入。用合成数据分别验证各模型的拒绝、安全审阅和处理举报流程。提示词本身无法保证所有模型均会阻止违规内容 |

## 测试记录模板

每轮记录测试日期、版本码、设备和系统、操作、预期结果、实际结果、测试者反馈、修复提交及复测结论。重点验证安装、切换中英文、断网编译、导出后重新导入、停止和切项目、前后台授权失效、关闭编辑器、拒绝权限、举报成功与失败。按真实结果汇总封测反馈。

## 参考依据

审核重点包括本地原生代码的来源和权限、生成内容处理、已有账号用量入口和品牌许可。详见 [设备与网络滥用政策](https://support.google.com/googleplay/android-developer/answer/16559646)、[生成式 AI 适用范围](https://support.google.com/googleplay/android-developer/answer/14094294)、[应用内举报](https://support.google.com/googleplay/android-developer/answer/13985936)、[支付规则](https://support.google.com/googleplay/android-developer/answer/10281818) 和 [知识产权](https://support.google.com/googleplay/android-developer/answer/9888072)。
