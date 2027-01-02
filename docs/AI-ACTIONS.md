# VicoFun 动作目录

由 `tools/test_agent.py` 从内置原生工具、外部 MCP 的统一描述和 Android 静态索引生成。业务流程、手动分享导入、本人确认与测试范围见 [四入口验收](AI-COVERAGE.md)。

内置常规任务 105 项，外部 88 项。另有 11 个按视觉任务提供的浏览器动作，见[内置网页](DEVICE-CONTROL.md)。已停用的无线 ADB 不计入。平台 40 个函数映射到 44 种动作。手动导入仅交换文件或文本，不接受在线动作。

参数名带 `?` 表示可选，省略通用的可选 `message`。“无参数”表示不需要额外字段，“—”表示该入口未声明此语义操作。若外部与内置同名但枚举不同，外部以 `inspect(schema)` 为准。常用工具直调，分类入口用 `op` 指定下表的动作名。内置 `tools(name)` 和外部 `inspect(actions)` 可查入口。外部兼容 `operate` 和旧名，`runtime(op="stop")` 只停运行或构建，独立的 `stop` 可中断任务。App Functions 的 `ui` 按该行的动作名填写 `action`。实际可用性仍须检查授权、工作区、设备、请求状态和参数。

| 动作 | 用途 | 内置参数 | 外部参数 | App Functions | 调度 |
|---|---|---|---|---|---|
| `apk_status` | 核对 APK 配置 | 无参数 | 无参数 | — | 只读串行 |
| `ask_user` | 提问 | `message ?option1 ?option2 ?option3` | — | — | 独占 |
| `audio` | 试听音频 | `target ?path ?value` | `target ?path ?value` | — | 独占 |
| `build` | 仅编译 | `?rebuild` | `?rebuild` | `build` `?rebuild` | 独占 |
| `capabilities` | 查询设备 | `?offset ?target` | `?offset ?target` | — | 独占 |
| `clear` | 清空日志 | 无参数 | 无参数 | — | 独占 |
| `conversation` | 当前会话与朗读 | `target` | — | — | 独占 |
| `delete_saved` | 删除存档 | `name` | — | — | 独占 |
| `diff` | 检查修改 | `?offset ?path` | `?offset ?path` | — | 只读串行 |
| `discard` | 丢弃草稿 | 无参数 | — | — | 独占 |
| `done` | 提交结果 | `message` | `message` | — | 独占 |
| `edit` | 替换 | `old path text ?capture ?then` | `old path text` | `edit` `old path text` | 独占 |
| `execution_status` | 构建与运行结果 | 无参数 | 无参数 | `status` 无参数 | 只读串行 |
| `export_check` | 验证导出工程 | `format` | — | — | 独占 |
| `find` | 查找 | `text ?offset ?path` | `text ?offset ?path` | — | 只读串行 |
| `fps` | 调整帧率 | `value` | `value` | — | 独占 |
| `frame` | 查看视口 | 无参数 | — | — | 只读串行 |
| `git_add` | 选择 Git 文件 | `path revision` | `path revision` | `gitAdd` `path revision` | 独占 |
| `git_branches` | 列出 Git 分支 | `?offset` | `?offset` | `gitBranches` `?offset` | 只读串行 |
| `git_changes` | 查看所选 Git 差异 | `target ?offset ?path` | `target ?offset ?path` | `gitChanges` `target ?offset ?path` | 只读串行 |
| `git_commit` | 本地 Git 提交 | `revision subject` | `revision subject` | `gitCommit` `revision subject` | 独占 |
| `git_create_branch` | 新建 Git 分支 | `name revision` | `name revision` | `gitCreateBranch` `name revision` | 独占 |
| `git_diff` | 查看 Git 差异 | `path ?offset` | `path ?offset` | `gitDiff` `path ?offset` | 只读串行 |
| `git_init` | 初始化 Git | 无参数 | 无参数 | `gitInit` 无参数 | 独占 |
| `git_log` | 查看 Git 历史 | `?offset` | `?offset` | `gitLog` `?offset` | 只读串行 |
| `git_restore` | 从历史恢复草稿 | `commit revision` | `commit revision` | `gitRestore` `commit revision` | 独占 |
| `git_restore_file` | 从 HEAD 恢复文件 | `path revision` | `path revision` | `gitRestoreFile` `path revision` | 独占 |
| `git_status` | 查看 Git 状态 | `?offset` | `?offset` | `gitStatus` `?offset` | 只读串行 |
| `git_switch` | 切换 Git 分支 | `name revision` | `name revision` | `gitSwitch` `name revision` | 独占 |
| `git_unstage` | 取消 Git 文件选择 | `path revision` | `path revision` | `gitUnstage` `path revision` | 独占 |
| `handoff` | 打开操作界面 | `target ?format ?path` | `target ?path` | — | 独占 |
| `help` | 查看开发规范 | 无参数 | 无参数 | — | 只读串行 |
| `image` | 查看图片 | `path` | `path` | — | 只读串行 |
| `input` | 查看输入 | 无参数 | — | — | 只读串行 |
| `library_import` | 导入第三方库 | `?manifest ?name` | — | — | 独占 |
| `library_list` | 检查第三方库 | `?offset` | `?offset` | — | 只读串行 |
| `library_remove` | 移除第三方库 | `name` | — | — | 独占 |
| `list` | 列出文件 | `?offset` | `?offset` | `listFiles` `?offset` | 只读串行 |
| `log` | 查看输出 | `?limit ?offset` | `?limit ?offset` | `diagnostics` `?offset` | 只读串行 |
| `mkdir` | 创建目录 | `path` | `path` | — | 独占 |
| `move` | 移动 | `path to` | `path to` | — | 独占 |
| `new` | 新建 | `name` | `name` | — | 独占 |
| `open` | 打开存档 | `name` | `name` | — | 独占 |
| `open_git` | 打开 Git | 无参数 | 无参数 | `openGit` 无参数 | 独占 |
| `order` | 查询或调整顺序 | `target ?name ?offset ?to` | — | — | 独占 |
| `output_image` | 查看本次输出图片 | `path runId` | `path runId` | — | 独占 |
| `output_list` | 列出本次输出 | `runId ?offset ?path` | `runId ?offset ?path` | — | 独占 |
| `output_stat` | 验证本次输出文件 | `path runId` | `path runId` | — | 独占 |
| `overwrite` | 更新存档 | 无参数 | — | — | 独占 |
| `pause` | 暂停 | 无参数 | 无参数 | — | 独占 |
| `play` | 启动 | `?rebuild` | `?rebuild` | — | 独占 |
| `projects` | 查看存档 | `?offset ?text` | `?offset ?text` | — | 只读串行 |
| `read` | 读取 | `path ?limit ?line ?offset` | `path ?limit ?line ?offset` | `readFile` `path ?offset` | 独占 |
| `recall` | 查找历史 | `?offset ?text` | — | — | 只读串行 |
| `redo` | 重做 | 无参数 | — | — | 独占 |
| `remove` | 移除草稿文件 | `path` | `path` | — | 独占 |
| `rename_project` | 重命名工程 | `name to` | — | — | 独占 |
| `restore` | 恢复工程 | 无参数 | — | — | 独占 |
| `resume` | 继续 | 无参数 | 无参数 | — | 独占 |
| `run` | 编译试跑 | `?capture ?durationMs ?endX ?endX2 ?endY ?endY2 ?keep ?rebuild ?waitMs ?x ?x2 ?y ?y2` | `?rebuild` | `run` `?rebuild` | 独占 |
| `sample` | 打开示例 | `sample ?name` | `sample ?name` | — | 独占 |
| `samples` | 查看示例 | `?limit ?offset ?path ?sample` | `?limit ?offset ?path ?sample` | `samples` `?limit ?offset ?path ?sample` | 只读串行 |
| `save` | 另存 | `?name` | `?name` | — | 独占 |
| `sdk_list` | 列出 SDK 头文件 | `?offset ?path` | `?offset ?path` | — | 只读串行 |
| `sdk_read` | 读取 SDK 头文件 | `path ?limit ?line ?offset` | `path ?limit ?line ?offset` | — | 只读并发 ×2 |
| `sdk_search` | 搜索 SDK 声明 | `text ?offset ?path` | `text ?offset ?path` | — | 只读并发 ×2 |
| `select` | 定位 | `path ?line` | `path ?line` | — | 独占 |
| `select_range` | 选中代码 | `end path start` | `end path start` | — | 独占 |
| `selection` | 读取选区 | 无参数 | 无参数 | — | 只读串行 |
| `settings` | 应用语言和任务设置 | `target` | `target` | — | 独占 |
| `skill_list` | 查询 Skill | `?offset` | `?offset` | `listSkills` `?offset` | 独占 |
| `skill_read` | 读取 Skill | `name ?offset ?path` | `name ?offset ?path` | `readSkill` `name ?offset ?path` | 独占 |
| `stat` | 查看文件信息 | `path` | `path` | — | 只读串行 |
| `state` | 查看状态 | 无参数 | 无参数 | `state` 无参数 | 只读串行 |
| `stdin` | 设置输入 | `text` | `text` | — | 独占 |
| `stop` | 停止 | 无参数 | 无参数 | — | 独占 |
| `tag` | 管理标签 | `target ?name ?sample ?text ?to` | `target ?name ?sample ?text` | — | 独占 |
| `tap` | 预览交互 | `x y ?durationMs ?endX ?endX2 ?endY ?endY2 ?x2 ?y2` | `x y ?durationMs ?endX ?endX2 ?endY ?endY2 ?x2 ?y2` | `tap` `x y ?durationMs ?endX ?endX2 ?endY ?endY2 ?x2 ?y2` | 独占 |
| `terminal_cd` | 进入工程目录 | `?path` | `?path` | `terminalCd` `?path` | 独占 |
| `terminal_command` | 执行工程命令 | `text ?offset ?revision` | `text ?offset ?revision` | — | 独占 |
| `terminal_diff` | 比较两个工程文件 | `path to ?offset` | `path to ?offset` | `terminalDiff` `path to ?offset` | 只读串行 |
| `terminal_grep` | 按行搜索 | `text ?offset ?path` | `text ?offset ?path` | `terminalGrep` `text ?offset ?path` | 只读串行 |
| `terminal_head` | 读取文件开头 | `path ?limit ?offset` | `path ?limit ?offset` | `terminalHead` `path ?limit ?offset` | 只读串行 |
| `terminal_ls` | 列出工程目录 | `?offset ?path` | `?offset ?path` | `terminalLs` `?offset ?path` | 只读串行 |
| `terminal_pipe` | 组合文本筛选 | `text ?offset` | `text ?offset` | `terminalPipe` `text ?offset` | 只读串行 |
| `terminal_pwd` | 显示工作目录 | 无参数 | 无参数 | `terminalPwd` 无参数 | 只读串行 |
| `terminal_save` | 保存当前工程 | 无参数 | 无参数 | `terminalSave` 无参数 | 独占 |
| `terminal_sort` | 按行排序 | `path ?offset` | `path ?offset` | `terminalSort` `path ?offset` | 只读串行 |
| `terminal_tail` | 读取文件结尾 | `path ?limit ?offset` | `path ?limit ?offset` | `terminalTail` `path ?limit ?offset` | 只读串行 |
| `terminal_tree` | 查看目录树 | `?offset ?path` | `?offset ?path` | `terminalTree` `?offset ?path` | 只读串行 |
| `terminal_uniq` | 相邻行去重 | `path ?offset` | `path ?offset` | `terminalUniq` `path ?offset` | 只读串行 |
| `terminal_wc` | 统计工程文本 | `path ?offset ?target` | `path ?offset ?target` | `terminalWc` `path ?offset ?target` | 只读串行 |
| `tools` | 查看操作 | `?name` | 无参数 | — | 只读串行 |
| `tree` | 整理文件树 | `target` | `target` | — | 独占 |
| `ui_click` | 点击 | `target` | `target` | `ui` `target` | 独占 |
| `ui_input` | 填写 | `target text` | `target text` | `ui` `target text` | 独占 |
| `ui_list` | 查看界面 | `?offset` | `?offset` | `ui` `?offset` | 独占 |
| `ui_long` | 长按 | `target` | `target` | `ui` `target` | 独占 |
| `ui_scroll` | 滚动 | `target value` | `target value` | `ui` `target value` | 独占 |
| `undo` | 撤销 | 无参数 | — | — | 独占 |
| `view` | 切换视图 | `target` | `target` | — | 独占 |
| `vr` | 切换 VR | — | 无参数 | — | 独占 |
| `web_fetch` | 读取公共资料 | `url ?offset ?page` | — | — | 只读串行 |
| `web_search` | 联网搜索 | `query` | — | — | 只读串行 |
| `window` | 修改窗口默认值 | `old target text` | `old target text` | — | 独占 |
| `write` | 写入 | `path text ?capture ?then` | `path text` | — | 独占 |
