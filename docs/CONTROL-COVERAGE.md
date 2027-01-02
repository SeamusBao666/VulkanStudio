# VicoFun 界面和发行构建验收

在根目录执行 `python -B tools/check_control_coverage.py --inventory ui.csv`。检查器按文件枚举直装版、Play 和 Review 共用的主程序源码中的监听器、菜单、工具栏、对话框和控件保护点。CSV 的每行给出源码位置和所属**类**的操作路径。控件工厂、回调和设置监听器都可能重复计数，动态菜单可能只有一处注册。这里的数目不能当作按钮总数或自动化通过率。源码候选变化、类未归类或动作名消失时检查失败。审查改动后再更新下列指纹。

`inventory=4e5e4598f54f7e343dcb8a31ad614250677746aa7895119782c97ced4a20157b`

普通任务从 `tools()` 发现分类，用 `tools(name=动作名)` 核对字段。界面兜底先 `ui_list`，取新的一次性目标，按返回的动作操作。翻页、窗口变化或手动操作后重查。只派发过点击、开始加载或出现面板都不证明业务完成。跨入口授权见[统一动作](AI-ACTIONS.md)和[四入口矩阵](AI-COVERAGE.md)。

| 类名 | 等价业务动作 | 怎么核对 | 本人、系统或仍有缺口 | 相关场景 |
|---|---|---|---|---|
| AiApprovals | - | 仅需审核或额外同意时显示，按请求号与所有者核对回应。自动放行不弹窗。取消、关闭和旧回调不能批准新操作 | 仅本人前台确认，拒绝受控点击。执行前仍复核授权和目标 | approval-manual approval-auto dispatch-browser |
| ComponentManager | - | 个人版在「更多选项」查看组件、安装后状态和许可。失败后可重连，不重发任务。清缓存后核对原件和已安装组件仍在 | 入口和弹窗受保护。安装、重连、清理和进入系统卸载均由本人操作，系统确认不可代办 | cli-proof-components ComponentManagerChecks |
| AcpPanel | - | 历史实验向导。个人独立组件、常规版和 Play 均不开放此入口 | 实验界面限本人选择和授权，禁止受控点击或代配对 | AcpWizardChecks（历史实验） |
| CodexLicenses | ui_list ui_click ui_input ui_scroll | 在关于页按标题或正文检索，逐页核对打包的许可、修改和同版源码说明。只读当前页的 licensePage | 缺失归档时显示错误，不读搜索框，不自动打开网址。复制由本人操作 | driver-licenses |
| FeedbackPanel | ui_list ui_click | 更多菜单可发现并打开空表单。表单打开后仅返回需要本人操作，不提供控件和正文 | 仅描述必填。选择附件、预览、提交、停止、导出和回执都在受保护窗口。不得代理外发 | feedback feedback-frame |
| StudioActivity StudioUi StudioControls | state view ui_list ui_click ui_long ui_input ui_scroll settings window fps help handoff | 从标题栏、底栏、更多、菜单、长按和对话框操作后复查页、窗口、勾选状态、实际语言与帧率 | 未注册窗口不派发。通用设置、运行信任和直装更新由本人操作。更新检查、下载、安装均不允许控制通道代点 | settings local flow entry more-menu awake |
| ProjectPanel Examples | projects new open rename_project save overwrite restore discard delete_saved samples sample | 切工程读新状态，再打开读文件。删除存档后检查列表及当前草稿 | 需要工程范围。删除需明确点名，含 Git 历史需本人。固定到桌面需系统确认 | rename managed projects flow deny switch pending |
| Tags DragSort | tag order projects samples | 查询标签、排序项和索引，再按页查顺序 | 全局标签修改只在相应授权内，未实测所有拖放位置 | flow |
| FileExplorer CodeSearch CodeEditor | list stat read find edit write select select_range selection tree mkdir move remove undo redo | 按工程回退/重做编辑事务，核对路径、偏移、版本、读回正文及选区 | 手改后重读。外部原件、替换资源需系统选取，私有文档有独立范围 | local flow search round draft-undo editorHistoryBoundaries editorHistoryShareImport |
| FileDiff TaskChanges | diff view state | 点文件名或文件树中的本轮改动，比较保存版和工作稿，检查新增、删除和净变化 | 还原前检查工作区，历史预览有长度上限。未遍历超大文本 | round local |
| AudioPreview | audio image stat | 就绪、播放和进度，图像另查像素 | 未测真实声音、解码错误和所有格式 | 静态核对 |
| LibraryPanel | library_list library_import library_remove | 固定版本与逐文件哈希，移除后再列清单、查存档 | 离线压缩包选择归本人。依赖、已改动文件或摘要不符不能强删 | sdk import custom bad remove full manual |
| SkillPanel | skill_list skill_read | 只查所选资料和授权引用。切工程清空范围 | 选择、附加、外部共享与私有文档管理归本人。未在真账号验证跨工程 | local switch |
| CapabilityReport | capabilities sdk_list sdk_search sdk_read | 核对返回报告及随包头文件 | 设备能力依赖驱动，未用头显 | JVM |
| DeviceRunner XrRunActivity | input stdin fps build run play execution_status pause resume stop clear log view tap frame vr | 区分仅编译、启动、退出码、标准输出和视口。暂停、手势后重读画面 | VR 需运行时与适用入口。未测真实 Vulkan 帧、双指、OpenXR、Spatial 和退出恢复 | round flow full git |
| RunFilePanel | output_list output_image output_stat | 本任务实例、已结束、路径和文件类型，核对字节数及 SHA-256 | 输出授权、选择输入、另存和原件交给本人。未授权旧实例不可见。未测真实视频或硬链接成功创建 | files |
| ApkManifestPanel ApkExportPanel | read edit write apk_status | 查看配置、声明权限、导出阶段与忙闲 | 签名身份、安装及覆盖交给本人。完整工程 APK 打包向导仍有人工步骤 | local |
| StudioTerminal | terminal_command terminal_pwd terminal_cd terminal_ls terminal_save terminal_tree terminal_grep terminal_head terminal_tail terminal_wc terminal_sort terminal_uniq terminal_diff terminal_pipe | 读当前目录、退出结果和实际编译日志。个人命令页记住滚动位置 | 个人终端、交互式系统 sh、历史不暴露。没有设备命令转发 | git round terminal shell |
| GitPanel | git_status git_branches git_log git_changes git_diff git_init git_add git_unstage git_commit git_create_branch git_switch git_restore_file git_restore open_git | 先查 revision，改动后核对本地选区、差异和分支 | 身份、凭据、推送与远端归本人。未实测提交、切分支、恢复及同步 | git source |
| WebResearch | tools web_search web_fetch | 公开搜索与阅读分开。拿到摘要不代表看过网页 | 媒体发送由本人选择。搜索实测止于模拟网络边界，未测 Exa 实际额度 | search entry |
| WebDock PersonalWindow | browser_open browser_navigate browser_reload browser_window browser_bookmarks browser_tabs | 新文档、模式、标签数、收藏编号、清理回执和关闭后继续 | 未分享的私人标签、暂停后恢复、登录与授权归本人。清理完成不代表证实所有第三方登录失效 | browser entry |
| BrowserWindow SharedPageView | browser_view browser_click browser_scroll browser_type browser_key | 最新画面只用一次。输入查实际内容，长按与普通点击分别检查 | 密码、支付、验证、被遮挡窗口停止，网站及 WebView 可拒绝 | core entry |
| CodexPanel ChatFeed AiMenus ReplySpeech | recall conversation settings diff ui_list ui_click | 当前授权历史、用量、朗读开关和语言。空闲时打开同一层的对话和三个 Agent 选项，核对禁用原因和选中标记。受控点击不能在对话和 Agent 间切换。实测切换开关，未播放真实语音 | 无套餐且未选连接时由本人选择供应商，登录、凭据管理、浏览器授权、后台套餐授权、用量管理和退出仅限本人操作。运行中驱动锁定。账号、费用、手选模型或输入模型 ID、切换接收方、历史授权、发送和停止由本人控制。支持本地模型的构建可查看许可，模型下载、导入、取消和删除由本人操作。隐藏进度不会取消传输，打开系统选择器不代表导入成功。未开放跨会话管理、删除历史或选声音 | settings round usage local driver-picker login-stop driver-ui-plan driver-account-models driver-ui-glm vendors picker download-cancel |
| AiExchangeDialog AiImage AiScreenshot | export_check handoff image | 本地生成并读回 ZIP、JSON 或 vkstudio，对比代码与资源。外发需另验 | 系统选取、收件人、附件、导入预览和应用由本人决定。未测跨应用往返 | flow |
| AgentAccess Assistant OperatorPanel StudioFunctions | state | 各渠道分别校验会话、权限、范围和撤销 | 审批、配对、登录和授权禁止代办。平台索引验证不代表系统调用方认证 | JVM manual pending |
| DeviceAccess PrivateScreen | - | 旧会话测试用类，正式入口和无线 ADB 传输已下架。浏览器的网页帧另列 | 不允许操控外部设备，不提供配对。排除未编译的驱动源码 | settings 和 APK 扫描 |
| StudioOperator TaskActions | tools ask_user done | 历史 Koog 用例检查过期指令、补充、审批取消、跨页继续。本地模型经 ADK 使用 4K 或 8K 对应的既有工具子集，不增加操作或授权，Chat 不调用工具 | 未覆盖正在运行的原生调用、全部取消竞态与真实供应商推理 | round managed pending switch deny |
| PlayPrivacy | - | Play 专有隐私和问题报告 | 涉及同意与外发，须本人。只编译 Play 变体 | 编译 |

## 复跑

仅在专用、无账号的 VulkanStudio_Git36，API 36、x86_64、emulator-5574。脚本启动前复核身份、账号数及包名。首次安装发现同名包会拒绝覆盖。测试会更改独立实验包内的工程和设置，请勿指向日用安装。只取消或检查审核窗，不点击同意。

```powershell
./gradlew.bat --offline -PcontrolProbe :app:assembleDebug :app:assembleDebugAndroidTest
python -B tools/control_probe.py --install --evidence build/probe
python -B tools/control_probe.py --evidence build/probe projects entry core full import custom bad remove
```

测试 APK 会用本地 NDK 编译 app/src/controlLabTest/probe.c。仅使用 `-PcontrolProbe` 时，应用沿用普通版逻辑，独立安装到 `dev.vklab.lab.atomtrial18`。测试脚本默认检查每次回执中的 `variant=standard`。同时指定 `-PcontrolLab -PcontrolProbe` 测试 Review 时，脚本必须加 `--expect-variant review`。首条测试包含交互式 sh 读回与退出、AI 工程工具和个人终端隔离、五家 API 设置、模拟 HTTPS 下载、双架构 Android 库、重命名、本地自测网页、模拟搜索和四轮工程验收。第二条含公开 example.org 页面和固定公开源码库下载，依赖网络。模型回复由测试提供，未连接付费服务。普通版不加这两个选项。要单独构建并排 Review 包可只传 `-PcontrolLab`。仪器代码属于 androidTest。不要把测试脚本或测试包交给正式用户授权运行。
