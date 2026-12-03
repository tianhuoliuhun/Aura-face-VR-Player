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
        internal const val MODEL_ANIME = 0
        internal const val MODEL_REAL = 1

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

        fun open(context: Context, modelMode: Int = MODEL_ANIME, useVulkan: Boolean = true): MosaicNcnnDetector? {
            if (!libLoaded) return null
            if (modelMode == MODEL_REAL) {
                val files = AudioGenderModels.ladaNcnnFiles(context)
                if (files != null) {
                    val handle = try {
                        nativeCreateFromFiles(
                            paramPath = files.first.absolutePath,
                            binPath = files.second.absolutePath,
                            useVulkan = useVulkan,
                            numClasses = 2,
                            targetClass = 0, // mosaic_nsfw
                        )
                    } catch (t: Throwable) {
                        Log.w(TAG, "nativeCreateFromFiles 异常: ${t.message}")
                        0L
                    }
                    if (handle != 0L) {
                        val vk = runCatching { nativeIsVulkanActive(handle) }.getOrDefault(false)
                        return MosaicNcnnDetector(handle, vk, defaultConf = 0.25f)
                    }
                }
            }
            val handle = try {
                nativeCreateFromAssets(
                    assetManager = context.assets,
                    paramAsset = ANIME_PARAM_ASSET,
                    binAsset = ANIME_BIN_ASSET,
                    useVulkan = useVulkan,
                    numClasses = 3,
                    targetClass = -1,
                )
            } catch (t: Throwable) {
                Log.w(TAG, "nativeCreateFromAssets 异常: ${t.message}")
                0L
            }
            if (handle == 0L) return null
            val vk = runCatching { nativeIsVulkanActive(handle) }.getOrDefault(false)
            return MosaicNcnnDetector(handle, vk, defaultConf = 0.278f)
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
