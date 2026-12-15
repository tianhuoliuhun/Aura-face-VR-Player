package com.example.vr

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * 全新独立的 iOS 26 液态玻璃（Liquid Glass）视觉实现。
 *
 * 与仓库现有 `FrostedGlass` / `GlassBody` / `GlassUi` / `LiquidMergeOverlay` 完全隔离，
 * 不复用其中任何代码、状态或 Backdrop 采样管线：
 * - 通透光学玻璃基底：极低浊度双层纵深渐变，透出底层视频与色彩
 * - 凸透镜表面折射高光：顶部/左上弧形流光反射层
 * - 双色镜面棱边（Specular Rim）：左上高光白到右下主题色/银白棱边
 */
object Ios26LiquidGlassTheme {

    /**
     * iOS 26 液态玻璃面板修饰器：适用于控制条、设置面板、悬浮快捷卡片。
     */
    fun Modifier.ios26LiquidPanel(
        shape: Shape,
        accentColor: Color,
        surfaceTint: Color = Color(0xFF0A0F1A),
    ): Modifier = this
        .clip(shape)
        .drawWithContent {
            val outline = shape.createOutline(size, layoutDirection, this)
            // 1. 通透光学玻璃基体
            drawOutline(
                outline = outline,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.14f),
                        surfaceTint.copy(alpha = 0.36f),
                        surfaceTint.copy(alpha = 0.48f),
                    )
                )
            )
            // 2. 顶部曲面流光折射层（模拟凸面玻璃上缘受光）
            drawOutline(
                outline = outline,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.22f),
                        accentColor.copy(alpha = 0.08f),
                        Color.Transparent,
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width * 0.65f, size.height * 0.55f)
                )
            )
            drawContent()
            // 3. iOS 26 镜面高光棱边（左上亮白 -> 右下主题色微折射）
            drawOutline(
                outline = outline,
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.62f),
                        accentColor.copy(alpha = 0.34f),
                        Color.White.copy(alpha = 0.16f),
                        Color.White.copy(alpha = 0.38f),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height)
                ),
                style = Stroke(width = 1.25.dp.toPx())
            )
        }

    /**
     * iOS 26 液态玻璃球体修饰器：适用于各类圆形悬浮球。
     */
    fun Modifier.ios26LiquidOrb(
        accentColor: Color,
        isActive: Boolean = false,
        isPressed: Boolean = false,
    ): Modifier = this
        .graphicsLayer {
            val s = if (isPressed) 1.10f else 1f
            scaleX = s
            scaleY = s
        }
        .drawWithContent {
            val r = size.minDimension / 2f
            val center = Offset(size.width / 2f, size.height / 2f)

            // 1. 球体光学玻璃基底（激活态带主题色微光）
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        if (isActive) accentColor.copy(alpha = 0.28f) else Color.White.copy(alpha = 0.16f),
                        Color(0xFF0B1120).copy(alpha = 0.42f),
                        Color(0xFF070B14).copy(alpha = 0.58f),
                    ),
                    center = Offset(center.x - r * 0.22f, center.y - r * 0.22f),
                    radius = r * 1.25f
                ),
                radius = r,
                center = center
            )

            // 2. 顶部水滴高光月牙（模拟凸透镜曲面反光）
            val sheenRadius = r * 0.72f
            drawCircle(
                brush = Brush.verticalGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.34f),
                        Color.Transparent,
                    ),
                    startY = center.y - r * 0.88f,
                    endY = center.y + r * 0.05f
                ),
                radius = sheenRadius,
                center = Offset(center.x, center.y - r * 0.18f)
            )

            drawContent()

            // 3. 镜面外环高光（左上白亮 -> 右下主题折射）
            drawCircle(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color.White.copy(alpha = 0.75f),
                        accentColor.copy(alpha = if (isActive) 0.65f else 0.35f),
                        Color.White.copy(alpha = 0.22f),
                    ),
                    start = Offset.Zero,
                    end = Offset(size.width, size.height)
                ),
                radius = r - 0.75.dp.toPx(),
                center = center,
                style = Stroke(width = 1.4.dp.toPx())
            )
        }
}
