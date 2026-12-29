package com.example.vr

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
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
    private const val KEY_AUTO_ROUTE = "auto_route_lang"
    private const val BUF_SIZE = 64 * 1024

    private const val GH_RELEASE_PRIMARY =
        "https://github.com/tianhuoliuhun/Aura-face-VR-Player/releases/download/tinyasr-models-v1/"
    private const val HF_MIRROR = "https://hf-mirror.com/TelegramMessenger/TinyASR/resolve/main/"
    private const val HF_FALLBACK = "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/"

    const val VAD_FILE_NAME = "silero_vad.onnx"
    private const val VAD_GZ_NAME = "silero_vad.onnx.gz"
    const val LID_FILE_NAME = "tinylid.bin"
    private const val LID_GZ_NAME = "tinylid.bin.gz"
    const val PARA_FILE_NAME = "tinypar.tpar"

    @Volatile private var cancelRequested = false

    /** 每次切换激活语言包时自增，触发 `VRPlayerScreen` 的 `LaunchedEffect` 立即热切换字幕引擎 */
    var activePackVersion by mutableIntStateOf(0)
        private set

    data class Pack(
        val id: String,
        val displayName: String,
        val shortLabel: String,
        val gzName: String,
        val langCode: String,
        val approxMb: Int,
        val minBytes: Long = 20_000_000L,
    ) {
        val localFileName: String get() = gzName.removeSuffix(".gz")
    }

    val ZH = Pack("tinyasr_zh", "中文（简/繁 · INT4 36MB）", "中文", "zh.tzf.gz", "zh", 36)
    val JA = Pack("tinyasr_ja", "日语（汉字/假名 · INT4 37MB）", "日语", "ja.tzf.gz", "ja", 37)
    val YUE = Pack("tinyasr_yue", "粤语（INT4 38MB）", "粤语", "yue.tzf.gz", "yue", 38)
    val KO = Pack("tinyasr_ko", "韩语（INT4 36MB）", "韩语", "ko.tzf.gz", "ko", 36)
    val EN_ES_IT_PT = Pack("tinyasr_en_es_it_pt", "英/西/意/葡（INT4 31MB）", "英/西/意/葡", "en-es-it-pt.tzf.gz", "en", 31)
    val EN_RU_UK = Pack("tinyasr_en_ru_uk", "俄/乌/英（INT4 32MB）", "俄/乌", "en-ru-uk.tzf.gz", "ru", 32)
    val FR_DE = Pack("tinyasr_fr_de", "法/德（INT4 31MB）", "法/德", "fr-de.tzf.gz", "fr", 31)
    val VI = Pack("tinyasr_vi", "越南语（INT4 35MB）", "越南语", "vi.tzf.gz", "vi", 35)
    val TH_LO = Pack("tinyasr_th_lo", "泰/老挝语（INT4 35MB）", "泰/老挝", "th-lo.tzf.gz", "th", 35)
    val ID_MS = Pack("tinyasr_id_ms", "印尼/马来语（INT4 30MB）", "印尼/马来", "id-ms.tzf.gz", "id", 30)
    val HI_MR_UR = Pack("tinyasr_hi_mr_ur", "印地/乌尔都（INT4 30MB）", "印地/乌尔都", "hi-mr-ur.tzf.gz", "hi", 30)
    val AR = Pack("tinyasr_ar", "阿拉伯语（INT4 30MB）", "阿拉伯语", "ar.tzf.gz", "ar", 30)
    val TR_AZ = Pack("tinyasr_tr_az", "土耳其/阿塞拜疆（INT4 30MB）", "土耳其", "tr-az.tzf.gz", "tr", 30)
    val FA = Pack("tinyasr_fa", "波斯语（INT4 34MB）", "波斯语", "fa.tzf.gz", "fa", 34)
    val HE = Pack("tinyasr_he", "希伯来语（INT4 36MB）", "希伯来", "he.tzf.gz", "he", 36)
    val EL = Pack("tinyasr_el", "希腊语（INT4 34MB）", "希腊语", "el.tzf.gz", "el", 34)
    val PL_CS_SK = Pack("tinyasr_pl_cs_sk", "波兰/捷克/斯洛伐克（INT4 30MB）", "波/捷/斯", "pl-cs-sk.tzf.gz", "pl", 30)
    val NL_NORDIC = Pack("tinyasr_nl_nordic", "荷/瑞典/挪威/丹麦（INT4 37MB）", "荷/北欧", "nl-sv-no-da-is-af.tzf.gz", "nl", 37)
    val RO_SQ = Pack("tinyasr_ro_sq", "罗马尼亚/阿尔巴尼亚（INT4 35MB）", "罗/阿尔", "ro-sq.tzf.gz", "ro", 35)
    val HU_FI_ET = Pack("tinyasr_hu_fi_et", "匈牙利/芬兰/爱沙尼亚（INT4 36MB）", "匈/芬/爱", "hu-fi-et.tzf.gz", "hu", 36)
    val BALKAN = Pack("tinyasr_balkan", "保/塞/克/斯洛文尼亚（INT4 35MB）", "南斯拉夫语系", "bg-sr-hr-bs-sl-mk.tzf.gz", "bg", 35)
    val AM = Pack("tinyasr_am", "阿姆哈拉语（INT4 35MB）", "阿姆哈拉", "am.tzf.gz", "am", 35)
    val BE = Pack("tinyasr_be", "白俄罗斯语（INT4 35MB）", "白俄罗斯", "be.tzf.gz", "be", 35)
    val BN = Pack("tinyasr_bn", "孟加拉语（INT4 34MB）", "孟加拉", "bn.tzf.gz", "bn", 34)
    val EN_FA = Pack("tinyasr_en_fa", "英/波斯双语（INT4 29MB）", "英/波斯", "en-fa.tzf.gz", "fa", 29)
    val EN_KM = Pack("tinyasr_en_km", "英/高棉语（INT4 29MB）", "英/高棉", "en-km.tzf.gz", "km", 29)
    val INDIC_EXT = Pack("tinyasr_indic_ext", "古吉拉特/旁遮普/僧伽罗等（INT4 37MB）", "南亚语系", "gu-bn-pa-si-or-as.tzf.gz", "gu", 37)
    val KA_HY = Pack("tinyasr_ka_hy", "格鲁吉亚/亚美尼亚（INT4 35MB）", "格/亚美", "ka-hy.tzf.gz", "ka", 35)
    val KK_KY = Pack("tinyasr_kk_ky", "哈萨克/吉尔吉斯（INT4 36MB）", "哈/吉尔", "kk-ky.tzf.gz", "kk", 36)
    val KU = Pack("tinyasr_ku", "库尔德语（INT4 35MB）", "库尔德", "ku.tzf.gz", "ku-Kurmanji", 35)
    val LT_LV = Pack("tinyasr_lt_lv", "立陶宛/拉脱维亚（INT4 35MB）", "波罗的海", "lt-lv.tzf.gz", "lt", 35)
    val MN = Pack("tinyasr_mn", "蒙古语（INT4 35MB）", "蒙古语", "mn.tzf.gz", "mn", 35)
    val MY = Pack("tinyasr_my", "缅甸语（INT4 34MB）", "缅甸语", "my.tzf.gz", "my", 34)
    val DRAVIDIAN = Pack("tinyasr_dravidian", "泰米尔/泰卢固/卡纳达等（INT4 37MB）", "南印语系", "ta-te-kn-ml.tzf.gz", "ta", 37)
    val TG = Pack("tinyasr_tg", "塔吉克语（INT4 35MB）", "塔吉克", "tg.tzf.gz", "tg", 35)
    val TK = Pack("tinyasr_tk", "土库曼语（INT4 35MB）", "土库曼", "tk.tzf.gz", "tk", 35)
    val TT_BA = Pack("tinyasr_tt_ba", "鞑靼/巴什基尔（INT4 36MB）", "鞑靼/巴什", "tt-ba.tzf.gz", "tt", 36)
    val UZ = Pack("tinyasr_uz", "乌兹别克语（INT4 33MB）", "乌兹别克", "uz.tzf.gz", "uz", 33)

    val ALL: List<Pack> = listOf(
        ZH, JA, YUE, KO,
        EN_ES_IT_PT, EN_RU_UK, FR_DE, VI,
        TH_LO, ID_MS, HI_MR_UR, AR,
        TR_AZ, FA, HE, EL,
        PL_CS_SK, NL_NORDIC, RO_SQ, HU_FI_ET,
        BALKAN, AM, BE, BN,
        EN_FA, EN_KM, INDIC_EXT, KA_HY,
        KK_KY, KU, LT_LV, MN,
        MY, DRAVIDIAN, TG, TK,
        TT_BA, UZ,
    )

    fun dir(context: Context): File = File(context.filesDir, DIR).apply { mkdirs() }
    fun vadFile(context: Context): File = File(dir(context), VAD_FILE_NAME)
    fun lidFile(context: Context): File = File(dir(context), LID_FILE_NAME)
    fun paraFile(context: Context): File = File(dir(context), PARA_FILE_NAME)
    fun modelFile(context: Context, pack: Pack): File = File(dir(context), pack.localFileName)

    fun isVadReady(context: Context): Boolean =
        vadFile(context).let { it.isFile && it.length() >= 1_000_000L && it.canRead() }

    fun isLidReady(context: Context): Boolean =
        lidFile(context).let { it.isFile && it.length() >= 2_000_000L && it.canRead() }

    fun isReady(context: Context, pack: Pack): Boolean =
        isVadReady(context) && modelFile(context, pack).let { it.isFile && it.length() >= pack.minBytes && it.canRead() }

    fun readyPacks(context: Context): List<Pack> = ALL.filter { isReady(context, it) }

    /**
     * 将 `tinylid` 返回的语言码（如 `"zh-Hans"`, `"ja"`, `"en"`, `"uk"`, `"de"`）映射到已下载的语言包。
     */
    fun findPackForLang(context: Context, langCode: String): Pack? {
        val raw = langCode.trim().lowercase()
        if (raw.isEmpty()) return null
        val base = raw.substringBefore('-')
        val ready = readyPacks(context)
        if (ready.isEmpty()) return null
        // 1) 精确或前缀匹配
        ready.firstOrNull { it.langCode.lowercase() == raw || it.langCode.lowercase() == base }?.let { return it }
        // 2) 多语种包覆盖表（与 gzName 前缀一致）
        for (p in ready) {
            val tokens = p.gzName.removeSuffix(".tzf.gz").split('-')
            if (tokens.any { it.lowercase() == raw || it.lowercase() == base }) return p
        }
        return null
    }

    /** 构造给 `tinylid_detect` 的逗号分隔候选语言列表（仅涵盖本地已下载的语言包）。 */
    fun candidateLangsCsv(context: Context): String {
        val set = LinkedHashSet<String>()
        for (p in readyPacks(context)) {
            for (tok in p.gzName.removeSuffix(".tzf.gz").split('-')) {
                val clean = tok.trim().lowercase()
                if (clean.isNotEmpty()) set.add(clean)
            }
        }
        return set.joinToString(",")
    }

    suspend fun ensureLid(
        context: Context,
        onProgress: (Int, Float) -> Unit = { _, _ -> },
    ): Boolean = withContext(Dispatchers.IO) {
        if (!isVadReady(context)) {
            val okVad = downloadResumeAndGunzip(VAD_GZ_NAME, vadFile(context)) { p, mbps ->
                onProgress((p * 0.3f).toInt(), mbps)
            }
            if (!okVad) return@withContext false
        }
        if (isLidReady(context)) {
            onProgress(100, 0f)
            return@withContext true
        }
        downloadResumeAndGunzip(LID_GZ_NAME, lidFile(context)) { p, mbps ->
            onProgress(30 + (p * 0.7f).toInt(), mbps)
        }
    }

    fun isAutoRouteEnabled(context: Context): Boolean =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getBoolean(KEY_AUTO_ROUTE, true)

    fun setAutoRouteEnabled(context: Context, enabled: Boolean) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit().putBoolean(KEY_AUTO_ROUTE, enabled).apply()
        activePackVersion++
    }

    fun activePackId(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_ACTIVE_PACK, null)

    fun setActivePackId(context: Context, packId: String?) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit().apply {
            if (packId.isNullOrBlank()) remove(KEY_ACTIVE_PACK) else putString(KEY_ACTIVE_PACK, packId)
            apply()
        }
        activePackVersion++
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

    /**
     * 清理手机私有目录中已下线的旧模型残留权重，绝不影响 `tinyasr_models/`、`silero_vad.onnx`
     * 以及新一代 `yolo11n_seg_fp16` / `lite_restore_v2_trained`。
     * 返回实际释放的字节数。
     */
    fun cleanupLegacyModels(context: Context): Long {
        var freed = 0L
        val legacyTargets = listOf(
            File(context.filesDir, "sherpa_models"),
            File(context.filesDir, "vosk_models"),
            File(AudioGenderModels.dir(context), AudioGenderModels.LADA_NCNN_PARAM_NAME),
            File(AudioGenderModels.dir(context), AudioGenderModels.LADA_NCNN_BIN_NAME),
            File(AudioGenderModels.dir(context), "${AudioGenderModels.LADA_NCNN_BIN_NAME}.part"),
        )
        for (target in legacyTargets) {
            if (!target.exists()) continue
            val size = target.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            if (runCatching { target.deleteRecursively() }.getOrDefault(false)) {
                freed += size
            }
        }
        if (freed > 0L) {
            Log.i(TAG, "已清理旧模型本地残留权重: ${freed / 1048576L} MB ($freed bytes)")
        }
        return freed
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
