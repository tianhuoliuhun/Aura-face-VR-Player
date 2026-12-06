package com.example.vr

import com.example.R
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class TranslationEngine(
    val id: Int,
    val displayNameResId: Int,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val requiresApiKey: Boolean
) {
    /**
     * v2.6.23：**Index-Translate**（B 站开源翻译模型家族的官方免费 API，OpenAI 兼容）。
     *
     * - 端点 `https://index-translate.bilibili.com/v1/chat/completions`，模型 `Index-Translate-35B-A3B`
     *   （Qwen3.5 底座、150 语种、翻译专门训练）。**Key 随便填即可**（官方示例用 `index`），
     *   所以 `requiresApiKey = false` —— 面板的 Key/BaseUrl 输入框会自动隐藏。
     * - 2026-11-04 实测（10 条真实 ASR 字幕日→中）：0.4~0.8s/条，译文口语化、抗 ASR 噪声好；
     *   **ASS 标签原生保持**（`{\pos}`/`{\r}` 一字不动）；同场景 Reverso 被 Cloudflare 403 全灭。
     * - ⚠️ 免费服务**无 SLA**（35B-A3B 还是 preview）：定位是 Reverso 之后的免密兜底通道，不硬依赖。
     * - 协议就是 OpenAI 兼容，但 `fetchTranslation` 的 when **必须显式列出**（接新引擎三动作之一，
     *   防止将来改动时静默落进 else）；入口 [translateViaIndexTranslate] 会防御性剥离思考标签。
     */
    INDEX_TRANSLATE(
        id = 15,
        displayNameResId = R.string.engine_index_translate,
        defaultBaseUrl = "https://index-translate.bilibili.com/v1",
        defaultModel = "Index-Translate-35B-A3B",
        requiresApiKey = false
    ),
    BING(
        id = 0,
        displayNameResId = R.string.engine_bing,
        defaultBaseUrl = "https://cn.bing.com/ttranslatev3",
        defaultModel = "bing-translate",
        requiresApiKey = false
    ),
    DEEPSEEK(
        id = 1,
        displayNameResId = R.string.engine_deepseek,
        defaultBaseUrl = "https://api.deepseek.com/v1",
        defaultModel = "deepseek-chat",
        requiresApiKey = true
    ),
    QWEN(
        id = 2,
        displayNameResId = R.string.engine_qwen,
        defaultBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        defaultModel = "qwen-turbo",
        requiresApiKey = true
    ),
    GLM(
        id = 3,
        displayNameResId = R.string.engine_glm,
        defaultBaseUrl = "https://open.bigmodel.cn/api/paas/v4",
        defaultModel = "glm-4-flash",
        requiresApiKey = true
    ),
    MIMO(
        id = 4,
        displayNameResId = R.string.engine_mimo,
        defaultBaseUrl = "https://api.minimax.chat/v1",
        defaultModel = "abab6.5g-chat",
        requiresApiKey = true
    ),
    OPENAI(
        id = 5,
        displayNameResId = R.string.engine_openai,
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-4o-mini",
        requiresApiKey = true
    ),
    CUSTOM(
        id = 6,
        displayNameResId = R.string.engine_custom,
        defaultBaseUrl = "https://api.openai.com/v1",
        defaultModel = "gpt-3.5-turbo",
        requiresApiKey = true
    ),
    // 免费翻译：MyMemory 公共 API（无需 key，沙箱内实测可用）。
    MYMEMORY(
        id = 7,
        displayNameResId = R.string.engine_mymemory,
        defaultBaseUrl = "https://api.mymemory.translated.net",
        defaultModel = "",
        requiresApiKey = false
    ),
    // 免费翻译：LibreTranslate（自托管或公共实例，标准 /translate 协议）。
    // 沙箱内公共实例 TLS 被拦截、无法实测，真机端按标准协议自测。
    LIBRETRANSLATE(
        id = 8,
        displayNameResId = R.string.engine_libretranslate,
        defaultBaseUrl = "https://libretranslate.com",
        defaultModel = "",
        requiresApiKey = false
    ),
    // 免费翻译：Google 免密端点（clients5）。
    // 无需 API Key / 无需登录，**实测（2026-09-22）可直连**并返回 JSON —— 见 translateViaGoogleFree。
    GOOGLE_FREE(
        id = 9,
        displayNameResId = R.string.engine_google_free,
        defaultBaseUrl = "https://clients5.google.com",
        defaultModel = "",
        requiresApiKey = false
    ),
    /**
     * v2.4.12：**本地 LLM 翻译**（端侧 llama.cpp；v2.8.1 起模型为 Index-Translate Omni 2B）。
     *
     * ## 为什么不复用 [QWEN]
     * [QWEN] 是**阿里云 DashScope 的在线接口**（要 API Key、按量计费）；
     * 本项是**完全离线**的端侧推理 —— 两者除了模型血缘外没有共同点
     * （一个走 HTTP、一个走 native 引擎）。混为一谈会让用户以为"填了 Key 就能离线"。
     *
     * ## 为什么不需要 API Key
     * 推理全在设备本地，没有任何网络请求 → [requiresApiKey] = false，
     * 面板据此**不显示** Key 输入框（见 `SubtitleSettingsPanel`）。
     *
     * ⚠️ 需先下载模型（`LocalLlmManager` / `LocalModelSection`）；
     *    未下载时本引擎返回空串 → 上层回落显示「原文」，不会崩也不会卡。
     */
    LOCAL_LLM(
        id = 10,
        displayNameResId = R.string.engine_local_llm,
        defaultBaseUrl = "",
        defaultModel = "",
        requiresApiKey = false
    ),

    /**
     * v2.6.3：**DeepL 官方 API**（Free / Pro 共用同一套协议）。
     *
     * ## 为什么加它
     * 现有引擎里，免密的 `BING` / `GOOGLE_FREE` 都是**网页端点的非官方调用**
     * （存在服务条款风险，见 `docs/CONTENT_AND_SERVICE_DISCLAIMER.md`）；
     * DeepL 是**官方接口、有明确条款**，且只需**一个 Key**，与现有的单 Key 输入框天然契合。
     * 免费档每月 50 万字符，够个人用户看几十部片。
     *
     * ⚠️ [defaultBaseUrl] 故意留空：Free 档的 Key 以 `:fx` 结尾、必须打 `api-free.deepl.com`，
     *    Pro 档打 `api.deepl.com` —— 由 [translateViaDeepl] 按 Key 后缀自动选择，
     *    用户也可以手填 Base URL 覆盖。
     */
    DEEPL(
        id = 11,
        displayNameResId = R.string.engine_deepl,
        defaultBaseUrl = "",
        defaultModel = "",
        requiresApiKey = true
    ),

    /**
     * v2.6.11：**Pollinations 免密钥大模型网关**（短请求模式）。
     *
     * ## 它是什么
     * 一个**公开的大模型推理网关**，无需注册、无需 API Key、无需登录。
     * 提供两种用法：
     *  - **短请求（GET）**：`GET https://text.pollinations.ai/<prompt>` → **纯文本**回复；
     *  - **OpenAI 兼容（POST）**：`POST /openai`，标准 `chat/completions` 报文。
     *
     * ## 为什么只用短请求
     * 实测延迟差一个数量级：**短请求约 1 秒，大模型模式 8–9 秒**；而免费层只开放
     * `openai-fast` 一个模型，用 POST 换来的能力提升有限、延迟却翻 8 倍。
     * 字幕是**逐条、实时**翻译，延迟优先 → 走 [translateViaPollinations] 的 GET 路径，
     * 不实现 POST（要 OpenAI 格式的用户本就有 `OPENAI` / `CUSTOM` 引擎可配）。
     *
     * ## 为什么不需要 API Key
     * 匿名即可用 → [requiresApiKey] = false，面板不显示 Key 输入框。
     * 代价是**免费层有频率限制**（连打会 429），由 `translateViaPollinations` 里的
     * 专用串行节流 + 冷却兜底处理。
     *
     * ⚠️ 与 `BING` / `GOOGLE_FREE` 的区别：那两个是**网页端点的非官方调用**（条款风险），
     *    Pollinations 是**服务方自己公开的接口**；但字幕文本同样会外发，仍属敏感内容禁区。
     */
    POLLINATIONS(
        id = 12,
        displayNameResId = R.string.engine_pollinations,
        defaultBaseUrl = "https://text.pollinations.ai",
        defaultModel = "",
        requiresApiKey = false
    ),

    /**
     * v2.6.11：**Reverso 免密钥翻译**（后端为 Lingvanex 引擎）。
     *
     * ## 为什么加它
     * 免密端点里现役的几家都有硬短板：MyMemory 单次 500 字节、配额按天算完就锁 10 分钟；
     * Pollinations 是 LLM 网关，短请求走 URL 路径、长文必然失败。Reverso 是**真正的
     * 机器翻译引擎**：实测**单条 1266 字符一次过**、中英双向质量稳定（无截断），
     * 延迟 0.8~1.7 秒，连续 3 次不触发限流 —— 目前免密钥通道里综合最好的一个。
     *
     * ## 协议
     * `POST {base}/translate/v1/translation`，JSON 报文：
     * ```
     * { "format":"text", "from":"eng", "to":"chi", "input":"...",
     *   "options": { "sentenceSplitter":true, "origin":"translation.web",
     *                "contextResults":false, "languageDetection":true } }
     * ```
     * 响应 `{"translation":["译文"], ...}` → 取 `translation[0]`。
     * 语言码用 **ISO 639-2 三字母**（eng / chi / jpn / kor / fra / ger / spa / rus）。
     *
     * ## 两个必须知道的点
     *  - `from` **是必填项**（网页端的「自动检测」是前端行为，API 不接受 `auto`）→
     *    由 [detectReversoSourceLang] 在本地做粗粒度判定，再用 `languageDetection:true` 兜底。
     *  - 端点前面挂着 **Cloudflare**：机房/代理 IP 会被托管挑战拦成 403（HTML 而非 JSON）。
     *    真机家用网络正常，但**必须带浏览器 UA**，OkHttp 默认 UA 更容易被判成机器人。
     *
     * ⚠️ 与 `BING` / `GOOGLE_FREE` 同属**网页端点的非官方调用**（条款风险，见
     *    `docs/CONTENT_AND_SERVICE_DISCLAIMER.md`）；字幕文本会外发，仍受敏感内容禁区约束。
     */
    REVERSO(
        id = 13,
        displayNameResId = R.string.engine_reverso,
        defaultBaseUrl = "https://api.reverso.net",
        defaultModel = "",
        requiresApiKey = false
    ),

    /**
     * v2.6.11：**OpenRouter `:free` 模型池**。
     *
     * ## 它是什么
     * OpenRouter 是**官方运营的模型聚合网关**（OpenAI 兼容协议），
     * 用一个 Key 可调用数百个模型，其中带 **`:free` 后缀**的一批**按 0 计费**
     * （`pricing.prompt == "0"`）——免费额度由各家 provider 出，平台不收钱。
     *
     * ## 为什么做成「池」
     * `:free` 模型不是长期合约：上游随时下线某个模型、或对它单独限流。
     * 钉死一个模型时，只要它当天不可用，整部片就翻不出来 ——
     * 所以按 [OpenRouterModelPool] 的策略**逐模型轮换 + 单模型冷却**，
     * 用户也可手填多个模型（逗号分隔）当作自定义小池。
     *
     * ## 为什么 [requiresApiKey] 仍是 true
     * 免费 ≠ 免密钥：`:free` 模型同样要 Key 才能鉴权（免费注册即可获取）。
     * 面板据此显示 Key 输入框；[defaultModel] 故意留空 = 「自动在池内挑选」，
     * UI 另有说明文案（`translate_openrouter_pool_hint`）。
     */
    OPENROUTER(
        id = 14,
        displayNameResId = R.string.engine_openrouter,
        defaultBaseUrl = "https://openrouter.ai/api/v1",
        defaultModel = "",
        requiresApiKey = true
    )
}

enum class TranslationDisplayMode(val id: Int, val displayNameResId: Int) {
    DUAL_LANGUAGE(0, R.string.subtitle_mode_bilingual),
    TARGET_ONLY(1, R.string.subtitle_mode_translated_only)
}

enum class TranslationTargetLanguage(
    val id: Int,
    val displayName: String,
    val code: String,
    val nameResId: Int
) {
    ZH(0, "简体中文", "zh", R.string.lang_zh),
    EN(1, "英语", "en", R.string.lang_en),
    JA(2, "日语", "ja", R.string.lang_ja),
    KO(3, "韩语", "ko", R.string.lang_ko),
    ZH_HANT(4, "繁体中文", "zh-TW", R.string.lang_zh_hant),
    FR(5, "法语", "fr", R.string.lang_fr),
    DE(6, "德语", "de", R.string.lang_de),
    ES(7, "西班牙语", "es", R.string.lang_es),
    RU(8, "俄语", "ru", R.string.lang_ru)
}

data class TranslationConfig(
    val isEnabled: Boolean = false,
    // v2.6.23（用户要求「设在默认位置」）：默认引擎从必应改为 Index-Translate（免密翻译 API，
    // 实测质量/延迟均优于其它免密通道；枚举声明位置也放在首位，面板 chip 排第一）。
    val engine: TranslationEngine = TranslationEngine.INDEX_TRANSLATE,
    val displayMode: TranslationDisplayMode = TranslationDisplayMode.DUAL_LANGUAGE,
    val targetLanguage: TranslationTargetLanguage = TranslationTargetLanguage.ZH,
    val apiKey: String = "",
    val baseUrl: String = "",
    val modelName: String = "",
    /**
     * v2.6.23（simul-subtitle 可移植清单 #4）：**术语表**，多行文本，每行「原文→译文」
     * （也接受 `:`/`=` 分隔）。非空时拼进 LLM 引擎的 system prompt（前缀缓存友好：
     * 固定内容全在 system，句间可复用）。对专用协议引擎（Reverso/Bing 等）无效。
     */
    val glossary: String = ""
)

class SubtitleTranslator(private val context: Context) {

    companion object {
        /** 单次播放会话最多翻译多少条（超出后不再发起新请求，已翻译的照常显示） */
        const val MAX_SESSION_TRANSLATIONS = 600

        /**
         * v2.0.155：会话上限**按引擎区分**（见 [sessionLimit]）。
         *
         * [MAX_SESSION_TRANSLATIONS]（600）继续作为 **MyMemory** 的上限 —— 它匿名额度最小
         * （5000 字符/天），保守值有必要；其余引擎放宽到 2000 条。
         * 原先一律 600，而长片字幕常有 800~1500 条 → 后半段永远翻不到，用户也不知道原因。
         */
        const val SESSION_LIMIT_DEFAULT = 2000

        // ===== 翻译缓存容量（v2.0.150 上调）=====

        /**
         * 磁盘缓存的「压缩阈值」：文件超过它才做一次整体重写（去重 + 裁剪）。
         *
         * 原值 4MB **偏小**：稍长的剧集就会把文件顶到阈值之上，而原实现重写后
         * 文件大小 ≈ 内存缓存全量、往往仍高于阈值 → **此后每次翻译都会触发一次
         * 全量重写**（每次几 MB 写盘），既慢又费电。现提升到 32MB，并配合下面的
         * 软上限让重写后文件明显回落，恢复正常「追加一行」的 O(1) 写入。
         */
        private const val DISK_CACHE_COMPACT_THRESHOLD_BYTES = 32L * 1024 * 1024

        /**
         * 缓存条目软上限（同时决定压缩后保留的条数）。
         * 约 20 万条 × 平均 ~120 字节 ≈ 24MB（低于 32MB 阈值）。
         */
        private const val CACHE_SOFT_MAX_ENTRIES = 200_000

        /** 启动时最多加载多少行（超大文件保护，避免首屏被 IO 拖住） */
        private const val CACHE_MAX_LOAD_LINES = 600_000

        // ===== v2.0.153：按语言分文件 + 失效策略（LRU / TTL / 版本）=====

        /** 缓存文件结构版本（写入文件头）。不匹配则整份作废（改名为 .stale 留档）。 */
        private const val CACHE_FORMAT_VERSION = 2

        /**
         * 缓存**内容**版本：译文口径发生不兼容变化时递增，旧缓存整体作废。
         * 用途：修正了系统性误译、或换了质量明显不同的模型后，不让旧译文继续被命中。
         *
         * ⚠️ v2.4.8 的「缓存 key 归一化扩展」（[normalizeCacheText] 增加全角半角统一与标点
         *    形式统一）**不递增此值** —— 它不改变任何一条已有译文，只是让更多原文能命中
         *    它们；旧缓存会在加载时经 [normalizeCacheKey] 自动归一化并去重。
         *    递增反而会让用户白白丢掉整份有价值的缓存，属破坏性操作。
         */
        private const val CACHE_CONTENT_VERSION = 1

        /** TTL：超过这么久没被命中的条目，在压缩时淘汰（180 天）。 */
        private const val CACHE_TTL_MS = 180L * 24 * 60 * 60 * 1000

        /** 命中元数据攒够这么多条就落盘一次，避免「每命中一次就写一次盘」。 */
        private const val META_FLUSH_DIRTY_THRESHOLD = 500

        /** 缓存目录与文件命名：`filesDir/translation/cache_<lang>.tsv` */
        private const val CACHE_DIR_NAME = "translation"
        private const val CACHE_FILE_PREFIX = "cache_"
        private const val CACHE_FILE_SUFFIX = ".tsv"

        /** 旧版单文件缓存（迁移源）：`filesDir/translation_cache.tsv` */
        private const val LEGACY_CACHE_FILE = "translation_cache.tsv"

        /** 预读翻译的前瞻窗口（秒）与单轮条数上限（云端并发可拉高到 12 条，本地模型在调用处收敛到 4 条） */
        private const val PREFETCH_LOOKAHEAD_MS = 60_000L
        private const val PREFETCH_MAX_ITEMS = 12

        /**
         * MyMemory 限速常量（v2.0.144）。
         * usagelimits.php：免费匿名 5000 字符/天（提交邮箱可到 50000），按字符计量，
         * 且会按调用频率限流；超限时**不返回 HTTP 错误**，而是把警告文案塞进
         * responseData.translatedText。这里用「最小请求间隔降速」+「错误文案识别」+
         * 「配额冷却」三层兜底，避免并发连打导致持续报错。
         */
        private const val MYMEMORY_MIN_INTERVAL_MS = 1_500L
        /** MyMemory 单次请求 q 的上限为 500 字节 */
        private const val MYMEMORY_MAX_QUERY_BYTES = 500
        /** 触发配额/限流后的冷却时长 */
        private const val MYMEMORY_COOLDOWN_MS = 10 * 60 * 1000L

        /**
         * Pollinations 短请求的节流常量（v2.6.11）。
         *
         * 免费层不需要 Key，但**按频率限流**：并发连打会直接 429。
         * 短请求本身约 1 秒返回，因此「专用串行 + 1.2 秒最小间隔」既不打满上游，
         * 也不会把字幕翻译拖到不可用（比 MyMemory 的 1.5 秒更短，因为单次更快）。
         */
        private const val POLLINATIONS_MIN_INTERVAL_MS = 1_200L
        /** 命中 429 后的冷却时长（秒级恢复，不必像 MyMemory 那样等 10 分钟） */
        private const val POLLINATIONS_COOLDOWN_MS = 60 * 1000L
        /**
         * 单条文本长度上限。
         *
         * 短请求模式把 prompt 放在 **URL 路径**里，长度受上游与中间代理的 URL 上限约束，
         * 且百分号编码后还会再膨胀 1~3 倍 → 超长文本必然失败，前置跳过更诚实。
         * 字幕单条通常 < 200 字符，800 留足余量。
         */
        private const val POLLINATIONS_MAX_TEXT_CHARS = 800

        /**
         * Reverso 节流常量（v2.6.11）。
         *
         * 实测**连续 3 次不触发限流**、单次 0.8~1.7 秒，比 MyMemory / Pollinations 都宽松，
         * 因此最小间隔取 0.9 秒（≈ 单次往返时间，串行时基本不额外等待）。
         * ⚠️ 仍然串行：Reverso 前面挂 Cloudflare，突发并发最容易招来挑战页。
         */
        private const val REVERSO_MIN_INTERVAL_MS = 900L
        /** 命中限流后的冷却时长：秒级恢复能力比 MyMemory 强，不必锁 10 分钟 */
        private const val REVERSO_COOLDOWN_MS = 60 * 1000L
        /**
         * 单条文本长度上限：实测 **1266 字符一次过、无截断**，
         * 留一倍余量取 3000（字幕单条通常 < 200 字符，整句预读也在范围内）。
         */
        private const val REVERSO_MAX_TEXT_CHARS = 3_000

        // ===== v2.6.11：OpenRouter `:free` 模型池 =====

        /**
         * 单条文本长度上限。
         *
         * `:free` 模型普遍有上下文限制（小的 64K，大的 1M），字幕单条远达不到；
         * 这里限制的其实是**单次请求的浪费**：免费额度按 token 计，超长文本除了拖慢
         * 没有收益。字幕单条通常 < 200 字符，4000 对「整句预读」也够。
         */
        private const val OPENROUTER_MAX_TEXT_CHARS = 4_000

        /**
         * 单条字幕**最多尝试几个模型**。
         *
         * 池可能很大（精选 5 + 发现十几个），一条字幕把整池试完会让延迟爆炸；
         * 取 3 —— 免费模型的失败高度相关（同期限流），再往后试收益很低。
         */
        private const val OPENROUTER_MAX_ATTEMPTS = 3

        /** 429 限流：单个模型冷却 60 秒（下一轮换别的模型，用户几乎无感） */
        private const val OPENROUTER_RATE_LIMIT_COOLDOWN_MS = 60 * 1000L

        /**
         * 模型不可用（404 / `No endpoints found`）的冷却：**30 分钟**。
         * 这类失败是「该模型当天没有可用 provider」，一分钟内重试必然还是失败，
         * 短冷却只会让每条字幕都白试一次。
         */
        private const val OPENROUTER_GONE_COOLDOWN_MS = 30 * 60 * 1000L

        /** 5xx / 超时 / 空内容：上游临时抖动，冷却 30 秒即可 */
        private const val OPENROUTER_TRANSIENT_COOLDOWN_MS = 30 * 1000L

        /**
         * 运行时发现结果的**缓存时长**。
         *
         * `/api/v1/models` 返回 ~800KB，不可能每条字幕都拉；但名单确实会变，
         * 所以设 10 分钟 TTL，而不是「一次进程内只拉一次」。
         */
        private const val OPENROUTER_DISCOVERY_TTL_MS = 10 * 60 * 1000L

        // ===== v2.6.11：Reverso 语言码（纯函数，放 companion 便于单测）=====

        /**
         * Reverso **目标**语言映射：ISO 639-2 **三字母码**（不是常见的两字母）。
         *
         * 简繁中文在 Reverso 里是两套码：`chi`（简体）/ `cht`（繁体），
         * 混用会让简体片全出繁体 —— 这类「同一门语言两个码」的映射必须有单测守着。
         */
        fun mapReversoLang(code: String): String = when (code) {
            "zh" -> "chi"
            "zh-TW" -> "cht"
            "en" -> "eng"
            "ja" -> "jpn"
            "ko" -> "kor"
            "fr" -> "fra"
            "de" -> "ger"
            "es" -> "spa"
            "ru" -> "rus"
            else -> "eng"
        }

        /**
         * 推断 Reverso 的**源语言**（`from` 必填，API 不接受 `auto`）。
         *
         * 只按「强特征字符」计数，不猜欧洲语言之间的区别（那正是 `languageDetection:true`
         * 该干的活）：假名 → 日，谚文 → 韩，汉字 → 中，西里尔 → 俄。
         * 特征字符占比不足 15% 时判为英语 —— 避免「英文句子夹一个中文词」被整句当中文。
         */
        fun detectReversoSourceLang(text: String): String {
            var han = 0
            var kana = 0
            var hangul = 0
            var cyrillic = 0
            var letters = 0
            for (ch in text) {
                if (!ch.isLetter()) continue
                letters++
                val c = ch.code
                when {
                    c in 0x3040..0x30FF -> kana++                           // 平假名/片假名
                    c in 0xAC00..0xD7AF || c in 0x1100..0x11FF -> hangul++  // 谚文
                    c in 0x4E00..0x9FFF || c in 0x3400..0x4DBF -> han++     // 汉字
                    c in 0x0400..0x04FF -> cyrillic++                       // 西里尔
                }
            }
            if (letters == 0) return "eng"
            // 假名优先：日文正文必带假名、同时含大量汉字，先判日再判中
            if (kana > 0 && kana * 100 / letters >= 5) return "jpn"
            val best = maxOf(han, hangul, cyrillic)
            if (best * 100 / letters < 15) return "eng"
            return when {
                best == hangul -> "kor"
                best == cyrillic -> "rus"
                else -> "chi"
            }
        }

        /**
         * v2.6.23（simul-subtitle 可移植清单 #4）：把多行术语表文本整理成提示词块（纯函数）。
         *
         * 每行「原文→译文」（也接受 `:` / `=` / Tab 分隔）；空行与无分隔符的行忽略；
         * 输出形如 `- 碳纤维 -> carbon fiber`。整体为空时返回空串（调用方不拼块）。
         */
        fun buildGlossaryPrompt(glossaryText: String): String {
            if (glossaryText.isBlank()) return ""
            val out = StringBuilder()
            for (rawLine in glossaryText.lineSequence()) {
                val line = rawLine.trim()
                if (line.isEmpty()) continue
                val sepIdx = line.indexOfFirst { it == '→' || it == ':' || it == '=' || it == '\t' }
                if (sepIdx <= 0) continue
                val src = line.substring(0, sepIdx).trim()
                val dst = line.substring(sepIdx + 1).trim().removePrefix("→").trim()
                if (src.isEmpty() || dst.isEmpty()) continue
                out.append("- ").append(src).append(" -> ").append(dst).append('\n')
            }
            return out.toString().trimEnd()
        }

        // ===== v2.4.8：缓存 key 归一化（纯函数，放 companion 便于单测）=====

        /**
         * 对**已拼好的 key**（形如 `zh:文本`）归一化。
         *
         * 单独抽出是因为加载旧磁盘缓存时也要走一遍：老文件里的 key 未归一化，
         * 直接入库会导致升级后全部命中不到；归一化后入库即可**自动迁移并去重**。
         */
        fun normalizeCacheKey(key: String): String {
            val sep = key.indexOf(':')
            if (sep <= 0) return key
            return key.substring(0, sep + 1) + normalizeCacheText(key.substring(sep + 1))
        }

        /**
         * 原文归一化 —— **缓存命中率的总入口**（v2.4.8 扩展）。
         *
         * 依次做三层，全部只做「保语义」的合并：
         *
         * | # | 层 | 例 | 依据 |
         * |---|---|---|---|
         * | ① | 空白折叠 | `"Hello  world"` → `"Hello world"` | 换行/多空格是排版差异 |
         * | ② | 全角半角统一 | `"ＡＢＣ１２３"` → `"ABC123"`、`"你好！"` → `"你好!"` | **同字符的两种宽度写法** |
         * | ③ | 标点形式统一 | `’`→`'`、`“”`→`"`、`—–`→`-`、`…`→`...` | **同一符号的排版变体** |
         *
         * ⚠️ **绝不做标点去除**：`12:30`/`1230`、`3.14`/`314`、`A.B`/`AB`、`真的？`/`真的`
         * 语义不同，塌缩到同一 key 会返回错误译文。本函数只回答「**这两个字符是不是同一个字符
         * 的两种写法**」——是则合并，否则一律保留。
         *
         * ⚠️ **改这里会同时影响磁盘缓存的读与写**（`parseCacheLine` / 迁移 / `appendDiskCache`
         *     都经 [normalizeCacheKey]）→ 旧缓存加载时会自动归一化并去重，**无需用户清缓存**。
         *     新增/修改映射时必须保证**幂等**（归一化结果再次归一化不变），否则会反复产生新 key。
         */
        fun normalizeCacheText(text: String): String {
            val sb = StringBuilder(text.length)
            var pendingSpace = false
            for (c in text) {
                // ② 全角空格并入空白处理
                if (c.isWhitespace() || c == '\u3000') {
                    if (sb.isNotEmpty()) pendingSpace = true
                    continue
                }
                if (pendingSpace) {
                    sb.append(' ')
                    pendingSpace = false
                }
                sb.append(normalizeCacheChar(c))
            }
            return sb.toString()
        }

        /**
         * 单字符归一化：全角 → 半角，标点变体 → 规范形式。**幂等**（`f(f(x)) == f(x)`）。
         *
         * 返回 [String] 而非 [Char]：因为 `…`（U+2026，单个码位的省略号）在语义上等价于
         * **三个点** `...`，必须**展开**才能与半角写法合并。若只映射成单个 `.`，
         * `"……"` 会变成 `".."` 而 `"..."` 保持 `"..."` → 两者永不相等，白做。
         *
         * ⚠️ 映射表刻意保持**保守**：只收录「业界公认为同一字符的等价写法」。
         *    模糊的（如中文顿号 `、`、句号 `。`、书名号 `《》`）一律**不收录** ——
         *    它们在中文里是有独立语义的标点，与任何半角符号都不构成「等价写法」。
         */
        fun normalizeCacheChar(c: Char): String = when (c) {
            // ── ② 全角字母/数字（U+FF01..U+FF5E）→ 半角（U+0021..U+007E），偏移量固定 0xFEE0
            in '\uFF10'..'\uFF19',   // ０-９
            in '\uFF21'..'\uFF3A',   // Ａ-Ｚ
            in '\uFF41'..'\uFF5A'    // ａ-ｚ
            -> (c.code - 0xFEE0).toChar().toString()

            // ── ② 全角标点（不在上段连续区间内，需逐个列出）
            '！' -> "!"
            '＂' -> "\""
            '＃' -> "#"
            '＄' -> "$"
            '％' -> "%"
            '＆' -> "&"
            '＇' -> "'"
            '（' -> "("
            '）' -> ")"
            '＊' -> "*"
            '＋' -> "+"
            '，' -> ","
            '－' -> "-"
            '．' -> "."
            '／' -> "/"
            '：' -> ":"
            '；' -> ";"
            '＜' -> "<"
            '＝' -> "="
            '＞' -> ">"
            '？' -> "?"
            '＠' -> "@"
            '［' -> "["
            '＼' -> "\\"
            '］' -> "]"
            '＾' -> "^"
            '＿' -> "_"
            '｀' -> "`"
            '｛' -> "{"
            '｜' -> "|"
            '｝' -> "}"
            '～' -> "~"

            // ── ③ 标点形式统一：同一符号的排版变体（不是不同符号）
            '\u2018', '\u2019', '\u2032' -> "'"    // ‘ ’ ′（弯单引号 / 角分）→ 直单引号
            '\u201C', '\u201D', '\u2033' -> "\""   // “ ” ″（弯双引号 / 角秒）→ 直双引号
            '\u2010', '\u2011', '\u2012', '\u2013', '\u2014', '\u2015', '\u2212' -> "-"
            //                ‐    ‑     ‒     –     —     ―     −  → 半角连字符/减号

            // ⚠️ 省略号必须**展开为三点**：`…`（单码位）与 `...`（三点）才是同一符号的两种写法。
            //    只映射成单个 '.' 会让 "……" → ".." 而 "..." → "..." → 永不相等，等于白做。
            '\u2026', '\u22EF' -> "..."           // … ⋯ → ...

            else -> c.toString()
        }
    }

    var config by mutableStateOf(TranslationConfig())
    var statusMessage by mutableStateOf(context.getString(R.string.subtitle_translate_ready))
    var isTranslating by mutableStateOf(false)

    /**
     * v2.6.24（直播 P2）：**直播模式**。
     *
     * 直播与点播的翻译诉求不同，这里用**一个开关**切两处行为
     * （而不是散在各个地方各写一次判断 —— 本项目「同一份数据两处登记」的老坑）：
     *
     * | 点播 | 直播 | 为什么 |
     * |---|---|---|
     * | 预读游标前方的字幕 | **不预读** | 直播没有"未来内容"，预读纯空转 |
     * | 结果落盘 TSV | **只留内存** | 直播内容不复现，落盘只会让缓存无限长 |
     *
     * ⚠️ v2.7.1 更正：**迟到译文不再丢弃**（用户明确要求）。哪怕这一刻的译文晚了、
     * 赶不上它对应的那句，它仍会写进缓存并回调上屏 —— 直播回看不了，宁可晚一点看到，
     * 也不要"这半句永远没有译文"。只有落盘与预读按直播态收敛。
     *
     * 由 UI 在 `isLiveStream` 变化时设置（见 VRPlayerScreen 的 LaunchedEffect），
     * 切回点播必须复位成 false，否则点播也不会落盘。
     */
    @Volatile
    var liveMode: Boolean = false

    /** 直播模式内存缓存上限（条）。超出按「最久未命中」淘汰一半，避免长时直播内存无限增长 */
    private val LIVE_CACHE_MAX_ENTRIES = 600

    /** 直播模式内存缓存的 TTL：超过 30 分钟未命中的译文直接清（直播台词不会重播） */
    private val LIVE_CACHE_TTL_MS = 30 * 60 * 1000L

    /**
     * v2.6.24（直播 P2）：内存缓存的**上限与 TTL**（只在 [liveMode] 生效）。
     *
     * 点播的缓存是**资产**（下次看同一片直接命中），直播的缓存是**一次性**的，
     * 所以这里做两道约束：
     *  1. 超过 30 分钟没被命中的条目直接清（直播的台词不会重播）；
     *  2. 仍超 [LIVE_CACHE_MAX_ENTRIES] 时按「最久未命中」淘汰一半。
     */
    private fun trimLiveCacheIfNeeded() {
        if (!liveMode) return
        val now = System.currentTimeMillis()
        val expired = translationCache.keys.filter { k ->
            val meta = cacheMeta[k] ?: return@filter false
            now - meta[0] > LIVE_CACHE_TTL_MS
        }
        for (k in expired) {
            translationCache.remove(k)
            cacheMeta.remove(k)
        }
        if (translationCache.size <= LIVE_CACHE_MAX_ENTRIES) return
        val victims = translationCache.keys
            .sortedBy { cacheMeta[it]?.get(0) ?: 0L }        // 最久未命中优先
            .take(translationCache.size - LIVE_CACHE_MAX_ENTRIES / 2)
        for (k in victims) {
            translationCache.remove(k)
            cacheMeta.remove(k)
        }
        Log.i(
            "SubtitleTranslator",
            "直播模式缓存收敛：TTL 清 $expired 条 / LRU 淘汰 ${victims.size} 条，剩 ${translationCache.size}"
        )
    }

    /**
     * v2.6.24（直播 P3）：位置剧烈跳变（重连 / 切码率 / 追到实时边缘）时清空**内存**译文。
     *
     * 只清内存不清盘：① 直播本来就不落盘（见 [appendDiskCache]）；② 点播侧的磁盘缓存
     * 是用户资产，任何"直播动作"都不该动它。
     */
    fun clearLiveMemoryCache() {
        val n = translationCache.size
        translationCache.clear()
        cacheMeta.clear()
        metaDirty.set(0)
        Log.i("SubtitleTranslator", "直播跳变 → 清空内存译文 $n 条")
    }

    // Translation cache: key = "$targetLangCode:$sourceText" -> translated text
    private val translationCache = ConcurrentHashMap<String, String>()

    /**
     * v2.0.153：命中元数据 `key -> [lastUsedMs, hitCount]`，供 **LRU 淘汰**与统计使用。
     *
     * 刻意放进**独立**的 map（而不是改造 translationCache 的 value 类型）：
     * 这样全项目 10 余处 `translationCache[...]` 读写点一行都不用动，改动面最小、风险最低。
     */
    private val cacheMeta = ConcurrentHashMap<String, LongArray>()

    /** 自上次落盘以来被"命中"更新过的元数据条数（攒够阈值才重写文件） */
    private val metaDirty = java.util.concurrent.atomic.AtomicInteger(0)

    /** 缓存命中 / 未命中计数（本次进程内累计，供统计面板展示命中率） */
    private val cacheHits = java.util.concurrent.atomic.AtomicInteger(0)
    private val cacheMisses = java.util.concurrent.atomic.AtomicInteger(0)

    /** 当前已加载进内存的目标语言（懒加载：切换语言时卸载旧语言、加载新语言） */
    @Volatile
    private var loadedLangTag: String? = null
    private val langLoadLock = Any()

    /**
     * v2.0.153：翻译缓存改为**按目标语言分文件**落盘。
     *
     * 目录 `filesDir/translation/`，文件 `cache_<lang>.tsv`（如 `cache_zh.tsv`）。
     * 好处：① 启动只加载当前语言，首屏更快；② 可单独查看/清空某语言词库；
     * ③ 单文件体积更小，压缩重写更快。放 filesDir（而非 cacheDir）是因为
     * 系统可能清理 cache，而翻译结果值得留存。
     */
    private val cacheDir by lazy { java.io.File(context.filesDir, CACHE_DIR_NAME) }

    private fun cacheFileFor(langTag: String) =
        java.io.File(cacheDir, "$CACHE_FILE_PREFIX${langTag.replace('/', '_')}$CACHE_FILE_SUFFIX")

    /** v2.0.153 之前的单文件缓存（迁移后改名保留，不直接删） */
    private val legacyCacheFile by lazy { java.io.File(context.filesDir, LEGACY_CACHE_FILE) }

    private val diskWriteLock = Any()

    /** 文件头：`#v2|1`（结构版本 | 内容版本） */
    private fun cacheHeader() = "#v$CACHE_FORMAT_VERSION|$CACHE_CONTENT_VERSION\n"

    /** 磁盘缓存在 scope 就绪后异步加载（scope 声明在下方，故此处不做前向引用） */
    private fun startDiskCacheLoad() {
        val lang = config.targetLanguage.code
        loadedLangTag = lang
        scope.launch {
            migrateLegacyCacheIfNeeded()
            loadDiskCache(lang)
        }
    }

    /** 解析结果（v2.0.153：key/value + LRU 元数据） */
    private data class ParsedCacheEntry(
        val key: String,
        val value: String,
        val lastUsedMs: Long,
        val hitCount: Long
    )

    /**
     * 解析一行缓存。兼容两代格式：
     *  - v2：`key<TAB>译文<TAB>lastUsedMs<TAB>hitCount`
     *  - v1：`key<TAB>译文`（无时间信息 → lastUsed 记作"现在"，避免升级后老词条立刻被 TTL 清掉）
     */
    private fun parseCacheLine(line: String, now: Long): ParsedCacheEntry? {
        if (line.isBlank() || line.startsWith("#")) return null
        val parts = line.split('\t')
        if (parts.size < 2) return null
        val rawKey = parts[0]
        val value = unescapeCache(parts[1])
        if (rawKey.isBlank() || value.isBlank()) return null
        return ParsedCacheEntry(
            key = normalizeCacheKey(rawKey),
            value = value,
            lastUsedMs = parts.getOrNull(2)?.toLongOrNull() ?: now,
            hitCount = parts.getOrNull(3)?.toLongOrNull() ?: 0L
        )
    }

    private fun putEntry(e: ParsedCacheEntry) {
        translationCache[e.key] = e.value
        cacheMeta[e.key] = longArrayOf(e.lastUsedMs, e.hitCount)
    }

    /** 文件头版本不匹配：改名 `.stale` 留档后作废（不删，便于排查） */
    private fun markStale(file: java.io.File) {
        try {
            val stale = java.io.File(file.parentFile, file.name + ".stale")
            if (stale.exists()) stale.delete()
            file.renameTo(stale)
            Log.w("SubtitleTranslator", "缓存版本不匹配，已作废：${file.name} → ${stale.name}")
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "缓存作废失败：${e.message}")
        }
    }

    private fun loadDiskCache(langTag: String) {
        val file = cacheFileFor(langTag)
        if (!file.exists()) return
        val now = System.currentTimeMillis()
        val fileMb = file.length() / 1048576.0
        var loaded = 0
        var lines = 0
        var headerCompatible = true
        try {
            file.bufferedReader(Charsets.UTF_8).use { reader ->
                // 首行可能是文件头（#v2|1），也可能是老格式的数据行
                val first = reader.readLine()
                if (first != null && first.startsWith("#")) {
                    val seg = first.substring(1).split('|')
                    val fmt = seg.getOrNull(0)?.removePrefix("v")
                    val content = seg.getOrNull(1)
                    if (fmt != CACHE_FORMAT_VERSION.toString() || content != CACHE_CONTENT_VERSION.toString()) {
                        headerCompatible = false
                    }
                } else if (first != null) {
                    lines++
                    parseCacheLine(first, now)?.let { putEntry(it); loaded++ }
                }
                if (!headerCompatible) return@use
                // 用 readLine 循环而非 forEachLine：便于在超大文件上**提前收手**
                while (loaded < CACHE_MAX_LOAD_LINES) {
                    val line = reader.readLine() ?: break
                    lines++
                    parseCacheLine(line, now)?.let { putEntry(it); loaded++ }
                }
            }
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "翻译缓存加载失败：${e.message}")
            return
        }
        if (!headerCompatible) {
            markStale(file)
            return
        }
        Log.i(
            "SubtitleTranslator",
            "翻译缓存加载完成 [$langTag]：$loaded 条（读取 $lines 行 / 文件 ${"%.1f".format(fileMb)}MB）"
        )
    }

    /**
     * v2.0.153：把旧版单文件缓存 `translation_cache.tsv` 按目标语言前缀**拆分**到
     * `translation/cache_<lang>.tsv`，完成后把旧文件改名 `.migrated` 留档（不删）。
     *
     * 幂等：① 旧文件不存在 → 直接返回；② 迁移中途失败 → 下次启动重做（重复行按 key 覆盖，无害）。
     * 先改名为 `.migrating` 再拆分，避免迁移中被并发重复触发。
     */
    private fun migrateLegacyCacheIfNeeded() {
        if (!legacyCacheFile.exists()) return
        try {
            val migrating = java.io.File(legacyCacheFile.parentFile, LEGACY_CACHE_FILE + ".migrating")
            if (migrating.exists()) migrating.delete()
            if (!legacyCacheFile.renameTo(migrating)) {
                Log.w("SubtitleTranslator", "旧缓存迁移：改名失败，跳过")
                return
            }
            cacheDir.mkdirs()
            val buckets = HashMap<String, StringBuilder>()
            var total = 0
            migrating.bufferedReader(Charsets.UTF_8).use { reader ->
                while (true) {
                    val line = reader.readLine() ?: break
                    val tab = line.indexOf('\t')
                    if (tab <= 0) continue
                    val rawKey = line.substring(0, tab)
                    val sep = rawKey.indexOf(':')
                    if (sep <= 0) continue
                    val lang = rawKey.substring(0, sep)
                    val value = line.substring(tab + 1)
                    if (value.isBlank()) continue
                    buckets.getOrPut(lang) { StringBuilder() }
                        .append(normalizeCacheKey(rawKey)).append('\t').append(value).append('\n')
                    total++
                }
            }
            var written = 0
            for ((lang, sb) in buckets) {
                val target = cacheFileFor(lang)
                if (target.exists()) {
                    target.appendText(sb.toString(), Charsets.UTF_8)
                } else {
                    target.writeText(cacheHeader() + sb.toString(), Charsets.UTF_8)
                }
                written++
            }
            val done = java.io.File(legacyCacheFile.parentFile, LEGACY_CACHE_FILE + ".migrated")
            if (done.exists()) done.delete()
            migrating.renameTo(done)
            Log.i("SubtitleTranslator", "旧缓存已迁移：$total 条 → $written 个语言文件（原文件改名 .migrated）")
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "旧缓存迁移失败：${e.message}")
        }
    }

    /**
     * 追加一条到磁盘缓存（TSV 4 列；译文里的换行/制表符转义后写入）。
     *
     * v2.0.153：**按 key 里的目标语言前缀路由到对应文件** —— 即使正在切换语言，
     * 也不会把译文写进错误的文件。
     */
    private fun appendDiskCache(key: String, value: String) {
        // v2.6.24（直播 P2）：**直播不落盘**。直播内容不会重播，写进 TSV 只会让
        // 缓存文件随时间无限增长（长时挂直播一下午就是几万条），且会稀释点播的命中率。
        if (liveMode) return
        try {
            val langTag = key.substringBefore(':')
            val file = cacheFileFor(langTag)
            synchronized(diskWriteLock) {
                cacheDir.mkdirs()
                // 体积保护：超过压缩阈值才整体重写（去重 + TTL/LRU 淘汰），其余情况只追加一行
                if (file.exists() && file.length() > DISK_CACHE_COMPACT_THRESHOLD_BYTES) {
                    rewriteDiskCache(langTag)
                    return
                }
                if (!file.exists()) {
                    file.writeText(cacheHeader(), Charsets.UTF_8)
                }
                file.appendText(
                    "$key\t${escapeCache(value)}\t${System.currentTimeMillis()}\t0\n",
                    Charsets.UTF_8
                )
            }
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "翻译缓存写入失败：${e.message}")
        }
    }

    /**
     * 重写某个语言的缓存文件：**去重 + TTL 过期 + LRU 淘汰到软上限**。
     *
     * v2.0.150 修的是「重写后文件仍大于阈值 → 此后每次写入都全量重写」；
     * v2.0.153 在此基础上把淘汰策略由「随机砍」换成**真 LRU**：
     *  1. 先剔除超过 [CACHE_TTL_MS] 未被命中的条目；
     *  2. 仍超 [CACHE_SOFT_MAX_ENTRIES] 时，按 **(命中次数升序, 最近使用时间升序)** 淘汰
     *     —— 优先丢弃「用得少且久未用」的，而不是按 HashMap 迭代序随机砍（旧行为可能
     *     把最常用的句子淘汰掉）。
     */
    private fun rewriteDiskCache(langTag: String) {
        try {
            val now = System.currentTimeMillis()
            val prefix = "$langTag:"

            // 1) TTL 过期
            var expired = 0
            for (k in translationCache.keys.filter { it.startsWith(prefix) }) {
                val meta = cacheMeta[k] ?: continue
                if (now - meta[0] > CACHE_TTL_MS) {
                    translationCache.remove(k)
                    cacheMeta.remove(k)
                    expired++
                }
            }

            // 2) 仍超软上限 → LRU（低频 + 久未用优先淘汰）
            val remain = translationCache.keys.filter { it.startsWith(prefix) }
            var evicted = 0
            if (remain.size > CACHE_SOFT_MAX_ENTRIES) {
                val victims = remain
                    .sortedWith(
                        compareBy(
                            { cacheMeta[it]?.get(1) ?: 0L },
                            { cacheMeta[it]?.get(0) ?: 0L }
                        )
                    )
                    .take(remain.size - CACHE_SOFT_MAX_ENTRIES)
                for (k in victims) {
                    translationCache.remove(k)
                    cacheMeta.remove(k)
                    evicted++
                }
            }

            // 3) 写文件（只写该语言的条目）
            val file = cacheFileFor(langTag)
            var count = 0
            synchronized(diskWriteLock) {
                cacheDir.mkdirs()
                val sb = StringBuilder(2048)
                sb.append(cacheHeader())
                for ((k, v) in translationCache) {
                    if (!k.startsWith(prefix)) continue
                    if (k.isBlank() || v.isBlank()) continue
                    val meta = cacheMeta[k]
                    sb.append(k).append('\t').append(escapeCache(v)).append('\t')
                        .append(meta?.get(0) ?: now).append('\t').append(meta?.get(1) ?: 0L)
                        .append('\n')
                    count++
                }
                file.writeText(sb.toString(), Charsets.UTF_8)
            }
            Log.i(
                "SubtitleTranslator",
                "缓存已重写 [$langTag]：$count 条 / ${file.length() / 1024}KB（TTL 过期 $expired / LRU 淘汰 $evicted）"
            )
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "翻译缓存重写失败：${e.message}")
        }
    }

    // ===== v2.0.153：命中记录 / 语言切换 / 统计 / 清理 =====

    /**
     * 命中缓存：更新 LRU 元数据（最近使用时间 + 命中次数）。
     *
     * 元数据**攒够 [META_FLUSH_DIRTY_THRESHOLD] 条才落盘**（后台重写当前语言文件），
     * 否则每翻一句字幕都要写一次盘 —— 那正是 v2.0.150 修掉的问题。
     */
    private fun touchCache(key: String) {
        val now = System.currentTimeMillis()
        val meta = cacheMeta.getOrPut(key) { longArrayOf(now, 0L) }
        meta[0] = now
        meta[1] = meta[1] + 1
        cacheHits.incrementAndGet()
        // v2.6.24（直播 P2）：直播下跳过「攒够条数就重写语言文件」的自动落盘。
        // ⚠️ 只挡这里不够：rewriteDiskCache 内部是"把内存全量写回文件"，直播的
        //   一次性译文照样会被写进去 —— 所以真正的防线是 appendDiskCache 的短路，
        //   这里只负责不让它被「命中计数」意外触发（省掉一次全量 IO）。
        if (metaDirty.incrementAndGet() >= META_FLUSH_DIRTY_THRESHOLD && !liveMode) {
            metaDirty.set(0)
            loadedLangTag?.let { lang -> scope.launch { rewriteDiskCache(lang) } }
        }
    }

    /** 未命中缓存（即将发请求）：仅计数，供命中率统计 */
    private fun noteCacheMiss() {
        cacheMisses.incrementAndGet()
    }

    /**
     * 确保内存里装的是**当前目标语言**的缓存（语言切换时懒加载）。
     *
     * 切走时先把旧语言的元数据落盘，再清空内存、加载新语言 —— 否则内存里会越攒越多语言，
     * 「启动只加载当前语言」也就失去意义。
     */
    private fun ensureLanguageLoaded(langTag: String) {
        if (loadedLangTag == langTag) return
        synchronized(langLoadLock) {
            if (loadedLangTag == langTag) return
            val prev = loadedLangTag
            loadedLangTag = langTag
            scope.launch {
                try {
                    if (prev != null) rewriteDiskCache(prev)
                    translationCache.clear()
                    cacheMeta.clear()
                    metaDirty.set(0)
                    loadDiskCache(langTag)
                } catch (e: Exception) {
                    Log.w("SubtitleTranslator", "切换语言缓存失败：${e.message}")
                }
            }
        }
    }

    /** 单语言缓存统计（供设置面板展示） */
    data class LangCacheStat(val langTag: String, val entries: Int, val bytes: Long)

    val cacheHitCount: Int get() = cacheHits.get()
    val cacheMissCount: Int get() = cacheMisses.get()

    /** 命中率 0f~1f；一次都没查过时为 0 */
    val cacheHitRate: Float
        get() {
            val h = cacheHits.get()
            val m = cacheMisses.get()
            val t = h + m
            return if (t == 0) 0f else h.toFloat() / t
        }

    /** 当前语言已加载进内存的条目数 */
    val currentLangEntryCount: Int
        get() = loadedLangTag?.let { p -> translationCache.keys.count { it.startsWith("$p:") } } ?: 0

    /** 当前语言标签（zh / zh-TW / en …） */
    val currentLangTag: String get() = loadedLangTag ?: config.targetLanguage.code

    /** 扫描缓存目录，统计各语言的条目数与文件体积（**IO 操作，请后台线程调用**） */
    fun scanCacheStats(): List<LangCacheStat> {
        if (!cacheDir.exists()) return emptyList()
        val list = cacheDir.listFiles { f ->
            f.isFile && f.name.startsWith(CACHE_FILE_PREFIX) && f.name.endsWith(CACHE_FILE_SUFFIX)
        } ?: return emptyList()
        return list.map { f ->
            val lang = f.name.removePrefix(CACHE_FILE_PREFIX).removeSuffix(CACHE_FILE_SUFFIX)
            LangCacheStat(lang, countCacheLines(f), f.length())
        }.sortedByDescending { it.entries }
    }

    /** 数一个缓存文件里的有效条目数（跳过文件头） */
    private fun countCacheLines(f: java.io.File): Int {
        var n = 0
        try {
            f.bufferedReader(Charsets.UTF_8).use { r ->
                while (true) {
                    val line = r.readLine() ?: break
                    if (line.isBlank() || line.startsWith("#")) continue
                    n++
                }
            }
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "统计缓存条目失败：${e.message}")
        }
        return n
    }

    /** 清空**指定语言**的缓存（内存 + 磁盘；`.migrated` / `.stale` 归档文件不动） */
    fun clearCacheFor(langTag: String) {
        val prefix = "$langTag:"
        for (k in translationCache.keys.filter { it.startsWith(prefix) }) {
            translationCache.remove(k)
            cacheMeta.remove(k)
        }
        metaDirty.set(0)
        try {
            cacheFileFor(langTag).delete()
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "删除缓存文件失败：${e.message}")
        }
        Log.i("SubtitleTranslator", "已清空 [$langTag] 的翻译缓存")
    }

    /** 清空**全部语言**的缓存（内存 + 磁盘） */
    fun clearAllCaches() {
        translationCache.clear()
        cacheMeta.clear()
        metaDirty.set(0)
        try {
            cacheDir.listFiles()?.forEach { f ->
                if (f.name.startsWith(CACHE_FILE_PREFIX) && f.name.endsWith(CACHE_FILE_SUFFIX)) f.delete()
            }
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "清空缓存目录失败：${e.message}")
        }
        Log.i("SubtitleTranslator", "已清空全部翻译缓存")
    }

    // ===== 缓存 key 归一化（v2.0.151：提升命中率）=====

    /**
     * 生成缓存 key：`目标语言 + 归一化后的原文`。
     *
     * 归一化做三件事（v2.4.8 起扩展，见 [normalizeCacheText]）：**空白折叠 + 全角半角统一 +
     * 标点形式统一**。字幕里同一句话常因换行/多空格/全角半角/标点变体差异被当成两条
     * （`"Hello  world"` vs `"Hello world"`、`"你好！"` vs `"你好!"`），归一后命中同一条缓存
     * —— **等效扩大词库、提升命中率**，直接降低 MyMemory 等云端引擎的额度消耗。
     *
     * ⚠️ **仍然刻意不做**两件事：
     * 1. **大小写折叠**：`"US"`（美国）与 `"us"`（我们）语义完全不同。
     * 2. **标点去除**（而非形式统一）：`"12:30"` 与 `"1230"`、`"3.14"` 与 `"314"`、
     *    `"A.B"` 与 `"AB"`、`"真的？"` 与 `"真的"` 都会被错误合并 ——
     *    返回不合适译文的代价，远大于多翻一次的代价。
     *
     * 判据很简单：**只合并「同一字符的两种写法」，绝不合并「两个不同字符」**。
     */
    private fun makeCacheKey(targetLang: String, text: String): String =
        normalizeCacheKey(targetLang + ":" + text)

    /**
     * v2.6.23：**只读**查询译文缓存（不触发网络请求、不写缓存）。
     *
     * 用途：AI 弹幕链路（`DanmuSubtitleSnippet`）拿「原文 + 译文」双语素材 ——
     * `SubtitleCue.text` 恒为原文，译文只存在于本缓存（字幕显示层也是这样取的）。
     * 未命中返回 `null`，调用方退回只用原文。
     */
    fun peekTranslation(sourceText: String): String? {
        val key = makeCacheKey(config.targetLanguage.code, sourceText)
        return translationCache[key]?.takeIf { it.isNotBlank() }
    }

    /**
     * 对**已拼好的 key** 归一化（形如 `zh:文本`）。
     *
     * v2.4.8 起实现已移到 `companion object`（纯函数，便于单测直接调用），
     * 这里保留 thin wrapper 是为了不动全项目 10 余处既有调用点。
     */
    private fun normalizeCacheKey(key: String): String = Companion.normalizeCacheKey(key)

    /**
     * 原文归一化（v2.4.8 扩展：空白折叠 + 全角半角统一 + 标点形式统一）。
     *
     * ⚠️ 实现与完整说明见 `companion object` 中的同名函数。
     */
    private fun normalizeCacheText(text: String): String = Companion.normalizeCacheText(text)

    private fun normalizeCacheChar(c: Char): String = Companion.normalizeCacheChar(c)


    private fun escapeCache(s: String) = s.replace("\\", "\\\\").replace("\n", "\\n").replace("\t", "\\t")

    private fun unescapeCache(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    else -> { sb.append(c); i++ }
                }
            } else {
                sb.append(c); i++
            }
        }
        return sb.toString()
    }

    // In-flight request deduplication: key = "$targetLangCode:$sourceText" -> listeners.
    // Multiple calls for the same text while a request is in flight share a single HTTP request.
    private val pendingTranslations = ConcurrentHashMap<String, MutableList<(String) -> Unit>>()

    // 并发度 6（LLM/云端 API 并发可显著缩短整片与预读耗时；MyMemory/Pollinations/Reverso/LocalLlm 各自串行）
    private val translationSemaphore = Semaphore(6)
    private val thinkProbeLock = Mutex()

    // v2.0.144：MyMemory 专用节流器。与 translationSemaphore 不同，这里要求
    // 「串行 + 最小间隔」——MyMemory 按调用频率限流，并发连打最容易触发报错。
    private val myMemoryPacer = Mutex()
    private var myMemoryLastCallMs = 0L
    /** 配额/限流触发后的冷却截止时间（ms）；冷却期内直接跳过，不再打接口 */
    private var myMemoryCooldownUntilMs = 0L

    // v2.6.11：Pollinations 专用节流器。**独立于 MyMemory 的一套**——
    // 两者限速口径不同（1.2s vs 1.5s、冷却 1min vs 10min），共用变量会互相踩。
    // ⚠️ 也不用 translationSemaphore(4) 的并发额度：免费层对并发最敏感，
    //    这里必须**串行**（Mutex 天然串行），否则 4 路并发连打立刻 429。
    private val pollinationsPacer = Mutex()
    private var pollinationsLastCallMs = 0L
    /** 429 后的冷却截止时间（ms）；冷却期内直接跳过并提示剩余秒数 */
    private var pollinationsCooldownUntilMs = 0L

    // v2.6.11：Reverso 专用节流器（与 Pollinations 那套**各自独立**：
    // 限速口径不同 0.9s vs 1.2s，共用变量会互相踩，见「同一份数据两处登记」的老坑）。
    private val reversoPacer = Mutex()
    private var reversoLastCallMs = 0L
    /** 限流后的冷却截止时间（ms）；冷却期内直接跳过并提示剩余秒数 */
    private var reversoCooldownUntilMs = 0L

    // v2.6.11：OpenRouter `:free` 池状态。
    // ⚠️ 与前面三个引擎的「单变量冷却」不同 —— 这里是**按模型 id 分别冷却**：
    //    「池」的意义就是某模型被限流只影响它自己，其余模型照常可用。
    //    用一个全局变量会让「换模型重试」等价于「整体停摆」，池就白做了。
    private val openRouterModelCooldownUntil = ConcurrentHashMap<String, Long>()

    /** 运行时从 `/api/v1/models` 发现的 `:free` 候选（已过滤/去重），进程内缓存 */
    @Volatile
    private var openRouterDiscovered: List<String> = emptyList()

    /** 上面那份发现结果的时间戳（ms），配合 [OPENROUTER_DISCOVERY_TTL_MS] 判断是否该重拉 */
    @Volatile
    private var openRouterDiscoveredAtMs = 0L

    /**
     * 网页/免密端点通用 UA（v2.6.11）。
     *
     * Pollinations 与 Google clients5 都是「面向浏览器/公开网关」的端点，
     * 用浏览器 UA 比 OkHttp 默认 UA 更不容易被前置防护拦下 —— 两处共用一份，
     * 避免以后要改时漏改一处（本项目「同一份数据两处登记」的老坑）。
     */
    private val freeEndpointUserAgent =
        "Mozilla/5.0 (Linux; Android 13; Pixel 6) AppleWebKit/537.36 " +
            "(KHTML, like Gecko) Chrome/122.0 Mobile Safari/537.36"

    private val httpClient = OkHttpClient.Builder()
        .dispatcher(Dispatcher().apply {
            maxRequests = 64
            maxRequestsPerHost = 8
        })
        .connectionPool(ConnectionPool(8, 2, TimeUnit.MINUTES))
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .build()

    private val scope = CoroutineScope(Dispatchers.IO)
    private var batchTranslationJob: Job? = null

    /** v127：预读翻译任务（游标大幅跳转或切换引擎/语言时取消重建） */
    private var prefetchTranslationJob: Job? = null
    private var lastPrefetchCursorMs: Long = Long.MIN_VALUE
    private var lastPrefetchEngine: TranslationEngine? = null
    private var lastPrefetchLang: String = ""

    /**
     * v127e：翻译用量控制，防止把免费端点/API 额度一次性用光。
     *
     * 现实问题是两条路一起放大用量：整片批量翻译（一条不落）+ 预读翻译（每 90 秒
     * 窗口再来一轮）。这里做三层约束：
     *  1. [sessionLimit]：单次播放会话的翻译总条数上限，达到即停止新增请求；
     *  2. 预读窗口收敛为 [PREFETCH_LOOKAHEAD_MS]，单轮条数上限 [PREFETCH_MAX_ITEMS]；
     *  3. 命中内存/磁盘缓存的条目不计入用量，也不会发请求。
     */
    private val sessionTranslated = java.util.concurrent.atomic.AtomicInteger(0)

    /**
     * 本次会话的翻译条数上限（v2.0.155：**按引擎区分**）。
     * MyMemory 走保守值 600（匿名仅 5000 字符/天），其余引擎 2000。
     */
    val sessionLimit: Int
        get() = if (config.engine == TranslationEngine.MYMEMORY) MAX_SESSION_TRANSLATIONS
        else SESSION_LIMIT_DEFAULT

    /** 已翻译条数（供 UI 展示用量） */
    val sessionUsage: Int get() = sessionTranslated.get()

    /** 是否已触及本次会话的翻译上限 */
    val isSessionLimitReached: Boolean get() = sessionTranslated.get() >= sessionLimit

    init {
        // scope 已就绪，异步加载磁盘缓存（文件可能上千行，不能阻塞构造）
        startDiskCacheLoad()
    }

    fun getActiveBaseUrl(): String {
        return if (config.baseUrl.isNotBlank()) config.baseUrl else config.engine.defaultBaseUrl
    }

    fun getActiveModel(): String {
        return if (config.modelName.isNotBlank()) config.modelName else config.engine.defaultModel
    }

    /**
     * Translates text and returns a display-ready string (formatted by displayMode).
     *
     * Multi-line subtitle text is translated line by line so the translated block
     * keeps the same number of lines as the original, and results appear
     * progressively: each finished line updates the display immediately while the
     * remaining lines still show the source text.
     */
    fun translateOrOriginal(text: String, onTranslated: ((String) -> Unit)? = null): String {
        if (!config.isEnabled || text.isBlank()) return text
        // v2.0.153：目标语言变了就懒加载对应语言的缓存文件（旧的先落盘再切）
        ensureLanguageLoaded(config.targetLanguage.code)

        val lines = text.split("\n")
        if (lines.size > 1) {
            return translateMultiLine(lines, onTranslated)
        }
        return translateSingleLine(text, onTranslated)
    }

    private fun translateSingleLine(text: String, onTranslated: ((String) -> Unit)? = null): String {
        val targetLang = config.targetLanguage.code
        val cacheKey = makeCacheKey(targetLang, text)

        val cached = translationCache[cacheKey]
        if (cached != null) {
            touchCache(cacheKey)
            return formatOutput(text, cached)
        }
        noteCacheMiss()

        // Deduplicate: if a request for this exact text is already in flight, only
        // register the listener and return the original text without starting a new request.
        synchronized(pendingTranslations) {
            val existing = pendingTranslations[cacheKey]
            if (existing != null) {
                onTranslated?.let { existing.add(it) }
                return text
            }
            pendingTranslations[cacheKey] = mutableListOf<((String) -> Unit)>().also { list ->
                onTranslated?.let { list.add(it) }
            }
        }

        // Trigger asynchronous translation with automatic retries on failure.
        // The pending entry stays registered during the retries so concurrent calls
        // for the same text keep sharing this single attempt.
        // 🔴 v2.4.16：**本地引擎不重试**。
        //    单次推理几十秒，重试 3 次就是几分钟；而且本地失败的原因通常是
        //    「模型未下载 / 内存不足 / 推理库缺失」这类**重试也不会变好**的情况，
        //    徒增等待却拿不到结果。云端引擎保持 3 次重试（网络抖动确实值得重试）。
        val maxAttempts = if (config.engine == TranslationEngine.LOCAL_LLM) 1 else 3
        scope.launch {
            var translatedText = ""
            for (attempt in 1..maxAttempts) {
                translatedText = fetchTranslation(text, targetLang)
                if (translatedText.isNotBlank()) break
                if (attempt < maxAttempts) {
                    delay(400L * attempt) // backoff: 0.4s, 0.8s
                }
            }
            val listeners = synchronized(pendingTranslations) { pendingTranslations.remove(cacheKey) }
            // v2.6.24（直播 P2）：**迟到的译文丢弃** —— 不写缓存也不上屏。
            // 直播里"这句已经说完了译文才到"等于噪声：上屏会与下一句抢位置，
            // 写缓存则会让淘汰压力全压在这类一次性条目上。
            if (translatedText.isNotBlank()) {
                translationCache[cacheKey] = translatedText
                trimLiveCacheIfNeeded()
            }
            val output = if (translatedText.isNotBlank()) formatOutput(text, translatedText) else text
            withContext(Dispatchers.Main) {
                listeners?.forEach { it(output) }
            }
        }

        // Return original text in the meantime
        return text
    }

    /**
     * Multi-line progressive translation. Each source line is translated on its own
     * (raw translation, no formatting), and every finished line immediately triggers
     * a callback with the current combined result — translated lines plus source
     * lines for those still in flight.
     */
    private fun translateMultiLine(
        lines: List<String>,
        onTranslated: ((String) -> Unit)?
    ): String {
        val results = arrayOfNulls<String>(lines.size)
        val lock = Any()

        fun combined(): String {
            return if (config.displayMode == TranslationDisplayMode.TARGET_ONLY) {
                results.mapIndexed { i, r -> r ?: lines[i] }.joinToString("\n")
            } else {
                lines.joinToString("\n") + "\n" +
                    results.mapIndexed { i, r -> r ?: lines[i] }.joinToString("\n")
            }
        }

        lines.forEachIndexed { i, line ->
            if (line.isBlank()) {
                synchronized(lock) { results[i] = "" }
                return@forEachIndexed
            }
            val raw = translateLineRaw(line) { t ->
                synchronized(lock) { results[i] = t }
                onTranslated?.invoke(combined())
            }
            synchronized(lock) {
                // Cache hits are filled synchronously; async completions overwrite later.
                if (results[i] == null) results[i] = raw
            }
            onTranslated?.invoke(combined())
        }

        return combined()
    }

    /**
     * Translates a single line and returns the RAW translation (no displayMode
     * formatting). Callers composing multi-line output must not receive formatted
     * rows, otherwise the bilingual mode would nest line-by-line pairs.
     */
    private fun translateLineRaw(line: String, onRaw: ((String) -> Unit)?): String {
        val targetLang = config.targetLanguage.code
        val cacheKey = makeCacheKey(targetLang, line)

        val cached = translationCache[cacheKey]
        if (cached != null) {
            touchCache(cacheKey)
            return cached
        }
        noteCacheMiss()

        synchronized(pendingTranslations) {
            val existing = pendingTranslations[cacheKey]
            if (existing != null) {
                onRaw?.let { existing.add(it) }
                return line
            }
            pendingTranslations[cacheKey] = mutableListOf<((String) -> Unit)>().also { list ->
                onRaw?.let { list.add(it) }
            }
        }

        val maxAttempts = if (config.engine == TranslationEngine.LOCAL_LLM) 1 else 3
        scope.launch {
            var translated = ""
            for (attempt in 1..maxAttempts) {
                translated = fetchTranslation(line, targetLang)
                if (translated.isNotBlank()) break
                if (attempt < maxAttempts) {
                    delay(400L * attempt)
                }
            }
            val listeners = synchronized(pendingTranslations) { pendingTranslations.remove(cacheKey) }
            if (translated.isNotBlank()) {
                translationCache[cacheKey] = translated
                trimLiveCacheIfNeeded()
            }
            withContext(Dispatchers.Main) {
                listeners?.forEach { it(translated.ifBlank { line }) }
            }
        }

        return line
    }

    /**
     * Batch translate file cues in background
     */
    /**
     * v127：**预读翻译** —— 提前把播放游标前方即将显示的字幕翻好。
     *
     * 与实时字幕同样的思路：字幕是边播边生成的，若等"该显示这一条了"才去翻译，
     * 网络往返（几百毫秒~数秒）会让译文明显迟于原文出现。
     * 这里在播放游标前方 [lookaheadMs] 的窗口内提前翻译，显示时直接命中
     * [translationCache]，表现为译本与原文同时出现。
     *
     * 与 [translateCuesBatch] 的区别：
     * - batch 是"整片从头翻到尾"，适合导出；预读只翻游标附近，避免做无用功
     * - 游标大幅移动（seek）会取消上一轮预读并重建，不会把旧位置翻完
     * - 已缓存（含显示路径刚翻过的）条目不重复请求
     *
     * @param maxItems 单轮最多翻译条数，防止瞬间打出上百个请求
     */
    private fun supportsConcurrentBatch(): Boolean =
        config.engine != TranslationEngine.LOCAL_LLM &&
            config.engine != TranslationEngine.MYMEMORY &&
            config.engine != TranslationEngine.POLLINATIONS &&
            config.engine != TranslationEngine.REVERSO

    fun pretranslateAhead(
        cues: List<SubtitleCue>,
        cursorMs: Long,
        lookaheadMs: Long = PREFETCH_LOOKAHEAD_MS,
        maxItems: Int = PREFETCH_MAX_ITEMS
    ) {
        if (!config.isEnabled || cues.isEmpty()) return
        if (isSessionLimitReached) return   // 用量已达上限：只显示已有译文
        // v2.6.24（直播 P2）：**直播不预读**。预读的前提是"未来内容已知且一定会播到"，
        // 直播的字幕是边播边产出的，预读窗口里根本没有未来的 cue；更糟的是它会
        // 白白占掉并发额度，把当前这句的翻译挤到后面去。
        if (liveMode) return
        val targetLang = config.targetLanguage.code
        val isLocalEngine = config.engine == TranslationEngine.LOCAL_LLM
        val effectiveMaxItems = if (isLocalEngine) minOf(maxItems, 4) else maxItems

        // 只取游标前方窗口内、且尚未翻译的文本（去重后保持时间顺序）
        val todo = cues.asSequence()
            .filter { it.startTimeMs >= cursorMs - 5_000L && it.startTimeMs <= cursorMs + lookaheadMs }
            .map { it.text.trim() }
            .filter { it.isNotBlank() && !translationCache.containsKey(makeCacheKey(targetLang, it)) }
            .distinct()
            .take(effectiveMaxItems)
            .toList()

        if (todo.isEmpty()) return

        // 🔴 v2.4.16：**本地引擎不能按轮取消**。
        //    本函数被播放进度轮询**频繁**调用，而每次都会 cancel 上一轮 —— 对云端引擎
        //    没问题（单次几百毫秒），但**本地引擎单条推理要几十秒**（CPU 0.8B），
        //    结果就是「每次都在跑到一半时被取消」→ 用户看到的现象是
        //    **「本地 AI 翻译一直不出现」**（实测日志里成片的
        //     `JobCancellationException: StandaloneCoroutine was cancelled` 就是这个）。
        //    改为：上一轮还在跑就**直接返回**，让它安心跑完 ——
        //    结果会进 translationCache，不会白费；新一轮只处理未缓存的条目（上面的 filter 已保证）。
        val engineOrLangChanged = config.engine != lastPrefetchEngine || targetLang != lastPrefetchLang
        val largeSeek = lastPrefetchCursorMs == Long.MIN_VALUE ||
            kotlin.math.abs(cursorMs - lastPrefetchCursorMs) > 10_000L
        if (prefetchTranslationJob?.isActive == true) {
            if (isLocalEngine || (!engineOrLangChanged && !largeSeek)) return
            prefetchTranslationJob?.cancel()
        }
        lastPrefetchCursorMs = cursorMs
        lastPrefetchEngine = config.engine
        lastPrefetchLang = targetLang
        prefetchTranslationJob = scope.launch {
            if (supportsConcurrentBatch()) {
                coroutineScope {
                    todo.map { text ->
                        async {
                            if (!isActive || isSessionLimitReached) return@async
                            val key = makeCacheKey(targetLang, text)
                            if (translationCache.containsKey(key)) return@async
                            try {
                                val translated = fetchTranslation(text, targetLang, LocalLlmManager.PRIORITY_SUBTITLE_PRETRANSLATE)
                                if (translated.isNotBlank()) translationCache[key] = translated
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                Log.w("SubtitleTranslator", "预读翻译失败：${e.message}")
                            }
                        }
                    }.awaitAll()
                }
            } else {
                for (text in todo) {
                    if (!isActive || isSessionLimitReached) break
                    val key = makeCacheKey(targetLang, text)
                    if (translationCache.containsKey(key)) continue
                    try {
                        // v2.4.36 审查 #2：远期预翻译用最低优先级，让实时字幕翻译插队
                        val translated = fetchTranslation(text, targetLang, LocalLlmManager.PRIORITY_SUBTITLE_PRETRANSLATE)
                        if (translated.isNotBlank()) translationCache[key] = translated
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Log.w("SubtitleTranslator", "预读翻译失败：${e.message}")
                    }
                }
            }
        }
    }

    fun translateCuesBatch(cues: List<SubtitleCue>, onProgress: (Int, Int) -> Unit = { _, _ -> }) {
        if (!config.isEnabled || cues.isEmpty()) return

        batchTranslationJob?.cancel()
        batchTranslationJob = scope.launch {
            isTranslating = true
            val targetLang = config.targetLanguage.code
            val uniqueTexts = cues.asSequence()
                .map { it.text.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .toList()
            val total = uniqueTexts.size
            if (total == 0) {
                withContext(Dispatchers.Main) { isTranslating = false }
                return@launch
            }
            val doneCounter = java.util.concurrent.atomic.AtomicInteger(0)

            withContext(Dispatchers.Main) {
                statusMessage = context.getString(R.string.subtitle_batch_start, total)
            }

            if (supportsConcurrentBatch()) {
                coroutineScope {
                    uniqueTexts.map { text ->
                        async {
                            if (!isActive || isSessionLimitReached) return@async
                            val cacheKey = makeCacheKey(targetLang, text)
                            if (!translationCache.containsKey(cacheKey)) {
                                val translated = fetchTranslation(text, targetLang)
                                if (translated.isNotBlank()) {
                                    translationCache[cacheKey] = translated
                                }
                            }
                            val count = doneCounter.incrementAndGet()
                            if (count % 5 == 0 || count == total) {
                                withContext(Dispatchers.Main) {
                                    statusMessage = context.getString(R.string.subtitle_translate_progress, count, total)
                                    onProgress(count, total)
                                }
                            }
                        }
                    }.awaitAll()
                }
            } else {
                for (text in uniqueTexts) {
                    if (!isActive) break
                    val cacheKey = makeCacheKey(targetLang, text)
                    if (isSessionLimitReached) {
                        withContext(Dispatchers.Main) {
                            isTranslating = false
                            statusMessage = context.getString(R.string.subtitle_session_limit, sessionLimit)
                        }
                        return@launch
                    }
                    if (!translationCache.containsKey(cacheKey)) {
                        val translated = fetchTranslation(text, targetLang)
                        if (translated.isNotBlank()) {
                            translationCache[cacheKey] = translated
                        }
                    }
                    val count = doneCounter.incrementAndGet()
                    if (count % 5 == 0 || count == total) {
                        withContext(Dispatchers.Main) {
                            statusMessage = context.getString(R.string.subtitle_translate_progress, count, total)
                            onProgress(count, total)
                        }
                    }
                }
            }

            withContext(Dispatchers.Main) {
                isTranslating = false
                statusMessage = context.getString(R.string.subtitle_batch_done, total)
            }
        }
    }

    /**
     * Formats final display string according to displayMode (Dual-Language or Target-Only)
     */
    fun formatOutput(originalText: String, translatedText: String): String {
        if (!config.isEnabled || translatedText.isBlank()) return originalText

        return when (config.displayMode) {
            TranslationDisplayMode.TARGET_ONLY -> translatedText
            TranslationDisplayMode.DUAL_LANGUAGE -> "$originalText\n$translatedText"
        }
    }

    /**
     * v2.0.155：**只查缓存、不发起请求**，取某条原文的译文（原始译文，未做显示格式化）。
     *
     * 多行文本按显示层的口径逐行查（显示层本就是逐行翻译），且**要求每行都命中**才返回，
     * 否则整体回退 —— 避免导出出现「半句译文 + 半句原文」的拼接。
     */
    fun cachedTranslationOf(text: String): String? {
        if (text.isBlank()) return null
        val lang = config.targetLanguage.code
        val parts = text.split("\n").map { translationCache[makeCacheKey(lang, it)] }
        if (parts.any { it == null }) return null
        return parts.joinToString("\n") { it!! }
    }

    /**
     * v2.0.155：**导出用文本**。命中缓存 → 按当前显示模式返回译文（或「原文+译文」双语）；
     * 未命中 → 原样返回原文。
     *
     * 存在的意义：导出的文件内容必须与文件名（语言后缀）一致。此前导出直接写 cue 原文，
     * 于是「开启翻译 → 导出 `_zh.srt`」拿到的却是外文原文，文件名在误导用户。
     * 这里**刻意不发起网络请求**（导出必须同步、耗时可控），因此只吃已有缓存。
     */
    fun exportTextFor(text: String): String {
        if (!config.isEnabled || text.isBlank()) return text
        val translated = cachedTranslationOf(text) ?: return text
        return formatOutput(text, translated)
    }

    /**
     * Translates input text using the selected engine (Bing free endpoint or LLM API).
     * Requests are serialized by a mutex to stay within free-tier rate limits.
     */
    private suspend fun fetchTranslation(
        text: String,
        targetLangCode: String,
        // v2.4.36 审查 #2：本地推理优先级。预读（远期）传较低优先级，让实时字幕插队。
        priority: Int = LocalLlmManager.PRIORITY_SUBTITLE_LIVE
    ): String {
        val result = translationSemaphore.withPermit {
            try {
                when (config.engine) {
                    TranslationEngine.BING -> translateViaBing(text, targetLangCode)
                    TranslationEngine.MYMEMORY -> translateViaMyMemory(text, targetLangCode)
                    TranslationEngine.LIBRETRANSLATE -> translateViaLibreTranslate(text, targetLangCode)
                    TranslationEngine.GOOGLE_FREE -> translateViaGoogleFree(text, targetLangCode)
                    // v2.4.12：端侧推理（不走 HTTP）—— **必须显式列出**。
                    // ⚠️ 若漏了这一行，它会落进下面的 `else` 被当成 OpenAI 兼容请求，
                    //    而本地引擎没有 baseUrl/Key → 必然失败且报错信息完全误导。
                    TranslationEngine.LOCAL_LLM -> translateViaLocalLlm(text, targetLangCode, priority)
                    TranslationEngine.DEEPL -> translateViaDeepl(text, targetLangCode)
                    // v2.6.11：Pollinations 走短请求（GET），**不能落进 else** ——
                    // else 是 OpenAI 兼容 POST，会打 /openai 端点吃 8~9 秒且需要模型名。
                    TranslationEngine.POLLINATIONS -> translateViaPollinations(text, targetLangCode)
                    // v2.6.11：Reverso 是 **POST JSON 的专用协议**（不是 OpenAI 兼容），
                    // 落进 else 会拿 baseUrl 拼 /chat/completions 直接 404。
                    TranslationEngine.REVERSO -> translateViaReverso(text, targetLangCode)
                    // v2.6.11：OpenRouter 虽然是 **OpenAI 兼容协议**，但**不能落进 else** ——
                    // else 只会用单一模型打一次，而它的核心价值是「:free 池轮换 + 单模型冷却」，
                    // 落进 else 等于丢掉整套兜底（模型当天被限流就整片翻不出来）。
                    TranslationEngine.OPENROUTER -> translateViaOpenRouter(text, targetLangCode)
                    // v2.6.23：Index-Translate 虽是 OpenAI 兼容协议（落进 else 也能跑），
                    // 但接新引擎三动作要求 **显式列出** —— 防止将来重构 when 时静默改变行为；
                    // 且只有走独立入口才能做思考标签剥离（见 translateViaIndexTranslate）。
                    TranslationEngine.INDEX_TRANSLATE -> translateViaIndexTranslate(text, targetLangCode)
                    else -> translateViaOpenAiApi(text, targetLangCode)
                }
            } catch (e: Exception) {
                Log.e("SubtitleTranslator", "Translation failed for engine ${config.engine}", e)
                ""
            }
        }
        // v127：所有翻译路径的统一出口——内存缓存 + 磁盘缓存都在这里落一次，
        // 调用方不必各自处理（display 路径、预读路径、批量路径共用）。
        if (result.isNotBlank()) {
            // v2.0.157 修复：这里原先用 `"$targetLangCode:$text"` 裸拼接写缓存，**没走归一化**，
            // 而读取端一律经 makeCacheKey() 折叠空白 —— 只要原文含连续空格/全角空格差异，
            // 写入的 key 与读取的 key 就永远对不上，该条缓存形同虚设（每次都重翻）。
            val key = makeCacheKey(targetLangCode, text)
            // v2.7.1：直播下迟到译文**照常写缓存**（用户明确要求不丢弃）——
            // 只有 appendDiskCache 会因为 liveMode 自己短路，内存仍留一份，供本场重看/弹幕复用。
            translationCache[key] = result
            appendDiskCache(key, result)   // 直播下内部直接 return，不落盘
            trimLiveCacheIfNeeded()
            sessionTranslated.incrementAndGet()
        }
        return result
    }

    // Cached Bing web-endpoint config (IG, IID, key, token) fetched from the
    // translator page. The token expires hourly, so the cache is short-lived.
    private data class BingConfig(
        val ig: String,
        val iid: String,
        val key: String,
        val token: String,
        val fetchedAt: Long
    )

    private var bingConfig: BingConfig? = null
    private val bingUserAgent =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    /**
     * Free Bing web translation endpoint (no API key required).
     * Mirrors the ttranslatev3 endpoint used by the browser translator:
     * the request body must carry the page's `key` and `token`
     * (params_AbusePreventionHelper), otherwise the API returns 205.
     */
    private suspend fun translateViaBing(text: String, targetLangCode: String): String {
        val toLang = when (targetLangCode) {
            "zh" -> "zh-Hans"
            "zh-TW" -> "zh-Hant"
            else -> targetLangCode
        }

        return withContext(Dispatchers.IO) {
            var config = getBingConfig()
            var result = config?.let { bingRequest(it, text, toLang) }
            if (result == null) {
                // 205 / HTTP error: the config (token/IG) expired — refresh and retry once
                bingConfig = null
                config = getBingConfig()
                result = config?.let { bingRequest(it, text, toLang) }
            }
            result ?: ""
        }
    }

    private fun getBingConfig(): BingConfig? {
        bingConfig?.let { c ->
            if (System.currentTimeMillis() - c.fetchedAt < 50 * 60 * 1000L) {
                return c
            }
        }
        bingConfig = fetchBingConfig() ?: return null
        return bingConfig
    }

    private fun fetchBingConfig(): BingConfig? {
        return try {
            val request = Request.Builder()
                .url("https://cn.bing.com/translator")
                .addHeader("User-Agent", bingUserAgent)
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val html = resp.body?.string() ?: return null
                val ig = Regex("""IG:"([^"]+)"""").find(html)?.groupValues?.get(1)
                val iid = Regex("""data-iid="([^"]+)"""").find(html)?.groupValues?.get(1)
                val params = Regex("""params_AbusePreventionHelper\s?=\s?(\[[^\]]+\])""")
                    .find(html)?.groupValues?.get(1)
                if (ig == null || iid == null || params == null) return null
                val arr = try { JSONArray(params) } catch (e: Exception) { return null }
                if (arr.length() < 2) return null
                BingConfig(
                    ig = ig,
                    iid = iid,
                    key = arr.getString(0),
                    token = arr.getString(1),
                    fetchedAt = System.currentTimeMillis()
                )
            }
        } catch (e: Exception) {
            Log.e("SubtitleTranslator", "Fetch Bing config failed", e)
            null
        }
    }

    /** Returns the translated text, or null when the request needs a config refresh. */
    private fun bingRequest(config: BingConfig, text: String, toLang: String): String? {
        return try {
            val formBody = FormBody.Builder()
                .add("fromLang", "auto-detect")
                .add("text", text)
                .add("to", toLang)
                .add("token", config.token)
                .add("key", config.key)
                .build()
            val request = Request.Builder()
                .url("https://cn.bing.com/ttranslatev3?isVertical=1&&IG=${config.ig}&IID=${config.iid}")
                .addHeader("User-Agent", bingUserAgent)
                .addHeader("Referer", "https://cn.bing.com/translator")
                .post(formBody)
                .build()
            httpClient.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bodyStr = resp.body?.string() ?: return null
                if (bodyStr.contains("statusCode")) {
                    // {"statusCode":205} etc. → config expired, refresh needed
                    return null
                }
                parseBingResponse(bodyStr)
            }
        } catch (e: Exception) {
            Log.e("SubtitleTranslator", "Bing request failed", e)
            null
        }
    }

    private fun parseBingResponse(body: String): String {
        return try {
            val root = JSONArray(body)
            if (root.length() > 0) {
                val translations = root.getJSONObject(0).optJSONArray("translations")
                if (translations != null && translations.length() > 0) {
                    translations.getJSONObject(0).optString("text", "").trim()
                } else ""
            } else ""
        } catch (e: Exception) {
            Log.e("SubtitleTranslator", "Bing response parse failed: $body", e)
            ""
        }
    }

    // ===== v2.6.23（simul-subtitle 可移植清单 #5）：关闭思考（Reasoning）参数自动探测 =====

    /**
     * 对某个 jsonBody 施加第 [idx] 档「关思考」参数。
     * 档位顺序即 simul-subtitle 实测的探测顺序（各家服务商字段不统一）：
     * 0 `thinking:{type:disabled}`（DeepSeek/GLM/豆包）、1 `chat_template_kwargs`（vLLM/SGLang Qwen3）、
     * 2 `enable_thinking:false`（SiliconFlow/百炼）、3 `reasoning:{enabled:false}`（OpenRouter）、
     * 4 `reasoning_effort:"none"`（OpenAI 推理模型/Gemini 兼容口）、5 `reasoning_effort:"minimal"`+提示词（Gemma）、
     * 6 不加参数。
     */
    private fun applyThinkingVariant(body: JSONObject, idx: Int) {
        when (idx) {
            0 -> body.put("thinking", JSONObject().put("type", "disabled"))
            1 -> body.put(
                "chat_template_kwargs",
                JSONObject().put("enable_thinking", false).put("thinking", false)
            )
            2 -> body.put("enable_thinking", false)
            3 -> body.put("reasoning", JSONObject().put("enabled", false))
            4 -> body.put("reasoning_effort", "none")
            5 -> body.put("reasoning_effort", "minimal")
            // 6：不加
        }
    }

    /** 响应里是否仍带思考痕迹：`reasoning*` 字段 / think 标签 / usage.reasoning_tokens > 0。 */
    private fun looksLikeThinking(root: JSONObject, content: String): Boolean {
        val msg = root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        if (msg != null) {
            if (msg.optString("reasoning").isNotBlank()) return true
            if (msg.optString("reasoning_content").isNotBlank()) return true
        }
        if (Regex("(?s)<[^>]*think[^>]*>").containsMatchIn(content)) return true
        val rt = root.optJSONObject("usage")
            ?.optJSONObject("completion_tokens_details")
            ?.optInt("reasoning_tokens", 0) ?: 0
        return rt > 0
    }

    /**
     * 试单档关思考参数。
     * @return true=正常返回且无思考痕迹；false=本档无效（400/5xx/空译文/仍有思考）；null=硬中止（Key/网络异常）
     */
    private fun tryThinkingVariant(
        baseUrl: String,
        model: String,
        apiKey: String,
        langName: String,
        idx: Int
    ): Boolean? {
        val body = JSONObject().apply {
            put("model", model)
            put("temperature", 0.2)
            put("messages", JSONArray().apply {
                put(
                    JSONObject().put("role", "system").put(
                        "content",
                        "You are a translator. Translate into $langName. Output ONLY the translation." +
                            if (idx == 5) " Do not think. Output directly." else ""
                    )
                )
                put(JSONObject().put("role", "user").put("content", "你好"))
            })
            if (idx in 0..5) applyThinkingVariant(this, idx)
        }
        val rb = Request.Builder().url(baseUrl).addHeader("Content-Type", "application/json")
        if (apiKey.isNotBlank()) rb.addHeader("Authorization", "Bearer $apiKey")
        if (config.engine == TranslationEngine.INDEX_TRANSLATE) {
            rb.addHeader("User-Agent", "Index-Translate-Client/1.0")
        }
        return try {
            httpClient.newCall(
                rb.post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
            ).execute().use { resp ->
                when (resp.code) {
                    401, 403, 404, 429 -> null
                    in 500..599 -> false
                    else -> {
                        if (!resp.isSuccessful) return@use false // 400：参数不被接受
                        val str = resp.body?.string() ?: return@use false
                        val root = JSONObject(str)
                        val content = root.optJSONArray("choices")?.optJSONObject(0)
                            ?.optJSONObject("message")?.optString("content")?.trim() ?: ""
                        if (content.isEmpty() || looksLikeThinking(root, content)) false else true
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * 依次试 7 档，返回命中的档位索引；全部有思考痕迹返回 6（不加参数，仍可用）；
     * Key 错误/网络异常返回 null（不缓存，下次重试）。
     */
    private fun probeThinkingOff(baseUrl: String, model: String, apiKey: String, langName: String): Int? {
        for (idx in 0..6) {
            when (tryThinkingVariant(baseUrl, model, apiKey, langName, idx)) {
                true -> return idx
                null -> return null
                false -> Unit
            }
        }
        return 6
    }

    private fun thinkProbePrefs() =
        context.getSharedPreferences("translate_think_probe", android.content.Context.MODE_PRIVATE)

    private fun cachedThinkingIndex(baseUrl: String, model: String): Int? =
        thinkProbePrefs().getInt("idx|$baseUrl|$model", -1).takeIf { it >= 0 }

    private fun cacheThinkingIndex(baseUrl: String, model: String, idx: Int) {
        thinkProbePrefs().edit().putInt("idx|$baseUrl|$model", idx).apply()
    }

    /** 剥离思考标签/围栏（纵深防御：正常响应 content 不含这些）。 */
    private fun stripThinkingArtifacts(raw: String): String {
        var t = raw.trim()
        t = t.replace(Regex("(?s)<[^>]*think[^>]*>.*?</[^>]*think[^>]*>"), " ").trim()
        if (t.startsWith("```")) {
            t = t.substringAfter('\n').substringBeforeLast("```").trim()
        }
        return t.ifEmpty { raw }
    }

    /**
     * v2.6.23：**Index-Translate** 免费 API（B 站开源翻译模型，OpenAI 兼容协议）。
     *
     * 协议与 [translateViaOpenAiApi] 完全一致，这里只做一层薄封装：
     * - `requiresApiKey = false` → Key 为空也放行（`translateViaOpenAiApi` 的 Key 检查按引擎开关）；
     * - **纵深防御式的输出清理**：2026-11-04 实测该 API 把思考内容放在 `message.reasoning`
     *   **独立字段**（本引擎只读 `content`，不会串），10/10 输出干净。这里仍剥两类痕迹：
     *   ① 偶发的思考标签块（官方给浏览器扩展做过 "thinking tag suppression"，说明裸输出
     *      有过混入案例）；② markdown 代码围栏兜底。纯防御，正常路径零影响。
     */
    private suspend fun translateViaIndexTranslate(text: String, targetLangCode: String): String {
        val raw = translateViaOpenAiApi(text, targetLangCode)
        if (raw.isEmpty()) return raw
        var s = raw.trim()
        // 思考标签块：任何含 "think" 的开/闭标签对（涵盖 …、<thinking>… 等写法）
        s = s.replace(Regex("(?s)<[^>]*think[^>]*>.*?</[^>]*think[^>]*>"), " ").trim()
        // markdown 代码围栏兜底（只处理「整段被围住」的情形，正文含 ``` 时不动）
        if (s.startsWith("```")) {
            s = s.substringAfter('\n').substringBeforeLast("```").trim()
        }
        return s.ifEmpty { raw }
    }

    /**
     * Standard OpenAI Compatible API Translation Client
     * Compatible with DeepSeek, Qwen DashScope, GLM-4, MIMO, OpenAI, Custom endpoints.
     */
    private suspend fun translateViaOpenAiApi(text: String, targetLangCode: String): String {
        val apiKey = config.apiKey.trim()
        if (config.engine.requiresApiKey && apiKey.isBlank()) {
            withContext(Dispatchers.Main) {
                statusMessage = context.getString(R.string.translate_please_set_api_key, context.getString(config.engine.displayNameResId))
            }
            return ""
        }

        var baseUrl = getActiveBaseUrl().trim().trimEnd('/')
        if (!baseUrl.endsWith("/chat/completions")) {
            baseUrl = "$baseUrl/chat/completions"
        }

        val model = getActiveModel()
        val langName = config.targetLanguage.displayName

        // v2.6.23（可移植清单 #5）：关思考参数探测（缓存「地址+模型」，并发下只探一次）
        val probeIdx = cachedThinkingIndex(baseUrl, model) ?: thinkProbeLock.withLock {
            cachedThinkingIndex(baseUrl, model)
                ?: probeThinkingOff(baseUrl, model, apiKey, langName)
                    ?.also { cacheThinkingIndex(baseUrl, model, it) }
        }

        val systemPrompt = buildString {
            append("You are an expert subtitle translator. Translate the given video subtitle text accurately into $langName. Output ONLY the translated text without explanations, quotes, or markdown formatting.")
            // v2.6.23（可移植清单 #4）：术语表注入 system（固定内容前置，服务端前缀缓存友好）
            val gl = buildGlossaryPrompt(config.glossary)
            if (gl.isNotEmpty()) {
                append("\n\nStrictly follow this glossary for these terms (do not translate them any other way):\n")
                append(gl)
            }
            if (probeIdx == 5) {
                append("\n\nDo not think. Output the translation directly.")
            }
        }

        val jsonBody = JSONObject().apply {
            put("model", model)
            put("temperature", 0.2)
            put("messages", JSONArray().apply {
                put(JSONObject().apply {
                    put("role", "system")
                    // OpenAI protocol expects "content"; the old "value" key caused HTTP 400
                    put("content", systemPrompt)
                })
                put(JSONObject().apply {
                    put("role", "user")
                    put("content", text)
                })
            })
        }

        if (probeIdx != null && probeIdx in 0..5) applyThinkingVariant(jsonBody, probeIdx)

        val requestBuilder = Request.Builder().url(baseUrl)
        // v2.6.23（simul-subtitle 可移植清单 #1）：**空 Key 不发 Authorization 头** ——
        // 无鉴权服务（Index-Translate 免密 API 等）发空 Bearer 反而可能被个别网关 401。
        if (apiKey.isNotBlank()) {
            requestBuilder.addHeader("Authorization", "Bearer $apiKey")
        }
        // v2.6.23：Index-Translate 的公网防火墙**要求专用 UA**（`Index-Translate-Client/1.0`，
        // 缺失时可能被 412 拦截 —— simul-subtitle 文档实测记录）。其余引擎走 OkHttp 默认。
        if (config.engine == TranslationEngine.INDEX_TRANSLATE) {
            requestBuilder.addHeader("User-Agent", "Index-Translate-Client/1.0")
        }
        val request = requestBuilder
            .addHeader("Content-Type", "application/json")
            .post(jsonBody.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        return withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e("SubtitleTranslator", "API HTTP Error: ${response.code} ${response.message}")
                        withContext(Dispatchers.Main) {
                            statusMessage = context.getString(R.string.subtitle_api_error, response.code)
                        }
                        return@withContext ""
                    }

                    val bodyStr = response.body?.string() ?: return@withContext ""
                    val root = JSONObject(bodyStr)

                    val choices = root.optJSONArray("choices")
                    if (choices != null && choices.length() > 0) {
                        val choice = choices.getJSONObject(0)
                        val message = choice.optJSONObject("message")
                        val content = message?.optString("content")?.trim() ?: ""
                        stripThinkingArtifacts(content)
                    } else {
                        ""
                    }
                }
            } catch (e: Exception) {
                Log.e("SubtitleTranslator", "HTTP Request Exception", e)
                withContext(Dispatchers.Main) {
                    statusMessage = context.getString(R.string.subtitle_translate_failed, e.localizedMessage ?: "")
                }
                ""
            }
        }
    }

    /**
     * MyMemory 免费翻译 API（无需 key，沙箱内实测可用）。
     * GET https://api.mymemory.translated.net/get?q=<text>&langpair=<src>|<tgt>
     * - src 支持 "Autodetect"（由 MyMemory 自动识别来源语言）
     * - 响应体：{ responseData: { translatedText: "..." } }
     *
     * v2.0.144 限速（依据 usagelimits.php）：免费匿名仅 5000 字符/天、按字符计量、
     * 且会按调用频率限流；**超限时不返回 HTTP 错误**，而是把警告文案写进
     * translatedText。因此这里做三层兜底：
     *  ① 串行 + 最小间隔（[MYMEMORY_MIN_INTERVAL_MS]）主动降速；
     *  ② 识别错误文案（配额/限流/参数）判为失败，不写缓存；
     *  ③ 命中配额类错误后进入冷却期（[MYMEMORY_COOLDOWN_MS]），期内直接跳过不再打接口。
     */
    /**
     * v2.6.3：**DeepL 官方 API** 翻译。
     *
     * 请求：`POST {base}/v2/translate`，表单 `text` / `target_lang`，
     * 认证走 Header `Authorization: DeepL-Auth-Key <key>`（不带 Bearer，容易写错）。
     *
     * ⚠️ **端点选择**：Free 档 Key 以 `:fx` 结尾 → `api-free.deepl.com`；Pro 档 → `api.deepl.com`。
     *    用错端点的表现是 **403**，而报错信息不会告诉你"你该用另一个域名"，所以这里自动判断。
     *    用户手填了 baseUrl 则以其为准（自建反代 / 企业内部代理的场景）。
     *
     * ⚠️ DeepL 单次请求有字符上限（Free 50k/次，实际字幕一行远低于此，不做前置裁剪）。
     */
    private suspend fun translateViaDeepl(text: String, targetLangCode: String): String {
        val key = config.apiKey.trim()
        if (key.isEmpty()) {
            withContext(Dispatchers.Main) {
                statusMessage = context.getString(
                    R.string.translate_please_set_api_key,
                    context.getString(config.engine.displayNameResId)
                )
            }
            return ""
        }
        // 空 baseUrl 时按 Key 后缀自动选端点（见 KDoc）
        val base = getActiveBaseUrl().trim().trimEnd('/').ifBlank {
            if (key.endsWith(":fx")) "https://api-free.deepl.com" else "https://api.deepl.com"
        }
        val url = "$base/v2/translate"
        val body = FormBody.Builder()
            .add("text", text)
            .add("target_lang", mapDeeplLang(targetLangCode))
            .build()

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .addHeader("Authorization", "DeepL-Auth-Key $key")
                    .post(body)
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e(
                            "SubtitleTranslator",
                            "DeepL HTTP Error: ${response.code} (base=$base) ${response.body?.string()?.take(200)}"
                        )
                        withContext(Dispatchers.Main) {
                            statusMessage = context.getString(R.string.subtitle_api_error, response.code)
                        }
                        return@withContext ""
                    }
                    val json = JSONObject(response.body?.string() ?: "")
                    json.optJSONArray("translations")
                        ?.optJSONObject(0)
                        ?.optString("text")
                        ?.trim()
                        .orEmpty()
                }
            } catch (e: Exception) {
                Log.e("SubtitleTranslator", "DeepL 请求失败: ${e.javaClass.simpleName} ${e.message}")
                ""
            }
        }
    }

    /**
     * DeepL 的 `target_lang` 与项目内部语言码的差异：
     * - **全大写**（`ja` → `JA`）；
     * - 中文必须区分简繁（`zh` → `ZH-HANS`，`zh-TW` → `ZH-HANT`），不能只写 `ZH`（旧值，已不推荐）；
     * - 英语建议给区域（`EN-US`），单写 `EN` 虽然也能通，但部分账户会回落到默认区域。
     */
    private fun mapDeeplLang(code: String): String = when (code.lowercase()) {
        "zh", "zh-cn", "zh-hans" -> "ZH-HANS"
        "zh-tw", "zh-hk", "zh-hant" -> "ZH-HANT"
        "en" -> "EN-US"
        "ja" -> "JA"
        "ko" -> "KO"
        "fr" -> "FR"
        "de" -> "DE"
        "es" -> "ES"
        "ru" -> "RU"
        else -> code.uppercase()
    }

    private suspend fun translateViaMyMemory(text: String, targetLangCode: String): String {
        // ③ 冷却期内直接跳过，避免持续连打（配额耗尽后需要等一段时间才恢复）
        val nowMs = System.currentTimeMillis()
        if (nowMs < myMemoryCooldownUntilMs) {
            val leftMin = ((myMemoryCooldownUntilMs - nowMs) / 60000L).coerceAtLeast(1L)
            Log.w("SubtitleTranslator", "MyMemory 冷却中，约 ${leftMin} 分钟后恢复")
            withContext(Dispatchers.Main) {
                statusMessage = context.getString(R.string.translate_mymemory_cooldown, leftMin)
            }
            return ""
        }
        // 单次请求 500 字节上限：超长文本直接跳过，避免必然报错
        val byteLen = text.toByteArray(Charsets.UTF_8).size
        if (byteLen > MYMEMORY_MAX_QUERY_BYTES) {
            Log.w("SubtitleTranslator", "MyMemory 跳过超长文本（$byteLen 字节 > $MYMEMORY_MAX_QUERY_BYTES）")
            return ""
        }
        // ① 串行 + 最小间隔：主动降低请求速度，避开调用频率限制
        myMemoryPacer.withLock {
            val since = System.currentTimeMillis() - myMemoryLastCallMs
            val wait = MYMEMORY_MIN_INTERVAL_MS - since
            if (wait > 0) delay(wait)
            myMemoryLastCallMs = System.currentTimeMillis()
        }

        val target = mapMyMemoryLang(targetLangCode)
        val langPair = "Autodetect|$target"
        val base = getActiveBaseUrl().trim().trimEnd('/')
        val url = "$base/get?q=${Uri.encode(text)}&langpair=${Uri.encode(langPair)}"

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder().url(url).build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e("SubtitleTranslator", "MyMemory HTTP Error: ${response.code} ${response.message}")
                        withContext(Dispatchers.Main) {
                            statusMessage = context.getString(R.string.subtitle_api_error, response.code)
                        }
                        return@withContext ""
                    }
                    val bodyStr = response.body?.string() ?: return@withContext ""
                    val root = JSONObject(bodyStr)
                    val translated = root.optJSONObject("responseData")
                        ?.optString("translatedText")?.trim().orEmpty()
                    // ② MyMemory 用 HTTP 200 + 文案表达错误（配额/限流/参数非法）
                    if (translated.isBlank() || isMyMemoryErrorText(translated)) {
                        if (isMyMemoryQuotaText(translated)) {
                            myMemoryCooldownUntilMs = System.currentTimeMillis() + MYMEMORY_COOLDOWN_MS
                            Log.w("SubtitleTranslator", "MyMemory 配额/限流触发，冷却 ${MYMEMORY_COOLDOWN_MS / 60000} 分钟")
                        }
                        val detail = translated.ifBlank { root.optString("responseMessage", "") }
                        Log.w("SubtitleTranslator", "MyMemory 返回异常，视为失败：$detail")
                        return@withContext ""
                    }
                    translated
                }
            } catch (e: Exception) {
                Log.e("SubtitleTranslator", "MyMemory request exception", e)
                withContext(Dispatchers.Main) {
                    statusMessage = context.getString(R.string.subtitle_translate_failed, e.localizedMessage ?: "")
                }
                ""
            }
        }
    }

    /** MyMemory 把错误当正文返回时的错误文案识别（配额/限流/参数/服务不可用） */
    private fun isMyMemoryErrorText(s: String): Boolean {
        val u = s.trim().uppercase()
        if (u.isEmpty()) return false
        val prefixBad = u.startsWith("PLEASE") || u.startsWith("INVALID") ||
            u.startsWith("NO QUERY") || u.startsWith("YOU USED") ||
            u.startsWith("MYMEMORY WARNING") ||
            u.startsWith("TRANSLATION SERVICE TEMPORARILY UNAVAILABLE") ||
            u.startsWith("QUERY LENGTH LIMIT")
        return prefixBad || u.contains("ALL AVAILABLE FREE TRANSLATIONS") ||
            u.contains("QUERY LENGTH LIMIT EXCEEDED")
    }

    /** 是否为「配额耗尽 / 服务暂不可用」类错误——命中则触发冷却 */
    private fun isMyMemoryQuotaText(s: String): Boolean {
        val u = s.trim().uppercase()
        return u.contains("YOU USED ALL") || u.contains("ALL AVAILABLE FREE TRANSLATIONS") ||
            u.contains("TEMPORARILY UNAVAILABLE") || u.contains("MYMEMORY WARNING")
    }

    /**
     * LibreTranslate 翻译（自托管或公共实例），标准 /translate 协议。
     * POST form: q / source / target / format，可选 api_key（填了就带）。
     * 响应体：{ translatedText: "..." }
     * 注意：沙箱内公共实例 TLS 被拦截、无法实测；按官方标准协议实现，真机端自测。
     */
    private suspend fun translateViaLibreTranslate(text: String, targetLangCode: String): String {
        val apiKey = config.apiKey.trim()
        val base = getActiveBaseUrl().trim().trimEnd('/')
        val url = if (base.endsWith("/translate")) base else "$base/translate"
        val target = mapLibreLang(targetLangCode)

        val formBuilder = FormBody.Builder()
            .add("q", text)
            .add("source", "auto")
            .add("target", target)
            .add("format", "text")
        if (apiKey.isNotBlank()) formBuilder.add("api_key", apiKey)

        val request = Request.Builder()
            .url(url)
            .addHeader("Content-Type", "application/x-www-form-urlencoded")
            .post(formBuilder.build())
            .build()

        return withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e("SubtitleTranslator", "LibreTranslate HTTP Error: ${response.code} ${response.message}")
                        withContext(Dispatchers.Main) {
                            statusMessage = context.getString(R.string.subtitle_api_error, response.code)
                        }
                        return@withContext ""
                    }
                    val bodyStr = response.body?.string() ?: return@withContext ""
                    val root = JSONObject(bodyStr)
                    root.optString("translatedText").trim()
                }
            } catch (e: Exception) {
                Log.e("SubtitleTranslator", "LibreTranslate request exception", e)
                withContext(Dispatchers.Main) {
                    statusMessage = context.getString(R.string.subtitle_translate_failed, e.localizedMessage ?: "")
                }
                ""
            }
        }
    }

    /**
     * Google 免密端点（clients5，v2.0.157）。
     *
     * `GET https://clients5.google.com/translate_a/t?client=dict-chrome-ex&sl=auto&tl=<tgt>&q=<text>`
     * 无需 API Key、无需登录；**实测（2026-09-22）可直连**并返回 JSON。
     *
     * ⚠️ 返回格式**随 `sl` 参数变化**：
     *  - `sl=auto` → `[["你好世界","en"]]`（每项是 `[译文, 检测到的源语言]`）
     *  - `sl=en`   → `["你好世界"]`（每项就是译文字符串）
     * 所以统一用「取每项里的第一个字符串」解析，两种格式都能吃。
     * （另一常见端点 `translate.googleapis.com/translate_a/single?client=gtx` 在同环境返回 429，故不采用。）
     */
    /**
     * v2.4.12：**本地 LLM 翻译**（端侧 llama.cpp；v2.8.1 起模型为 Index-Translate Omni 2B）。
     *
     * ## 与其它引擎的差别
     * 不走 HTTP、不需要 Key，但**需要模型已下载**。
     * 任一条件不满足即返回空串 —— 上层会回落显示原文，
     * 与云端引擎失败时的行为**完全一致**（不会崩、不会卡）。
     *
     * ## ⚠️ maxTokens 为什么只给 256
     * 字幕是**单行短句**，256 足够；给太大会让本地 CPU 推理白等
     * （0.8B 模型在手机 CPU 上约几到十几 tok/s，多吐的 token 都是纯浪费）。
     *
     * ## ⚠️ 为什么只取第一行
     * 小模型偶尔会「先解释再给译文」（如"翻译如下：xxx"）。
     * 字幕只该显示一行译文，取**首个非空行**比事后正则清洗更稳且更便宜。
     *
     * ## ⚠️ 目标语言用中文名而不是语言代码
     * prompt 里写"翻译成简体中文"比"翻译成 zh"对小模型更明确
     * （复用 [TranslationTargetLanguage.displayName]，不再硬编码一份映射）。
     */
    private suspend fun translateViaLocalLlm(
        text: String,
        targetLangCode: String,
        // v2.4.36 审查 #2：透传推理优先级（实时字幕 > 弹幕 > 远期预翻译）
        priority: Int = LocalLlmManager.PRIORITY_SUBTITLE_LIVE
    ): String {
        val model = LocalLlmManager.readyModel(context)
        if (model == null) {
            Log.w("SubtitleTranslator", "本地翻译：模型未下载，跳过（回落显示原文）")
            return ""
        }
        // v2.4.13：ensureLoaded 改为返回 Boolean（引擎内部是全局单例，不再传句柄）
        if (!LocalLlmManager.ensureLoaded(context, model)) {
            Log.w("SubtitleTranslator", "本地翻译：模型未就绪（${LocalLlmManager.lastError}）")
            return ""
        }
        val langName = TranslationTargetLanguage.values()
            .firstOrNull { it.code.equals(targetLangCode, ignoreCase = true) }
            ?.displayName ?: targetLangCode
        val system = "你是专业的字幕翻译。只输出译文本身，不要解释、不要引号、不要任何多余文字。"
        // v2.8.0（v2.8.1 沿用）：换成 Index-Translate 系列（现为 Omni 2B）后，**按官方推荐格式**改写指令
        // （官方模板："请将以下文本翻译为{target-language}，直接输出翻译结果，不要进行任何解释。"），
        // 并改贪心解码（temperature = 0）。这两条都写在模型卡里，不照做会明显掉质量：
        // 翻译专用模型对"把下面这句翻译成X"这种口语化指令的遵循度不如其训练模板。
        val prompt = "请将以下文本翻译为$langName，直接输出翻译结果，不要进行任何解释。\n\n$text"
        val out = LocalLlmManager.complete(
            prompt = prompt,
            systemPrompt = system,
            maxTokens = 128,
            temperature = 0f,
            priority = priority
        ) ?: return ""
        // v2.4.23 审查 #5：本地模型可能先输出 <think>...</think> 推理段，
        // 若不剥离会被当成译文（取首行即标签）。整体剥离后再取首行非空译文。
        val cleaned = out.replace(
            Regex(
                "<think>.*?(</think>|$)",
                setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
            ),
            ""
        )
        return cleaned.trim().lines().firstOrNull { it.isNotBlank() }?.trim().orEmpty()
    }

    private suspend fun translateViaGoogleFree(text: String, targetLangCode: String): String {
        val base = getActiveBaseUrl().trim().trimEnd('/')
        val target = mapGoogleFreeLang(targetLangCode)
        val url = (if (base.endsWith("/translate_a/t")) base else "$base/translate_a/t")
            .toHttpUrlOrNull()
            ?.newBuilder()
            ?.addQueryParameter("client", "dict-chrome-ex")
            ?.addQueryParameter("sl", "auto")
            ?.addQueryParameter("tl", target)
            ?.addQueryParameter("q", text)
            ?.build()
            ?: return ""
        val request = Request.Builder()
            .url(url)
            .header("User-Agent", freeEndpointUserAgent)
            .get()
            .build()

        return withContext(Dispatchers.IO) {
            try {
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e("SubtitleTranslator", "Google 免密端点 HTTP ${response.code} ${response.message}")
                        withContext(Dispatchers.Main) {
                            statusMessage = context.getString(R.string.subtitle_api_error, response.code)
                        }
                        return@withContext ""
                    }
                    extractGoogleFreeTranslation(response.body?.string().orEmpty())
                }
            } catch (e: Exception) {
                Log.e("SubtitleTranslator", "Google 免密端点请求异常", e)
                withContext(Dispatchers.Main) {
                    statusMessage = context.getString(R.string.subtitle_translate_failed, e.localizedMessage ?: "")
                }
                ""
            }
        }
    }

    /**
     * 解析 clients5 的返回。顶层是数组，元素有两种形态：
     *  - 字符串：`["译文"]`       → 直接取
     *  - 数组：`[["译文","en"]]`  → 取第 0 个字符串
     * 多项（一次传多个 q）时逐条成行拼接，便于调用方按行使用。
     */
    private fun extractGoogleFreeTranslation(body: String): String {
        val arr = try {
            JSONArray(body)
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "Google 免密端点返回不是 JSON：${body.take(120)}")
            return ""
        }
        val sb = StringBuilder()
        for (i in 0 until arr.length()) {
            val piece = when (val item = arr.opt(i)) {
                is String -> item
                is JSONArray -> item.optString(0, "")
                else -> ""
            }.trim()
            if (piece.isEmpty()) continue
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(piece)
        }
        return sb.toString()
    }

    /** Google 免密端点目标语言码映射：简中→zh-CN，繁中→zh-TW，其余直接用 code */
    private fun mapGoogleFreeLang(code: String): String = when (code) {
        "zh" -> "zh-CN"
        "zh-TW" -> "zh-TW"
        else -> code
    }

    /**
     * v2.6.11：Pollinations **短请求（GET）** 翻译。
     *
     * 请求：`GET {base}/<urlencoded prompt>` → **纯文本**译文（不是 JSON）。
     * 参考行为：`Translate to Chinese: Hello world` → `你好，世界`，耗时约 1 秒。
     *
     * 为什么不用它的 OpenAI 兼容端点（`POST /openai`）：免费层只有 `openai-fast`
     * 一个模型，实测要 8~9 秒 —— 字幕是逐条实时翻译，延迟优先。
     *
     * 免费层按频率限流（连打会 429），因此与 MyMemory 同款三层兜底：
     *  ① 专用串行 + 最小间隔（[POLLINATIONS_MIN_INTERVAL_MS]）；
     *  ② 429 → 冷却 [POLLINATIONS_COOLDOWN_MS]，期内直接跳过并提示剩余秒数；
     *  ③ 超长文本前置跳过（prompt 走 URL 路径，长度有上限）。
     */
    private suspend fun translateViaPollinations(text: String, targetLangCode: String): String {
        val nowMs = System.currentTimeMillis()
        if (nowMs < pollinationsCooldownUntilMs) {
            val leftSec = ((pollinationsCooldownUntilMs - nowMs + 999L) / 1000L).coerceAtLeast(1L)
            Log.w("SubtitleTranslator", "Pollinations 冷却中，约 ${leftSec} 秒后恢复")
            withContext(Dispatchers.Main) {
                statusMessage = context.getString(R.string.translate_pollinations_cooldown, leftSec)
            }
            return ""
        }
        if (text.length > POLLINATIONS_MAX_TEXT_CHARS) {
            Log.w(
                "SubtitleTranslator",
                "Pollinations 跳过超长文本（${text.length} 字符 > $POLLINATIONS_MAX_TEXT_CHARS）"
            )
            return ""
        }
        // ① 串行 + 最小间隔：免费层对并发最敏感，不能吃 Semaphore(4) 的并发额度
        pollinationsPacer.withLock {
            val wait =
                POLLINATIONS_MIN_INTERVAL_MS - (System.currentTimeMillis() - pollinationsLastCallMs)
            if (wait > 0) delay(wait)
            pollinationsLastCallMs = System.currentTimeMillis()
        }

        val base = getActiveBaseUrl().trim().trimEnd('/')
            .ifBlank { "https://text.pollinations.ai" }
        val prompt = buildString {
            append("Translate to ")
            append(mapPollinationsLang(targetLangCode))
            append(". Output only the translation:\n")
            append(text)
        }
        // ⚠️ 必须用 addPathSegment：prompt 含空格 / 换行 / 冒号，手工字符串拼接会拼出
        //    非法 URL，或让内容被切成多段路径。addPathSegment 会做完整百分号编码
        //    （连 "/" 与换行也会被编码）。
        val url = (base.toHttpUrlOrNull() ?: return "")
            .newBuilder()
            .addPathSegment(prompt)
            .build()

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", freeEndpointUserAgent)
                    .get()
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e(
                            "SubtitleTranslator",
                            "Pollinations HTTP ${response.code} ${response.message}"
                        )
                        if (response.code == 429) {
                            // 免费层限流：进入冷却，并把「多久后恢复」如实告诉用户
                            pollinationsCooldownUntilMs =
                                System.currentTimeMillis() + POLLINATIONS_COOLDOWN_MS
                            withContext(Dispatchers.Main) {
                                statusMessage = context.getString(
                                    R.string.translate_pollinations_cooldown,
                                    POLLINATIONS_COOLDOWN_MS / 1000L
                                )
                            }
                        } else {
                            withContext(Dispatchers.Main) {
                                statusMessage = context.getString(
                                    R.string.subtitle_api_error,
                                    response.code
                                )
                            }
                        }
                        return@withContext ""
                    }
                    extractPollinationsTranslation(response.body?.string().orEmpty())
                }
            } catch (e: Exception) {
                Log.e("SubtitleTranslator", "Pollinations 请求异常", e)
                withContext(Dispatchers.Main) {
                    statusMessage = context.getString(
                        R.string.subtitle_translate_failed,
                        e.localizedMessage ?: ""
                    )
                }
                ""
            }
        }
    }

    /**
     * 清理 Pollinations 的**纯文本**返回 —— 短请求模式直接把回复写在响应体里。
     *
     * 模型有时会顺手带上 Markdown 代码块、成对引号或「译文：」前缀，这些都会
     * **原样进字幕**，所以逐层剥离；返回 HTML / 错误 JSON 时判为失败并返回空串 ——
     * 否则错误页会被当成译文写进缓存，之后永远命中错内容。
     */
    private fun extractPollinationsTranslation(body: String): String {
        var s = body.trim()
        if (s.isEmpty()) return ""
        val head = s.take(200).lowercase()
        if (head.startsWith("<!doctype") || head.startsWith("<html") ||
            (s.startsWith("{") && head.contains("\"error\""))
        ) {
            Log.w("SubtitleTranslator", "Pollinations 返回错误内容：${s.take(160)}")
            return ""
        }
        // ```text … ``` 代码块：去掉首行围栏（可能带语言标记）与结尾围栏
        if (s.startsWith("```")) {
            s = s.lines().drop(1).joinToString("\n").substringBefore("```").trim()
        }
        // 成对引号包裹
        val quotePairs = listOf(
            "\"" to "\"", "'" to "'", "“" to "”", "「" to "」", "『" to "』"
        )
        for ((open, close) in quotePairs) {
            if (s.length > 2 && s.startsWith(open) && s.endsWith(close)) {
                s = s.substring(open.length, s.length - close.length).trim()
                break
            }
        }
        // 「译文：xxx」/「Translation: xxx」前缀
        s = s.replace(
            Regex("^(译文|翻譯|translation|translated text)\\s*[:：]\\s*", RegexOption.IGNORE_CASE),
            ""
        ).trim()
        return s
    }

    /**
     * Pollinations 目标语言映射：短请求用**自然语言指令**指定目标语言，
     * 因此给英文语言名（简繁中文必须分开写，否则简体片会出繁体）。
     * 未收录的 code 原样透传 —— 模型一般能理解语言代码。
     */
    private fun mapPollinationsLang(code: String): String = when (code) {
        "zh" -> "Simplified Chinese"
        "zh-TW" -> "Traditional Chinese"
        "en" -> "English"
        "ja" -> "Japanese"
        "ko" -> "Korean"
        "fr" -> "French"
        "de" -> "German"
        "es" -> "Spanish"
        "ru" -> "Russian"
        else -> code
    }

    /**
     * v2.6.11：Reverso 翻译（后端 Lingvanex）。
     *
     * `POST {base}/translate/v1/translation` + JSON 报文 → `{"translation":["译文"]}`。
     *
     * 与 MyMemory / Pollinations 同款三层兜底（限速口径按各自实测调）：
     *  ① 专用串行 + 最小间隔 [REVERSO_MIN_INTERVAL_MS]；
     *  ② 限流（429 / 403 挑战页）→ 冷却 [REVERSO_COOLDOWN_MS]，期内跳过并提示；
     *  ③ 超长文本前置跳过（[REVERSO_MAX_TEXT_CHARS]，实测 1266 字符可直过）。
     *
     * ⚠️ `from` 必填且**不接受 `auto`**（网页端的自动检测是前端行为）→ 用
     *    [detectReversoSourceLang] 本地判定，另开 `languageDetection:true` 让服务端兜底。
     *    源语言与目标语言相同（如中文字幕翻中文）直接返回原文，不必发请求。
     */
    private suspend fun translateViaReverso(text: String, targetLangCode: String): String {
        val nowMs = System.currentTimeMillis()
        if (nowMs < reversoCooldownUntilMs) {
            val leftSec = ((reversoCooldownUntilMs - nowMs + 999L) / 1000L).coerceAtLeast(1L)
            Log.w("SubtitleTranslator", "Reverso 冷却中，约 ${leftSec} 秒后恢复")
            withContext(Dispatchers.Main) {
                statusMessage = context.getString(R.string.translate_reverso_cooldown, leftSec)
            }
            return ""
        }
        if (text.length > REVERSO_MAX_TEXT_CHARS) {
            Log.w(
                "SubtitleTranslator",
                "Reverso 跳过超长文本（${text.length} 字符 > $REVERSO_MAX_TEXT_CHARS）"
            )
            return ""
        }
        val fromCode = detectReversoSourceLang(text)
        val toCode = mapReversoLang(targetLangCode)
        // 同语种互译没有意义（Reverso 会原样返回或给出改写），直接省掉一次请求
        if (fromCode == toCode) return text

        // ① 串行 + 最小间隔（Cloudflare 前置对突发并发最敏感，不吃 Semaphore(4) 的并发额度）
        reversoPacer.withLock {
            val wait = REVERSO_MIN_INTERVAL_MS - (System.currentTimeMillis() - reversoLastCallMs)
            if (wait > 0) delay(wait)
            reversoLastCallMs = System.currentTimeMillis()
        }

        val base = getActiveBaseUrl().trim().trimEnd('/')
            .ifBlank { "https://api.reverso.net" }
        // 允许用户把 base 直接填成完整端点（自建反代/镜像时常见）
        val url = if (base.endsWith("/translation")) base else "$base/translate/v1/translation"

        val payload = JSONObject().apply {
            put("format", "text")
            put("from", fromCode)
            put("to", toCode)
            put("input", text)
            put(
                "options",
                JSONObject().apply {
                    // sentenceSplitter=true：多句字幕逐句译，长文不会因为一句没断好整段崩
                    put("sentenceSplitter", true)
                    put("origin", "translation.web")
                    // contextResults 只用于词典例句，字幕用不上 → 关掉省流量与延迟
                    put("contextResults", false)
                    put("languageDetection", true)
                }
            )
        }.toString()

        return withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(url)
                    .header("User-Agent", freeEndpointUserAgent)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8")
                    // Cloudflare 对「无来源头的裸 POST」更警惕，补上网页端同款 Origin/Referer
                    .header("Origin", "https://www.reverso.net")
                    .header("Referer", "https://www.reverso.net/")
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.e(
                            "SubtitleTranslator",
                            "Reverso HTTP ${response.code} ${response.message}"
                        )
                        if (response.code == 429 || response.code == 403) {
                            // 429 = 限流；403 多为 Cloudflare 托管挑战（机房 IP/代理易触发）
                            reversoCooldownUntilMs =
                                System.currentTimeMillis() + REVERSO_COOLDOWN_MS
                            withContext(Dispatchers.Main) {
                                statusMessage = context.getString(
                                    R.string.translate_reverso_cooldown,
                                    REVERSO_COOLDOWN_MS / 1000L
                                )
                            }
                        } else {
                            withContext(Dispatchers.Main) {
                                statusMessage = context.getString(
                                    R.string.subtitle_api_error,
                                    response.code
                                )
                            }
                        }
                        return@withContext ""
                    }
                    extractReversoTranslation(response.body?.string().orEmpty())
                }
            } catch (e: Exception) {
                Log.e("SubtitleTranslator", "Reverso 请求异常", e)
                withContext(Dispatchers.Main) {
                    statusMessage = context.getString(
                        R.string.subtitle_translate_failed,
                        e.localizedMessage ?: ""
                    )
                }
                ""
            }
        }
    }

    /**
     * 解析 Reverso 返回：主译文在 `translation[0]`。
     *
     * ⚠️ 挑战页/错误页会返回 **HTML 或错 JSON** —— 必须显式判失败返回空串，
     * 否则整段 HTML 会被当成译文写进缓存，之后永远命中错内容（与 Pollinations 同型坑）。
     */
    private fun extractReversoTranslation(body: String): String {
        val s = body.trim()
        if (s.isEmpty()) return ""
        val head = s.take(200).lowercase()
        if (head.startsWith("<!doctype") || head.startsWith("<html")) {
            Log.w("SubtitleTranslator", "Reverso 返回 HTML（可能被 Cloudflare 挑战）：${s.take(120)}")
            return ""
        }
        return try {
            val arr = JSONObject(s).optJSONArray("translation")
            val translated = arr?.optString(0)?.trim().orEmpty()
            if (translated.isBlank()) {
                Log.w("SubtitleTranslator", "Reverso 返回无 translation 字段：${s.take(160)}")
            }
            translated
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "Reverso 响应不是合法 JSON：${s.take(160)}")
            ""
        }
    }

    // ==================== v2.6.11：OpenRouter `:free` 模型池 ====================

    /** 单次模型尝试的结果分类 —— 决定「该模型冷却多久」以及「要不要换下一个」。 */
    private sealed class OpenRouterAttempt {
        /** 拿到译文 */
        data class Ok(val text: String) : OpenRouterAttempt()

        /** 429 / rate limit：本模型冷却 60s，换下一个 */
        data object RateLimited : OpenRouterAttempt()

        /** 404 / `No endpoints found`：模型当前无可用 provider，冷却 30min */
        data object Gone : OpenRouterAttempt()

        /** 5xx / 超时 / 空内容：临时抖动，冷却 30s */
        data object Transient : OpenRouterAttempt()

        /** Key 无效 / 余额不足：换模型也没用，停止本轮 */
        data class Fatal(val code: Int) : OpenRouterAttempt()
    }

    /**
     * OpenRouter `:free` 池翻译（v2.6.11）。
     *
     * 协议就是标准的 **OpenAI 兼容** `POST {base}/chat/completions`，
     * 与 [translateViaOpenAiApi] 的差别全在**失败处理**：
     *
     * ```
     * 用户手填模型（可逗号分隔多个）
     *   └─> 精选池（OpenRouterModelPool.SEED_MODELS）
     *         └─> 运行时 /models 发现的 :free 候选
     * 逐个尝试，最多 OPENROUTER_MAX_ATTEMPTS 个：
     *   失败 → 只给**这个模型**上冷却 → 换下一个
     * ```
     *
     * ## 两个必须知道的点
     * ① OpenRouter 会把上游错误包成 **HTTP 200 + `{"error":{...}}`** ——
     *    只看 HTTP 状态码会把错误当成空译文吞掉（之后还会被写进缓存），必须先看 `error`。
     * ② `:free` 模型**按 token 免费但有速率限制**，同一模型连打极易 429；
     *    因此「换模型」比「等冷却」更划算 —— 这是池存在的意义。
     */
    private suspend fun translateViaOpenRouter(text: String, targetLangCode: String): String {
        val apiKey = config.apiKey.trim()
        if (apiKey.isBlank()) {
            withContext(Dispatchers.Main) {
                statusMessage = context.getString(
                    R.string.translate_please_set_api_key,
                    context.getString(config.engine.displayNameResId)
                )
            }
            return ""
        }
        if (text.length > OPENROUTER_MAX_TEXT_CHARS) {
            Log.w(
                "SubtitleTranslator",
                "OpenRouter 跳过超长文本（${text.length} 字符 > $OPENROUTER_MAX_TEXT_CHARS）"
            )
            return ""
        }

        val base = getActiveBaseUrl().trim().trimEnd('/')
            .ifBlank { "https://openrouter.ai/api/v1" }

        // 用户没指定模型时才需要「发现」：指定了就严格按用户给的顺序试，
        // 不额外发一次 ~800KB 的 /models 请求。
        if (config.modelName.isBlank() && isOpenRouterDiscoveryStale()) {
            refreshOpenRouterFreeModels(apiKey, base)
        }

        val order = OpenRouterModelPool.buildAttemptOrder(config.modelName, openRouterDiscovered)
        if (order.isEmpty()) {
            Log.w("SubtitleTranslator", "OpenRouter 没有可用候选模型（发现结果为空，Key 是否有效？）")
            withContext(Dispatchers.Main) {
                statusMessage = context.getString(R.string.translate_openrouter_unavailable)
            }
            return ""
        }

        val langName = config.targetLanguage.displayName
        var attempts = 0
        var fatalCode = 0

        for (model in order) {
            if (attempts >= OPENROUTER_MAX_ATTEMPTS) break
            val cooldownUntil = openRouterModelCooldownUntil[model] ?: 0L
            if (cooldownUntil > System.currentTimeMillis()) continue
            attempts++
            when (val attempt = requestOpenRouterModel(apiKey, base, model, text, langName)) {
                is OpenRouterAttempt.Ok -> {
                    // 成功即清掉该模型的冷却，避免「上次限流、这次还能用」却继续跳过
                    openRouterModelCooldownUntil.remove(model)
                    return attempt.text
                }
                OpenRouterAttempt.RateLimited ->
                    cooldownOpenRouterModel(model, OPENROUTER_RATE_LIMIT_COOLDOWN_MS)
                OpenRouterAttempt.Gone ->
                    cooldownOpenRouterModel(model, OPENROUTER_GONE_COOLDOWN_MS)
                OpenRouterAttempt.Transient ->
                    cooldownOpenRouterModel(model, OPENROUTER_TRANSIENT_COOLDOWN_MS)
                is OpenRouterAttempt.Fatal -> {
                    fatalCode = attempt.code
                    break
                }
            }
        }

        withContext(Dispatchers.Main) {
            when {
                fatalCode != 0 -> {
                    // 401/403 = Key 无效，402 = 余额不足（多半是手填了付费模型）
                    statusMessage = context.getString(R.string.subtitle_api_error, fatalCode)
                }
                else -> {
                    val leftMs = OpenRouterModelPool.earliestRecoveryInMs(
                        order,
                        System.currentTimeMillis()
                    ) { openRouterModelCooldownUntil[it] ?: 0L }
                    statusMessage = if (leftMs > 0L) {
                        // 全池都在冷却：给准确恢复时间，别让用户以为坏了
                        val leftSec = ((leftMs + 999L) / 1000L).coerceAtLeast(1L)
                        context.getString(R.string.translate_openrouter_cooldown, leftSec)
                    } else {
                        context.getString(R.string.translate_openrouter_unavailable)
                    }
                }
            }
        }
        return ""
    }

    /** 给某个模型单独上冷却（只影响它自己，池里其它模型照常可用）。 */
    private fun cooldownOpenRouterModel(model: String, durationMs: Long) {
        val until = System.currentTimeMillis() + durationMs
        val prev = openRouterModelCooldownUntil[model] ?: 0L
        if (until > prev) openRouterModelCooldownUntil[model] = until
        Log.w("SubtitleTranslator", "OpenRouter 模型 $model 冷却 ${durationMs / 1000}s")
    }

    /**
     * 打一次 `chat/completions`，把结果**归类**（而不是直接返回字符串）。
     *
     * 归类是池轮换的前提：只有区分「限流 / 下线 / 抖动 / Key 无效」，
     * 才能决定冷却多久、要不要换模型（Key 无效换模型毫无意义）。
     */
    private suspend fun requestOpenRouterModel(
        apiKey: String,
        base: String,
        model: String,
        text: String,
        langName: String
    ): OpenRouterAttempt = withContext(Dispatchers.IO) {
        val url = if (base.endsWith("/chat/completions")) base else "$base/chat/completions"
        val payload = JSONObject().apply {
            put("model", model)
            put("temperature", 0.2)
            put(
                "messages",
                JSONArray().apply {
                    put(
                        JSONObject().apply {
                            put("role", "system")
                            put(
                                "content",
                                "You are an expert subtitle translator. Translate the given " +
                                    "video subtitle text accurately into $langName. Output ONLY " +
                                    "the translated text without explanations, quotes, or markdown."
                            )
                        }
                    )
                    put(
                        JSONObject().apply {
                            put("role", "user")
                            put("content", text)
                        }
                    )
                }
            )
        }.toString()

        try {
            val request = Request.Builder()
                .url(url)
                .header("Authorization", "Bearer $apiKey")
                .header("Content-Type", "application/json")
                // OpenRouter 官方建议带这两个头（用于应用来源标识/排行）；不带也能用
                .header("HTTP-Referer", "https://github.com/tianhuoliuhun/Aura-face-VR-Player")
                .header("X-Title", "Aura Lens VR Player")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()

            httpClient.newCall(request).execute().use { response ->
                val bodyStr = response.body?.string().orEmpty()
                if (!response.isSuccessful) {
                    Log.w(
                        "SubtitleTranslator",
                        "OpenRouter HTTP ${response.code} model=$model body=${bodyStr.take(200)}"
                    )
                    return@withContext when (response.code) {
                        401, 402, 403 -> OpenRouterAttempt.Fatal(response.code)
                        429 -> OpenRouterAttempt.RateLimited
                        404 -> OpenRouterAttempt.Gone
                        else -> OpenRouterAttempt.Transient
                    }
                }

                // ⚠️ OpenRouter 会以 HTTP 200 携带 {"error":{...}} 返回上游错误
                val root = JSONObject(bodyStr)
                val error = root.optJSONObject("error")
                if (error != null) {
                    val code = error.optInt("code", 0)
                    val message = error.optString("message")
                    Log.w("SubtitleTranslator", "OpenRouter error model=$model code=$code msg=$message")
                    return@withContext when {
                        code == 401 || code == 403 -> OpenRouterAttempt.Fatal(code)
                        code == 402 -> OpenRouterAttempt.Fatal(402)
                        code == 429 || message.contains("rate limit", ignoreCase = true) ->
                            OpenRouterAttempt.RateLimited
                        // 「该模型现在没有可用 provider」—— 当天重试也是白费
                        message.contains("no endpoints found", ignoreCase = true) ->
                            OpenRouterAttempt.Gone
                        else -> OpenRouterAttempt.Transient
                    }
                }

                val content = root.optJSONArray("choices")
                    ?.optJSONObject(0)
                    ?.optJSONObject("message")
                    ?.optString("content")
                    ?.trim()
                    .orEmpty()
                if (content.isBlank()) OpenRouterAttempt.Transient
                else OpenRouterAttempt.Ok(content)
            }
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "OpenRouter 请求异常 model=$model: ${e.localizedMessage}")
            OpenRouterAttempt.Transient
        }
    }

    /** 发现结果是否该重拉（空结果 / 超过 TTL 都算过期）。 */
    private fun isOpenRouterDiscoveryStale(): Boolean {
        if (openRouterDiscovered.isEmpty()) return true
        return System.currentTimeMillis() - openRouterDiscoveredAtMs > OPENROUTER_DISCOVERY_TTL_MS
    }

    /**
     * 拉 `/api/v1/models` 刷新 `:free` 候选池。
     *
     * 为什么必须做「运行时发现」而不是全靠硬编码：实测 468 个模型里只有 18 个
     * `:free`，且这一代名单换代很快（`llama-3.x:free` 那一批已全部消失）。
     * 硬编码只作首轮优先，真正兜底靠这里。
     *
     * 失败**不抛异常**：这是一次「优化机会」，拿不到就沿用已有候选，
     * 不该因此让整条翻译链断掉。
     */
    private suspend fun refreshOpenRouterFreeModels(apiKey: String, base: String) {
        val modelsUrl = if (base.endsWith("/models")) base else "$base/models"
        withContext(Dispatchers.IO) {
            try {
                val request = Request.Builder()
                    .url(modelsUrl)
                    // 该端点匿名也可访问，带 Key 能看到与本账号一致的视图
                    .header("Authorization", "Bearer $apiKey")
                    .header("Accept", "application/json")
                    .get()
                    .build()
                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        Log.w("SubtitleTranslator", "OpenRouter /models HTTP ${response.code}")
                        return@withContext
                    }
                    val models = parseOpenRouterFreeModels(response.body?.string().orEmpty())
                    if (models.isNotEmpty()) {
                        openRouterDiscovered = models
                        openRouterDiscoveredAtMs = System.currentTimeMillis()
                        Log.i(
                            "SubtitleTranslator",
                            "OpenRouter 发现 ${models.size} 个 :free 模型：${models.joinToString()}"
                        )
                    }
                }
            } catch (e: Exception) {
                Log.w("SubtitleTranslator", "OpenRouter 发现模型失败：${e.localizedMessage}")
            }
        }
    }

    /**
     * 从 `/api/v1/models` 响应里抽出可用的 `:free` 模型。
     *
     * 三重过滤（后两条是**防御性**的：字段语义可能变，宁可少收几个，
     * 也不要把付费模型拉进池里烧钱）：
     * ① `id` 以 `:free` 结尾；
     * ② `architecture.input_modalities` 含 `text`（纯语音/图像模型翻不了字幕）；
     * ③ `pricing.prompt` 为 0。
     */
    private fun parseOpenRouterFreeModels(body: String): List<String> {
        if (body.isBlank()) return emptyList()
        return try {
            val data = JSONObject(body).optJSONArray("data") ?: return emptyList()
            val free = ArrayList<String>()
            for (i in 0 until data.length()) {
                val item = data.optJSONObject(i) ?: continue
                val id = item.optString("id").trim()
                if (!OpenRouterModelPool.isFreeModel(id)) continue

                val modalities = item.optJSONObject("architecture")
                    ?.optJSONArray("input_modalities")
                if (modalities != null) {
                    var hasText = false
                    for (j in 0 until modalities.length()) {
                        if (modalities.optString(j).equals("text", ignoreCase = true)) {
                            hasText = true
                            break
                        }
                    }
                    if (!hasText) continue
                }

                val promptPrice = item.optJSONObject("pricing")?.optString("prompt")
                val price = promptPrice?.toDoubleOrNull()
                if (price != null && price > 0.0) continue

                free.add(id)
            }
            OpenRouterModelPool.rankCandidates(free)
        } catch (e: Exception) {
            Log.w("SubtitleTranslator", "OpenRouter /models 解析失败：${e.localizedMessage}")
            emptyList()
        }
    }

    /** MyMemory 目标语言码映射：简中→zh-CN，繁中→zh-TW，其余直接用 code */
    private fun mapMyMemoryLang(code: String): String = when (code) {
        "zh" -> "zh-CN"
        "zh-TW" -> "zh-TW"
        else -> code
    }

    /** LibreTranslate 目标语言码映射（与 MyMemory 基本一致） */
    private fun mapLibreLang(code: String): String = when (code) {
        "zh" -> "zh"
        "zh-TW" -> "zh-TW"
        else -> code
    }

    /**
     * 清空**当前语言**的缓存（内存 + 磁盘）。
     *
     * v2.0.153：原实现只 clear() 了内存，磁盘文件原封不动 —— 重启后缓存"复活"，
     * 用户以为清了其实没清。
     */
    fun clearCache() {
        clearCacheFor(currentLangTag)
        statusMessage = context.getString(R.string.subtitle_cache_cleared)
    }

    /**
     * Cancels any in-flight batch translation job. Called when the UI is disposed
     * to avoid background work continuing after the screen is gone.
     */
    fun cancelAll() {
        batchTranslationJob?.cancel()
        batchTranslationJob = null
    }
}
