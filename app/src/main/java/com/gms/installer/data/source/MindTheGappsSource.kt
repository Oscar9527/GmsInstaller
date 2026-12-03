package com.gms.installer.data.source

import com.gms.installer.data.net.consumeResponse
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

class MindTheGappsSource(
    private val client: OkHttpClient = OkHttpClient(),
    private val baseUrl: String = "https://gitlab.com",
) : ApkSource {
    override suspend fun fetchVersions(packageName: String, device: DeviceProfile): List<RemotePackageVersion> {
        if (packageName != GmsComponent.GSF.packageName) return emptyList()
        val spec = when (device.sdkInt) {
            36 -> BranchSpec("baklava", 36L, "16", "Android 16+")
            35 -> BranchSpec("vic", 35L, "15", "Android 15+")
            34 -> BranchSpec("upsilon", 34L, "14", "Android 14+")
            33 -> BranchSpec("tau", 33L, "13", "Android 13+")
            32 -> BranchSpec("sigma", 32L, "12L", "Android 12+")
            30 -> BranchSpec("rho", 30L, "11", "Android 11+")
            else -> return emptyList()
        }
        val url = "${baseUrl.trimEnd('/')}/MindTheGapps/vendor_gapps/-/raw/${spec.branch}" +
            "/common/proprietary/system_ext/priv-app/GoogleServicesFramework/GoogleServicesFramework.apk"
        val request = Request.Builder().url(url).header("User-Agent", "Mozilla/5.0 (Android)")
            .header("Accept-Encoding", "identity")
        val (code, headSize) = client.newCall(request.head().build()).consumeResponse {
            it.code to apkSize(it)
        }
        val size = if (code == 405) {
            client.newCall(request.get().header("Range", "bytes=0-0").build()).consumeResponse(::apkSize)
        } else {
            headSize
        } ?: return emptyList()

        return listOf(RemotePackageVersion(
            packageName = GmsComponent.GSF.packageName,
            title = GmsComponent.GSF.displayName,
            versionName = spec.versionName,
            versionCode = spec.versionCode,
            fileSizeBytes = size,
            fileType = PackageFileType.APK,
            downloadUrl = url,
            source = ApkSourceType.MINDTHEGAPPS,
            statusText = "USABLE",
            minSdkLabel = spec.minSdkLabel,
            archLabel = "universal",
        ))
    }

    private fun apkSize(response: Response): Long? {
        if (response.code != 200 && response.code != 206) return null
        if (response.header("Content-Type")?.contains("text/html", ignoreCase = true) == true) return null
        val size = if (response.code == 206) {
            response.header("Content-Range")?.let { CONTENT_RANGE.matchEntire(it) }?.groupValues?.get(1)
        } else {
            response.header("Content-Length")
        }
        return size?.toLongOrNull()?.takeIf { it > 0 }
    }

    private data class BranchSpec(
        val branch: String,
        val versionCode: Long,
        val versionName: String,
        val minSdkLabel: String,
    )

    private companion object {
        val CONTENT_RANGE = Regex("bytes \\d+-\\d+/(\\d+)", RegexOption.IGNORE_CASE)
    }
}
