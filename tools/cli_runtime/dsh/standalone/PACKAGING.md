# DSH 独立组件 v2

个人组件使用 `dev.vklab.lab.dsh`，宿主为 `dev.vklab.lab`。仅 ARM64，输出未签名包。安装前需由发行流程与宿主使用同一身份签名。脚本不接受个人签名密钥。测试组件绑定 `dev.vklab.lab.cliproof`，以既有测试证书构建，支持 x86_64 或 ARM64。

两个变体都采用 minSdk 34、targetSdk 36、versionCode 2。使用签名级 `<host>.dsh.BIND` 权限保护服务和首次可见启动入口。Binder 协议保持 `<host>.dsh.v1`。调用方与组件使用不同 UID。宿主保管账号密钥，组件仅通过文件描述符接收本轮短期本机代理访问凭证。INTERNET 用于 Node 访问本机端口，SDK 启动脚本限制目标端口，Android 此权限本身也允许访问公网。

## 构建

从仓库根目录运行。需 JDK 17 或更高、Android SDK 36、Build Tools 36.0.0、NDK 27.2.12479018 和 Python 3.13。先准备 `package_sdk.py` 验过的 sdk.zip，以及 [许可生成器](../notices/README.md) 输出的 ARM64 dsh-notices.zip 和 x86_64 dsh-notices-x86_64.zip。两种 ABI 的声明分别生成，文件内容不可互换。

~~~powershell
$private = (Resolve-Path ..\..).Path
$assets = Join-Path (Resolve-Path ..).Path 'lab\bundle'
$out = Join-Path (Resolve-Path ..).Path 'unsigned'
$native = "$private\QA87-ACP\qa92-check\native"
$sdkTree = "$private\DshPiQA88\lab\pi-root\sdk-0.4.0-rc.2-47a3ceb09639"
$notices = "$private\CodexFinish\round1\notices\runtime-notices.zip"
python -B tools\cli_runtime\dsh\notices\bundle.py --sdk $sdkTree --native $native --runtime-notices $notices --abi x86_64 --output "$assets\dsh-notices-x86_64.zip"
$common = @('-B','tools\cli_runtime\dsh\standalone\pack_component.py','--native',$native,'--assets',$assets)
python @common --variant personal --abi arm64-v8a --out "$out\VicoFun-DSH-2-ARM64-UNSIGNED.apk"
python @common --variant qa --abi x86_64 --out "$out\VicoFun-DSH-QA-2-X86_64.apk" --debug-keystore "$private\Experiments\CodeMode-f866e58\test-home\debug.keystore"
~~~

使用未占用的输出文件名。每份 APK 都有同名 JSON，记录发布前摘要、条目、源文件与身份。签名会改变 APK 摘要，完成签名后需重新核对包名、签名和文件摘要。宿主通过包管理器检查已安装组件及 UID。可从对应 APK 中提取 `assets/dsh-notices.zip` 查阅许可。此脚本不安装组件或访问设备。
