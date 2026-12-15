package com.example.vr

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioManager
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
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
 * 音量控制悬浮球：
 * - 单击：按 静音(0%) → 30% → 60% → 85% → 100% 循环切换媒体音量
 * - 长按：一键静音 / 恢复静音前音量
 * - 拖动：自由停靠并按比例记忆位置（[FloatingBallPositions.VOLUME]）
 */
@Composable
fun VolumeFloatingBall(
    maxX: Float,
    maxY: Float,
    accentColor: Color,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier,
    initialXRatio: Float = 1f,
    initialYRatio: Float = 0.26f,
    isLiquidGlass: Boolean = false,
    isIos26Glass: Boolean = false,
    glassModifier: Modifier = Modifier,
    prefs: SharedPreferences? = null,
    ballId: String = FloatingBallPositions.VOLUME,
    rememberPosition: Boolean = false,
) {
    val context = LocalContext.current
    val audioManager = remember(context) {
        context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }
    val maxVol = remember(audioManager) {
        (audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC) ?: 15).coerceAtLeast(1)
    }
    var currentVol by remember {
        mutableIntStateOf(audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: (maxVol / 2))
    }
    var preMuteVol by remember { mutableIntStateOf(currentVol.coerceAtLeast((maxVol * 0.5f).roundToInt().coerceAtLeast(1))) }

    val persistPosition = rememberPosition && prefs != null && ballId.isNotEmpty()
    var pressed by remember { mutableStateOf(false) }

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

    val pct = ((currentVol.toFloat() / maxVol.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
    val isMuted = currentVol <= 0
    val hudMuted = stringResource(R.string.volume_ball_muted)
    val hudFmt = stringResource(R.string.volume_ball_hud, pct)

    fun applyVolume(target: Int) {
        val clamped = target.coerceIn(0, maxVol)
        if (clamped > 0) preMuteVol = clamped
        audioManager?.setStreamVolume(AudioManager.STREAM_MUSIC, clamped, 0)
        currentVol = clamped
        val newPct = ((clamped.toFloat() / maxVol.toFloat()) * 100f).roundToInt().coerceIn(0, 100)
        onFeedback(if (clamped <= 0) hudMuted else context.getString(R.string.volume_ball_hud, newPct))
    }

    val icon = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp
    val iconTint = if (isMuted) Color.White.copy(alpha = 0.55f) else accentColor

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
                    Modifier.ios26LiquidOrb(accentColor = accentColor, isActive = !isMuted, isPressed = pressed)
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
                    val liveVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: currentVol
                    val livePct = ((liveVol.toFloat() / maxVol.toFloat()) * 100f).roundToInt()
                    val nextPct = when {
                        livePct <= 0 -> 30
                        livePct < 45 -> 60
                        livePct < 75 -> 85
                        livePct < 95 -> 100
                        else -> 0
                    }
                    val target = ((nextPct / 100f) * maxVol).roundToInt()
                    applyVolume(target)
                },
                onDoubleTap = {
                    val liveVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: currentVol
                    if (liveVol > 0) {
                        preMuteVol = liveVol
                        applyVolume(0)
                    } else {
                        applyVolume(preMuteVol.coerceAtLeast((maxVol * 0.5f).roundToInt().coerceAtLeast(1)))
                    }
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
            .testTag("volume_floating_ball"),
        contentAlignment = Alignment.Center
    ) {
        if (isIos26Glass) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center
            ) {
                Icon(icon, contentDescription = hudFmt, tint = iconTint, modifier = Modifier.size(18.dp))
                Text(
                    text = if (isMuted) "MUTE" else "$pct%",
                    color = Color.White.copy(alpha = 0.9f),
                    fontSize = 9.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 10.sp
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
                BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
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
                    Icon(icon, contentDescription = hudFmt, tint = iconTint, modifier = Modifier.size(18.dp))
                    Text(
                        text = if (isMuted) "MUTE" else "$pct%",
                        color = Color.White.copy(alpha = 0.9f),
                        fontSize = 9.sp,
                        fontWeight = FontWeight.SemiBold,
                        lineHeight = 10.sp
                    )
                }
            }
        }
    }
}
