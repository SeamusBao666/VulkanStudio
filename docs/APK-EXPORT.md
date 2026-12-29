# 离线导出独立 APK（实验）

在「工程」的当前工程卡片点击「APK」。填写应用名、包名、版本名和正整数版本号，使用应用名首字符生成图标，或选择工程内的 PNG / JPEG。选择本机已有签名密钥，或填写新密钥的名称。点击「编译并签名」后先保存整个当前工程，保存成功后停止正在编译或运行的本地预览。打开配置页、取消配置或保存失败都会保留预览。构建期间无法重新启动预览，结束后可手动运行。构建和验签成功后再选去向。点「预览清单」可以直接查看签名 APK 的 `AndroidManifest.xml`，返回后仍可保存或安装。预览使用 Android 解析的属性值，部分资源及枚举显示为数值。

| 选项 | 操作 |
| --- | --- |
| 新建保存（同名加编号） | 通过系统文件选择器新建 APK。同名时系统通常添加编号。 |
| 覆盖已有 APK | 选择原 APK，核对新旧文件名后确认。替换前检查文件是否变化，写完逐字节读回。 |
| 直接安装 | 直装版可用。默认勾选「安装后清理 APK」。取消勾选后，选择「新建保存」或「覆盖已有 APK」，先保存并读回核对，再交给系统安装。 |

每次打包默认清理。Android 安装器收到完整副本后，VicoFun 清理自己的临时目录。取消或安装失败也会清理。自行保存的副本始终保留。取消文件选择或写入失败可重新选择去向。首次使用可能需要在 Android 设置里手动允许来自 VicoFun 的安装，系统安装确认由用户操作。Play 版不申请安装权限，保留两种文件保存方式。导出的 APK 不继承安装权限。

手动编译运行、打包与两个「保存」按钮共用工程保存逻辑。内置 Agent 仅在新任务开始时自动保存，任务中的试跑使用草稿。第一次创建工程存档，之后更新同名存档，包括所有文件、目录和窗口设置。保存失败或检测到同名存档被另行更改时停止编译。编译失败或取消安装时，已保存的工程仍会保留。

默认按工程和架构复用已校验的编译产物。单独改包名、版本、清单或窗口设置时可以跳过 C++ 编译。若要忽略缓存，勾选「本次导出强制重新编译」，仅影响这次导出的所选架构。无论是否复用，每次都会使用当前配置生成新的 APK、签名并验签。工程 ZIP 不包含编译缓存或签名密钥。

默认勾选本机架构，至少选一项。接收方需要 Android 14 或更高版本。安装后 Android 会选择设备支持的原生库。

| 使用场景 | 目标架构 | 文件名后缀 |
| --- | --- | --- |
| 64 位 ARM 手机或头显 | arm64-v8a | `-arm64-v8a.apk` |
| x86_64 模拟器 | x86_64 | `-x86_64.apk` |
| 不确定接收方架构 | 两项都勾选 | `-universal.apk` |

通用包包含两套原生库，资源包只有一份。两种架构的 C++ 分别编译和链接，耗时会增加。任一架构失败会停止导出。若当前安装渠道只提供本机架构的运行库，请改用双架构的 VicoFun 安装包。应用仍需满足目标设备的 Vulkan、OpenXR 或其他运行时要求。

**请先用测试工程和测试密钥试用。** 同一应用升级需要相同包名、相同签名密钥和递增的版本号。本版使用 Android Keystore 的本机 RSA 密钥，不支持导入、导出或跨设备恢复。卸载 VicoFun、清除其数据或丢失设备都会影响后续升级。图形与空间工程在 VicoFun 内试跑时可与编辑器共享 UID，只运行可信工程。独立安装后，应用有自己的 UID 和数据目录。

## 启动窗口

在「工程 → 窗口」选择启动方向和显示方式，再点「APK」导出。例如，选择「横屏」和「沉浸全屏」会让独立应用启动时向系统请求横屏并隐藏系统栏。是否避开挖孔和是否保持屏幕常亮可分别设置。默认沿用普通窗口。旧 APK 要重新导出才会带上新设置。

「窗口」随工程存储为可选的 `window` 字段，未配置时保留原格式。APK 单独打包为 `assets/studio-window.json`，只有平面入口读取。可用 [窗口接口](../README.md#窗口与多指输入) 查询实际尺寸、旋转角、系统栏和遮挡区域。渲染、投影和输入适配由工程处理。

## VR 窗口和权限

独立应用不会添加 VR 按钮。编辑器工具栏仍保留调试入口。用 `studio::vr_available()` 查询入口，在点击时调用 `studio::enter_vr()` 或 `studio::exit_vr()`，以 `studio::vr_active()` 为准。曙光号和星环已有画内开关。有平面入口时由工程决定何时切换。只有 VR 回调的程序自动进入，正常退出时结束应用。

两个窗口同时显示时，平面窗口仍可接收系统交付的触摸，画内开关和摇杆都由工程处理。系统隐藏平面窗口时，请用返回键、工程内退出控件或 `host->request_exit()` 退出。双入口程序正常退出 VR 后保留平面运行。长循环应检查 `host->stop_requested()` 并及时回收资源。

勾选状态来自工程自己的清单。新版曙光号和星环示例随工程声明手部追踪，旧副本不会被改写，按需在导出页勾选。独立应用有单独的系统授权记录。

| 选项 | APK 清单 | `studio::permission` |
| --- | --- | --- |
| 手部追踪 | `android.permission.HAND_TRACKING` 和 `com.picovr.permission.HAND_TRACKING` | `android_hand_tracking` 和 `pico_hand_tracking` |
| 相机 | `android.permission.CAMERA`，摄像头和自动对焦可选 | `camera` |
| 麦克风 | `android.permission.RECORD_AUDIO`，麦克风可选 | `microphone` |

图形工程可以通过 `studio_permissions.hpp` 的 `check_permission` 查询。缺少声明、系统不认识该手部权限或使用隔离控制台时返回 `ENOTSUP`。需要时由工程在用户操作后、平面窗口位于前台时调用 `request_permission`。声明本身不会触发 VicoFun 申请权限。设备运行时在启用相关功能时也可能发起系统询问。由用户选择授权或拒绝，工程自行处理未授权和追踪数据不可用。

## 工程清单

| 来源 | 作用范围 |
| --- | --- |
| VicoFun 自用 | 编辑、预览和发布渠道的能力由 VicoFun 安装包自己的清单决定。工程无法在运行时给已安装的 VicoFun 添加声明。 |
| 常用勾选项 | 在「工程 → APK」分别选择 Android XR 手部追踪、PICO 手部追踪、相机和麦克风。 |
| 自定义条目 | 在同页点「添加清单条目」选择请求权限、元数据或调用限制。点已有条目可以编辑或删除。 |

后两类共用根目录的 `apk-manifest.json`。点「将清单应用到工程」先更新当前工作区，按原有的保存操作存档。点「编译并签名」会应用并保存整个工程。也可以直接编辑这个文件。它跟随工程复制、保存、导入和分享，不参与本地 C++ 编译，不要放入密钥。收到其他人的工程后请先核对其中的权限和调用限制。

例如，这份工程需要网络，并给应用、平面入口和 VR 入口分别指定元数据。

```json
{
  "permissions": ["android.permission.INTERNET"],
  "application": {"metaData": {"demo.enabled": true, "demo.version": 3}},
  "activity": {"metaData": {"demo.mode": "2d"}},
  "vrActivity": {"metaData": {"demo.mode": "vr", "demo.scale": 1.25}}
}
```

- `permissions` 对应清单根节点的 [uses-permission](https://developer.android.com/guide/topics/manifest/uses-permission-element)。可以填 Android 或厂商权限名。新增声明不会自动提供 C++ 封装或代办运行时授权。隔离控制台仍使用独立身份。
- `application`、`activity`、`vrActivity`、`spatialActivity` 分别对应应用、ProgramActivity、XrRunActivity 和 SpatialContainerActivity。每个对象可含 [metaData](https://developer.android.com/guide/topics/manifest/meta-data-element) 键值表，支持字符串、布尔、32 位有符号整数及有限单精度浮点数。同名键可以在不同作用域取不同值。字符串 `"001"` 保持字符串类型。
- 各对象的 `permission` 是**限制调用方**的单个权限名。[应用级限制](https://developer.android.com/guide/topics/manifest/application-element) 会被组件继承，[Activity 级限制](https://developer.android.com/guide/topics/manifest/activity-element) 可单独覆盖。若桌面不持有所需权限，可能无法启动应用。一般开发时留空即可。
- 只接受上述结构，拒绝重复项、未知属性和嵌套数据值，不合并原始 XML。文件上限 64 KiB，权限和元数据合计至多 256 项。签名后使用系统包管理器核对权限、调用限制、作用域和值类型。
- 导出时按各架构最终链接的入口和依赖决定所需的运行时声明。普通空白控制台不请求 OpenXR 权限。VR 窗口保留 `org.khronos.openxr.intent.category.IMMERSIVE_HMD`。纯 Spatial 和混合程序共用一个 Spatial 容器类，保留 `pvr.app.type=2d`，不允许在该作用域重写这个保留键。VR 和 Spatial 的元数据或调用限制不会启用相应组件。如果所选架构均未用到该组件，生成的 APK 省去该 Activity，导出页和预览会提示省略的作用域。工程仍保留原配置。根节点显式请求的权限独立生效。

## 打包边界

- 构建 VicoFun 时，Gradle 将 [standalone](../standalone/build.gradle) 编译为未签名的运行模板。模板只编译白名单内的运行服务、窗口、触摸和文件接口。普通控制台继续使用隔离服务。独立应用不依赖 VicoFun 的包、文件或服务。
- 导出时，[LocalClang](../app/src/main/java/dev/vklab/lab/LocalClang.java) 只准备一次源文件、着色器和映射资源。打包器为每个目标 ABI 加入对应运行器和用户库，按各自 ELF 的 `DT_NEEDED` 选择 OpenXR 和公开版 Spatial Loader。交叉编译所需运行库只取自本机已安装的 VicoFun 主包和分包。小资源和编译后的着色器已链接进用户库。未附带源码、运行输入输出、编辑器、编译器、密钥或 AI 组件。
- [ApkTemplate](../app/src/main/java/dev/vklab/lab/ApkTemplate.java) 修改自带模板的二进制清单与资源表。未压缩的资源表按 4 字节对齐，原生库安装时解压。Android apksig 在本机签名并核对签名证书，随后 Android 包管理器核对包名、版本、组件元数据和调用限制。导出校验和预览都读取签名 APK 内的 `AndroidManifest.xml`，逐项核对 `uses-permission`。部分系统会在 `PackageInfo.requestedPermissions` 中补充隐式权限，导出时只比较 APK 实际声明的权限。设备无需另装 Gradle、AAPT2、PRoot 或使用云服务。
- 保存前先解析系统提供的应用缓存目录别名，再创建本次打包目录。目录内的符号链接仍会被拒绝。目标文件通过系统选择器提供的 URI 写入。新建模式无法确认目标为空时停止保存。覆盖模式会先备份，再次确认目标内容未变才写入。文件提供方不保证原子替换，失败时尝试恢复并读回。恢复未完成时，下一次打开 APK 面板可另存备份。
- 独立 APK 内置导出时的运行框架。升级 VicoFun 后，已有独立应用需要用原包名、原签名密钥和更高版本号重新导出安装，才能获得运行框架修复。
- Android 14 设备使用较新 NDK 符号时仍需自行检查兼容性。控制台 stdin 为 EOF。独立包保留手动文件选择和另存接口，运行前未导入 input。独立包默认不请求网络权限。按需在工程清单声明。工程需要自行处理可选运行时缺失。

## 复测

用 `gradlew.bat --offline :app:assembleDebug :app:assembleDebugAndroidTest :app:lintDebug` 构建。首次构建需要预先准备仓库 SDK 和 Gradle 依赖。以下示例使用专门的、已核对名称的 x86_64 测试 AVD。只在构建机安装 VicoFun 和测试包。关闭构建机的 Wi-Fi 和移动网络后，执行 [ApkChecks](../app/src/androidTest/java/dev/vklab/lab/ApkChecks.java)。

```powershell
if ((adb -s emulator-5574 emu avd name | Select-Object -First 1).Trim() -ne 'ExportBuilder') { throw 'Unexpected AVD' }
adb -s emulator-5574 install -r app/build/outputs/apk/debug/app-debug.apk
adb -s emulator-5574 install -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb -s emulator-5574 shell am instrument -w -e exercise apk dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5574 shell am instrument -w -e exercise apk-permissions dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5574 shell am instrument -w -e exercise apk-window dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
adb -s emulator-5574 shell am instrument -w -e exercise apk-xr dev.vklab.lab.test/dev.vklab.lab.StudioAiChecks
```

四项应分别报告 `PASS apk`、`PASS apk-permissions`、`PASS apk-window`、`PASS apk-xr`。其中 [WindowChecks](../app/src/androidTest/java/dev/vklab/lab/WindowChecks.java) 从独立 C++ 源文件验证窗口接口、隔离控制台、工程保存及 JSON 和 ZIP 往返，另用源码未修改的 Vulkan 方块验证窗口默认值。[DeliveryChecks](../app/src/androidTest/java/dev/vklab/lab/DeliveryChecks.java) 随 `apk` 运行，覆盖多文件工程保存和存档冲突、文件替换和安装选项。安装器测试只暂存、读回和放弃会话，未提交系统安装。测试用随机生成的临时密钥，测试结束即删除。只在同一次运行中生成的包之间测升级。测试文件在调试版的 cache 目录，用二进制流读回。

```powershell
if ((adb -s emulator-5574 emu avd name | Select-Object -First 1).Trim() -ne 'ExportBuilder') { throw 'Unexpected AVD' }
$bt = Join-Path $env:ANDROID_HOME 'build-tools/36.0.0'
foreach ($name in 'blank-1-x86_64','blank-2-x86_64','cube-1-arm64-v8a','cube-2-universal','window-1-universal','windowcube-1-universal','orbit.dual-1-universal') {
    $apk = "dev.example.$name.apk"
    python -c "import pathlib,subprocess;pathlib.Path('$apk').write_bytes(subprocess.check_output(['adb','-s','emulator-5574','exec-out','run-as','dev.vklab.lab','cat','cache/$apk']))"
    & "$bt/zipalign.exe" -c -P 16 4 $apk
    & "$bt/apksigner.bat" verify --verbose --print-certs $apk
}
```

选用未安装 VicoFun 和同名测试应用的干净目标。普通 Android 安装 blank、cube、window 和 windowcube。OpenXR 的 orbit 和 dawn 在 Android XR 模拟器或支持的头显上运行。apk-xr 还会用普通工程验证自定义元数据和权限声明，并从签名 APK 读回权限声明，通过系统包管理器核对可选硬件和 Activity 元数据。核对两版 blank 签名证书相同、覆盖安装后首次安装时间保持不变。重新跑测试会产生不同签名，保留旧设备的数据，改用新的目标 AVD。

| 测试环境 | 实测结果 |
| --- | --- |
| 三星 S26，Android 16，arm64-v8a | `apk-permissions` 验证无权限、相机与自定义权限、增加 VR 入口三种导出。系统额外返回 `com.samsung.android.permission.GET_APP_LIST`，签名清单没有该声明。三种导出均通过，故意漏写或多写权限时校验仍会拒绝。 |
| 平面窗口，Android 16 手机模拟器 | 预览和独立窗口测试均依次进入横屏沉浸、竖屏边到边、普通布局，输出 `window PASS` 和 `exit=0`。独立应用在 x86_64 和模拟器 ARM64 转译下运行。未安装 Studio 的 ExportPhone 上，windowcube 关闭挖孔避让后，SurfaceView 为 2280 × 1080，系统截图中可见方块持续旋转。首次全屏提示占焦时只校验画面，未注入触摸或代点确认。 |
| ExportBuilder，Android 16，x86_64 | 飞行模式开启、Wi-Fi 关闭。用缓存目录别名复现路径检查失败，修正后用 MediaStore 新建测试文档，保存 APK、逐字节读回并确认拒绝覆盖。ARM64 单架构方块可通过系统 ARM 转译运行，覆盖安装双架构版后，分别选用 arm64-v8a 和 x86_64 运行，均显示方块。 |
| ExportPhone，Android 16，x86_64 | 空白 C++ 工程读取 70,001 字节资源的末字节，再通过 stdio 写入、读回 output。两版显示 `asset=93 file=93` 和 `exit=0`。同签升级成功。Vulkan 方块连续两张系统截图角度不同，切到后台返回后继续绘制，退出后服务终止。 |
| ExportAndroidXR，Android XR Preview API 34，x86_64 | 双架构星环进入 VR，记录到 1,823 次双目提交。返回平面窗口时图形进程不变，再返回后运行服务结束。计数来自工程成功提交后的回调，未做眼图像素验证。 |
| Android XR Preview API 34，曙光号双架构 APK | 系统合成画面中仅有工程自己的画内 VR 按钮，图标位于右上角。连续两轮画内进入、系统返回后图形进程不变。另两轮在 VR 运行时将平面任务移至模拟副屏，调整到 1050 × 1400，点画内按钮退出，平面进程和图形进程均保留。 |
| PICO B3110 真机，arm64-v8a，清单扩展前的测试版 | 原包有两条 OpenXR 权限和 SpatialContainerActivity的 2D 标签，缺少手部声明。修复版独立测试包读回手部权限，进入 VR 并收到超过 1,400 次双目提交。系统权限对话框由用户处理，未确认实机手部追踪和画内退出。 |
| Android 16 手机模拟器，编辑器 | 用第二屏保持平面窗口可见，`vr-switch` 检查画内与工具栏交替进出，`vr-panel` 检查摇杆窗口帧率。以测试回调替代真实 OpenXR 会话。另通过 `vr-events`、`vr-playback` 和 `runtime-permissions`。 |

三星 S26（SM-S9420，Android 16，arm64-v8a）冷启动时，系统可能先让绑定调用返回 false，再送达服务连接。独立 APK 和编辑器都会保留这次请求，等待连接回调，启动等待上限为 15 秒。回归测试在真实绑定后模拟这个返回值。真机用原 APK 的原生程序和修复后的运行框架另包验证了冷启动、后台恢复、退出及重开。

验证使用编译器和打包器的真实调用，未代替用户选择密钥或确认系统保存。未验证独立 APK 的 PICO Spatial 容器显示、头显眼图像素或商店分发。
