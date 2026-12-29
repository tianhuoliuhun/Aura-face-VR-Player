package com.example.vr

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R

/**
 * 磁力边下边播状态弹窗：在获取元数据、多文件选择与开头缓冲期间展示进度；
 * 进入 [MagnetStreamEngine.State.Ready] 后自动收起。
 */
@Composable
fun MagnetStreamStatusDialog(accentColor: Color) {
    val state by MagnetStreamEngine.state.collectAsState()
    when (val s = state) {
        is MagnetStreamEngine.State.Idle,
        is MagnetStreamEngine.State.Ready -> Unit

        is MagnetStreamEngine.State.Connecting -> {
            AlertDialog(
                onDismissRequest = {},
                containerColor = Color(0xFC18171C),
                title = {
                    Text(
                        text = stringResource(R.string.magnet_connecting_title),
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = s.statusText,
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                        )
                        LinearProgressIndicator(
                            color = accentColor,
                            trackColor = Color.White.copy(alpha = 0.12f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                        Text(
                            text = stringResource(R.string.magnet_peers_rate_fmt, s.peers, formatRate(s.downBytesPerSec)),
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 11.sp,
                        )
                        Text(
                            text = stringResource(R.string.magnet_p2p_disclaimer),
                            color = Color.White.copy(alpha = 0.42f),
                            fontSize = 10.sp,
                        )
                    }
                },
                confirmButton = {
                    TextButton(onClick = { MagnetStreamEngine.stop() }) {
                        Text(stringResource(R.string.action_cancel), color = accentColor)
                    }
                },
            )
        }

        is MagnetStreamEngine.State.SelectingFile -> {
            AlertDialog(
                onDismissRequest = { MagnetStreamEngine.stop() },
                containerColor = Color(0xFC18171C),
                title = {
                    Text(
                        text = stringResource(R.string.magnet_select_file_title),
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                },
                text = {
                    Column(
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 360.dp)
                            .verticalScroll(rememberScrollState()),
                    ) {
                        Text(
                            text = s.torrentName,
                            color = Color.White.copy(alpha = 0.55f),
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        s.files.forEach { item ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clip(RoundedCornerShape(8.dp))
                                    .background(Color.White.copy(alpha = 0.06f))
                                    .clickable { MagnetStreamEngine.selectFile(item.index) }
                                    .padding(horizontal = 10.dp, vertical = 9.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = item.name,
                                    color = Color.White.copy(alpha = 0.92f),
                                    fontSize = 12.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f),
                                )
                                Text(
                                    text = formatFileSize(item.sizeBytes),
                                    color = accentColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { MagnetStreamEngine.stop() }) {
                        Text(stringResource(R.string.action_cancel), color = accentColor)
                    }
                },
            )
        }

        is MagnetStreamEngine.State.Buffering -> {
            AlertDialog(
                onDismissRequest = {},
                containerColor = Color(0xFC18171C),
                title = {
                    Text(
                        text = stringResource(R.string.magnet_buffering_title),
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = s.fileName,
                            color = Color.White.copy(alpha = 0.9f),
                            fontSize = 12.sp,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        LinearProgressIndicator(
                            progress = { (s.bufferedBytes.toFloat() / (1024f * 1024f)).coerceIn(0f, 1f) },
                            color = accentColor,
                            trackColor = Color.White.copy(alpha = 0.12f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                        Text(
                            text = stringResource(
                                R.string.magnet_buffered_fmt,
                                "%.2f".format(s.bufferedBytes / (1024f * 1024f)),
                                s.progressPct,
                                s.peers,
                                formatRate(s.downBytesPerSec),
                            ),
                            color = Color.White.copy(alpha = 0.6f),
                            fontSize = 11.sp,
                        )
                        s.freeSpaceWarning?.let { warn ->
                            Text(
                                text = warn,
                                color = Color(0xFFFFB74D),
                                fontSize = 10.sp,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = { MagnetStreamEngine.stop() }) {
                        Text(stringResource(R.string.action_cancel), color = accentColor)
                    }
                },
            )
        }

        is MagnetStreamEngine.State.Error -> {
            AlertDialog(
                onDismissRequest = { MagnetStreamEngine.stop() },
                containerColor = Color(0xFC18171C),
                title = {
                    Text(
                        text = stringResource(R.string.magnet_error_title),
                        color = Color.White,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.Bold,
                    )
                },
                text = {
                    Text(
                        text = s.message,
                        color = Color.White.copy(alpha = 0.85f),
                        fontSize = 12.sp,
                    )
                },
                confirmButton = {
                    TextButton(onClick = { MagnetStreamEngine.stop() }) {
                        Text(stringResource(R.string.action_close), color = accentColor)
                    }
                },
            )
        }
    }
}

/**
 * 播放中轻量悬浮状态胶囊：显示 `BT 速率 · 进度 · 节点`，点击可切换选集、开关退出清理缓存或停止任务。
 */
@Composable
fun MagnetStreamStatusBadge(accentColor: Color) {
    val state by MagnetStreamEngine.state.collectAsState()
    val s = state as? MagnetStreamEngine.State.Ready ?: return
    val ctx = LocalContext.current
    var showControl by remember { mutableStateOf(false) }
    var autoClean by remember(s.autoCleanCache) { mutableStateOf(s.autoCleanCache) }

    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 12.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.Black.copy(alpha = 0.58f))
                .clickable { showControl = true }
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            Text(
                text = stringResource(R.string.magnet_badge_fmt, formatRate(s.downBytesPerSec), s.progressPct, s.peers),
                color = accentColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }

    if (showControl) {
        val cacheBytes = remember(showControl, s.progressPct) { MagnetStreamEngine.cacheSizeBytes(ctx) }
        AlertDialog(
            onDismissRequest = { showControl = false },
            containerColor = Color(0xFC18171C),
            title = {
                Text(
                    text = stringResource(R.string.magnet_control_title),
                    color = Color.White,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = s.fileName,
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 12.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = stringResource(
                            R.string.magnet_control_stats_fmt,
                            formatRate(s.downBytesPerSec),
                            s.progressPct,
                            s.peers,
                            formatFileSize(cacheBytes),
                        ),
                        color = Color.White.copy(alpha = 0.65f),
                        fontSize = 11.sp,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = stringResource(R.string.magnet_auto_clean_cache),
                            color = Color.White.copy(alpha = 0.85f),
                            fontSize = 12.sp,
                        )
                        Switch(
                            checked = autoClean,
                            onCheckedChange = {
                                autoClean = it
                                MagnetStreamEngine.autoCleanCache = it
                            },
                        )
                    }
                    if (s.hasMultipleFiles) {
                        TextButton(
                            onClick = {
                                showControl = false
                                MagnetStreamEngine.openFilePicker()
                            },
                        ) {
                            Text(stringResource(R.string.magnet_switch_file), color = accentColor)
                        }
                    }
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        showControl = false
                        MagnetStreamEngine.stop(clearCache = autoClean)
                    },
                ) {
                    Text(stringResource(R.string.magnet_stop_download), color = Color(0xFFFF8A80))
                }
            },
            confirmButton = {
                TextButton(onClick = { showControl = false }) {
                    Text(stringResource(R.string.action_close), color = accentColor)
                }
            },
        )
    }
}

private fun formatRate(bytesPerSec: Long): String {
    return if (bytesPerSec >= 1024L * 1024L) {
        "${"%.1f".format(bytesPerSec / (1024f * 1024f))} MB/s"
    } else {
        "${bytesPerSec / 1024L} KB/s"
    }
}

private fun formatFileSize(bytes: Long): String {
    return when {
        bytes >= 1024L * 1024L * 1024L -> "${"%.2f".format(bytes / (1024f * 1024f * 1024f))} GB"
        bytes >= 1024L * 1024L -> "${"%.1f".format(bytes / (1024f * 1024f))} MB"
        else -> "${bytes / 1024L} KB"
    }
}
