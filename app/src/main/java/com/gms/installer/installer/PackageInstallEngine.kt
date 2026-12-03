package com.gms.installer.installer

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import androidx.core.content.pm.PackageInfoCompat
import com.gms.installer.model.InstallerException
import com.gms.installer.model.InstalledPackageState
import com.gms.installer.system.DeviceInspector
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID
import kotlin.coroutines.coroutineContext

class PackageInstallEngine(private val context: Context) {
    private val inspector = DeviceInspector(context)

    suspend fun install(expectedPackage: String, apkFiles: List<File>, minVersionCode: Long): String =
        withContext(Dispatchers.IO) {
            val (orderedApks, targetVersionCode) = prepareApksWithVersion(expectedPackage, apkFiles, minVersionCode)
            if (orderedApks.size == 1) installSingleApk(expectedPackage, orderedApks.single(), targetVersionCode)
            else installSplitApks(expectedPackage, orderedApks)
        }

    fun prepareApks(expectedPackage: String, apkFiles: List<File>, minVersionCode: Long): List<File> =
        prepareApksWithVersion(expectedPackage, apkFiles, minVersionCode).files

    private data class PreparedApks(val files: List<File>, val versionCode: Long)

    private fun prepareApksWithVersion(expectedPackage: String, apkFiles: List<File>, minVersionCode: Long): PreparedApks {
        require(apkFiles.isNotEmpty()) { "没有可安装的 APK" }
        apkFiles.forEach { if (!it.isFile) throw InstallerException("安装文件不存在：${it.name}") }
        val orderedApks = apkFiles.sortedBy { file ->
            when {
                file.name.equals("base.apk", true) || file.name.equals("$expectedPackage.apk", true) -> 0
                !file.name.startsWith("config.", true) && !file.name.startsWith("split_config.", true) -> 1
                else -> 2
            }
        }
        val base = orderedApks.first()
        val info = context.packageManager.getPackageArchiveInfo(base.absolutePath, 0)
            ?: throw InstallerException("无法读取基础 APK：${base.name}")
        if (info.packageName != expectedPackage) {
            throw InstallerException("安装包包名为 ${info.packageName}，与目标 $expectedPackage 不一致")
        }
        val versionCode = PackageInfoCompat.getLongVersionCode(info)
        if (versionCode < minVersionCode) {
            throw InstallerException("安装包低于系统内置版本（$minVersionCode），请选择相同或更高版本。")
        }
        return PreparedApks(orderedApks, versionCode)
    }

    private suspend fun installSingleApk(expectedPackage: String, apk: File, targetVersionCode: Long): String {
        val before = inspector.inspect(expectedPackage)
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apk)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            putExtra(Intent.EXTRA_RETURN_RESULT, true)
        }
        val event = InstallEvent.LaunchApkInstaller(UUID.randomUUID().toString(), expectedPackage, intent)
        val packageBroadcast = CompletableDeferred<Unit>()
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.data?.schemeSpecificPart == expectedPackage) packageBroadcast.complete(Unit)
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        val appContext = context.applicationContext
        ContextCompat.registerReceiver(appContext, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
        try {
            fun completed(): Boolean = isInstallCompleted(
                before, inspector.inspect(expectedPackage), targetVersionCode, packageBroadcast.isCompleted,
            )

            var broadcastChecked = false
            suspend fun awaitSignal(waitForSignal: suspend () -> Unit): Boolean = coroutineScope {
                val signal = async { waitForSignal() }
                try {
                    if (!broadcastChecked) {
                        select<Unit> {
                            packageBroadcast.onAwait { broadcastChecked = true }
                            signal.onAwait { }
                        }
                        if (broadcastChecked && completed()) return@coroutineScope true
                    }
                    signal.await()
                    completed()
                } finally {
                    signal.cancel()
                }
            }

            val launchedAt = SystemClock.elapsedRealtime()
            val completedDuringConfirmation = withTimeoutOrNull(INSTALL_CONFIRM_TIMEOUT_MS) {
                if (awaitSignal { InstallSessionBus.awaitApkInstaller(event) }) return@withTimeoutOrNull true
                if (SystemClock.elapsedRealtime() - launchedAt < EARLY_RESULT_MS && InstallSessionBus.appResumed.value) {
                    val completedDuringHandoff = awaitSignal {
                        withTimeoutOrNull(INSTALLER_HANDOFF_MS) { InstallSessionBus.appResumed.first { !it } }
                    }
                    if (completedDuringHandoff) return@withTimeoutOrNull true
                }
                !InstallSessionBus.appResumed.value && awaitSignal { InstallSessionBus.appResumed.first { it } }
            } ?: throw InstallerException("等待系统安装确认超时，请重试。")

            if (completedDuringConfirmation || completed()) return "安装成功"
            val completedDuringGrace = withTimeoutOrNull(INSTALL_GRACE_MS) {
                while (!awaitSignal { delay(INSTALL_POLL_MS) }) {
                    // 安装器退出后，系统可能仍在提交安装。
                }
                true
            }
            if (completedDuringGrace == true || completed()) return "安装成功"
            throw InstallerException("未检测到安装完成。若安装器仍在后台处理请稍候刷新，若已取消请重试。")
        } finally {
            appContext.unregisterReceiver(receiver)
        }
    }

    private suspend fun installSplitApks(expectedPackage: String, orderedApks: List<File>): String {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(expectedPackage)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        val completion = InstallSessionBus.trackSession(sessionId)
        var pending: PendingIntent? = null
        var succeeded = false
        try {
            val committedAt = installer.openSession(sessionId).use { session ->
                orderedApks.forEachIndexed { index, file ->
                    coroutineContext.ensureActive()
                    file.inputStream().use { input ->
                        session.openWrite(if (index == 0) "base.apk" else "split_$index.apk", 0, file.length()).use { output ->
                            input.copyTo(output)
                            session.fsync(output)
                        }
                    }
                }
                val callbackIntent = Intent(context, InstallResultReceiver::class.java).apply {
                    putExtra(InstallResultReceiver.EXTRA_SESSION_ID, sessionId)
                    putExtra(InstallResultReceiver.EXTRA_PACKAGE_NAME, expectedPackage)
                }
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                val callback = PendingIntent.getBroadcast(context, sessionId, callbackIntent, flags)
                pending = callback
                coroutineContext.ensureActive()
                val started = SystemClock.elapsedRealtime()
                session.commit(callback.intentSender)
                started
            }
            val result = withTimeoutOrNull(INSTALL_CONFIRM_TIMEOUT_MS) { completion.await() }
                ?: throw InstallerException("等待系统安装确认超时，请重试。")
            if (!result.success) {
                val quickAbort = result.statusCode == PackageInstaller.STATUS_FAILURE_ABORTED &&
                    result.receivedAtMs - committedAt in 0L..1500L
                throw InstallerException(if (quickAbort) SPLIT_BLOCKED_MESSAGE else result.message)
            }
            succeeded = true
            return result.message
        } finally {
            InstallSessionBus.forgetSession(sessionId)
            pending?.cancel()
            if (!succeeded) runCatching { installer.abandonSession(sessionId) }
        }
    }

    private companion object {
        const val INSTALL_CONFIRM_TIMEOUT_MS = 300_000L
        const val EARLY_RESULT_MS = 1_500L
        const val INSTALLER_HANDOFF_MS = 800L
        const val INSTALL_GRACE_MS = 6_000L
        const val INSTALL_POLL_MS = 300L
        const val SPLIT_BLOCKED_MESSAGE =
            "系统安装器拦截了分包安装，未弹出确认框。请尝试切换至纯 APK。已获取 Root 权限的设备也可开启静默安装。"
    }
}

internal fun isInstallCompleted(
    before: InstalledPackageState,
    after: InstalledPackageState,
    targetVersionCode: Long,
    broadcastReceived: Boolean,
): Boolean = after.isInstalled && (
    !before.isInstalled || after.versionCode != before.versionCode ||
        after.lastUpdateTime > before.lastUpdateTime || (!before.isEnabled && after.isEnabled) ||
        (broadcastReceived && after.versionCode >= targetVersionCode)
    )
