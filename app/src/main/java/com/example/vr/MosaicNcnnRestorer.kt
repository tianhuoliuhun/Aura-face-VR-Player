package com.example.vr

import android.content.Context
import android.util.Log
import java.io.Closeable
import java.nio.ByteBuffer

/**
 * 端侧轻量单帧马赛克修复器（LiteRestoreNetV2 base=24，256×256 NCNN Vulkan FP16）。
 *
 * 复用 `libmdx_ncnn.so` 与 [AudioGenderModels.MOSAIC_LITE_RESTORE] 按需下载权重：
 * - 零 `deform_conv2d` / `grid_sample` / `LayerNorm` 依赖
 * - 实测 SM8750 / Adreno 830 Vulkan FP16 ≈ 21.15ms / 47.3fps
 */
internal class MosaicNcnnRestorer private constructor(
    private var handle: Long,
    val isVulkanActive: Boolean,
    val inputSize: Int = INPUT_SIZE,
) : Closeable {

    /**
     * 对 `rgbaIn`（`inputSize × inputSize × 4` Direct ByteBuffer）原地或写入 `rgbaOut` 进行单帧修复。
     * 返回 `true` 表示推理成功。
     */
    fun restore(
        rgbaIn: ByteBuffer,
        rgbaOut: ByteBuffer,
        width: Int = inputSize,
        height: Int = inputSize,
    ): Boolean {
        val h = handle
        if (h == 0L) return false
        return nativeRestoreTripletRgba(h, rgbaIn, rgbaIn, rgbaIn, null, rgbaOut, width, height)
    }

    /**
     * **BasicVSRMobile 3 帧双向时序修复**（`[prev(3), curr(3), next(3), mask(1)]` -> `out(3)`）。
     * `maskGray` 为单通道 `width × height` Direct ByteBuffer（`255` = 马赛克区域，`0` = 原画透传）；
     * 传 `null` 表示整张 ROI 均启用修复。
     */
    fun restoreTriplet(
        prevRgba: ByteBuffer,
        currRgba: ByteBuffer,
        nextRgba: ByteBuffer,
        maskGray: ByteBuffer?,
        rgbaOut: ByteBuffer,
        width: Int = inputSize,
        height: Int = inputSize,
    ): Boolean {
        val h = handle
        if (h == 0L) return false
        return nativeRestoreTripletRgba(h, prevRgba, currRgba, nextRgba, maskGray, rgbaOut, width, height)
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            nativeRelease(h)
        }
    }

    companion object {
        private const val TAG = "MosaicNcnnRestorer"
        internal const val INPUT_SIZE = 256

        private val libLoaded: Boolean by lazy {
            try {
                System.loadLibrary("mdx_ncnn")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "libmdx_ncnn.so 加载失败: ${t.message}")
                false
            }
        }

        fun open(context: Context, useVulkan: Boolean = true): MosaicNcnnRestorer? {
            val files = AudioGenderModels.liteRestoreNcnnFiles(context) ?: return null
            return openFromFiles(
                paramPath = files.first.absolutePath,
                binPath = files.second.absolutePath,
                useVulkan = useVulkan,
                inputSize = INPUT_SIZE,
            )
        }

        fun openFromFiles(
            paramPath: String,
            binPath: String,
            useVulkan: Boolean = true,
            inputSize: Int = INPUT_SIZE,
        ): MosaicNcnnRestorer? {
            if (!libLoaded) return null
            val handle = try {
                nativeCreate(paramPath, binPath, useVulkan, inputSize)
            } catch (t: Throwable) {
                Log.w(TAG, "nativeCreate 异常: ${t.message}")
                0L
            }
            if (handle == 0L) return null
            val vk = runCatching { nativeIsVulkanActive(handle) }.getOrDefault(false)
            return MosaicNcnnRestorer(handle, vk, inputSize)
        }

        @JvmStatic
        private external fun nativeCreate(
            paramPath: String,
            binPath: String,
            useVulkan: Boolean,
            inputSize: Int,
        ): Long

        @JvmStatic
        private external fun nativeIsVulkanActive(handle: Long): Boolean

        @JvmStatic
        private external fun nativeRestoreRgba(
            handle: Long,
            rgbaIn: ByteBuffer,
            rgbaOut: ByteBuffer,
            width: Int,
            height: Int,
        ): Boolean

        @JvmStatic
        private external fun nativeRestoreTripletRgba(
            handle: Long,
            prevRgba: ByteBuffer,
            currRgba: ByteBuffer,
            nextRgba: ByteBuffer,
            maskGray: ByteBuffer?,
            rgbaOut: ByteBuffer,
            width: Int,
            height: Int,
        ): Boolean

        @JvmStatic
        private external fun nativeRelease(handle: Long)
    }
}
