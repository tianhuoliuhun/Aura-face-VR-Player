package com.example.vr

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.libtorrent4j.Priority
import org.libtorrent4j.SessionManager
import org.libtorrent4j.SessionParams
import org.libtorrent4j.SettingsPack
import org.libtorrent4j.TorrentFlags
import org.libtorrent4j.TorrentHandle
import org.libtorrent4j.TorrentInfo
import org.libtorrent4j.swig.settings_pack
import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLEncoder
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * 纯端侧磁力链接（`magnet:`）边下边播引擎。
 *
 * 已集成 5 项体验优化：
 * 1. 实时状态流（速率、进度、节点数、是否多文件）+ 退出自动停止清理；
 * 2. Seek 防抢带宽：跳跃超过 512KB 时先 `clearPieceDeadlines()`，再优先拉取目标后 4MB；
 * 3. 自动检测并优先下载种子内字幕文件（`.srt/.ass/.ssa/.vtt`）回调挂载，且支持多文件复用会话秒切选集；
 * 4. 起播前检查可用磁盘空间，支持开关控制退出后是否自动清理缓存；
 * 5. 自动补全一组精简活跃的公共 Tracker 作为冷门磁力兜底。
 */
object MagnetStreamEngine {
    private const val TAG = "MagnetStreamEngine"
    private const val CACHE_DIR_NAME = "magnet_stream"
    private const val HEAD_PRIORITY_BYTES = 3L * 1024L * 1024L
    private const val TAIL_PRIORITY_BYTES = 1L * 1024L * 1024L
    private const val SEEK_AHEAD_BYTES = 4L * 1024L * 1024L
    private const val INITIAL_BUFFER_BYTES = 1L * 1024L * 1024L
    private const val MIN_REQUIRED_FREE_BYTES = 300L * 1024L * 1024L
    private const val METADATA_TIMEOUT_SEC = 90

    private val SUBTITLE_EXTS = setOf("srt", "ass", "ssa", "vtt")

    private val FALLBACK_TRACKERS = listOf(
        "udp://tracker.opentrackr.org:1337/announce",
        "udp://open.stealth.si:80/announce",
        "udp://tracker.torrent.eu.org:451/announce",
        "udp://explodie.org:6969/announce",
        "udp://exodus.desync.com:6969/announce",
        "https://tracker.tamersunion.org:443/announce",
    )

    data class TorrentFileItem(
        val index: Int,
        val name: String,
        val sizeBytes: Long,
        val isVideo: Boolean,
    )

    sealed interface State {
        data object Idle : State
        data class Connecting(
            val uri: String,
            val peers: Int = 0,
            val downBytesPerSec: Long = 0L,
            val statusText: String = "正在连接 DHT 网络并获取种子元数据…",
        ) : State

        data class SelectingFile(
            val torrentName: String,
            val files: List<TorrentFileItem>,
        ) : State

        data class Buffering(
            val fileName: String,
            val fileSize: Long,
            val progressPct: Int,
            val bufferedBytes: Long,
            val peers: Int,
            val downBytesPerSec: Long,
            val freeSpaceWarning: String? = null,
        ) : State

        data class Ready(
            val localUrl: String,
            val fileName: String,
            val fileSize: Long,
            val progressPct: Int,
            val peers: Int,
            val downBytesPerSec: Long,
            val hasMultipleFiles: Boolean,
            val autoCleanCache: Boolean,
        ) : State

        data class Error(val message: String) : State
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    @Volatile
    var autoCleanCache: Boolean = true

    @Volatile
    private var session: SessionManager? = null

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var cacheDir: File? = null

    @Volatile
    private var pendingSelection: CompletableDeferred<Int>? = null

    @Volatile
    private var currentTorrentInfo: TorrentInfo? = null

    @Volatile
    private var currentSelectableFiles: List<TorrentFileItem> = emptyList()

    @Volatile
    private var currentSubtitleCallback: ((name: String, file: File) -> Unit)? = null

    @Volatile
    private var currentReadyCallback: ((localUrl: String, fileName: String) -> Unit)? = null

    @Volatile
    private var currentSaveDir: File? = null

    @Volatile
    private var activeSwitchRequested: Int = -1

    private val stopFlag = AtomicBoolean(false)
    private val lastSeekOffset = AtomicLong(-1L)
    private val httpPool = Executors.newCachedThreadPool()

    fun isMagnetUri(raw: String): Boolean =
        raw.trim().startsWith("magnet:", ignoreCase = true)

    /** 是否为本地/分享的 .torrent 种子文件 URI */
    fun isTorrentUri(context: Context, raw: String): Boolean {
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || isMagnetUri(trimmed)) return false
        val uri = runCatching { Uri.parse(trimmed) }.getOrNull() ?: return false
        val path = (uri.lastPathSegment ?: uri.path ?: "").lowercase()
        if (path.endsWith(".torrent")) return true
        if (uri.scheme.equals("content", ignoreCase = true)) {
            val mime = runCatching { context.contentResolver.getType(uri) }.getOrNull().orEmpty()
            if (mime.equals("application/x-bittorrent", ignoreCase = true)) return true
        }
        return false
    }

    fun selectFile(fileIndex: Int) {
        pendingSelection?.complete(fileIndex)
    }

    /** 播放中复用当前会话弹出选集对话框 */
    fun openFilePicker() {
        val ti = currentTorrentInfo ?: return
        val files = currentSelectableFiles
        if (files.size < 2) return
        val deferred = CompletableDeferred<Int>()
        pendingSelection = deferred
        _state.value = State.SelectingFile(
            torrentName = ti.name().ifBlank { "磁力资源" },
            files = files,
        )
        scope.launch {
            runCatching {
                val chosen = deferred.await()
                pendingSelection = null
                activeSwitchRequested = chosen
            }
        }
    }

    /** 当前磁力缓存占用字节数 */
    fun cacheSizeBytes(context: Context): Long {
        val d = File(context.cacheDir, CACHE_DIR_NAME)
        if (!d.exists()) return 0L
        return d.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /** 立即清空磁力缓存目录 */
    fun clearCache(context: Context) {
        val d = File(context.cacheDir, CACHE_DIR_NAME)
        if (d.exists()) runCatching { d.deleteRecursively() }
    }

    @Synchronized
    fun start(
        context: Context,
        magnetUri: String,
        onSubtitleReady: ((name: String, file: File) -> Unit)? = null,
        onReady: (localUrl: String, fileName: String) -> Unit,
    ) {
        stopInternal(clearCache = autoCleanCache)
        stopFlag.set(false)
        lastSeekOffset.set(-1L)
        activeSwitchRequested = -1

        val dir = File(context.cacheDir, CACHE_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
        cacheDir = dir
        currentSaveDir = dir
        currentReadyCallback = onReady
        currentSubtitleCallback = onSubtitleReady
        val enrichedUri = enrichWithFallbackTrackers(magnetUri.trim())
        _state.value = State.Connecting(uri = enrichedUri)

        activeJob = scope.launch {
            try {
                runSession(dir, enrichedUri, null, onReady)
            } catch (_: CancellationException) {
                // 正常取消
            } catch (t: Throwable) {
                Log.e(TAG, "magnet stream failed", t)
                if (!stopFlag.get()) {
                    _state.value = State.Error(t.message ?: "磁力链接解析失败")
                }
            }
        }
    }

    /** 直接从本地 `.torrent` 种子字节启动边下边播（免等待 DHT 元数据） */
    @Synchronized
    fun startTorrentBytes(
        context: Context,
        torrentBytes: ByteArray,
        onSubtitleReady: ((name: String, file: File) -> Unit)? = null,
        onReady: (localUrl: String, fileName: String) -> Unit,
    ) {
        stopInternal(clearCache = autoCleanCache)
        stopFlag.set(false)
        lastSeekOffset.set(-1L)
        activeSwitchRequested = -1

        val dir = File(context.cacheDir, CACHE_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }
        cacheDir = dir
        currentSaveDir = dir
        currentReadyCallback = onReady
        currentSubtitleCallback = onSubtitleReady
        _state.value = State.Connecting(uri = "torrent", statusText = "正在解析本地种子文件…")

        activeJob = scope.launch {
            try {
                runSession(dir, null, torrentBytes, onReady)
            } catch (_: CancellationException) {
                // 正常取消
            } catch (t: Throwable) {
                Log.e(TAG, "torrent stream failed", t)
                if (!stopFlag.get()) {
                    _state.value = State.Error(t.message ?: "种子文件解析失败")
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
        pendingSelection?.cancel()
        pendingSelection = null
        activeSwitchRequested = -1
        currentTorrentInfo = null
        currentSelectableFiles = emptyList()
        currentReadyCallback = null
        currentSubtitleCallback = null
        activeJob?.cancel()
        activeJob = null
        runCatching { serverSocket?.close() }
        serverSocket = null
        val s = session
        session = null
        if (s != null) {
            runCatching { s.stop() }
        }
        if (clearCache) {
            cacheDir?.let { d ->
                runCatching {
                    if (d.exists()) d.deleteRecursively()
                }
            }
        }
    }

    private fun enrichWithFallbackTrackers(raw: String): String {
        val lower = raw.lowercase()
        val sb = StringBuilder(raw)
        for (tr in FALLBACK_TRACKERS) {
            val encoded = URLEncoder.encode(tr, "UTF-8")
            if (!lower.contains(encoded.lowercase()) && !lower.contains(tr.lowercase())) {
                sb.append("&tr=").append(encoded)
            }
        }
        return sb.toString()
    }

    private suspend fun runSession(
        saveDir: File,
        magnetUri: String?,
        rawTorrentBytes: ByteArray?,
        onReady: (localUrl: String, fileName: String) -> Unit,
    ) {
        val sp = SettingsPack().apply {
            setString(
                settings_pack.string_types.dht_bootstrap_nodes.swigValue(),
                "router.bittorrent.com:6881,dht.transmissionbt.com:6881,router.utorrent.com:6881,dht.aelitis.com:6881",
            )
            setBoolean(settings_pack.bool_types.enable_dht.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_lsd.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_upnp.swigValue(), true)
            setBoolean(settings_pack.bool_types.enable_natpmp.swigValue(), true)
            setInteger(settings_pack.int_types.connections_limit.swigValue(), 120)
        }

        val sm = SessionManager()
        sm.start(SessionParams(sp))
        session = sm

        val metadataBytes = rawTorrentBytes ?: sm.fetchMagnet(magnetUri!!, METADATA_TIMEOUT_SEC, saveDir)
        if (stopFlag.get()) return
        if (metadataBytes == null || metadataBytes.isEmpty()) {
            error("获取种子元数据超时，当前可能无做种节点")
        }

        val ti = TorrentInfo(metadataBytes)
        val candidates = buildSelectableFiles(ti)
        if (candidates.isEmpty()) error("种子内未找到可播放文件")

        currentTorrentInfo = ti
        currentSelectableFiles = candidates

        var targetIdx = if (candidates.size == 1) {
            candidates[0].index
        } else {
            val deferred = CompletableDeferred<Int>()
            pendingSelection = deferred
            _state.value = State.SelectingFile(
                torrentName = ti.name().ifBlank { "磁力资源" },
                files = candidates,
            )
            val chosen = deferred.await()
            pendingSelection = null
            chosen
        }

        if (stopFlag.get()) return

        val files = ti.files()
        val numFiles = files.numFiles()
        val subtitleIndices = findSubtitleFileIndices(ti)
        val deliveredSubtitles = mutableSetOf<Int>()

        val initPriorities = Array(numFiles) { idx ->
            when {
                idx == targetIdx -> Priority.DEFAULT
                idx in subtitleIndices -> Priority.TOP_PRIORITY
                else -> Priority.IGNORE
            }
        }
        sm.download(ti, saveDir, null, initPriorities, null, TorrentFlags.SEQUENTIAL_DOWNLOAD)
        val th = sm.find(ti.infoHash()) ?: error("未能启动磁力下载任务")
        th.setFlags(TorrentFlags.SEQUENTIAL_DOWNLOAD)

        while (!stopFlag.get()) {
            val nextSwitch = activeSwitchRequested
            if (nextSwitch >= 0) {
                activeSwitchRequested = -1
                targetIdx = nextSwitch
                runCatching { serverSocket?.close() }
                serverSocket = null
                lastSeekOffset.set(-1L)
            }

            val priorities = Array(numFiles) { idx ->
                when {
                    idx == targetIdx -> Priority.DEFAULT
                    idx in subtitleIndices -> Priority.TOP_PRIORITY
                    else -> Priority.IGNORE
                }
            }
            th.prioritizeFiles(priorities)
            runCatching { th.clearPieceDeadlines() }

            val fileName = files.fileName(targetIdx)
            val fileRelPath = files.filePath(targetIdx)
            val fileOffset = files.fileOffset(targetIdx)
            val fileSize = files.fileSize(targetIdx)
            val pieceLength = ti.pieceLength().toLong().coerceAtLeast(16_384L)
            val numPieces = ti.numPieces()
            val firstPiece = (fileOffset / pieceLength).toInt().coerceIn(0, numPieces - 1)
            val lastPiece = (((fileOffset + fileSize - 1L).coerceAtLeast(fileOffset)) / pieceLength).toInt().coerceIn(0, numPieces - 1)

            // 磁盘空间检查（低于 300MB 或小于文件本身大小时给出友好提示）
            val usable = runCatching { saveDir.usableSpace }.getOrDefault(Long.MAX_VALUE)
            if (usable < MIN_REQUIRED_FREE_BYTES) {
                error("设备可用存储空间不足（剩余 ${usable / (1024L * 1024L)} MB），请先清理空间")
            }
            val spaceWarning = if (usable < fileSize) {
                "剩余空间（${"%.1f".format(usable / (1024f * 1024f * 1024f))} GB）小于视频体积，建议边看边留意空间"
            } else null

            // 优先拉取文件头 3MB 与文件尾 1MB
            prioritizeRange(th, fileOffset, fileOffset + minOf(HEAD_PRIORITY_BYTES, fileSize), pieceLength, firstPiece, lastPiece, deadlineMs = 150)
            if (fileSize > HEAD_PRIORITY_BYTES + TAIL_PRIORITY_BYTES) {
                val tailStart = fileOffset + fileSize - TAIL_PRIORITY_BYTES
                prioritizeRange(th, tailStart, fileOffset + fileSize, pieceLength, firstPiece, lastPiece, deadlineMs = 300)
            }

            val targetFile = File(saveDir, fileRelPath)
            val port = startHttpProxy(
                targetFile = targetFile,
                fileName = fileName,
                fileSize = fileSize,
                fileOffset = fileOffset,
                pieceLength = pieceLength,
                firstPiece = firstPiece,
                lastPiece = lastPiece,
                handle = th,
            )
            val ext = fileName.substringAfterLast('.', "mp4").lowercase()
            val localUrl = "http://127.0.0.1:$port/stream.$ext"

            var readyNotified = false
            val bufferTarget = minOf(INITIAL_BUFFER_BYTES, fileSize)
            while (!stopFlag.get() && activeSwitchRequested < 0) {
                val st = th.status()
                val buffered = estimateHeadBufferedBytes(th, firstPiece, lastPiece, pieceLength, fileSize)
                val pct = (st.progress() * 100f).toInt().coerceIn(0, 100)

                // 检查已下完的内嵌字幕文件并自动回调挂载
                deliverReadySubtitles(ti, saveDir, th, pieceLength, subtitleIndices, deliveredSubtitles)

                if (!readyNotified) {
                    _state.value = State.Buffering(
                        fileName = fileName,
                        fileSize = fileSize,
                        progressPct = pct,
                        bufferedBytes = buffered,
                        peers = st.numPeers(),
                        downBytesPerSec = st.downloadRate().toLong(),
                        freeSpaceWarning = spaceWarning,
                    )
                    if (buffered >= bufferTarget && targetFile.exists() && targetFile.length() > 0L) {
                        readyNotified = true
                        _state.value = State.Ready(
                            localUrl = localUrl,
                            fileName = fileName,
                            fileSize = fileSize,
                            progressPct = pct,
                            peers = st.numPeers(),
                            downBytesPerSec = st.downloadRate().toLong(),
                            hasMultipleFiles = candidates.size > 1,
                            autoCleanCache = autoCleanCache,
                        )
                        onReady(localUrl, fileName)
                    }
                } else {
                    if (_state.value !is State.SelectingFile) {
                        _state.value = State.Ready(
                            localUrl = localUrl,
                            fileName = fileName,
                            fileSize = fileSize,
                            progressPct = pct,
                            peers = st.numPeers(),
                            downBytesPerSec = st.downloadRate().toLong(),
                            hasMultipleFiles = candidates.size > 1,
                            autoCleanCache = autoCleanCache,
                        )
                    }
                }
                delay(500)
            }
        }
    }

    private fun findSubtitleFileIndices(ti: TorrentInfo): List<Int> {
        val files = ti.files()
        val out = mutableListOf<Int>()
        for (i in 0 until files.numFiles()) {
            val ext = MediaFormats.extensionOfName(files.fileName(i))
            if (ext in SUBTITLE_EXTS && files.fileSize(i) in 1L..(5L * 1024L * 1024L)) {
                out.add(i)
            }
        }
        return out
    }

    private fun deliverReadySubtitles(
        ti: TorrentInfo,
        saveDir: File,
        handle: TorrentHandle,
        pieceLength: Long,
        subtitleIndices: List<Int>,
        delivered: MutableSet<Int>,
    ) {
        val cb = currentSubtitleCallback ?: return
        val files = ti.files()
        val numPieces = ti.numPieces()
        for (idx in subtitleIndices) {
            if (idx in delivered) continue
            val off = files.fileOffset(idx)
            val sz = files.fileSize(idx)
            val p0 = (off / pieceLength).toInt().coerceIn(0, numPieces - 1)
            val p1 = (((off + sz - 1L).coerceAtLeast(off)) / pieceLength).toInt().coerceIn(0, numPieces - 1)
            var allHave = true
            for (p in p0..p1) {
                if (!handle.havePiece(p)) {
                    allHave = false
                    break
                }
            }
            if (allHave) {
                val f = File(saveDir, files.filePath(idx))
                if (f.isFile && f.length() > 0L) {
                    delivered.add(idx)
                    // 优先挂一条最匹配或第一条字幕
                    cb(files.fileName(idx), f)
                    break
                }
            }
        }
    }

    private fun buildSelectableFiles(ti: TorrentInfo): List<TorrentFileItem> {
        val files = ti.files()
        val all = ArrayList<TorrentFileItem>(files.numFiles())
        for (i in 0 until files.numFiles()) {
            val name = files.fileName(i)
            val size = files.fileSize(i)
            val ext = MediaFormats.extensionOfName(name)
            all.add(
                TorrentFileItem(
                    index = i,
                    name = name,
                    sizeBytes = size,
                    isVideo = MediaFormats.isSupportedVideoExtension(ext),
                ),
            )
        }
        val videos = all.filter { it.isVideo }.sortedByDescending { it.sizeBytes }
        return if (videos.isNotEmpty()) videos else all.sortedByDescending { it.sizeBytes }
    }

    private fun prioritizeRange(
        handle: TorrentHandle,
        startByte: Long,
        endByte: Long,
        pieceLength: Long,
        firstPiece: Int,
        lastPiece: Int,
        deadlineMs: Int,
    ) {
        val pStart = (startByte / pieceLength).toInt().coerceIn(firstPiece, lastPiece)
        val pEnd = ((endByte - 1L).coerceAtLeast(startByte) / pieceLength).toInt().coerceIn(firstPiece, lastPiece)
        for (p in pStart..pEnd) {
            runCatching {
                handle.piecePriority(p, Priority.TOP_PRIORITY)
                handle.setPieceDeadline(p, deadlineMs + (p - pStart) * 45)
            }
        }
    }

    private fun estimateHeadBufferedBytes(
        handle: TorrentHandle,
        firstPiece: Int,
        lastPiece: Int,
        pieceLength: Long,
        fileSize: Long,
    ): Long {
        var count = 0L
        val maxCheck = minOf(lastPiece, firstPiece + 16)
        for (p in firstPiece..maxCheck) {
            if (handle.havePiece(p)) count++
        }
        return minOf(count * pieceLength, fileSize)
    }

    private fun startHttpProxy(
        targetFile: File,
        fileName: String,
        fileSize: Long,
        fileOffset: Long,
        pieceLength: Long,
        firstPiece: Int,
        lastPiece: Int,
        handle: TorrentHandle,
    ): Int {
        val ss = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        serverSocket = ss
        val port = ss.localPort
        val mime = guessMime(fileName)

        httpPool.execute {
            while (!stopFlag.get() && !ss.isClosed) {
                val client = runCatching { ss.accept() }.getOrNull() ?: break
                httpPool.execute {
                    serveClient(
                        socket = client,
                        targetFile = targetFile,
                        mime = mime,
                        fileSize = fileSize,
                        fileOffset = fileOffset,
                        pieceLength = pieceLength,
                        firstPiece = firstPiece,
                        lastPiece = lastPiece,
                        handle = handle,
                    )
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
        fileOffset: Long,
        pieceLength: Long,
        firstPiece: Int,
        lastPiece: Int,
        handle: TorrentHandle,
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

                // 优化 2：跳转超过 512KB 时先清空旧分片 Deadline，避免拖拽抢带宽
                val prev = lastSeekOffset.getAndSet(start)
                if (prev >= 0L && kotlin.math.abs(start - prev) > 512L * 1024L) {
                    runCatching { handle.clearPieceDeadlines() }
                }
                prioritizeRange(
                    handle = handle,
                    startByte = fileOffset + start,
                    endByte = fileOffset + minOf(start + SEEK_AHEAD_BYTES, fileSize),
                    pieceLength = pieceLength,
                    firstPiece = firstPiece,
                    lastPiece = lastPiece,
                    deadlineMs = 80,
                )

                val waitStart = System.currentTimeMillis()
                while (!targetFile.exists() && !stopFlag.get() && System.currentTimeMillis() - waitStart < 30_000L) {
                    Thread.sleep(100)
                }
                if (!targetFile.exists() || stopFlag.get()) return

                RandomAccessFile(targetFile, "r").use { raf ->
                    raf.seek(start)
                    val buf = ByteArray(64 * 1024)
                    var pos = start
                    while (pos <= end && !stopFlag.get()) {
                        val absByte = fileOffset + pos
                        val pieceIdx = (absByte / pieceLength).toInt().coerceIn(firstPiece, lastPiece)
                        if (!handle.havePiece(pieceIdx)) {
                            prioritizeRange(
                                handle = handle,
                                startByte = absByte,
                                endByte = minOf(absByte + SEEK_AHEAD_BYTES, fileOffset + fileSize),
                                pieceLength = pieceLength,
                                firstPiece = firstPiece,
                                lastPiece = lastPiece,
                                deadlineMs = 50,
                            )
                            var waited = 0
                            while (!handle.havePiece(pieceIdx) && !stopFlag.get() && waited < 60_000) {
                                Thread.sleep(120)
                                waited += 120
                            }
                            if (!handle.havePiece(pieceIdx) || stopFlag.get()) break
                        }
                        val toRead = minOf(buf.size.toLong(), end - pos + 1L).toInt()
                        val read = raf.read(buf, 0, toRead)
                        if (read <= 0) {
                            Thread.sleep(80)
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

    private fun guessMime(fileName: String): String = when (MediaFormats.extensionOfName(fileName)) {
        "mkv" -> "video/x-matroska"
        "webm" -> "video/webm"
        "mov" -> "video/quicktime"
        "avi" -> "video/x-msvideo"
        "ts", "m2ts", "mts" -> "video/mp2t"
        "flv" -> "video/x-flv"
        else -> "video/mp4"
    }
}
