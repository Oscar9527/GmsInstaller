package com.gms.installer.data.source

import com.gms.installer.data.net.consumeResponse
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import com.gms.installer.model.ResolvedDownload
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import com.gms.installer.model.InstallerException
import java.net.URI

class ApkMirrorSource(
    private val client: OkHttpClient = OkHttpClient(),
    baseUrl: String = "https://www.apkmirror.com",
) : ApkSource {
    private val baseUrl = baseUrl.trimEnd('/')
    override suspend fun fetchVersions(packageName: String, device: DeviceProfile): List<RemotePackageVersion> = withContext(Dispatchers.IO) {
        val slug = SLUGS[packageName] ?: return@withContext emptyList()
        val listingUrl = "$baseUrl/apk/google-inc/$slug/"
        val listing = get(listingUrl)
        var releases = parseReleaseLinks(listing, slug).filter { isUsableRelease(packageName, it.title) }
        if (packageName == GSF) {
            val major = device.androidRelease.substringBefore('.').toIntOrNull()
            releases = rankGsf(releases, major)
            if (major != null && releases.none { releaseAndroidMajor(it.title) == major }) {
                val direct = "/apk/google-inc/$slug/$slug-$major-release/"
                releases = listOf(ReleaseLink(direct, major.toString())) + releases
                releases += parseReleaseLinks(runCatching { get("$listingUrl?page=2") }.getOrDefault(""), slug)
                    .filter { isUsableRelease(packageName, it.title) }
            }
        }
        val selected = when (packageName) {
            GSF -> rankGsf(releases, device.androidRelease.substringBefore('.').toIntOrNull()).take(3)
            GMS, PLAY_STORE -> releases.take(2)
            GAM -> releases.filter { title -> LEGACY_GAM.any { title.title.contains(it) } }.ifEmpty { releases }.take(3)
            else -> releases.take(2)
        }.distinctBy { it.href }
        coroutineScope {
            selected.map { release -> async {
                runCatching { parseVariants(get(absolute(release.href)), packageName, slug) }.getOrDefault(emptyList())
            } }.awaitAll().flatten()
        }.distinctBy { "${it.versionCode}:${it.downloadUrl}:${it.fileType}" }
    }

    suspend fun resolveDirectDownload(version: RemotePackageVersion): ResolvedDownload = withContext(Dispatchers.IO) {
        require(version.source == ApkSourceType.APKMIRROR) { "只能解析 APKMirror 下载地址" }
        val variantUrl = absolute(version.downloadUrl)
        val variantHtml = get(variantUrl)
        val middleHref = DOWNLOAD_BUTTON.find(variantHtml)?.groupValues?.get(1)
            ?: DOWNLOAD_KEY.find(variantHtml)?.groupValues?.get(1)
            ?: throw InstallerException("APKMirror 变体页未找到下载按钮")
        val middleUrl = absolute(decodeHtml(middleHref))
        val middleHtml = get(middleUrl, mapOf("Referer" to variantUrl))
        val phpHref = PHP_DOWNLOAD.find(middleHtml)?.groupValues?.get(1)
            ?: throw InstallerException("APKMirror 未返回最终下载地址")
        ResolvedDownload(
            url = absolute(decodeHtml(phpHref)),
            extraHeaders = mapOf("Referer" to middleUrl, "User-Agent" to USER_AGENT),
        )
    }

    internal fun parseReleaseLinks(html: String, slug: String): List<ReleaseLink> {
        val link = Regex("""(?is)<a[^>]*(?:class=[\"'][^\"']*fontBlack[^\"']*[\"'][^>]*href=[\"']([^\"']+)[\"']|href=[\"']([^\"']+)[\"'][^>]*class=[\"'][^\"']*fontBlack[^\"']*[\"'])[^>]*>(.*?)</a>""")
        return link.findAll(html).mapNotNull { match ->
            val href = match.groupValues[1].ifBlank { match.groupValues[2] }
            if (!href.contains("/apk/google-inc/$slug/") || !href.substringBefore('?').endsWith("-release/")) null
            else ReleaseLink(href, cleanText(match.groupValues[3]))
        }.distinctBy { it.href }.toList()
    }

    internal fun parseVariants(html: String, packageName: String, slug: String): List<RemotePackageVersion> {
        val starts = ROW_START.findAll(html).map { it.range.first }.toList()
        return starts.mapIndexedNotNull { index, start ->
            val row = html.substring(start, starts.getOrElse(index + 1) { html.length })
            if (row.contains("table-cell", true).not()) return@mapIndexedNotNull null
            val anchor = VARIANT_LINK.find(row) ?: return@mapIndexedNotNull null
            val href = anchor.groupValues[1]
            if (!href.contains("/apk/google-inc/$slug/") || !href.contains("android-apk-download")) return@mapIndexedNotNull null
            val versionCode = VERSION_CODE.find(row)?.groupValues?.get(1)?.toLongOrNull() ?: return@mapIndexedNotNull null
            val cells = TABLE_CELL.findAll(row).map { cleanText(it.groupValues[1]) }.filter(String::isNotBlank).toList()
            val labels = cells.filterNot { it.contains(versionCode.toString()) || it.equals("APK", true) || it.equals("BUNDLE", true) }
            val arch = labels.firstOrNull { ARCH_HINT.containsMatchIn(it) }
            val minSdk = labels.firstOrNull { it.contains("Android", true) }
            val dpi = labels.firstNotNullOfOrNull { DPI.find(it)?.value }
            RemotePackageVersion(
                packageName = packageName,
                title = cleanText(anchor.groupValues[2]).ifBlank { packageName },
                versionName = cleanText(anchor.groupValues[2]),
                versionCode = versionCode,
                // The downloader probes the exact length because the variant page only shows a rounded size.
                fileSizeBytes = 0L,
                fileType = if (Regex("(?i)>\\s*BUNDLE\\s*<").containsMatchIn(row)) PackageFileType.APKM else PackageFileType.APK,
                downloadUrl = absolute(href),
                certSha1 = SIGNATURE.find(row)?.groupValues?.get(1),
                updateDate = UPDATE_DATE.find(row)?.groupValues?.get(1)?.let(::cleanText),
                source = ApkSourceType.APKMIRROR,
                statusText = "USABLE",
                requiresUrlResolution = true,
                archLabel = arch,
                minSdkLabel = minSdk,
                dpiLabel = dpi,
            )
        }
    }

    private suspend fun get(url: String, headers: Map<String, String> = emptyMap()): String {
        val builder = Request.Builder().url(url).header("User-Agent", USER_AGENT).header("Accept-Language", "en-US,en;q=0.9")
        headers.forEach(builder::header)
        return client.newCall(builder.build()).consumeResponse { response ->
            if (!response.isSuccessful) throw InstallerException("APKMirror 请求失败：HTTP ${response.code}")
            response.body?.string() ?: throw InstallerException("APKMirror 返回空响应")
        }
    }

    private fun absolute(href: String): String {
        if (href.startsWith("http://") || href.startsWith("https://")) return href
        val origin = URI(baseUrl).let { "${it.scheme}://${it.authority}" }
        return origin + "/" + href.trimStart('/')
    }

    private fun isUsableRelease(packageName: String, title: String): Boolean {
        val value = title.lowercase()
        if (listOf("beta", "canary", "cinnamonbun").any(value::contains)) return false
        return packageName !in setOf(GMS, PLAY_STORE) || listOf("wear", "android tv", "android-tv").none(value::contains)
    }

    private fun rankGsf(releases: List<ReleaseLink>, major: Int?): List<ReleaseLink> = releases
        .distinctBy { it.href }
        .sortedWith(compareByDescending<ReleaseLink> { releaseAndroidMajor(it.title) == major }
            .thenByDescending { releaseAndroidMajor(it.title)?.let { value -> major == null || value <= major } == true }
            .thenByDescending { releaseAndroidMajor(it.title) ?: -1 })

    private fun releaseAndroidMajor(title: String): Int? = Regex("""(?<!\d)(1[0-9]|[6-9])(?:\D|$)""").find(title)?.groupValues?.get(1)?.toIntOrNull()
    private fun cleanText(value: String): String = decodeHtml(value.replace(Regex("(?is)<script.*?</script>|<style.*?</style>|<svg.*?</svg>|<[^>]+>"), " "))
        .replace(Regex("\\s+"), " ").trim()
    private fun decodeHtml(value: String) = value.replace("&amp;", "&").replace("&#038;", "&").replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")

    internal data class ReleaseLink(val href: String, val title: String)

    private companion object {
        const val GSF = "com.google.android.gsf"
        const val GMS = "com.google.android.gms"
        const val PLAY_STORE = "com.android.vending"
        const val GAM = "com.google.android.gsf.login"
        const val USER_AGENT = "Mozilla/5.0 (Linux; Android 15; Pixel 9 Pro) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0 Mobile Safari/537.36"
        val SLUGS = mapOf(GSF to "google-services-framework", GMS to "google-play-services", PLAY_STORE to "google-play-store", GAM to "google-account-manager")
        val LEGACY_GAM = listOf("7.1.2", "7.1", "7.0", "6.0")
        val ROW_START = Regex("""(?is)<div[^>]*class=[\"'][^\"']*table-row[^\"']*headerFont[^\"']*[\"'][^>]*>""")
        val VARIANT_LINK = Regex("""(?is)<a[^>]*class=[\"'][^\"']*accent_color[^\"']*[\"'][^>]*href=[\"']([^\"']+android-apk-download/)[\"'][^>]*>(.*?)</a>""")
        val TABLE_CELL = Regex("""(?is)<div[^>]*class=[\"'][^\"']*table-cell[^\"']*[\"'][^>]*>(.*?)(?=<div[^>]*class=[\"'][^\"']*table-cell|$)""")
        val VERSION_CODE = Regex("""(?is)<span[^>]*class=[\"'][^\"']*colorLightBlack[^\"']*[\"'][^>]*>\s*(\d+)\s*</span>""")
        val SIGNATURE = Regex("""(?i)Signature:\s*([0-9a-f]{40})""")
        val UPDATE_DATE = Regex("""(?is)<span[^>]*class=[\"'][^\"']*dateyear_utc[^\"']*[\"'][^>]*>([^<]+)</span>""")
        val ARCH_HINT = Regex("(?i)(arm64|armeabi|x86|universal|noarch)")
        val DPI = Regex("(?i)(?:no|any|[0-9]+)dpi")
        val DOWNLOAD_BUTTON = Regex("""(?is)class=[\"'][^\"']*downloadButton[^\"']*[\"'][^>]*href=[\"']([^\"']+)[\"']""")
        val DOWNLOAD_KEY = Regex("""(?is)href=[\"']([^\"']+/download/\?key=[^\"']+)[\"']""")
        val PHP_DOWNLOAD = Regex("""(?is)href=[\"'](/wp-content/themes/APKMirror/download\.php\?[^\"']+)[\"']""")
    }
}
