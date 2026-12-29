package com.example.vr

import android.util.Log
import java.io.Closeable

/**
 * Telegram TinyASR（Zipformer/Zapformer INT4 流式/分块 Transducer）JNI 绑定。
 *
 * 对应 `app/src/main/jniLibs/arm64-v8a/libtinyasr_jni.so`（strip 后仅 889.5 KB，
 * 零第三方动态库依赖，仅依赖 liblog / libm / libdl / libc）。
 *
 * 许可证：dkaraush/tinyasr 代码与模型均为 GPL-3.0-or-later。
 */
internal object TinyAsrNative {
    private const val TAG = "TinyAsrNative"

    val isAvailable: Boolean by lazy {
        try {
            System.loadLibrary("tinyasr_jni")
            true
        } catch (t: Throwable) {
            Log.w(TAG, "libtinyasr_jni.so 加载失败: ${t.message}")
            false
        }
    }

    fun version(): Int = if (isAvailable) nativeVersion() else 0

    /** 将当前线程绑定到手机大核/超大核，返回大核数量（0 表示未知/未绑定）。 */
    fun pinToBigCores(): Int = if (isAvailable) nativePinToBigCores() else 0

    fun loadModels(
        asrPath: String,
        vadPath: String,
        threads: Int = 2,
    ): TinyAsrModelsHandle? {
        if (!isAvailable) return null
        val h = try {
            nativeLoadFile(asrPath, vadPath, threads)
        } catch (t: Throwable) {
            Log.w(TAG, "nativeLoadFile 异常: ${t.message}")
            0L
        }
        return if (h != 0L) TinyAsrModelsHandle(h) else null
    }

    class TinyAsrModelsHandle internal constructor(internal var handle: Long) : Closeable {
        val langCount: Int
            get() = if (handle != 0L) nativeLangCount(handle) else 0

        fun langAt(index: Int): String? =
            if (handle != 0L) nativeLang(handle, index) else null

        fun languages(): List<String> =
            (0 until langCount).mapNotNull { langAt(it) }

        /**
         * 打开分块文件转写器（滑窗仅占 ~2–3 MiB 内存，适合长视频逐段生成字幕）。
         * @param lang 单一语言代码（如 `"zh"`, `"ja"`, `"en"`, `"yue"`），不可传列表或空串。
         * @param beam 束宽，`0` 使用默认（4），`1` 最快 greedy。
         */
        fun openFileTranscriber(lang: String, beam: Int = 0): TinyAsrFileHandle? {
            val h = handle
            if (h == 0L || lang.isBlank()) return null
            val fh = nativeFileNew(h, lang, beam)
            return if (fh != 0L) TinyAsrFileHandle(fh) else null
        }

        override fun close() {
            val h = handle
            if (h != 0L) {
                handle = 0L
                nativeFreeModels(h)
            }
        }
    }

    class TinyAsrFileHandle internal constructor(private var handle: Long) : Closeable {
        fun push(pcm16k: FloatArray, count: Int = pcm16k.size) {
            val h = handle
            if (h != 0L && count > 0) nativeFilePush(h, pcm16k, count)
        }

        /** 返回 `[{"text":"...","start":0.5,"end":1.2}, ...]` JSON 数组，或 `null` 表示需要更多音频。 */
        fun pollJson(): String? {
            val h = handle
            return if (h != 0L) nativeFileNext(h) else null
        }

        fun finish() {
            val h = handle
            if (h != 0L) nativeFileFinish(h)
        }

        val progress: Float
            get() = if (handle != 0L) nativeFileProgress(handle) else -1f

        override fun close() {
            val h = handle
            if (h != 0L) {
                handle = 0L
                nativeFileFree(h)
            }
        }
    }

    data class LidResult(val langCode: String, val probability: Float)

    fun loadLid(
        lidPath: String,
        vadPath: String,
        threads: Int = 2,
    ): TinyLidHandle? {
        if (!isAvailable) return null
        val h = try {
            nativeLidLoadFile(lidPath, vadPath, threads)
        } catch (t: Throwable) {
            Log.w(TAG, "nativeLidLoadFile 异常: ${t.message}")
            0L
        }
        return if (h != 0L) TinyLidHandle(h) else null
    }

    class TinyLidHandle internal constructor(private var handle: Long) : Closeable {
        /**
         * 识别 16kHz 单声道 PCM 的主导语言（内部先跑 Silero VAD 过滤静音/音乐）。
         * @param candidates 逗号分隔的候选语言码（如 `"zh,ja,en"`）；为空时使用 tinylid 全部 78 语种。
         */
        fun detect(pcm16k: FloatArray, count: Int = pcm16k.size, candidates: String = ""): LidResult? {
            val h = handle
            if (h == 0L || count <= 0) return null
            val raw = nativeLidDetect(h, pcm16k, count, candidates) ?: return null
            val sep = raw.indexOf('|')
            if (sep <= 0) return null
            val lang = raw.substring(0, sep).trim()
            val prob = raw.substring(sep + 1).toFloatOrNull() ?: 0f
            return if (lang.isNotEmpty()) LidResult(lang, prob) else null
        }

        override fun close() {
            val h = handle
            if (h != 0L) {
                handle = 0L
                nativeLidFree(h)
            }
        }
    }

    @JvmStatic private external fun nativeVersion(): Int
    @JvmStatic private external fun nativePinToBigCores(): Int
    @JvmStatic private external fun nativeLoadFile(asrPath: String, vadPath: String, threads: Int): Long
    @JvmStatic private external fun nativeLangCount(handle: Long): Int
    @JvmStatic private external fun nativeLang(handle: Long, idx: Int): String?
    @JvmStatic private external fun nativeFreeModels(handle: Long)
    @JvmStatic private external fun nativeFileNew(modelsHandle: Long, lang: String, beam: Int): Long
    @JvmStatic private external fun nativeFilePush(fileHandle: Long, pcm: FloatArray, count: Int)
    @JvmStatic private external fun nativeFileNext(fileHandle: Long): String?
    @JvmStatic private external fun nativeFileFinish(fileHandle: Long)
    @JvmStatic private external fun nativeFileProgress(fileHandle: Long): Float
    @JvmStatic private external fun nativeFileFree(fileHandle: Long)
    @JvmStatic private external fun nativeLidLoadFile(lidPath: String, vadPath: String, threads: Int): Long
    @JvmStatic private external fun nativeLidDetect(lidHandle: Long, pcm: FloatArray, count: Int, candidates: String): String?
    @JvmStatic private external fun nativeLidFree(lidHandle: Long)
}
