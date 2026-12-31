package com.gms.installer.ui.components

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.RemotePackageVersion
import com.gms.installer.model.SourceRouteMode
import com.gms.installer.ui.MainUiState
import com.gms.installer.ui.theme.GoogleBlue
import com.gms.installer.ui.theme.NumericTextStyle

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsSheet(
    state: MainUiState,
    onDismiss: () -> Unit,
    onSwitchRoute: (SourceRouteMode) -> Unit,
    onSaveProxy: (String) -> Unit,
    onToggleLegacy: () -> Unit,
    onToggleParallelDownload: () -> Unit,
    onTogglePrefetch: () -> Unit,
    onToggleRootInstall: () -> Unit,
    onClearCache: () -> Unit,
    onPermission: () -> Unit,
) {
    var proxy by remember(state.proxyAddress) { mutableStateOf(state.proxyAddress) }
    ModalBottomSheet(onDismissRequest = onDismiss, shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)) {
        LazyColumn(contentPadding = PaddingValues(start = 20.dp, end = 20.dp, bottom = 34.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item { Text("线路与设置", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold); Text("选择适合当前网络的下载策略", color = MaterialTheme.colorScheme.onSurfaceVariant) }
            items(SourceRouteMode.entries) { mode -> RouteOption(mode, state.routeMode == mode) { onSwitchRoute(mode) } }
            item {
                Text("自定义 HTTP 代理", fontWeight = FontWeight.SemiBold)
                OutlinedTextField(proxy, { proxy = it }, modifier = Modifier.fillMaxWidth().padding(top = 7.dp), placeholder = { Text("如 127.0.0.1:7890") }, singleLine = true)
                Row { TextButton(onClick = { onSaveProxy(proxy) }) { Text("保存并生效") }; TextButton(onClick = { proxy = ""; onSaveProxy("") }) { Text("清空") } }
            }
            item { SettingRow(Icons.Rounded.AccountCircle, "旧版账号管理程序 (GAM)", "Android 7.1 及以下通常需要") { Switch(state.showLegacyGam, onCheckedChange = { onToggleLegacy() }) } }
            item {
                SettingRow(Icons.Rounded.CloudDownload, "多线程下载", "按文件大小自动分片，最多 8 路并发，不支持时自动切回单路") {
                    Switch(state.parallelDownloadEnabled, onCheckedChange = { onToggleParallelDownload() })
                }
            }
            item {
                SettingRow(Icons.Rounded.Download, "后台预下载", "安装当前项时后台预下载下一项") {
                    Switch(state.prefetchEnabled, onCheckedChange = { onTogglePrefetch() })
                }
            }
            if (state.rootAvailable || state.rootInstallEnabled) {
                item {
                    val detail = if (state.rootAvailable) "使用 su + pm 会话直接安装单 APK 和分包，跳过系统安装器确认，也可激活系统内置组件。"
                    else "当前无法取得 Root 权限，安装时使用系统确认。"
                    SettingRow(Icons.Rounded.Security, "Root 静默安装（免弹窗）", detail) {
                        Switch(
                            checked = state.rootInstallEnabled,
                            onCheckedChange = { onToggleRootInstall() },
                            enabled = !state.queueRunning,
                        )
                    }
                }
            }
            item {
                SettingRow(
                    Icons.Rounded.Delete, "安装包缓存", formatBytes(state.cacheSizeBytes),
                    subtitleStyle = MaterialTheme.typography.bodySmall.merge(NumericTextStyle),
                ) {
                    TextButton(onClick = onClearCache) { Text("一键清理") }
                }
            }
            item { SettingRow(Icons.Rounded.Security, "安装未知应用权限", "进入系统授权页面") { TextButton(onClick = onPermission) { Text("去设置") } } }
        }
    }
}

@Composable
private fun RouteOption(mode: SourceRouteMode, selected: Boolean, onClick: () -> Unit) {
    val title = mode.displayName
    val detail = when (mode) {
        SourceRouteMode.SMART_DIRECT -> "全组件国内免科学上网直连（小米 CDN + CDNPure + MindTheGapps）"
        SourceRouteMode.DIRECT_ONLY -> "仅使用国内直连源，无需科学上网"
        SourceRouteMode.GLOBAL_FIRST -> "APKMirror → MindTheGapps → APKPure → 小米 CDN → CDNPure"
    }
    Surface(Modifier.fillMaxWidth().clickable(onClick = onClick).border(1.5.dp, if (selected) GoogleBlue else MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp)), shape = RoundedCornerShape(18.dp), color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = .45f) else MaterialTheme.colorScheme.surface) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) { Box(Modifier.size(20.dp).border(2.dp, if (selected) GoogleBlue else MaterialTheme.colorScheme.onSurfaceVariant, CircleShape), contentAlignment = Alignment.Center) { if (selected) Box(Modifier.size(10.dp).background(GoogleBlue, CircleShape)) }; Column(Modifier.padding(start = 12.dp).weight(1f)) { Text(title, fontWeight = FontWeight.Bold); Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } }
    }
}

@Composable
private fun SettingRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    subtitleStyle: TextStyle = MaterialTheme.typography.bodySmall,
    action: @Composable () -> Unit,
) = Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
    Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, tint = GoogleBlue)
        Column(Modifier.padding(horizontal = 12.dp).weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = subtitleStyle, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        action()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VersionSheet(component: GmsComponent, versions: List<RemotePackageVersion>, selected: RemotePackageVersion?, onDismiss: () -> Unit, onSelect: (RemotePackageVersion) -> Unit) {
    ModalBottomSheet(onDismissRequest = onDismiss, shape = RoundedCornerShape(topStart = 30.dp, topEnd = 30.dp)) {
        Text("选择 ${component.displayName} 版本", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp))
        LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
            if (versions.isEmpty()) item { Text("暂无可用版本，请先刷新。", Modifier.padding(12.dp)) }
            items(versions, key = { "${it.versionCode}:${it.downloadUrl}" }) { version ->
                val isSelected = version == selected
                Surface(Modifier.fillMaxWidth().clickable { onSelect(version) }.border(1.5.dp, if (isSelected) GoogleBlue else MaterialTheme.colorScheme.outline, RoundedCornerShape(18.dp)), shape = RoundedCornerShape(18.dp), color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = .35f) else MaterialTheme.colorScheme.surface) {
                            Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("${version.versionName} (${version.versionCode})", fontWeight = FontWeight.Bold)
                                    val size = version.fileSizeBytes.takeIf { it > 0 }?.let(::formatBytes)
                                    Text(
                                        listOfNotNull(sourceName(version.source), version.fileType.name, size).joinToString(" · "),
                                        color = sourceColor(version.source),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                    val details = listOfNotNull(
                                        version.archLabel?.let(::variantLabel), version.minSdkLabel,
                                        version.dpiLabel?.let(::variantLabel), version.updateDate,
                                    )
                                    Text(
                                        details.joinToString(" · ").ifBlank { "通用变体" },
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                                if (isSelected) Icon(Icons.Rounded.Check, null, tint = GoogleBlue)
                            }
                }
            }
        }
    }
}

@Composable
fun LogDialog(logs: List<String>, onClear: () -> Unit, onDismiss: () -> Unit) {
    val clipboard = LocalClipboardManager.current
    AlertDialog(onDismissRequest = onDismiss, containerColor = Color(0xFF0B1018), titleContentColor = Color(0xFFE6EDF7), textContentColor = Color(0xFFB8C7D9), title = { Text("诊断终端", fontFamily = FontFamily.Monospace) }, text = {
        Surface(Modifier.fillMaxWidth().height(360.dp), color = Color(0xFF111A25), shape = RoundedCornerShape(14.dp)) { SelectionContainer { LazyColumn(Modifier.padding(12.dp)) { items(logs.ifEmpty { listOf("$ 暂无日志") }) { Text("> $it", fontFamily = FontFamily.Monospace, fontSize = 11.sp, color = Color(0xFF8EE8C5), modifier = Modifier.padding(vertical = 2.dp)) } } } }
    }, confirmButton = { TextButton(onClick = { clipboard.setText(AnnotatedString(logs.joinToString("\n"))) }) { Icon(Icons.Rounded.ContentCopy, null); Text("复制") } }, dismissButton = { Row { TextButton(onClick = onClear) { Text("清空") }; TextButton(onClick = onDismiss) { Text("关闭") } } })
}
