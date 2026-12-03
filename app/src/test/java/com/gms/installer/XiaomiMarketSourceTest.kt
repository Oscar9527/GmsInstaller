package com.gms.installer

import com.gms.installer.data.source.XiaomiMarketSource
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class XiaomiMarketSourceTest {
    private lateinit var server: MockWebServer
    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }

    @Test fun parsesTwoStepMetadataAndDownload() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.startsWith("/apm/app") -> MockResponse().setBody("""{"host":"${server.url("/cdn/")}","app":{"id":191,"displayName":"Google Play","versionName":"48.1.22","versionCode":84812200,"apkSize":1234,"updateTime":"2026-12-01"}}""")
                request.path!!.startsWith("/apm/download/191") -> MockResponse().setBody("""{"apk":"AppStore/play.apk","apkHash":"0123456789abcdef0123456789abcdef","apkSize":4321}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val source = XiaomiMarketSource(OkHttpClient(), server.url("/apm/app").toString(), server.url("/apm/download").toString())
        val result = source.fetchVersions("com.android.vending", device(sdk = 35)).single()
        assertEquals(server.url("/cdn/AppStore/play.apk").toString(), result.downloadUrl)
        assertEquals("48.1.22", result.versionName)
        assertEquals(84812200, result.versionCode)
        assertEquals(4321, result.fileSizeBytes)
        assertEquals("0123456789abcdef0123456789abcdef", result.fileMd5)
        assertTrue(server.takeRequest().path!!.contains("packageName=com.android.vending"))
    }

    @Test fun formatsMillisecondUpdateTimestamp() = runTest {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when {
                request.path!!.startsWith("/apm/app") -> MockResponse().setBody("""{"host":"${server.url("/cdn/")}","app":{"id":191,"versionName":"48.1.22","versionCode":84812200,"updateTime":1796038209840}}""")
                request.path!!.startsWith("/apm/download/191") -> MockResponse().setBody("""{"apk":"play.apk"}""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val source = XiaomiMarketSource(OkHttpClient(), server.url("/apm/app").toString(), server.url("/apm/download").toString())

        assertEquals("2026-11-30", source.fetchVersions("com.android.vending", device(sdk = 35)).single().updateDate)
    }
}
