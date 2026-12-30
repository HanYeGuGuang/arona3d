# ARONA3D 安卓壳

WebView 壳应用，加载 ARONA3D 站点的教室场景（Filament WASM + WebGL2），保留麦克风语音输入、沉浸全屏、返回键回退、断网重试。

## 构建

```sh
# 需要 JDK 17、Android SDK（compileSdk 35）
./gradlew assembleRelease -Parona.url=https://你的域名/
# 产物：app/build/outputs/apk/release/app-release.apk
```

不传 `-Parona.url` 时用 `gradle.properties` 里的默认地址。

## 签名

`app/keystore/arona3d.jks` 存在时自动用于 release 签名（口令写在 `app/build.gradle.kts` 里，务必改成你自己的，并保管好这个 keystore）。
不存在时 release 包是未签名的，只能用 debug 包：`./gradlew assembleDebug`。

## 说明

- `minSdk 26`（Android 8.0+），WebView 需要支持 WebGL2；老机型 / WebView 版本过旧会白屏。
- 麦克风权限在首次点击网页里的语音按钮时弹窗。
- 页面地址在构建期烧进 `BuildConfig.ARONA_URL`，换域名要重新打包。
- 改了网页内容不用重装 APK（App 是远程加载），改了地址或壳代码才需要。
