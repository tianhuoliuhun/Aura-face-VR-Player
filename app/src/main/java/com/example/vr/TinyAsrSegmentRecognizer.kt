package com.example.vr

import android.content.Context
import android.util.Log
import org.json.JSONArray

/**
 * 将 Telegram `TinyASR`（INT4 `.tzf` + 内置 Silero VAD）适配为
 * [RealtimeSubtitleEngine.StreamingSegmentRecognizer]：
 *
 * - **单一 VAD（方案 1）**：实现 `recognizeWindow()` 直接喂入连续 16kHz PCM，
 *   让 [RealtimeSubtitleEngine] 彻底跳过外层 `sherpa-onnx` Silero VAD，不再双重切句与 `padTrailingSilence`；
 * - **自动语言路由（`tinylid`）**：若本地已下载 `tinylid.bin` 且有 ≥2 个语言包，
 *   首次语音窗口会自动识别主导语种并热切换到对应 TinyASR 包（低置信度/未下载时静默回退当前包）。
 */
internal class TinyAsrSegmentRecognizer private constructor(
    private val appContext: Context,
    @Volatile private var models: TinyAsrNative.TinyAsrModelsHandle,
    @Volatile private var activePack: TinyAsrModels.Pack,
    @Volatile private var langCode: String,
    private val threads: Int,
    private val beam: Int,
    private var autoDetectPending: Boolean,
) : RealtimeSubtitleEngine.StreamingSegmentRecognizer {

    @Volatile private var pinned = false

    private fun ensurePinned() {
        if (!pinned) {
            pinned = true
            runCatching { TinyAsrNative.pinToBigCores() }
        }
    }

    /** 若 `tinylid.bin` 与多个语言包均已就绪，首次调用时自动检测语言并热切换至对应模型包。 */
    private fun maybeAutoRouteLanguage(samples: FloatArray) {
        if (!autoDetectPending) return
        // 至少有 1.5s 音频再检测，避免噪音短片段误判
        if (samples.size < 24_000) return
        autoDetectPending = false

        val ready = TinyAsrModels.readyPacks(appContext)
        if (ready.size < 2 || !TinyAsrModels.isLidReady(appContext)) return
        val candidates = TinyAsrModels.candidateLangsCsv(appContext)
        if (candidates.isBlank()) return

        val lidRes = runCatching {
            TinyAsrNative.loadLid(
                lidPath = TinyAsrModels.lidFile(appContext).absolutePath,
                vadPath = TinyAsrModels.vadFile(appContext).absolutePath,
                threads = threads,
            )?.use { lid ->
                lid.detect(samples, samples.size, candidates)
            }
        }.getOrNull() ?: return

        Log.i(TAG, "tinylid 检测结果: lang=${lidRes.langCode} prob=${"%.3f".format(lidRes.probability)}")
        if (lidRes.probability < AUTO_ROUTE_MIN_CONF) return

        val targetPack = TinyAsrModels.findPackForLang(appContext, lidRes.langCode) ?: return
        if (targetPack.id == activePack.id) return

        val newHandle = TinyAsrNative.loadModels(
            asrPath = TinyAsrModels.modelFile(appContext, targetPack).absolutePath,
            vadPath = TinyAsrModels.vadFile(appContext).absolutePath,
            threads = threads,
        ) ?: return
        val newLang = resolveLangCode(lidRes.langCode, newHandle.languages())
            ?: resolveLangCode(targetPack.langCode, newHandle.languages())
        if (newLang == null) {
            newHandle.close()
            return
        }
        val old = models
        models = newHandle
        activePack = targetPack
        langCode = newLang
        runCatching { old.close() }
        Log.i(TAG, "tinylid 自动路由切换成功: -> pack=${targetPack.id} lang=$newLang")
    }

    override fun recognizeWindow(
        samples: FloatArray,
        ptsBaseMs: Long,
        onCues: (List<SubtitleCue>) -> Unit,
    ) {
        if (samples.isEmpty()) return
        ensurePinned()
        maybeAutoRouteLanguage(samples)

        val currentModels = models
        val currentLang = langCode
        val cues = mutableListOf<SubtitleCue>()
        currentModels.openFileTranscriber(currentLang, beam)?.use { file ->
            file.push(samples, samples.size)
            while (true) {
                val json = file.pollJson() ?: break
                extractTimedCues(json, ptsBaseMs, cues, currentLang)
            }
            file.finish()
            while (true) {
                val json = file.pollJson() ?: break
                extractTimedCues(json, ptsBaseMs, cues, currentLang)
            }
        }
        if (cues.isNotEmpty()) onCues(cues)
    }

    override fun recognize(samples: FloatArray): String {
        if (samples.isEmpty()) return ""
        ensurePinned()
        maybeAutoRouteLanguage(samples)
        val padded = padTrailingSilence(samples)
        return models.openFileTranscriber(langCode, beam)?.use { file ->
            file.push(padded, padded.size)
            file.finish()
            val sb = StringBuilder()
            while (true) {
                val json = file.pollJson() ?: break
                val text = extractTextFromJson(json)
                if (text.isNotEmpty()) {
                    if (sb.isNotEmpty() && !isCjkLang(langCode)) sb.append(' ')
                    sb.append(text)
                }
            }
            sb.toString().trim()
        } ?: ""
    }

    override fun release() {
        runCatching { models.close() }
    }

    companion object {
        private const val TAG = "TinyAsrRecognizer"
        /** 仅保留给单段回退接口 [recognize] 使用；[recognizeWindow] 走单一流式 VAD 无需补静音 */
        internal const val TRAILING_SILENCE_SAMPLES = 4000
        internal const val AUTO_ROUTE_MIN_CONF = 0.55f

        /** 默认 `beam = 1`（greedy，实时短句字幕最快，显著减轻 CPU/转译压力） */
        fun create(
            context: Context,
            pack: TinyAsrModels.Pack,
            beam: Int = 1,
            enableAutoRoute: Boolean = TinyAsrModels.isAutoRouteEnabled(context),
        ): TinyAsrSegmentRecognizer? {
            if (!TinyAsrModels.isReady(context, pack)) {
                Log.w(TAG, "TinyASR 模型未就绪: ${pack.id}")
                return null
            }
            val appCtx = context.applicationContext
            val bigCores = runCatching { TinyAsrNative.pinToBigCores() }.getOrDefault(0)
            // 仅在成功绑定到同频大核时开多线程；未知/模拟器环境用单线程避免自旋等待抢核空转
            val threads = if (bigCores > 0) bigCores.coerceIn(1, 4) else 1
            val handle = TinyAsrNative.loadModels(
                asrPath = TinyAsrModels.modelFile(appCtx, pack).absolutePath,
                vadPath = TinyAsrModels.vadFile(appCtx).absolutePath,
                threads = threads,
            ) ?: return null
            // TinyASR 要求传入模型内部列出的确切语言码（如 zh-Hans / zh-Hant / ja / yue）
            val available = handle.languages()
            val resolvedLang = resolveLangCode(pack.langCode, available)
            if (resolvedLang == null) {
                Log.w(TAG, "TinyASR 语言码不匹配: want=${pack.langCode} available=$available")
                handle.close()
                return null
            }
            val canAuto = enableAutoRoute && TinyAsrModels.isLidReady(appCtx) && TinyAsrModels.readyPacks(appCtx).size >= 2
            Log.i(TAG, "TinyASR 就绪: pack=${pack.id} lang=$resolvedLang threads=$threads singleVad=true autoRoute=$canAuto")
            return TinyAsrSegmentRecognizer(appCtx, handle, pack, resolvedLang, threads, beam, canAuto)
        }

        internal fun padTrailingSilence(
            samples: FloatArray,
            padSamples: Int = TRAILING_SILENCE_SAMPLES,
        ): FloatArray {
            if (padSamples <= 0) return samples
            val out = FloatArray(samples.size + padSamples)
            System.arraycopy(samples, 0, out, 0, samples.size)
            return out
        }

        internal fun resolveLangCode(requested: String, available: List<String>): String? {
            if (available.isEmpty()) return requested
            available.firstOrNull { it.equals(requested, ignoreCase = true) }?.let { return it }
            available.firstOrNull { it.startsWith("$requested-", ignoreCase = true) }?.let { return it }
            return available.firstOrNull()
        }

        internal fun isCjkLang(lang: String): Boolean {
            val l = lang.lowercase()
            return l.startsWith("zh") || l.startsWith("ja") || l.startsWith("yue")
        }

        internal fun extractTimedCues(
            json: String,
            ptsBaseMs: Long,
            out: MutableList<SubtitleCue>,
            lang: String = "zh",
        ) {
            val trimmed = json.trim()
            if (trimmed.isEmpty() || trimmed == "[]") return
            try {
                val arr = JSONArray(trimmed)
                val cjk = isCjkLang(lang)
                val buf = StringBuilder()
                var cueStartSec = -1.0
                var cueEndSec = -1.0

                fun flush() {
                    val s = buf.toString().trim()
                    if (s.isNotEmpty() && cueStartSec >= 0.0) {
                        val startMs = ptsBaseMs + (cueStartSec * 1000.0).toLong()
                        val endMs = ptsBaseMs + (maxOf(cueEndSec, cueStartSec + 0.8) * 1000.0).toLong()
                        out.add(SubtitleCue(out.size + 1, startMs, endMs, s))
                    }
                    buf.setLength(0)
                    cueStartSec = -1.0
                    cueEndSec = -1.0
                }

                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val raw = obj.optString("text", "")
                    val text = raw.trim()
                    if (text.isEmpty()) continue
                    val startSec = obj.optDouble("start", if (cueEndSec >= 0.0) cueEndSec else 0.0).coerceAtLeast(0.0)
                    val endSec = obj.optDouble("end", startSec + 0.3).coerceAtLeast(startSec + 0.1)

                    // 检测到明显停顿（> 0.6s）先切出上一句
                    if (cueEndSec >= 0.0 && startSec - cueEndSec > 0.60) {
                        flush()
                    }
                    if (cueStartSec < 0.0) cueStartSec = startSec
                    if (buf.isNotEmpty() && !cjk && !text.first().isPunctuationChar()) {
                        buf.append(' ')
                    }
                    buf.append(text)
                    cueEndSec = maxOf(cueEndSec, endSec)

                    val lastChar = text.last()
                    val dur = cueEndSec - cueStartSec
                    val hardEnd = lastChar in SENTENCE_END_CHARS
                    val softEnd = (buf.length >= 16 || dur >= 4.0) && lastChar in SOFT_BREAK_CHARS
                    val tooLong = buf.length >= 26 || dur >= 5.5
                    if (hardEnd || softEnd || tooLong) {
                        flush()
                    }
                }
                flush()
            } catch (_: Exception) {
            }
        }

        private val SENTENCE_END_CHARS = setOf('。', '？', '！', '?', '!', '；', ';')
        private val SOFT_BREAK_CHARS = setOf('，', ',', '、', '：', ':')

        private fun Char.isPunctuationChar(): Boolean =
            this in SENTENCE_END_CHARS || this in SOFT_BREAK_CHARS || this == '.' || this == '"' || this == '\''

        internal fun extractTextFromJson(json: String): String {
            val trimmed = json.trim()
            if (trimmed.isEmpty() || trimmed == "[]") return ""
            return try {
                val arr = JSONArray(trimmed)
                val sb = StringBuilder()
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val t = obj.optString("text", "").trim()
                    if (t.isNotEmpty()) sb.append(t)
                }
                sb.toString().trim()
            } catch (_: Exception) {
                ""
            }
        }
    }
}
