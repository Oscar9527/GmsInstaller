package com.gms.installer.data.source

import com.gms.installer.data.net.consumeResponse
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

class AptoideSource(
    private val client: OkHttpClient = OkHttpClient(),
    private val endpoint: String = "https://ws75.aptoide.com/api/7/app/getMeta",
) : ApkSource {
    override suspend fun fetchVersions(packageName: String, device: DeviceProfile): List<RemotePackageVersion> = withContext(Dispatchers.IO) {
        runCatching {
            val url = endpoint.toHttpUrl().newBuilder().addQueryParameter("package_name", packageName).build()
            client.newCall(Request.Builder().url(url).build()).consumeResponse { response ->
                if (!response.isSuccessful) return@consumeResponse emptyList()
                val root = JSONObject(response.body?.string().orEmpty())
                val data = root.optJSONObject("data") ?: return@consumeResponse emptyList()
                val file = data.optJSONObject("file") ?: return@consumeResponse emptyList()
                val path = file.optString("path").takeIf { it.isNotBlank() } ?: return@consumeResponse emptyList()
                val versionCode = file.optLong("vercode", 0)
                if (versionCode <= 0) return@consumeResponse emptyList()
                listOf(RemotePackageVersion(
                    packageName = data.optString("package", packageName),
                    title = data.optString("name"), versionName = file.optString("vername"), versionCode = versionCode,
                    fileSizeBytes = file.optLong("filesize", 0), fileType = if (path.endsWith(".xapk", true)) PackageFileType.XAPK else PackageFileType.APK,
                    downloadUrl = path,
                    fileSha1 = file.optString("sha1sum").takeIf { it.isNotBlank() },
                    certSha1 = file.optJSONObject("signature")?.optString("sha1")?.takeIf { it.isNotBlank() },
                    updateDate = file.optString("added").takeIf { it.isNotBlank() }, source = ApkSourceType.APTOIDE, statusText = "USABLE"
                ))
            }
        }.getOrElse { if (it is CancellationException) throw it else emptyList() }
    }
}
