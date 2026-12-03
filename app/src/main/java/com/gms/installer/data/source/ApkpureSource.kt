package com.gms.installer.data.source

import com.gms.installer.data.net.consumeResponse
import com.gms.installer.data.proto.ProtoWireReader
import com.gms.installer.data.proto.getBytesList
import com.gms.installer.data.proto.getString
import com.gms.installer.data.proto.getVarint
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

class ApkpureSource(
    private val client: OkHttpClient = OkHttpClient(),
    private val endpoint: String = "https://api.pureapk.com/m/v3/cms/app_version",
) : ApkSource {
    override suspend fun fetchVersions(packageName: String, device: DeviceProfile): List<RemotePackageVersion> = withContext(Dispatchers.IO) {
        val url = endpoint.toHttpUrl().newBuilder().addQueryParameter("hl", "en-US").addQueryParameter("package_name", packageName).build()
        val abis = device.supportedAbis.joinToString(",")
        val request = Request.Builder().url(url)
            .header("User-Agent", "Dalvik/2.1.0 (Linux; U; Android ${device.androidRelease}; ${device.model})")
            .header("x-cv", "3172501").header("x-sv", device.sdkInt.toString())
            .header("x-abis", abis).header("x-supported-abis", abis).build()
        client.newCall(request).consumeResponse { response ->
            if (!response.isSuccessful) throw IOException("APKPure 请求失败：HTTP ${response.code}")
            parseResponse(response.body?.bytes() ?: throw IOException("APKPure 返回空响应"), packageName)
        }
    }

    fun parseResponse(bytes: ByteArray, requestedPackage: String): List<RemotePackageVersion> {
        val root = ProtoWireReader.parseFields(bytes)
        val details = root.getBytesList(1).flatMap { level1 ->
            ProtoWireReader.parseFields(level1).getBytesList(7).flatMap { level7 ->
                ProtoWireReader.parseFields(level7).getBytesList(2).flatMap { group ->
                    ProtoWireReader.parseFields(group).getBytesList(3).mapNotNull { item ->
                        ProtoWireReader.parseFields(item).getBytesList(2).firstOrNull()
                    }
                }
            }
        }
        return details.mapNotNull { parseDetail(it, requestedPackage) }
            .distinctBy { "${it.packageName}:${it.versionCode}:${it.fileType}:${it.downloadUrl}" }
    }

    private fun parseDetail(bytes: ByteArray, requestedPackage: String): RemotePackageVersion? {
        val detail = ProtoWireReader.parseFields(bytes)
        val versionCode = detail.getString(5)?.toLongOrNull() ?: return null
        if (versionCode <= 0) return null
        val assetBytes = detail.getBytesList(24).firstOrNull() ?: return null
        val asset = ProtoWireReader.parseFields(assetBytes)
        val download = asset.getString(9)?.takeIf { it.isNotBlank() } ?: return null
        val packageName = detail.getString(4)?.takeIf { it.isNotBlank() } ?: requestedPackage
        if (packageName != requestedPackage) return null
        return RemotePackageVersion(
            packageName = packageName,
            title = detail.getString(1).orEmpty(),
            versionName = detail.getString(6).orEmpty(),
            versionCode = versionCode,
            fileSizeBytes = asset.getVarint(4) ?: 0,
            fileType = if (asset.getString(8).equals("XAPK", true)) PackageFileType.XAPK else PackageFileType.APK,
            downloadUrl = download,
            mirrorUrl = asset.getString(10)?.takeIf(String::isNotBlank),
            fileSha1 = asset.getString(3)?.takeIf(String::isNotBlank),
            certSha1 = detail.getString(7)?.takeIf(String::isNotBlank),
            updateDate = detail.getString(36)?.takeIf(String::isNotBlank),
            source = ApkSourceType.APKPURE,
            statusText = detail.getString(12),
        )
    }
}
