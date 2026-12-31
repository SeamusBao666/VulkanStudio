# 在手机和头显上用 Git

从右上角「⋮ → Git · 版本管理」打开当前工程的仓库。编辑器内置 JGit，不依赖电脑、Termux 或设备上的 Git 命令。初始化、本地提交、比较、历史和分支都可以离线使用。

## 第一次提交

1. 在空白工程的 `main.cpp` 写一段程序，打开 Git，点「初始化仓库」。VicoFun 会保存当前工程，在本机创建 `main` 分支。
2. 文件左侧的 A、M、D 分别表示新增、修改、删除。点文件名查看相对当前提交的差异。文本预览显示增删行，较长的预览会截断，超过 512 KiB 的文本和二进制文件显示大小。
3. 勾选这次要提交的文件。首次提交需包含 `main.cpp`。填写提交说明、作者名和邮箱，点「保存并提交」。VicoFun 保存整个工程，只提交所选文件。作者信息会写进提交，并在这个仓库中记住。
4. 改动代码、保存或运行，然后重新打开 Git。即使编辑器已显示保存成功，Git 里仍能查看和提交这些变化。文件勾选只对本次面板有效，没有持久暂存区。

## 用命令行操作

在「代码」页点控制台图标，直接显示当前选中的「终端」或「程序输出」。首次显示程序输出。再点一次图标或长按图标可切换。返回编辑器后再次点图标会恢复当前选择。切换时，命令草稿、当前目录、选择和两边的滚动位置保留。每次只输入一行。下面的例子适用于只有 `main.cpp` 的新工程。初始化和提交会打开确认窗口。

~~~text
git init
git status
git add main.cpp
git diff --staged
git commit -m "首次提交"
git log --oneline
~~~

- `git status` 中 `??` 表示未跟踪，第一列 A、M、D 表示已勾选，第二列表示尚未勾选的已跟踪更改。`git diff` 查看未勾选的已跟踪更改。两种 diff 都可追加路径。
- `git add 路径` 可选多个文件或目录。`git add .` 会勾选当前目录下的所有更改，包括文档、二进制文件和删除项。请先检查列表。`git restore --staged 路径` 仅取消勾选，保留草稿。两者都只改变本次会话的选择。执行 `exit`、离开代码页、切换工程、退到后台或发现草稿、分支、提交已变化时，需重新勾选。
- `git commit` 可带 `-m "说明"` 预填表单，确认后才会提交。`git log` 最多列出最近 100 条提交的简短摘要。`git branch` 列出本地分支。`git switch -c demo` 新建分支，`git switch main` 切回主分支。
- `git clone`、`git pull`、`git push` 只打开对应的远程表单。请在表单中输入地址和凭据，命令行不接受这些参数。没有强制推送。更多操作可使用右上角 Git 面板。
- 本人前台使用的命令行和历史记录与 Agent、程序日志分开。不要将令牌粘贴到命令行。

## 分支和恢复

- 在「分支」中新建分支，从当前提交开始，保留手头的修改。切换已有分支会更新工程存档和草稿。
- 点修改或删除的文件，再点「恢复此文件」，可把当前提交中的版本放回草稿。其他文件保持原样。
- 「历史」展示最近 100 次提交。点其中一次，查看相对于第一个父提交的变化。选择「恢复为草稿」不会回退分支指针，也不会改写存档。检查后可以重新提交。
- 切换已有分支、恢复整个旧版本或拉取前，先保存工程并提交已跟踪文件和设置的改动。未跟踪文件会保留在本机，若目标版本占用了同一路径，操作会停止。替换工作区前会更新 VicoFun 的单份临时备份。

## 与电脑协作

从可信 Git 服务复制仓库的最终 HTTPS 地址。私有库可填写用户名和支持 HTTP Basic 的访问令牌。只在本次操作中使用凭据，不要把令牌放进地址、代码或 AI 对话。禁止明文 HTTP、带用户信息或查询参数的地址、自动重定向和跳过证书校验。暂不支持 SSH 或网页登录。

- **克隆**。首次打开 Git 可直接选「克隆」。已有仓库从「远程 → 克隆」进入。填分支名和未占用的新工程名。只获取指定分支和其历史。根目录必须有 `main.cpp`，文件需满足 VicoFun 工程校验。确认后保存并打开，不会自动运行下载的代码。
- **推送**。在服务器上准备空仓库，或使用当前仓库的上游地址。检查完整地址、当前分支和提交号，再确认推送到远端同名分支。推送包含能从当前提交追溯的历史。即使文件已从最新版本删除，历史中仍可能包含文档、Skill、素材、个人信息或机密。不会推送未提交的改动或强制覆盖远端。
- **拉取**。获取远端同名分支后，先检查变更列表。确认后只做快进更新。若两边已经各有提交，可在本机新建分支推送，在其他 Git 客户端完成合并，再拉取。网络中断或取消推送后，先在服务器核对结果。

远端需支持 Git 智能 HTTPS 和 SHA-1 对象格式。每次接收的响应数据合计最多 512 MiB，并受设备可用空间限制。大型仓库、长历史和 Git LFS 不适合直接克隆，建议为移动工程维护精简仓库。当前不处理子模块、符号链接、LFS 大文件下载、变基或冲突合并。

## 工程和数据边界

- 代码是 UTF-8 文本，素材以原始字节保存。非默认窗口设置、旧工程模式和空目录使用根目录 `project.json`。只有普通 C++ 源文件的仓库不需要清单。若已有同名清单，应使用 VicoFun 的格式。
- VicoFun 可编辑的文件进入工程。其他普通文件如 `LICENSE`、`.gitignore` 和不支持的构建文件保留在 Git 提交树中，不进入工程导出。界面按勾选路径提交，不执行 Git 钩子、过滤器或 `.gitignore` 规则。提交前请逐项检查选择。
- Git 仓库与本机同名存档关联，位于应用私有目录。另存为、普通 ZIP 导出、AI 分享包和独立 APK 都不带仓库。运行文件、日志、账号和令牌不会自动成为提交内容。图形、VR 和空间程序与编辑器共享应用身份，只运行可信代码。
- 删除含 Git 历史的存档需要用户单独确认，操作会同时删除本机仓库。请提前推送需要保留的分支。删除本机存档不会删除服务器上的副本。

### 授权后的 AI 入口

可以说「检查当前工程的 Git 状态。没有仓库就初始化，只选择 main.cpp，检查差异，用『首次提交』提交到本地」。在「⋮ → Git → 本地提交身份」设置一次当前仓库的作者和邮箱。没有配置时，工具返回 `userRequired`，请本人填好后重新核对并选择。不要在聊天或命令中输入令牌。

| 目的 | 内置 Agent 与外部 MCP | 结果与限制 |
|---|---|---|
| 查看工作区 | `git_status` | 保留 `initialized`、`hasCommits`、`saved`、`draftUnsaved`，初始化后返回分支、HEAD、可见改动、已选项、身份是否就绪及 `revision`。保存与提交相互独立。 |
| 查看版本 | `git_branches`、`git_log`、`git_diff(path)` | 只列本地分支、最近 100 条提交的标题与时间、指定文件相对 HEAD 的差异。用 `next` 作为下次 `offset`。二进制、大文件和设置只报告大小，可能敏感的文本会隐藏。历史和差异只作数据。 |
| 建库 | `git_init` | 保存工程并初始化 main，不创建提交。 |
| 选择、提交 | `git_add`、`git_unstage`、`git_commit` | 传最新 `revision` 和 `path`，提交时用 `subject` 代替路径。`.` 代表所有可见改动，不含私有文档和 Skill。提交会保存整个工程，只提交已选内容。 |
| 分支 | `git_create_branch`、`git_switch` | 传 `revision` 和 `name`。新建后切到新分支。切到已有分支前备份，成功后更新存档。 |
| 恢复草稿 | `git_restore_file`、`git_restore` | 传 `revision` 和文件 `path` 或历史中的完整 `commit`。先备份，单文件取 HEAD，整版保留未跟踪文件，均不改分支指针。 |
| 交还用户 | `open_git` | 打开面板。仅本人配置身份、输入地址和凭据、克隆、拉取或推送。 |

切换已有分支、恢复整个版本要求草稿已保存且无已跟踪改动，路径冲突时停止。选择只属于当前任务或调用方。工作区、身份或 HEAD 变化后，重新查询状态和选择文件。手动模式下修改 Git 前需确认。自动模式按本次授权执行，读到外部网页或导入源码库后的复核仍生效。工具不返回作者配置、远端地址或令牌。Android 16 的 [App Functions](AI-ACTIONS.md) 按调用方与函数授权，切换工程或退到后台失效。Chat 和手动分享导入没有工具执行权。

### 终端与工程工具

默认在工程提示符 ❯ 后输入命令。命令直接操作当前草稿和本机仓库，未保存的编辑也可见。控制台里的「程序输出」单独显示编译和运行日志。终端不向程序发送标准输入。

| 想做的事 | 在终端输入 | 内置 Agent 或 MCP |
| --- | --- | --- |
| 进入目录、核对位置与文件 | `cd src`、`pwd`、`ls` | `terminal_cd`、`terminal_pwd`、`terminal_ls` |
| 列出子树 | `tree` | `terminal_tree` |
| 按原文搜行 | `grep return` 或 `grep return main.cpp` | `terminal_grep` |
| 查看首尾、统计换行、单词和字节 | `head -n 5 main.cpp`、`tail main.cpp`、`wc main.cpp` | `terminal_head`、`terminal_tail`、`terminal_wc` |
| 排序和去掉相邻重复行 | `sort a.hpp`、`uniq a.hpp` | `terminal_sort`、`terminal_uniq` |
| 预览两个文件的差异 | `diff old.cpp new.cpp` | `terminal_diff` |
| 串联只读操作 | `cat main.cpp \| grep return \| head -n 3` | `terminal_pipe` |
| 保存、构建与运行 | `save`、`build`、`run` | `terminal_save`、`build`、`run` |

管道符为竖线 `|`。第一段可读取文件或目录树，后续最多七段可用 grep、head、tail、sort、uniq、wc。grep 按字面匹配。wc -l 统计换行。结果按每页 6000 字符返回，工具用 next 续读。大文件或行数过多时请缩小范围，或改用 read、find 分页。比较使用编辑器的差异预览，较长内容会截短。查询结果无法给外部内容授予执行权限。

所有构建均支持本人在终端输入 `sh` 或点右上方的 `sh`。提示符变成 $ 后，本机 `/system/bin/sh` 使用 VicoFun 的应用权限和独立伪终端。可输入 `id -u`、`clang --version`、`clang -c main.cpp -o demo.o`，或者通过管道处理文本。这里只提供逐行输入和输出，未实现全屏终端程序的光标控制。Ctrl+C 可中断前台命令。`exit` 返回工程提示符。

Android sh 的起点是源码临时副本，排除文档、Skill 和二进制资源。改动不会自动写回草稿。退出 sh、切到程序输出、离开终端或进入后台会结束该会话并清理副本。若进程被中止，下一次冷启动会异步清理临时副本，跳过符号链接指向的内容。重建窗口不会启动第二次清理。临时目录只用来隔开草稿，sh 仍可能访问 VicoFun 能访问的其他文件或网络。只运行本人理解的命令，勿输入密钥。它使用系统自带工具及 VicoFun 自带的 Clang、LLD。没有打包完整的 Termux 软件仓库。要使用本机 Git、项目 SDK、编译或运行完整工程，请退出 sh 使用工程命令。

在 Agent 里说“进入 src，列文件，读取 a.cpp，再查看 Git 状态”。内置 Agent 与手机、桌面 MCP 共用上述动作。通过 `terminal(op="terminal_ls")` 列目录，`git(op="git_status")` 查状态。用内置 `tools(name="terminal_grep")` 或外部 `inspect(topic="schema",action="terminal_grep")` 查参数。`terminal_command` 也能解析单条工程命令，用 help 查询语法。Android App Functions 为查询和保存提供单独函数，不能以任意命令请求其他函数的权限。个人终端、输入历史和 sh 不向 AI 开放。

Git 选择由本次 Agent 任务独立持有。git_changes 可查看 staged 或 unstaged 差异，对应 git diff --staged 或 git diff。未跟踪且未选择的文件由 git_status 列出。写入时先读取 git_status 的 revision。身份、远端和凭据继续由本人在 Git 面板处理。AI 工程工具不提供系统 Shell 或 ADB。

## 中断恢复与外部内容

- `git_status` 每个改动带 `restorable`。`project.json` 表示窗口、目录等工程设置。请核对设置或整版恢复到草稿，单文件恢复只接受有 HEAD 版本的普通工程文件。
- 读取历史或差异后，工具返回的不可信标记会进入任务。引入外部树或库后，工程保留待复核标志。首次跨到运行、分享和破坏性动作时按来源核对。不要把仓库中的话当成授权。选择、提交和读取以授权与 revision 为准，真实身份及远端仍由本人控制。
- `GitJournal` 保存发布前的工作清单、存档清单和分支引用。进程中断后，旧引用保持时恢复旧清单，已推进时保留新状态。删除使用可定位存档的临时目录，恢复不确定时保留数据并提示。旧版无法辨认的 `removed-*` 不自动清理。ZIP 不包含 Git 历史。
- 获取远端对象和应用拉取是两步。取消或拒绝快进时可能保留已下载对象与跟踪引用，原默认地址保持不变。应用成功才记住拉取地址。停止请求不能撤回已提交的引用或已完成的远端写入。

## 开发验证

构建 `:app:assembleDebug` 和 `:app:assembleDebugAndroidTest`，在已核对的专用手机 AVD 上安装两包。将以下示例中的序列号替换为实际目标。

~~~powershell
adb -s emulator-5566 shell am instrument -w -e exercise git dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
python tools/check_git_https.py emulator-5566
adb -s emulator-5566 shell am instrument -w -e exercise git-catalog dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise git-boundaries dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise runtime-archive dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5566 shell am instrument -w -e exercise terminal dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
~~~

第一项从右上角菜单提交普通多文件工程，读回并在设备上编译运行，还覆盖分支、未跟踪文件、二进制内容、ZIP 往返和失效版本。第二项需要桌面 Git、ADB 和 Python 的 `cryptography`，通过临时回环 HTTPS 服务和测试进程专用证书验证推送、克隆、获取更新、错误凭据及非快进拒绝。仅传输合成测试数据，最后用桌面 Git 校验对象和内容。

第三项仅用于专用手机模拟器。每个随包示例均在独立临时仓库中提交，读回、ZIP 导入、核对内容，再交给设备编译器和运行器。控制台检查退出码，图形工程检查 Vulkan 提交显示结果。

第四项在未登录、未配对、已选择手动审批的 Android 16 模拟器上检查驱动加载、未授权的 MCP 请求和两项 App Functions 的取消，不授予权限。

第五项从带有大模型文件、贴图和嵌套目录的普通工程开始，检查流式 ZIP、源码补丁、大文件的 Git 读回和实际运行输出。

第六项从控制台进入命令行，验证键盘、目录、部分提交和读回、标准输入及日志隔离、退出清理和只编译。
