package com.gms.installer.data.source

import android.util.Log
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.RemotePackageVersion
import com.gms.installer.model.ResolvedDownload
import com.gms.installer.model.SourceRouteMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import kotlin.coroutines.coroutineContext

class GmsRepository(
    private val xiaomi: ApkSource,
    private val cdnPure: CdnPureSource,
    private val apkMirror: ApkMirrorSource,
    private val apkpure: ApkSource,
    private val aptoide: ApkSource,
    private val mindTheGapps: ApkSource,
    private val log: (String) -> Unit = { Log.d("GmsRepository", it) },
) {
    @Volatile var routeMode: SourceRouteMode = SourceRouteMode.SMART_DIRECT
    private val cache = ConcurrentHashMap<String, List<RemotePackageVersion>>()

    suspend fun fetch(packageName: String, device: DeviceProfile, force: Boolean = false): List<RemotePackageVersion> {
        val route = routeMode
        val cacheKey = "${route.name}:$packageName"
        if (!force) cache[cacheKey]?.let { return it }
        val sources = sourcesFor(packageName, route)
        var result = emptyList<RemotePackageVersion>()
        for (source in sources) {
            coroutineContext.ensureActive()
            val start = System.nanoTime()
            val sourceName = source.javaClass.simpleName
            val versions = try {
                source.fetchVersions(packageName, device)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                log("$packageName · ${route.displayName} · $sourceName · ${elapsedMs(start)} ms · 请求失败")
                continue
            }
            coroutineContext.ensureActive()
            val latency = elapsedMs(start)
            log("$packageName · ${route.displayName} · $sourceName · $latency ms · ${versions.size} 个候选版本")
            if (versions.isNotEmpty()) {
                result = versions.map { it.copy(sourceLatencyMs = latency) }
                break
            }
        }
        return result.distinctBy { "${it.versionCode}:${it.fileType}:${it.downloadUrl}" }.sortedByDescending { it.versionCode }
            .also { cache[cacheKey] = it }
    }

    suspend fun refreshAll(device: DeviceProfile, includeLegacyGam: Boolean): Map<GmsComponent, List<RemotePackageVersion>> = coroutineScope {
        GmsComponent.entries.filter { includeLegacyGam || it.isRequiredForSdk(device.sdkInt) }.map { component ->
            async { component to fetch(component.packageName, device, force = true) }
        }.awaitAll().toMap()
    }

    fun clearMemoryCache() = cache.clear()

    suspend fun resolveDownload(version: RemotePackageVersion): ResolvedDownload = when {
        !version.requiresUrlResolution -> ResolvedDownload(version.downloadUrl)
        version.source == ApkSourceType.CDNPURE -> cdnPure.resolveDirectDownload(version)
        else -> apkMirror.resolveDirectDownload(version)
    }

    private fun elapsedMs(start: Long): Long = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start)

    private fun sourcesFor(packageName: String, route: SourceRouteMode): List<ApkSource> = when (route) {
        SourceRouteMode.SMART_DIRECT -> when (packageName) {
            GmsComponent.GSF.packageName -> listOf(mindTheGapps, cdnPure, apkMirror, apkpure, aptoide)
            GmsComponent.PLAY_STORE.packageName -> listOf(xiaomi, cdnPure, apkMirror, apkpure, aptoide)
            else -> listOf(cdnPure, apkMirror, apkpure, aptoide)
        }
        SourceRouteMode.DIRECT_ONLY -> when (packageName) {
            GmsComponent.GSF.packageName -> listOf(mindTheGapps, cdnPure, apkMirror)
            GmsComponent.PLAY_STORE.packageName -> listOf(xiaomi, cdnPure, apkMirror)
            else -> listOf(cdnPure, apkMirror)
        }
        SourceRouteMode.GLOBAL_FIRST -> if (packageName == GmsComponent.GSF.packageName) {
            listOf(apkMirror, mindTheGapps, apkpure, cdnPure, aptoide)
        } else {
            listOf(apkMirror, apkpure, xiaomi, cdnPure, aptoide)
        }
    }
}
