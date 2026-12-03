package com.gms.installer.model

enum class GmsComponent(
    val packageName: String,
    val displayName: String,
    val shortName: String,
    val description: String,
    val installOrder: Int,
) {
    GSF("com.google.android.gsf", "Google 服务框架", "GSF", "提供 Google 服务的基础注册与通信能力", 1),
    GAM("com.google.android.gsf.login", "Google 账号管理程序", "GAM", "Android 7.1 及以下所需的账号登录组件", 2),
    GMS("com.google.android.gms", "Google Play 服务", "GMS", "为应用提供 Google 核心 API 与推送服务", 3),
    PLAY_STORE("com.android.vending", "Google Play 商店", "Play 商店", "Google 官方应用商店", 4);

    fun isRequiredForSdk(sdkInt: Int): Boolean = this != GAM || sdkInt <= 25
}

data class RomAdvice(val title: String, val message: String)

data class DeviceProfile(
    val manufacturer: String,
    val brand: String,
    val model: String,
    val androidRelease: String,
    val sdkInt: Int,
    val supportedAbis: List<String>,
    val densityDpi: Int,
    val romAdvice: RomAdvice? = null,
)

enum class PackageFileType {
    APK, XAPK, APKM;

    val isBundle: Boolean get() = this == XAPK || this == APKM
}

enum class ApkSourceType { XIAOMI, CDNPURE, APKMIRROR, APKPURE, APTOIDE, MINDTHEGAPPS }

enum class SourceRouteMode(val displayName: String) {
    SMART_DIRECT("智能直连（免科学上网）"),
    DIRECT_ONLY("仅国内直连（免科学上网）"),
    GLOBAL_FIRST("国际代理优先"),
}

data class RemotePackageVersion(
    val packageName: String,
    val title: String,
    val versionName: String,
    val versionCode: Long,
    val fileSizeBytes: Long,
    val fileType: PackageFileType,
    val downloadUrl: String,
    val mirrorUrl: String? = null,
    val fileMd5: String? = null,
    val fileSha1: String? = null,
    val certSha1: String? = null,
    val updateDate: String? = null,
    val source: ApkSourceType,
    val statusText: String? = null,
    val requiresUrlResolution: Boolean = false,
    val archLabel: String? = null,
    val minSdkLabel: String? = null,
    val dpiLabel: String? = null,
    val sourceLatencyMs: Long? = null,
)

data class ResolvedDownload(
    val url: String,
    val extraHeaders: Map<String, String> = emptyMap(),
)

data class InstalledPackageState(
    val isInstalled: Boolean = false,
    val isEnabled: Boolean = false,
    val isSystemApp: Boolean = false,
    val versionName: String? = null,
    val versionCode: Long = 0,
    val isSystemUninstalled: Boolean = false,
    val systemVersionCode: Long = 0,
    val lastUpdateTime: Long = 0,
)

sealed interface ComponentTaskState {
    data object Idle : ComponentTaskState
    data object Checking : ComponentTaskState
    data class Downloading(
        val bytesRead: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val etaSeconds: Long? = null,
        val activeThreads: Int = 1,
    ) : ComponentTaskState
    data class Prefetching(
        val bytesRead: Long,
        val totalBytes: Long,
        val speedBytesPerSec: Long,
        val etaSeconds: Long? = null,
        val activeThreads: Int = 1,
    ) : ComponentTaskState
    data object Verifying : ComponentTaskState
    data object Extracting : ComponentTaskState
    data object Installing : ComponentTaskState
    data object WaitingUserConfirm : ComponentTaskState
    data object Installed : ComponentTaskState
    data class Error(val message: String) : ComponentTaskState
}
