package com.example.vr

import androidx.annotation.StringRes
import com.example.R

/**
 * 全场景 3D 网格渲染器的统一深度来源抽象。
 *
 * 为 Step 2 预留的插件接口：
 * - Step 1（当前）：传 `null` 或 [isExternal] = `false`，使用内置的 AD-Census + PatchMatch 视差场驱动；
 * - Step 2（后续）：实现本接口并挂载到 `VRGLRenderer.externalDepthProvider`（如端侧异步 LiteRT/QNN
 *   `Depth Anything V2 Small` 或离线 `depth.mp4`），渲染层零改动即可自动跳过内置立体匹配并切换为外部深度。
 *
 * 纹理约定：
 * - [getDepthTextureId] 返回的 `GL_TEXTURE_2D` 在 **R 通道** 存放归一化逆深度（`[0, 1]`，越大越近，无 mipmap，`GL_LINEAR`）。
 */
interface StereoMonoDepthProvider {
    /** true = 使用外部 AI / 离线深度纹理，跳过内置立体匹配计算 */
    val isExternal: Boolean

    /** 返回当前可用的 `GL_TEXTURE_2D` 深度纹理句柄（无效时返回 0 或 -1） */
    fun getDepthTextureId(): Int

    /** 每帧在 GL 线程回调，供外部推理管线从视频 OES 帧触发降采样/异步更新 */
    fun onNewFrame(videoTexId: Int, stMatrix: FloatArray, workSize: Int) {}

    /** 视差历史失效（切集 / seek / 上下文重建）时回调 */
    fun onReset() {}

    /** 释放外部 GL / NPU 资源 */
    fun release() {}
}

/**
 * 全场景真 3D 网格 Orbit 轨道相机预设视角（参考 Mimic 交互）。
 *
 * ⚠️ 持久化一律使用 [id] 字符串，禁止使用 `ordinal`。
 */
enum class StereoMonoOrbitPreset(
    val id: String,
    @StringRes val labelRes: Int,
    val yawDeg: Float,
    val pitchDeg: Float,
    val distance: Float,
    val fovDeg: Float,
) {
    FRONT("front", R.string.stereo_mono_orbit_front, 0f, 0f, 2.2f, 62f),
    LEFT_25("left_25", R.string.stereo_mono_orbit_left, -24f, 0f, 2.35f, 62f),
    RIGHT_25("right_25", R.string.stereo_mono_orbit_right, 24f, 0f, 2.35f, 62f),
    CLOSE_UP("close_up", R.string.stereo_mono_orbit_closeup, 0f, 2f, 1.45f, 46f);

    companion object {
        fun fromId(id: String?): StereoMonoOrbitPreset = entries.find { it.id == id } ?: FRONT
    }
}
