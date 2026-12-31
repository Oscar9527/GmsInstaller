# GMS Installer

一个面向 Android 设备的谷歌三件套实时安装与更新工具，默认优先走国内可直连的下载源，不依赖科学上网环境即可获取和安装最新版本。

可直接前往 [Releases 页面](https://github.com/Oscar9527/GmsInstaller/releases/latest) 下载签名好的 APK 安装使用。

## 界面预览

以下截图均来自实机（Android 15，未开启科学上网，直连 Wi-Fi）：

<table>
  <tr>
    <td align="center"><img src="docs/screenshots/home.png" width="260" alt="主界面与多线程下载" /></td>
    <td align="center"><img src="docs/screenshots/settings.png" width="260" alt="线路与设置面板" /></td>
    <td align="center"><img src="docs/screenshots/logs.png" width="260" alt="内置诊断终端" /></td>
  </tr>
  <tr>
    <td align="center"><b>主界面与分片下载</b></td>
    <td align="center"><b>线路切换与高级设置</b></td>
    <td align="center"><b>实时诊断日志</b></td>
  </tr>
</table>

- **主界面**：一页展示设备信息、组件就绪状态以及全部核心组件；下载时展示实时速度、剩余时间、线程数和队列进度。
- **线路与设置**：可切换 3 种下载线路、配置自定义 HTTP 代理、开关多线程分片与后台预下载、管理缓存，已 Root 设备可开启静默安装。
- **诊断终端**：记录每次版本查询的耗时、命中的源、回退过程和安装结果，方便排查网络或系统拦截问题，支持一键复制。

## 支持组件与安装顺序

一键安装严格按照依赖顺序执行，已达到最新版本的组件会自动跳过：

| 顺序 | 组件 | 包名 | 说明 |
| --- | --- | --- | --- |
| 1 | Google 服务框架（GSF） | `com.google.android.gsf` | 基础注册与系统通信框架，需匹配本机 Android 大版本 |
| 2 | Google 账号管理程序（GAM） | `com.google.android.gsf.login` | 仅 Android 7.1（API 25）及以下需要，新系统默认隐藏，可在设置中手动显示 |
| 3 | Google Play 服务（GMS） | `com.google.android.gms` | 核心 API、推送与账号认证服务 |
| 4 | Google Play 商店 | `com.android.vending` | Google 官方应用商店 |

## 多源直连与线路策略

很多国行设备在没有科学上网时无法访问 APKMirror / APKPure 主站，因此本项目接入了多个上游源，按组件特征自动组合优先级：

| 下载源 | 覆盖组件 | 国内直连 | 说明 |
| --- | --- | --- | --- |
| **MindTheGapps（GitLab）** | GSF（Android 11–16） | 可直连 | 直接拉取对应 Android 版本分支的 Google 官方签名原包，支持 HTTP 206 断点续传 |
| **CDNPure** | GMS / GSF / Play 商店 / GAM | 可直连 | 实时解析 `d.cdnpure.com` 下载跳转，默认优先单 APK，支持多线程分片 |
| **小米应用商店 CDN** | Play 商店 | 可直连 | 通用 HTTPS 接口（不限制手机品牌），国内宽带下载速度较快，附带 MD5 校验 |
| **APKMirror** | 全部组件 | 视网络而定 | 备选与国际代理优先源，支持版本页二级链接解析和 `.apkm` 分包 |
| **APKPure（Protobuf API）** | 全部组件 | 视网络而定 | 纯 Kotlin 解析 Protobuf 响应，支持 `.apk` 和 `.xapk` |
| **Aptoide** | 全部组件 | 视网络而定 | 兜底 JSON 接口 |

在设置面板中提供三种线路模式：

- **智能直连（免科学上网，默认）**
  - GSF：`MindTheGapps -> CDNPure -> APKMirror -> APKPure -> Aptoide`
  - GMS / GAM：`CDNPure -> APKMirror -> APKPure -> Aptoide`
  - Play 商店：`小米 CDN -> CDNPure -> APKMirror -> APKPure -> Aptoide`
- **仅国内直连（免科学上网）**：只查询国内直连与兜底直连源，不尝试海外源。
- **国际代理优先**：适合已开启代理或海外网络环境，优先查 APKMirror 与 APKPure，可看到更多历史变体。

如果本机挂了本地代理（例如 `127.0.0.1:7890`），也可以在设置中填写自定义 HTTP 代理，保存后会立即重建客户端并刷新在线版本。

## 版本筛选与下载安装机制

### 自动版本匹配
- 自动读取本机 Android 版本、API 级别、主 ABI（如 `arm64-v8a`）和当前已装包信息。
- **GSF 版本对齐**：校验 `minSdk`、版本号与 Android 大版本映射，避免把 Android 14 的 GSF 装到 Android 15 导致降级失败或无法运行。
- **GMS 变体过滤**：自动避开 Android TV、Wear、Go 等非手机变体，按 CPU 架构和屏幕密度偏好排序。
- **单 APK 优先**：非 Root 模式下优先选择纯单 APK 格式，减少国产系统拦截分包会话的概率；如需指定其他版本，可点组件卡上的「切换版本」手动选择。
- **防降级保护**：检测到系统分区预置了未启用的高版本组件时，自动过滤掉低于该系统版本的安装包。

### 多线程下载与校验
- 默认开启多线程下载。小于 4 MiB 的安装包走单路，支持 HTTP Range 的大文件按大小分配 **4 到 8 路并发**，空闲的下载线程继续领取剩余分片。32 MiB 及以上的 HTTP/2 下载可使用两个连接池，减少所有分片共用一条 TCP 连接时的等待。
- 上游为同一版本提供主备地址、明确大小和有效摘要时，首次分片下载会同时尝试读取两端的前 64 KiB。优先使用率先返回有效数据的地址，保留已读取的内容，取消另一路。断点续传和需要额外请求头的下载跳过这一步。
- 分片进度写入 `.part.meta`。服务器提供强 ETag 时，续传会检查文件标识并通过 `If-Range` 请求分片。服务器忽略探测请求的 Range 并返回完整文件时，直接保存该响应。分片被拒绝或收到 HTTP 429 时，自动切回单路下载。
- 以上优化适用于三种线路模式，保留各自的源优先级和代理设置。实际速度受运营商线路、代理、上游限速和设备写入性能影响。若网络限制并发连接，可在设置中关闭「多线程下载」。
- 开启「后台预下载」后，在系统安装当前组件期间会在后台提前下载队列中的下一个组件。
- 下载完成后检查文件大小、ZIP 文件头（`PK\x03\x04`）以及源提供的 SHA-1 / MD5 摘要，安装前校验基础 APK 包名与版本号。

### 通用安装与 Root 模式
- **常规模式（无需 Root）**：
  - 单 APK 通过 `FileProvider + Intent.ACTION_VIEW` 调用系统或用户设置的第三方安装器。
  - 针对部分第三方安装器或 OEM 跳板安装器会提前返回 `onActivityResult` 的问题，内部同时监听 `ACTION_PACKAGE_ADDED / REPLACED / CHANGED` 系统广播，并结合前后台生命周期与切回后的短暂轮询判断安装是否真正落盘。
  - `.xapk` / `.apkm` 分包会自动按主 ABI 筛出单个兼容分包并通过 `PackageInstaller.Session` 提交，拆包过程做了路径穿越（Zip-Slip）防护。
- **Root 静默安装（可选）**：
  - 检测到 `su`（兼容 Magisk 与 KernelSU `/product/bin/su`）后，可在设置中开启「Root 静默安装（免弹窗）」。
  - 通过 `pm install-create / install-write / install-commit` 直接静默安装单包与分包，并支持对系统分区残留未启用组件执行 `pm install-existing --user 0`。

## 使用说明与常见问题

1. **为什么装完之后登录 Google 账号还是连不上？**
   本工具解决的是“免科学上网把最新谷歌三件套下下来并装好”。安装完成后，首次登录账号或正常加载 Play 商店内容，网络请求是直接发往 Google 服务器的，这一步仍需要可访问 Google 的网络环境。
2. **首次安装提示需要权限怎么办？**
   Android 8.0 及以上安装 APK 必须允许“安装未知应用”，按顶部黄色提示条进入系统页面勾选即可，返回后会自动刷新状态。
3. **国产 ROM 有哪些常见限制？**
   - 小米 / 红米 / OPPO / vivo：部分机型系统设置里自带「Google 基础服务」总开关，如果装完后服务仍无法启动，检查该开关及应用自启动权限。
   - 华为 / 荣耀 / 鸿蒙：是否能正常登录取决于具体机型的系统底层支持情况。
   - 三星：如果系统提示拦截，检查设置里的「自动拦截程序」。
   - 遇到系统安装器拦截分包时，点「切换版本」改选纯 `APK` 格式通常即可解决。
4. **如何清理下载过的安装包？**
   进入右上角「设置」->「安装包缓存」->「一键清理」。

## 项目结构

```text
app/src/main/java/com/gms/installer/
├── MainActivity.kt                  # 入口 Activity、安装器启动与前后台状态同步
├── data/
│   ├── net/                         # OkHttp 连接池、代理配置与协程请求封装
│   ├── proto/                       # 纯 Kotlin Protobuf 线协议解析器
│   └── source/                      # MindTheGapps / CDNPure / 小米 CDN / APKMirror / APKPure / Aptoide / 版本筛选器
├── download/                        # 镜像测速、分片调度、断点续传与哈希校验
├── installer/                       # 单包/分包安装引擎、XAPK/APKM 解包器、Root 安装引擎
├── model/                           # 组件枚举、设备画像、任务状态与异常模型
├── system/                          # 本机包状态与系统预置组件检测
└── ui/
    ├── MainScreen.kt                # 一页式主界面、顶栏与 ROM 提示弹窗
    ├── MainViewModel.kt             # 状态管理、串行安装队列与后台预下载调度
    ├── components/                  # Hero 概览看板、组件卡片、设置与日志弹窗
    └── theme/                       # Material 3 浅色/深色主题与等宽数字样式
```

## 本地构建

环境要求：
- JDK 17
- Android SDK（`compileSdk = 35`，`minSdk = 23`）

在项目根目录执行：

```bash
# 运行全部 JVM 单元测试
./gradlew --no-daemon testDebugUnitTest

# 构建 Debug APK
./gradlew --no-daemon assembleDebug

# 构建未签名 Release APK
./gradlew --no-daemon assembleRelease
```

Windows PowerShell 下将 `./gradlew` 替换为 `.\gradlew.bat` 即可。构建产物位于：
- `app/build/outputs/apk/debug/app-debug.apk`
- `app/build/outputs/apk/release/app-release-unsigned.apk`

## 声明

本项目仅提供版本查询、直链解析、下载校验与调用系统安装器的客户端能力，不托管也不修改任何 Google 安装包文件；所有 APK 均来自对应公开源及上游官方签名包。本项目与 Google LLC 无关。
