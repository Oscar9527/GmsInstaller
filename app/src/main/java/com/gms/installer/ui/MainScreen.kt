package com.gms.installer.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Description
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gms.installer.model.ComponentTaskState
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.InstalledPackageState
import com.gms.installer.model.RemotePackageVersion
import com.gms.installer.model.SourceRouteMode
import com.gms.installer.ui.components.ComponentCard
import com.gms.installer.ui.components.HeroDashboard
import com.gms.installer.ui.components.LogDialog
import com.gms.installer.ui.components.SettingsSheet
import com.gms.installer.ui.components.VersionSheet
import com.gms.installer.ui.theme.Amber
import com.gms.installer.ui.theme.GoogleBlue

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    state: MainUiState,
    onRefresh: () -> Unit,
    onInstallAll: () -> Unit,
    onStop: () -> Unit,
    onInstallOne: (GmsComponent) -> Unit,
    onChoose: (GmsComponent, RemotePackageVersion) -> Unit,
    onToggleLegacy: () -> Unit,
    onToggleParallelDownload: () -> Unit,
    onTogglePrefetch: () -> Unit,
    onToggleRootInstall: () -> Unit,
    onOpenSettings: () -> Unit,
    onSwitchRoute: (SourceRouteMode) -> Unit,
    onSaveProxy: (String) -> Unit,
    onClearCache: () -> Unit,
    onClearLogs: () -> Unit,
    onOpenIntent: (Intent) -> Unit,
    unknownSourcesIntent: () -> Intent,
    packageSettingsIntent: (String) -> Intent,
) {
    var settingsOpen by remember { mutableStateOf(false) }
    var logsOpen by remember { mutableStateOf(false) }
    var romTipsOpen by rememberSaveable { mutableStateOf(false) }
    val romAdvice = state.device.romAdvice
    var choosing by remember { mutableStateOf<GmsComponent?>(null) }
    Scaffold(containerColor = MaterialTheme.colorScheme.background) { insets ->
        LazyColumn(
            Modifier.fillMaxSize().padding(insets),
            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item {
                AppHeader(
                    refreshing = state.refreshing,
                    onRefresh = onRefresh,
                    onRomTips = if (romAdvice != null) ({ romTipsOpen = true }) else null,
                    onLogs = { logsOpen = true },
                    onSettings = {
                        onOpenSettings()
                        settingsOpen = true
                    },
                )
            }
            item { HeroDashboard(state, onInstallAll, onStop, onOpenIntent, unknownSourcesIntent) }
            if (!state.canStartInstall) item { PermissionBanner { onOpenIntent(unknownSourcesIntent()) } }
            state.networkError?.let { error -> item { ErrorBanner(error, onRefresh) } }
            state.statusMessage?.let { message -> item { MessageBanner(message) } }
            val shown = GmsComponent.entries.filter { it != GmsComponent.GAM || state.showLegacyGam || it.isRequiredForSdk(state.device.sdkInt) }
            itemsIndexed(shown, key = { _, item -> item.packageName }) { index, component ->
                ComponentCard(
                    component = component,
                    step = index + 1,
                    installed = state.installed[component] ?: InstalledPackageState(),
                    remote = state.selected[component],
                    refreshing = state.refreshing,
                    latencyMs = state.sourceLatencies[component],
                    task = state.tasks[component] ?: ComponentTaskState.Idle,
                    queueRunning = state.queueRunning,
                    canActivateSystemPackage = state.canActivateSystemPackage(component),
                    onInstall = { if (state.canStartInstall) onInstallOne(component) else onOpenIntent(unknownSourcesIntent()) },
                    onChoose = { choosing = component },
                    onSettings = { onOpenIntent(packageSettingsIntent(component.packageName)) },
                )
            }
            item {
                Text(
                    "下载与安装全程无需科学上网；首次登录 Google 账号仍需可访问 Google 的网络环境。",
                    style = MaterialTheme.typography.bodySmall,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
        }
    }
    if (settingsOpen) SettingsSheet(
        state, { settingsOpen = false }, onSwitchRoute, onSaveProxy, onToggleLegacy,
        onToggleParallelDownload, onTogglePrefetch, onToggleRootInstall, onClearCache,
    ) {
        settingsOpen = false; onOpenIntent(unknownSourcesIntent())
    }
    choosing?.let { component -> VersionSheet(component, state.versions[component].orEmpty(), state.selected[component], { choosing = null }) { onChoose(component, it); choosing = null } }
    if (logsOpen) LogDialog(state.logs, onClearLogs, onDismiss = { logsOpen = false })
    if (romTipsOpen && romAdvice != null) {
        AlertDialog(
            onDismissRequest = { romTipsOpen = false },
            icon = { Icon(Icons.Rounded.Build, null, tint = MaterialTheme.colorScheme.primary) },
            title = { Text(romAdvice.title) },
            text = { Text(romAdvice.message) },
            confirmButton = {
                TextButton(onClick = {
                    romTipsOpen = false
                    onOpenIntent(Intent(Settings.ACTION_SETTINGS))
                }) { Text("打开系统设置") }
            },
            dismissButton = { TextButton(onClick = { romTipsOpen = false }) { Text("关闭") } },
        )
    }
}

@Composable
private fun AppHeader(
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onRomTips: (() -> Unit)?,
    onLogs: () -> Unit,
    onSettings: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
        Surface(Modifier.size(36.dp), shape = RoundedCornerShape(12.dp), color = GoogleBlue) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Rounded.Shield, null, Modifier.size(21.dp), tint = Color.White)
            }
        }
        Column(Modifier.padding(start = 8.dp, end = 4.dp).weight(1f)) {
            Text("GMS 实时安装器", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(
                "国内直连 · 安全校验 · 智能适配",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        IconButton(onClick = onRefresh, enabled = !refreshing, modifier = Modifier.size(38.dp)) {
            Icon(Icons.Rounded.Refresh, "刷新", Modifier.size(20.dp))
        }
        if (onRomTips != null) {
            IconButton(onClick = onRomTips, modifier = Modifier.size(38.dp)) {
                Icon(Icons.Rounded.Build, "系统安装提示", Modifier.size(20.dp))
            }
        }
        IconButton(onClick = onLogs, modifier = Modifier.size(38.dp)) {
            Icon(Icons.Rounded.Description, "诊断日志", Modifier.size(20.dp))
        }
        IconButton(onClick = onSettings, modifier = Modifier.size(38.dp)) {
            Icon(Icons.Rounded.Settings, "设置", Modifier.size(20.dp))
        }
    }
}
@Composable
private fun PermissionBanner(onClick: () -> Unit) {
    Surface(shape = RoundedCornerShape(18.dp), color = Amber.copy(alpha = .14f), modifier = Modifier.border(1.dp, Amber.copy(alpha = .25f), RoundedCornerShape(18.dp))) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.Security, null, tint = Amber); Column(Modifier.padding(horizontal = 10.dp).weight(1f)) { Text("需要安装权限", fontWeight = FontWeight.Bold); Text("允许本应用安装未知应用", style = MaterialTheme.typography.bodySmall) }
            TextButton(onClick = onClick) { Text("去开启") }
        }
    }
}

@Composable
private fun ErrorBanner(message: String, onRetry: () -> Unit) = Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.errorContainer) {
    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Rounded.CloudDownload, null, tint = MaterialTheme.colorScheme.error); Text(message, Modifier.padding(horizontal = 10.dp).weight(1f), style = MaterialTheme.typography.bodySmall); TextButton(onClick = onRetry) { Text("重试") } }
}

@Composable
private fun MessageBanner(message: String) = Surface(shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.primaryContainer) {
    Row(Modifier.padding(13.dp), verticalAlignment = Alignment.CenterVertically) { Icon(Icons.Rounded.Info, null, tint = MaterialTheme.colorScheme.primary); Text(message, Modifier.padding(start = 10.dp), style = MaterialTheme.typography.bodySmall) }
}


