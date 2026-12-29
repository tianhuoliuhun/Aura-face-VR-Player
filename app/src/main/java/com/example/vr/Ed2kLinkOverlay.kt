package com.example.vr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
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
 * 纯本地 `ed2k://` 链接详情弹窗：展示解析出的文件名、体积与 32 位 MD4 哈希；
 * - 若自带 `s=` HTTP/HTTPS 直链源，可一键直接播放；
 * - 否则提供复制链接或调用外部下载器（迅雷 / 115 / ADM 等）。
 */
@Composable
fun Ed2kLinkDialog(
    file: Ed2kLinkParser.Ed2kFile,
    accentColor: Color,
    onPlayHttpSource: (String) -> Unit,
    onStreamLocalEd2k: (Ed2kLinkParser.Ed2kFile) -> Unit,
    onDismiss: () -> Unit,
) {
    val ctx = LocalContext.current
    val primaryHttp = file.httpSources.firstOrNull()

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = Color(0xFC18171C),
        title = {
            Text(
                text = stringResource(R.string.ed2k_dialog_title),
                color = Color.White,
                fontSize = 16.sp,
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = file.fileName,
                    color = Color.White.copy(alpha = 0.92f),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = stringResource(
                        R.string.ed2k_dialog_meta_fmt,
                        Ed2kLinkParser.formatSize(file.fileSize),
                        file.md4Hash,
                    ),
                    color = Color.White.copy(alpha = 0.65f),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                Text(
                    text = if (primaryHttp != null) {
                        stringResource(R.string.ed2k_dialog_has_source)
                    } else {
                        stringResource(R.string.ed2k_dialog_local_ready)
                    },
                    color = accentColor,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
                Text(
                    text = stringResource(R.string.magnet_p2p_disclaimer),
                    color = Color.White.copy(alpha = 0.42f),
                    fontSize = 10.sp,
                )
                TextButton(
                    onClick = {
                        onDismiss()
                        runCatching {
                            val rawIntent = Intent(Intent.ACTION_VIEW, Uri.parse(file.rawUri))
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            val chooser = Intent.createChooser(
                                rawIntent,
                                ctx.getString(R.string.ed2k_action_open_external),
                            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            ctx.startActivity(chooser)
                        }.onFailure {
                            Toast.makeText(ctx, ctx.getString(R.string.ed2k_no_handler), Toast.LENGTH_SHORT).show()
                        }
                    }
                ) {
                    Text(stringResource(R.string.ed2k_action_open_external), color = Color.White.copy(alpha = 0.78f))
                }
            }
        },
        dismissButton = {
            TextButton(
                onClick = {
                    val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                    cm?.setPrimaryClip(ClipData.newPlainText("ed2k", file.rawUri))
                    Toast.makeText(ctx, ctx.getString(R.string.ed2k_copied), Toast.LENGTH_SHORT).show()
                }
            ) {
                Text(stringResource(R.string.ed2k_action_copy), color = Color.White.copy(alpha = 0.8f))
            }
        },
        confirmButton = {
            if (primaryHttp != null) {
                TextButton(
                    onClick = {
                        onDismiss()
                        onPlayHttpSource(primaryHttp)
                    }
                ) {
                    Text(stringResource(R.string.ed2k_action_play_source), color = accentColor)
                }
            } else {
                TextButton(
                    onClick = {
                        onDismiss()
                        onStreamLocalEd2k(file)
                    }
                ) {
                    Text(stringResource(R.string.ed2k_action_stream_local), color = accentColor)
                }
            }
        },
    )
}

@Composable
fun Ed2kStreamStatusDialog(accentColor: Color) {
    val state by Ed2kStreamEngine.state.collectAsState()
    when (val s = state) {
        is Ed2kStreamEngine.State.Idle,
        is Ed2kStreamEngine.State.Ready -> Unit

        is Ed2kStreamEngine.State.Buffering -> {
            AlertDialog(
                onDismissRequest = {},
                containerColor = Color(0xFC18171C),
                title = {
                    Text(
                        text = stringResource(R.string.ed2k_buffering_title),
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
                            color = accentColor,
                            trackColor = Color.White.copy(alpha = 0.12f),
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(2.dp)),
                        )
                        Text(
                            text = stringResource(
                                R.string.ed2k_buffering_stats_fmt,
                                s.serverLabel,
                                s.peers,
                                s.progressPct,
                                formatEd2kRate(s.downBytesPerSec),
                            ),
                            color = Color.White.copy(alpha = 0.6f),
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
                    TextButton(onClick = { Ed2kStreamEngine.stop() }) {
                        Text(stringResource(R.string.action_cancel), color = accentColor)
                    }
                },
            )
        }

        is Ed2kStreamEngine.State.Error -> {
            AlertDialog(
                onDismissRequest = { Ed2kStreamEngine.stop() },
                containerColor = Color(0xFC18171C),
                title = {
                    Text(
                        text = stringResource(R.string.ed2k_error_title),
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
                    TextButton(onClick = { Ed2kStreamEngine.stop() }) {
                        Text(stringResource(R.string.action_close), color = accentColor)
                    }
                },
            )
        }
    }
}

@Composable
fun Ed2kStreamStatusBadge(accentColor: Color) {
    val state by Ed2kStreamEngine.state.collectAsState()
    val s = state as? Ed2kStreamEngine.State.Ready ?: return
    Box(modifier = Modifier.fillMaxSize()) {
        Box(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 42.dp)
                .clip(RoundedCornerShape(16.dp))
                .background(Color.Black.copy(alpha = 0.58f))
                .clickable { Ed2kStreamEngine.stop() }
                .padding(horizontal = 12.dp, vertical = 5.dp),
        ) {
            Text(
                text = "eD2K ${formatEd2kRate(s.downBytesPerSec)} · ${s.progressPct}% · ${s.peers}",
                color = accentColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

private fun formatEd2kRate(bytesPerSec: Long): String =
    if (bytesPerSec >= 1024L * 1024L) "${"%.1f".format(bytesPerSec / (1024f * 1024f))} MB/s"
    else "${bytesPerSec / 1024L} KB/s"
