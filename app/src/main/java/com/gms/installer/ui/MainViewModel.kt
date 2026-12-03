package com.gms.installer.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.gms.installer.data.net.HttpClientFactory
import com.gms.installer.data.source.ApkpureSource
import com.gms.installer.data.source.ApkMirrorSource
import com.gms.installer.data.source.AptoideSource
import com.gms.installer.data.source.CdnPureSource
import com.gms.installer.data.source.GmsRepository
import com.gms.installer.data.source.MindTheGappsSource
import com.gms.installer.data.source.VersionSelector
import com.gms.installer.data.source.XiaomiMarketSource
import com.gms.installer.download.ApkDownloadManager
import com.gms.installer.installer.PackageInstallEngine
import com.gms.installer.installer.RootInstallEngine
import com.gms.installer.installer.XapkExtractor
import com.gms.installer.model.ComponentTaskState
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.InstalledPackageState
import com.gms.installer.model.InstallerException
import com.gms.installer.model.RemotePackageVersion
import com.gms.installer.model.SourceRouteMode
import com.gms.installer.system.DeviceInspector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.coroutines.coroutineContext

data class MainUiState(
    val device: DeviceProfile,
    val installed: Map<GmsComponent, InstalledPackageState> = emptyMap(),
    val versions: Map<GmsComponent, List<RemotePackageVersion>> = emptyMap(),
    val selected: Map<GmsComponent, RemotePackageVersion> = emptyMap(),
    val tasks: Map<GmsComponent, ComponentTaskState> = GmsComponent.entries.associateWith { ComponentTaskState.Idle },
    val refreshing: Boolean = false,
    val queueRunning: Boolean = false,
    val showLegacyGam: Boolean = false,
    val routeMode: SourceRouteMode = SourceRouteMode.SMART_DIRECT,
    val proxyAddress: String = "",
    val cacheSizeBytes: Long = 0,
    val canInstallPackages: Boolean = true,
    val networkError: String? = null,
    val statusMessage: String? = null,
    val logs: List<String> = emptyList(),
    val parallelDownloadEnabled: Boolean = true,
    val prefetchEnabled: Boolean = true,
    val sourceLatencies: Map<GmsComponent, Long> = emptyMap(),
    val rootAvailable: Boolean = false,
    val rootInstallEnabled: Boolean = false,
) {
    val usesRootInstall: Boolean get() = rootAvailable && rootInstallEnabled
    val canStartInstall: Boolean get() = canInstallPackages || usesRootInstall

    fun canActivateSystemPackage(component: GmsComponent): Boolean =
        usesRootInstall && installed[component]?.isSystemUninstalled == true

    fun minimumDownloadVersion(component: GmsComponent): Long {
        val local = installed[component] ?: return 0
        return maxOf(local.systemVersionCode, if (local.isSystemApp) local.versionCode else 0)
    }
}

class MainViewModel internal constructor(
    application: Application,
    private val inspectInstalled: () -> Map<GmsComponent, InstalledPackageState> = DeviceInspector(application)::inspectAll,
    private val initialDevice: DeviceProfile = DeviceInspector(application).profile(),
    private val refreshVersions: suspend GmsRepository.(DeviceProfile, Boolean) -> Map<GmsComponent, List<RemotePackageVersion>>,
) : AndroidViewModel(application) {
    constructor(application: Application) : this(application, refreshVersions = GmsRepository::refreshAll)

    private val app = application
    private val prefs = app.getSharedPreferences("settings", 0)
    private val initialProxyAddress = prefs.getString("http_proxy", "").orEmpty()
    private val initialProxy = runCatching { HttpClientFactory.parseProxy(initialProxyAddress) }.getOrNull()
    private var metadataClient = HttpClientFactory.createMetadataClient(initialProxy)
    private var downloadClient = HttpClientFactory.createDownloadClient(initialProxy)
    private var repository = createRepository(metadataClient)
    private val downloadDir = app.getExternalFilesDir("gms_downloads") ?: File(app.cacheDir, "gms_downloads")
    private val downloader = ApkDownloadManager(downloadDir, downloadClient).apply {
        parallelEnabled = prefs.getBoolean("parallel_download", true)
    }
    private val installer = PackageInstallEngine(app)
    private val rootInstaller = RootInstallEngine()
    private val extractor = XapkExtractor()
    private val initialRouteMode = runCatching {
        SourceRouteMode.valueOf(prefs.getString("route_mode", SourceRouteMode.SMART_DIRECT.name) ?: SourceRouteMode.SMART_DIRECT.name)
    }.getOrDefault(SourceRouteMode.SMART_DIRECT)
    private fun createRepository(client: OkHttpClient) = GmsRepository(
        XiaomiMarketSource(client), CdnPureSource(client), ApkMirrorSource(client),
        ApkpureSource(client), AptoideSource(client), MindTheGappsSource(client), ::log,
    )
    private val mutableState = MutableStateFlow(MainUiState(
        device = initialDevice,
        showLegacyGam = prefs.getBoolean("show_legacy_gam", initialDevice.sdkInt <= 25),
        routeMode = initialRouteMode,
        proxyAddress = initialProxyAddress,
        cacheSizeBytes = downloader.cacheSizeBytes(),
        canInstallPackages = canInstallPackages(),
        parallelDownloadEnabled = downloader.parallelEnabled,
        prefetchEnabled = prefs.getBoolean("prefetch_enabled", true),
        rootInstallEnabled = prefs.getBoolean("root_install_enabled", false),
    ))
    val state: StateFlow<MainUiState> = mutableState.asStateFlow()
    private var workJob: Job? = null
    private var refreshJob: Job? = null
    private var cacheClearJob: Job? = null
    private var prefetchJob: Prefetch? = null
    private var rootProbeJob: Job? = null
    private val manualSelections = mutableSetOf<GmsComponent>()

    private data class Prefetch(
        val component: GmsComponent,
        val version: RemotePackageVersion,
        val result: Deferred<Result<File>>,
    )

    init {
        repository.routeMode = initialRouteMode
        refreshInstalled()
        refreshRemote()
        if (mutableState.value.rootInstallEnabled) checkRootAvailability()
    }

    fun refreshInstalled() {
        val installed = inspectInstalled()
        mutableState.update { it.copy(installed = installed) }
    }

    fun refreshEnvironment() {
        val installed = inspectInstalled()
        val canInstall = canInstallPackages()
        mutableState.update { previous ->
            val refreshed = previous.copy(installed = installed, canInstallPackages = canInstall)
            val updated = if (previous.installed != installed) selectDefaults(refreshed) else refreshed
            val tasks = updated.tasks.mapValues { (component, task) ->
                val local = installed[component]
                val selected = updated.selected[component]
                val ready = local != null && local.isInstalled && local.isEnabled &&
                    (selected == null || local.versionCode >= selected.versionCode)
                if (task is ComponentTaskState.Error && ready) ComponentTaskState.Idle else task
            }
            updated.copy(tasks = tasks)
        }
    }

    fun refreshRemote() {
        if (refreshJob?.isActive == true) return
        val currentRepository = repository
        val includeLegacy = mutableState.value.showLegacyGam
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            try {
                mutableState.update { it.copy(refreshing = true, networkError = null) }
                log("开始按 ${currentRepository.routeMode.displayName} 线路刷新在线版本")
                val all = currentRepository.refreshVersions(initialDevice, includeLegacy)
                ensureActive()
                manualSelections.clear()
                val count = all.values.sumOf { it.size }
                val networkError = if (count == 0) "未能获取任何在线版本，请检查网络连接或代理设置。" else null
                mutableState.update { selectDefaults(it.copy(versions = all, networkError = networkError)) }
                log("在线版本刷新完成，共获得 $count 个候选版本")
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                ensureActive()
                mutableState.update { it.copy(networkError = "刷新在线版本失败，请重试。") }
                log("在线版本刷新失败，请重试。")
            } finally {
                if (refreshJob === coroutineContext[Job]) {
                    mutableState.update { it.copy(refreshing = false) }
                }
            }
        }
        refreshJob = job
        job.start()
    }

    fun chooseVersion(component: GmsComponent, version: RemotePackageVersion) {
        val minimum = mutableState.value.minimumDownloadVersion(component)
        if (version.versionCode < minimum) {
            setError(component, "所选版本低于系统内置版本（$minimum），请选择相同或更高版本。")
            return
        }
        manualSelections += component
        mutableState.update {
            it.copy(
                selected = it.selected + (component to version),
                sourceLatencies = version.sourceLatencyMs?.let { latency -> it.sourceLatencies + (component to latency) }
                    ?: (it.sourceLatencies - component),
            )
        }
        log("${component.shortName} 已手动选择 ${version.versionName} (${version.versionCode})")
    }

    fun installAll() {
        if (workJob?.isCompleted == false || cacheClearJob?.isCompleted == false) return
        val state = mutableState.value
        val ordered = GmsComponent.entries.sortedBy { it.installOrder }
            .filter { state.showLegacyGam || it.isRequiredForSdk(state.device.sdkInt) }
        if (!state.canStartInstall) {
            mutableState.update { it.copy(statusMessage = "请先授权本应用安装未知应用") }
            log("缺少安装未知应用权限")
            return
        }
        workJob = viewModelScope.launch {
            mutableState.update { it.copy(queueRunning = true, statusMessage = null) }
            try {
                coroutineScope {
                    try {
                        var allLatest = true
                        for ((index, component) in ordered.withIndex()) {
                            val version = mutableState.value.selected[component]
                            if (!needsInstall(component, version)) {
                                if (prefetchJob?.component == component) stopPrefetch()
                                log("${component.shortName} 已是最新版本，跳过")
                                continue
                            }
                            allLatest = false
                            val installed = installAndAwait(component, version) {
                                startPrefetch(ordered.drop(index + 1))
                            }
                            if (!installed) break
                        }
                        if (allLatest) {
                            mutableState.update { it.copy(statusMessage = "所有必需组件均已是最新版本") }
                            log("所有必需组件均已是最新版本，无需更新")
                        }
                    } finally {
                        stopPrefetch()
                    }
                }
            } catch (_: CancellationException) { resetActiveTasks(); log("安装队列已停止") }
            finally { mutableState.update { it.copy(queueRunning = false) }; refreshInstalled() }
        }
    }

    fun installOne(component: GmsComponent) {
        if (workJob?.isCompleted == false || cacheClearJob?.isCompleted == false) return
        if (!mutableState.value.canStartInstall) {
            mutableState.update { it.copy(statusMessage = "请先授权本应用安装未知应用") }
            return
        }
        val version = mutableState.value.selected[component]
        workJob = viewModelScope.launch {
            mutableState.update { it.copy(queueRunning = true, statusMessage = null) }
            try { installAndAwait(component, version) }
            catch (_: CancellationException) { resetActiveTasks(); log("安装队列已停止") }
            finally { mutableState.update { it.copy(queueRunning = false) }; refreshInstalled() }
        }
    }

    private fun needsInstall(component: GmsComponent, version: RemotePackageVersion?): Boolean {
        val installed = mutableState.value.installed[component]
        return installed == null || !installed.isInstalled || !installed.isEnabled ||
            (version != null && installed.versionCode < version.versionCode)
    }

    private fun CoroutineScope.startPrefetch(remaining: List<GmsComponent>) {
        if (!mutableState.value.prefetchEnabled || prefetchJob != null) return
        val selected = mutableState.value.selected
        val (component, version) = remaining.firstNotNullOfOrNull { component ->
            if (!component.isRequiredForSdk(initialDevice.sdkInt) || mutableState.value.canActivateSystemPackage(component)) null
            else selected[component]?.takeIf { needsInstall(component, it) }?.let { component to it }
        } ?: return
        log("${component.shortName}：开始预下载 ${version.versionName}")
        val result = async {
            try {
                Result.success(downloadPackage(component, version, prefetch = true))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }
        prefetchJob = Prefetch(component, version, result)
    }

    private suspend fun takePrefetch(component: GmsComponent, version: RemotePackageVersion): File? {
        val pending = prefetchJob?.takeIf { it.component == component } ?: return null
        if (pending.version.copy(sourceLatencyMs = null) != version.copy(sourceLatencyMs = null)) {
            stopPrefetch()
            pending.result.join()
            return null
        }
        val result = pending.result.await()
        prefetchJob = null
        return result.onFailure { log("${component.shortName}：预下载失败，转为前台重试") }.getOrNull()
    }

    private fun stopPrefetch() {
        val pending = prefetchJob ?: return
        prefetchJob = null
        pending.result.cancel()
        mutableState.update {
            if (it.tasks[pending.component] is ComponentTaskState.Prefetching) {
                it.copy(tasks = it.tasks + (pending.component to ComponentTaskState.Idle))
            } else it
        }
    }

    private suspend fun downloadPackage(component: GmsComponent, version: RemotePackageVersion, prefetch: Boolean): File {
        val job = coroutineContext[Job]
        val initial = if (prefetch) ComponentTaskState.Prefetching(0, version.fileSizeBytes, 0) else ComponentTaskState.Checking
        mutableState.update { it.copy(tasks = it.tasks + (component to initial)) }
        val resolved = repository.resolveDownload(version)
        val file = downloader.download(version, resolved.url, resolved.extraHeaders) { progress ->
            mutableState.update {
                if (job?.isActive == false) return@update it
                val task = if (prefetch) {
                    ComponentTaskState.Prefetching(progress.bytesRead, progress.totalBytes, progress.speedBytesPerSec, progress.etaSeconds, progress.activeThreads)
                } else {
                    ComponentTaskState.Downloading(progress.bytesRead, progress.totalBytes, progress.speedBytesPerSec, progress.etaSeconds, progress.activeThreads)
                }
                it.copy(tasks = it.tasks + (component to task))
            }
        }
        val cacheSize = withContext(Dispatchers.IO) { downloader.cacheSizeBytes() }
        mutableState.update { it.copy(cacheSizeBytes = cacheSize) }
        return file
    }

    private suspend fun installAndAwait(
        component: GmsComponent,
        version: RemotePackageVersion?,
        onInstalling: () -> Unit = {},
    ): Boolean {
        var stage: File? = null
        return try {
            val state = mutableState.value
            val minVersion = state.minimumDownloadVersion(component)
            if (state.canActivateSystemPackage(component)) {
                markInstalling(component)
                val activation = rootInstaller.install(component.packageName, emptyList(), isSystemUninstalled = true)
                if (activation.isSuccess) {
                    onInstalling()
                    return markInstalled(component, activation.getOrThrow())
                }
                if (version == null) activation.getOrThrow()
                log("${component.shortName}：内置组件激活失败，尝试下载并安装")
            }
            if (version == null || version.versionCode < minVersion) {
                val message = if (minVersion > 0) "没有达到系统内置版本（$minVersion）的安装包，请刷新后重试。"
                else "没有可用版本，请刷新后重试。"
                setError(component, message)
                return false
            }
            val file = takePrefetch(component, version) ?: run {
                log("${component.shortName}：开始下载 ${version.versionName}")
                downloadPackage(component, version, prefetch = false)
            }
            mutableState.update { it.copy(tasks = it.tasks + (component to ComponentTaskState.Verifying)) }
            val apks = if (version.fileType.isBundle) {
                mutableState.update { it.copy(tasks = it.tasks + (component to ComponentTaskState.Extracting)) }
                val dir = File(app.cacheDir, "xapk_stage/${component.shortName}_${System.nanoTime()}")
                stage = dir
                withContext(Dispatchers.IO) { extractor.extract(file, dir, initialDevice) }
            } else listOf(file)
            markInstalling(component)
            onInstalling()
            val message = if (state.usesRootInstall) {
                val ordered = withContext(Dispatchers.IO) { installer.prepareApks(component.packageName, apks, minVersion) }
                rootInstaller.install(component.packageName, ordered, isSystemUninstalled = false).getOrThrow()
            } else {
                installer.install(component.packageName, apks, minVersion)
            }
            markInstalled(component, message)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            val message = (e as? InstallerException)?.message ?: when (mutableState.value.tasks[component]) {
                ComponentTaskState.Checking -> "无法获取下载地址，请刷新版本后重试。"
                ComponentTaskState.Extracting -> "无法解压安装包，请切换至纯 APK 或重新下载。"
                else -> "安装失败，请检查安装权限和可用存储空间后重试。"
            }
            setError(component, message)
            false
        }
        finally { stage?.let { withContext(NonCancellable + Dispatchers.IO) { it.deleteRecursively() } } }
    }

    private fun markInstalling(component: GmsComponent) {
        mutableState.update { it.copy(tasks = it.tasks + (component to ComponentTaskState.Installing)) }
    }

    private fun markInstalled(component: GmsComponent, message: String): Boolean {
        mutableState.update { it.copy(tasks = it.tasks + (component to ComponentTaskState.Installed)) }
        log("${component.shortName}：$message")
        refreshInstalled()
        return true
    }

    fun markWaitingForConfirmation(packageName: String) {
        if (workJob?.isActive != true) return
        val component = GmsComponent.entries.firstOrNull { it.packageName == packageName } ?: return
        mutableState.update { it.copy(tasks = it.tasks + (component to ComponentTaskState.WaitingUserConfirm)) }
        log("${component.shortName}：等待用户确认系统安装")
    }

    fun cancelQueue() {
        workJob?.cancel()
        stopPrefetch()
        downloader.cancel()
        resetActiveTasks()
        mutableState.update { it.copy(queueRunning = false) }
    }

    fun toggleParallelDownload() {
        val enabled = !mutableState.value.parallelDownloadEnabled
        prefs.edit().putBoolean("parallel_download", enabled).apply()
        downloader.parallelEnabled = enabled
        mutableState.update { it.copy(parallelDownloadEnabled = enabled) }
    }

    fun togglePrefetch() {
        val enabled = !mutableState.value.prefetchEnabled
        prefs.edit().putBoolean("prefetch_enabled", enabled).apply()
        mutableState.update { it.copy(prefetchEnabled = enabled) }
    }

    fun checkRootAvailability() {
        if (rootProbeJob?.isActive == true) return
        rootProbeJob = viewModelScope.launch {
            val available = rootInstaller.isRootAvailable()
            mutableState.update {
                if (it.rootAvailable == available) it
                else selectDefaults(it.copy(rootAvailable = available))
            }
        }
    }

    fun toggleRootInstall() {
        val state = mutableState.value
        if (state.queueRunning || (!state.rootAvailable && !state.rootInstallEnabled)) return
        val enabled = !state.rootInstallEnabled
        prefs.edit().putBoolean("root_install_enabled", enabled).apply()
        mutableState.update { selectDefaults(it.copy(rootInstallEnabled = enabled)) }
    }

    private fun selectDefaults(state: MainUiState): MainUiState {
        val selected = state.versions.mapNotNull { (component, versions) ->
            val minimum = state.minimumDownloadVersion(component)
            val manual = state.selected[component]?.takeIf { component in manualSelections && it.versionCode >= minimum }
            val chosen = manual ?: VersionSelector.select(
                component.packageName, versions, state.device, state.usesRootInstall, minimum,
            )
            chosen?.let { component to it }
        }.toMap()
        return state.copy(
            selected = selected,
            sourceLatencies = selected.mapNotNull { (component, version) ->
                version.sourceLatencyMs?.let { component to it }
            }.toMap(),
        )
    }

    fun toggleLegacy() {
        val value = !mutableState.value.showLegacyGam
        prefs.edit().putBoolean("show_legacy_gam", value).apply()
        mutableState.update { it.copy(showLegacyGam = value) }
        refreshJob?.cancel()
        refreshRemote()
    }

    fun switchRoute(mode: SourceRouteMode) {
        repository.routeMode = mode; repository.clearMemoryCache()
        prefs.edit().putString("route_mode", mode.name).apply()
        mutableState.update { it.copy(routeMode = mode) }
        refreshJob?.cancel()
        refreshRemote()
    }

    fun saveProxy(value: String) {
        val clean = value.trim()
        runCatching {
            val proxy = HttpClientFactory.parseProxy(clean)
            cancelQueue()
            refreshJob?.cancel()
            metadataClient = HttpClientFactory.createMetadataClient(proxy)
            downloadClient = HttpClientFactory.createDownloadClient(proxy)
            downloader.replaceClient(downloadClient)
            repository = createRepository(metadataClient).also { it.routeMode = mutableState.value.routeMode }
            prefs.edit().putString("http_proxy", clean).apply()
            mutableState.update { it.copy(proxyAddress = clean, statusMessage = if (clean.isBlank()) "已切换为纯直连" else "代理已保存并生效") }
            log(if (clean.isBlank()) "HTTP 代理已清除" else "HTTP 代理已更新")
            refreshRemote()
    }.onFailure { mutableState.update { it.copy(statusMessage = "无法保存代理，请检查主机地址和端口。") } }
    }

    fun clearCache() {
        if (cacheClearJob?.isCompleted == false) return
        cancelQueue()
        cacheClearJob = viewModelScope.launch {
            workJob?.join()
            val (success, size) = withContext(Dispatchers.IO) {
                downloader.clearCache() to downloader.cacheSizeBytes()
            }
            mutableState.update { it.copy(cacheSizeBytes = size) }
            log(if (success) "安装包缓存已清理" else "部分缓存无法清理，请稍后重试")
        }
    }

    fun clearLogs() { mutableState.update { it.copy(logs = emptyList()) } }

    fun unknownSourcesIntent(): Intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
    } else {
        Intent(Settings.ACTION_SECURITY_SETTINGS)
    }
    fun packageSettingsIntent(packageName: String): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))

    private fun setError(component: GmsComponent, message: String) {
        mutableState.update { it.copy(tasks = it.tasks + (component to ComponentTaskState.Error(message))) }
        log("${component.shortName}：$message")
    }

    private fun resetActiveTasks() {
        mutableState.update { state ->
            state.copy(tasks = state.tasks.mapValues { (_, task) -> if (task.isActive()) ComponentTaskState.Idle else task })
        }
    }

    private fun ComponentTaskState.isActive(): Boolean = this is ComponentTaskState.Checking ||
        this is ComponentTaskState.Downloading || this is ComponentTaskState.Prefetching || this is ComponentTaskState.Verifying ||
        this is ComponentTaskState.Extracting || this is ComponentTaskState.Installing ||
        this is ComponentTaskState.WaitingUserConfirm

    private fun canInstallPackages(): Boolean = Build.VERSION.SDK_INT < Build.VERSION_CODES.O ||
        app.packageManager.canRequestPackageInstalls()

    private fun log(message: String) {
        val line = "${SimpleDateFormat("HH:mm:ss", Locale.CHINA).format(Date())}  $message"
        mutableState.update { it.copy(logs = (it.logs + line).takeLast(300)) }
    }
}
