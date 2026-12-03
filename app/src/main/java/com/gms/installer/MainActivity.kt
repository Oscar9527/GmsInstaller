package com.gms.installer

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.gms.installer.installer.InstallSessionBus
import com.gms.installer.model.InstallerException
import com.gms.installer.ui.MainScreen
import com.gms.installer.ui.MainViewModel
import com.gms.installer.ui.theme.GmsInstallerTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val viewModel: MainViewModel by viewModels()
    private val activeInstaller = MutableStateFlow<String?>(null)
    private val installerLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        activeInstaller.value?.let(InstallSessionBus::notifyActivityResult)
        activeInstaller.value = null
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        activeInstaller.value = savedInstanceState?.getString(ACTIVE_INSTALLER_KEY)
        enableEdgeToEdge()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                InstallSessionBus.launches.combine(activeInstaller) { launches, active ->
                    if (active == null) launches.keys.firstOrNull() else null
                }.collect { requestId ->
                    if (requestId == null || activeInstaller.value != null) return@collect
                    val event = InstallSessionBus.claimLaunch(requestId) ?: return@collect
                    viewModel.markWaitingForConfirmation(event.packageName)
                    activeInstaller.value = requestId
                    try {
                        val intent = Intent(event.intent).apply {
                            val conflictingFlags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                                Intent.FLAG_ACTIVITY_FORWARD_RESULT
                            flags = flags and conflictingFlags.inv()
                        }
                        installerLauncher.launch(intent)
                    } catch (error: Exception) {
                        InstallSessionBus.notifyLaunchFailure(
                            event, InstallerException("无法打开系统安装器，请重试。", error)
                        )
                        activeInstaller.value = null
                    }
                }
            }
        }
        setContent {
            val state by viewModel.state.collectAsState()
            GmsInstallerTheme {
                MainScreen(
                    state = state,
                    onRefresh = {
                        viewModel.refreshEnvironment()
                        viewModel.refreshRemote()
                    },
                    onInstallAll = viewModel::installAll,
                    onStop = viewModel::cancelQueue,
                    onInstallOne = viewModel::installOne,
                    onChoose = viewModel::chooseVersion,
                    onToggleLegacy = viewModel::toggleLegacy,
                    onToggleParallelDownload = viewModel::toggleParallelDownload,
                    onTogglePrefetch = viewModel::togglePrefetch,
                    onToggleRootInstall = viewModel::toggleRootInstall,
                    onOpenSettings = viewModel::checkRootAvailability,
                    onSwitchRoute = viewModel::switchRoute,
                    onSaveProxy = viewModel::saveProxy,
                    onClearCache = viewModel::clearCache,
                    onClearLogs = viewModel::clearLogs,
                    onOpenIntent = { runCatching { startActivity(it) } },
                    unknownSourcesIntent = viewModel::unknownSourcesIntent,
                    packageSettingsIntent = viewModel::packageSettingsIntent,
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        InstallSessionBus.setAppResumed(true)
        viewModel.refreshEnvironment()
    }

    override fun onPause() {
        InstallSessionBus.setAppResumed(false)
        super.onPause()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString(ACTIVE_INSTALLER_KEY, activeInstaller.value)
        super.onSaveInstanceState(outState)
    }

    private companion object {
        const val ACTIVE_INSTALLER_KEY = "active_installer_request"
    }
}
