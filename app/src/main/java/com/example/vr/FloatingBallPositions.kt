package com.example.vr

import android.content.SharedPreferences
import kotlin.math.hypot

/**
 * 悬浮球位置记忆、横竖屏自适应布局与防堆叠碰撞协调器。
 *
 * - 存 0~1 比例并按横屏（`land`）/ 竖屏（`port`）分桶存档（兼容旧版无后缀 key）
 * - 任意悬浮球初始化、横竖屏旋转或拖动松手时，通过 [resolveAndRegister] 自动避让其它可见悬浮球，
 *   确保任何情况下都不重叠/堆叠。
 */
object FloatingBallPositions {
    const val SPEED = "speed"
    const val SEEK_FWD = "seek_fwd"
    const val SEEK_BWD = "seek_bwd"
    const val MARKER = "marker"
    const val CLOCK = "clock"
    const val BATTERY = "battery"
    const val PLAY = "play"
    const val PERF = "perf"
    const val VOLUME = "volume"
    const val BEAUTY = "beauty"
    const val WATCH_TIME = "watch_time"

    private val activePixels = LinkedHashMap<String, Pair<Float, Float>>()

    private fun keyX(id: String) = "ball_pos_${id}_xr"
    private fun keyY(id: String) = "ball_pos_${id}_yr"
    private fun keyX(id: String, isLandscape: Boolean) =
        "ball_pos_${id}_${if (isLandscape) "land" else "port"}_xr"
    private fun keyY(id: String, isLandscape: Boolean) =
        "ball_pos_${id}_${if (isLandscape) "land" else "port"}_yr"

    fun hasSaved(prefs: SharedPreferences, id: String): Boolean =
        prefs.contains(keyX(id)) && prefs.contains(keyY(id))

    fun loadX(prefs: SharedPreferences, id: String, isLandscape: Boolean? = null): Float {
        if (isLandscape != null && prefs.contains(keyX(id, isLandscape))) {
            return prefs.getFloat(keyX(id, isLandscape), Float.NaN)
        }
        return prefs.getFloat(keyX(id), Float.NaN)
    }

    fun loadY(prefs: SharedPreferences, id: String, isLandscape: Boolean? = null): Float {
        if (isLandscape != null && prefs.contains(keyY(id, isLandscape))) {
            return prefs.getFloat(keyY(id, isLandscape), Float.NaN)
        }
        return prefs.getFloat(keyY(id), Float.NaN)
    }

    fun save(
        prefs: SharedPreferences,
        id: String,
        xRatio: Float,
        yRatio: Float,
        isLandscape: Boolean? = null,
    ) {
        val xr = xRatio.coerceIn(0f, 1f)
        val yr = yRatio.coerceIn(0f, 1f)
        prefs.edit().apply {
            if (isLandscape != null) {
                putFloat(keyX(id, isLandscape), xr)
                putFloat(keyY(id, isLandscape), yr)
            } else {
                putFloat(keyX(id), xr)
                putFloat(keyY(id), yr)
            }
        }.apply()
    }

    fun defaultRatio(
        id: String,
        isLandscape: Boolean,
        fallbackX: Float,
        fallbackY: Float,
    ): Pair<Float, Float> = if (isLandscape) {
        when (id) {
            CLOCK -> 0f to 0.14f
            PERF -> 0f to 0.38f
            MARKER -> 0f to 0.62f
            BEAUTY -> 0f to 0.84f
            BATTERY -> 1f to 0.14f
            VOLUME -> 1f to 0.38f
            PLAY -> 1f to 0.62f
            SPEED -> 1f to 0.84f
            SEEK_FWD -> 0.90f to 0.26f
            SEEK_BWD -> 0.90f to 0.54f
            WATCH_TIME -> 0.10f to 0.26f
            else -> fallbackX.coerceIn(0f, 1f) to fallbackY.coerceIn(0f, 1f)
        }
    } else {
        when (id) {
            CLOCK -> 0f to 0.12f
            PERF -> 0f to 0.27f
            MARKER -> 0f to 0.42f
            BEAUTY -> 0f to 0.57f
            WATCH_TIME -> 0f to 0.72f
            BATTERY -> 1f to 0.12f
            VOLUME -> 1f to 0.27f
            PLAY -> 1f to 0.42f
            SPEED -> 1f to 0.57f
            SEEK_FWD -> 1f to 0.72f
            SEEK_BWD -> 1f to 0.86f
            else -> fallbackX.coerceIn(0f, 1f) to fallbackY.coerceIn(0f, 1f)
        }
    }

    /**
     * 解析不与任何已注册悬浮球堆叠的位置（返回 0~1 比例）并登记到当前活跃表。
     */
    @Synchronized
    fun resolveAndRegister(
        id: String,
        desiredXRatio: Float,
        desiredYRatio: Float,
        maxX: Float,
        maxY: Float,
        ballPx: Float,
    ): Pair<Float, Float> {
        if (maxX <= 0f || maxY <= 0f) {
            return desiredXRatio.coerceIn(0f, 1f) to desiredYRatio.coerceIn(0f, 1f)
        }
        val minSep = (ballPx * 1.15f).coerceAtLeast(1f)
        val wantX = desiredXRatio.coerceIn(0f, 1f) * maxX
        val wantY = desiredYRatio.coerceIn(0f, 1f) * maxY

        fun isFree(px: Float, py: Float): Boolean {
            for ((otherId, pos) in activePixels) {
                if (otherId == id) continue
                if (hypot((px - pos.first).toDouble(), (py - pos.second).toDouble()) < minSep) {
                    return false
                }
            }
            return true
        }

        var bestX = wantX
        var bestY = wantY
        if (!isFree(wantX, wantY)) {
            var bestDist = Float.MAX_VALUE
            val step = minSep
            val inwardDir = if (wantX <= maxX * 0.5f) 1f else -1f
            for (ring in 1..8) {
                for (dyIdx in -ring..ring) {
                    for (dxIdx in 0..ring) {
                        for (dxSign in intArrayOf(1, -1)) {
                            if (dxIdx == 0 && dxSign == -1) continue
                            val cx = (wantX + dxIdx * dxSign * inwardDir * step).coerceIn(0f, maxX)
                            val cy = (wantY + dyIdx * step).coerceIn(0f, maxY)
                            if (isFree(cx, cy)) {
                                val d = hypot((cx - wantX).toDouble(), (cy - wantY).toDouble()).toFloat()
                                if (d < bestDist) {
                                    bestDist = d
                                    bestX = cx
                                    bestY = cy
                                }
                            }
                        }
                    }
                }
                if (bestDist < Float.MAX_VALUE) break
            }
        }

        activePixels[id] = bestX to bestY
        return (bestX / maxX).coerceIn(0f, 1f) to (bestY / maxY).coerceIn(0f, 1f)
    }

    @Synchronized
    fun unregister(id: String) {
        activePixels.remove(id)
    }

    /** 记忆模式关闭时清掉全部存档（含横竖屏与旧版 key） */
    fun clearAll(prefs: SharedPreferences) {
        prefs.edit().apply {
            listOf(SPEED, SEEK_FWD, SEEK_BWD, MARKER, CLOCK, BATTERY, PLAY, PERF, VOLUME, BEAUTY, WATCH_TIME).forEach { id ->
                remove(keyX(id))
                remove(keyY(id))
                remove(keyX(id, true))
                remove(keyY(id, true))
                remove(keyX(id, false))
                remove(keyY(id, false))
            }
        }.apply()
    }
}
