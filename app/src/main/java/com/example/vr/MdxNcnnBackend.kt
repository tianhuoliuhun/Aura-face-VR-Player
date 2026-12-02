package com.example.vr

import android.util.Log
import java.io.Closeable

/**
 * NCNN + Vulkan 后端（专用于 `UVR_MDXNET_9482` 固定 `[1, 4, 2048, 256]` 推理）。
 *
 * 在 `arm64-v8a` 上通过 `libmdx_ncnn.so` 加载 `.ncnn.param` / `.ncnn.bin` 并优先启用 Vulkan GPU 计算；
 * 不可用时由上层 [MdxSeparator] 自动回退到 ONNX Runtime CPU。
 */
internal class MdxNcnnBackend private constructor(
    private var handle: Long,
    val isVulkanActive: Boolean,
) : Closeable {

    fun infer(input: FloatArray, output: FloatArray): Boolean {
        val h = handle
        if (h == 0L) return false
        return nativeInfer(h, input, output)
    }

    override fun close() {
        val h = handle
        if (h != 0L) {
            handle = 0L
            nativeRelease(h)
        }
    }

    companion object {
        private const val TAG = "MdxNcnnBackend"

        private val libLoaded: Boolean by lazy {
            try {
                System.loadLibrary("mdx_ncnn")
                true
            } catch (t: Throwable) {
                Log.w(TAG, "libmdx_ncnn.so 加载失败（将回退 ORT CPU）: ${t.message}")
                false
            }
        }

        fun open(paramPath: String, binPath: String, useVulkan: Boolean = true): MdxNcnnBackend? {
            if (!libLoaded) return null
            val handle = try {
                nativeCreate(paramPath, binPath, useVulkan)
            } catch (t: Throwable) {
                Log.w(TAG, "nativeCreate 异常: ${t.message}")
                0L
            }
            if (handle == 0L) return null
            val vk = runCatching { nativeIsVulkanActive(handle) }.getOrDefault(false)
            return MdxNcnnBackend(handle, vk)
        }

        @JvmStatic
        private external fun nativeCreate(paramPath: String, binPath: String, useVulkan: Boolean): Long

        @JvmStatic
        private external fun nativeIsVulkanActive(handle: Long): Boolean

        @JvmStatic
        private external fun nativeInfer(handle: Long, input: FloatArray, output: FloatArray): Boolean

        @JvmStatic
        private external fun nativeRelease(handle: Long)
    }
}
