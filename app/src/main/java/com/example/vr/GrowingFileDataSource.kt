package com.example.vr

import android.net.Uri
import android.util.Log
import androidx.media3.common.C
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 增长中本地文件自动续读数据源（Growing-File Tail Reader）。
 *
 * 适用场景：外部下载器正在按顺序写入的 `.mkv` / `.ts` / `.mp4`（含 `.part`、`.downloading`、
 * `.td`、`.crdownload`、`.tmp` 等临时后缀）。
 *
 * 原理：
 * 1. [open] 时返回 [C.LENGTH_UNSET]（流式长度），防止 ExoPlayer 把文件长度锁死在打开那一刻；
 * 2. [read] 遇到临时 EOF 时，若文件最近仍在增长/被修改，则每隔 [pollIntervalMs] 毫秒轮询等待新字节写入；
 * 3. 若超过 [stallTimeoutMs] 毫秒无新写入（下载已完成或暂停）或收到 [close]，立即返回 [C.RESULT_END_OF_INPUT]。
 */
class GrowingFileDataSource(
    private val pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    private val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
) : BaseDataSource(/* isNetwork = */ false) {

    companion object {
        private const val TAG = "GrowingFileDataSource"
        const val DEFAULT_POLL_INTERVAL_MS = 200L
        const val DEFAULT_STALL_TIMEOUT_MS = 12_000L
        const val RECENT_MODIFIED_WINDOW_MS = 30_000L

        private val GROWING_EXTENSIONS = setOf(
            "part",
            "downloading",
            "download",
            "partial",
            "td",
            "tmp",
            "crdownload",
            "aria2",
        )

        /**
         * 判断本地文件是否很可能正在下载写入中：
         * - 带典型下载中临时后缀；或
         * - 最近 [RECENT_MODIFIED_WINDOW_MS] 毫秒内被修改过。
         */
        fun isLikelyGrowingFile(
            file: File,
            nowMs: Long = System.currentTimeMillis(),
        ): Boolean {
            if (!file.isFile) return false
            val ext = file.name.substringAfterLast('.', "").lowercase()
            if (ext in GROWING_EXTENSIONS) return true
            val ageMs = nowMs - file.lastModified()
            return ageMs in 0L..RECENT_MODIFIED_WINDOW_MS
        }
    }

    private var raf: RandomAccessFile? = null
    private var file: File? = null
    private var uri: Uri? = null
    private var position: Long = 0L
    private var explicitRemaining: Long = C.LENGTH_UNSET.toLong()
    private val closed = AtomicBoolean(false)

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        val path = dataSpec.uri.path ?: throw IOException("Missing file path: ${dataSpec.uri}")
        val target = File(path)
        if (!target.exists() || !target.isFile) {
            throw IOException("File not found: $path")
        }
        closed.set(false)
        file = target
        position = dataSpec.position
        explicitRemaining = dataSpec.length

        val opened = RandomAccessFile(target, "r")
        if (position > 0L) {
            opened.seek(position)
        }
        raf = opened
        transferStarted(dataSpec)
        Log.i(TAG, "打开增长中文件续读: ${target.name} (pos=$position, curLen=${target.length()})")
        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) {
            dataSpec.length
        } else {
            C.LENGTH_UNSET.toLong()
        }
    }

    override fun read(buffer: ByteArray, offset: Int, readLength: Int): Int {
        if (readLength == 0) return 0
        if (closed.get()) return C.RESULT_END_OF_INPUT
        if (explicitRemaining == 0L) return C.RESULT_END_OF_INPUT

        val reader = raf ?: return C.RESULT_END_OF_INPUT
        val target = file ?: return C.RESULT_END_OF_INPUT
        val toRead = if (explicitRemaining != C.LENGTH_UNSET.toLong()) {
            minOf(readLength.toLong(), explicitRemaining).toInt()
        } else {
            readLength
        }

        var lastGrowthAtMs = System.currentTimeMillis()
        var lastKnownLen = target.length()

        while (!closed.get()) {
            val n = reader.read(buffer, offset, toRead)
            if (n > 0) {
                position += n
                if (explicitRemaining != C.LENGTH_UNSET.toLong()) {
                    explicitRemaining -= n
                }
                bytesTransferred(n)
                return n
            }

            // 暂时到达 EOF：检查文件是否仍在继续增长
            val now = System.currentTimeMillis()
            val curLen = target.length()
            if (curLen > lastKnownLen) {
                lastKnownLen = curLen
                lastGrowthAtMs = now
                continue
            }
            if (curLen > position) {
                continue
            }

            val modAge = now - target.lastModified()
            val stalledFor = now - lastGrowthAtMs
            if (stalledFor >= stallTimeoutMs && modAge >= stallTimeoutMs) {
                Log.i(TAG, "文件增长已停止（${stalledFor}ms 无新写入），结束续读: ${target.name} (finalPos=$position)")
                return C.RESULT_END_OF_INPUT
            }

            try {
                Thread.sleep(pollIntervalMs)
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
                return C.RESULT_END_OF_INPUT
            }
        }
        return C.RESULT_END_OF_INPUT
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        closed.set(true)
        val r = raf
        raf = null
        file = null
        uri = null
        if (r != null) {
            runCatching { r.close() }
            transferEnded()
        }
    }
}
