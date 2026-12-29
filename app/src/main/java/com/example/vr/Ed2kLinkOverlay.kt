package com.example.vr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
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
                        stringResource(R.string.ed2k_dialog_no_source)
                    },
                    color = if (primaryHttp != null) accentColor else Color.White.copy(alpha = 0.55f),
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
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
                    Text(stringResource(R.string.ed2k_action_open_external), color = accentColor)
                }
            }
        },
    )
}
