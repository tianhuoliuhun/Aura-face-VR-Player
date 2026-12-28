package com.example.vr

import android.content.Context
import android.util.Log
import org.json.JSONArray

/**
 * 将 Telegram `TinyASR`（INT4 `.tzf` + Silero VAD）适配为 [RealtimeSubtitleEngine.SegmentRecognizer]。
 *
 * - 构造时会调用 [TinyAsrNative.pinToBigCores] 并在大核上开启多线程（骁龙 8 至尊版默认 2 线程）。
 * - [recognize] 对单段 16kHz mono float PCM 使用 `tinyasr_file_new` + `push` + `finish` + `pollJson`。
 */
internal class TinyAsrSegmentRecognizer private constructor(
    private val models: TinyAsrNative.TinyAsrModelsHandle,
    private val langCode: String,
    private val beam: Int,
) : RealtimeSubtitleEngine.SegmentRecognizer {

    @Volatile private var pinned = false

    override fun recognize(samples: FloatArray): String {
        if (samples.isEmpty()) return ""
        if (!pinned) {
            pinned = true
            runCatching { TinyAsrNative.pinToBigCores() }
        }
        return models.openFileTranscriber(langCode, beam)?.use { file ->
            file.push(samples, samples.size)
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

        fun create(
            context: Context,
            pack: TinyAsrModels.Pack,
            beam: Int = 0,
        ): TinyAsrSegmentRecognizer? {
            if (!TinyAsrModels.isReady(context, pack)) {
                Log.w(TAG, "TinyASR 模型未就绪: ${pack.id}")
                return null
            }
            val bigCores = runCatching { TinyAsrNative.pinToBigCores() }.getOrDefault(0)
            val threads = if (bigCores > 0) bigCores.coerceIn(1, 4) else 2
            val handle = TinyAsrNative.loadModels(
                asrPath = TinyAsrModels.modelFile(context, pack).absolutePath,
                vadPath = TinyAsrModels.vadFile(context).absolutePath,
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
            Log.i(TAG, "TinyASR 就绪: pack=${pack.id} lang=$resolvedLang threads=$threads")
            return TinyAsrSegmentRecognizer(handle, resolvedLang, beam)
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
