package com.example.vr

import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import com.example.vr.Ios26LiquidGlassTheme.ios26LiquidOrb
import kotlin.math.roundToInt

/**
 * 美颜开关悬浮球：
 * - 单击：快速开启 / 关闭美颜磨皮（关闭时记住上次强度，再开自动恢复）
 * - 拖动：自由停靠并按比例记忆位置（[FloatingBallPositions.BEAUTY]）
 */
@Composable
fun BeautyFloatingBall(
    beautyLevel: Float,
    onBeautyLevelChange: (Float) -> Unit,
    maxX: Float,
    maxY: Float,
    accentColor: Color,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier,
    initialXRatio: Float = 0f,
    initialYRatio: Float = 0.62f,
    isLiquidGlass: Boolean = false,
    isIos26Glass: Boolean = false,
    glassModifier: Modifier = Modifier,
    prefs: SharedPreferences? = null,
    ballId: String = FloatingBallPositions.BEAUTY,
    rememberPosition: Boolean = false,
) {
    val persistPosition = rememberPosition && prefs != null && ballId.isNotEmpty()
    var pressed by remember { mutableStateOf(false) }
    var lastActiveLevel by remember { mutableFloatStateOf(if (beautyLevel > 0.01f) beautyLevel else 0.55f) }

    LaunchedEffect(beautyLevel) {
        if (beautyLevel > 0.01f) {
            lastActiveLevel = beautyLevel
        }
    }

    var xRatio by remember { mutableFloatStateOf(Float.NaN) }
    var yRatio by remember { mutableFloatStateOf(Float.NaN) }
    var lastLandscape by remember { mutableStateOf<Boolean?>(null) }
    val ballDp = 54.dp
    val ballPx = with(LocalDensity.current) { ballDp.toPx() }
    val isLandscape = maxX > maxY

    DisposableEffect(ballId) {
        onDispose { if (ballId.isNotEmpty()) FloatingBallPositions.unregister(ballId) }
    }

    LaunchedEffect(maxX, maxY) {
        if ((xRatio.isNaN() || lastLandscape != isLandscape) && maxX > 0f && maxY > 0f) {
            lastLandscape = isLandscape
            val sx = if (persistPosition) FloatingBallPositions.loadX(prefs!!, ballId, isLandscape) else Float.NaN
            val sy = if (persistPosition) FloatingBallPositions.loadY(prefs!!, ballId, isLandscape) else Float.NaN
            val (defX, defY) = FloatingBallPositions.defaultRatio(ballId, isLandscape, initialXRatio, initialYRatio)
            val wantX = if (!sx.isNaN() && !sy.isNaN()) sx else defX
            val wantY = if (!sx.isNaN() && !sy.isNaN()) sy else defY
            val (rx, ry) = FloatingBallPositions.resolveAndRegister(ballId, wantX, wantY, maxX, maxY, ballPx)
            xRatio = rx
            yRatio = ry
        }
    }

    val isBeautyOn = beautyLevel > 0.01f
    val hudOn = stringResource(R.string.beauty_ball_hud_on)
    val hudOff = stringResource(R.string.beauty_ball_hud_off)
    val shortLabel = stringResource(R.string.beauty_ball_short)
    val stateText = if (isBeautyOn) stringResource(R.string.subtitle_state_on) else stringResource(R.string.subtitle_state_off)

    val iconTint = if (isBeautyOn) accentColor else Color.White.copy(alpha = 0.55f)

    Box(
        modifier = modifier
            .offset {
                IntOffset(
                    x = InfoBallGeometry.pixel(xRatio, maxX).roundToInt(),
                    y = InfoBallGeometry.pixel(yRatio, maxY).roundToInt(),
                )
            }
            .size(ballDp)
            .then(
                if (isIos26Glass) {
                    Modifier.ios26LiquidOrb(accentColor = accentColor, isActive = isBeautyOn, isPressed = pressed)
                } else {
                    Modifier.liquidPressFx(isLiquidGlass) { pressed }
                }
            )
            .floatingBallGesture(
                maxX = maxX,
                maxY = maxY,
                offsetX = { InfoBallGeometry.pixel(xRatio, maxX) },
                offsetY = { InfoBallGeometry.pixel(yRatio, maxY) },
                onOffset = { nx, ny ->
                    xRatio = if (maxX > 0f) (nx / maxX).coerceIn(0f, 1f) else 0f
                    yRatio = if (maxY > 0f) (ny / maxY).coerceIn(0f, 1f) else 0f
                },
                onSingleTap = {
                    if (isBeautyOn) {
                        lastActiveLevel = beautyLevel
                        onBeautyLevelChange(0f)
                        onFeedback(hudOff)
                    } else {
                        val restore = lastActiveLevel.coerceIn(0.25f, 1f)
                        onBeautyLevelChange(restore)
                        onFeedback(hudOn)
                    }
                },
                onDoubleTap = {
                    val next = when {
                        beautyLevel < 0.30f -> 0.40f
                        beautyLevel < 0.55f -> 0.65f
                        beautyLevel < 0.80f -> 0.90f
                        else -> 0.35f
                    }
                    onBeautyLevelChange(next)
                    onFeedback(hudOn)
                },
                onPressed = { pressed = it },
                onDragEnd = {
                    if (maxX > 0f && maxY > 0f) {
                        val (rx, ry) = FloatingBallPositions.resolveAndRegister(ballId, xRatio, yRatio, maxX, maxY, ballPx)
                        xRatio = rx
                        yRatio = ry
                        if (persistPosition) {
                            FloatingBallPositions.save(prefs!!, ballId, xRatio, yRatio, isLandscape)
                        }
                    }
                }
            )
            .testTag("beauty_floating_ball"),
        contentAlignment = Alignment.Center
    ) {
        if (isIos26Glass) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(Icons.Default.AutoAwesome, contentDescription = shortLabel, tint = iconTint, modifier = Modifier.size(18.dp))
                Text(
                    text = "$shortLabel·$stateText",
                    color = if (isBeautyOn) Color.White else Color.White.copy(alpha = 0.65f),
                    fontSize = 8.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 9.sp
                )
            }
        } else {
            val useBorder = if (isLiquidGlass) {
                BorderStroke(
                    width = 1.dp,
                    brush = Brush.linearGradient(
                        colors = listOf(Color.White.copy(alpha = 0.40f), accentColor.copy(alpha = 0.25f))
                    )
                )
            } else {
                BorderStroke(1.dp, if (isBeautyOn) accentColor.copy(alpha = 0.55f) else Color.White.copy(alpha = 0.16f))
            }
            Surface(
                shape = CircleShape,
                color = if (isLiquidGlass) Color.Transparent else Color(0xCC161821),
                border = useBorder,
                shadowElevation = if (isLiquidGlass) 0.dp else 6.dp,
                modifier = Modifier
                    .size(ballDp)
                    .clip(CircleShape)
                    .then(if (isLiquidGlass) glassModifier else Modifier)
                    .then(
                        if (!isLiquidGlass) Modifier.background(Color(0xCC161821), CircleShape) else Modifier
                    )
                    .border(useBorder, CircleShape)
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center
                ) {
                    Icon(Icons.Default.AutoAwesome, contentDescription = shortLabel, tint = iconTint, modifier = Modifier.size(18.dp))
                    Text(
                        text = "$shortLabel·$stateText",
                        color = if (isBeautyOn) Color.White else Color.White.copy(alpha = 0.65f),
                        fontSize = 8.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 9.sp
                    )
                }
            }
        }
    }
}
