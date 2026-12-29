package com.example.vr

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

import com.example.R
import android.media.MediaDataSource
import jcifs.smb.SmbFile
import jcifs.smb.SmbRandomAccessFile

/**
 * v126：实时 AI 字幕引擎（方案文档「AI 字幕集成播放器」P0+P1）。
 *
 * ## 与原有「整片转写」的区别
 * 原流程是「整片跑完再写 `_asr.srt`」（v127 已移除该链路）；文档明确指出这条路
 * 「每次都要等全片跑完，且拖动进度条要重新解析文件」。本引擎改为**边播边生成**：
 * 后台按游标前方 10–15 秒滚动预读，识别结果直接进内存缓存，播放头取用。
 *
 * ## 三个关键设计（对应文档要求）
 * 1. **独立音频解码（AudioTee）**：另开一套 MediaExtractor + MediaCodec 解码同一文件，
 *    与播放器解耦，互不干扰，且可以超前解码。不走 AudioSink 旁路（文档评价：
 *    与播放耦合，拖动时易出错）。
 * 2. **时间戳来自音频 PTS，不是 VAD 累计时长**。独立解码流的起始 PTS 通常不为 0
 *    （尤其 seek 后从关键帧开始解），因此每次窗口都用**首个输出样本的 PTS** 做基准，
 *    再叠加段内偏移，避免整片字幕错位。
 * 3. **稀疏缓存 + 每帧 O(log n) 查询**：见 [SubtitleCache]。
 *
 * ## 线程模型（文档 8.2）
 * - 预读线程：本类的 `scope`（`Dispatchers.Default`）负责解码→VAD→ASR，是 CPU 大户；
 * - 渲染/主线程：只做 `cache.find()` 查询，极轻量；
 * - ASR 既不跑主线程也不跑播放线程。
 *
 * ## 内存
 * 文档实测纯 ASR 约 260–290MB（SenseVoice int8 约 234MB 占大头），无需 largeHeap。
 * 模型与 native 资源在 [stop] 时释放。
 */
class RealtimeSubtitleEngine(private val context: Context) {

    companion object {
        private const val TAG = "RealtimeSubtitle"

        // 单一来源：与 AudioTee 共用 ASR_SAMPLE_RATE（定义见 AudioTee.kt），
        // 两处各写一份 16000 会在改动时静默错位，导致字幕时间轴整体偏移。
        private const val SAMPLE_RATE = ASR_SAMPLE_RATE

        // VAD（能量法）：与 v122 离线引擎保持一致的判据
        private const val VAD_RMS_THRESHOLD = 0.008f
        private const val SPLIT_SILENCE_MS = 700L
        private const val MIN_SEGMENT_MS = 300L
        private const val MAX_SEGMENT_MS = 25_000L

        /**
         * 单次解码窗口（v2.0.135：20s → 60s）。
         * decodeWindow 每次都要 seekTo 最近关键帧重解，关键帧间隔常见 5–10s，
         * 窗口越小平摊的冗余解码越多（20s 窗口浪费可达 1/3）。60s 窗口把
         * seek/flush/VAD-reset 固定开销摊薄 3 倍，实测显著提升生成吞吐；
         * 且当前点附近（priority 1，cursor-5s~cursor+lookahead）仍按实际缺口
         * 长度处理，不受窗口变大影响。
         */
        private const val DECODE_WINDOW_MS = 60_000L
        /** 尚未产出任何字幕时的首窗上限（20s），加速首条字幕出现 */
        private const val FIRST_WINDOW_MS = 20_000L
        /** 逐句流式上屏时全量快照回调的最小合并间隔（ms），首句立即回调 */
        private const val SNAPSHOT_NOTIFY_INTERVAL_MS = 250L

        /** 预读窗口（文档推荐 10–15 秒）：太短会被偶发卡顿打断，太长拖动后做无用功 */
        private const val LOOKAHEAD_DEFAULT_MS = 12_000L
        private const val LOOKAHEAD_NARROW_MS = 5_000L   // 热节流时收窄
        private const val LOOKAHEAD_RELAXED_MS = 20_000L // 充电中放宽

        /**
         * v127e：播放点**前方**的回补余量。
         * 用户从任意位置开始播、或向前小跳时，前 5 秒往往没有字幕（那个位置之前
         * 还没生成过），所以每次游标移动都把 [cursor-5s, cursor] 也纳入高优先区间。
         */
        private const val BACKFILL_BEFORE_MS = 5_000L

        // 长句切分（对齐项目 SRT 14 字/行口径：2 行约 28 字，这里留紧一些到 20）
        // v127b：原 40 字 / 8 秒太宽松，实际字幕常占满两行且停留过久，用户体验偏"太长"。
        private const val MAX_CUE_CHARS = 20
        private const val MAX_CUE_MS = 5000L
        private const val MIN_SPLIT_CHARS = 8
        private const val MIN_PIECE_MS = 800L

        /** v127：Silero VAD 模型（内置 assets，629KB，MIT 许可） */
        private const val VAD_MODEL_ASSET = "silero_vad.onnx"
        private const val VAD_MODEL_NAME = "silero_vad.onnx"
    }

    /** 回调到 UI（主线程语义由调用方保证，这里只做数据投递） */
    interface Listener {
        /** 缓存有更新，[cues] 是完整有序快照，可直接喂给字幕渲染 */
        fun onCuesUpdated(cues: List<SubtitleCue>)
        /** 状态提示（加载中 / 无音轨 / 未检测到语音 / 已暂停预读…） */
        fun onStatus(message: String)
    }

    /** 段级识别器抽象：屏蔽 sherpa-onnx（SenseVoice/Qwen3）与 Vosk 的接口差异 */
    interface SegmentRecognizer {
        /** 识别一段 16kHz 单声道 PCM，返回文本（可能为空） */
        fun recognize(samples: FloatArray): String
        fun release()
    }

    /**
     * 自带 VAD 与时间戳的流式窗口识别器（如 TinyASR）：
     * 实现此接口后，引擎会**彻底跳过外层 `sherpa-onnx` Silero VAD**，消除双重 VAD 的性能损耗与吞尾字问题。
     */
    interface StreamingSegmentRecognizer : SegmentRecognizer {
        /** 直接输入连续 16kHz 单声道 PCM，回调带绝对时间戳（已叠加 [ptsBaseMs]）的字幕条。 */
        fun recognizeWindow(
            samples: FloatArray,
            ptsBaseMs: Long,
            onCues: (List<SubtitleCue>) -> Unit,
        )
    }

    /** 由 UI 层实现：负责准备模型并构造识别器（模型管理不属于本引擎职责） */
    fun interface RecognizerFactory {
        /** 在 IO 线程调用；返回 null 表示模型不可用 */
        suspend fun create(): SegmentRecognizer?
    }

    val cache = SubtitleCache()

    /** v2.9.2：直播流与网络流旁路音频接收器（供 Media3 TeeAudioProcessor 注入） */
    val liveAudioFeed = LiveAudioFeed()

    @Volatile var isRunning = false
        private set

    /** 播放头位置（毫秒），由 UI 在播放位置推进时更新 */
    @Volatile private var cursorMs = 0L

    /** 已生成到的位置（毫秒）——预读调度据此决定下一步解哪里 */
    @Volatile private var generatedUpToMs = 0L

    /** 是否正在拖动进度条（拖动期间暂停预读，避免做无用功） */
    @Volatile private var isScrubbing = false

    @Volatile private var lookaheadMs = LOOKAHEAD_DEFAULT_MS

    /** 是否有音轨（无音轨时直接禁用，文档第十章） */
    @Volatile var hasAudioTrack = true
        private set

    /** 是否识别到过任何语音（用于"纯音乐"提示，避免静默失败） */
    @Volatile private var producedAnyCue = false

    /** v127b：媒体总时长（毫秒，0=未知），供 UI 计算实时字幕生成进度 */
    @Volatile var durationMs: Long = 0L
        private set

    /** v127b：实时字幕已生成到的位置（毫秒），供 UI 显示进度 */
    @Volatile var generatedMs: Long = 0L
        private set

    /** v127b：全片是否已生成完（到达媒体末尾） */
    @Volatile var isFullyGenerated = false
        private set

    private var scope: CoroutineScope? = null
    private var job: Job? = null
    private var listener: Listener? = null

    /**
     * v2.0.136：引擎代际号。每次 [start]/[stop] 递增；协程启动时捕获自己的代际，
     * 循环每轮与窗口处理完成后校验，代际不等（说明已被新一代取代）立即退出且
     * **不再写任何共享状态**。解决实测问题：stop() 是协作式取消，旧协程卡在
     * 4~6.5s 的 60s 长窗口里退不出来，而 start() 已启动新协程——两个预读循环
     * 并发读写同一份 scannedRanges，导致同一窗口重复识别 2~3 遍、进度倒跳、
     * 调度状态损坏（logcat 15:37:54 实证）。
     */
    @Volatile private var generation = 0L

    /** v2.0.136：scannedRanges 的访问锁（多代协程可能短暂并发，ArrayList 非线程安全） */
    private val scanLock = Any()

    /**
     * v127：native 资源（识别器 / VAD / 解码器）**只在启动协程内部持有与释放**。
     *
     * 曾经把它们放在字段里、由 [stop] 直接 release，结果实测 native abort：
     *     Abort message: 'FORTIFY: pthread_mutex_lock called on a destroyed mutex'
     * 原因是 stop() 在主线程释放时，预读线程（DefaultDispatcher）可能正在识别——
     * 对象被销毁后仍被使用。播放中切换媒体/引擎/开关都会走 stop → start，很容易撞上。
     *
     * 因此这里不做任何跨线程释放：stop() 只负责取消，释放交给持有资源的协程在
     * finally 中执行（取消是协作式的，会等当前 native 调用返回后才进入 finally）。
     */

    /** 启动实时字幕。[mediaUri] 支持 content://（相册）与 file://，同时支持直播流/网络流 */
    fun start(
        mediaUri: Uri,
        factory: RecognizerFactory,
        listener: Listener,
        isLiveStream: Boolean = false
    ) {
        if (isRunning) stop()
        generation++                      // v2.0.136：让尚未退出的旧代协程尽快自灭
        val myGen = generation
        this.listener = listener
        currentUri = mediaUri
        currentFactory = factory
        isCurrentLiveStream = isLiveStream
        cache.clear()
        clearScanned()
        producedAnyCue = false
        failedNotified = false
        generatedUpToMs = 0L
        cursorMs = 0L
        hasAudioTrack = true
        durationMs = 0L
        generatedMs = 0L
        isFullyGenerated = false

        val s = CoroutineScope(Dispatchers.Default + SupervisorJob())
        scope = s
        isRunning = true
        listener.onStatus(context.getString(R.string.rt_preparing))

        job = s.launch {
            // native 资源全部在本协程内创建与释放（见上方字段处的说明）：
            // 若改由 stop() 跨线程释放，会与正在执行的识别撞车，触发
            // "pthread_mutex_lock called on a destroyed mutex" 的 native abort。
            var rec: SegmentRecognizer? = null
            var vad: com.k2fsa.sherpa.onnx.Vad? = null
            var teeLocal: AudioTee? = null
            try {
                // 1) 准备识别模型（可能触发下载/加载，耗时较长）
                rec = try {
                    factory.create()
                } catch (e: Exception) {
                    Log.e(TAG, "recognizer create failed", e)
                    null
                }
                if (rec == null) {
                    listener.onStatus(context.getString(R.string.rt_unavailable))
                    isRunning = false
                    return@launch
                }

                // 2) 准备 VAD：若识别器自带流式 VAD（如 TinyASR），直接跳过外层 Silero VAD，避免双重 VAD 浪费与吞字
                vad = if (rec is StreamingSegmentRecognizer) {
                    Log.i(TAG, "识别器自带流式 VAD，跳过外层 sherpa-onnx Silero VAD")
                    null
                } else {
                    tryCreateSileroVad()
                }

                // 3) 直播流或显式要求旁路取音：直接启动 LiveAudioFeed 旁路音频抓取循环
                if (isLiveStream) {
                    Log.i(TAG, "检测到直播流模式，启动 LiveAudioFeed 旁路音频抓取循环")
                    liveAudioLoop(liveAudioFeed, rec, vad, myGen)
                    return@launch
                }

                // 4) 打开独立音频解码器（AudioTee）
                val t = AudioTee(context, mediaUri)
                when (val r = t.open()) {
                    is AudioTee.AudioTeeOpenResult.Success -> {
                        teeLocal = t
                        durationMs = t.durationMs
                        listener.onStatus(context.getString(R.string.rt_started))
                    }
                    is AudioTee.AudioTeeOpenResult.NoTrack -> {
                        // 仅「真无音轨」才置 false，避免把编码/IO 失败也误判成无音轨（审查 #4）
                        hasAudioTrack = false
                        listener.onStatus(context.getString(R.string.rt_no_audio))
                        isRunning = false
                        return@launch
                    }
                    is AudioTee.AudioTeeOpenResult.UnsupportedCodec -> {
                        listener.onStatus(context.getString(R.string.rt_audio_unsupported_codec, r.mime))
                        isRunning = false
                        return@launch
                    }
                    is AudioTee.AudioTeeOpenResult.IoFailed -> {
                        val scheme = mediaUri.scheme?.lowercase()
                        if (scheme == "http" || scheme == "https" || scheme == "rtsp" || scheme == "rtmp") {
                            Log.i(TAG, "网络流 AudioTee IO 失败，降级切换为 LiveAudioFeed 旁路音频抓取")
                            liveAudioLoop(liveAudioFeed, rec, vad, myGen)
                            return@launch
                        }
                        listener.onStatus(context.getString(R.string.rt_audio_io_failed))
                        isRunning = false
                        return@launch
                    }
                    is AudioTee.AudioTeeOpenResult.RemuxFailed -> {
                        listener.onStatus(context.getString(R.string.rt_audio_remux_failed, r.code))
                        isRunning = false
                        return@launch
                    }
                    // 直播清单没有终点，无法重封装成整段音频 → 自动无缝降级切换为 LiveAudioFeed 旁路抓取
                    is AudioTee.AudioTeeOpenResult.LiveUnsupported -> {
                        Log.i(TAG, "AudioTee 检测到直播流清单（LiveUnsupported），自动切换为 LiveAudioFeed 旁路抓取")
                        liveAudioLoop(liveAudioFeed, rec, vad, myGen)
                        return@launch
                    }
                }

                // 5) 预读主循环
                prefetchLoop(t, rec, vad, myGen)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "prefetch loop ended: ${e.message}")
            } finally {
                // 取消后仍要释放 native 资源，因此用 NonCancellable 包裹；
                // 此时预读已停止（取消是协作式的，会等当前 native 调用返回），不会并发。
                withContext(NonCancellable) {
                    try { liveAudioFeed.stop() } catch (_: Exception) {}
                    try { teeLocal?.close() } catch (_: Exception) {}
                    try { vad?.release() } catch (_: Exception) {}
                    try { rec?.release() } catch (_: Exception) {}
                }
                isRunning = false
            }
        }
    }

    /**
     * v127e：重新生成字幕（字幕悬浮窗的「重新生成」按钮）。
     *
     * 清空缓存与已扫描记录后按当前播放点重新走一遍优先级调度：
     * 先补当前点前 5 秒与之后的部分，再补齐其余，因此点一下很快就能看到
     * 当前位置的字幕，而不用等全片跑完。
     */
    fun restart() {
        val uri = currentUri ?: return
        val factory = currentFactory ?: return
        val l = listener ?: return
        Log.i(TAG, "重新生成字幕：从 ${cursorMs}ms 开始, live=$isCurrentLiveStream")
        start(uri, factory, l, isCurrentLiveStream)
    }

    /** 播放位置推进（UI 每 200ms 左右调用一次即可） */
    fun updateCursor(positionMs: Long) {
        cursorMs = positionMs
    }

    /** 拖动进度条开始/结束：拖动期间暂停预读 */
    fun setScrubbing(scrubbing: Boolean) {
        isScrubbing = scrubbing
    }

    /**
     * Seek 处理（v2.0.135 重写）：
     * **只更新播放头，不清任何缓存/扫描记录。**
     *
     * v2.0.134 及之前会 invalidateAfter(target+lookahead) 清掉前沿之后的字幕，
     * 实测（MuMu logcat）生成速度仅 ≈1x 实时：清掉后播放头 12 秒内必然追上
     * 生成前沿，此后一直处于"未生成区间"——这就是"拖动/切场景后字幕放一会儿
     * 就消失"的真正根因。而 seek 后前方已生成的字幕依然正确（音频没变），
     * 清掉再按 1x 速度补回纯属浪费。故：往回拖，旧字幕仍在（瞬时命中）；
     * 往前拖，前沿字幕直接可用。真正需要全量清空的只有换媒体（start 已做）。
     */
    fun onSeek(targetMs: Long) {
        cursorMs = targetMs
        Log.i(TAG, "seek → ${targetMs}ms, 缓存保留 ${cache.size()} 条，已覆盖 ${scannedMs()}ms")
    }

    /**
     * v2.6.24（直播 P3）：**丢弃已生成的全部字幕**，从当前位置重新产出。
     *
     * 只用于直播的位置剧烈跳变（重连 / 切码率 / 追回实时边缘）：
     * 与点播的 [onSeek] 刻意相反 —— 点播的音频没变，旧字幕照样正确、清掉是纯浪费；
     * 直播跳变意味着**内容换了一段**，旧 cue 留着只会跟新段落的识别结果混在一起。
     *
     * ⚠️ 只清缓存与扫描记录，不动解码协程：直播下这条链路本就常常打不开
     *    （AudioTee 基于 MediaExtractor，见类注释），重启反而更容易踩 native 竞态。
     */
    fun dropAllCues() {
        cache.clear()
        clearScanned()
        generatedUpToMs = 0L
        Log.i(TAG, "直播跳变 → 清空已生成字幕，从 ${cursorMs}ms 重新开始")
    }

    fun stop() {
        isRunning = false
        generation++   // v2.0.136：旧代协程在当前窗口处理完后立即自灭，不再写共享状态
        liveAudioFeed.stop()
        // 只取消，不在这里释放 native 资源：释放由持有它们的协程在 finally 中完成，
        // 否则会与正在执行的识别并发，触发 native abort（见字段处说明）。
        job?.cancel()
        job = null
        scope?.cancel()
        scope = null
        listener = null
    }

    /** 当前应显示的字幕（渲染路径每帧调用，O(log n)） */
    fun currentCue(positionMs: Long): SubtitleCue? = cache.find(positionMs)

    // ==================== 预读循环 ====================

    /**
     * v127e：预读调度 —— **自动全局生成，按优先级推进**。
     *
     * 优先级（用户要求 + 体验考量）：
     *  1. 当前播放点附近：[cursor-5s, cursor+lookahead]。
     *     前 5 秒是刻意的「回补」——从任意位置起播、或向前小跳时，那个位置此前
     *     没生成过字幕，不补的话跳过去就是一片空白。
     *  2. 当前点之后：从 [cursor+lookahead] 顺序推进到片尾。
     *  3. 其他：回头把片头到 [cursor-5s] 的缺口补齐。
     * 三段都没有缺口时说明全片已覆盖 → 置 [isFullyGenerated] 并停止空转。
     *
     * 已扫描区间用 [scannedRanges] 记录（合并相邻），因此 seek 后不会重复解码
     * 已生成的段落，只补真正的缺口。
     */
    private suspend fun prefetchLoop(
        t: AudioTee,
        r: SegmentRecognizer,
        vad: com.k2fsa.sherpa.onnx.Vad?,
        myGen: Long
    ) {
        while (currentCoroutineContext().isActive) {
            // v2.0.136：已被新一代引擎取代 → 立即退出，不再读写任何共享状态
            if (myGen != generation) return
            if (isScrubbing) {
                delay(300)
                continue
            }

            val total = durationMs
            // 时长未知时给一个足够大的推进上限（解码到流末尾会自然结束）
            val endMs = if (total > 0L) total else cursorMs + DECODE_WINDOW_MS * 30

            val gap = nextUnscannedRange(endMs)
            if (gap == null) {
                // 全片已覆盖（scannedRanges + failedRanges 合计覆盖完整时长）。
                // v2.4.23：只有失败窗口也为空时，才算真正全部生成成功；
                // 否则提示用户哪些时段未能生成，且 isFullyGenerated 保持 false。
                if (failedRanges.isEmpty()) {
                    if (!isFullyGenerated) {
                        isFullyGenerated = true
                        listener?.onStatus(context.getString(R.string.rt_all_done, cache.size()))
                    }
                } else if (!failedNotified) {
                    failedNotified = true
                    listener?.onStatus(
                        context.getString(R.string.rt_partial_failed, failedRanges.size)
                    )
                }
                delay(500)
                continue
            }

            val t0 = System.currentTimeMillis()
            val winFrom = gap.first
            val winTo = gap.last + 1   // 半开区间

            // v2.4.23：失败窗口不得标记已扫描（审查 #1）。
            // 最多重试 2 次（共 3 次尝试）；成功/空 → 标记已扫描并继续；
            // 仍失败 → 记入 failedRanges，不再重试（由 nextUnscannedRange 视为已覆盖）。
            var attempts = 0
            var result: WindowProcessResult = WindowProcessResult.Failed(Exception("unused"))
            var done = false
            while (attempts < 3) {
                attempts++
                result = try {
                    processWindow(t, r, vad, winFrom, winTo, myGen)
                } catch (e: Exception) {
                    Log.w(TAG, "窗口 ${winFrom}~${winTo}ms 处理抛异常（第${attempts}次）: ${e.message}")
                    WindowProcessResult.Failed(e)
                }
                when (result) {
                    is WindowProcessResult.Success, is WindowProcessResult.Empty -> { done = true; break }
                    is WindowProcessResult.Failed -> { /* 进入下一轮重试 */ }
                }
            }

            // v2.0.136：窗口处理（可达数秒）期间若引擎已被重启，本代已过期——
            // 直接退出，不能把本代窗口标记为已扫描/失败，否则会污染新一代的调度。
            if (myGen != generation) return

            if (done) {
                markScanned(winFrom, winTo)
                Log.i(
                    TAG,
                    "窗口 ${winFrom}~${winTo}ms 完成，耗时 ${System.currentTimeMillis() - t0}ms，" +
                        "缓存 ${cache.size()} 条，已覆盖 ${scannedMs()}/${if (total > 0) total else -1}ms"
                )
            } else {
                recordFailed(winFrom, winTo)
                Log.w(
                    TAG,
                    "窗口 ${winFrom}~${winTo}ms 重试 ${attempts} 次仍失败，记入 failedRanges：" +
                        (result as? WindowProcessResult.Failed)?.error?.message
                )
            }

            generatedMs = scannedMs() + failedMs()
            if (total > 0L && generatedMs < total) isFullyGenerated = false

            // 状态文案
            if (total > 0L) {
                val pct = (generatedMs * 100 / total).coerceIn(0L, 100L)
                // 播了 20 秒还没有任何语音：给明确反馈而不是静默失败（文档第十章）
                listener?.onStatus(
                    if (!producedAnyCue && scannedMs() > 20_000L && cache.size() == 0)
                        context.getString(R.string.rt_no_speech)
                    else context.getString(R.string.rt_generating_pct, pct, fmt(generatedMs), fmt(total))
                )
            } else {
                listener?.onStatus(context.getString(R.string.rt_generating_to, fmt(generatedMs)))
            }
        }
    }

    /**
     * 直播流/网络流实时音频抓取循环（基于 [LiveAudioFeed] + [TeeAudioProcessor]）。
     *
     * 特点：
     * 1. 旁路消费 ExoPlayer 解码后的 16kHz PCM，无需依赖 MediaExtractor（解决 LiveUnsupported 卡点）；
     * 2. Silero VAD 固定 512 样本步进，一旦检测到语音断句立即调用 ASR 识别；
     * 3. 产生的新字幕平滑排布在当前播放进度附近（展示至少 3.5 秒），供 SubtitleOverlay 与 AI 弹幕实时消费；
     * 4. 严格内存与协程代际控制。
     */
    private suspend fun liveAudioLoop(
        feed: LiveAudioFeed,
        r: SegmentRecognizer,
        vad: com.k2fsa.sherpa.onnx.Vad?,
        myGen: Long
    ) {
        feed.start()
        listener?.onStatus(context.getString(R.string.rt_live_stream_active))
        var lastEmittedEndMs = 0L
        val clockStart = System.currentTimeMillis()
        // 使用原始 FloatArray 避免 VAD 缺失时的大量装箱分配
        val energyBuf = FloatArray(SAMPLE_RATE * 2)
        var energyPos = 0

        try {
            while (currentCoroutineContext().isActive) {
                if (myGen != generation) return
                val chunk = feed.receiveChunk() ?: break

                if (r is StreamingSegmentRecognizer) {
                    for (v in chunk) {
                        if (energyPos < energyBuf.size) energyBuf[energyPos++] = v
                    }
                    if (energyPos >= energyBuf.size) {
                        val samples = energyBuf.copyOf()
                        energyPos = 0
                        val cur = if (cursorMs > 0L) cursorMs else (System.currentTimeMillis() - clockStart)
                        val winBaseMs = (cur - 2200L).coerceAtLeast(0L)
                        try {
                            r.recognizeWindow(samples, winBaseMs) { rawCues ->
                                if (myGen != generation || rawCues.isEmpty()) return@recognizeWindow
                                val anchored = mutableListOf<SubtitleCue>()
                                for (c in rawCues) {
                                    val segDur = (c.endTimeMs - c.startTimeMs).coerceAtLeast(1000L)
                                    val startMs = (cur - 300L).coerceAtLeast(0L)
                                    val endMs = startMs + maxOf(3500L, segDur)
                                    lastEmittedEndMs = endMs
                                    for (p in splitLongSentence(c.text, startMs, endMs)) {
                                        anchored.add(SubtitleCue(cache.size() + anchored.size + 1, p.startMs, p.endMs, p.text))
                                    }
                                }
                                if (anchored.isNotEmpty()) {
                                    producedAnyCue = true
                                    cache.putAll(anchored)
                                    listener?.onCuesUpdated(cache.snapshot())
                                }
                            }
                        } catch (e: Exception) {
                            Log.w(TAG, "live streaming recognize failed: ${e.message}")
                        }
                        if (myGen != generation) return
                    }
                } else if (vad != null) {
                    vad.acceptWaveform(chunk)
                    while (!vad.empty()) {
                        val seg = vad.front()
                        val text = try {
                            r.recognize(seg.samples)
                        } catch (e: Exception) {
                            Log.w(TAG, "live segment recognize failed: ${e.message}")
                            ""
                        }
                        vad.pop()

                        if (myGen != generation) return

                        if (text.isNotBlank()) {
                            val segDurationMs = (seg.samples.size * 1000L / SAMPLE_RATE).coerceAtLeast(1000L)
                            val cur = if (cursorMs > 0L) cursorMs else (System.currentTimeMillis() - clockStart)
                            val displayDuration = maxOf(3500L, segDurationMs)
                            // 始终锚定在当前直播播放位置附近，防止连续快语速把字幕推到未来几十秒导致屏幕上不显示
                            val startMs = (cur - 300L).coerceAtLeast(0L)
                            val endMs = startMs + displayDuration
                            lastEmittedEndMs = endMs

                            val cues = mutableListOf<SubtitleCue>()
                            for (p in splitLongSentence(text, startMs, endMs)) {
                                cues.add(SubtitleCue(cache.size() + cues.size + 1, p.startMs, p.endMs, p.text))
                            }
                            if (cues.isNotEmpty()) {
                                producedAnyCue = true
                                cache.putAll(cues)
                                listener?.onCuesUpdated(cache.snapshot())
                            }
                        }
                    }
                } else {
                    for (v in chunk) {
                        if (energyPos < energyBuf.size) energyBuf[energyPos++] = v
                    }
                    if (energyPos >= energyBuf.size) {
                        val samples = energyBuf.copyOf()
                        energyPos = 0
                        val text = try { r.recognize(samples) } catch (_: Exception) { "" }
                        if (myGen != generation) return
                        if (text.isNotBlank()) {
                            val cur = if (cursorMs > 0L) cursorMs else (System.currentTimeMillis() - clockStart)
                            val startMs = (cur - 300L).coerceAtLeast(0L)
                            val endMs = startMs + 3500L
                            lastEmittedEndMs = endMs
                            val cue = SubtitleCue(cache.size() + 1, startMs, endMs, text.trim())
                            producedAnyCue = true
                            cache.put(cue)
                            listener?.onCuesUpdated(cache.snapshot())
                        }
                    }
                }
            }
        } finally {
            feed.stop()
        }
    }

    // ==================== 已扫描区间管理 ====================

    /**
     * 选出下一个待处理区间（长度约一个解码窗口），按上述优先级。
     * 返回 null 表示三段都没有缺口。
     */
    private fun nextUnscannedRange(endMs: Long): LongRange? = synchronized(scanLock) {
        val cur = cursorMs
        val nearStart = (cur - BACKFILL_BEFORE_MS).coerceAtLeast(0L)
        val nearEnd = (cur + lookaheadMs).coerceAtMost(endMs)

        // 1) 当前点附近（含前方 5 秒回补，天然 ≤ ~17-25s）
        firstGapIn(nearStart, nearEnd, minOf(FIRST_WINDOW_MS, DECODE_WINDOW_MS))?.let { return@synchronized it }
        // 2) 当前点之后（尚未产出任何字幕时先用 20s 首窗快速出字，之后用 60s 吞吐窗）
        val aheadWin = if (!producedAnyCue) FIRST_WINDOW_MS else DECODE_WINDOW_MS
        firstGapIn(nearEnd, endMs, aheadWin)?.let { return@synchronized it }
        // 3) 其他：片头 → 当前点前
        firstGapIn(0L, nearStart, DECODE_WINDOW_MS)?.let { return@synchronized it }
        return@synchronized null
    }

    /** 在 [fromMs, toMs) 内找第一个未被扫描的子区间（长度 ≤ [maxWindowMs]） */
    private fun firstGapIn(fromMs: Long, toMs: Long, maxWindowMs: Long = DECODE_WINDOW_MS): LongRange? = synchronized(scanLock) {
        if (fromMs >= toMs) return@synchronized null
        var pos = fromMs
        var guard = 0
        while (pos < toMs && guard++ < 10_000) {
            val hit = scannedRanges.firstOrNull { pos >= it.first && pos <= it.last }
                ?: failedRanges.firstOrNull { pos >= it.first && pos <= it.last }
            if (hit == null) {
                val len = minOf(maxWindowMs, toMs - pos)
                if (len <= 0L) return@synchronized null
                return@synchronized (pos until (pos + len))
            }
            pos = hit.last + 1
        }
        return@synchronized null
    }

    /** 标记区间已扫描（合并相邻/重叠区间，保持按起点有序） */
    private fun markScanned(fromMs: Long, toMs: Long) = synchronized(scanLock) {
        if (toMs <= fromMs) return@synchronized
        val merged = ArrayList<LongRange>(scannedRanges.size + 1)
        var newStart = fromMs
        var newEnd = toMs
        var inserted = false
        for (r in scannedRanges) {
            when {
                r.last < newStart -> merged.add(r)                    // 完全在前
                r.first > newEnd -> {                                 // 完全在后
                    if (!inserted) { merged.add(newStart until newEnd); inserted = true }
                    merged.add(r)
                }
                else -> {                                             // 有重叠 → 合并
                    newStart = minOf(newStart, r.first)
                    newEnd = maxOf(newEnd, r.last)
                }
            }
        }
        if (!inserted) merged.add(newStart until newEnd)
        scannedRanges.clear()
        scannedRanges.addAll(merged)
    }

    /** 标记区间解码/识别失败（合并相邻/重叠区间，保持按起点有序） */
    private fun recordFailed(fromMs: Long, toMs: Long) = synchronized(scanLock) {
        if (toMs <= fromMs) return@synchronized
        val merged = ArrayList<LongRange>(failedRanges.size + 1)
        var newStart = fromMs
        var newEnd = toMs
        var inserted = false
        for (r in failedRanges) {
            when {
                r.last < newStart -> merged.add(r)                    // 完全在前
                r.first > newEnd -> {                                 // 完全在后
                    if (!inserted) { merged.add(newStart until newEnd); inserted = true }
                    merged.add(r)
                }
                else -> {                                             // 有重叠 → 合并
                    newStart = minOf(newStart, r.first)
                    newEnd = maxOf(newEnd, r.last)
                }
            }
        }
        if (!inserted) merged.add(newStart until newEnd)
        failedRanges.clear()
        failedRanges.addAll(merged)
    }

    /** 已覆盖总时长（毫秒） */
    private fun scannedMs(): Long = synchronized(scanLock) {
        var sum = 0L
        for (r in scannedRanges) sum += (r.last - r.first)
        sum
    }

    /** 失败窗口总时长（毫秒） */
    private fun failedMs(): Long = synchronized(scanLock) {
        var sum = 0L
        for (r in failedRanges) sum += (r.last - r.first)
        sum
    }

    /** 清空扫描记录（重新生成时用） */
    private fun clearScanned() = synchronized(scanLock) {
        scannedRanges.clear()
        failedRanges.clear()
    }

    /** v127e：已扫描（解码+识别过）的音频区间，合并相邻；仅预读线程访问 */
    private val scannedRanges = ArrayList<LongRange>()

    /**
     * v2.4.23：重试 2 次仍解码/识别失败的区间（合并相邻）。
     * 这些窗口**不**计入 scannedRanges（避免被当作已成功生成），但会被 [nextUnscannedRange]
     * 视为已覆盖，从而不再无限重试；[isFullyGenerated] 只有在此集合为空时才可能为 true。
     */
    private val failedRanges = ArrayList<LongRange>()

    /** 已向用户提示过「部分时段未能生成」 */
    @Volatile private var failedNotified = false

    /** 启动参数留存，供 [restart] 重新生成时复用 */
    private var currentUri: Uri? = null
    private var currentFactory: RecognizerFactory? = null
    @Volatile private var isCurrentLiveStream = false

    private fun fmt(ms: Long): String {
        val s = (ms / 1000L).coerceAtLeast(0L)
        return "%02d:%02d".format(s / 60, s % 60)
    }

    /**
     * v2.4.23：单个解码窗口的处理结果（审查 #1：失败窗口不得标记已扫描）。
     * - [Success]：解码成功且识别出字幕 → 标记已扫描。
     * - [Empty]：解码成功但本窗口无语音/无样本 → 也标记已扫描（无需重跑）。
     * - [Failed]：解码或识别抛异常 → 计入重试，耗尽后记入 [failedRanges]。
     */
    private sealed class WindowProcessResult {
        object Success : WindowProcessResult()
        object Empty : WindowProcessResult()
        data class Failed(val error: Throwable) : WindowProcessResult()
    }

    /**
     * 处理一个解码窗口：解码 → VAD 切分 → 逐段识别 → 写入缓存。
     *
     * 时间戳一律以窗口内**首个音频样本的 PTS** 为基准（文档第四章），
     * 而不是用 VAD 的累计时长——否则 seek 到关键帧后起始 PTS 不为 0 会导致整体错位。
     */
    private suspend fun processWindow(
        t: AudioTee,
        r: SegmentRecognizer,
        vad: com.k2fsa.sherpa.onnx.Vad?,
        fromMs: Long,
        toMs: Long,
        myGen: Long
    ): WindowProcessResult {
        val decoded = withContext(Dispatchers.Default) {
            try {
                t.decodeWindow(fromMs, toMs)
            } catch (e: Exception) {
                Log.w(TAG, "decode window failed: ${e.message}")
                return@withContext null
            }
        } ?: return WindowProcessResult.Failed(Exception("decodeWindow returned null", null))

        val samples = decoded.samples
        if (samples.isEmpty()) return WindowProcessResult.Empty

        // samples 已被重采样为 16k 单声道；ptsBaseMs 是首样本的绝对时间
        var emittedAny = false
        var pendingNotify = false
        var lastNotifyMs = 0L
        val ok = withContext(Dispatchers.Default) {
            try {
                recognizeSegments(samples, decoded.ptsBaseMs, r, vad) { segCues ->
                    if (myGen == generation && segCues.isNotEmpty()) {
                        val isFirstCue = !producedAnyCue
                        emittedAny = true
                        producedAnyCue = true
                        cache.putAll(segCues)
                        val now = System.currentTimeMillis()
                        if (isFirstCue || now - lastNotifyMs >= SNAPSHOT_NOTIFY_INTERVAL_MS) {
                            lastNotifyMs = now
                            pendingNotify = false
                            listener?.onCuesUpdated(cache.snapshot())
                        } else {
                            pendingNotify = true
                        }
                    }
                }
                true
            } catch (e: Throwable) {
                Log.w(TAG, "recognize window failed: ${e.message}")
                false
            }
        }
        if (pendingNotify && myGen == generation) {
            listener?.onCuesUpdated(cache.snapshot())
        }
        if (!ok) return WindowProcessResult.Failed(Exception("recognizeSegments threw", null))
        return if (emittedAny) WindowProcessResult.Success else WindowProcessResult.Empty
    }

    // ==================== VAD 分段 + 识别 ====================

    private fun recognizeSegments(
        samples: FloatArray,
        ptsBaseMs: Long,
        r: SegmentRecognizer,
        vad: com.k2fsa.sherpa.onnx.Vad?,
        onSegmentCues: (List<SubtitleCue>) -> Unit
    ) {
        if (r is StreamingSegmentRecognizer) {
            r.recognizeWindow(samples, ptsBaseMs) { rawCues ->
                if (rawCues.isEmpty()) return@recognizeWindow
                val splitOut = mutableListOf<SubtitleCue>()
                for (c in rawCues) {
                    val dur = (c.endTimeMs - c.startTimeMs).coerceAtLeast(MIN_SEGMENT_MS)
                    for (p in splitLongSentence(c.text, c.startTimeMs, c.startTimeMs + dur)) {
                        splitOut.add(SubtitleCue(cache.size() + splitOut.size + 1, p.startMs, p.endMs, p.text))
                    }
                }
                if (splitOut.isNotEmpty()) onSegmentCues(splitOut)
            }
            return
        }
        if (vad != null) {
            try {
                vad.reset()   // 每个解码窗口是独立片段（seek 后时基不同），必须清空状态
                recognizeSegmentsWithSilero(samples, ptsBaseMs, r, vad, onSegmentCues)
                return
            } catch (e: Throwable) {
                Log.w(TAG, "Silero VAD 分段失败（${e.message}），本窗口回退能量 VAD")
            }
        }
        recognizeSegmentsByEnergy(samples, ptsBaseMs, r, onSegmentCues)
    }

    /** 构造 Silero VAD（模型内置在 assets，首次使用时复制到 filesDir 供 native 读取） */
    private fun tryCreateSileroVad(): com.k2fsa.sherpa.onnx.Vad? = try {
        val modelFile = File(context.filesDir, VAD_MODEL_NAME)
        if (!modelFile.exists() || modelFile.length() < 100_000L) {
            context.assets.open(VAD_MODEL_ASSET).use { input ->
                modelFile.outputStream().use { out -> input.copyTo(out) }
            }
        }
        val cfg = com.k2fsa.sherpa.onnx.VadModelConfig(
            sileroVadModelConfig = com.k2fsa.sherpa.onnx.SileroVadModelConfig(
                model = modelFile.absolutePath,
                threshold = 0.5f,
                // v127b：静音阈值 0.7→0.5 秒，断句更勤，避免把多句并成一条长字幕
                minSilenceDuration = 0.5f,
                minSpeechDuration = 0.25f,
                windowSize = 512,
                // v127b：单段上限 15→8 秒。原值会让一条字幕覆盖十几秒，
                // 表现为"字幕太长"；8 秒更接近正常语速下一句话的长度。
                maxSpeechDuration = 8.0f,
            ),
            sampleRate = SAMPLE_RATE,
            numThreads = 1,
            provider = "cpu",
            debug = false,
        )
        // v127 修复闪退：这里必须传 null 而不是 context.assets。
        // sherpa-onnx 在「给了绝对路径 + assetManager 非空」时会判定冲突并
        // `F` 级致命日志（Load xxx failed）直接终止进程——实测就是这个原因闪退。
        // 绝对路径走文件系统读取，AssetManager 必须为空。
        com.k2fsa.sherpa.onnx.Vad(null, cfg)
            .also { Log.i(TAG, "Silero VAD 就绪（$VAD_MODEL_ASSET）") }
    } catch (e: Throwable) {
        Log.w(TAG, "Silero VAD 不可用（${e.message}），回退能量 VAD")
        null
    }

    /** 用 Silero VAD 切分并逐段流式识别上屏 */
    private fun recognizeSegmentsWithSilero(
        samples: FloatArray,
        ptsBaseMs: Long,
        r: SegmentRecognizer,
        vad: com.k2fsa.sherpa.onnx.Vad,
        onSegmentCues: (List<SubtitleCue>) -> Unit
    ) {
        var emittedCount = 0
        // 复用固定 512 样本窗口，避免 60 秒窗口内循环分配近两千个小数组
        val win = FloatArray(512)
        var i = 0
        fun emitReadySegments() {
            while (!vad.empty()) {
                val seg = vad.front()
                val text = try {
                    r.recognize(seg.samples)
                } catch (e: Exception) {
                    Log.w(TAG, "segment recognize failed: ${e.message}")
                    ""
                }
                if (text.isNotBlank()) {
                    val startMs = ptsBaseMs + seg.start * 1000L / SAMPLE_RATE
                    val endMs = startMs + seg.samples.size * 1000L / SAMPLE_RATE
                    val segCues = splitLongSentence(text, startMs.coerceAtLeast(0L), endMs).map { p ->
                        SubtitleCue(++emittedCount, p.startMs, p.endMs, p.text)
                    }
                    if (segCues.isNotEmpty()) onSegmentCues(segCues)
                }
                vad.pop()
            }
        }
        while (i + 512 <= samples.size) {
            System.arraycopy(samples, i, win, 0, 512)
            vad.acceptWaveform(win)
            i += 512
            emitReadySegments()
        }
        // 收尾：把尾部未闭合的语音段也处理掉
        try {
            vad.flush()
            emitReadySegments()
        } catch (_: Exception) {}
    }

    /** 回退方案：能量阈值 VAD（与 v122 整片转写同口径） */
    private fun recognizeSegmentsByEnergy(
        samples: FloatArray,
        ptsBaseMs: Long,
        r: SegmentRecognizer,
        onSegmentCues: (List<SubtitleCue>) -> Unit
    ) {
        var emittedCount = 0
        val pending = ArrayList<Float>(SAMPLE_RATE * 30)
        var segStartMs = ptsBaseMs
        var segEndMs = ptsBaseMs
        var silenceRunMs = 0L
        val chunkLen = SAMPLE_RATE / 10   // 100ms

        fun flush(endMs: Long) {
            if (pending.isEmpty()) return
            val seg = pending.toFloatArray()
            pending.clear()
            val segMs = seg.size * 1000L / SAMPLE_RATE
            if (segMs < MIN_SEGMENT_MS) return
            val text = try {
                r.recognize(seg)
            } catch (e: Exception) {
                Log.w(TAG, "segment recognize failed: ${e.message}")
                ""
            }
            if (text.isNotBlank()) {
                val segCues = splitLongSentence(text, segStartMs, endMs).map { p ->
                    SubtitleCue(++emittedCount, p.startMs, p.endMs, p.text)
                }
                if (segCues.isNotEmpty()) onSegmentCues(segCues)
            }
        }

        var i = 0
        while (i + chunkLen <= samples.size) {
            var rms = 0f
            for (k in 0 until chunkLen) {
                val v = samples[i + k]
                rms += v * v
            }
            rms = kotlin.math.sqrt(rms / chunkLen)
            val chunkMs = chunkLen * 1000L / SAMPLE_RATE
            val chunkStart = ptsBaseMs + i * 1000L / SAMPLE_RATE
            i += chunkLen

            if (rms >= VAD_RMS_THRESHOLD) {
                if (pending.isEmpty()) segStartMs = chunkStart
                for (k in 0 until chunkLen) pending.add(samples[i - chunkLen + k])
                silenceRunMs = 0L
                segEndMs = chunkStart + chunkMs
                if (pending.size >= SAMPLE_RATE * MAX_SEGMENT_MS / 1000) {
                    flush(segEndMs)
                }
            } else if (pending.isNotEmpty()) {
                silenceRunMs += chunkMs
                if (silenceRunMs >= SPLIT_SILENCE_MS) {
                    flush(chunkStart)
                    silenceRunMs = 0L
                } else {
                    // 短静音留在段内，避免从词中间切断
                    for (k in 0 until chunkLen) pending.add(samples[i - chunkLen + k])
                    segEndMs = chunkStart + chunkMs
                }
            }
        }
        flush(segEndMs)
    }

    // ==================== 长句切分（与整片转写同口径）====================

    private data class TextPiece(val text: String, val startMs: Long, val endMs: Long)

    private fun splitLongSentence(text: String, startMs: Long, endMs: Long): List<TextPiece> {
        val total = endMs - startMs
        val isLatinText = !HAS_CJK_OR_KANA_RE.containsMatchIn(text) && text.indexOf(' ') >= 0
        val maxChars = if (isLatinText) MAX_CUE_CHARS_LATIN else MAX_CUE_CHARS
        if (text.length <= maxChars && total <= MAX_CUE_MS) {
            return listOf(TextPiece(text, startMs, endMs))
        }
        val parts = mutableListOf<String>()
        var buf = StringBuilder()
        for (ch in text) {
            buf.append(ch)
            if (ch in "。！？；!?;" || (ch in "，,、" && buf.length >= MIN_SPLIT_CHARS)) {
                parts.add(buf.toString()); buf = StringBuilder()
            }
        }
        if (buf.isNotBlank()) parts.add(buf.toString())
        var usable = parts.filter { it.isNotBlank() }
        if (usable.isEmpty()) return listOf(TextPiece(text, startMs, endMs))

        // 无标点长句：英文/空格语系按空格边界切分（避免腰斩单词），CJK 按字数均分
        if (usable.size == 1 && usable[0].length > maxChars) {
            val whole = usable[0].trim()
            val chunks = mutableListOf<String>()
            var i = 0
            while (i < whole.length) {
                val limit = minOf(i + maxChars, whole.length)
                val end = if (limit < whole.length && isLatinText) {
                    val sp = whole.lastIndexOf(' ', limit)
                    if (sp > i + MIN_SPLIT_CHARS) sp else limit
                } else {
                    limit
                }
                val sub = whole.substring(i, end).trim()
                if (sub.isNotEmpty()) chunks.add(sub)
                i = if (end < whole.length && whole[end] == ' ') end + 1 else end
            }
            if (chunks.isNotEmpty()) usable = chunks
        }

        val totalChars = usable.sumOf { it.length }.coerceAtLeast(1)
        val out = mutableListOf<TextPiece>()
        var cursor = startMs
        usable.forEachIndexed { idx, part ->
            val isLast = idx == usable.lastIndex
            val share = if (isLast) endMs - cursor
            else (total * part.length / totalChars.toFloat()).toLong()
            val segEnd = if (isLast) endMs
            else (cursor + share).coerceAtLeast(cursor + MIN_PIECE_MS).coerceAtMost(endMs)
            out.add(TextPiece(part.trim(), cursor, segEnd))
            cursor = segEnd
        }
        return out
    }

    // ==================== 预读窗口自适应（文档第六章）====================

    /** 根据热节流与充电状态调整预读窗口 */
    fun refreshLookahead() {
        lookaheadMs = try {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            // 充电状态：用 ACTION_BATTERY_CHANGED 粘性广播读取，避免 API 差异
            val charging = try {
                val it = context.registerReceiver(
                    null,
                    android.content.IntentFilter(android.content.Intent.ACTION_BATTERY_CHANGED)
                )
                val st = it?.getIntExtra(android.os.BatteryManager.EXTRA_STATUS, -1) ?: -1
                st == android.os.BatteryManager.BATTERY_STATUS_CHARGING ||
                    st == android.os.BatteryManager.BATTERY_STATUS_FULL
            } catch (_: Exception) {
                false
            }
            val thermal = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                pm?.currentThermalStatus ?: 0
            } else 0
            when {
                thermal >= PowerManager.THERMAL_STATUS_SEVERE -> LOOKAHEAD_NARROW_MS
                thermal >= PowerManager.THERMAL_STATUS_MODERATE -> 8_000L
                charging -> LOOKAHEAD_RELAXED_MS
                else -> LOOKAHEAD_DEFAULT_MS
            }
        } catch (_: Exception) {
            LOOKAHEAD_DEFAULT_MS
        }
    }

    // ==================== AudioTee：独立音频解码 ====================



}

/**
 * sherpa-onnx（SenseVoice / Qwen3）的段级识别器适配。
 * 这两个都是离线模型，整段送入即可（与 v122 的整段识别口径一致）。
 */
class SherpaSegmentRecognizer(
    private val recognizer: com.k2fsa.sherpa.onnx.OfflineRecognizer,
    private val punctuation: com.k2fsa.sherpa.onnx.OfflinePunctuation? = null
) : RealtimeSubtitleEngine.SegmentRecognizer {

    override fun recognize(samples: FloatArray): String {
        val stream = recognizer.createStream()
        return try {
            // v2.6.23（simul-subtitle 可移植清单 #2）：**首尾各补 0.3s 静音**再送识别。
            // ReazonSpeech 实测「有效语音从第 0 个采样点直接开始会吞掉句首第一个词」——
            // sherpa-onnx 系离线模型的通病（Dolphin/SenseVoice 未专门验证，补静音零风险）。
            val pad = FloatArray(4800) // 0.3s @ 16kHz
            val padded = FloatArray(pad.size * 2 + samples.size)
            System.arraycopy(pad, 0, padded, 0, pad.size)
            System.arraycopy(samples, 0, padded, pad.size, samples.size)
            System.arraycopy(pad, 0, padded, pad.size + samples.size, pad.size)
            stream.acceptWaveform(padded, 16000)
            recognizer.decode(stream)
            val clean = sanitizeAsrText(recognizer.getResult(stream).text)
            applyPunctuationIfNeeded(clean, punctuation)
        } finally {
            stream.release()
        }
    }

    override fun release() {
        try { recognizer.release() } catch (_: Exception) {}
        try { punctuation?.release() } catch (_: Exception) {}
    }
}

private val HAS_PUNCT_RE = Regex("[,，。！？；!?;、]")
private val HAS_KANA_RE = Regex("[\\u3040-\\u30FF]")
private val HAS_CJK_OR_KANA_RE = Regex("[\\u3040-\\u30FF\\u4E00-\\u9FFF]")
private const val MAX_CUE_CHARS_LATIN = 56

private fun applyPunctuationIfNeeded(
    text: String,
    punctuation: com.k2fsa.sherpa.onnx.OfflinePunctuation?
): String {
    if (text.isBlank() || punctuation == null) return text
    // 已有标点（如 SenseVoice）或含日语假名（CT-Transformer 仅面向中英词表）时直接透传
    if (HAS_PUNCT_RE.containsMatchIn(text) || HAS_KANA_RE.containsMatchIn(text)) return text
    return try {
        punctuation.addPunctuation(text).trim().ifBlank { text }
    } catch (_: Throwable) {
        text
    }
}

/**
 * 清理 ASR 输出文本（v2.4.31）。
 *
 * ⚠️ **SenseVoice 的输出可能带特殊标签**：`<|zh|>`（语种）、`<|NEUTRAL|>`（情感）、
 * `<|Speech|>`（事件）、`<|woitn|>`（ITN 开关）等。sherpa-onnx 通常会在 native 侧
 * 把它们剥离，但**不能假设一定剥干净** —— 一旦漏出就会被当成字幕显示给用户（很刺眼）。
 * 这里做一道**防御性清理**，只删 `<|...|>` 形态的子串：
 *   · 对 Dolphin 等无标签模型是**无副作用的空操作**；
 *   · 半截标签（如被截断的 `<|zh`）也一并收尾。
 */
private val ASR_SPECIAL_TOKEN_RE = Regex("<\\|[^|>]*\\|?>?")
private fun sanitizeAsrText(raw: String): String =
    raw.replace(ASR_SPECIAL_TOKEN_RE, "").trim()
