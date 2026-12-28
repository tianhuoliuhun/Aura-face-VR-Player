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
 * Telegram `TinyASR`（INT4 · 30–38MB · 零依赖 Rust Native）按需下载与管理卡片。
 *
 * 与现有 `sherpa-onnx` 并存，不覆盖用户默认模型选择；下载完成后可由 [TinyAsrSegmentRecognizer.create]
 * 直接接入 [RealtimeSubtitleEngine]。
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
    var refreshTick by remember { mutableIntStateOf(0) }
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
                text = if (TinyAsrNative.isAvailable) "已就绪 $readyCount/${TinyAsrModels.ALL.size}" else "不可用",
                color = if (readyCount > 0) accentColor else Color.White.copy(alpha = 0.45f),
                fontSize = 9.sp,
            )
        }

        if (downloadingId != null) {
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
                    isReady -> "✓"
                    else -> "${pack.approxMb}M"
                }
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(6.dp))
                        .background(
                            if (isReady) accentColor.copy(alpha = 0.22f)
                            else Color.White.copy(alpha = 0.08f)
                        )
                        .border(
                            1.dp,
                            if (isReady) accentColor else Color.White.copy(alpha = 0.12f),
                            RoundedCornerShape(6.dp)
                        )
                        .clickable(enabled = downloadingId == null && TinyAsrNative.isAvailable) {
                            onUserInteraction()
                            if (isReady) {
                                Toast.makeText(
                                    context,
                                    "${pack.displayName} 已就绪（${pack.approxMb}MB）",
                                    Toast.LENGTH_SHORT
                                ).show()
                                return@clickable
                            }
                            downloadingId = pack.id
                            progress = 0
                            scope.launch {
                                val ok = TinyAsrModels.ensurePack(context, pack) { p -> progress = p }
                                downloadingId = null
                                refreshTick++
                                Toast.makeText(
                                    context,
                                    if (ok) "${pack.displayName} 下载完成" else "TinyASR 下载失败，请检查网络",
                                    Toast.LENGTH_SHORT
                                ).show()
                            }
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = "$shortLabel · $badge",
                        color = if (isReady) accentColor else Color.White.copy(alpha = 0.85f),
                        fontSize = 9.sp,
                        fontWeight = if (isReady) FontWeight.Bold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
