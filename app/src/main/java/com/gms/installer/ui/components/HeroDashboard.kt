package com.gms.installer.ui.components

import android.content.Intent
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gms.installer.model.ComponentTaskState
import com.gms.installer.model.GmsComponent
import com.gms.installer.model.SourceRouteMode
import com.gms.installer.ui.MainUiState
import com.gms.installer.ui.theme.Coral
import com.gms.installer.ui.theme.Emerald
import com.gms.installer.ui.theme.GoogleBlue
import com.gms.installer.ui.theme.NumericTextStyle

@Composable
fun HeroDashboard(
    state: MainUiState,
    onInstallAll: () -> Unit,
    onStop: () -> Unit,
    onOpenIntent: (Intent) -> Unit,
    unknownSourcesIntent: () -> Intent,
) {
    val context = LocalContext.current
    val required = GmsComponent.entries.filter { state.showLegacyGam || it.isRequiredForSdk(state.device.sdkInt) }
    val ready = required.count { state.installed[it]?.let { p -> p.isInstalled && p.isEnabled } == true }
    val target = if (required.isEmpty()) 0f else ready.toFloat() / required.size
    val progress by animateFloatAsState(target, tween(700), label = "overall")
    val device = state.device
    val shape = RoundedCornerShape(24.dp)
    Card(shape = shape, colors = CardDefaults.cardColors(containerColor = Color.Transparent)) {
        Box(
            Modifier.fillMaxWidth()
                .background(Brush.linearGradient(listOf(Color(0xFF1552CE), Color(0xFF006F9D))))
                .border(1.dp, Color.White.copy(alpha = 0.20f), shape)
                .padding(14.dp),
        ) {
            Canvas(Modifier.matchParentSize()) {
                drawCircle(Color.White.copy(alpha = .09f), radius = size.minDimension * .48f, center = Offset(size.width * .9f, size.height * .05f))
                drawCircle(Color.White.copy(alpha = .06f), radius = size.minDimension * .3f, center = Offset(size.width * .18f, size.height * .95f))
            }
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ProgressRing(progress, ready, required.size, ready == required.size)
                    Column(Modifier.padding(start = 14.dp).weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            if (ready == required.size) "核心服务已就绪" else "准备安装 Google 服务",
                            color = Color.White, fontSize = 18.sp, lineHeight = 22.sp, fontWeight = FontWeight.Bold,
                        )
                        RouteBadge(state.routeMode)
                        Text(
                            "${device.model} · Android ${device.androidRelease} (API ${device.sdkInt}) · ${device.supportedAbis.firstOrNull().orEmpty()}",
                            color = Color.White.copy(alpha = .85f),
                            fontSize = 11.sp,
                            lineHeight = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (state.queueRunning) PipelineSteps(state, required)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = when {
                            state.queueRunning -> onStop
                            state.canStartInstall -> onInstallAll
                            else -> ({ onOpenIntent(unknownSourcesIntent()) })
                        },
                        modifier = Modifier.weight(1f).height(44.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = if (state.queueRunning) Color(0xFFFFE7E7) else Color.White, contentColor = if (state.queueRunning) Coral else GoogleBlue),
                        shape = RoundedCornerShape(14.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        enabled = state.queueRunning ||
                            state.selected.isNotEmpty() || required.any(state::canActivateSystemPackage),
                    ) {
                        Icon(if (state.queueRunning) Icons.Rounded.Stop else Icons.Rounded.Download, null, Modifier.size(20.dp))
                        Spacer(Modifier.width(8.dp))
                        Text(when {
                            state.queueRunning -> "停止安装"
                            ready == 0 -> "一键免科学上网安装最新版"
                            else -> "一键更新全部"
                        }, fontWeight = FontWeight.Bold)
                    }
                    if (state.installed[GmsComponent.PLAY_STORE]?.isInstalled == true) {
                        Surface(
                            onClick = {
                                val intent = context.packageManager.getLaunchIntentForPackage(GmsComponent.PLAY_STORE.packageName)
                                    ?: Intent(Intent.ACTION_VIEW, android.net.Uri.parse("market://"))
                                onOpenIntent(intent)
                            },
                            modifier = Modifier.size(44.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = Color.White.copy(alpha = .18f),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.PlayArrow, "启动 Play 商店", tint = Color.White)
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ProgressRing(progress: Float, ready: Int, total: Int, complete: Boolean) {
    Box(Modifier.size(66.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val stroke = 6.dp.toPx()
            val inset = stroke / 2 + 1.dp.toPx()
            drawCircle(
                brush = Brush.radialGradient(listOf(Color.White.copy(alpha = .25f), Color.Transparent), center),
            )
            drawCircle(Color.White.copy(alpha = .2f), radius = size.minDimension / 2 - inset, style = Stroke(stroke))
            drawArc(
                color = if (complete) Emerald else Color.White,
                startAngle = -90f,
                sweepAngle = progress * 360f,
                useCenter = false,
                topLeft = Offset(inset, inset),
                size = Size(size.width - 2 * inset, size.height - 2 * inset),
                style = Stroke(stroke, cap = StrokeCap.Round),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (complete) {
                Icon(Icons.Rounded.Check, null, tint = Color.White, modifier = Modifier.size(22.dp))
            } else {
                Text("$ready/$total", color = Color.White, fontSize = 18.sp, lineHeight = 20.sp, fontWeight = FontWeight.Bold, style = NumericTextStyle)
            }
            Text(if (complete) "已就绪" else "组件就绪", color = Color.White.copy(alpha = .85f), fontSize = 10.sp, lineHeight = 12.sp)
        }
    }
}

@Composable
private fun RouteBadge(mode: SourceRouteMode) {
    val pulse by rememberInfiniteTransition(label = "pulse").animateFloat(.45f, 1f, infiniteRepeatable(tween(1100), RepeatMode.Reverse), label = "pulse-alpha")
    val label = when (mode) {
        SourceRouteMode.SMART_DIRECT -> "免科学上网 · 国内高速多源"
        SourceRouteMode.DIRECT_ONLY -> "仅国内直连 · 免科学上网"
        SourceRouteMode.GLOBAL_FIRST -> "国际代理优先"
    }
    Surface(color = Color(0xFF073B52).copy(alpha = .36f), shape = RoundedCornerShape(50)) {
        Row(Modifier.padding(horizontal = 8.dp, vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(5.dp).background(Emerald.copy(alpha = pulse), CircleShape))
            Spacer(Modifier.width(5.dp))
            Text(label, color = Color.White, fontSize = 10.sp, lineHeight = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PipelineSteps(state: MainUiState, required: List<GmsComponent>) {
    FlowRow(
        Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        required.forEach { component ->
            val task = state.tasks[component] ?: ComponentTaskState.Idle
            val installed = state.installed[component]
            val version = state.selected[component]
            val stage = when (task) {
                ComponentTaskState.Installed -> "✓"
                is ComponentTaskState.Downloading -> if (task.totalBytes > 0) "${task.bytesRead * 100 / task.totalBytes}%" else "下载中"
                is ComponentTaskState.Prefetching -> if (task.totalBytes > 0) "预下载 ${task.bytesRead * 100 / task.totalBytes}%" else "预下载中"
                ComponentTaskState.Checking -> "解析中"
                ComponentTaskState.Verifying -> "校验中"
                ComponentTaskState.Extracting -> "解包中"
                ComponentTaskState.Installing -> "安装中"
                ComponentTaskState.WaitingUserConfirm -> "待确认"
                is ComponentTaskState.Error -> "失败"
                ComponentTaskState.Idle -> if (
                    installed != null && installed.isInstalled && installed.isEnabled &&
                    version != null && installed.versionCode >= version.versionCode
                ) "✓" else ""
            }
            val label = if (stage.isEmpty()) component.shortName else "${component.shortName} $stage"
            Surface(color = Color.White.copy(alpha = if (task.isActiveTask()) .28f else .13f), shape = RoundedCornerShape(50)) {
                Text(label, Modifier.padding(horizontal = 8.dp, vertical = 5.dp), color = Color.White, style = MaterialTheme.typography.labelSmall)
            }
        }
    }
}
