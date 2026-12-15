package com.example.vr

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.os.BatteryManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * v2.6.4：**性能球**（CPU 占用 / 电池温度 / 实时帧率）。
 *
 * ## 为什么把它做成悬浮球
 * 播放 4K/HEVC 或跑 AI 弹幕时，设备发热与掉帧是"看得见但说不准"的问题 ——
 * 用户只能凭感觉。把三个关键指标贴在屏幕一角，调画质/引擎/倍速时能立刻看到代价。
 *
 * ## 数据来源（都不用权限）
 *  - **CPU**：读 `/proc/stat` 首行，取**两次采样的差值**算使用率。
 *    注意必须用差値：`/proc/stat` 的计数器是开机以来的累计值，直接除会得到"开机至今平均"。
 *  - **温度**：`BatteryManager.EXTRA_TEMPERATURE`（电池温度，单位 0.1°C）。
 *    不用 `/sys/class/thermal` —— 那些节点在不同 SoC 上路径与含义不统一，且部分需权限。
 *  - **帧率**：`Choreographer` 帧回调计数，1 秒窗口。
 *
 * ## 交互
 *  - **单击** = 切换显示模式：三项全显 ↔ 只显帧率（只看掉帧时用）
 *  - **双击** = 播报当前数值
 */
object PerfSampler {

    /** CPU 计数器快照（/proc/stat 首行的聚合值） */
    data class CpuTimes(val idle: Long, val total: Long)

    /**
     * 解析 `/proc/stat` 首行：`cpu  user nice system idle iowait irq softirq steal ...`
     * 返回 null 表示格式不认识（调用方应保持上一次的采样）。
     */
    fun parseCpuLine(line: String): CpuTimes? {
        val p = line.trim().split(Regex("\\s+"))
        if (p.size < 5 || p[0] != "cpu") return null
        val nums = p.drop(1).mapNotNull { it.toLongOrNull() }
        if (nums.size < 4) return null
        // idle = idle + iowait（iowait 也是"没在算"的时间，漏算会让使用率偏高）
        val idle = nums[3] + (nums.getOrNull(4) ?: 0L)
        return CpuTimes(idle = idle, total = nums.sum())
    }

    /** 用两次采样差算使用率百分比；total 差为 0（间隔太短）时返回 null */
    fun usagePercent(prev: CpuTimes, cur: CpuTimes): Int? {
        val dTotal = cur.total - prev.total
        val dIdle = cur.idle - prev.idle
        if (dTotal <= 0L) return null
        val used = (dTotal - dIdle).coerceAtLeast(0L)
        return ((used * 100f / dTotal).roundToInt())
    }

    /** 读 /proc/stat 首行；IO 失败返回 null */
    suspend fun readCpuTimes(): CpuTimes? = withContext(Dispatchers.IO) {
        runCatching {
            java.io.File("/proc/stat").useLines { seq ->
                seq.firstOrNull()?.let { parseCpuLine(it) }
            }
        }.getOrNull()
    }

    /**
     * 电池温度（℃）。取不到返回 null。
     *
     * ⚠️ `BatteryManager` **没有** `BATTERY_PROPERTY_TEMPERATURE` 这个属性
     * （它只有 CURRENT_NOW / CAPACITY / CHARGE_COUNTER / ENERGY_COUNTER）——
     * 温度只能从 `ACTION_BATTERY_CHANGED` 的 sticky 广播里取 `EXTRA_TEMPERATURE`（单位 0.1℃），
     * 与 InfoFloatingBall 读电量的方式一致。
     */
    fun batteryTempC(context: Context): Float? {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull() ?: return null
        val raw = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Int.MIN_VALUE)
        // 0 常见于「未上报」，当作无数据，避免显示 0.0°C 造成误导
        return if (raw != Int.MIN_VALUE && raw > 0) raw / 10f else null
    }
}

@Composable
fun PerfFloatingBall(
    maxX: Float,
    maxY: Float,
    accentColor: Color,
    accentOnColor: Color,
    onFeedback: (String) -> Unit,
    modifier: Modifier = Modifier,
    initialXRatio: Float = 0f,
    initialYRatio: Float = 0.26f,
    isLiquidGlass: Boolean = false,
    glassModifier: Modifier = Modifier,
    prefs: SharedPreferences? = null,
    ballId: String = "",
    rememberPosition: Boolean = false,
) {
    val context = LocalContext.current
    val persistPosition = rememberPosition && prefs != null && ballId.isNotEmpty()
    var pressed by remember { mutableStateOf(false) }

    var xRatio by remember { mutableFloatStateOf(Float.NaN) }
    var yRatio by remember { mutableFloatStateOf(Float.NaN) }
    var lastLandscape by remember { mutableStateOf<Boolean?>(null) }
    val ballPx = with(LocalDensity.current) { 54.dp.toPx() }
    val isLandscape = maxX > maxY
    val effectiveId = ballId.ifEmpty { FloatingBallPositions.PERF }

    DisposableEffect(effectiveId) {
        onDispose { FloatingBallPositions.unregister(effectiveId) }
    }

    LaunchedEffect(maxX, maxY) {
        if ((xRatio.isNaN() || lastLandscape != isLandscape) && maxX > 0f && maxY > 0f) {
            lastLandscape = isLandscape
            val sx = if (persistPosition) FloatingBallPositions.loadX(prefs!!, ballId, isLandscape) else Float.NaN
            val sy = if (persistPosition) FloatingBallPositions.loadY(prefs!!, ballId, isLandscape) else Float.NaN
            val (defX, defY) = FloatingBallPositions.defaultRatio(effectiveId, isLandscape, initialXRatio, initialYRatio)
            val wantX = if (!sx.isNaN() && !sy.isNaN()) sx else defX
            val wantY = if (!sx.isNaN() && !sy.isNaN()) sy else defY
            val (rx, ry) = FloatingBallPositions.resolveAndRegister(effectiveId, wantX, wantY, maxX, maxY, ballPx)
            xRatio = rx
            yRatio = ry
        }
    }

    // ---------------- 采样状态 ----------------
    var cpuPct by remember { mutableIntStateOf(-1) }        // -1 = 尚无数据
    var tempC by remember { mutableStateOf<Float?>(null) }
    var fps by remember { mutableIntStateOf(0) }
    var fpsOnly by remember { mutableStateOf(false) }       // 单击切换

    // v2.6.16（P0）：GL 渲染帧度量。上面那个 [fps] 是 Choreographer 的**主线程 UI 帧**，
    // 渲染掉到 20 fps 时它照样报 60（只要还有动画在跑），拿它判断性能会被骗。
    // 这里取 [RenderStats] 的真实渲染帧率，有数据就用它，没有才回退 UI 帧率。
    var renderSnap by remember { mutableStateOf(RenderStats.snapshot) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(500)
            renderSnap = RenderStats.snapshot
        }
    }

    // CPU：每秒取一次差值
    LaunchedEffect(Unit) {
        var prev = PerfSampler.readCpuTimes()
        while (true) {
            delay(1000)
            val cur = PerfSampler.readCpuTimes() ?: continue
            if (prev != null) {
                PerfSampler.usagePercent(prev, cur)?.let { cpuPct = it }
            }
            prev = cur
        }
    }

    // 温度：5 秒一次（变化慢，省点电）
    LaunchedEffect(Unit) {
        while (true) {
            tempC = PerfSampler.batteryTempC(context)
            delay(5000)
        }
    }

    /**
     * v2.6.20：**CPU 采样不可用时，让温度接管主行并放大**。
     *
     * 什么时候会发生：[PerfSampler.readCpuTimes] 读不到 `/proc/stat`
     * （部分定制 ROM 屏蔽该节点），或首行格式不认识、`total` 差值恒为 0 ——
     * 此时 [cpuPct] 永远是 -1，球上顶着一行 `--` 占主位却没有任何信息量。
     * 与其留一个空槽，不如把**唯一还在的实测值（温度）放大到主行字号**。
     *
     * 宽限 3 秒是必要的：CPU 使用率要用**两次采样的差值**才算得出来，
     * 刚进播放页的第一秒 [cpuPct] 必然还是 -1 —— 不加宽限会先"跳大"再"跳回"，看起来像闪一下。
     */
    var cpuGracePassed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(3000)
        cpuGracePassed = true
    }
    val cpuUnavailable = cpuPct < 0 && cpuGracePassed

    // 帧率：Choreographer 主线程回调，1 秒窗口
    DisposableEffect(Unit) {
        val choreographer = android.view.Choreographer.getInstance()
        var count = 0
        var windowStart = android.os.SystemClock.elapsedRealtime()
        val cb = object : android.view.Choreographer.FrameCallback {
            override fun doFrame(frameTimeNanos: Long) {
                count++
                val now = android.os.SystemClock.elapsedRealtime()
                if (now - windowStart >= 1000) {
                    fps = count
                    count = 0
                    windowStart = now
                }
                choreographer.postFrameCallback(this)
            }
        }
        choreographer.postFrameCallback(cb)
        onDispose { choreographer.removeFrameCallback(cb) }
    }

    // HUD 文案在语句位置取好 —— @Composable 调用不能塞进手势 lambda
    // 播放视频时优先展示视频真实解码帧率（videoFps），未放视频时回退 GL 渲染帧率 / UI 帧率
    val shownFps = when {
        renderSnap.hasData && renderSnap.isVideoActive -> renderSnap.videoFps
        renderSnap.hasData -> renderSnap.fps
        else -> fps
    }
    val hudAll = stringResource(R.string.perf_ball_hud_all)
    val hudFpsOnly = stringResource(R.string.perf_ball_hud_fps_only)
    val hudReport = stringResource(
        R.string.perf_ball_hud_report,
        if (cpuPct >= 0) cpuPct.toString() else "-",
        tempC?.let { String.format("%.1f", it) } ?: "-",
        shownFps.toString()
    )
    // v2.6.16：双击报告追加第二段 —— 渲染侧的真实口径（帧率 / CPU 耗时 / 抖动）。
    // 只在拿到有效数据时追加，避免渲染器还没跑就报一串 0。
    val hudFrame = if (renderSnap.hasData) {
        stringResource(
            R.string.perf_ball_hud_frame,
            renderSnap.fps.toString(),
            String.format("%.1f", renderSnap.cpuAvgMs),
            String.format("%.1f", renderSnap.cpuMaxMs),
            renderSnap.jankFrames.toString(),
            renderSnap.frames.toString()
        )
    } else {
        ""
    }

    val ballDp = 54.dp

    Box(
        modifier = modifier
            .offset {
                IntOffset(
                    x = InfoBallGeometry.pixel(xRatio, maxX).roundToInt(),
                    y = InfoBallGeometry.pixel(yRatio, maxY).roundToInt(),
                )
            }
            .size(ballDp)
            // v2.6.20（P2）：Liquid Press 按压体感 —— 弹性放大 + 写入全局按压状态
            // （glassPanel 的 lens 据此在按压时增强边缘折射；非液态档原样返回）
            .liquidPressFx(isLiquidGlass) { pressed }
            // v2.6.22：液态档不投影 —— elevation 的圆形轮廓会被多边形近似，阴影渗进球内
            .ballShadow(
                isLiquid = isLiquidGlass,
                elevation = if (pressed) 12.dp else 6.dp,
                spotColor = if (pressed) accentColor else Color.Black,
            )
            .background(
                brush = if (isLiquidGlass) {
                    Brush.radialGradient(colors = listOf(Color.Transparent, Color.Transparent))
                } else if (pressed) {
                    Brush.radialGradient(colors = listOf(accentColor, Color(0xFF9A82DB)))
                } else {
                    Brush.radialGradient(colors = listOf(Color(0xEE2A2733), Color(0xDD18171C)))
                },
                shape = CircleShape,
            )
            .then(glassModifier)
            .border(
                width = if (pressed) 2.dp else 1.5.dp,
                brush = if (pressed) {
                    SolidColor(Color.White)
                } else {
                    Brush.linearGradient(colors = listOf(Color(0x99D0BCFF), Color(0x33FFFFFF)))
                },
                shape = CircleShape,
            )
            .floatingBallGesture(
                maxX = maxX,
                maxY = maxY,
                offsetX = { InfoBallGeometry.pixel(xRatio, maxX) },
                offsetY = { InfoBallGeometry.pixel(yRatio, maxY) },
                onOffset = { x, y ->
                    if (maxX > 0f) xRatio = InfoBallGeometry.ratio(x, maxX)
                    if (maxY > 0f) yRatio = InfoBallGeometry.ratio(y, maxY)
                },
                onPressed = { pressed = it },
                onDragEnd = {
                    if (maxX > 0f && maxY > 0f) {
                        val (rx, ry) = FloatingBallPositions.resolveAndRegister(effectiveId, xRatio, yRatio, maxX, maxY, ballPx)
                        xRatio = rx
                        yRatio = ry
                        if (persistPosition) {
                            FloatingBallPositions.save(prefs!!, ballId, xRatio, yRatio, isLandscape)
                        }
                    }
                },
                onSingleTap = {
                    fpsOnly = !fpsOnly
                    onFeedback(if (fpsOnly) hudFpsOnly else hudAll)
                },
                onDoubleTap = {
                    onFeedback(if (hudFrame.isEmpty()) hudReport else "$hudReport\n$hudFrame")
                },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            if (fpsOnly) {
                Text(
                    text = shownFps.toString(),
                    color = Color.White,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = stringResource(R.string.perf_ball_fps_unit),
                    color = Color.White.copy(alpha = 0.55f),
                    fontSize = 8.sp
                )
            } else if (cpuUnavailable) {
                // v2.6.20：CPU 取不到 → 温度顶到主行，用与 CPU 相同的 13sp 粗体；
                // 原来那行 9sp 的小字温度不再画（否则同一个数出现两次）。
                Text(
                    text = tempC?.let { String.format("%.1f°C", it) } ?: "--°C",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "$shownFps fps",
                    color = accentColor,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
            } else {
                Text(
                    text = if (cpuPct >= 0) "$cpuPct%" else "--",
                    color = Color.White,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = tempC?.let { String.format("%.1f°C", it) } ?: "--°C",
                    color = Color.White.copy(alpha = 0.8f),
                    fontSize = 9.sp,
                    textAlign = TextAlign.Center
                )
                Text(
                    text = "$shownFps fps",
                    color = accentColor,
                    fontSize = 9.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center
                )
            }
        }
    }
}
