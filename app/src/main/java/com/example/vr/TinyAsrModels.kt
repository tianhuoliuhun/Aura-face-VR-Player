package com.example.vr

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream

/**
 * Telegram TinyASR INT4 `.tzf.gz` 模型按需下载、断点续传与激活偏好管理（不打入 APK）。
 *
 * - 首选源：本仓库 `tinyasr-models-v1` GitHub Release；回落：`hf-mirror.com` / `huggingface.co`（手动跟随 `307/308`）。
 * - 传输优化：`.gz.part` 支持 HTTP `Range` 断点续传、`64 KB` 缓冲流解压、可取消与实时 `MB/s` 回调。
 * - 激活持久化：存入 `tinyasr_prefs`；为 `null` 时继续使用现有 `sherpa-onnx`。
 */
internal object TinyAsrModels {
    private const val TAG = "TinyAsrModels"
    private const val DIR = "tinyasr_models"
    private const val PREFS_NAME = "tinyasr_prefs"
    private const val KEY_ACTIVE_PACK = "active_pack_id"
    private const val BUF_SIZE = 64 * 1024

    private const val GH_RELEASE_PRIMARY =
        "https://github.com/tianhuoliuhun/Aura-face-VR-Player/releases/download/tinyasr-models-v1/"
    private const val HF_MIRROR = "https://hf-mirror.com/TelegramMessenger/TinyASR/resolve/main/"
    private const val HF_FALLBACK = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/"

    const val VAD_FILE_NAME = "silero_vad.onnx"
    private const val VAD_GZ_NAME = "silero_vad.onnx.gz"
    const val PARA_FILE_NAME = "tinypar.tpar"

    @Volatile private var cancelRequested = false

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
    fun paraFile(context: Context): File = File(dir(context), PARA_FILE_NAME)
    fun modelFile(context: Context, pack: Pack): File = File(dir(context), pack.localFileName)

    fun isVadReady(context: Context): Boolean =
        vadFile(context).let { it.isFile && it.length() >= 1_000_000L && it.canRead() }

    fun isReady(context: Context, pack: Pack): Boolean =
        isVadReady(context) && modelFile(context, pack).let { it.isFile && it.length() >= pack.minBytes && it.canRead() }

    fun activePackId(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_ACTIVE_PACK, null)

    fun setActivePackId(context: Context, packId: String?) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            if (packId.isNullOrBlank()) remove(KEY_ACTIVE_PACK) else putString(KEY_ACTIVE_PACK, packId)
            apply()
        }
    }

    fun activePack(context: Context): Pack? {
        val id = activePackId(context) ?: return null
        return ALL.firstOrNull { it.id == id }
    }

    fun deletePack(context: Context, pack: Pack): Boolean {
        if (activePackId(context) == pack.id) setActivePackId(context, null)
        val f = modelFile(context, pack)
        val part = File(dir(context), "${pack.gzName}.part")
        if (part.exists()) part.delete()
        return !f.exists() || f.delete()
    }

    fun cancelDownload() {
        cancelRequested = true
    }

    /**
     * 下载并解压指定语言包（自动先保证 `silero_vad.onnx` 就绪）。
     * @param onProgress `(percent 0..100, speedMbPerSec)`
     */
    suspend fun ensurePack(
        context: Context,
        pack: Pack,
        onProgress: (Int, Float) -> Unit = { _, _ -> },
    ): Boolean = withContext(Dispatchers.IO) {
        cancelRequested = false
        if (!isVadReady(context)) {
            val okVad = downloadResumeAndGunzip(VAD_GZ_NAME, vadFile(context)) { p, mbps ->
                onProgress((p * 0.1f).toInt(), mbps)
            }
            if (!okVad) return@withContext false
        }
        val dst = modelFile(context, pack)
        if (dst.isFile && dst.length() >= pack.minBytes && dst.canRead()) {
            onProgress(100, 0f)
            return@withContext true
        }
        downloadResumeAndGunzip(pack.gzName, dst) { p, mbps ->
            onProgress(10 + (p * 0.9f).toInt(), mbps)
        }
    }

    private fun openWithRedirects(
        startUrl: String,
        rangeFrom: Long = 0L,
        maxHops: Int = 5,
    ): HttpURLConnection? {
        var current = startUrl
        for (hop in 0..maxHops) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 45_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "AuraLens/2.8 TinyASR")
                if (rangeFrom > 0L) setRequestProperty("Range", "bytes=$rangeFrom-")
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
        return null
    }

    private fun downloadResumeAndGunzip(
        remoteGzName: String,
        dest: File,
        onProgress: (Int, Float) -> Unit,
    ): Boolean {
        val urls = listOf(
            "$GH_RELEASE_PRIMARY$remoteGzName",
            "$HF_MIRROR$remoteGzName",
            "$HF_FALLBACK$remoteGzName",
        )
        val gzPart = File(dest.parentFile, "$remoteGzName.part")
        val rawTmp = File(dest.parentFile, "${dest.name}.tmp")

        var downloadedOk = false
        for (urlStr in urls) {
            if (cancelRequested) return false
            var conn: HttpURLConnection? = null
            try {
                val existing = if (gzPart.isFile) gzPart.length() else 0L
                conn = openWithRedirects(urlStr, rangeFrom = existing) ?: continue
                val code = conn.responseCode
                val append = (code == HttpURLConnection.HTTP_PARTIAL && existing > 0L)
                val baseBytes = if (append) existing else 0L
                val totalBytes = (conn.contentLengthLong.coerceAtLeast(0L) + baseBytes).coerceAtLeast(1L)

                var readTotal = baseBytes
                var lastTickMs = System.currentTimeMillis()
                var bytesSinceTick = 0L
                var speedMbps = 0f
                val buf = ByteArray(BUF_SIZE)

                BufferedInputStream(conn.inputStream, BUF_SIZE).use { input ->
                    FileOutputStream(gzPart, append).use { out ->
                        var n: Int
                        while (input.read(buf).also { n = it } >= 0) {
                            if (cancelRequested) return false
                            out.write(buf, 0, n)
                            readTotal += n
                            bytesSinceTick += n
                            val now = System.currentTimeMillis()
                            val dt = now - lastTickMs
                            if (dt >= 250L) {
                                speedMbps = (bytesSinceTick / 1048576f) / (dt / 1000f)
                                lastTickMs = now
                                bytesSinceTick = 0L
                                val pct = ((readTotal * 95L) / totalBytes).toInt().coerceIn(0, 95)
                                onProgress(pct, speedMbps)
                            }
                        }
                    }
                }
                downloadedOk = gzPart.isFile && gzPart.length() > 0L
                if (downloadedOk) break
            } catch (t: Throwable) {
                Log.w(TAG, "下载异常 ($urlStr): ${t.message}")
            } finally {
                conn?.disconnect()
            }
        }
        if (!downloadedOk || cancelRequested) return false

        // 独立 buffered gunzip（避免网络抖动拖累解压状态）
        return try {
            onProgress(96, 0f)
            val buf = ByteArray(BUF_SIZE)
            GZIPInputStream(BufferedInputStream(FileInputStream(gzPart), BUF_SIZE), BUF_SIZE).use { gzIn ->
                FileOutputStream(rawTmp).use { out ->
                    var n: Int
                    while (gzIn.read(buf).also { n = it } >= 0) {
                        if (cancelRequested) return false
                        out.write(buf, 0, n)
                    }
                }
            }
            if (rawTmp.length() > 0L && (dest.delete() || !dest.exists()) && rawTmp.renameTo(dest)) {
                gzPart.delete()
                onProgress(100, 0f)
                true
            } else {
                false
            }
        } catch (t: Throwable) {
            Log.w(TAG, "解压失败 ($remoteGzName): ${t.message}")
            if (rawTmp.exists()) rawTmp.delete()
            gzPart.delete()
            false
        }
    }
}
