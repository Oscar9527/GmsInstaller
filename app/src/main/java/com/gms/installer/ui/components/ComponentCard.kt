package com.gms.installer.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.Launch
import androidx.compose.material.icons.rounded.AccountCircle
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Memory
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gms.installer.model.ApkSourceType
import com.gms.installer.model.ComponentTaskState
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.InstalledPackageState
import com.gms.installer.model.RemotePackageVersion
import com.gms.installer.ui.theme.Amber
import com.gms.installer.ui.theme.AuroraCyan
import com.gms.installer.ui.theme.Coral
import com.gms.installer.ui.theme.Emerald
import com.gms.installer.ui.theme.GoogleBlue
import com.gms.installer.ui.theme.NumericTextStyle
import com.gms.installer.ui.theme.Violet
import java.util.Locale

@Composable
fun ComponentCard(
    component: GmsComponent,
    step: Int,
    installed: InstalledPackageState,
    remote: RemotePackageVersion?,
    refreshing: Boolean,
    latencyMs: Long?,
    task: ComponentTaskState,
    queueRunning: Boolean,
    canActivateSystemPackage: Boolean,
    onInstall: () -> Unit,
    onChoose: () -> Unit,
    onSettings: () -> Unit,
) {
    val accent = componentColor(component)
    Card(
        shape = RoundedCornerShape(20.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        border = androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 11.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box {
                    Surface(Modifier.size(38.dp), shape = CircleShape, color = Color.Transparent) {
                        Box(
                            Modifier.background(Brush.linearGradient(listOf(accent.copy(alpha = .28f), accent.copy(alpha = .08f)))),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(componentIcon(component), null, tint = accent, modifier = Modifier.size(21.dp))
                        }
                    }
                    Surface(Modifier.size(16.dp).align(Alignment.BottomEnd), shape = CircleShape, color = accent) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(step.toString(), color = Color.White, fontSize = 9.sp, lineHeight = 10.sp, fontWeight = FontWeight.Bold)
                        }
                    }
                }
                Column(Modifier.padding(start = 10.dp, end = 6.dp).weight(1f)) {
                    Text(component.displayName, fontWeight = FontWeight.Bold, style = MaterialTheme.typography.titleSmall)
                    Text(
                        component.packageName,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 10.sp,
                        lineHeight = 13.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                StatusPill(statusText(installed, remote, task), statusColor(installed, remote, task))
            }
            Surface(shape = RoundedCornerShape(12.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                Row(
                    Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val localVersion = when {
                        installed.isSystemUninstalled -> "系统预置 ${installed.versionName ?: "v${installed.systemVersionCode}"}"
                        installed.isInstalled -> installed.versionName ?: installed.versionCode.toString()
                        else -> "未安装"
                    }
                    VersionColumn("本机已装", localVersion, Modifier.weight(1f).padding(end = 8.dp))
                    Box(Modifier.width(1.dp).height(32.dp).background(MaterialTheme.colorScheme.outline))
                    val remoteColumn = Modifier.weight(1.25f).padding(start = 10.dp)
                    if (remote == null && refreshing) {
                        ShimmerSkeleton(remoteColumn)
                    } else {
                        VersionColumn(
                            "实时最新", remote?.versionName ?: "暂无可用版本",
                            remoteColumn, remote, latencyMs,
                        )
                    }
                }
            }
            when (task) {
                is ComponentTaskState.Downloading -> DownloadProgress(
                    task.bytesRead, task.totalBytes, task.speedBytesPerSec, task.etaSeconds, task.activeThreads, prefetching = false,
                )
                is ComponentTaskState.Prefetching -> DownloadProgress(
                    task.bytesRead, task.totalBytes, task.speedBytesPerSec, task.etaSeconds, task.activeThreads, prefetching = true,
                )
                ComponentTaskState.Checking -> PhaseProgress("正在解析免科学上网直链…")
                ComponentTaskState.Verifying -> PhaseProgress("正在校验文件完整性…")
                ComponentTaskState.Extracting -> PhaseProgress("正在拆解分包…")
                ComponentTaskState.Installing -> PhaseProgress("正在提交安装…")
                ComponentTaskState.WaitingUserConfirm -> PhaseProgress("请在系统弹窗确认安装…")
                else -> Unit
            }
            if (task is ComponentTaskState.Error) {
                Surface(shape = RoundedCornerShape(16.dp), color = Coral.copy(alpha = .10f), modifier = Modifier.border(1.dp, Coral.copy(alpha = .22f), RoundedCornerShape(16.dp))) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(Icons.Rounded.CloudDownload, null, tint = Coral)
                            Text(task.message, Modifier.padding(start = 9.dp).weight(1f), color = Coral, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = onInstall) { Text("重试") }
                            TextButton(onClick = onChoose) { Text("切换版本") }
                        }
                    }
                }
            }
            val actionShape = RoundedCornerShape(11.dp)
            val actionPadding = PaddingValues(horizontal = 12.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Button(
                    onClick = onInstall,
                    enabled = (remote != null || canActivateSystemPackage) &&
                        !queueRunning && !task.isActiveTask(),
                    shape = actionShape,
                    contentPadding = actionPadding,
                    modifier = Modifier.weight(1f).height(36.dp),
                ) {
                    Text(when {
                        canActivateSystemPackage -> "启用系统内置组件"
                        !installed.isInstalled -> "下载并安装"
                        remote != null && remote.versionCode > installed.versionCode -> "立即更新"
                        else -> "重新安装"
                    })
                }
                OutlinedButton(
                    onClick = onChoose,
                    modifier = Modifier.height(36.dp),
                    shape = actionShape,
                    contentPadding = actionPadding,
                ) { Text("切换版本") }
                if (installed.isInstalled) {
                    IconButton(onClick = onSettings, modifier = Modifier.size(36.dp)) {
                        Icon(Icons.AutoMirrored.Rounded.Launch, "应用详情", Modifier.size(19.dp))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DownloadProgress(bytes: Long, total: Long, speed: Long, eta: Long?, threads: Int, prefetching: Boolean) {
    val indicatorColor = if (prefetching) Violet else GoogleBlue
    val numericStyle = MaterialTheme.typography.labelSmall.merge(NumericTextStyle)
    val detailColor = MaterialTheme.colorScheme.onSurfaceVariant
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val detail = if (total > 0) {
            val fraction = (bytes.toFloat() / total).coerceIn(0f, 1f)
            val animatedFraction by animateFloatAsState(
                fraction, tween(400, easing = FastOutSlowInEasing), label = "download-progress",
            )
            Box(
                Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(8.dp))
                    .background(indicatorColor.copy(alpha = .13f)),
            ) {
                Box(
                    Modifier.fillMaxWidth(animatedFraction).height(8.dp)
                        .background(Brush.horizontalGradient(listOf(indicatorColor, AuroraCyan))),
                )
            }
            "${(fraction * 100).toInt()}% · ${formatBytes(bytes)} / ${formatBytes(total)}"
        } else {
            LinearProgressIndicator(Modifier.fillMaxWidth(), color = indicatorColor)
            formatBytes(bytes)
        }
        if (prefetching) {
            Text("后台预下载中，安装完当前项即可秒衔接", color = Violet, style = MaterialTheme.typography.labelMedium)
        }
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.Start),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(detail, style = numericStyle, color = detailColor)
            if (threads > 1) StatusPill("⚡ ${threads}线程加速", AuroraCyan)
        }
        if (speed > 0 || eta != null) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                if (speed > 0) Text("${formatBytes(speed)}/s", style = numericStyle, color = detailColor)
                eta?.let { Text("剩余 ${formatEta(it)}", style = numericStyle, color = detailColor) }
            }
        }
    }
}

@Composable
private fun PhaseProgress(label: String) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ShimmerSkeleton(modifier: Modifier) {
    val transition = rememberInfiniteTransition(label = "skeleton-shimmer")
    val offset by transition.animateFloat(-1f, 2f, infiniteRepeatable(tween(1300), RepeatMode.Restart), label = "shimmer-offset")
    val shimmer = Brush.linearGradient(listOf(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.surface, MaterialTheme.colorScheme.surfaceVariant), start = Offset(offset * 500f, 0f), end = Offset((offset + 1f) * 500f, 120f))
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Box(Modifier.fillMaxWidth(.32f).height(9.dp).clip(CircleShape).background(shimmer))
        Box(Modifier.fillMaxWidth(.72f).height(14.dp).clip(CircleShape).background(shimmer))
        Box(Modifier.fillMaxWidth(.85f).height(9.dp).clip(CircleShape).background(shimmer))
    }
}

private fun formatEta(seconds: Long): String = when {
    seconds < 60 -> "$seconds 秒"
    seconds < 3600 -> "${seconds / 60} 分 ${seconds % 60} 秒"
    else -> "${seconds / 3600} 小时 ${(seconds % 3600) / 60} 分"
}

@Composable
private fun VersionColumn(
    label: String,
    value: String,
    modifier: Modifier,
    remote: RemotePackageVersion? = null,
    latencyMs: Long? = null,
) = Column(modifier) {
    Text(label, fontSize = 10.sp, lineHeight = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(value, fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (remote != null) {
        val latency = latencyMs?.let { " · ${it}ms" }.orEmpty()
        Text(
            "${sourceName(remote.source)} · ${remote.fileType.name} · ${formatBytes(remote.fileSizeBytes)}$latency",
            fontSize = 10.sp,
            lineHeight = 12.sp,
            color = sourceColor(remote.source),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun StatusPill(text: String, color: Color) = Surface(shape = RoundedCornerShape(50), color = color.copy(alpha = .13f)) {
    Text(text, Modifier.padding(horizontal = 9.dp, vertical = 4.dp), color = color, style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold)
}
internal fun ComponentTaskState.isActiveTask(): Boolean = this is ComponentTaskState.Checking ||
    this is ComponentTaskState.Downloading || this is ComponentTaskState.Prefetching ||
    this is ComponentTaskState.Verifying || this is ComponentTaskState.Extracting ||
    this is ComponentTaskState.Installing || this is ComponentTaskState.WaitingUserConfirm

private fun statusText(installed: InstalledPackageState, remote: RemotePackageVersion?, task: ComponentTaskState): String =
    when (task) {
        ComponentTaskState.Checking -> "解析直链中"
        is ComponentTaskState.Downloading -> if (task.totalBytes > 0) "下载中 ${task.bytesRead * 100 / task.totalBytes}%" else "下载中"
        is ComponentTaskState.Prefetching -> "预下载中"
        ComponentTaskState.Verifying -> "安全校验"
        ComponentTaskState.Extracting -> "解包中"
        ComponentTaskState.Installing -> "安装中"
        ComponentTaskState.WaitingUserConfirm -> "等待确认"
        ComponentTaskState.Installed -> "安装完成"
        is ComponentTaskState.Error -> "失败"
        ComponentTaskState.Idle -> when {
            installed.isSystemUninstalled -> "待安装"
            installed.isInstalled && !installed.isEnabled -> "已停用"
            !installed.isInstalled -> "待安装"
            remote == null -> "待检查"
            remote.versionCode > installed.versionCode -> "可更新"
            else -> "已是最新"
        }
    }
private fun statusColor(installed: InstalledPackageState, remote: RemotePackageVersion?, task: ComponentTaskState): Color = when {
    task is ComponentTaskState.Error || installed.isInstalled && !installed.isEnabled -> Coral
    task is ComponentTaskState.Prefetching -> Violet
    task.isActiveTask() -> GoogleBlue
    task == ComponentTaskState.Installed -> Emerald
    !installed.isInstalled || remote == null -> Amber
    remote.versionCode > installed.versionCode -> GoogleBlue
    else -> Emerald
}
private fun componentColor(component: GmsComponent) = when (component) { GmsComponent.GSF -> GoogleBlue; GmsComponent.GAM -> Violet; GmsComponent.GMS -> Emerald; GmsComponent.PLAY_STORE -> AuroraCyan }
private fun componentIcon(component: GmsComponent) = when (component) { GmsComponent.GSF -> Icons.Rounded.Shield; GmsComponent.GAM -> Icons.Rounded.AccountCircle; GmsComponent.GMS -> Icons.Rounded.Memory; GmsComponent.PLAY_STORE -> Icons.Rounded.PlayArrow }
internal fun sourceName(source: ApkSourceType) = when (source) {
    ApkSourceType.XIAOMI -> "小米国内直连"
    ApkSourceType.CDNPURE -> "CDNPure 国内直连"
    ApkSourceType.MINDTHEGAPPS -> "MindTheGapps 直连"
    ApkSourceType.APKMIRROR -> "APKMirror 直连"
    ApkSourceType.APKPURE -> "APKPure"
    ApkSourceType.APTOIDE -> "Aptoide"
}
internal fun sourceColor(source: ApkSourceType) = when (source) {
    ApkSourceType.XIAOMI -> Color(0xFFFF6900)
    ApkSourceType.CDNPURE -> Color(0xFF0EA5E9)
    ApkSourceType.MINDTHEGAPPS -> GoogleBlue
    ApkSourceType.APKMIRROR -> AuroraCyan
    ApkSourceType.APKPURE -> Emerald
    ApkSourceType.APTOIDE -> Color(0xFF8B5CF6)
}
internal fun variantLabel(label: String): String = when (label.lowercase(Locale.ROOT)) {
    "universal" -> "通用架构"
    "nodpi" -> "不限屏幕密度"
    else -> label
}
internal fun formatBytes(bytes: Long): String = when { bytes <= 0 -> "0 B"; bytes >= 1024L * 1024L * 1024L -> String.format(Locale.CHINA, "%.2f GB", bytes / 1024.0 / 1024 / 1024); bytes >= 1024L * 1024L -> String.format(Locale.CHINA, "%.1f MB", bytes / 1024.0 / 1024); bytes >= 1024L -> String.format(Locale.CHINA, "%.1f KB", bytes / 1024.0); else -> "$bytes B" }

