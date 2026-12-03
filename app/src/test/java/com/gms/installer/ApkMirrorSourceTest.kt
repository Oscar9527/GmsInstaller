package com.gms.installer

import com.gms.installer.data.source.ApkMirrorSource
import com.gms.installer.model.PackageFileType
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

class ApkMirrorSourceTest {
    private lateinit var server: MockWebServer
    @Before fun setUp() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }

    @Test fun parsesVariantsAndResolvesFreshTwoStepUrl() = runTest {
        val release = "/apk/google-inc/google-play-services/google-play-services-26-release/"
        val variant = "/apk/google-inc/google-play-services/gms-26-arm64-android-apk-download/"
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.requestUrl!!.encodedPath) {
                "/apk/google-inc/google-play-services/" -> MockResponse().setBody("""<a class="fontBlack" href="$release">Google Play services 26</a>""")
                release -> MockResponse().setBody(variantHtml(variant))
                variant -> MockResponse().setBody("""<a class="downloadButton" href="$variant/download/?key=fresh">Download</a>""")
                "$variant/download/" -> MockResponse().setBody("""<a href="/wp-content/themes/APKMirror/download.php?id=7&amp;key=fresh">here</a>""")
                else -> MockResponse().setResponseCode(404)
            }
        }
        val source = ApkMirrorSource(OkHttpClient(), server.url("/").toString())
        val versions = source.fetchVersions("com.google.android.gms", device("arm64-v8a", 35))
        assertEquals(1, versions.size)
        val parsed = versions.single()
        assertEquals(PackageFileType.APKM, parsed.fileType)
        assertEquals(260400123, parsed.versionCode)
        assertEquals("arm64-v8a", parsed.archLabel)
        assertEquals("Android 12+", parsed.minSdkLabel)
        assertEquals("nodpi", parsed.dpiLabel)
        assertEquals("0123456789abcdef0123456789abcdef01236bc7", parsed.certSha1)
        assertEquals(0L, parsed.fileSizeBytes)
        val resolved = source.resolveDirectDownload(parsed)
        assertTrue(resolved.url.endsWith("download.php?id=7&key=fresh"))
        assertTrue(resolved.extraHeaders["Referer"]!!.contains("/download/?key=fresh"))
    }

    private fun variantHtml(href: String) = """
        <div class="table-row headerFont">
          <div class="table-cell"><a class="accent_color" href="$href"><svg></svg>26.4.00 (100400-123)</a></div>
          <div class="table-cell"><span class="colorLightBlack">260400123</span></div>
          <div class="table-cell">BUNDLE</div><div class="table-cell">arm64-v8a</div>
          <div class="table-cell">Android 12+</div><div class="table-cell">nodpi</div>
          Signature: 0123456789abcdef0123456789abcdef01236bc7
          <div class="table-cell">5.07 MB</div>
          <span class="dateyear_utc">December 1, 2026</span>
        </div>
    """.trimIndent()
}
