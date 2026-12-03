package com.gms.installer.data.source

import com.gms.installer.data.net.consumeResponse
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class XiaomiMarketSource(
    private val client: OkHttpClient = OkHttpClient(),
    private val appEndpoint: String = "https://app.market.xiaomi.com/apm/app",
    private val downloadEndpoint: String = "https://app.market.xiaomi.com/apm/download",
) : ApkSource {
    override suspend fun fetchVersions(packageName: String, device: DeviceProfile): List<RemotePackageVersion> = withContext(Dispatchers.IO) {
        if (packageName != PLAY_STORE) return@withContext emptyList()
        val metadataUrl = appEndpoint.toHttpUrl().newBuilder()
            .addQueryParameter("packageName", packageName)
            .addQueryParameter("os", device.androidRelease).addQueryParameter("sdk", device.sdkInt.toString())
            .addQueryParameter("la", "zh").addQueryParameter("co", "CN").build()
        val root = getJson(metadataUrl.toString())
        val host = root.optString("host").takeIf(String::isNotBlank) ?: throw IOException("小米商店未返回下载主机")
        val app = root.optJSONObject("app") ?: root.optJSONObject("data")?.optJSONObject("app")
            ?: throw IOException("小米商店未返回应用信息")
        val appId = app.optLong("id", 0).takeIf { it > 0 } ?: throw IOException("小米商店应用 ID 无效")
        val directUrl = downloadEndpoint.trimEnd('/') + "/" + appId
        val url = directUrl.toHttpUrl().newBuilder()
            .addQueryParameter("channel", "market_100_1_android").addQueryParameter("clientId", "0")
            .addQueryParameter("co", "CN").addQueryParameter("densityScaleFactor", "3")
            .addQueryParameter("la", "zh").addQueryParameter("marketVersion", "1914102")
            .addQueryParameter("model", device.model).addQueryParameter("os", device.androidRelease)
            .addQueryParameter("resolution", "1080*2400").addQueryParameter("sdk", device.sdkInt.toString()).build()
        val downloadRoot = getJson(url.toString())
        val data = downloadRoot.optJSONObject("data") ?: downloadRoot
        val apk = data.optString("apk").takeIf(String::isNotBlank) ?: throw IOException("小米商店未返回 APK 地址")
        val versionCode = app.optLong("versionCode", 0)
        if (versionCode <= 0) throw IOException("小米商店版本号无效")
        listOf(RemotePackageVersion(
            packageName = packageName,
            title = app.optString("displayName", "Google Play 商店"),
            versionName = app.optString("versionName"),
            versionCode = versionCode,
            fileSizeBytes = data.optLong("apkSize", app.optLong("apkSize", 0)),
            fileType = PackageFileType.APK,
            downloadUrl = host.trimEnd('/') + "/" + apk.trimStart('/'),
            fileMd5 = data.optString("apkHash").takeIf { it.matches(MD5) },
            updateDate = formatUpdateTime(app.optString("updateTime")),
            source = ApkSourceType.XIAOMI,
            statusText = "USABLE",
        ))
    }

    private suspend fun getJson(url: String): JSONObject = client.newCall(Request.Builder().url(url).header("User-Agent", USER_AGENT).build())
        .consumeResponse { response ->
            if (!response.isSuccessful) throw IOException("小米商店请求失败：HTTP ${response.code}")
            JSONObject(response.body?.string().orEmpty())
        }

    private fun formatUpdateTime(value: String): String? {
        if (value.isBlank()) return null
        if (!value.matches(Regex("\\d{10,13}"))) return value
        val timestamp = value.toLongOrNull() ?: return value
        val milliseconds = if (value.length == 10) timestamp * 1000 else timestamp
        return SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(milliseconds))
    }

    private companion object {
        const val PLAY_STORE = "com.android.vending"
        const val USER_AGENT = "Dalvik/2.1.0 (Linux; U; Android 15; Mobile)"
        val MD5 = Regex("[0-9a-fA-F]{32}")
    }
}
