package com.example.vr

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import kotlinx.coroutines.launch

/**
 * Telegram `TinyASR`（INT4 极速多语种 · 21 个语言包覆盖约 50+ 语种）按需下载与即时热切换卡片。
 *
 * - 点击未下载包：走 GitHub Release 首选源下载（支持断点续传、取消、实时 MB/s）。
 * - 点击已就绪包：立即触发 `TinyAsrModels.activePackVersion++` **热切换**字幕引擎（无需重启播放）。
 * - 当前其他 ASR 模型与选项已暂时下线，聚焦 TinyASR。
 */
@Composable
fun TinyAsrCard(
    context: Context,
    accentColor: Color,
    accentOnColor: Color,
    compact: Boolean = true,
    onUserInteraction: () -> Unit = {},
) {
    val scope = rememberCoroutineScope()
    var downloadingId by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableIntStateOf(0) }
    var speedMbps by remember { mutableFloatStateOf(0f) }
    var refreshTick by remember { mutableIntStateOf(0) }
    val activePackId = TinyAsrModels.activePackId(context)
    val activeVersion = TinyAsrModels.activePackVersion
    val readyCount = remember(refreshTick, activeVersion) {
        TinyAsrModels.ALL.count { TinyAsrModels.isReady(context, it) }
    }
    val lidReady = remember(refreshTick, activeVersion) {
        TinyAsrModels.isLidReady(context)
    }
    val autoRouteOn = remember(refreshTick, activeVersion) {
        TinyAsrModels.isAutoRouteEnabled(context)
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (compact) 8.dp else 10.dp))
            .background(Color.White.copy(alpha = 0.05f))
            .border(1.dp, Color.White.copy(alpha = 0.10f), RoundedCornerShape(if (compact) 8.dp else 10.dp))
            .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = if (compact) 7.dp else 9.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.tinyasr_header),
                color = Color.White.copy(alpha = 0.92f),
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = when {
                    !TinyAsrNative.isAvailable -> stringResource(R.string.tinyasr_unavailable)
                    activePackId != null -> stringResource(R.string.tinyasr_hot_ready_fmt, readyCount, TinyAsrModels.ALL.size)
                    else -> stringResource(R.string.tinyasr_ready_fmt, readyCount, TinyAsrModels.ALL.size)
                },
                color = if (activePackId != null) accentColor else Color.White.copy(alpha = 0.55f),
                fontSize = 9.sp,
            )
        }

        // tinylid 自动识别语言路由（~4MB 按需下载 + 开关）
        val isLidBusy = downloadingId == TinyAsrModels.LID_FILE_NAME
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(6.dp))
                .background(
                    when {
                        lidReady && autoRouteOn -> accentColor.copy(alpha = 0.18f)
                        else -> Color.White.copy(alpha = 0.07f)
                    }
                )
                .border(
                    1.dp,
                    if (lidReady && autoRouteOn) accentColor else Color.White.copy(alpha = 0.12f),
                    RoundedCornerShape(6.dp)
                )
                .clickable(enabled = downloadingId == null && TinyAsrNative.isAvailable) {
                    onUserInteraction()
                    if (lidReady) {
                        val next = !autoRouteOn
                        TinyAsrModels.setAutoRouteEnabled(context, next)
                        refreshTick++
                        Toast.makeText(
                            context,
                            context.getString(if (next) R.string.tinyasr_autolid_on_toast else R.string.tinyasr_autolid_off_toast),
                            Toast.LENGTH_SHORT
                        ).show()
                        return@clickable
                    }
                    downloadingId = TinyAsrModels.LID_FILE_NAME
                    progress = 0
                    speedMbps = 0f
                    scope.launch {
                        val ok = TinyAsrModels.ensureLid(context) { p, mbps ->
                            progress = p
                            speedMbps = mbps
                        }
                        downloadingId = null
                        speedMbps = 0f
                        if (ok) {
                            TinyAsrModels.setAutoRouteEnabled(context, true)
                            Toast.makeText(
                                context,
                                context.getString(R.string.tinyasr_autolid_downloaded),
                                Toast.LENGTH_SHORT
                            ).show()
                        } else {
                            Toast.makeText(
                                context,
                                context.getString(R.string.tinyasr_download_failed),
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                        refreshTick++
                    }
                }
                .padding(horizontal = 8.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.tinyasr_autolid_label),
                color = if (lidReady && autoRouteOn) accentColor else Color.White.copy(alpha = 0.88f),
                fontSize = 9.sp,
                fontWeight = if (lidReady && autoRouteOn) FontWeight.SemiBold else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = when {
                    isLidBusy -> "$progress%"
                    lidReady && autoRouteOn -> stringResource(R.string.tinyasr_autolid_state_on)
                    lidReady -> stringResource(R.string.tinyasr_autolid_state_off)
                    else -> stringResource(R.string.tinyasr_autolid_download)
                },
                color = if (lidReady && autoRouteOn) accentColor else Color.White.copy(alpha = 0.65f),
                fontSize = 9.sp,
                fontWeight = FontWeight.Bold,
            )
        }

        if (downloadingId != null) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (speedMbps > 0.01f) "$progress% · ${"%.1f".format(speedMbps)} MB/s" else "$progress%",
                    color = accentColor,
                    fontSize = 9.sp,
                )
                Text(
                    text = stringResource(R.string.action_cancel),
                    color = Color(0xFFEF5350),
                    fontSize = 9.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(4.dp))
                        .background(Color(0xFFEF5350).copy(alpha = 0.15f))
                        .clickable {
                            onUserInteraction()
                            TinyAsrModels.cancelDownload()
                        }
                        .padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            LinearProgressIndicator(
                progress = { (progress / 100f).coerceIn(0f, 1f) },
                color = accentColor,
                trackColor = Color.White.copy(alpha = 0.12f),
                modifier = Modifier.fillMaxWidth().height(3.dp),
            )
        }

        // 多行网格排布（每行 3 个），无需横向滑动即可一眼看到全部语种
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            TinyAsrModels.ALL.chunked(3).forEach { rowPacks ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    rowPacks.forEach { pack ->
                        val isReady = remember(refreshTick, activeVersion, pack.id) {
                            TinyAsrModels.isReady(context, pack)
                        }
                        val isActive = isReady && activePackId == pack.id
                        val isBusy = downloadingId == pack.id
                        val badge = when {
                            isBusy -> "$progress%"
                            isActive -> "✓"
                            isReady -> stringResource(R.string.tinyasr_switch)
                            else -> "${pack.approxMb}M"
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .clip(RoundedCornerShape(6.dp))
                                .background(
                                    when {
                                        isActive -> accentColor
                                        isReady -> accentColor.copy(alpha = 0.18f)
                                        else -> Color.White.copy(alpha = 0.08f)
                                    }
                                )
                                .border(
                                    1.dp,
                                    if (isReady) accentColor else Color.White.copy(alpha = 0.12f),
                                    RoundedCornerShape(6.dp)
                                )
                                .clickable(enabled = downloadingId == null && TinyAsrNative.isAvailable) {
                                    onUserInteraction()
                                    if (isReady) {
                                        if (!isActive) {
                                            TinyAsrModels.setActivePackId(context, pack.id)
                                            refreshTick++
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.tinyasr_switched_fmt, pack.shortLabel),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        return@clickable
                                    }
                                    downloadingId = pack.id
                                    progress = 0
                                    speedMbps = 0f
                                    scope.launch {
                                        val ok = TinyAsrModels.ensurePack(context, pack) { p, mbps ->
                                            progress = p
                                            speedMbps = mbps
                                        }
                                        downloadingId = null
                                        speedMbps = 0f
                                        if (ok) {
                                            // 下载完成自动热切换至该语种
                                            TinyAsrModels.setActivePackId(context, pack.id)
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.tinyasr_downloaded_fmt, pack.shortLabel),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        } else {
                                            Toast.makeText(
                                                context,
                                                context.getString(R.string.tinyasr_download_failed),
                                                Toast.LENGTH_SHORT
                                            ).show()
                                        }
                                        refreshTick++
                                    }
                                }
                                .padding(horizontal = 4.dp, vertical = 5.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                text = "${pack.shortLabel} · $badge",
                                color = when {
                                    isActive -> accentOnColor
                                    isReady -> accentColor
                                    else -> Color.White.copy(alpha = 0.85f)
                                },
                                fontSize = 9.sp,
                                fontWeight = if (isReady) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    repeat(3 - rowPacks.size) {
                        Box(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}
