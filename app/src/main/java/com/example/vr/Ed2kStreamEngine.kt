package com.example.vr

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.dkf.jed2k.Constants
import org.dkf.jed2k.Session
import org.dkf.jed2k.Settings
import org.dkf.jed2k.TransferHandle
import org.dkf.jed2k.protocol.Hash
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 纯 Java 端侧 `ed2k://` 边下边播引擎（基于 `:jed2k`，Apache-2.0，零 native 库）。
 *
 * 工作流：
 * 1. 启动 `org.dkf.jed2k.Session` 并轮询连接公共 eD2K 服务器；
 * 2. 通过 MD4 Hash 添加下载任务到 `cacheDir/ed2k_stream/`；
 * 3. 在 `127.0.0.1:<port>` 启动支持 HTTP/1.1 `Range (206)` 的本地代理流，
 *    按 `9.28 MB` 分片状态平滑等待并输出字节；
 * 4. 缓冲到首段数据后交回 Aura Lens 播放器无缝起播，退出自动停止并清理缓存。
 */
object Ed2kStreamEngine {
    private const val TAG = "Ed2kStreamEngine"
    private const val CACHE_DIR_NAME = "ed2k_stream"
    private const val INITIAL_BUFFER_BYTES = 512L * 1024L
    private const val MIN_REQUIRED_FREE_BYTES = 300L * 1024L * 1024L

    /** 常用公共 eD2K 服务器兜底列表（IP, Port） */
    private val FALLBACK_SERVERS = listOf(
        "emule_security" to ("45.82.80.155" to 5687),
        "emule_sunrise" to ("176.123.5.89" to 4725),
        "sharing_devils" to ("91.208.162.87" to 4232),
        "gruk_no1" to ("91.208.184.143" to 4232),
    )

    sealed interface State {
        data object Idle : State
        data class Buffering(
            val fileName: String,
            val fileSize: Long,
            val progressPct: Int,
            val totalDoneBytes: Long,
            val peers: Int,
            val downBytesPerSec: Long,
            val serverLabel: String,
        ) : State

        data class Ready(
            val localUrl: String,
            val fileName: String,
            val fileSize: Long,
            val progressPct: Int,
            val peers: Int,
            val downBytesPerSec: Long,
        ) : State

        data class Error(val message: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    var autoCleanCache: Boolean = true

    @Volatile
    private var session: Session? = null

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var cacheDir: File? = null

    private val stopFlag = AtomicBoolean(false)
    private val httpPool = Executors.newCachedThreadPool()

    @Synchronized
    fun start(
        context: Context,
        ed2kFile: Ed2kLinkParser.Ed2kFile,
        onReady: (localUrl: String, fileName: String) -> Unit,
    ) {
        stopInternal(clearCache = autoCleanCache)
        stopFlag.set(false)

        val dir = File(context.cacheDir, CACHE_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
        cacheDir = dir

        val usable = runCatching { dir.usableSpace }.getOrDefault(Long.MAX_VALUE)
        if (usable < MIN_REQUIRED_FREE_BYTES) {
            _state.value = State.Error("可用存储空间不足（剩余 ${usable / (1024L * 1024L)} MB）")
            return
        }

        _state.value = State.Buffering(
            fileName = ed2kFile.fileName,
            fileSize = ed2kFile.fileSize,
            progressPct = 0,
            totalDoneBytes = 0L,
            peers = 0,
            downBytesPerSec = 0L,
            serverLabel = "eD2K",
        )

        activeJob = scope.launch {
            try {
                runSession(dir, ed2kFile, onReady)
            } catch (_: CancellationException) {
                // 正常取消
            } catch (t: Throwable) {
                Log.e(TAG, "ed2k stream failed", t)
                if (!stopFlag.get()) {
                    _state.value = State.Error(t.message ?: "eD2K 任务启动失败")
                }
            }
        }
    }

    @Synchronized
    fun stop(clearCache: Boolean = autoCleanCache) {
        stopInternal(clearCache)
        _state.value = State.Idle
    }

    private fun stopInternal(clearCache: Boolean) {
        stopFlag.set(true)
        activeJob?.cancel()
        activeJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        val s = session
        session = null
        if (s != null) {
            runCatching { s.abort() }
        }
        if (clearCache) {
            cacheDir?.let { d ->
                runCatching {
                    if (d.exists()) d.deleteRecursively()
                }
            }
        }
    }

    private suspend fun runSession(
        saveDir: File,
        ed2kFile: Ed2kLinkParser.Ed2kFile,
        onReady: (localUrl: String, fileName: String) -> Unit,
    ) {
        val settings = Settings().apply {
            clientName = "AuraLens"
            modName = "AuraLens"
            listenPort = 0
            udpPort = 0
            maxPeerListSize = 100
            sessionConnectionsLimit = 30
            reconnectoToServer = true
        }
        val s = Session(settings)
        session = s
        s.start()

        val hash = Hash.fromString(ed2kFile.md4Hash)
        val safeName = ed2kFile.fileName.replace(Regex("""[\\/:*?"<>|]"""), "_")
        val targetFile = File(saveDir, safeName)
        val handle: TransferHandle = s.addTransfer(hash, ed2kFile.fileSize, targetFile)

        // 依次尝试公共 eD2K 服务器
        var serverIdx = 0
        var lastSwitchMs = 0L
        fun tryNextServer() {
            val (label, addr) = FALLBACK_SERVERS[serverIdx % FALLBACK_SERVERS.size]
            serverIdx++
            lastSwitchMs = System.currentTimeMillis()
            Log.i(TAG, "连接 eD2K 服务器: $label (${addr.first}:${addr.second})")
            runCatching { s.connectoTo(label, addr.first, addr.second) }
        }
        tryNextServer()

        val port = startHttpProxy(targetFile, ed2kFile.fileName, ed2kFile.fileSize, handle)
        val ext = ed2kFile.fileName.substringAfterLast('.', "mp4").lowercase()
        val localUrl = "http://127.0.0.1:$port/stream.$ext"

        var readyNotified = false
        val bufferTarget = minOf(INITIAL_BUFFER_BYTES, ed2kFile.fileSize)
        while (!stopFlag.get()) {
            val st = handle.status
            val done = st.totalDone
            val pct = (st.progress * 100f).toInt().coerceIn(0, 100)
            val rate = st.downloadPayloadRate.toLong().coerceAtLeast(0L)
            val peers = st.numPeers

            // 长时间无节点时自动轮换下一个公共 eD2K 服务器
            if (peers == 0 && done == 0L && System.currentTimeMillis() - lastSwitchMs > 18_000L) {
                tryNextServer()
            }

            if (!readyNotified) {
                val curLabel = FALLBACK_SERVERS[(serverIdx - 1).coerceAtLeast(0) % FALLBACK_SERVERS.size].first
                _state.value = State.Buffering(
                    fileName = ed2kFile.fileName,
                    fileSize = ed2kFile.fileSize,
                    progressPct = pct,
                    totalDoneBytes = done,
                    peers = peers,
                    downBytesPerSec = rate,
                    serverLabel = curLabel,
                )
                if (done >= bufferTarget && targetFile.exists() && targetFile.length() > 0L) {
                    readyNotified = true
                    _state.value = State.Ready(
                        localUrl = localUrl,
                        fileName = ed2kFile.fileName,
                        fileSize = ed2kFile.fileSize,
                        progressPct = pct,
                        peers = peers,
                        downBytesPerSec = rate,
                    )
                    onReady(localUrl, ed2kFile.fileName)
                }
            } else {
                _state.value = State.Ready(
                    localUrl = localUrl,
                    fileName = ed2kFile.fileName,
                    fileSize = ed2kFile.fileSize,
                    progressPct = pct,
                    peers = peers,
                    downBytesPerSec = rate,
                )
            }
            delay(600)
        }
    }

    private fun startHttpProxy(
        targetFile: File,
        fileName: String,
        fileSize: Long,
        handle: TransferHandle,
    ): Int {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        val port = ss.localPort
        val mime = when (MediaFormats.extensionOfName(fileName)) {
            "mkv" -> "video/x-matroska"
            "webm" -> "video/webm"
            "mov" -> "video/quicktime"
            "avi" -> "video/x-msvideo"
            "ts", "m2ts", "mts" -> "video/mp2t"
            "flv" -> "video/x-flv"
            else -> "video/mp4"
        }

        httpPool.execute {
            while (!stopFlag.get() && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                httpPool.execute {
                    serveClient(client, targetFile, mime, fileSize, handle)
                }
            }
        }
        return port
    }

    private fun serveClient(
        socket: Socket,
        targetFile: File,
        mime: String,
        fileSize: Long,
        handle: TransferHandle,
    ) {
        socket.use { sock ->
            runCatching {
                sock.soTimeout = 15_000
                val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                val reqLine = reader.readLine() ?: return
                val isHead = reqLine.startsWith("HEAD ")
                var rangeHeader: String? = null
                while (true) {
                    val line = reader.readLine() ?: break
                    if (line.isEmpty()) break
                    if (line.startsWith("Range:", ignoreCase = true)) {
                        rangeHeader = line.substringAfter(':').trim()
                    }
                }

                var start = 0L
                var end = (fileSize - 1L).coerceAtLeast(0L)
                var isPartial = false
                if (!rangeHeader.isNullOrEmpty() && rangeHeader.startsWith("bytes=")) {
                    val spec = rangeHeader.removePrefix("bytes=").substringBefore(',').trim()
                    val dash = spec.indexOf('-')
                    if (dash >= 0) {
                        val sPart = spec.substring(0, dash).trim()
                        val ePart = spec.substring(dash + 1).trim()
                        if (sPart.isNotEmpty()) start = sPart.toLongOrNull()?.coerceIn(0L, end) ?: 0L
                        if (ePart.isNotEmpty()) end = ePart.toLongOrNull()?.coerceIn(start, end) ?: end
                        isPartial = true
                    }
                }

                val contentLength = (end - start + 1L).coerceAtLeast(0L)
                val out = BufferedOutputStream(sock.getOutputStream(), 64 * 1024)
                val header = buildString {
                    if (isPartial) {
                        append("HTTP/1.1 206 Partial Content\r\n")
                        append("Content-Range: bytes $start-$end/$fileSize\r\n")
                    } else {
                        append("HTTP/1.1 200 OK\r\n")
                    }
                    append("Content-Type: $mime\r\n")
                    append("Accept-Ranges: bytes\r\n")
                    append("Content-Length: $contentLength\r\n")
                    append("Connection: close\r\n\r\n")
                }
                out.write(header.toByteArray(Charsets.US_ASCII))
                out.flush()
                if (isHead || contentLength == 0L) return

                val waitStart = System.currentTimeMillis()
                while (!targetFile.exists() && !stopFlag.get() && System.currentTimeMillis() - waitStart < 30_000L) {
                    Thread.sleep(150)
                }
                if (!targetFile.exists() || stopFlag.get()) return

                RandomAccessFile(targetFile, "r").use { raf ->
                    raf.seek(start)
                    val buf = ByteArray(64 * 1024)
                    var pos = start
                    while (pos <= end && !stopFlag.get()) {
                        val pieceIdx = (pos / Constants.PIECE_SIZE).toInt()
                        val st = handle.status
                        val havePieces = st.pieces
                        val hasPiece = havePieces != null && pieceIdx < havePieces.size() && havePieces.getBit(pieceIdx)
                        if (!hasPiece && pos >= st.totalDone && st.progress < 1.0f) {
                            Thread.sleep(200)
                            continue
                        }
                        val toRead = minOf(buf.size.toLong(), end - pos + 1L).toInt()
                        val read = raf.read(buf, 0, toRead)
                        if (read <= 0) {
                            Thread.sleep(150)
                            continue
                        }
                        out.write(buf, 0, read)
                        pos += read
                    }
                    out.flush()
                }
            }
        }
    }
}
