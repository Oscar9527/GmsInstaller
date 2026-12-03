package com.gms.installer

import com.gms.installer.data.source.ApkMirrorSource
import com.gms.installer.data.source.ApkSource
import com.gms.installer.data.source.CdnPureSource
import com.gms.installer.data.source.GmsRepository
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import com.gms.installer.model.SourceRouteMode
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GmsRepositoryTest {
    @Test fun measuresTheSuccessfulSourceAfterFallbackAndPreservesLatencyInCache() = runTest {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse().setResponseCode(404)) }
            server.enqueue(MockResponse().setResponseCode(503))
            val packageName = GmsComponent.PLAY_STORE.packageName
            val device = DeviceProfile("Test", "Test", "Test", "15", 35, listOf("arm64-v8a"), 400)
            val version = RemotePackageVersion(
                packageName, "Play Store", "1", 1, 0, PackageFileType.APK,
                server.url("/apk").toString(), source = ApkSourceType.APKPURE,
            )
            val attempts = mutableListOf<String>()
            val logs = mutableListOf<String>()
            val repository = GmsRepository(
                xiaomi = source { attempts += "xiaomi"; emptyList() },
                cdnPure = CdnPureSource(OkHttpClient(), server.url("/").toString()),
                apkMirror = ApkMirrorSource(OkHttpClient(), server.url("/").toString()),
                apkpure = source { attempts += "apkpure"; listOf(version) },
                aptoide = source { error("应在 APKPure 成功后停止回退") },
                mindTheGapps = source { attempts += "MindTheGapps"; emptyList() },
                log = { logs += it },
            )

            val versions = repository.fetch(packageName, device)

            val latency = checkNotNull(versions.single().sourceLatencyMs)
            assertTrue(latency >= 0)
            assertEquals(version.copy(sourceLatencyMs = latency), versions.single())
            assertEquals(listOf("xiaomi", "apkpure"), attempts)
            assertEquals(3, server.requestCount)
            assertTrue(logs.any { it.contains("ApkMirrorSource") && it.contains("请求失败") })
            assertTrue(logs.any { it.contains("$latency ms · 1 个候选版本") })
            assertEquals(versions, repository.fetch(packageName, device))
            assertEquals(2, attempts.size)
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun triesSourcesInRouteOrder() = runTest {
        MockWebServer().use { server ->
            val attempts = mutableListOf<String>()
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                val request = chain.request()
                attempts += when {
                    request.url.encodedPath.startsWith("/b/APK/") -> "CDNPure APK"
                    request.url.encodedPath.startsWith("/b/XAPK/") -> "CDNPure XAPK"
                    else -> "APKMirror"
                }
                chain.proceed(request)
            }.build()
            val baseUrl = server.url("/").toString()
            val repository = GmsRepository(
                xiaomi = source { attempts += "小米 CDN"; emptyList() },
                cdnPure = CdnPureSource(client, baseUrl),
                apkMirror = ApkMirrorSource(client, baseUrl),
                apkpure = source { attempts += "APKPure"; emptyList() },
                aptoide = source { attempts += "Aptoide"; emptyList() },
                mindTheGapps = source { attempts += "MindTheGapps"; emptyList() },
                log = {},
            )
            val device = DeviceProfile("Google", "Google", "Pixel", "15", 35, listOf("arm64-v8a"), 400)
            val cdn = listOf("CDNPure APK", "CDNPure XAPK")
            val direct = cdn + "APKMirror"
            val smart = direct + listOf("APKPure", "Aptoide")
            val global = listOf("APKMirror", "APKPure", "小米 CDN") + cdn + "Aptoide"
            val globalGsf = listOf("APKMirror", "MindTheGapps", "APKPure") + cdn + "Aptoide"
            for ((mode, orders) in mapOf(
                SourceRouteMode.SMART_DIRECT to listOf(listOf("MindTheGapps") + smart, smart, listOf("小米 CDN") + smart),
                SourceRouteMode.DIRECT_ONLY to listOf(listOf("MindTheGapps") + direct, direct, listOf("小米 CDN") + direct),
                SourceRouteMode.GLOBAL_FIRST to listOf(globalGsf, global, global),
            )) {
                repository.routeMode = mode
                for ((component, expected) in listOf(GmsComponent.GSF, GmsComponent.GMS, GmsComponent.PLAY_STORE).zip(orders)) {
                    repeat(3) { server.enqueue(MockResponse().setResponseCode(404)) }
                    attempts.clear()
                    assertTrue(repository.fetch(component.packageName, device).isEmpty())
                    assertEquals(expected, attempts)
                }
            }
        }
    }

    @Test fun resolvesCdnPureDownloadsThroughTheCdnSource() = runTest {
        MockWebServer().use { server ->
            val baseUrl = server.url("/").toString()
            val signedUrl = server.url("/file?filename=GSF_14.apk&full_size=5716267&k=fresh").toString()
            server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", signedUrl))
            val unused = source { error("不应查询其他下载源") }
            val client = OkHttpClient()
            val repository = GmsRepository(unused, CdnPureSource(client, baseUrl), ApkMirrorSource(client, baseUrl), unused, unused, unused)
            val entry = server.url("/b/APK/com.google.android.gsf?version=latest").toString()
            val version = RemotePackageVersion(
                GmsComponent.GSF.packageName, "Google 服务框架", "14", 34, 5716267,
                PackageFileType.APK, entry, source = ApkSourceType.CDNPURE, requiresUrlResolution = true,
            )

            assertEquals(signedUrl, repository.resolveDownload(version).url)
            assertEquals("HEAD", server.takeRequest().method)
        }
    }

    private fun source(fetch: () -> List<RemotePackageVersion>): ApkSource = object : ApkSource {
        override suspend fun fetchVersions(packageName: String, device: DeviceProfile) = fetch()
    }
}
