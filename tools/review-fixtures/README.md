# 独立网页夹具

`dev.vklab.qa.publicpage` 只在开发者自己的空白 Android 16 x86_64 AVD 上安装。只加载 IANA 的公开说明页，关闭 Cookie、文件和内容访问，默认不启用 JavaScript。输入框用于页内查找。Secure 按钮仅对本窗口加 FLAG_SECURE。无 Studio 依赖、控制接口或账号。这个普通应用只用于验证私有显示的输入和窗口保护，不是交付浏览器。

在仓库根目录用 JDK 17 或更新版本及 Android SDK 36 编译。下列命令在 POSIX 环境创建临时测试签名。Windows 可使用对应的 .exe 和 .bat。请勿使用正式证书。

~~~sh
set -eu
t=$(mktemp -d)
a="$ANDROID_HOME/platforms/android-36/android.jar"
b="$ANDROID_HOME/build-tools/36.0.0"
mkdir "$t/classes" "$t/dex"
javac -source 17 -target 17 -encoding UTF-8 -cp "$a" -d "$t/classes" tools/review-fixtures/PublicPage.java
jar -cf "$t/fixture.jar" -C "$t/classes" .
"$b/d8" --min-api 34 --lib "$a" --output "$t/dex" "$t/fixture.jar"
"$b/aapt2" link --manifest tools/review-fixtures/AndroidManifest.xml -I "$a" -o "$t/page.apk"
jar -uf "$t/page.apk" -C "$t/dex" classes.dex
"$b/zipalign" -p 4 "$t/page.apk" "$t/aligned.apk"
keytool -genkeypair -alias QA -keystore "$t/qa.jks" -storepass testonly -keypass testonly -keyalg RSA -dname CN=Fixture -validity 5
"$b/apksigner" sign --ks "$t/qa.jks" --ks-pass pass:testonly --out "$t/browser.apk" "$t/aligned.apk"
"$b/apksigner" verify "$t/browser.apk"
~~~

先核对 `adb -s "$SERIAL" emu avd name` 和包名。只向专用、未登录的 AVD 安装全新测试包，若已有同名应用就停止，勿使用覆盖安装。Studio 及其 androidTest 包须使用 `dev.vklab.lab.review.dec28` 并装构建。各测试用以下入口独立运行。

~~~sh
adb -s "$SERIAL" shell am instrument -w -e exercise "$MODE" dev.vklab.lab.review.dec28.test/dev.vklab.lab.StudioAiChecks
~~~

- `review-export` 在测试包内用临时身份导出 x86_64 计数器。取回 `/sdcard/Android/data/dev.vklab.lab.review.dec28/files/review-counter.apk`，核对包名 `dev.vklab.qa.increment`、签名和未安装状态后手动安装。
- `review-entry` 在默认浏览器为 Chrome 的测试镜像上进入 AI 设置，核对两个签名后取消。`review-browser` 对本夹具执行观察、点按、文字、回车查找、滑动和安全窗口拒绝。`review-counter` 验证计数器。`review-switch` 测试帧、显示归属和撤销。只在上述专用无个人内容的夹具上取证。
- `review-chrome` 只适用于本人准备好的全新无隐私 Chrome 测试环境。首次使用页面会导致启动被拒。测试不会代替本人接受协议。窗口检查和输入复用生产代码，传输由仪器测试替代。未经过同机无线 TLS 配对。
- `review-recovery` 和 `review-agent` 会写入一次性工程并使用合成模型。`review-images` 核对两张测试 PNG 的模型请求顺序和解码像素。`preview-foreground` 只验证前台纯对话预览。不要在任何用户工作环境执行这些测试。
