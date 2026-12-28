package com.example.vr

import android.content.Context
import android.content.res.AssetManager
import android.util.Log
import java.io.Closeable
import java.nio.ByteBuffer

/**
 * NCNN + Vulkan 马赛克区域检测器（支持「动漫 MIT 内置」与「真人 Lada 按需下载」双权重）。
 */
internal class MosaicNcnnDetector private constructor(
    private var handle: Long,
    val isVulkanActive: Boolean,
    val defaultConf: Float,
    val inputSize: Int = INPUT_SIZE,
) : Closeable {

    fun detect(
        rgbaBuffer: ByteBuffer,
        width: Int = INPUT_SIZE,
        height: Int = INPUT_SIZE,
        confThresh: Float = defaultConf,
    ): FloatArray? {
        val h = handle
        if (h == 0L) return null
        return nativeDetect(h, rgbaBuffer, width, height, confThresh)
    }

    /** Returns `[avgTotalMs, minMs, maxMs, usedVulkan, outW, outH, avgDecodeMs]` */
    fun benchmark(warmup: Int = 5, runs: Int = 20): FloatArray? {
        val h = handle
        if (h == 0L) return null
        return nativeBenchmark(h, warmup, runs)
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            nativeRelease(h)
        }
    }

    companion object {
        private const val TAG = "MosaicNcnnDetector"
        internal const val INPUT_SIZE = 320
        internal const val INPUT_SIZE_640 = 640
        internal const val MODEL_ANIME = 0
        internal const val MODEL_REAL = 1
        internal const val MODEL_REAL_640 = 2

        private const val ANIME_PARAM_ASSET = "mosaic_detect/censor_v1_n.ncnn.param"
        private const val ANIME_BIN_ASSET = "mosaic_detect/censor_v1_n.ncnn.bin"

        private val libLoaded: Boolean by lazy {
            try {
                System.loadLibrary("mdx_ncnn")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "libmdx_ncnn.so 加载失败: ${t.message}")
                false
            }
        }

        fun open(context: Context, modelMode: Int = MODEL_REAL_640, useVulkan: Boolean = true): MosaicNcnnDetector? {
            if (!libLoaded) return null
            // 全面切换至新模型 YOLO11n-seg 640（不再回落老的动漫 censor_v1_n / 320 lada）
            val segFiles = AudioGenderModels.yolo11SegNcnnFiles(context)
            if (segFiles == null) {
                Log.w(TAG, "新模型 YOLO11n-seg 640 未下载: mode=$modelMode")
                return null
            }
            return openRawYoloSegFromFiles(
                paramPath = segFiles.first.absolutePath,
                binPath = segFiles.second.absolutePath,
                useVulkan = useVulkan,
                inputSize = INPUT_SIZE_640,
                numClasses = 2,
                targetClass = 0, // mosaic_nsfw
                defaultConf = 0.25f,
            )
        }

        fun openRawYoloSegFromFiles(
            paramPath: String,
            binPath: String,
            useVulkan: Boolean = true,
            inputSize: Int = 640,
            numClasses: Int = 2,
            targetClass: Int = 0,
            defaultConf: Float = 0.25f,
        ): MosaicNcnnDetector? {
            if (!libLoaded) return null
            val handle = try {
                nativeCreateFromFilesEx(
                    paramPath = paramPath,
                    binPath = binPath,
                    useVulkan = useVulkan,
                    inputSize = inputSize,
                    numClasses = numClasses,
                    targetClass = targetClass,
                    isRawYoloSeg = true,
                )
            } catch (t: Throwable) {
                Log.w(TAG, "nativeCreateFromFilesEx 异常: ${t.message}")
                0L
            }
            if (handle == 0L) return null
            val vk = runCatching { nativeIsVulkanActive(handle) }.getOrDefault(false)
            return MosaicNcnnDetector(handle, vk, defaultConf = defaultConf, inputSize = inputSize)
        }

        @JvmStatic
        private external fun nativeCreateFromAssets(
            assetManager: AssetManager,
            paramAsset: String,
            binAsset: String,
            useVulkan: Boolean,
            numClasses: Int,
            targetClass: Int,
        ): Long

        @JvmStatic
        private external fun nativeCreateFromFiles(
            paramPath: String,
            binPath: String,
            useVulkan: Boolean,
            numClasses: Int,
            targetClass: Int,
        ): Long

        @JvmStatic
        private external fun nativeCreateFromFilesEx(
            paramPath: String,
            binPath: String,
            useVulkan: Boolean,
            inputSize: Int,
            numClasses: Int,
            targetClass: Int,
            isRawYoloSeg: Boolean,
        ): Long

        @JvmStatic
        private external fun nativeBenchmark(
            handle: Long,
            warmup: Int,
            runs: Int,
        ): FloatArray?

        @JvmStatic
        private external fun nativeIsVulkanActive(handle: Long): Boolean

        @JvmStatic
        private external fun nativeDetect(
            handle: Long,
            rgbaBuffer: ByteBuffer,
            width: Int,
            height: Int,
            confThresh: Float,
        ): FloatArray?

        @JvmStatic
        private external fun nativeRelease(handle: Long)
    }
}
