package com.gms.installer

import com.gms.installer.data.source.ApkpureSource
import com.gms.installer.data.source.AptoideSource
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.PackageFileType
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ApkpureSourceTest {
    private lateinit var server: MockWebServer
    @Before fun setup() { server = MockWebServer(); server.start() }
    @After fun tearDown() { server.shutdown() }

    @Test fun parsesEveryRepeatedPathAndAssetField() = runTest {
        val asset = fieldString(3, "0123456789012345678901234567890123456789") + fieldVarint(4, 1234567) + fieldString(8, "XAPK") + fieldString(9, "https://cdn/a.xapk") + fieldString(10, "https://mirror/a.xapk")
        val detail = fieldString(1, "Google Play services") + fieldString(4, "com.google.android.gms") + fieldString(5, "260400001") + fieldString(6, "26.04.00 (100400-1)") + fieldString(7, "CERT") + fieldString(12, "USABLE") + fieldBytes(24, asset) + fieldString(36, "2026-01-01")
        val item = fieldBytes(2, detail)
        val group = fieldBytes(3, item)
        val level7 = fieldBytes(2, group)
        val root = fieldBytes(1, fieldBytes(7, level7))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(root)))
        val source = ApkpureSource(OkHttpClient(), server.url("/versions").toString())
        val versions = source.fetchVersions("com.google.android.gms", device())
        assertEquals(1, versions.size)
        with(versions.single()) {
            assertEquals("26.04.00 (100400-1)", versionName); assertEquals(260400001, versionCode)
            assertEquals(1234567, fileSizeBytes); assertEquals(PackageFileType.XAPK, fileType)
            assertEquals("https://cdn/a.xapk", downloadUrl); assertEquals("0123456789012345678901234567890123456789", fileSha1); assertEquals("CERT", certSha1)
        }
        val request = server.takeRequest()
        assertTrue(request.path!!.contains("package_name=com.google.android.gms"))
        assertEquals("arm64-v8a,armeabi-v7a", request.getHeader("x-abis"))
    }

    @Test fun filtersVersionsForAnotherPackage() = runTest {
        val wanted = detail("com.google.android.gms", "https://cdn/wanted.apk", 10)
        val unrelated = detail("com.example.recommended", "https://cdn/wrong.apk", 99)
        val group = fieldBytes(3, fieldBytes(2, wanted)) + fieldBytes(3, fieldBytes(2, unrelated))
        val root = fieldBytes(1, fieldBytes(7, fieldBytes(2, group)))

        val versions = ApkpureSource().parseResponse(root, "com.google.android.gms")

        assertEquals(1, versions.size)
        assertEquals("com.google.android.gms", versions.single().packageName)
        assertEquals("https://cdn/wanted.apk", versions.single().downloadUrl)
    }

    @Test fun aptoideSeparatesFileSha1FromCertificateSha1() = runTest {
        val fileSha1 = "1111111111111111111111111111111111111111"
        val certSha1 = "2222222222222222222222222222222222222222"
        server.enqueue(MockResponse().setBody("""{
            "data":{"package":"com.google.android.gms","name":"GMS","file":{
                "path":"https://cdn/gms.apk","vercode":123,"vername":"1.2.3","filesize":42,
                "sha1sum":"$fileSha1","signature":{"sha1":"$certSha1"}
            }}
        }""".trimIndent()))

        val version = AptoideSource(OkHttpClient(), server.url("/meta").toString())
            .fetchVersions("com.google.android.gms", device()).single()

        assertEquals(fileSha1, version.fileSha1)
        assertEquals(certSha1, version.certSha1)
    }

    private fun detail(packageName: String, url: String, versionCode: Long): ByteArray {
        val asset = fieldVarint(4, 20) + fieldString(8, "APK") + fieldString(9, url)
        return fieldString(1, packageName) + fieldString(4, packageName) +
            fieldString(5, versionCode.toString()) + fieldString(6, "1.0 (100400-1)") + fieldBytes(24, asset)
    }
}

internal fun device(abi: String = "arm64-v8a", sdk: Int = 35) = DeviceProfile("Test", "Test", "Phone", "15", sdk, listOf(abi, "armeabi-v7a").distinct(), 420)
