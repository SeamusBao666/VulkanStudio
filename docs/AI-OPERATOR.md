# 用文字或语音指挥 Vulkan Studio

Vulkan Studio 0.17.1-preview 使用常规版包名 `dev.vklab.lab`，可从同签名的 0.12.0 至 0.16.0 常规版直接升级。保留原应用和数据，安装时选择更新。独立实验版 `dev.vklab.lab.operator` 的工程可用 ZIP 分享到常规版再另存。登录和对话不会跨包迁移。

「内置 AI」提供 Agent 和对话两种模式。「分享导入」用于手动交换文件与文字。「MCP」连接安卓本机和电脑 Agent。「AppFunctions」显示系统调用能力和参数。详见[使用说明](../README.md#ai-和工程交换)。

MCP 在初始化响应的 `instructions` 里附一次简短的通用开发说明。是否提供给模型由客户端决定。说明不含需求、工程名或源码。允许读取后，可用 `request`按需读取需求和开发参考。工具可按需组合，直接操作工程时无需返回分享用的 JSON 文件。

内置 AI 在手机上执行，访问模型时需要联网，无需电脑。

点「内置 AI ▾」打开提供方菜单。GPT 已接入，其他选项标有「待接入」。点输入框上方的齿轮进入当前提供方的设置。GPT 设置可管理 ChatGPT 账号、用量与额度和记住对话。

- 模式和模型在输入框上方直接选择。「对话」只生成回复或工程预览，点「应用到编辑器」才会写入。代码、截图、日志按勾选发送。若开启记住对话，仍可能附带最近的文字问答。
- 「Agent」能按本轮授权读取工程、修改并运行。默认「手动审批」在改草稿与编译运行前分别询问。取消操作会结束本轮并保留已完成的步骤。
- 点「手动审批」可改选「自动审批」。每轮开始仍需授权，覆盖、删除存档或丢弃草稿仍需单独确认。退出账号或重启应用后恢复手动审批。此选择不影响 MCP 和 AppFunctions。

## 使用 Agent 一起工作

图形工程在「工程」「示例」「代码」「AI 对话」四页共用同一个视口。竖屏时上方看画面、下方切页。横屏宽度充足时左侧看画面、右侧切页。点「收起」可以给当前页面腾出空间，切页后保持收起，点「展开」即可恢复。也可以让 AI 收起或展开视口。运行中的程序收起后会暂停，点播放按钮继续。

1. 启动后进入「AI 对话」。选择 Agent 并登录 ChatGPT，输入指令或点麦克风，核对文字后点发送箭头。
2. 阅读本轮授权，按需勾选访问其他工程或语音朗读，点「允许执行」。对话中会显示进度、实时回复和运行结果。
3. 切到「代码」继续编辑、看预览或浏览其他页面。状态条显示当前步骤和时间，点它可以回到对话。触摸和系统返回键不会取消任务。点输入框底部的「暂停」可以在下一步前等待。已发出的请求和已开始的编译可能继续，暂停期间仍计时。点「继续」恢复，或点「终止」并确认。
4. 随时在同一输入框追问或补充，例如「现在改到哪了？」「再快一倍，别动背景」。已执行的操作保留。模型还在回复时，应用会等这次回复结束，丢弃其中待执行的动作，连同补充重新请求。编译或试跑中的补充在下一步处理。多条补充按发送顺序合并。
5. AI 需要你做选择时，会在对话中提问。点一个选项即可发送，也可以自己输入或口述回答。等待时不会继续发模型请求，同一任务的授权和计时仍然有效。
6. 人和 AI 共用草稿与运行窗口。手动修改会同步给 AI，涉及同一文件的写入需要先重读。改动仍可能冲突。AI 修改后若工作区没有再变动，可点「还原草稿」回到本轮修改前或最近同步到的手动版本。另存的工程会保留。

可以先试两条指令。

> 新建一个叫「成绩统计」的工程。用 main.cpp 和 stats.hpp 计算 10、20、35 的平均值并打印。运行后检查输出，如有编译错误就修复，把结果另存为新工程。

> 从第一个三角形示例开始，把三角形改成橙色。先试跑，看截图确认颜色，最后让程序保持运行。

如果只问「当前工程的渲染入口在哪」，智能体可以查找源码、定位并回答。无需切换到其他交互模式。

### 对话历史

「对话历史」按整段会话分组。比如先说「让盒子变色」，任务结束后再说「变快一倍」，会得到一段两轮的对话。在任务中追加的要求和对 AI 提问的回答属于同一轮。当前会话可以直接上滑查看。重开时先显示最近 12 轮，顶部可以继续加载更早的内容。

「GPT 设置 → 记住对话」默认开启。关闭后，新问答只在当前页面保留，不再自动附带历史，也不会删除旧记录。已实际执行过步骤的任务若被终止、超时或遇到错误，会保存中断记录。点「继续任务」可填入续做指令，确认发送并重新授权后，AI 会根据记录核对当前工程。未执行任何步骤就取消的请求不写入历史。

点「新对话」会清空当前聊天框的上下文，已经保存的对话仍在历史列表里。点一段记录可以查看、继续或删除。继续旧对话会将它关联到当前工程，请核对顶部的工程名。恢复对话不会恢复当时的文件版本。

### 查看当前文件的未保存修改

在「代码」页点文件名，依次切换「编辑 → 内联对比 → 上下对比 → 编辑」。长按文件名仍可打开文件列表。内联对比把删除行标红、新增行标绿。上下对比的上半部分显示原文，下半部分显示当前草稿。用左右箭头跳到上一处或下一处修改。点「编辑」可直接回到原来的光标和滚动位置。

对比范围是当前文件从上次保存到现在的全部修改，包含手改和多轮 AI 修改。自动暂存草稿不会重置对比，点「保存」后以新存档为准。还没有存档的示例副本会标明「本次打开时」，重新打开未保存草稿时以当时载入的内容为准。新建的文件会标记为新增。

对比只在手机上计算，不发送模型请求。为控制内存和耗时，大范围重写可能合并为一块，超过 25 万行的文件只显示提示。单行超过 2,000 个字符时截短预览，原文件不受影响。

### 查看单轮 AI 修改与还原草稿

- 在对话结果下点「查看修改」，选择文件。代码页文件名旁的「AI」也能打开最近一次 AI 修改快照。保存工程后，聊天中的快照仍然保留。
- 「还原草稿」只针对最近一轮可还原的任务，恢复任务开始前的工程草稿、打开的文件、标准输入和帧率。执行中同步了手动编辑时，恢复到最近一次同步手改后的版本。任务结束后又改了工程、标准输入或帧率，应用会阻止还原。已保存的工程和聊天历史会保留。
- 显示的是 AI 修改时的快照。你与 AI 交替编辑同一文件时，记录会标记手动编辑，之后只对比最近一段 AI 改动。跨工程打开其他草稿会重置本轮比较。代码页展示当前工作区最近一次修改，对话历史可查看保存过的预览。
- 预览按行近似对齐，较大的重写会合并显示。每行最长展示 500 个字符，单文件超过 512,000 个字符或二进制资源只标操作类型。历史每轮最多保存 64 个文件条目和约 12,000 个字符的差异片段，不能当作工程备份。

### 用量和上下文

「用量」固定在对话页顶部或当前任务进度旁。点它可以打开 [ChatGPT 的用量管理](https://chatgpt.com/settings/usage)，登录同一账号查看可用额度和应用限额。超额错误下方也可直达。每次任务显示发起的推理请求数。若服务返回 Token 统计，会显示输入、其中的缓存输入和输出。部分或全部缺失会注明，不能据此推算套餐余额。

助手优先按关键词和路径搜索，默认读取 1,800 个字符，也可以按行号定位、分段查阅。简单修改可以同一步试跑。日志默认保留头尾和关键诊断，重复输出只提示是否变化。工程示例清单、详细操作、较早历史和具体修改按需查阅。

### 任务边界

- 请只授权可信任务。授权包括在本地编辑、另存、编译并运行程序的能力。控制台程序在隔离进程执行。编译器能读取应用文件，图形或 VR 程序与 Studio 共享 UID，可访问应用文件、工程和网络。工具的路径检查和存档规则只约束编辑操作，无法隔离这类原生代码。
- 内置 AI 沿用现有 ChatGPT 登录和模型选择。一次任务可多次请求模型。每一步只接受一个符合参数规则的 JSON 指令，执行后把真实结果交给模型。源文件、目录名、工程名、日志和运行截图可按需发给模型。语音识别和朗读取决于设备的系统服务，服务也可能使用网络。
- 普通提问保留运行中的程序。助手可以按需看视口、连续点击或拖动、长按、暂停、恢复和停止。修改源码、重新编译或切换工程仍可能结束原来的运行。点输入框的「+」可让第一条消息带上视口截图或本机图片。
- 图形试跑默认取图后停止，也可只查日志或保持运行继续交互。只有文本模型时可用运行诊断继续，无法验证画面。用户明确附加的首张图片仍需要支持图片输入的模型。
- 内置任务最多 20 次推理、6 次附图请求。单次上下文上限 48,000 个字符，累计文本含操作说明上限 160,000 个字符。字符限制与 Token 计数不同。连续三次指令错误或第三次读取完全相同的结果会终止任务。外部控制最多 100 条指令，两者均限 15 分钟、5 次编译运行。
- 内置任务切到后台或手动打开另一工程后会在步骤之间等待，回到原工程后继续。进程退出可能丢失尚未写入的进度。外部连接切后台时保留限时配对，暂停数据访问并撤回执行授权。
- 开启「记住对话」后，需求、补充、答复、用量和差异预览加密保存在手机。首步通常取最近约 1,200 个字符的问答，后续约 640 个，可主动回查。截图、整份工具日志不会随对话历史自动发送。点「新对话」可解除当前历史关联。
- 内置助手可以发起同名覆盖、工作区恢复、存档删除和目录树删除，这些操作会先显示确认框。其他存档与标签管理需要单独勾选授权。可指定工程格式导出、分享、替换某个资源、试听音频、查看工程图片和 OpenXR 能力。交给系统选择器后任务结束，选择文件或接收方仍由用户完成。

## 直接连接 Studio MCP

MCP 服务自 0.15.0 起可直接在 Studio 内运行。兼容客户端可直接访问 `/mcp`，不用运行额外的 Python 适配器。想用 AI 对话窗口自动配置，客户端本身须支持安全导入服务器信息。请把临时凭证粘贴到可信的连接设置，切勿放进模型消息、命令参数、日志、截图或长期配置文件。

1. 打开「AI 对话 → MCP」。同一部手机上的 Agent 选「安卓本机」，通过 `http://127.0.0.1:端口/mcp` 访问。电脑选「电脑 Wi-Fi」，通过 `https://手机地址:端口/mcp` 访问。点击「开启 MCP」后才会监听。
2. 点「复制连接信息」。整段 JSON 包含 transport、url、bearer、expires（Unix 秒）、guide。Wi-Fi 还包含 sha256（证书 DER 的 SHA-256，Base64URL 无填充）和 certificateDer（Base64）。也可以分别复制 URL 与临时凭证。整段格式是 Studio 的导入说明，通用客户端可按字段填写。
3. 客户端选择 Streamable HTTP。将 bearer 作为临时认证值，经 `Authorization: Bearer` 发送。安卓客户端需要允许本机回环 HTTP。手机仅接受同一私有 IPv4 子网内的电脑连接，端口随机。必须从可信渠道获取邀请，在发送任何凭证之前核对当次 TLS 证书。仅支持公开 CA 的客户端请改用下面的兼容工具。不要关闭证书验证或把临时证书装成系统根证书。
4. 三分钟内完成一次 initialize。可先复制，切换到其他应用传给自己的电脑或在本机 Agent 中配置。客户端查看初始化 instructions 或调用 `pairing` 工具得到六位码。回到 Studio 核对无误后点「允许读取」。此时才能读工程、需求、诊断和视口。任何新一轮初始化均需手机重新开启，当前配对不支持多个独立客户端。
5. 「MCP → 管理连接 → 允许外部 AI 操作 → 允许执行」授权编辑和运行，查看其他存档需额外勾选。通过 `operate` 逐步发出动作，`run` 后轮询 `state`，再用 `screenshot` 取 PNG。完成后 `done` 交还执行权限。要彻底撤销请点「关闭连接」或结束 MCP 会话。
6. 切到后台可完成握手、列工具和查看核对码。工程访问暂停，执行授权撤回。通过「管理连接 → 写下需求」提交的文字仅限本次会话，返回前台后仍可读取。关闭连接或会话到期会清空需求和编号。手机 Agent 在 Studio 保持前台或双方都处于已恢复状态的分屏中工作。锁屏、系统杀进程、退出应用或更换 Wi-Fi 可能结束会话。会话自开启起最多 15 分钟。

### 协议与权限

支持 [MCP Streamable HTTP](https://modelcontextprotocol.io/specification/2025-11-25/basic/transports) 的 JSON 响应模式，协商 2025-11-25、2025-06-18 或 2025-03-26。每个请求使用同一临时 Bearer，首次响应返回独立的 `Mcp-Session-Id`，之后必须携带该标识。客户端发送 `notifications/initialized` 后可调用 `tools/list`、`tools/call` 和 `ping`。GET 返回 405，无单独 SSE 订阅。DELETE 关闭监听。原生 MCP 与旧 `/v1` API 的授权不混用。仅接受受信任的原生客户端，不接受浏览器 Origin 或代理转发头。

| 可用阶段 | 工具 |
| --- | --- |
| 建立会话 | pairing，仅提供核对码和权限指引 |
| 手机批准读取且在前台 | status、request、project、diagnostics、screenshot |
| 手机另行批准执行且在前台 | operate、stop。operate 的输入为 `{"command":{"action":"state"}}` 等动作 |

## Android AppFunctions

「AI 对话 → AppFunctions → 复制接口说明」可获得包名、标识和参数。包名为 `dev.vklab.lab`，函数标识以 `dev.vklab.lab.StudioFunctions#` 开头。Android 16 使用平台静态索引与 AppFunctionService，返回值为 `PROPERTY_RETURN_VALUE` 对应的 JSON 字符串。每次请求均显示调用包和当前工程，需在 Studio 前台逐次确认。存在其他控制会话、工作区已变化、用户拒绝、切后台、取消或超时都会阻止执行。

| 后缀 | 参数 | 结果 |
| --- | --- | --- |
| state | 无 | 工程名、文件名、编辑器及运行状态 |
| listFiles | 可选 offset | 最多 128 个路径 |
| readFile | path，可选 offset | 最多 1800 字符的工程源码 |
| diagnostics | 可选 offset | 最多 1800 字符的日志 |
| edit | path、old、text | 展示原文与替换内容，确认后只改草稿中的唯一匹配，不保存、不运行 |

offset 是从零开始的 Long，其余为字符串。编辑的每段文字上限 1200 字符。没有开放任意指令、删除、原生执行或截屏。系统助手与获平台授权的第三方 Agent 使用同一接口。[Android 官方说明](https://developer.android.com/ai/appfunctions) 和[权限说明](https://developer.android.com/reference/android/Manifest.permission#EXECUTE_APP_FUNCTIONS)列明跨应用访问的运行时限制。仅安装 Agent 或声明权限不足以保证访问。手机界面显示服务可用仅表示系统提供此服务。

## 电脑 Codex 通过 MCP 操作

以下为「MCP → 兼容工具」中的旧版 `VKS1` 流程，适用于 stdio 客户端、缺少独立证书校验功能的客户端和原有 CLI。与上方原生 MCP 直连二选一。

### 同一 Wi-Fi 使用兼容工具

1. 手机和电脑连接同一个可信的 Wi-Fi，确保路由器允许客户端互访。手机无需 USB、ADB、无线调试、开发者选项或 ChatGPT 登录。默认不开端口。支持私有 IPv4 同子网，暂不支持 IPv6、跨网段、访客隔离及公网映射。
2. 手机打开「AI 对话 → MCP → 兼容工具 → Wi-Fi 直连」。点「复制连接信息」或「系统分享连接信息」。可以切到聊天应用，私发给自己的电脑。整行以 `VKS1` 开头，包含模式、地址、端口、有效期、一次性凭证、证书 SHA-256 和导入指引。请勿放进模型对话、命令参数、截图或配置文件。
3. 从下方 CLI 和 MCP 中选一种，在配对页显示的 3 分钟时限内导入。一次配对只允许一个客户端进程使用，同一份邀请不能先给 CLI 再给 MCP。关闭客户端需在手机关闭连接并重新开启，才能生成新邀请。
4. 回到 Studio，确认电脑和手机显示的 6 位码一致，点「允许读取」。此时仅可读取当前工程、需求、状态、日志及预览。若不一致，点「关闭连接」。读写的范围都跟随当前工作区，切到含敏感内容的工程前请先关闭连接。
5. 要改代码和运行程序，点「MCP → 管理连接 → 允许外部 AI 操作 → 允许执行」。其他存档需额外勾选。只授权可信的电脑及任务，注意编译器和原生图形程序的访问范围。用 `done` 或「撤回执行授权」交还控制。切后台会撤回执行并停止未完成的外部试跑，配对和已确认的读取许可保留，回前台才能继续读取。再次执行需要重新允许。
6. 点顶栏连接状态或「MCP → 管理连接 → 关闭连接」立即撤销，也可从 Wi-Fi 服务通知关闭。若未允许通知，请用应用内入口。会话从开启算起最长 15 分钟。Wi-Fi 断开、地址变化、退出活动、系统杀死进程都会结束连接。临时配对不跨进程恢复。

#### 电脑命令行

用带 TLS 1.3 的 Python 3.9+，从项目或解压后的发行包根目录运行以下命令。隐藏输入提示出现后再粘贴整行。核对授权后逐行输入操作，`exit` 退出客户端。

```powershell
python tools/studio_agent.py --pair session
```

```text
status
{"action":"state"}
{"action":"sample","sample":"triangle"}
{"action":"run"}
{"action":"state"}
screenshot preview.png
{"action":"done","message":"已完成预览"}
exit
```

等 state 显示 running 为 true 后再取图。无法启动时先看 `diagnostics` 或 `{"action":"log"}`。切后台时提示回到前台即可重试，避免反复提交编辑操作。

#### Codex 和其他 MCP 客户端

按实际路径配置一个 stdio 服务。下面的 [Codex 配置](https://developers.openai.com/codex/mcp/) 留出时间让你在本地弹窗粘贴信息并核对。使用提供 Tk 的桌面 Python。先在手机开启，再启动服务。无需在配置保存任何密钥。

```toml
[mcp_servers.vulkan_studio]
command = "python"
args = ["C:/path/to/VulkanStudio/tools/studio_agent.py", "--pair", "mcp"]
startup_timeout_sec = 180
```

没有桌面弹窗时可去掉 `--pair`，仅向该进程传入临时环境变量 `STUDIO_LINK`，内容为整行邀请。适配器取出后立即移除该变量。不要在配置中保存值。手机实际支持的参数由 `/v1/catalog` 提供，`tools/list` 返回 `operate.command` 的可用动作，手机再次校验参数、前台状态和授权。MCP 客户端或其模型可能将工程内容提交给其他服务，请先检查客户端的数据设置。

### 本机和 ADB 兼容模式

选择「MCP → 兼容工具 → 本机 / ADB」。只监听手机的 `127.0.0.1`。同样可以用 `--pair session` 导入整行，电脑端需在子命令前加 `--serial 设备序列号`。回环模式保留兼容的 15 分钟临时 Bearer，持有者在 Studio 前台可读取工作区、停止运行和提交待人工确认的导入。直接操作同样需要手机授权。以下是旧客户端兼容用法。

在项目根目录用 PowerShell 7 设置临时环境变量。从同一个终端启动 Codex，按自己的安装位置和已授权设备修改下方配置。

```powershell
adb devices -l
$env:STUDIO_LAB_PORT = Read-Host '手机端口'
$env:STUDIO_LAB_TOKEN = Read-Host '本次临时令牌' -MaskInput
```

```toml
[mcp_servers.vulkan_studio]
command = "python"
args = ["C:/path/to/VulkanStudio/tools/studio_agent.py", "--serial", "emulator-5566", "mcp"]
env_vars = ["STUDIO_LAB_PORT", "STUDIO_LAB_TOKEN"]
```

在 Codex 中可直接说「调用 vulkan_studio 的 operate 读取状态，打开 triangle 示例，修改片元着色器，运行后取截图验证。最后用 done 交还控制」。请求使用 `operate`，示例参数为 `{"command":{"action":"sample","sample":"triangle"}}`。早期 StudioLab 的顶层 `run` 工具不适用于本版。

同一协议也可用命令行调用。

```powershell
$device = @('--serial', 'emulator-5566')
python tools/studio_agent.py @device operate '{"action":"state"}'
python tools/studio_agent.py @device operate '{"action":"sample","sample":"triangle"}'
python tools/studio_agent.py @device operate '{"action":"run"}'
python tools/studio_agent.py @device operate '{"action":"state"}'
# 等 running 为 true 后再取图。程序若已结束，改用 log 读取结果。
python tools/studio_agent.py @device screenshot preview.png
python tools/studio_agent.py @device operate '{"action":"done","message":"已完成预览"}'
Remove-Item Env:STUDIO_LAB_TOKEN,Env:STUDIO_LAB_PORT
```

`done` 结束本次操作授权。要结束配对，请在手机点「关闭连接」。切后台保留连接，回到前台后需重新授权执行。

### 操作参考

每条指令都带 `action`。参数放在同一层，方括号表示可省略。HTTP 接口使用 `POST /v1/operate`，适配器负责把 command 对象编码成单个 JSON 字符串。

| 用途 | 指令及参数 |
|---|---|
| 状态和设备 | `state`、`capabilities`、`help` |
| 创建或切换 | `new(name)`、`sample(sample,[name])`、`projects`、`open(name)`、`save([name])`。示例 ID 在 state 的 samples 中。访问其他存档需单独勾选。 |
| 查阅 | `list([offset])`、`read(path,[offset])`、`find(text)`、`stat(path)`、`select(path,[line])`。read 以 UTF-16 偏移分页，续读使用 next。 |
| 修改 | `write(path,text)`、`edit(path,old,text)`、`mkdir(path)`、`move(path,to)`、`remove(path)`。edit 要求唯一原文。禁止移动或删除 main.cpp，目录只能空删。 |
| 运行 | `stdin(text)`、`run`、`play`、`log`、`clear`、`stop`、`fps(value)`。外部 run 和 play 发起编译后立即返回，轮询 state 查看 building、running，读取 log 查看具体结果。 |
| 预览 | 外部客户端用 `pause`、`resume`、`vr`、`tap(x,y,[endX,endY])`，另用 screenshot 工具取图。左上角为 0,0，右下角为 1000,1000。内置试跑可给 run 附带同样的坐标与 waitMs。 |
| 视图 | `view(target)` 支持 code、console、files、projects、samples、full、expand、collapse。 |
| 结束 | `done(message)` 或 `handoff(target,[path])`。后者打开 share、import、asset、details、vr，asset 的 path 指向已有目录，details 的 path 指向已有文件。 |

## 接入边界

- 模型通过 `ModelProvider.Factory` 为每次任务创建独立连接，提供模型目录、请求、图片、流式显示、用量、规范化错误和关闭操作。原生工具调用需转换为一条完整的 Studio JSON 指令，流式片段只供显示。`ChatGptProvider` 负责 OAuth、Responses 和 SSE，`StudioOperator` 负责历史、预算、任务状态及授权。`StudioAi` 的预览请求不提供工具。已接入 GPT 和测试适配器。Claude、Gemini、DeepSeek 仍需各自的适配器、账号授权和界面配置。
- `StudioActions` 的定义同时生成模型及 MCP 的动作参数表。手机端对单步 JSON 统一验证。执行授权、存档范围及用户手改保护留在手机。MCP 不支持内置专用的历史回查、删除存档等操作。
- Wi-Fi 经用户主动开启的[设备连接前台服务](https://developer.android.com/develop/background-work/services/fgs/service-types)维持。仅在该网络的具体地址监听。TLS 1.3 每次开启生成独立 AndroidKeyStore 密钥，客户端在发送任何 HTTP 头之前核对完整证书摘要，不用代理、重定向或明文回退。原生 MCP 在初始化时发放独立的会话标识，后续同时验证临时 Bearer 与标识。兼容工具的单次凭证经 `POST /v1/pair` 原子兑换独立的内存会话凭证。超时按单调时钟强制执行。面向更高 Android 目标版本时需要重新核对[本地网络授权](https://developer.android.com/privacy-and-security/local-network-permission)。

## 验证

在仓库根目录运行 `python -B tools/test_agent.py -v` 可检查电脑端工具。JVM 套接字测试需要先构建调试包、设置 `JAVA_HOME`，再将 `STUDIO_TEST_JARS` 设为 org.json 的 json-20250517.jar 和 gson-2.11.0.jar 两个文件的完整路径，Windows 用分号分隔。SDK 互通测试还需要 Python 的 mcp 包。测试输出会标明跳过的项目。测试用的 `tools/agent_loop.py` 仅兼容旧版 StudioLab 的 console 和 game 模式。当前工程使用上文的 MCP 或 `tools/studio_agent.py`。

在专用、未登录、没有个人数据的 Android 16 x86_64 测试模拟器运行。测试会切换工作区，并运行测试代码。先构建并安装主包和 Android 测试包。测试包会操作常规版的工作区，请使用可丢弃的测试环境。

```powershell
if ((adb -s emulator-5566 emu avd name | Select-Object -First 1).Trim() -ne 'VulkanStudio_API36') { throw 'Unexpected emulator' }
adb -s emulator-5566 shell am instrument -w -e exercise operator dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise chat dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise preview dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise editor dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
python -X utf8 -B tools/test_operator_device.py
adb -s emulator-5566 shell am instrument -w -e exercise functions dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# 仅在专用模拟器已开启 Wi-Fi 时运行
python -X utf8 -B tools/test_wifi_device.py
adb -s emulator-5566 shell am instrument -w -e exercise mcp dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
# 以下测试需要 Python mcp SDK 和 httpx
python -X utf8 -B tools/test_wifi_device.py --native
```

第一项以预设模型回复验证编译修复、输入输出、提问、连续触摸、暂停恢复、上下文、存档确认、标签、资源替换和导出。第二项使用合成登录和内存 HTTPS，通过正式界面发出任务，验证模式和提供方菜单、两种审批、暂停与继续、流式回复、并行编辑、中途追加、文字回答、新对话、历史和取消。第三项验证对话模式的手动应用、后台传输和恢复。第四项比对保存基准、草稿重开和横竖屏切换。后续分别验证本机协议、平台 AppFunctionManager 和 Wi-Fi 直连。模拟器只允许向宿主主动连接，测试 APK 用两端 TCP 转发原始 TLS 字节，主机只替换套接字路由。Wi-Fi 测试中 ADB 仅安装和控制专用模拟器，不传配对数据或工程请求。本机 / ADB 兼容测试单独使用端口转发。线上模型、真实语音服务和头显体验需要分别验证。

### 0.12.0 至 0.15.1 原位升级测试

仅用于可丢弃的离线 x86_64 测试模拟器。准备同签名、未登录、启用记住对话且历史为空的常规版 0.12.0 至 0.15.1，至少保存一个工程并保留工作草稿。先安装新版测试包，运行 `-e exercise upgrade-seed`，由旧版写入合成登录和加密问答。再用 `adb -s emulator-5566 install -r` 覆盖安装新版主包，运行 `-e exercise upgrade`。复核桌面入口、工程内容、存档可读性、会话关联和旧问答。测试结束会清理合成登录和该条问答。两次测试之间不要清空数据或卸载应用。
