package com.gms.installer.data.source

import com.gms.installer.data.net.consumeResponse
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.InstallerException
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import com.gms.installer.model.ResolvedDownload
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import kotlin.coroutines.coroutineContext

class CdnPureSource(
    private val client: OkHttpClient = OkHttpClient(),
    private val baseUrl: String = "https://d.cdnpure.com",
) : ApkSource {
    private val noRedirectClient = client.newBuilder().followRedirects(false).followSslRedirects(false).build()

    override suspend fun fetchVersions(packageName: String, device: DeviceProfile): List<RemotePackageVersion> {
        var failure: IOException? = null
        for (format in listOf("APK", "XAPK")) {
            val entryUrl = "${baseUrl.trimEnd('/')}/b/$format/$packageName?version=latest"
            val location = try {
                probeLocation(entryUrl)
            } catch (e: IOException) {
                coroutineContext.ensureActive()
                failure = e
                continue
            }
            val version = location?.let { parseRedirectLocation(packageName, entryUrl, it) }
            if (version != null) return listOf(version)
        }
        failure?.let { throw it }
        return emptyList()
    }

    internal fun parseRedirectLocation(packageName: String, entryUrl: String, location: String): RemotePackageVersion? {
        val redirect = fileRedirect(location) ?: return null
        val filename = redirect.filename
        val path = decodeBase64(redirect.pathSegment) ?: return null
        val versionCode = Regex("^${Regex.escape(packageName)}_(\\d+)(?:_|$)")
            .find(path)?.groupValues?.get(1)?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        val name = filename.replace(FILE_SUFFIX, "")
        val fileType = if (filename.endsWith(".xapk", ignoreCase = true) || entryUrl.contains("/b/XAPK/")) {
            PackageFileType.XAPK
        } else {
            PackageFileType.APK
        }
        return RemotePackageVersion(
            packageName = packageName,
            title = name.substringBefore('_').trim().ifBlank { packageName },
            versionName = name.substringAfter('_', "").trim().ifBlank { versionCode.toString() },
            versionCode = versionCode,
            fileSizeBytes = redirect.size,
            fileType = fileType,
            downloadUrl = entryUrl,
            source = ApkSourceType.CDNPURE,
            statusText = "USABLE",
            requiresUrlResolution = true,
        )
    }

    suspend fun resolveDirectDownload(version: RemotePackageVersion): ResolvedDownload {
        val location = try {
            probeLocation(version.downloadUrl)
        } catch (e: IOException) {
            coroutineContext.ensureActive()
            throw InstallerException("CDNPure 下载地址请求失败，请检查网络后重试", e)
        }?.takeIf { fileRedirect(it) != null }
            ?: throw InstallerException("CDNPure 未返回有效的安装包下载地址")
        return ResolvedDownload(location, mapOf("User-Agent" to USER_AGENT))
    }

    private suspend fun probeLocation(entryUrl: String): String? {
        val request = Request.Builder().url(entryUrl).header("User-Agent", USER_AGENT)
        val (code, location) = noRedirectClient.newCall(request.head().build()).consumeResponse {
            it.code to it.header("Location")
        }
        if (code != 405) return location.takeIf { code in REDIRECT_CODES }
        return noRedirectClient.newCall(request.get().build()).consumeResponse { response ->
            response.header("Location").takeIf { response.code in REDIRECT_CODES }
        }
    }

    private fun fileRedirect(location: String): FileRedirect? {
        val url = location.toHttpUrlOrNull() ?: return null
        val filename = url.queryParameter("filename")?.takeIf { it.isNotBlank() } ?: return null
        val size = url.queryParameter("full_size")?.toLongOrNull()?.takeIf { it > 0 } ?: return null
        return FileRedirect(filename, size, url.pathSegments.last())
    }

    private fun decodeBase64(encoded: String): String? {
        val data = encoded.trimEnd('=')
        val padding = encoded.length - data.length
        if (data.length % 4 == 1 || padding > 2 || (padding > 0 && encoded.length % 4 != 0)) return null

        val bytes = ByteArray(data.length / 4 * 3 + data.length % 4 * 6 / 8)
        var offset = 0
        var bits = 0
        var buffer = 0
        for (char in data) {
            val value = when (char) {
                in 'A'..'Z' -> char - 'A'
                in 'a'..'z' -> char - 'a' + 26
                in '0'..'9' -> char - '0' + 52
                '+', '-' -> 62
                '/', '_' -> 63
                else -> return null
            }
            buffer = (buffer shl 6) or value
            bits += 6
            if (bits >= 8) {
                bits -= 8
                bytes[offset++] = (buffer shr bits).toByte()
            }
        }
        if (buffer and ((1 shl bits) - 1) != 0) return null
        return bytes.decodeToString()
    }

    private data class FileRedirect(val filename: String, val size: Long, val pathSegment: String)

    private companion object {
        val REDIRECT_CODES = setOf(301, 302, 303, 307, 308)
        val FILE_SUFFIX = Regex("(?i)(?:_APKPure)?\\.(apk|xapk)$")
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 15; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"
    }
}
