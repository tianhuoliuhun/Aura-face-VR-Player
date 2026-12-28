package com.example.vr

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Telegram TinyASR INT4 `.tzf.gz` 模型按需下载目录（不打入 APK）。
 *
 * 所有文件解压后缓存到 `filesDir/tinyasr_models/`，避免 `tinyasr_load_file()` 直接读取 gzip 字节。
 * 默认优先 `hf-mirror.com` 镜像并支持回落 `huggingface.co`。
 */
internal object TinyAsrModels {
    private const val TAG = "TinyAsrModels"
    private const val DIR = "tinyasr_models"
    private const val GH_RELEASE_PRIMARY =
        "https://github.com/tianhuoliuhun/Aura-face-VR-Player/releases/download/tinyasr-models-v1/"
    private const val HF_MIRROR = "https://hf-mirror.com/TelegramMessenger/TinyASR/resolve/main/"
    private const val HF_FALLBACK = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/"

    const val VAD_FILE_NAME = "silero_vad.onnx"
    private const val VAD_GZ_NAME = "silero_vad.onnx.gz"

    data class Pack(
        val id: String,
        val displayName: String,
        val gzName: String,
        val langCode: String,
        val approxMb: Int,
        val minBytes: Long = 20_000_000L,
    ) {
        val localFileName: String get() = gzName.removeSuffix(".gz")
    }

    val ZH = Pack("tinyasr_zh", "TinyASR 中文（简体/繁体 · INT4 36MB）", "zh.tzf.gz", "zh", 36)
    val JA = Pack("tinyasr_ja", "TinyASR 日语（汉字/假名 · INT4 37MB）", "ja.tzf.gz", "ja", 37)
    val YUE = Pack("tinyasr_yue", "TinyASR 粤语（INT4 38MB）", "yue.tzf.gz", "yue", 38)
    val EN_ES_IT_PT = Pack("tinyasr_en_es_it_pt", "TinyASR 英/西/意/葡（INT4 31MB）", "en-es-it-pt.tzf.gz", "en", 31)
    val EN_RU_UK = Pack("tinyasr_en_ru_uk", "TinyASR 英/俄/乌（INT4 32MB）", "en-ru-uk.tzf.gz", "ru", 32)
    val FR_DE = Pack("tinyasr_fr_de", "TinyASR 法/德（INT4 31MB）", "fr-de.tzf.gz", "fr", 31)
    val KO = Pack("tinyasr_ko", "TinyASR 韩语（INT4 36MB）", "ko.tzf.gz", "ko", 36)

    val ALL: List<Pack> = listOf(ZH, JA, YUE, EN_ES_IT_PT, EN_RU_UK, FR_DE, KO)

    fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }

    fun vadFile(context: Context): File = File(dir(context), VAD_FILE_NAME)

    fun modelFile(context: Context, pack: Pack): File = File(dir(context), pack.localFileName)

    fun isVadReady(context: Context): Boolean =
        vadFile(context).let { it.isFile && it.length() >= 1_000_000L && it.canRead() }

    fun isReady(context: Context, pack: Pack): Boolean =
        isVadReady(context) && modelFile(context, pack).let { it.isFile && it.length() >= pack.minBytes && it.canRead() }

    suspend fun ensurePack(
        context: Context,
        pack: Pack,
        onProgress: (Int) -> Unit = {},
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isVadReady(context)) {
            val okVad = downloadAndGunzip(VAD_GZ_NAME, vadFile(context)) { p -> onProgress((p * 0.1f).toInt()) }
            if (!okVad) return@withContext false
        }
        val dst = modelFile(context, pack)
        if (dst.isFile && dst.length() >= pack.minBytes && dst.canRead()) {
            onProgress(100)
            return@withContext true
        }
        downloadAndGunzip(pack.gzName, dst) { p -> onProgress(10 + (p * 0.9f).toInt()) }
    }

    private fun openWithRedirects(startUrl: String, maxHops: Int = 5): HttpURLConnection? {
        var current = startUrl
        for (hop in 0..maxHops) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 60_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "AuraLens/2.8 TinyASR")
            }
            val code = conn.responseCode
            if (code in 200..299) return conn
            if (code == 301 || code == 302 || code == 303 || code == 307 || code == 308) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) return null
                current = URL(URL(current), loc).toString()
                continue
            }
            Log.w(TAG, "下载失败 HTTP $code: $current")
            conn.disconnect()
            return null
        }
        Log.w(TAG, "下载重定向次数过多: $startUrl")
        return null
    }

    private fun downloadAndGunzip(
        remoteGzName: String,
        dest: File,
        onProgress: (Int) -> Unit,
    ): Boolean {
        val urls = listOf(
            "$GH_RELEASE_PRIMARY$remoteGzName",
            "$HF_MIRROR$remoteGzName",
            "$HF_FALLBACK$remoteGzName",
        )
        val tmp = File(dest.parentFile, "${dest.name}.part")
        for (urlStr in urls) {
            var conn: HttpURLConnection? = null
            try {
                conn = openWithRedirects(urlStr) ?: continue
                val total = conn.contentLengthLong.coerceAtLeast(1L)
                var readBytes = 0L
                val buf = ByteArray(32 * 1024)
                conn.inputStream.use { rawIn ->
                    val counting = object : java.io.FilterInputStream(rawIn) {
                        override fun read(b: ByteArray, off: Int, len: Int): Int {
                            val n = super.read(b, off, len)
                            if (n > 0) {
                                readBytes += n
                                onProgress(((readBytes * 100L) / total).toInt().coerceIn(0, 99))
                            }
                            return n
                        }
                    }
                    GZIPInputStream(counting).use { gzIn ->
                        FileOutputStream(tmp).use { out ->
                            var n: Int
                            while (gzIn.read(buf).also { n = it } >= 0) {
                                out.write(buf, 0, n)
                            }
                        }
                    }
                }
                if (tmp.length() > 0L && (dest.delete() || !dest.exists()) && tmp.renameTo(dest)) {
                    onProgress(100)
                    return true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "下载/解压异常 ($urlStr): ${t.message}")
            } finally {
                conn?.disconnect()
                if (tmp.exists()) tmp.delete()
            }
        }
        return false
    }
}
