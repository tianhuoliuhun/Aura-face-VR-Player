package com.example.vr

import androidx.annotation.StringRes
import com.example.R
import kotlin.math.tanh

/**
 * VR180 双目 → 单目主观视角 + 3D 视差驱动源。
 *
 * ⚠️ 持久化一律使用 [id] 字符串，禁止使用 `ordinal`（增删枚举项会导致持久化错位）。
 */
enum class EyeShiftSource(val id: String, @StringRes val labelRes: Int) {
    /** 陀螺仪微晃驱动（默认推荐，零额外功耗） */
    GYRO("gyro", R.string.stereo_mono_source_gyro),

    /** 固定正中主观视角（uEyeShift = 0.5，适合基准验收） */
    FIXED_CENTER("fixed_center", R.string.stereo_mono_source_center),

    /** 手动/触控滑块直控（0.0 = 左眼 .. 1.0 = 右眼） */
    TOUCH("touch", R.string.stereo_mono_source_touch),

    /** 前摄人脸双眼中心 X 偏移（实验/高耗能，跟丢 500ms 自动回中） */
    FACE("face", R.string.stereo_mono_source_face);

    companion object {
        fun fromId(id: String?): EyeShiftSource = entries.find { it.id == id } ?: GYRO
    }
}

/**
 * VR180 单目主观 3D 视差精度档位。
 *
 * ⚠️ 持久化一律使用 [id] 字符串，禁止使用 `ordinal`。
 */
enum class ParallaxQuality(
    val id: String,
    @StringRes val labelRes: Int,
    val workSize: Int,
    val blockSize: Int,
    val maxDispX: Float,
    val updateIntervalFrames: Int,
) {
    /** 标准（省电）：256x256 工作纹理，32x32 视差场 */
    STANDARD(
        id = "standard",
        labelRes = R.string.stereo_mono_quality_standard,
        workSize = 256,
        blockSize = 8,
        maxDispX = 12.0f,
        updateIntervalFrames = 4,
    ),

    /** 高精（默认）：512x512 工作纹理，128x128 视差场（密度 16x） */
    HIGH(
        id = "high",
        labelRes = R.string.stereo_mono_quality_high,
        workSize = 512,
        blockSize = 4,
        maxDispX = 24.0f,
        updateIntervalFrames = 4,
    ),

    /** 极致（旗舰芯片）：640x640 工作纹理，160x160 视差场（密度 25x） */
    ULTRA(
        id = "ultra",
        labelRes = R.string.stereo_mono_quality_ultra,
        workSize = 640,
        blockSize = 4,
        maxDispX = 32.0f,
        updateIntervalFrames = 4,
    ),

    /** 超清（高负载）：512x512 工作纹理，256x256 视差场（密度 64x） */
    Q256(
        id = "q256",
        labelRes = R.string.stereo_mono_quality_256,
        workSize = 512,
        blockSize = 2,
        maxDispX = 32.0f,
        updateIntervalFrames = 4,
    ),

    /** 旗舰（极高负载）：1024x1024 工作纹理，512x512 视差场（密度 256x） */
    Q512(
        id = "q512",
        labelRes = R.string.stereo_mono_quality_512,
        workSize = 1024,
        blockSize = 2,
        maxDispX = 48.0f,
        updateIntervalFrames = 8,
    ),

    /** 极限（桌面/超旗舰实验）：2048x2048 工作纹理，1024x1024 视差场（密度 1024x） */
    Q1024(
        id = "q1024",
        labelRes = R.string.stereo_mono_quality_1024,
        workSize = 2048,
        blockSize = 2,
        maxDispX = 64.0f,
        updateIntervalFrames = 12,
    );

    companion object {
        fun fromId(id: String?): ParallaxQuality = entries.find { it.id == id } ?: HIGH
    }
}

/**
 * VR180 单目主观 3D 视差配置参数。
 */
data class StereoMonoParallaxConfig(
    val enabled: Boolean = false,
    val source: EyeShiftSource = EyeShiftSource.GYRO,
    val quality: ParallaxQuality = ParallaxQuality.HIGH,
    val strength: Float = 0.85f,
    /** 几何视差外推倍率（1.0 = 真实 6.4cm 瞳距；2.5~3.5 显著增强裸眼 3D 纵深感） */
    val parallaxGain: Float = DEFAULT_PARALLAX_GAIN,
    /** 调试模式：直接输出视差与置信度热力图（R=|dxLR|, G=trust, B=LRC误差） */
    val debugDisparityView: Boolean = false,
    /** 直线透视平视窗（Rectilinear）：消除 180° 广角球面弯曲，所有直线保持笔直 */
    val rectilinearMode: Boolean = true,
    /** 真 3D 网格 + 单眼 8K 贴图 + Orbit 轨道相机模式（Mimic 同款，0% 双影重影） */
    val scene3DMeshMode: Boolean = true,
    /** 3D 网格轨道相机预设视角 */
    val orbitPreset: StereoMonoOrbitPreset = StereoMonoOrbitPreset.FRONT,
    /** 手动轨道视角偏移（度） */
    val orbitYawOffsetDeg: Float = 0f,
    val orbitPitchOffsetDeg: Float = 0f,
    /** 手动相机位置偏移（米） */
    val orbitPosX: Float = 0f,
    val orbitPosY: Float = 0f,
    /** 手动相机前后距离偏移（负=靠近，正=拉远） */
    val orbitDistOffset: Float = 0f,
    val workSize: Int = quality.workSize,
    val blockSize: Int = quality.blockSize,
    val maxDispX: Float = quality.maxDispX,
    val updateIntervalFrames: Int = quality.updateIntervalFrames,
    val emaAlpha: Float = DEFAULT_EMA_ALPHA,
    val sadThreshold: Float = DEFAULT_SAD_THRESHOLD,
    val occlusionThresh: Float = DEFAULT_OCCLUSION_THRESH,
) {
    companion object {
        const val DEFAULT_WORK_SIZE = 512
        const val DEFAULT_BLOCK_SIZE = 4
        const val DEFAULT_MAX_DISP_X = 24.0f
        const val DEFAULT_PARALLAX_GAIN = 1.4f
        const val DEFAULT_UPDATE_INTERVAL_FRAMES = 4
        const val THROTTLED_UPDATE_INTERVAL_FRAMES = 8
        const val DEFAULT_EMA_ALPHA = 0.22f
        const val DEFAULT_SAD_THRESHOLD = 0.22f
        const val DEFAULT_OCCLUSION_THRESH = 0.08f
    }
}

/**
 * 单目主观 3D 视差纯数学与状态判定工具（无 GL 依赖，可直接单测）。
 */
object StereoMonoParallaxMath {

    /**
     * 仅在「视频激活 + 单屏（非 Cardboard 分屏） + VR180 + SBS + 开关开启」时激活。
     */
    fun isActiveFor(
        enabled: Boolean,
        projectionMode: ProjectionMode,
        stereoMode: StereoMode,
        isSplitScreenVR: Boolean,
        isVideoActive: Boolean,
    ): Boolean = enabled &&
        isVideoActive &&
        !isSplitScreenVR &&
        projectionMode == ProjectionMode.VR_180 &&
        stereoMode == StereoMode.SBS

    /**
     * 将陀螺仪相对倾斜角（度，通常取 ±12° 范围）通过平滑 tanh 曲线映射到 `uEyeShift ∈ [0, 1]`。
     */
    fun mapGyroToEyeShift(deltaDeg: Float, maxRangeDeg: Float = 12.0f): Float {
        if (!deltaDeg.isFinite() || maxRangeDeg <= 0f) return 0.5f
        val norm = (deltaDeg / maxRangeDeg).coerceIn(-2.0f, 2.0f)
        return (0.5f + 0.5f * tanh((norm * 1.4f).toDouble()).toFloat()).coerceIn(0f, 1f)
    }

    /**
     * 将前摄人脸双眼中心归一化 X 坐标映射到 `uEyeShift ∈ [0, 1]`。
     */
    fun mapFaceToEyeShift(
        faceCenterX: Float,
        baselineX: Float = 0.5f,
        sensitivity: Float = 2.5f,
    ): Float {
        if (!faceCenterX.isFinite()) return 0.5f
        return (0.5f + (faceCenterX - baselineX) * sensitivity).coerceIn(0f, 1f)
    }

    /**
     * 一阶低通平滑，消除视角切换或传感器微小抖动。
     */
    fun smoothEyeShift(current: Float, target: Float, alpha: Float = 0.15f): Float {
        val t = target.coerceIn(0f, 1f)
        val a = alpha.coerceIn(0f, 1f)
        return (current + (t - current) * a).coerceIn(0f, 1f)
    }
}
