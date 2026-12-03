package com.gms.installer.data.source

import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.PackageFileType
import kotlinx.coroutines.test.runTest
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CdnPureSourceTest {
    private val source = CdnPureSource()
    private val device = DeviceProfile("Xiaomi", "Redmi", "22081212C", "15", 35, listOf("arm64-v8a"), 400)
    private val gsf = GmsComponent.GSF.packageName

    @Test fun parsesSingleApksForAllFourPackages() {
        verify(GmsComponent.GSF, GSF_PATH, "Google 服务框架_14_APKPure.apk", 34, "14", 5716267)
        verify(
            GmsComponent.GMS, "Y29tLmdvb2dsZS5hbmRyb2lkLmdtc18yNjQ2MzMwMTNfNTNjN2VlYmQ",
            "Google Play 服务_26.46.33 (100400-1025939565)_APKPure.apk", 264633013,
            "26.46.33 (100400-1025939565)", 196583979,
        )
        verify(
            GmsComponent.PLAY_STORE, "Y29tLmFuZHJvaWQudmVuZGluZ184NTI5MjEwMF8/Pz8=",
            "Google Play 商店_54.2.12.apk", 85292100, "54.2.12", 111700000,
        )
        verify(
            GmsComponent.GAM, "Y29tLmdvb2dsZS5hbmRyb2lkLmdzZi5sb2dpbl8yNV9oYXNo",
            "Google 账号管理程序.apk", 25, "25", 1000,
        )
    }

    @Test fun identifiesXapkByExtensionOrEndpoint() {
        val path = "Y29tLmFuZHJvaWQudmVuZGluZ184NTI5MjEwMF8_Pz8="
        verify(GmsComponent.PLAY_STORE, path, "Google Play 商店_54.2.12_APKPure.XAPK", 85292100, "54.2.12", 1000, PackageFileType.XAPK)
        verify(GmsComponent.PLAY_STORE, path, "Google Play 商店_54.2.12.apk", 85292100, "54.2.12", 1000, PackageFileType.XAPK, "XAPK")
    }

    @Test fun rejectsWebPagesAndInvalidFileMetadata() {
        val entry = entryUrl(gsf, "APK")
        assertNull(source.parseRedirectLocation(gsf, entry, "https://apkpure.com/google-services-framework/$gsf/versions"))
        assertNull(source.parseRedirectLocation(gsf, entry, location(GSF_PATH, " ", 5716267)))
        assertNull(source.parseRedirectLocation(gsf, entry, location(GSF_PATH, "GSF_14.apk", 0)))
        assertNull(source.parseRedirectLocation(gsf, entry, location("Y29tLmdvb2dsZS5hbmRyb2lkLmdzZl8wX2hhc2g=", "GSF_14.apk", 5716267)))
        assertNull(source.parseRedirectLocation(gsf, entry, location("invalid!", "GSF_14.apk", 5716267)))
        assertNull(source.parseRedirectLocation(GmsComponent.GMS.packageName, entry, location(GSF_PATH, "GSF_14.apk", 5716267)))
    }

    @Test fun probesWithHeadAndResolvesAFreshSignedUrlWithoutFollowingIt() = runTest {
        MockWebServer().use { server ->
            val source = CdnPureSource(OkHttpClient(), server.url("/").toString())
            val first = location(GSF_PATH, "GSF_14.apk", 5716267, "first")
            val fresh = location(GSF_PATH, "GSF_14.apk", 5716267, "fresh")
            server.enqueue(redirect(first))
            server.enqueue(redirect(fresh))

            val version = source.fetchVersions(gsf, device).single()
            assertEquals(server.url("/b/APK/$gsf?version=latest").toString(), version.downloadUrl)
            val resolved = source.resolveDirectDownload(version)
            assertEquals(fresh, resolved.url)
            assertEquals(2, server.requestCount)
            repeat(2) {
                val request = server.takeRequest()
                assertEquals("HEAD", request.method)
                assertEquals("/b/APK/$gsf?version=latest", request.path)
                assertNotNull(request.getHeader("User-Agent"))
                assertEquals(request.getHeader("User-Agent"), resolved.extraHeaders["User-Agent"])
            }
        }
    }

    @Test fun fallsBackToGetOn405AndTriesXapkAfterAnInvalidApkRedirect() = runTest {
        MockWebServer().use { server ->
            val source = CdnPureSource(OkHttpClient(), server.url("/").toString())
            val url = location(GSF_PATH, "GSF_14.xapk", 5716267)
            server.enqueue(MockResponse().setResponseCode(405))
            server.enqueue(redirect("https://apkpure.com/versions").setBody("无可用 APK"))
            server.enqueue(redirect(url))
            server.enqueue(MockResponse().setResponseCode(405))
            server.enqueue(redirect(url).setBody("重定向"))

            val version = source.fetchVersions(gsf, device).single()
            assertEquals(PackageFileType.XAPK, version.fileType)
            assertEquals(url, source.resolveDirectDownload(version).url)
            for ((method, format) in listOf("HEAD" to "APK", "GET" to "APK", "HEAD" to "XAPK", "HEAD" to "XAPK", "GET" to "XAPK")) {
                val request = server.takeRequest()
                assertEquals(method, request.method)
                assertEquals("/b/$format/$gsf?version=latest", request.path)
            }
            assertEquals(5, server.requestCount)
        }
    }

    private fun verify(
        component: GmsComponent,
        path: String,
        filename: String,
        code: Long,
        versionName: String,
        size: Long,
        type: PackageFileType = PackageFileType.APK,
        format: String = "APK",
    ) {
        val entry = entryUrl(component.packageName, format)
        val actual = checkNotNull(source.parseRedirectLocation(component.packageName, entry, location(path, filename, size)))
        assertEquals(component.packageName, actual.packageName)
        assertEquals(filename.substringBefore('_').removeSuffix(".apk"), actual.title)
        assertEquals(versionName, actual.versionName)
        assertEquals(code, actual.versionCode)
        assertEquals(size, actual.fileSizeBytes)
        assertEquals(type, actual.fileType)
        assertEquals(entry, actual.downloadUrl)
        assertEquals(ApkSourceType.CDNPURE, actual.source)
        assertEquals("USABLE", actual.statusText)
        assertTrue(actual.requiresUrlResolution)
        assertNull(actual.fileSha1)
    }

    private fun entryUrl(packageName: String, format: String) = "https://d.cdnpure.com/b/$format/$packageName?version=latest"

    private fun location(path: String, filename: String, size: Long, token: String = "token"): String =
        "https://data.winudf.com/".toHttpUrl().newBuilder()
            .addPathSegment(path)
            .addQueryParameter("filename", filename)
            .addQueryParameter("full_size", size.toString())
            .addQueryParameter("k", token)
            .build().toString()

    private fun redirect(location: String) = MockResponse().setResponseCode(302).setHeader("Location", location)

    private companion object {
        const val GSF_PATH = "Y29tLmdvb2dsZS5hbmRyb2lkLmdzZl8zNF9oYXNo"
    }
}
