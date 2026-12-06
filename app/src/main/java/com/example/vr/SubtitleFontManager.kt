package com.example.vr

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * 字幕特殊字体按需下载管理器（与 ASR 模型同模式：落盘到 filesDir，不打入 APK）。
 *
 * - 支持断点续传（`.part` 临时文件 + `Range: bytes=...`）
 * - 原子落盘（下载校验完成后 `renameTo` 正式文件）
 * - Compose 可观测状态驱动 UI 进度条与即时生效
 */
object SubtitleFontManager {

    private const val TAG = "SubtitleFontManager"
    private const val FONTS_DIR = "subtitle_fonts"
    private const val MIN_VALID_FONT_BYTES = 100_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null

    var isDownloading: Boolean by mutableStateOf(false)
        private set

    var downloadingFontId: Int by mutableIntStateOf(-1)
        private set

    var downloadProgress: Float by mutableFloatStateOf(0f)
        private set

    var downloadError: String? by mutableStateOf(null)
        private set

    /** 每次下载完成或删除字体时自增，驱动 Compose 重组刷新 */
    var downloadVersion: Int by mutableIntStateOf(0)
        private set

    fun fontFile(context: Context, font: SubtitleFont): File? {
        if (!font.isDownloadable) return null
        return File(File(context.filesDir, FONTS_DIR), font.fileName)
    }

    fun isFontReady(context: Context, font: SubtitleFont): Boolean {
        if (!font.isDownloadable) return true
        val file = fontFile(context, font) ?: return false
        return file.exists() && file.length() >= MIN_VALID_FONT_BYTES
    }

    fun fontFileIfReady(context: Context, font: SubtitleFont): File? {
        if (!isFontReady(context, font)) return null
        return fontFile(context, font)
    }

    fun startDownload(context: Context, font: SubtitleFont) {
        if (!font.isDownloadable || isFontReady(context, font)) return
        if (isDownloading && downloadingFontId == font.id) return

        downloadJob?.cancel()
        val appContext = context.applicationContext
        isDownloading = true
        downloadingFontId = font.id
        downloadProgress = 0f
        downloadError = null

        downloadJob = scope.launch {
            try {
                downloadFontFile(appContext, font)
                withContext(Dispatchers.Main) {
                    isDownloading = false
                    downloadingFontId = -1
                    downloadProgress = 1f
                    downloadVersion++
                }
            } catch (_: CancellationException) {
                withContext(Dispatchers.Main) {
                    isDownloading = false
                    downloadingFontId = -1
                }
            } catch (e: Exception) {
                Log.w(TAG, "font download failed: ${font.fileName}", e)
                withContext(Dispatchers.Main) {
                    isDownloading = false
                    downloadingFontId = -1
                    downloadError = e.message ?: "Download failed"
                }
            }
        }
    }

    fun cancelDownload() {
        downloadJob?.cancel()
        downloadJob = null
        isDownloading = false
        downloadingFontId = -1
    }

    private suspend fun downloadFontFile(context: Context, font: SubtitleFont) {
        val dir = File(context.filesDir, FONTS_DIR).apply { mkdirs() }
        val target = File(dir, font.fileName)
        val part = File(dir, "${font.fileName}.part")
        var existingBytes = if (part.exists()) part.length() else 0L

        val conn = openFollowRedirects(font.downloadUrl, existingBytes)
        try {
            val code = conn.responseCode
            val append = code == HttpURLConnection.HTTP_PARTIAL && existingBytes > 0L
            if (code == 416) {
                part.delete()
                existingBytes = 0L
            } else if (code !in 200..299) {
                throw IllegalStateException("HTTP $code")
            }

            if (!append) {
                existingBytes = 0L
            }

            val contentLen = conn.contentLengthLong
            val totalBytes = when {
                append && contentLen > 0L -> existingBytes + contentLen
                contentLen > 0L -> contentLen
                font.sizeMb > 0 -> font.sizeMb * 1024L * 1024L
                else -> -1L
            }

            conn.inputStream.use { input ->
                FileOutputStream(part, append).use { out ->
                    val buf = ByteArray(32 * 1024)
                    var downloaded = existingBytes
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        out.write(buf, 0, n)
                        downloaded += n
                        if (totalBytes > 0L) {
                            val p = (downloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f)
                            withContext(Dispatchers.Main) {
                                downloadProgress = p
                            }
                        }
                    }
                    out.fd.sync()
                }
            }
        } finally {
            conn.disconnect()
        }

        if (part.length() < MIN_VALID_FONT_BYTES) {
            part.delete()
            throw IllegalStateException("Downloaded font too small")
        }
        if (target.exists()) target.delete()
        if (!part.renameTo(target)) {
            throw IllegalStateException("Failed to finalize font file")
        }
    }

    private fun openFollowRedirects(urlStr: String, rangeFrom: Long): HttpURLConnection {
        var current = urlStr
        repeat(6) {
            val conn = (URL(current).openConnection() as HttpURLConnection).apply {
                instanceFollowRedirects = false
                connectTimeout = 15_000
                readTimeout = 30_000
                setRequestProperty("User-Agent", "AuraLens-VRPlayer/1.0")
                if (rangeFrom > 0L) {
                    setRequestProperty("Range", "bytes=$rangeFrom-")
                }
            }
            val code = conn.responseCode
            if (code in 300..399) {
                val loc = conn.getHeaderField("Location")
                conn.disconnect()
                if (loc.isNullOrBlank()) throw IllegalStateException("Redirect without Location")
                current = URL(URL(current), loc).toString()
            } else {
                return conn
            }
        }
        throw IllegalStateException("Too many redirects")
    }
}
