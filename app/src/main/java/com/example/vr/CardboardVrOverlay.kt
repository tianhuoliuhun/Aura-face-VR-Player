package com.example.vr

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CenterFocusStrong
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import kotlin.math.roundToInt

/**
 * Google Cardboard SDK 标准 UI 叠层（对应官方 `UiLayer`）：
 * 1. **屏幕正中竖直分界线**（隔离左右眼视口，防止串光）；
 * 2. **底部正中对齐标尺 `▲`**（`AlignmentMarker`：装入 VR 盒子时对准中隔板）；
 * 3. **左上角返回箭头**（退出分屏 VR）；
 * 4. **顶部正中齿轮按钮 `⚙`**（弹出 Cardboard 眼镜型号/瞳距/反畸变/归中配置弹窗）。
 */
@Composable
fun CardboardVrOverlay(
    isSplitScreenVR: Boolean,
    isCardboardDistortionEnabled: Boolean,
    onCardboardDistortionEnabledChange: (Boolean) -> Unit,
    videoCurvature: Float,
    onVideoCurvatureChange: (Float) -> Unit,
    vrIpdOffsetRatio: Float,
    onVrIpdOffsetRatioChange: (Float) -> Unit,
    vrCinemaScale: Float,
    onVrCinemaScaleChange: (Float) -> Unit,
    isEyesSwapped: Boolean,
    onEyesSwappedChange: (Boolean) -> Unit,
    isGazePointerEnabled: Boolean,
    onGazePointerEnabledChange: (Boolean) -> Unit,
    onRecenter: () -> Unit,
    onExitVR: () -> Unit,
    onKeepUiAlight: () -> Unit,
    accentColor: Color,
    modifier: Modifier = Modifier,
) {
    if (!isSplitScreenVR) return

    var showCardboardSettings by remember { mutableStateOf(false) }

    Box(modifier = modifier.fillMaxSize()) {
        // 1. 中心分界竖线 + 底部 Cardboard 对齐三角标记（始终可见，辅助手机入盒居中）
        Canvas(modifier = Modifier.fillMaxSize()) {
            val cx = size.width * 0.5f
            val h = size.height
            // 竖直中心分隔线
            drawLine(
                color = Color.White.copy(alpha = 0.42f),
                start = Offset(cx, 36.dp.toPx()),
                end = Offset(cx, h - 18.dp.toPx()),
                strokeWidth = 1.5.dp.toPx(),
            )
            // 底部正中 AlignmentMarker 三角形（对准盒子中隔板）
            val triW = 10.dp.toPx()
            val triH = 9.dp.toPx()
            val path = Path().apply {
                moveTo(cx, h - triH - 3.dp.toPx())
                lineTo(cx - triW * 0.5f, h - 3.dp.toPx())
                lineTo(cx + triW * 0.5f, h - 3.dp.toPx())
                close()
            }
            drawPath(path = path, color = Color.White.copy(alpha = 0.72f))
        }

        // 2. 左上角返回按钮（Google Cardboard SDK BackButton）
        IconButton(
            onClick = {
                onKeepUiAlight()
                onExitVR()
            },
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(start = 12.dp, top = 10.dp)
                .size(36.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.45f))
                .border(1.dp, Color.White.copy(alpha = 0.22f), CircleShape)
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.cd_exit_vr_split),
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.size(18.dp)
            )
        }

        // 3. 顶部正中齿轮按钮（Google Cardboard SDK SettingsButton）
        IconButton(
            onClick = {
                onKeepUiAlight()
                showCardboardSettings = true
            },
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 8.dp)
                .size(32.dp)
                .clip(CircleShape)
                .background(Color.Black.copy(alpha = 0.48f))
                .border(1.dp, Color.White.copy(alpha = 0.28f), CircleShape)
        ) {
            Icon(
                imageVector = Icons.Default.Settings,
                contentDescription = stringResource(R.string.cardboard_viewer_settings),
                tint = Color.White.copy(alpha = 0.92f),
                modifier = Modifier.size(17.dp)
            )
        }
    }

    if (showCardboardSettings) {
        AlertDialog(
            onDismissRequest = { showCardboardSettings = false },
            containerColor = Color(0xFC1A1920),
            title = {
                Text(
                    text = stringResource(R.string.cardboard_viewer_settings),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    // 开关：Cardboard 桶形反畸变
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(R.string.cardboard_anti_distortion), color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            Text(stringResource(R.string.cardboard_anti_distortion_desc), color = Color.White.copy(alpha = 0.55f), fontSize = 10.sp)
                        }
                        Switch(
                            checked = isCardboardDistortionEnabled,
                            onCheckedChange = { onCardboardDistortionEnabledChange(it); onKeepUiAlight() },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = accentColor)
                        )
                    }

                    // 镜片型号预设
                    if (isCardboardDistortionEnabled) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            listOf(
                                0.22f to R.string.vr_lens_preset_box,
                                0.35f to R.string.vr_lens_preset_v2,
                                0.45f to R.string.vr_lens_preset_v1,
                            ).forEach { (presetCurv, labelRes) ->
                                val selected = kotlin.math.abs(videoCurvature - presetCurv) < 0.03f
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (selected) accentColor.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.07f))
                                        .border(1.dp, if (selected) accentColor else Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                                        .clickable {
                                            onVideoCurvatureChange(presetCurv)
                                            onKeepUiAlight()
                                        }
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = stringResource(labelRes),
                                        color = if (selected) accentColor else Color.White.copy(alpha = 0.8f),
                                        fontSize = 10.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    // 瞳距预设（58 / 64 / 70mm）
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.vr_ipd_title), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
                            Text("${(64 + vrIpdOffsetRatio * 100f).roundToInt()}mm", color = accentColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(
                                -0.06f to R.string.vr_ipd_preset_narrow,
                                0.0f to R.string.vr_ipd_preset_standard,
                                0.06f to R.string.vr_ipd_preset_wide
                            ).forEach { (offset, labelRes) ->
                                val selected = kotlin.math.abs(vrIpdOffsetRatio - offset) < 0.02f
                                Box(
                                    modifier = Modifier
                                        .weight(1f)
                                        .clip(RoundedCornerShape(6.dp))
                                        .background(if (selected) accentColor.copy(alpha = 0.26f) else Color.White.copy(alpha = 0.07f))
                                        .border(1.dp, if (selected) accentColor else Color.White.copy(alpha = 0.14f), RoundedCornerShape(6.dp))
                                        .clickable {
                                            onVrIpdOffsetRatioChange(offset)
                                            onKeepUiAlight()
                                        }
                                        .padding(vertical = 6.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Text(
                                        text = stringResource(labelRes),
                                        color = if (selected) accentColor else Color.White.copy(alpha = 0.8f),
                                        fontSize = 10.sp,
                                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                                        maxLines = 1
                                    )
                                }
                            }
                        }
                    }

                    // 适眼巨幕缩放
                    Column {
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(stringResource(R.string.cardboard_cinema_scale), color = Color.White.copy(alpha = 0.7f), fontSize = 11.sp)
                            Text("${(vrCinemaScale * 100).toInt()}%", color = accentColor, fontSize = 11.sp, fontWeight = FontWeight.Bold)
                        }
                        Slider(
                            value = vrCinemaScale,
                            onValueChange = { onVrCinemaScaleChange(it); onKeepUiAlight() },
                            valueRange = 0.6f..1.0f,
                            colors = SliderDefaults.colors(thumbColor = accentColor, activeTrackColor = accentColor)
                        )
                    }

                    // 眼序对调 & 视线凝视开关
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.vr_swap_eyes), color = Color.White, fontSize = 11.sp)
                        Switch(
                            checked = isEyesSwapped,
                            onCheckedChange = { onEyesSwappedChange(it); onKeepUiAlight() },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = accentColor)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(stringResource(R.string.gaze_pointer_enabled), color = Color.White, fontSize = 11.sp)
                        Switch(
                            checked = isGazePointerEnabled,
                            onCheckedChange = { onGazePointerEnabledChange(it); onKeepUiAlight() },
                            colors = SwitchDefaults.colors(checkedThumbColor = Color.White, checkedTrackColor = accentColor)
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    onRecenter()
                    showCardboardSettings = false
                }) {
                    Icon(Icons.Default.CenterFocusStrong, contentDescription = null, tint = accentColor, modifier = Modifier.size(16.dp))
                    Text(" " + stringResource(R.string.gaze_recenter), color = accentColor)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCardboardSettings = false }) {
                    Text(stringResource(R.string.action_close), color = Color.White.copy(alpha = 0.75f))
                }
            }
        )
    }
}
