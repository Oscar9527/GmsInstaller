package com.gms.installer.installer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.SystemClock
import androidx.core.content.IntentCompat

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val sessionId = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, intent.getIntExtra(EXTRA_SESSION_ID, -1))
        val packageName = intent.getStringExtra(PackageInstaller.EXTRA_PACKAGE_NAME)
            ?: intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
            if (confirm != null) {
                InstallSessionBus.requestConfirmation(InstallEvent.NeedUserConfirmation(sessionId, packageName, confirm))
            } else {
                InstallSessionBus.completeSession(
                    InstallEvent.Completed(sessionId, false, status, "系统未返回安装确认页面，请重试。", SystemClock.elapsedRealtime())
                )
            }
            return
        }
        val success = status == PackageInstaller.STATUS_SUCCESS
        val message = if (success) "安装成功" else translateFailure(status)
        InstallSessionBus.completeSession(InstallEvent.Completed(sessionId, success, status, message, SystemClock.elapsedRealtime()))
    }

    private fun translateFailure(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "安装已取消。请重新操作，并在系统确认页允许安装。"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "安装被系统或安全策略拦截。请开启“安装未知应用”，并检查系统管家限制。"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "安装包与现有应用签名冲突，或正在尝试降级。请卸载冲突版本后重试（卸载会清除该应用数据）。"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "安装包与当前 Android 版本或 CPU 架构不兼容，请选择其他版本。"
        PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效、损坏或分包不完整，请清理缓存后重新下载。"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "存储空间不足，请释放空间后重试。"
        else -> "安装失败（状态码 $status）。请查看诊断日志。"
    }

    companion object {
        const val EXTRA_SESSION_ID = "gms_session_id"
        const val EXTRA_PACKAGE_NAME = "gms_package_name"
    }
}
