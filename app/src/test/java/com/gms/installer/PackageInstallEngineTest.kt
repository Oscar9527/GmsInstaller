package com.gms.installer

import com.gms.installer.installer.isInstallCompleted
import com.gms.installer.model.InstalledPackageState
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PackageInstallEngineTest {
    private val installed = InstalledPackageState(
        isInstalled = true, isEnabled = true, versionCode = 42, lastUpdateTime = 100,
    )

    @Test fun freshInstallCompletesWithoutBroadcast() {
        assertTrue(isInstallCompleted(InstalledPackageState(), installed, 42, broadcastReceived = false))
    }

    @Test fun versionUpgradeCompletesWithoutBroadcast() {
        assertTrue(isInstallCompleted(installed, installed.copy(versionCode = 43), 43, broadcastReceived = false))
    }

    @Test fun laterUpdateTimeCompletesWithoutBroadcast() {
        assertTrue(isInstallCompleted(installed, installed.copy(lastUpdateTime = 101), 42, broadcastReceived = false))
    }

    @Test fun enablingExistingAppCompletesWithoutBroadcast() {
        assertTrue(isInstallCompleted(installed.copy(isEnabled = false), installed, 42, broadcastReceived = false))
    }

    @Test fun broadcastConfirmsSameVersionReinstallAtTarget() {
        assertTrue(isInstallCompleted(installed, installed, 42, broadcastReceived = true))
        assertFalse(isInstallCompleted(installed, installed, 43, broadcastReceived = true))
    }

    @Test fun unchangedInstalledPackageWithoutBroadcastIsIncomplete() {
        assertFalse(isInstallCompleted(installed, installed, 42, broadcastReceived = false))
    }

    @Test fun broadcastWithoutAnInstalledPackageIsIncomplete() {
        assertFalse(isInstallCompleted(installed, InstalledPackageState(), 42, broadcastReceived = true))
    }
}
