# GMS Installer

一个用于 Android 设备的谷歌三件套实时安装与更新工具，支持在国内网络环境下直接获取最新安装包。

支持组件：
- Google 服务框架（`com.google.android.gsf`）
- Google Play 服务（`com.google.android.gms`）
- Google Play 商店（`com.android.vending`）
- Google 账号管理程序（`com.google.android.gsf.login`，仅 Android 7.1 及以下需要）

## 解决的问题

平时给国行安卓机补全或更新谷歌服务，通常要到处找对应 Android 版本、CPU 架构的 APK，很多站点国内还打不开，分包格式（XAPK / APKM）在部分国产系统上也容易被系统安装器拦截。

这个工具做的事情比较直接：

1. 自动识别本机 Android 版本、API 级别、主 ABI 和当前已装状态，过滤不兼容版本并防止降级。
2. 优先走国内可直接连通的源，并尽量选单 APK 格式以减少分包安装失败：
   - **GSF**：Android 11–16 优先从 MindTheGapps（GitLab）获取对应系统版本的官方签名原包，低版本或异常时回退 CDNPure 等源。
   - **GMS**：优先从 CDNPure 获取单 APK，支持多线程断点续传。
   - **Play 商店**：优先走小米应用商店 CDN 直链，异常时回退 CDNPure。
   - 同时保留 APKMirror、APKPure、Aptoide 作为备用源，也可以在设置里切换线路或填写自定义 HTTP 代理。
3. 支持最多 4 线程分片下载、断点续传、后台预下载下一个组件，下载完成后校验文件大小、ZIP 文件头与已知摘要。
4. 常规模式调用系统/第三方安装器完成安装，并结合系统包变更广播和前后台状态判断安装结果；已 Root 设备可在设置中开启静默安装（`su` + `pm`）。

## 使用说明

- 最低支持 Android 6.0（API 23），已适配到 Android 15 / 16。
- 首次使用需要授予“安装未知应用”权限。
- 下载和安装过程不需要科学上网；安装完成后如果要登录 Google 账号或正常访问 Play 商店，仍需要能连接 Google 的网络环境。
- 部分国产 ROM（小米、OPPO、vivo、华为等）对预置 GMS 开关或后台安装有额外限制，遇到问题可以点顶栏提示查看排查项，或者在右上角查看诊断日志。

## 本地构建

环境要求：JDK 17、Android SDK（Compile SDK 35）。

```bash
# 运行单元测试
./gradlew --no-daemon testDebugUnitTest

# 构建 Debug APK
./gradlew --no-daemon assembleDebug

# 构建 Release APK（未签名）
./gradlew --no-daemon assembleRelease
```

构建产物位于 `app/build/outputs/apk/`。

## 声明

本项目仅用于查询和下载第三方公开源及上游官方签名的 APK 安装包，不托管也不修改任何 Google 应用文件，与 Google LLC 无关联。
