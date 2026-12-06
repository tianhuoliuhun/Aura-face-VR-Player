package com.example.vr
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.FileOpen
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Subtitles
import androidx.compose.material.icons.filled.TextFields
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import java.io.File
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


/**
 * v2.1.232：**字幕外观 + 布局/时间**的可复用面板。
 *
 * 原先这段只写在 `SubtitleSettingsPanel` 里（设置面板），主界面字幕悬浮窗完全没有 ——
 * 想调字号、颜色、描边、位置必须先进完整设置。现在抽出来，两处共用同一份代码，
 * 以后加选项也只需改这里。
 *
 * 展开状态是**受控参数**：设置面板传它持久化的 prefs 状态，悬浮窗传局部 remember。
 */
@Composable
fun SubtitleStyleSettings(
    subtitleFont: SubtitleFont,
    onFontChange: (SubtitleFont) -> Unit,
    fontSizeSp: Int,
    onFontSizeChange: (Int) -> Unit,
    fontWeightVal: Int,
    onFontWeightChange: (Int) -> Unit,
    isItalic: Boolean,
    onItalicChange: (Boolean) -> Unit,
    selectedColorOption: SubtitleColorOption,
    onColorOptionChange: (SubtitleColorOption) -> Unit,
    textAlpha: Float,
    onTextAlphaChange: (Float) -> Unit,
    selectedStrokeOption: SubtitleStrokeOption,
    onStrokeOptionChange: (SubtitleStrokeOption) -> Unit,
    selectedBgOption: SubtitleBgOption,
    onBgOptionChange: (SubtitleBgOption) -> Unit,
    offsetYRatio: Float,
    onOffsetYRatioChange: (Float) -> Unit,
    offsetXRatio: Float,
    onOffsetXRatioChange: (Float) -> Unit,
    delayMs: Long,
    onDelayMsChange: (Long) -> Unit,
    /**
     * v2.6.24：**直播延迟**（秒）—— 让直播播放位置主动落后实时边缘 N 秒。
     *
     * 与 [delayMs] 的区别（两个概念别混）：
     *  - [delayMs] 只是**显示层**偏移，画面/声音一帧不动；
     *  - 直播延迟是**播放层**：EXO 维持在「实时边缘 - N 秒」，用这 N 秒给字幕生成
     *    （ASR/翻译）留出时间，属于"牺牲实时性换字幕可用"。
     */
    liveDelaySec: Int = 0,
    onLiveDelaySecChange: (Int) -> Unit = {},
    /** 当前是否直播：非直播时滑块置灰（延迟对点播无意义） */
    isLiveStream: Boolean = false,
    textAlign: SubtitleAlignOption,
    onTextAlignChange: (SubtitleAlignOption) -> Unit,
    maxLines: Int,
    onMaxLinesChange: (Int) -> Unit,
    vrIpdOffsetRatio: Float,
    onVrIpdOffsetRatioChange: (Float) -> Unit,
    accentColor: Color,
    accentOnColor: Color,
    /** 每次交互都回调（用于「延长 UI 显示时间」等） */
    onUserActivity: () -> Unit,
    styleExpanded: Boolean,
    onStyleExpandedChange: (Boolean) -> Unit,
    layoutExpanded: Boolean,
    onLayoutExpandedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SubtitleSection(
            id = "style",
            title = stringResource(R.string.subtitle_section_style),
            icon = Icons.Default.TextFields,
            accentColor = accentColor,
            expanded = styleExpanded,
            onToggle = { onStyleExpandedChange(!styleExpanded) },
            summary = "${fontSizeSp}sp"
        ) {
        // Realtime Preview Panel
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color.Black.copy(alpha = 0.6f))
                .border(1.dp, accentColor.copy(alpha = 0.4f), RoundedCornerShape(8.dp))
                .padding(10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = stringResource(R.string.subtitle_preview_header),
                color = Color.White.copy(alpha = 0.4f),
                fontSize = 10.sp,
                modifier = Modifier.padding(bottom = 6.dp)
            )

            val sampleFontFamily = SubtitleFontHelper.getFontFamily(subtitleFont, fontWeightVal, isItalic)
            SubtitledText(
                text = stringResource(R.string.subtitle_preview_sample),
                fontFamily = sampleFontFamily,
                fontSizeSp = (fontSizeSp * 0.75f).toInt().coerceAtLeast(12),
                fontWeightVal = fontWeightVal,
                isItalic = isItalic,
                textColor = selectedColorOption.color,
                textAlpha = textAlpha,
                strokeColor = selectedStrokeOption.strokeColor,
                strokeWidthDp = selectedStrokeOption.widthDp,
                backgroundColor = selectedBgOption.bgColor,
                backgroundAlpha = selectedBgOption.alpha,
                textAlign = textAlign.textAlign
            )
        }

        // 1. Font Selection（系统字体零体积 + 特殊字体按需下载）
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            val fontCtx = LocalContext.current
            val fontDownloadVer = SubtitleFontManager.downloadVersion
            Text(stringResource(R.string.subtitle_font), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
            val fontChunked = SubtitleFont.values().toList().chunked(4)
            for (rowOptions in fontChunked) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    for (fOpt in rowOptions) {
                        val isSel = subtitleFont == fOpt
                        val isReady = remember(fOpt, fontDownloadVer) {
                            SubtitleFontManager.isFontReady(fontCtx, fOpt)
                        }
                        val isThisDownloading = SubtitleFontManager.isDownloading &&
                            SubtitleFontManager.downloadingFontId == fOpt.id
                        val baseLabel = stringResource(fOpt.labelRes)
                        val chipText = when {
                            isThisDownloading -> "$baseLabel ${(SubtitleFontManager.downloadProgress * 100).toInt()}%"
                            fOpt.isDownloadable && !isReady -> "$baseLabel · ${fOpt.sizeMb}MB"
                            fOpt.isDownloadable && isReady -> "$baseLabel ✓"
                            else -> baseLabel
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(28.dp)
                                .clip(RoundedCornerShape(6.dp))
                                .background(if (isSel) accentColor else Color.White.copy(alpha = 0.05f))
                                .clickable {
                                    onFontChange(fOpt)
                                    if (fOpt.isDownloadable && !isReady) {
                                        SubtitleFontManager.startDownload(fontCtx, fOpt)
                                    }
                                    onUserActivity()
                                }
                                .padding(horizontal = 4.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = chipText,
                                color = if (isSel) accentOnColor else Color.White,
                                fontSize = 9.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    repeat(4 - rowOptions.size) {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
            if (SubtitleFontManager.isDownloading) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    LinearProgressIndicator(
                        progress = { SubtitleFontManager.downloadProgress },
                        modifier = Modifier.weight(1f).height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = accentColor,
                        trackColor = Color.White.copy(alpha = 0.12f)
                    )
                    Text(
                        text = stringResource(R.string.action_cancel),
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 9.sp,
                        modifier = Modifier.clickable { SubtitleFontManager.cancelDownload() }
                    )
                }
            } else if (!SubtitleFontManager.downloadError.isNullOrEmpty()) {
                Text(
                    text = SubtitleFontManager.downloadError!!,
                    color = Color(0xFFFF6E6E),
                    fontSize = 9.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }

        // 2. VF Font Weight & Italic
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(stringResource(R.string.subtitle_font_weight, fontWeightVal), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                    Text(
                        text = when (fontWeightVal) {
                            in 100..200 -> stringResource(R.string.font_weight_thin)
                            in 201..350 -> stringResource(R.string.font_weight_light)
                            in 351..450 -> stringResource(R.string.font_weight_regular)
                            in 451..650 -> stringResource(R.string.font_weight_medium)
                            in 651..800 -> stringResource(R.string.font_weight_bold)
                            else -> stringResource(R.string.font_weight_black)
                        },
                        color = accentColor,
                        fontSize = 10.sp
                    )
                }
                Slider(
                    value = fontWeightVal.toFloat(),
                    onValueChange = {
                        onFontWeightChange(it.roundToInt())
                        onUserActivity()
                    },
                    valueRange = 100f..900f,
                    steps = 7,
                    colors = SliderDefaults.colors(
                        thumbColor = accentColor,
                        activeTrackColor = accentColor
                    ),
                    modifier = Modifier.height(20.dp)
                )
            }

            Box(
                modifier = Modifier
                    .height(28.dp)
                    .clip(RoundedCornerShape(6.dp))
                    .background(if (isItalic) accentColor else Color.White.copy(alpha = 0.08f))
                    .clickable {
                        onItalicChange(!isItalic)
                        onUserActivity()
                    }
                    .padding(horizontal = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = if (isItalic) stringResource(R.string.italic_on) else stringResource(R.string.italic_off),
                    color = if (isItalic) accentOnColor else Color.White,
                    fontSize = 10.sp
                )
            }
        }

        // 2b. 字号（无级连续调节）——v2.0.144：从「布局与时间」移到字重正下方，就近调节
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    stringResource(R.string.subtitle_font_size, fontSizeSp),
                    color = Color.White.copy(alpha = 0.6f),
                    fontSize = 10.sp
                )
            }
            Slider(
                value = fontSizeSp.toFloat(),
                onValueChange = {
                    onFontSizeChange(it.roundToInt())
                    onUserActivity()
                },
                valueRange = 12f..40f,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor
                ),
                modifier = Modifier.height(20.dp)
            )
        }

        // 3. Text Color & Alpha
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.subtitle_color), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                Text(stringResource(R.string.subtitle_text_alpha, (textAlpha * 100).roundToInt()), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                for (colorOpt in SubtitleColorOption.values()) {
                    val isSel = selectedColorOption == colorOpt
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(26.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(colorOpt.color)
                            .border(
                                width = if (isSel) 2.dp else 1.dp,
                                color = if (isSel) accentColor else Color.Gray.copy(alpha = 0.4f),
                                shape = RoundedCornerShape(6.dp)
                            )
                            .clickable {
                                onColorOptionChange(colorOpt)
                                onUserActivity()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isSel) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                tint = if (colorOpt.color == Color.White || colorOpt.color == Color(0xFFFFEB3B)) Color.Black else Color.White,
                                modifier = Modifier.height(14.dp)
                            )
                        }
                    }
                }
            }

            Slider(
                value = textAlpha,
                onValueChange = {
                    onTextAlphaChange(it)
                    onUserActivity()
                },
                valueRange = 0.2f..1.0f,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor
                ),
                modifier = Modifier.height(20.dp)
            )
        }

        // 4. Stroke / Outline & Background Options
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            // Stroke selector
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.subtitle_stroke), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                val strokeList = SubtitleStrokeOption.values()
                for (sOpt in strokeList.take(3)) {
                    val isSel = selectedStrokeOption == sOpt
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (isSel) accentColor else Color.White.copy(alpha = 0.05f))
                            .clickable {
                                onStrokeOptionChange(sOpt)
                                onUserActivity()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(sOpt.labelRes),
                            color = if (isSel) accentOnColor else Color.White,
                            fontSize = 10.sp
                        )
                    }
                }
            }

            // Stroke selector part 2
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.subtitle_stroke_advanced), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                val strokeList = SubtitleStrokeOption.values()
                for (sOpt in strokeList.drop(3)) {
                    val isSel = selectedStrokeOption == sOpt
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (isSel) accentColor else Color.White.copy(alpha = 0.05f))
                            .clickable {
                                onStrokeOptionChange(sOpt)
                                onUserActivity()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(sOpt.labelRes),
                            color = if (isSel) accentOnColor else Color.White,
                            fontSize = 10.sp
                        )
                    }
                }
            }

            // Background selector
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.subtitle_background), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                for (bgOpt in SubtitleBgOption.values().take(3)) {
                    val isSel = selectedBgOption == bgOpt
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(24.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(if (isSel) accentColor else Color.White.copy(alpha = 0.05f))
                            .clickable {
                                onBgOptionChange(bgOpt)
                                onUserActivity()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = stringResource(bgOpt.labelRes),
                            color = if (isSel) accentOnColor else Color.White,
                            fontSize = 10.sp
                        )
                    }
                }
            }
        }

        // ===== Section: 布局与时间 =====
        } // end section 显示样式
        SubtitleSection(
            id = "layout",
            title = stringResource(R.string.subtitle_section_layout),
            icon = Icons.Default.Tune,
            accentColor = accentColor,
            expanded = layoutExpanded,
            onToggle = { onLayoutExpandedChange(!layoutExpanded) },
            summary = "${delayMs} ms"
        ) {
        // 5. Alignment（字号已上移到「显示样式」区、字重正下方）
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.subtitle_max_lines), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    for (n in listOf(1, 2, 3)) {
                        val isSel = maxLines == n
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(26.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (isSel) accentColor else Color.White.copy(alpha = 0.05f))
                                .clickable {
                                    onMaxLinesChange(n)
                                    onUserActivity()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(R.string.subtitle_n_lines, n),
                                color = if (isSel) accentOnColor else Color.White,
                                fontSize = 10.sp,
                                fontWeight = if (isSel) FontWeight.Bold else FontWeight.Normal
                            )
                        }
                    }
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(stringResource(R.string.subtitle_align), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    for (alignOpt in SubtitleAlignOption.values()) {
                        val isSel = textAlign == alignOpt
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(26.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(if (isSel) accentColor else Color.White.copy(alpha = 0.05f))
                                .clickable {
                                    onTextAlignChange(alignOpt)
                                    onUserActivity()
                                },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = stringResource(alignOpt.labelRes),
                                color = if (isSel) accentOnColor else Color.White,
                                fontSize = 10.sp
                            )
                        }
                    }
                }
            }
        }

        // 6. Subtitle Movable Position (可移动字幕 Y & X Offset)
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.subtitle_offset_y, (offsetYRatio * 100).roundToInt()), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(stringResource(R.string.align_bottom), color = accentColor, fontSize = 10.sp, modifier = Modifier.clickable { onOffsetYRatioChange(0.12f); onUserActivity() })
                    Text(stringResource(R.string.align_center), color = accentColor, fontSize = 10.sp, modifier = Modifier.clickable { onOffsetYRatioChange(0.50f); onUserActivity() })
                    Text(stringResource(R.string.align_top), color = accentColor, fontSize = 10.sp, modifier = Modifier.clickable { onOffsetYRatioChange(0.82f); onUserActivity() })
                }
            }
            Slider(
                value = offsetYRatio,
                onValueChange = {
                    onOffsetYRatioChange(it)
                    onUserActivity()
                },
                valueRange = 0.02f..0.90f,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor
                ),
                modifier = Modifier.height(20.dp)
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.subtitle_offset_x, (offsetXRatio * 100).roundToInt()), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                Text(stringResource(R.string.align_center), color = accentColor, fontSize = 10.sp, modifier = Modifier.clickable { onOffsetXRatioChange(0.0f); onUserActivity() })
            }
            Slider(
                value = offsetXRatio,
                onValueChange = {
                    onOffsetXRatioChange(it)
                    onUserActivity()
                },
                valueRange = -0.4f..0.4f,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor
                ),
                modifier = Modifier.height(20.dp)
            )
        }

        // 7. Subtitle Delay Compensation in range ±30s (字幕延迟补偿 ±30s)
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .background(Color.White.copy(alpha = 0.04f))
                .padding(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.subtitle_delay),
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )

                val delaySec = delayMs / 1000.0f
                val delayText = when {
                    delayMs > 0 -> "+%.1fs".format(delaySec)
                    delayMs < 0 -> "%.1fs".format(delaySec)
                    else -> "0.0s"
                }
                Text(
                    text = delayText,
                    color = if (delayMs != 0L) accentColor else Color.White.copy(alpha = 0.5f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }

            // Quick Step Adjustment Buttons
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                listOf(-5000L to "-5s", -1000L to "-1s", -500L to "-0.5s", -100L to "-0.1s").forEach { (step, label) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(26.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable {
                                onDelayMsChange((delayMs + step).coerceIn(-30000L, 30000L))
                                onUserActivity()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, color = Color.White, fontSize = 10.sp)
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1.2f)
                        .height(26.dp)
                        .clip(RoundedCornerShape(4.dp))
                        .background(accentColor)
                        .clickable {
                            onDelayMsChange(0L)
                            onUserActivity()
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Text("0s", color = accentOnColor, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                }

                listOf(100L to "+0.1s", 500L to "+0.5s", 1000L to "+1s", 5000L to "+5s").forEach { (step, label) ->
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(26.dp)
                            .clip(RoundedCornerShape(4.dp))
                            .background(Color.White.copy(alpha = 0.08f))
                            .clickable {
                                onDelayMsChange((delayMs + step).coerceIn(-30000L, 30000L))
                                onUserActivity()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(label, color = Color.White, fontSize = 10.sp)
                    }
                }
            }

            // Coarse Delay Slider ±30s
            Slider(
                value = delayMs.toFloat(),
                onValueChange = {
                    onDelayMsChange(it.toLong().coerceIn(-30000L, 30000L))
                    onUserActivity()
                },
                valueRange = -30000f..30000f,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor
                ),
                modifier = Modifier.height(20.dp)
            )
        }

        // 7b. v2.6.24：**直播延迟** —— 让播放主动落后实时边缘 N 秒，给字幕生成留时间。
        //     与上面的「字幕延迟」是两个概念：那个只挪显示、这个真的让画面晚 N 秒。
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = stringResource(R.string.subtitle_live_delay),
                    color = Color.White.copy(alpha = 0.7f),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = if (liveDelaySec <= 0) {
                        stringResource(R.string.subtitle_live_delay_off)
                    } else {
                        stringResource(R.string.subtitle_live_delay_value, liveDelaySec)
                    },
                    color = if (liveDelaySec > 0) accentColor else Color.White.copy(alpha = 0.5f),
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold
                )
            }
            Slider(
                value = liveDelaySec.toFloat(),
                onValueChange = {
                    onLiveDelaySecChange(it.roundToInt().coerceIn(0, 60))
                    onUserActivity()
                },
                valueRange = 0f..60f,
                steps = 59,          // 0~60，1 秒一档
                enabled = isLiveStream,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor,
                    disabledThumbColor = Color.White.copy(alpha = 0.3f),
                    disabledActiveTrackColor = Color.White.copy(alpha = 0.2f),
                    disabledInactiveTrackColor = Color.White.copy(alpha = 0.12f)
                ),
                modifier = Modifier.height(20.dp)
            )
            Text(
                text = stringResource(R.string.subtitle_live_delay_hint),
                color = Color.White.copy(alpha = 0.45f),
                fontSize = 9.sp
            )
        }

        // 8. VR Mode Dual-Eye IPD Fine Tuning
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(stringResource(R.string.subtitle_ipd), color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
                Text("${(vrIpdOffsetRatio * 100).roundToInt()}%", color = Color.White.copy(alpha = 0.6f), fontSize = 10.sp)
            }
            Slider(
                value = vrIpdOffsetRatio,
                onValueChange = {
                    onVrIpdOffsetRatioChange(it)
                    onUserActivity()
                },
                valueRange = -0.1f..0.1f,
                colors = SliderDefaults.colors(
                    thumbColor = accentColor,
                    activeTrackColor = accentColor
                ),
                modifier = Modifier.height(20.dp)
            )
        }
        } // end section 布局与时间
    }
}
