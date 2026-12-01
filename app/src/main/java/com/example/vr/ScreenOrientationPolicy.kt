package com.example.vr

import android.content.pm.ActivityInfo

/**
 * 播放器屏幕方向模式（五态循环）：
 * 锁定横屏1 -> 锁定横屏2（反向横屏）-> 锁定竖屏 -> 自动旋转 -> 锁定当前方向 -> 锁定横屏1。
 *
 * 持久化一律存 [id] 字符串，不存 ordinal，避免增删枚举错位。
 */
enum class ScreenOrientationMode(
    val id: String,
    val activityInfoOrientation: Int
) {
    LANDSCAPE("landscape", ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE),
    REVERSE_LANDSCAPE("reverse_landscape", ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE),
    PORTRAIT("portrait", ActivityInfo.SCREEN_ORIENTATION_PORTRAIT),
    AUTO("auto", ActivityInfo.SCREEN_ORIENTATION_FULL_USER),
    LOCKED("locked", ActivityInfo.SCREEN_ORIENTATION_LOCKED);

    fun next(): ScreenOrientationMode = when (this) {
        LANDSCAPE -> REVERSE_LANDSCAPE
        REVERSE_LANDSCAPE -> PORTRAIT
        PORTRAIT -> AUTO
        AUTO -> LOCKED
        LOCKED -> LANDSCAPE
    }

    companion object {
        fun fromId(id: String?): ScreenOrientationMode =
            entries.firstOrNull { it.id == id } ?: LANDSCAPE
    }
}

/**
 * 屏幕方向决策纯逻辑（供 Compose 侧与单元测试共用）：
 * 1. VR 分屏模式强制横屏（保证双目视口不倒置）；
 * 2. 平面模式（ProjectionMode.STANDARD）且未手动覆盖时，按媒体宽高比智能适配（竖屏片源自动竖屏）；
 * 3. targetSdk 37 大屏/折叠屏展开态（sw>=600dp）与多窗口分屏下友好退让为 UNSPECIFIED。
 */
object ScreenOrientationPolicy {

    fun resolveEffectiveMode(
        userMode: ScreenOrientationMode,
        isSplitScreenVR: Boolean,
        projectionMode: ProjectionMode,
        mediaWidth: Int,
        mediaHeight: Int,
        hasManualOverride: Boolean
    ): ScreenOrientationMode {
        if (isSplitScreenVR) return ScreenOrientationMode.LANDSCAPE
        if (!hasManualOverride &&
            userMode == ScreenOrientationMode.AUTO &&
            projectionMode == ProjectionMode.STANDARD &&
            mediaWidth > 0 &&
            mediaHeight > 0
        ) {
            return if (mediaHeight > mediaWidth) {
                ScreenOrientationMode.PORTRAIT
            } else {
                ScreenOrientationMode.LANDSCAPE
            }
        }
        return userMode
    }

    fun resolveRequestedOrientation(
        effectiveMode: ScreenOrientationMode,
        isInMultiWindow: Boolean,
        isLargeScreenSw600: Boolean
    ): Int {
        if (isInMultiWindow) return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        if (isLargeScreenSw600 && effectiveMode == ScreenOrientationMode.AUTO) {
            return ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
        return effectiveMode.activityInfoOrientation
    }
}
