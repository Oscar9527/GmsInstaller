package com.gms.installer

import android.app.Application
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.content.res.Resources
import android.util.DisplayMetrics
import androidx.lifecycle.viewModelScope
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.ComponentTaskState
import com.gms.installer.model.DeviceProfile
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.InstalledPackageState
import com.gms.installer.model.PackageFileType
import com.gms.installer.model.RemotePackageVersion
import com.gms.installer.model.SourceRouteMode
import com.gms.installer.ui.MainViewModel
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withContext
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModelTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun switchingRouteAndLegacyCancelsOldRefreshWithoutClearingNewBusyState() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val calls = mutableListOf<Pair<SourceRouteMode, Boolean>>()
            val oldCleanup = CompletableDeferred<Unit>()
            val finalRefresh = CompletableDeferred<Unit>()
            var cancellations = 0
            val vm = MainViewModel(TestApplication(temp.root)) { _, includeLegacy ->
                calls += routeMode to includeLegacy
                val attempt = calls.size
                if (attempt == 3) {
                    finalRefresh.await()
                } else {
                    try {
                        awaitCancellation()
                    } finally {
                        cancellations++
                        if (attempt == 1) withContext(NonCancellable) { oldCleanup.await() }
                    }
                }
                emptyMap()
            }
            runCurrent()
            assertTrue(vm.state.value.refreshing)
            vm.refreshRemote()
            runCurrent()
            assertEquals(1, calls.size)

            vm.switchRoute(SourceRouteMode.DIRECT_ONLY)
            runCurrent()
            vm.toggleLegacy()
            runCurrent()
            assertEquals(
                listOf(
                    SourceRouteMode.SMART_DIRECT to false,
                    SourceRouteMode.DIRECT_ONLY to false,
                    SourceRouteMode.DIRECT_ONLY to true,
                ),
                calls,
            )
            assertEquals(2, cancellations)
            oldCleanup.complete(Unit)
            runCurrent()
            assertTrue(vm.state.value.refreshing)

            finalRefresh.complete(Unit)
            runCurrent()
            assertFalse(vm.state.value.refreshing)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun cancellationClearsRefreshing() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val vm = MainViewModel(TestApplication(temp.root)) { _, _ -> awaitCancellation() }
            runCurrent()
            assertTrue(vm.state.value.refreshing)

            vm.viewModelScope.cancel()
            runCurrent()

            assertFalse(vm.state.value.refreshing)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun immediateFailureClearsRefreshingAndReportsError() = runTest {
        Dispatchers.setMain(UnconfinedTestDispatcher(testScheduler))
        try {
            val vm = MainViewModel(TestApplication(temp.root)) { _, _ -> throw IOException("network failure") }

            assertFalse(vm.state.value.refreshing)
            assertNotNull(vm.state.value.networkError)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun installAllDownloadsMatchingFrameworkFirstOnAnyBrand() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            MockWebServer().use { server ->
                server.enqueue(MockResponse().setResponseCode(404))
                val framework = gsf34.copy(
                    versionName = "15", versionCode = 35, fileSizeBytes = 100,
                    downloadUrl = server.url("/gsf.apk").toString(), source = ApkSourceType.MINDTHEGAPPS,
                    requiresUrlResolution = false, minSdkLabel = "Android 15+",
                )
                val component = GmsComponent.GSF
                var installed = inactiveGsf
                val vm = MainViewModel(
                    TestApplication(temp.root), inspectInstalled = { mapOf(component to installed) }, initialDevice = pixel,
                ) { _, _ -> mapOf(component to listOf(gsf34, framework)) }
                runCurrent()
                assertEquals(35L, vm.state.value.minimumDownloadVersion(component))
                assertEquals(framework, vm.state.value.selected[component])

                vm.installAll()
                val state = vm.state.first { !it.queueRunning && it.tasks[component] is ComponentTaskState.Error }

                assertEquals("/gsf.apk", server.takeRequest().path)
                assertEquals(1, server.requestCount)
                assertNull(state.statusMessage)
                assertEquals(ComponentTaskState.Idle, state.tasks[GmsComponent.GMS])
                assertEquals(ComponentTaskState.Idle, state.tasks[GmsComponent.PLAY_STORE])

                installed = InstalledPackageState(isInstalled = true, isEnabled = true, versionCode = 34)
                vm.refreshEnvironment()
                assertTrue(vm.state.value.tasks[component] is ComponentTaskState.Error)

                installed = installed.copy(isEnabled = false, versionCode = 35)
                vm.refreshEnvironment()
                assertTrue(vm.state.value.tasks[component] is ComponentTaskState.Error)

                installed = installed.copy(isEnabled = true)
                vm.refreshEnvironment()
                assertEquals(framework, vm.state.value.selected[component])
                assertEquals(installed, vm.state.value.installed[component])
                assertEquals(ComponentTaskState.Idle, vm.state.value.tasks[component])
            }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun installAllReportsWhenOnlyAnOlderFrameworkApkIsAvailable() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val component = GmsComponent.GSF
            val vm = MainViewModel(
                TestApplication(temp.root), inspectInstalled = { mapOf(component to inactiveGsf) }, initialDevice = pixel,
            ) { _, _ -> mapOf(component to listOf(gsf34)) }
            runCurrent()
            assertNull(vm.state.value.selected[component])

            vm.installAll()
            runCurrent()

            val state = vm.state.value
            assertFalse(state.queueRunning)
            assertEquals(ComponentTaskState.Error("没有达到系统内置版本（35）的安装包，请刷新后重试。"), state.tasks[component])
            assertNull(state.statusMessage)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test fun returningFromSettingsClearsTheStaleErrorAfterSystemActivation() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        try {
            val component = GmsComponent.GSF
            var installed = inactiveGsf
            val vm = MainViewModel(TestApplication(temp.root), inspectInstalled = { mapOf(component to installed) }) { _, _ ->
                mapOf(component to listOf(gsf34))
            }
            runCurrent()
            vm.installAll()
            runCurrent()
            assertTrue(vm.state.value.tasks[component] is ComponentTaskState.Error)

            installed = InstalledPackageState(isInstalled = true, isEnabled = true, isSystemApp = true, versionCode = 35)
            vm.refreshEnvironment()

            val state = vm.state.value
            assertEquals(installed, state.installed[component])
            assertEquals(ComponentTaskState.Idle, state.tasks[component])
            assertNull(state.statusMessage)
            assertNull(state.selected[component])
        } finally {
            Dispatchers.resetMain()
        }
    }

    private val inactiveGsf = InstalledPackageState(
        isSystemApp = true, isSystemUninstalled = true, systemVersionCode = 35,
    )
    private val pixel = DeviceProfile("Google", "Google", "Pixel", "15", 35, listOf("arm64-v8a"), 400)
    private val gsf34 = RemotePackageVersion(
        GmsComponent.GSF.packageName, "Google 服务框架", "14", 34, 5716267,
        PackageFileType.APK, "https://d.cdnpure.com/b/APK/com.google.android.gsf?version=latest",
        source = ApkSourceType.CDNPURE, requiresUrlResolution = true,
    )

    private class TestApplication(private val storage: File) : Application() {
        @Suppress("DEPRECATION")
        private val testResources = object : Resources(null, null, null) {
            override fun getDisplayMetrics() = DisplayMetrics()
        }
        private val editor = stub(SharedPreferences.Editor::class.java) { self, name, _ ->
            when (name) {
                "putBoolean", "putString" -> self
                "apply" -> null
                else -> error(name)
            }
        }
        private val preferences = stub(SharedPreferences::class.java) { _, name, args ->
            when (name) {
                "getBoolean" -> if (args[0] == "show_legacy_gam") false else args[1]
                "getString" -> args[1]
                "edit" -> editor
                else -> error(name)
            }
        }

        override fun getSharedPreferences(name: String?, mode: Int) = preferences
        override fun getExternalFilesDir(type: String?) = storage
        override fun getResources() = testResources
        override fun getPackageManager(): PackageManager = throw PackageManager.NameNotFoundException()

        private fun <T> stub(type: Class<T>, call: (Any, String, Array<out Any>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { self, method, args ->
                call(self, method.name, args.orEmpty())
            })!!
    }
}
