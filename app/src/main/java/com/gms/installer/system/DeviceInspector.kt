package com.gms.installer.system

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.InstalledPackageState
import com.gms.installer.model.RomAdvice

class DeviceInspector(private val context: Context) {
    fun profile(): DeviceProfile = DeviceProfile(
        manufacturer = Build.MANUFACTURER.orEmpty(), brand = Build.BRAND.orEmpty(), model = Build.MODEL.orEmpty(),
        androidRelease = Build.VERSION.RELEASE.orEmpty(), sdkInt = Build.VERSION.SDK_INT,
        supportedAbis = Build.SUPPORTED_ABIS?.toList().orEmpty(), densityDpi = context.resources.displayMetrics.densityDpi,
        romAdvice = romAdvice(Build.MANUFACTURER.orEmpty(), Build.BRAND.orEmpty()),
    )

    fun inspectAll(): Map<GmsComponent, InstalledPackageState> = GmsComponent.entries.associateWith { inspect(it.packageName) }

    @Suppress("DEPRECATION")
    fun inspect(packageName: String): InstalledPackageState = try {
        val info = context.packageManager.getPackageInfo(packageName, 0)
        val app = info.applicationInfo
        InstalledPackageState(
            isInstalled = true, isEnabled = app?.enabled == true,
            isSystemApp = app.isSystemApp(),
            versionName = info.versionName, versionCode = PackageInfoCompat.getLongVersionCode(info),
            lastUpdateTime = info.lastUpdateTime,
        )
    } catch (_: PackageManager.NameNotFoundException) {
        inspectUninstalledSystemPackage(packageName)
    }

    @Suppress("DEPRECATION")
    private fun inspectUninstalledSystemPackage(packageName: String): InstalledPackageState {
        val info = try {
            context.packageManager.getPackageInfo(packageName, PackageManager.MATCH_UNINSTALLED_PACKAGES)
        } catch (_: PackageManager.NameNotFoundException) {
            return InstalledPackageState()
        }
        if (!info.applicationInfo.isSystemApp()) return InstalledPackageState()
        return InstalledPackageState(
            isSystemApp = true,
            versionName = info.versionName,
            isSystemUninstalled = true,
            systemVersionCode = PackageInfoCompat.getLongVersionCode(info),
        )
    }

    private fun ApplicationInfo?.isSystemApp(): Boolean =
        ((this?.flags ?: 0) and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0

    private fun romAdvice(manufacturer: String, brand: String): RomAdvice? {
        val name = "$manufacturer $brand".lowercase()
        return when {
            listOf("xiaomi", "redmi", "poco", "oppo", "oneplus", "realme", "vivo", "iqoo").any(name::contains) ->
                RomAdvice("国产 ROM 提示", "部分机型需要先在系统设置中开启“Google 基础服务”，并允许本应用后台运行与安装应用。")
            listOf("huawei", "honor").any(name::contains) ->
                RomAdvice("系统兼容性提示", "部分华为、荣耀或鸿蒙机型未提供完整 GMS 系统支持，安装成功也可能无法登录，请以机型系统能力为准。")
            name.contains("samsung") -> RomAdvice("系统安装提示", "如安装被拦截，请检查“自动拦截程序”与安装未知应用权限。")
            else -> null
        }
    }
}
