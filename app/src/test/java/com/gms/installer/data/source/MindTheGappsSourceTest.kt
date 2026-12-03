package com.gms.installer.data.source

import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.PackageFileType
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MindTheGappsSourceTest {
    @Test fun mapsSupportedSdksToTheFrameworkApk() = runTest {
        MockWebServer().use { server ->
            val source = MindTheGappsSource(baseUrl = server.url("/").toString())
            val branches = mapOf(
                36 to ("baklava" to "16"),
                35 to ("vic" to "15"),
                34 to ("upsilon" to "14"),
                33 to ("tau" to "13"),
                32 to ("sigma" to "12L"),
                30 to ("rho" to "11"),
            )
            for ((sdk, branchVersion) in branches) {
                val (branch, versionName) = branchVersion
                server.enqueue(MockResponse().setHeader("Content-Length", 5_330_000))

                val version = source.fetchVersions(GmsComponent.GSF.packageName, device(sdk)).single()
                val path = "/MindTheGapps/vendor_gapps/-/raw/$branch/common/proprietary/system_ext" +
                    "/priv-app/GoogleServicesFramework/GoogleServicesFramework.apk"
                val request = server.takeRequest()
                assertEquals("HEAD", request.method)
                assertNotNull(request.getHeader("User-Agent"))
                assertEquals(path, request.path)
                assertEquals(server.url(path).toString(), version.downloadUrl)
                assertEquals(GmsComponent.GSF.packageName, version.packageName)
                assertEquals("Google 服务框架", version.title)
                assertEquals(sdk.toLong(), version.versionCode)
                assertEquals(versionName, version.versionName)
                assertEquals("Android ${versionName.removeSuffix("L")}+", version.minSdkLabel)
                assertEquals(5_330_000L, version.fileSizeBytes)
                assertEquals("universal", version.archLabel)
                assertEquals(PackageFileType.APK, version.fileType)
                assertEquals(ApkSourceType.MINDTHEGAPPS, version.source)
                assertEquals("USABLE", version.statusText)
            }
        }
    }

    @Test fun skipsNonFrameworkPackagesAndUnsupportedSdksWithoutRequests() = runTest {
        MockWebServer().use { server ->
            val source = MindTheGappsSource(baseUrl = server.url("/").toString())
            assertTrue(source.fetchVersions(GmsComponent.GMS.packageName, device(35)).isEmpty())
            for (sdk in listOf(23, 29, 31, 37)) {
                assertTrue(source.fetchVersions(GmsComponent.GSF.packageName, device(sdk)).isEmpty())
            }
            assertEquals(0, server.requestCount)
        }
    }

    @Test fun fallsBackToRangeGetWhenHeadIsNotAllowed() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(405))
            server.enqueue(MockResponse().setResponseCode(206).setBody("P")
                .setHeader("Content-Range", "bytes 0-0/5330000"))
            val source = MindTheGappsSource(baseUrl = server.url("/").toString())

            val version = source.fetchVersions(GmsComponent.GSF.packageName, device(35)).single()

            assertEquals(5_330_000L, version.fileSizeBytes)
            val head = server.takeRequest()
            assertEquals("HEAD", head.method)
            assertNull(head.getHeader("Range"))
            val get = server.takeRequest()
            assertEquals("GET", get.method)
            assertEquals("bytes=0-0", get.getHeader("Range"))
            assertEquals(head.path, get.path)
        }
    }

    @Test fun rejectsHtmlResponsesFromHeadAndRangeGet() = runTest {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setHeader("Content-Length", 300).setHeader("Content-Type", "Text/HTML; charset=UTF-8"))
            server.enqueue(MockResponse().setResponseCode(405))
            server.enqueue(MockResponse().setResponseCode(206).setBody("<")
                .setHeader("Content-Range", "bytes 0-0/300").setHeader("Content-Type", "text/html"))
            val source = MindTheGappsSource(baseUrl = server.url("/").toString())

            repeat(2) { assertTrue(source.fetchVersions(GmsComponent.GSF.packageName, device(35)).isEmpty()) }
            assertEquals(3, server.requestCount)
        }
    }

    private fun device(sdk: Int) = DeviceProfile("测试", "测试", "测试", "", sdk, listOf("arm64-v8a"), 400)
}
