package com.example.vr

import android.content.Context
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

/**
 * Telegram `TinyASR`（INT4 · 30–38MB · 零依赖 Rust Native）按需下载、断点续传与激活切换卡片。
 *
 * - 点击未下载包：走 GitHub Release 首选源下载（支持断点续传、取消、实时 MB/s）。
 * - 点击已就绪包：直接切换激活/停用为当前实时字幕 ASR 引擎（停用则回落 `sherpa-onnx`）。
 * - 点击已就绪包右侧 `×`：删除模型文件释放空间。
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
    var activePackId by remember(refreshTick) { mutableStateOf(TinyAsrModels.activePackId(context)) }
    val readyCount = remember(refreshTick) { TinyAsrModels.ALL.count { TinyAsrModels.isReady(context, it) } }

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
                text = "TinyASR · INT4 极速多语种（GPL-3.0）",
                color = Color.White.copy(alpha = 0.9f),
                fontSize = if (compact) 10.sp else 11.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                text = when {
                    !TinyAsrNative.isAvailable -> "不可用"
                    activePackId != null -> "已启用 · $readyCount/${TinyAsrModels.ALL.size}"
                    else -> "已就绪 $readyCount/${TinyAsrModels.ALL.size}"
                },
                color = if (activePackId != null) accentColor else Color.White.copy(alpha = 0.55f),
                fontSize = 9.sp,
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
                    text = "取消",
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

        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            TinyAsrModels.ALL.forEach { pack ->
                val isReady = remember(refreshTick, pack.id) { TinyAsrModels.isReady(context, pack) }
                val isActive = isReady && activePackId == pack.id
                val isBusy = downloadingId == pack.id
                val shortLabel = when (pack.id) {
                    TinyAsrModels.ZH.id -> "中文"
                    TinyAsrModels.JA.id -> "日语"
                    TinyAsrModels.YUE.id -> "粤语"
                    TinyAsrModels.EN_ES_IT_PT.id -> "英/西/意/葡"
                    TinyAsrModels.EN_RU_UK.id -> "俄/乌"
                    TinyAsrModels.FR_DE.id -> "法/德"
                    TinyAsrModels.KO.id -> "韩语"
                    else -> pack.langCode
                }
                val badge = when {
                    isBusy -> "$progress%"
                    isActive -> "启用中"
                    isReady -> "点击启用"
                    else -> "${pack.approxMb}M"
                }
                Row(
                    modifier = Modifier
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
                                val next = if (isActive) null else pack.id
                                TinyAsrModels.setActivePackId(context, next)
                                refreshTick++
                                Toast.makeText(
                                    context,
                                    if (next != null) "已启用 ${pack.displayName}（下次生成字幕生效）"
                                    else "已切回 Sherpa-ONNX 字幕引擎",
                                    Toast.LENGTH_SHORT
                                ).show()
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
                                refreshTick++
                                Toast.makeText(
                                    context,
                                    if (ok) "${pack.displayName} 下载完成，再次点击即可启用"
                                    else "TinyASR 下载已取消或失败（支持断点续传）",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = "$shortLabel · $badge",
                        color = when {
                            isActive -> accentOnColor
                            isReady -> accentColor
                            else -> Color.White.copy(alpha = 0.85f)
                        },
                        fontSize = 9.sp,
                        fontWeight = if (isReady) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
