package com.example.vr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.util.LruCache
import kotlin.random.Random

/**
 * 内置演示图提供者。
 *
 * ===== v2.0.181：只保留 v2.0.179 的**第一张**（360° 全景画廊），并高清化 =====
 * 沿革（避免以后又绕回去，这里把决策链条记全）：
 *
 *  1. 原本有 5 张合成测试卡：`demo_360_beauty`(360 全景) / `demo_180_dome`(180 穹顶) /
 *     `demo_fisheye_portrait`(鱼眼) / `demo_3d_sbs_portrait`(3D 左右分屏) /
 *     `demo_standard_portrait`(标准近景)。
 *  2. 用户反馈「只留一张、要高清的那张、现在这张太糊了」→ 当时我判断"现存 5 张里没有高清的"，
 *     于是**重新画了一张** 4096×2048 的渐变人脸校准卡，并把默认投影改为 STANDARD。
 *  3. 用户看后表示「我还是喜欢原来的图」，并明确要求「**从 179 里提取第一张**」。
 *     → 即恢复 `demo_360_beauty`，用它作为**唯一**演示图。
 *
 * 所以本文件现在 = v2.0.179 的 `generate360Demo()` + `drawTestingPortrait()` 原画法，
 * 只做两处改动（都属于"高清化"，不改画面风格）：
 *  · **分辨率 2048×1024 → 4096×2048**（仍是 2:1 等距圆柱比例，投影语义不变）；
 *  · 所有绘制尺寸/坐标/字号按 **2× 等比放大**（原代码是硬编码像素值，直接放大分辨率
 *    会让内容缩到四分之一），并对半径相关元素改用相对比例，避免再次硬编码。
 *
 * ⚠️ **为什么必须配 VR_360 投影**：这张是 2:1 等距圆柱全景图，只有在 360 球面投影下
 * 才是一幅"环视画廊"；用 STANDARD 平面看会被压成一条窄带。因此 `VRPlayerScreen` 的
 * 默认投影已随之改回 **VR_360**（并让自适应逻辑识别 2:1 → 自动切 VR_360）。
 *
 * ----- 大图性能 -----
 * 4096×2048 ARGB_8888 = **32 MB**（母本）。上传走 `VRGLRenderer.uploadImageChunked()`
 * 分块通路（见该方法注释），避免 `GLUtils.texImage2D` 的 ~96 MB 瞬态峰值。
 * 缓存上限刻意**不**按堆比例算（单张 32 MB，按比例算反而容易 OOM），见 [CACHE_MAX_KB]。
 *
 * ⚠️ **recycle 契约**：`VRGLRenderer` 自 v2.0.180 起不再回收传入位图，生命周期归提供方。
 * 但本 Provider 仍**对外一律返回母本副本**，因为母本要留在缓存里复用 ——
 * 若把母本交出去，调用方一旦 recycle 就会击穿缓存。
 */
object DemoMediaProvider {

    /** 高清尺寸（2:1 等距圆柱全景） */
    const val HIGH_RES_W = 4096
    const val HIGH_RES_H = 2048

    /** 低清回退尺寸（2:1）：华为 VR 等每帧回读场景下使用 */
    const val LOW_RES_W = 2048
    const val LOW_RES_H = 1024

    /** 原始设计基准尺寸 —— 所有绘制坐标都按此基准写成，再按实际尺寸等比缩放 */
    private const val BASE_W = 2048f
    private const val BASE_H = 1024f

    private const val TAG = "DemoMediaProvider"

    /** 是否启用高清。默认 true；华为 VR 通路会临时置 false。 */
    @Volatile
    private var highResEnabled = true

    /**
     * 切换分辨率档位。变化时**清空缓存**（否则缓存 key 相同但尺寸不同会造成新旧混用）。
     * @return 是否发生了切换（调用方可据此决定是否重新下发当前图片）
     */
    fun setHighResEnabled(enabled: Boolean): Boolean {
        if (highResEnabled == enabled) return false
        highResEnabled = enabled
        cache.evictAll()
        android.util.Log.i(TAG, "highRes -> $enabled (cache evicted)")
        return true
    }

    /** 当前生效的分辨率档位描述，便于日志排查 */
    fun currentSizeDesc(): String =
        if (highResEnabled) "${HIGH_RES_W}x$HIGH_RES_H" else "${LOW_RES_W}x$LOW_RES_H}"

    /**
     * 母本缓存上限。
     *
     * 刻意**不**用「1/8 可用堆」这种大额度：单张高清母本就 32 MB，若上限按堆比例放大，
     * LruCache 会把好几张 32 MB 母本都留在堆上，反而更容易 OOM。这里只给「2 张 + 余量」。
     */
    private const val CACHE_MAX_KB = 2 * (HIGH_RES_W * HIGH_RES_H * 4 / 1024) + 4096

    private val cache: LruCache<String, Bitmap> by lazy {
        object : LruCache<String, Bitmap>(CACHE_MAX_KB) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024

            override fun entryRemoved(evicted: Boolean, key: String, oldValue: Bitmap, newValue: Bitmap?) {
                if (evicted && oldValue !== newValue && !oldValue.isRecycled) {
                    oldValue.recycle()
                }
            }
        }
    }

    /** 生成统计（便于排查缓存命中率） */
    private var genCount = 0L
    private var cacheHitCount = 0L

    // ===== 复用常量：Paint 与颜色 =====

    private val colorBg360 = Color.parseColor("#0D0E15")
    private val colorGrid360 = Color.parseColor("#222435")
    private val colorLabel360 = Color.parseColor("#626685")
    private val colorGlowCyan = Color.parseColor("#00F2FE")

    private val colorSkin = Color.parseColor("#FFDAB9")
    private val colorChinShadow = Color.parseColor("#F5B99F")
    private val colorBlush = Color.parseColor("#FFA0A0")
    private val colorEye = Color.parseColor("#1B1A55")
    private val colorBrow = Color.parseColor("#31363F")
    private val colorNose = Color.parseColor("#ECA78C")
    private val colorHair = Color.parseColor("#2C1D13")
    private val colorMouth = Color.parseColor("#E94560")
    private val colorSpot = Color.parseColor("#D2B48C")
    private val colorLabelText = Color.parseColor("#2E3842")
    private val colorLabelPlate = Color.parseColor("#A0E2E7EA")

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    /** 头发与标签底板轮廓，复用避免每次 new */
    private val hairPath = Path()
    private val labelPlatePath = Path()

    /**
     * 演示媒体列表 —— **只保留 v2.0.179 的第一张**。
     *
     * ⚠️ 刻意保留为列表（而非把 UI 改成"隐藏切歌按钮"）：`VRPlayerScreen` 的
     * 「上一个/下一个」按 size 取模轮转，单元素时 index 恒为 0 → 无副作用。改动面最小。
     */
    val demoMediaList: List<MediaItem> = listOf(
        MediaItem(
            id = "demo_360_beauty",
            title = "【全景360°】美颜环密画廊",
            uri = null,
            isVideo = false,
            isDemo = true,
            description = "360度全景等距矩形图像，环绕分布多组美白对比人像，包含仿真皮肤瑕疵以供实时调节美颜效果。"
        )
    )

    /** 当前唯一演示项的 id（避免调用方硬编码字符串） */
    val primaryDemoId: String get() = demoMediaList[0].id

    /**
     * 取指定 id 的演示图**副本**（可安全交给渲染器）。
     * 命中缓存时复制母本，不再走 Canvas 绘制；未命中才生成并缓存母本。
     */
    @Volatile
    private var appContext: Context? = null

    fun loadDemoBitmap(id: String, context: Context? = null): Bitmap {
        if (context != null && appContext == null) {
            appContext = context.applicationContext
        }
        val master = obtainMaster(id)
        return master.copy(master.config ?: Bitmap.Config.ARGB_8888, false) ?: master
    }

    /** 取当前唯一演示图的副本（便捷入口） */
    fun loadPrimaryBitmap(): Bitmap = loadDemoBitmap(primaryDemoId)

    /** 探测是否已有缓存母本（不复制、不生成） */
    fun peekCached(id: String): Boolean = cache.get(id) != null

    /** 清空缓存（内存吃紧或切换分辨率档位时调用） */
    fun clearCache() {
        cache.evictAll()
    }

    /** 生成/缓存统计，格式 "generated=X hit=Y size=Z" */
    fun cacheStats(): String = "generated=$genCount hit=$cacheHitCount size=${cache.size()}"

    /** 取缓存母本；未命中则生成并写入缓存。母本**不可**交给外部 recycle。 */
    private fun obtainMaster(id: String): Bitmap {
        // 缓存 key 带分辨率档位，防止切档后新旧尺寸混用
        val key = "$id@${if (highResEnabled) "hi" else "lo"}"
        cache.get(key)?.let {
            if (!it.isRecycled) {
                cacheHitCount++
                return it
            }
            cache.remove(key)
        }
        val w = if (highResEnabled) HIGH_RES_W else LOW_RES_W
        val h = if (highResEnabled) HIGH_RES_H else LOW_RES_H
        val fresh = generate360Demo(w, h)
        genCount++
        cache.put(key, fresh)
        android.util.Log.i(TAG, "generate $key = ${fresh.width}x${fresh.height} (${fresh.byteCount / 1024} KB)")
        return fresh
    }

    // ======================= 绘制 =======================
    //
    // 所有坐标与尺寸按 2048×1024 基准编写，乘 [s]（= 实际宽 / BASE_W）等比缩放，
    // 确保 4096×2048 高清与 2048×1024 低清回退呈现完全一致的构图比例。

    private data class BoothTheme(
        val label: String,
        val badge: String,
        val assetPath: String,
        val accentColor: Int,
        val skinLight: Int,
        val skinMid: Int,
        val skinShadow: Int,
        val blushColor: Int,
        val hairTop: Int,
        val hairBottom: Int,
        val irisColor: Int,
        val lipColor: Int,
        val spotColor: Int,
    )

    private val galleryThemes = listOf(
        // 左侧展台 (-90°)：暖杏柔光
        BoothTheme(
            label = "左侧展台 · 暖杏柔光 (B1)",
            badge = "WARM STUDIO",
            assetPath = "demo/portrait_warm.webp",
            accentColor = Color.parseColor("#FFB86C"),
            skinLight = Color.parseColor("#FFE4CE"),
            skinMid = Color.parseColor("#F5C3A2"),
            skinShadow = Color.parseColor("#D99672"),
            blushColor = Color.parseColor("#FF8F8F"),
            hairTop = Color.parseColor("#3D251E"),
            hairBottom = Color.parseColor("#1D110E"),
            irisColor = Color.parseColor("#3E2723"),
            lipColor = Color.parseColor("#E06675"),
            spotColor = Color.parseColor("#C99E7B"),
        ),
        // 正前主展台 (0°)：清透冷白皮
        BoothTheme(
            label = "正前主展台 · 清透冷白 (A0)",
            badge = "PRIMARY 0°",
            assetPath = "demo/portrait_primary.webp",
            accentColor = Color.parseColor("#00F2FE"),
            skinLight = Color.parseColor("#FFF0E6"),
            skinMid = Color.parseColor("#FAD4BF"),
            skinShadow = Color.parseColor("#DFAA92"),
            blushColor = Color.parseColor("#FF9EAA"),
            hairTop = Color.parseColor("#1E2438"),
            hairBottom = Color.parseColor("#0B0E18"),
            irisColor = Color.parseColor("#1F2A5C"),
            lipColor = Color.parseColor("#E85D75"),
            spotColor = Color.parseColor("#CCA98E"),
        ),
        // 右侧展台 (+90°)：蜜糖日光浴
        BoothTheme(
            label = "右侧展台 · 蜜糖暖调 (C2)",
            badge = "GOLDEN HOUR",
            assetPath = "demo/portrait_golden.webp",
            accentColor = Color.parseColor("#B388FF"),
            skinLight = Color.parseColor("#F6CEAF"),
            skinMid = Color.parseColor("#E3A882"),
            skinShadow = Color.parseColor("#BD7B58"),
            blushColor = Color.parseColor("#F27D7D"),
            hairTop = Color.parseColor("#2B1B2E"),
            hairBottom = Color.parseColor("#120B14"),
            irisColor = Color.parseColor("#2E3B4E"),
            lipColor = Color.parseColor("#C94C64"),
            spotColor = Color.parseColor("#AE7B5C"),
        ),
    )

    /**
     * 360° 沉浸式光影画廊（4096×2048 高清 / 2048×1024 低清回退）。
     *
     * 左右边缘（经度 ±180°）采用水平周期对称渐变与无接缝极光带，
     * 球面投影环视一周完全无缝，兼顾美颜磨皮细节验证与色彩还原观感。
     */
    private fun generate360Demo(width: Int, height: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val s = width / BASE_W
        val wf = width.toFloat()
        val hf = height.toFloat()

        // 1. 深空极光夜空渐变（天顶 → 地平线 → 深色展厅地面）
        fillPaint.shader = LinearGradient(
            0f, 0f, 0f, hf,
            intArrayOf(
                Color.parseColor("#050814"),
                Color.parseColor("#0B132B"),
                Color.parseColor("#132042"),
                Color.parseColor("#0E1730"),
                Color.parseColor("#070B16"),
            ),
            floatArrayOf(0f, 0.30f, 0.50f, 0.70f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, wf, hf, fillPaint)
        fillPaint.shader = null

        // 2. 无缝极光柔光幕（在 0 / 0.5 / 1.0 处连续衔接，避免 ±180° 接缝）
        drawSeamlessAuroraGlow(canvas, wf * 0.50f, hf * 0.44f, wf * 0.34f, hf * 0.24f, Color.parseColor("#2600F2FE"))
        drawSeamlessAuroraGlow(canvas, wf * 0.25f, hf * 0.47f, wf * 0.22f, hf * 0.20f, Color.parseColor("#20FFB86C"))
        drawSeamlessAuroraGlow(canvas, wf * 0.75f, hf * 0.47f, wf * 0.22f, hf * 0.20f, Color.parseColor("#22B388FF"))
        // ±180° 背面微光（左右各半，拼接后完整）
        drawSeamlessAuroraGlow(canvas, 0f, hf * 0.48f, wf * 0.16f, hf * 0.18f, Color.parseColor("#1A38BDF8"))
        drawSeamlessAuroraGlow(canvas, wf, hf * 0.48f, wf * 0.16f, hf * 0.18f, Color.parseColor("#1A38BDF8"))

        // 3. 确定性星空与散景光斑（天顶与上半球为主）
        val rng = Random(2026360)
        for (idx in 0 until 240) {
            val sx = rng.nextFloat() * wf
            val sy = rng.nextFloat() * hf * 0.72f
            val sr = (0.7f + rng.nextFloat() * 1.9f) * s
            val alpha = 70 + rng.nextInt(160)
            fillPaint.color = when (idx % 5) {
                0 -> Color.argb(alpha, 165, 243, 252)
                1 -> Color.argb(alpha, 253, 230, 138)
                else -> Color.argb(alpha, 235, 244, 255)
            }
            canvas.drawCircle(sx, sy, sr, fillPaint)
            if (idx % 18 == 0) {
                fillPaint.color = Color.argb(24, 125, 211, 252)
                canvas.drawCircle(sx, sy, sr * 4.5f, fillPaint)
            }
        }

        // 4. 细腻经纬星轨与发光地平线
        strokePaint.strokeWidth = 1.2f * s
        val lonStep = wf / 16f // 每 22.5° 一条经线
        for (k in 0..16) {
            val lx = k * lonStep
            val isCardinal = (k % 4 == 0)
            strokePaint.color = if (isCardinal) Color.argb(48, 0, 242, 254) else Color.argb(22, 148, 163, 184)
            canvas.drawLine(lx, 0f, lx, hf, strokePaint)
        }
        val latStep = hf / 8f // 每 22.5° 一条纬线
        for (k in 1..7) {
            val ly = k * latStep
            val isEquator = (k == 4)
            strokePaint.strokeWidth = if (isEquator) 2.2f * s else 1.2f * s
            strokePaint.color = if (isEquator) Color.argb(85, 0, 242, 254) else Color.argb(24, 148, 163, 184)
            canvas.drawLine(0f, ly, wf, ly, strokePaint)
        }

        // 5. 顶部方位刻度与悬浮标题栏
        drawTopHudHeader(canvas, wf, s)

        // 6. 三个环形玻璃展台 + 高质感对比人像（左 -90° / 前 0° / 右 +90°）
        val centerY = hf * 0.51f
        drawGalleryBooth(canvas, wf * 0.25f, centerY, 142f * s, s, galleryThemes[0])
        drawGalleryBooth(canvas, wf * 0.50f, centerY - 6f * s, 166f * s, s, galleryThemes[1])
        drawGalleryBooth(canvas, wf * 0.75f, centerY, 142f * s, s, galleryThemes[2])

        // 7. 背面（±180°）色彩/肤色基准校准色卡，环顾身后也有精致内容
        drawCalibrationCard(canvas, wf * 0.06f, hf * 0.52f, s)
        drawCalibrationCard(canvas, wf * 0.94f, hf * 0.52f, s)

        return bitmap
    }

    private fun drawSeamlessAuroraGlow(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float,
        centerColor: Int,
    ) {
        canvas.save()
        canvas.translate(cx, cy)
        canvas.scale(1f, ry / rx)
        fillPaint.shader = RadialGradient(
            0f, 0f, rx,
            intArrayOf(centerColor, Color.TRANSPARENT),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawCircle(0f, 0f, rx, fillPaint)
        fillPaint.shader = null
        canvas.restore()
    }

    private fun drawTopHudHeader(canvas: Canvas, wf: Float, s: Float) {
        // 经度刻度标识
        textPaint.color = Color.argb(175, 186, 230, 253)
        textPaint.textSize = 20f * s
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.isFakeBoldText = false
        canvas.drawText("180° W", 72f * s, 52f * s, textPaint)
        canvas.drawText("90° W  ·  LEFT", wf * 0.25f, 52f * s, textPaint)
        canvas.drawText("0°  ·  CENTER", wf * 0.50f, 52f * s, textPaint)
        canvas.drawText("90° E  ·  RIGHT", wf * 0.75f, 52f * s, textPaint)
        canvas.drawText("180° E", wf - 72f * s, 52f * s, textPaint)

        // 悬浮主标题胶囊
        val pillW = 760f * s
        val pillH = 56f * s
        val pillRect = RectF(wf / 2f - pillW / 2f, 76f * s, wf / 2f + pillW / 2f, 76f * s + pillH)
        fillPaint.color = Color.argb(130, 12, 19, 38)
        canvas.drawRoundRect(pillRect, 28f * s, 28f * s, fillPaint)
        strokePaint.color = Color.argb(120, 0, 242, 254)
        strokePaint.strokeWidth = 1.6f * s
        canvas.drawRoundRect(pillRect, 28f * s, 28f * s, strokePaint)

        textPaint.color = Color.parseColor("#E0F7FA")
        textPaint.textSize = 27f * s
        textPaint.isFakeBoldText = true
        canvas.drawText(
            "AURA LENS  ·  360° 全景美颜与色彩光影画廊",
            wf / 2f,
            114f * s,
            textPaint
        )
    }

    private fun drawGalleryBooth(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        s: Float,
        theme: BoothTheme,
    ) {
        val cardW = radius * 2.55f
        val cardH = radius * 3.15f
        val cardRect = RectF(
            cx - cardW / 2f,
            cy - cardH * 0.48f,
            cx + cardW / 2f,
            cy + cardH * 0.52f
        )

        // 展台地面发光底座椭圆
        val baseY = cardRect.bottom + 26f * s
        fillPaint.shader = RadialGradient(
            cx, baseY, radius * 1.45f,
            intArrayOf(
                Color.argb(95, Color.red(theme.accentColor), Color.green(theme.accentColor), Color.blue(theme.accentColor)),
                Color.TRANSPARENT
            ),
            floatArrayOf(0f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.save()
        canvas.translate(cx, baseY)
        canvas.scale(1f, 0.22f)
        canvas.drawCircle(0f, 0f, radius * 1.45f, fillPaint)
        canvas.restore()
        fillPaint.shader = null

        // 磨砂玻璃画框底板
        fillPaint.shader = LinearGradient(
            cardRect.left, cardRect.top, cardRect.right, cardRect.bottom,
            intArrayOf(
                Color.argb(175, 18, 28, 52),
                Color.argb(150, 10, 16, 32),
            ),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(cardRect, 24f * s, 24f * s, fillPaint)
        fillPaint.shader = null

        // 玻璃霓虹描边
        strokePaint.color = Color.argb(165, Color.red(theme.accentColor), Color.green(theme.accentColor), Color.blue(theme.accentColor))
        strokePaint.strokeWidth = 2.2f * s
        canvas.drawRoundRect(cardRect, 24f * s, 24f * s, strokePaint)

        // 顶部角标胶囊
        val badgeW = radius * 1.15f
        val badgeH = 26f * s
        val badgeRect = RectF(cx - badgeW / 2f, cardRect.top - badgeH / 2f, cx + badgeW / 2f, cardRect.top + badgeH / 2f)
        fillPaint.color = Color.argb(230, 12, 20, 40)
        canvas.drawRoundRect(badgeRect, 13f * s, 13f * s, fillPaint)
        strokePaint.color = theme.accentColor
        strokePaint.strokeWidth = 1.4f * s
        canvas.drawRoundRect(badgeRect, 13f * s, 13f * s, strokePaint)
        textPaint.color = theme.accentColor
        textPaint.textSize = 13f * s
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.isFakeBoldText = true
        canvas.drawText(theme.badge, cx, badgeRect.centerY() + 4.5f * s, textPaint)

        // 人像主体：优先嵌入 AI 棚拍人像（真肌理+锐利眼神光，供美颜磨皮/LUT 实时对比），
        // 无 Context（如纯单元测试）时回退到矢量渐变测试人像。
        val innerPad = 14f * s
        val photoRect = RectF(
            cardRect.left + innerPad,
            cardRect.top + 20f * s,
            cardRect.right - innerPad,
            cardRect.bottom - 58f * s
        )
        val embeddedBmp = decodeAssetPortrait(theme.assetPath)
        if (embeddedBmp != null) {
            try {
                hairPath.reset()
                hairPath.addRoundRect(photoRect, 18f * s, 18f * s, Path.Direction.CW)
                canvas.save()
                canvas.clipPath(hairPath)
                fillPaint.isFilterBitmap = true
                fillPaint.alpha = 255
                canvas.drawBitmap(embeddedBmp, null, photoRect, fillPaint)
                // 底部柔和暗角过渡，衬托玻璃铭牌
                fillPaint.shader = LinearGradient(
                    0f, photoRect.bottom - 56f * s, 0f, photoRect.bottom,
                    intArrayOf(Color.TRANSPARENT, Color.argb(140, 8, 13, 26)),
                    null,
                    Shader.TileMode.CLAMP
                )
                canvas.drawRect(photoRect.left, photoRect.bottom - 56f * s, photoRect.right, photoRect.bottom, fillPaint)
                fillPaint.shader = null
                canvas.restore()

                strokePaint.color = Color.argb(75, 255, 255, 255)
                strokePaint.strokeWidth = 1.2f * s
                canvas.drawRoundRect(photoRect, 18f * s, 18f * s, strokePaint)
            } finally {
                if (!embeddedBmp.isRecycled) embeddedBmp.recycle()
            }
        } else {
            drawTestingPortrait(canvas, cx, cy - 12f * s, radius, s, theme)
        }

        // 底部铭牌
        val plateRect = RectF(
            cx - cardW * 0.42f,
            cardRect.bottom - 52f * s,
            cx + cardW * 0.42f,
            cardRect.bottom - 14f * s
        )
        fillPaint.color = Color.argb(170, 8, 13, 26)
        canvas.drawRoundRect(plateRect, 14f * s, 14f * s, fillPaint)
        strokePaint.color = Color.argb(95, Color.red(theme.accentColor), Color.green(theme.accentColor), Color.blue(theme.accentColor))
        strokePaint.strokeWidth = 1.2f * s
        canvas.drawRoundRect(plateRect, 14f * s, 14f * s, strokePaint)
        textPaint.color = Color.parseColor("#F1F5F9")
        textPaint.textSize = radius * 0.125f
        textPaint.isFakeBoldText = true
        canvas.drawText(theme.label, cx, plateRect.centerY() + radius * 0.045f, textPaint)
    }

    private fun decodeAssetPortrait(assetPath: String): Bitmap? {
        val ctx = appContext ?: return null
        return try {
            ctx.assets.open(assetPath).use { stream ->
                BitmapFactory.decodeStream(stream)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun drawCalibrationCard(canvas: Canvas, cx: Float, cy: Float, s: Float) {
        val w = 150f * s
        val h = 230f * s
        val rect = RectF(cx - w / 2f, cy - h / 2f, cx + w / 2f, cy + h / 2f)
        fillPaint.color = Color.argb(160, 12, 18, 34)
        canvas.drawRoundRect(rect, 16f * s, 16f * s, fillPaint)
        strokePaint.color = Color.argb(90, 56, 189, 248)
        strokePaint.strokeWidth = 1.4f * s
        canvas.drawRoundRect(rect, 16f * s, 16f * s, strokePaint)

        textPaint.color = Color.parseColor("#94A3B8")
        textPaint.textSize = 14f * s
        textPaint.textAlign = Paint.Align.CENTER
        textPaint.isFakeBoldText = true
        canvas.drawText("COLOR CHART", cx, rect.top + 26f * s, textPaint)

        val swatches = intArrayOf(
            Color.parseColor("#FFF0E6"),
            Color.parseColor("#FAD4BF"),
            Color.parseColor("#E3A882"),
            Color.parseColor("#00F2FE"),
            Color.parseColor("#FF6B8B"),
            Color.parseColor("#A78BFA"),
        )
        val sw = 96f * s
        val sh = 20f * s
        swatches.forEachIndexed { i, col ->
            val sy = rect.top + 46f * s + i * 28f * s
            fillPaint.color = col
            canvas.drawRoundRect(RectF(cx - sw / 2f, sy, cx + sw / 2f, sy + sh), 6f * s, 6f * s, fillPaint)
        }
    }

    /**
     * 高质感立体测试人像：
     * - 立体受光肤色渐变 + 柔和腮红与肩颈剪影
     * - 分层贝塞尔发冠与发丝高光
     * - 虹膜渐变 + 锐利双瞳孔高光（细节保留检测点）
     * - 8 处接近肤色的浅褐微瑕斑点（供美颜磨皮实时对比）
     */
    private fun drawTestingPortrait(
        canvas: Canvas,
        x: Float,
        y: Float,
        radius: Float,
        s: Float,
        theme: BoothTheme,
    ) {
        val r = radius

        // 肩颈剪影（让半身人像更有画廊质感）
        fillPaint.shader = LinearGradient(
            x, y + r * 0.65f, x, y + r * 1.45f,
            intArrayOf(theme.skinMid, theme.skinShadow),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(
            RectF(x - r * 0.28f, y + r * 0.68f, x + r * 0.28f, y + r * 1.15f),
            r * 0.14f, r * 0.14f, fillPaint
        )
        fillPaint.shader = LinearGradient(
            x, y + r * 0.95f, x, y + r * 1.50f,
            intArrayOf(Color.argb(230, 30, 41, 59), Color.argb(230, 15, 23, 42)),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawArc(
            RectF(x - r * 0.95f, y + r * 0.95f, x + r * 0.95f, y + r * 1.85f),
            180f, 180f, true, fillPaint
        )
        fillPaint.shader = null

        // 后层长发轮廓
        fillPaint.shader = LinearGradient(
            x, y - r * 1.15f, x, y + r * 1.05f,
            intArrayOf(theme.hairTop, theme.hairBottom),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawRoundRect(
            RectF(x - r * 1.08f, y - r * 1.08f, x + r * 1.08f, y + r * 0.95f),
            r * 0.95f, r * 0.95f, fillPaint
        )
        fillPaint.shader = null

        // 脸部立体受光（左上 45° 柔光照明）
        fillPaint.shader = RadialGradient(
            x - r * 0.22f, y - r * 0.28f, r * 1.25f,
            intArrayOf(theme.skinLight, theme.skinMid, theme.skinShadow),
            floatArrayOf(0f, 0.62f, 1f),
            Shader.TileMode.CLAMP
        )
        canvas.drawOval(RectF(x - r * 0.92f, y - r * 0.96f, x + r * 0.92f, y + r * 0.98f), fillPaint)
        fillPaint.shader = null

        // 柔和腮红（RadialGradient 过渡，不生硬）
        for (sign in intArrayOf(-1, 1)) {
            val bx = x + sign * r * 0.44f
            val by = y + r * 0.16f
            val br = r * 0.26f
            fillPaint.shader = RadialGradient(
                bx, by, br,
                intArrayOf(
                    Color.argb(95, Color.red(theme.blushColor), Color.green(theme.blushColor), Color.blue(theme.blushColor)),
                    Color.TRANSPARENT
                ),
                floatArrayOf(0f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(bx, by, br, fillPaint)
        }
        fillPaint.shader = null

        // 眼睛（眼白 + 虹膜渐变 + 瞳孔 + 双高光，锐利细节检验点）
        for (sign in intArrayOf(-1, 1)) {
            val ex = x + sign * r * 0.34f
            val ey = y - r * 0.14f
            fillPaint.color = Color.parseColor("#F8FAFC")
            canvas.drawOval(RectF(ex - r * 0.17f, ey - r * 0.11f, ex + r * 0.17f, ey + r * 0.11f), fillPaint)

            fillPaint.shader = RadialGradient(
                ex, ey, r * 0.115f,
                intArrayOf(theme.irisColor, Color.parseColor("#0B0F1E")),
                floatArrayOf(0.45f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(ex, ey, r * 0.11f, fillPaint)
            fillPaint.shader = null

            // 上眼睑睫毛弧线
            strokePaint.color = Color.parseColor("#18181B")
            strokePaint.strokeWidth = 3.2f * s
            strokePaint.strokeCap = Paint.Cap.ROUND
            canvas.drawArc(
                RectF(ex - r * 0.18f, ey - r * 0.13f, ex + r * 0.18f, ey + r * 0.10f),
                195f, 150f, false, strokePaint
            )

            // 双高光点
            fillPaint.color = Color.WHITE
            canvas.drawCircle(ex - r * 0.035f, ey - r * 0.04f, r * 0.036f, fillPaint)
            canvas.drawCircle(ex + r * 0.045f, ey + r * 0.035f, r * 0.018f, fillPaint)
        }

        // 柔和弯眉
        strokePaint.color = theme.hairTop
        strokePaint.strokeWidth = r * 0.045f
        strokePaint.strokeCap = Paint.Cap.ROUND
        canvas.drawArc(RectF(x - r * 0.54f, y - r * 0.42f, x - r * 0.14f, y - r * 0.24f), 200f, 130f, false, strokePaint)
        canvas.drawArc(RectF(x + r * 0.14f, y - r * 0.42f, x + r * 0.54f, y - r * 0.24f), 210f, 130f, false, strokePaint)

        // 鼻梁高光与鼻尖柔影
        strokePaint.color = Color.argb(120, 255, 255, 255)
        strokePaint.strokeWidth = r * 0.03f
        canvas.drawLine(x, y - r * 0.16f, x, y + r * 0.10f, strokePaint)
        strokePaint.color = Color.argb(140, Color.red(theme.skinShadow), Color.green(theme.skinShadow), Color.blue(theme.skinShadow))
        strokePaint.strokeWidth = r * 0.035f
        canvas.drawArc(RectF(x - r * 0.08f, y + r * 0.10f, x + r * 0.08f, y + r * 0.19f), 15f, 150f, false, strokePaint)

        // 前额刘海（分层弧线，避免呆板发帽）
        fillPaint.shader = LinearGradient(
            x, y - r * 1.12f, x, y - r * 0.25f,
            intArrayOf(theme.hairTop, theme.hairBottom),
            null,
            Shader.TileMode.CLAMP
        )
        hairPath.reset()
        hairPath.moveTo(x - r * 0.98f, y - r * 0.18f)
        hairPath.quadTo(x - r * 0.95f, y - r * 1.16f, x, y - r * 1.14f)
        hairPath.quadTo(x + r * 0.95f, y - r * 1.16f, x + r * 0.98f, y - r * 0.18f)
        hairPath.quadTo(x + r * 0.55f, y - r * 0.68f, x, y - r * 0.52f)
        hairPath.quadTo(x - r * 0.55f, y - r * 0.68f, x - r * 0.98f, y - r * 0.18f)
        hairPath.close()
        canvas.drawPath(hairPath, fillPaint)
        fillPaint.shader = null

        // 唇彩渐变微笑
        fillPaint.shader = LinearGradient(
            x, y + r * 0.26f, x, y + r * 0.50f,
            intArrayOf(theme.lipColor, Color.argb(220, Color.red(theme.lipColor), (Color.green(theme.lipColor) * 0.75f).toInt(), (Color.blue(theme.lipColor) * 0.8f).toInt())),
            null,
            Shader.TileMode.CLAMP
        )
        canvas.drawArc(
            RectF(x - r * 0.28f, y + r * 0.22f, x + r * 0.28f, y + r * 0.48f),
            0f, 180f, true, fillPaint
        )
        fillPaint.shader = null

        // --- 仿真皮肤微瑕斑点（淡褐柔边，供双边磨皮对比验证） ---
        fillPaint.color = Color.argb(175, Color.red(theme.spotColor), Color.green(theme.spotColor), Color.blue(theme.spotColor))
        val spots = arrayOf(
            floatArrayOf(0.32f, 0.05f, 0.036f),
            floatArrayOf(-0.29f, 0.06f, 0.040f),
            floatArrayOf(0.24f, 0.14f, 0.032f),
            floatArrayOf(-0.22f, 0.15f, 0.035f),
            floatArrayOf(-0.11f, -0.02f, 0.028f),
            floatArrayOf(0.13f, -0.01f, 0.033f),
            floatArrayOf(-0.18f, -0.52f, 0.034f),
            floatArrayOf(0.22f, -0.50f, 0.030f),
        )
        for (sp in spots) {
            canvas.drawCircle(x + r * sp[0], y + r * sp[1], r * sp[2], fillPaint)
        }
    }
}
