# Computer Use 测试导出的独立应用

直装版默认关闭。适用于主用户中本人导出、签名并安装的无权限 Studio 应用。只选择可信且画面不含个人信息的程序。Play 版不打包本机 ADB 后端。导出应用没有新增控制接口或依赖。

## 使用

1. 在 AI 页选择支持图片的模型和 Agent 模式。把 Studio 和 Android「无线调试」放在分屏中。系统设置和授权由本人完成。
2. 在 Studio 点「AI → 通用设置 → Computer Use」。输入已安装的导出应用包名，核对版本号与当前签名 SHA-256。若应用仍在运行，请本人退出后再试。
3. 在 Studio 的配对窗口输入无线调试主页端口、配对弹窗端口和六位配对码。只填端口，不要在对话中粘贴配对信息。点「配对本机」。
4. 保持 Studio 前台，在连接后 3 分钟内发送任务。例如「查看我选定的应用，点击画面中央一次，再查看并报告变化」。确认任务、目标和图片接收方。默认手动审批每次查看和输入。即使本人已选自动审批，每次设备会话仍需单独同意。
5. 可在通用设置点「停止 Computer Use」，或用 Agent 的任务停止按钮。退到后台、重载工程、取消、到期、连接断开或授权失效后不会自动重连。系统配对列表中可由本人移除 Studio-Device。

配对码、端口、目标选择与批准按钮均不在可操作工具树中。配对凭据和设备任务授权窗口单独禁止截屏，普通编辑器和 Agent 界面仍可录制。图片可能随当前任务历史反复传给用户确认的模型，受任务图片和内存预算约束。产品路径不会把私有屏录制为文件。用户应避免让目标程序显示敏感内容。

## 四个内置动作

| 动作 | 约束 |
| --- | --- |
| `device_view` | 首次查看启动已核对的导出应用。返回 720 × 480 的私有屏 PNG 和本次 `deviceFrame`。 |
| `device_tap` | 输入帧标识及 `x,y`。单次点击，坐标范围 0 到 1000，左上为原点。 |
| `device_swipe` | 另加 `endX,endY,durationMs`。40 到 1000 毫秒。 |
| `device_text` | 已有焦点时输入 1 到 32 位非敏感 ASCII 字母或数字。无剪贴板、快捷键或任意按键。 |

每次输入都要匹配最近发给模型的画面，45 秒内有效，只能消费一次。画面变化、用户补充或任务结束都会让旧输入失效。触摸目标若尚未聚焦，会先在 (60, 72) 按下并取消，重新核对窗口和画面再发送手势。程序可能在按下时产生副作用，测试前请确认该点可安全触碰。文本不自动取得焦点。发送成功只表示输入已派发，必须再次查看才能判断实际效果。禁止重放不确定的操作。

## 实现边界

- Koog 原生工具经 `TaskActions`、`StudioActionSchema`、`StudioOperator` 和 `StudioActions` 进入 `DeviceExecutor`。现有图片传输负责模型适配。没有额外的模型循环。Chat、分享、MCP、App Functions 和网页检索均不继承本次授权。
- `DeviceControlBackend` 仅提供查看、类型化输入、存活检查和关闭。直装版的 `LocalAdb` 仅连接 127.0.0.1，使用系统一次性配对、临时密钥、TLS 和受限的固定服务。编译时适配见 [upstream.py](../tools/local_adb/upstream.py)。ADB 使用自身的配对协议，TLS 端的自签名证书不经过公网 CA 校验。不得复用此连接处理其他网络请求。
- 按指定包查询当前单签名、版本、安装路径、更新时间、UID、程序入口、组件和权限，要求独立安装且禁用调试和备份。仅兼容三星额外报告且明确未授予的 GET_APP_LIST。结构检查不能证明程序来自可信作者，用户必须亲自核对来源和签名。
- 使用独占内容的非安全私有显示和 ImageReader，不采集系统桌面或其他显示。启动回执、当前活动、UID、任务、显示和焦点都必须对应。无法确认时停止，不回退到默认屏。受保护内容遵守系统限制。动态画面、复用旧任务、厂商窗口输出差异或不支持虚拟显示的设备都可能导致拒绝。
- 适用范围限于这类导出应用。普通第三方应用、系统设置与任意系统命令不属于此能力。网页资料用独立的 Web 工具。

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
