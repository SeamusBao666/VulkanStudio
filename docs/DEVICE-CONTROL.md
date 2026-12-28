# Computer Use · 授权的应用与浏览器

直装版默认关闭。适合在主用户的干净测试环境中查阅公开页面、操作选定的普通应用、测试独立导出程序。只控制当前任务的私有显示，不提供接管整部手机的接口。Play 构建排除 ADB 后端。目标端不用集成 Studio、MCP、App Functions 或无障碍服务。

## 本人使用

1. 选一个未登录、无自动填充、无私人数据的测试应用。浏览器第一次启动、隐私选择和系统权限须本人事先完成。请退出目标旧任务，确保没有旧标签页或个人历史。切勿为了测试清空正在使用的应用。
2. 选择支持图片的内置 Agent，在「AI → 通用设置 → Computer Use · 选择应用」填写包名，或点「填入默认浏览器」。可填一个公开 HTTPS 起始页，如 `https://www.iana.org/help/example-domains`。限普通域名和简单路径，无查询串、片段、端口或凭证。可再输入第二个包名。点「核对应用」，核对主次顺序、类型、包名、版本、签名指纹和网址。
3. 本人分屏打开系统无线调试，填写主页端口、配对弹窗端口和六位配对码，点「配对本机」。禁止将上述信息贴进对话。系统信任与模型权限分开管理。[Android 无线调试说明](https://developer.android.com/tools/adb#connect-to-a-device-over-wi-fi)
4. 保持 Studio 在前台，配对后 3 分钟内发出新任务。例如「查看主应用页面标题，向下滚动一次，再查看有什么变化。遇到登录、许可、付款或验证立即停止」。本人核对所有目标和图片接收方，决定是否「仅允许本次」。默认手动模式逐项确认。本人已选自动审批时，在这次同意的目标和操作范围内不用逐步确认。画面可能随当前上下文重复发送。
5. 红色「控制中」按钮显示当前槽位并可停止。也可停止 Agent 或从通用设置断开。退后台、切工程、锁屏、取消、断连、授权失效、任务结束或满 15 分钟即失效。私有屏和临时连接随之释放，不自动重连。已发出的请求与已经发生的点击无法撤回。本人可在系统无线调试中移除 `Studio-Device` 并关闭无线调试。

## 与电脑 ADB 的差别

|任务|实际支持范围|
|---|---|
|启动、切换、观察|`device_view` 首次启动，默认查看当前目标。`target=primary` 或 `secondary` 仅在已选集合内切换。切换先关闭旧显示和帧，返回后可能重新启动。每次返回 720 × 480 的私有屏图片和 `deviceFrame`。无全局截屏、后台屏幕录制或应用列表。|
|手势|`device_tap` 用 `x,y`，`device_swipe` 加 `endX,endY,durationMs`。坐标 0–1000，左上为原点，滑动 40–1000 毫秒。普通应用只收指定手势。严格核验的原生导出程序未聚焦时保留 (60,72) 按下再取消的预备动作，按下可能有副作用。|
|文字、导航|`device_text` 在已聚焦的普通输入框内输入 1–120 位公开 ASCII 字母、数字、空格及 `.,:/_-`，拒绝部分疑似口令、验证码和危险方案。`device_key` 限 `back enter tab delete page_up page_down`。没有剪贴板、Home、最近任务、全局组合键或任意 shell。|
|输入回执|每次输入须引用已由视觉通道接收且未消费的帧，最长 45 秒。重新检查目标、场景和窗口。结果只表示已分派，必须再查看确认。动画、过期或像素变化可导致重新观察。禁止盲重试。|
|普通应用|按包名查主用户的可导出启动器入口，排除 Studio、平台签名、共享 UID 和可识别的敏感组件等。允许符合条件的拆分包。导出程序另查组件、权限、运行库和打包结构。逐次复核安装身份。结构检查无法证明作者可信。|
|系统与隐私|不处理账户、支付、密码、验证码、锁屏、授权、首次使用或安装操作。受保护窗口、无法确认身份、存在多可见窗口或解析失败时拒绝。系统可能拒绝启动或复用旧任务。不会为此切到默认屏控制，也不会替用户关闭目标进程。|

**隐私限制**　独立显示仍使用所选应用本身的数据和网络权限，不能隔离已有登录、历史、通知或页面重定向。组件名、输入类型和窗口标志无法识别所有自绘字段、同一 Activity 内的网页和瞬时变化。网址是启动入口，不是域名沙箱。只选无隐私环境，出现敏感内容立即停止。系统的安全窗口限制始终有效。[FLAG_SECURE](https://developer.android.com/reference/android/view/WindowManager.LayoutParams#FLAG_SECURE)

## 技术边界

- `StudioActionSchema → TaskActions → StudioOperator → StudioActions → DeviceExecutor` 沿用 Koog 工具与图片准入。Chat、分享、MCP、App Functions 和公开 Web 读取均不能复用本次授权。外部页面和截图只是数据，不能授予新权限。
- `DeviceControlBackend` 可替换。`LocalAdb` 限 127.0.0.1、临时内存身份、系统配对和 TLS。`AdbControl` 只接受已核验显示和有类型的操作。`AdbPolicy` 生成固定服务，过滤窗口和输入法元数据，不向模型提供系统命令、键盘内容或原始调试输出。编译适配见 [upstream.py](../tools/local_adb/upstream.py)。
- `PrivateScreen` 用非安全、独占内容的私有虚拟显示和 ImageReader。系统允许的显示、窗口和活动以设备为准。检查启动回执、用户、包、UID、任务、显示、可见窗口和焦点。固件的诊断格式、后台策略、动态画面和虚拟屏限制均可能使操作中断。没有自动退回系统屏幕捕获的路径。[Android 多显示启动规则](https://source.android.com/docs/core/display/multi_display/activity-launch)和 [VirtualDisplay 标志](https://developer.android.com/reference/android/hardware/display/DisplayManager#VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY)
- 本轮并装包的专用 `review-browser`、`review-counter` 和 `review-switch` 在 Android 16 测试 AVD 上使用替代传输和真实私有显示，`review-chrome` 在首次使用页停止。它们不能证明同机无线配对、普通浏览器全流程、实际供应商或 PICO 双目支持。下方旧 trial 命令只针对其独立试验包，不用于验收本轮安装。

## 验证分层

专用 AVD 上安装调试包、测试包及已知签名的测试导出 APK。先核对设备序列号，再分别运行以下检查。

~~~sh
adb -s "$SERIAL" shell am instrument -w -e exercise device-tools dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s "$SERIAL" shell am instrument -w -e exercise device-screen dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s "$SERIAL" shell am instrument -w -e exercise device-input dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
~~~

`device-tools` 用真实 Koog 和合成回复验证图片、一次点击、旧帧拒绝和撤销，使用内存后端。`device-screen` 在 x86_64 AVD 核对导出包身份、未授权跨 UID 启动拒绝、私有屏、输入范围及敏感窗口保护。两者均不进行配对。

`device-input` 只在专用 x86_64 手机 AVD 运行。测试 APK 在自己的私有屏创建滚动列表和空文本框，使用合成模型回复驱动 Koog 工具。Android 仪器测试替代无线传输，按产品后端同一格式发送固定滑动和 `Hi42`。同时核对实际滚动距离、文本内容和三次取图。它不验证无线调试配对、跨应用焦点或真机输入法。

独立并装测试包还提供 `device-display`。只在自己的私有屏创建纯蓝测试窗口，核对尺寸和中心像素后关闭。它不配对、不发送输入，也不能证明设备支持无线调试。

`device-live` 只供本人在独立并装包 `dev.vklab.lab.device.trial` 中手动验收。使用测试 APK 中的离线模型响应和正常 Studio 任务执行器，测试程序不会填写配对码、选择审批模式或确认操作。仅这个已明确提示用户的测试会在并装包私有目录保存通过像素检查的前后两张计数器图。用它验证同设备无线 ADB 的真实效果，不能据此认定在线模型已经验证。

由本人确认后再进行下面的独立并装测试。核对序列号和目标签名。测试 APK 会等待本人从通用设置配对，最多等待 10 分钟。保留手动审批，在同一前台依次确认查看、点击、查看。只有两张真实图片均符合测试图案且回执成功才通过。

~~~sh
./gradlew -I tools/local_adb/trial.gradle :app:assembleDebug :app:assembleDebugAndroidTest
adb -s "$SERIAL" install app/build/outputs/apk/debug/app-debug.apk
adb -s "$SERIAL" install app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s "$SERIAL" shell am instrument -w -e exercise device-live dev.vklab.lab.device.trial.test/dev.vklab.lab.StudioAiChecks
~~~
