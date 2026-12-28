package com.example.vr

import java.nio.ByteBuffer
import kotlin.math.max
import kotlin.math.min

/**
 * 端侧马赛克检测 → 裁剪 → 轻量单帧修复（`YOLO11n-seg 640` + `LiteRestoreNetV2 256`）的纯数学与调度辅助。
 *
 * - 将归一化检测框 `[u0, v0, u1, v1]` 扩展为带上下文边距的正方形 ROI（钳制在 `[0, 1]`）。
 * - 供后续 GLSL 羽化贴回 Pass 直接消费，零 Android/GL 强耦合，便于单测验证。
 */
internal object MosaicRestorePipeline {
    data class SquareRoi(
        val x0: Float,
        val y0: Float,
        val x1: Float,
        val y1: Float,
    ) {
        val width: Float get() = x1 - x0
        val height: Float get() = y1 - y0
    }

    /**
     * 将归一化矩形 `[x0, y0, x1, y1]` 外扩 `padRatio` 并尽量整理为正方形 ROI。
     */
    fun computeSquareRoi(
        rect: FloatArray,
        padRatio: Float = 0.18f,
        minSize: Float = 0.08f,
    ): SquareRoi? {
        if (rect.size < 4) return null
        val rx0 = rect[0].coerceIn(0f, 1f)
        val ry0 = rect[1].coerceIn(0f, 1f)
        val rx1 = rect[2].coerceIn(0f, 1f)
        val ry1 = rect[3].coerceIn(0f, 1f)
        if (rx1 <= rx0 || ry1 <= ry0) return null

        val cx = (rx0 + rx1) * 0.5f
        val cy = (ry0 + ry1) * 0.5f
        val baseSide = max(rx1 - rx0, ry1 - ry0) * (1f + padRatio * 2f)
        val side = min(1f, max(minSize, baseSide))
        val half = side * 0.5f

        var x0 = cx - half
        var x1 = cx + half
        var y0 = cy - half
        var y1 = cy + half

        if (x0 < 0f) { x1 = min(1f, x1 - x0); x0 = 0f }
        if (x1 > 1f) { x0 = max(0f, x0 - (x1 - 1f)); x1 = 1f }
        if (y0 < 0f) { y1 = min(1f, y1 - y0); y0 = 0f }
        if (y1 > 1f) { y0 = max(0f, y0 - (y1 - 1f)); y1 = 1f }

        return if (x1 > x0 && y1 > y0) SquareRoi(x0, y0, x1, y1) else null
    }

    /**
     * 使用双模型执行单帧检测后的 256×256 裁剪修复（`rgbaIn` / `rgbaOut` 均为 `256×256×4` Direct ByteBuffer）。
     */
    fun restorePatch(
        restorer: MosaicNcnnRestorer,
        rgbaIn: ByteBuffer,
        rgbaOut: ByteBuffer,
        size: Int = MosaicNcnnRestorer.INPUT_SIZE,
    ): Boolean = restorer.restore(rgbaIn, rgbaOut, size, size)
}
