package com.example.vr

import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.abs

/**
 * 隔帧低分辨率马赛克区域定位器（后台异步 NCNN + Vulkan 推理，绝不阻塞 GL 渲染线程）。
 *
 * GL 线程每 [DETECT_INTERVAL] 帧仅做 `320×320` FBO 缩采样与 `glReadPixels`，随后把缓冲交给后台
 * 单线程执行器运行 [MosaicNcnnDetector]（加载与 Vulkan 管线编译均在后台完成），主线程与 GL 线程
 * 始终保持 60 FPS 不卡顿。
 */
internal class VRGLMosaicDetector(
    private val context: Context,
    private val halfQuad: FloatBuffer,
    private val buildQuadProgram: (String) -> Int,
) {
    private var fboId = 0
    private var texId = 0
    private var fboW = 0
    private var fboH = 0
    private var pCopyOes = 0
    private var pCopy2d = 0

    @Volatile private var ncnnDetector: MosaicNcnnDetector? = null
    @Volatile private var loadedModelMode = -1
    private val initDispatched = AtomicBoolean(false)
    private val inferInFlight = AtomicBoolean(false)
    private val released = AtomicBoolean(false)

    private var frameCounter = 0
    private var missStreak = 0

    private var pixelBuf: ByteBuffer = ByteBuffer.allocateDirect(DETECT_W * DETECT_H * 4)
        .order(ByteOrder.nativeOrder())
    private var workBuf: ByteBuffer = ByteBuffer.allocateDirect(DETECT_W * DETECT_H * 4)
        .order(ByteOrder.nativeOrder())

    private val worker: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(r, "MosaicNcnnWorker").apply { isDaemon = true }
    }

    /** 当前平滑后的归一化马赛克矩形 `[u0, v0, u1, v1]`；`u1 <= u0` 表示无有效区域 */
    val rect = FloatArray(4)
    private val rectLock = Any()

    fun reset() {
        synchronized(rectLock) {
            rect[0] = 0f; rect[1] = 0f; rect[2] = 0f; rect[3] = 0f
        }
        missStreak = 0
        frameCounter = 0
    }

    fun copyRect(out: FloatArray) {
        synchronized(rectLock) {
            out[0] = rect[0]; out[1] = rect[1]; out[2] = rect[2]; out[3] = rect[3]
        }
    }

    fun detectIfNeeded(
        enabled: Boolean,
        level: Float,
        modelMode: Int,
        isVideoActive: Boolean,
        enhanceTexId: Int,
        videoTexId: Int,
        imageTexId: Int,
        @Suppress("UNUSED_PARAMETER") srcTexelW: Float,
        @Suppress("UNUSED_PARAMETER") srcTexelH: Float,
        displayWidth: Int,
        displayHeight: Int,
    ) {
        if (!enabled || level <= 0.01f) {
            if (rect[2] > rect[0]) reset()
            return
        }

        // 异步加载/切换 NCNN + Vulkan 检测模型（避免 Vulkan 管线编译卡住 GL 线程）
        if (loadedModelMode != modelMode && initDispatched.compareAndSet(false, true)) {
            val targetMode = modelMode
            worker.execute {
                try {
                    if (released.get()) return@execute
                    val old = ncnnDetector
                    ncnnDetector = null
                    old?.close()
                    val det = MosaicNcnnDetector.open(context, modelMode = targetMode, useVulkan = true)
                    if (released.get()) {
                        det?.close()
                    } else {
                        ncnnDetector = det
                        loadedModelMode = targetMode
                        reset()
                        Log.i(TAG, "后台加载完成: mode=$targetMode ncnn=${det != null} vulkan=${det?.isVulkanActive == true}")
                    }
                } finally {
                    initDispatched.set(false)
                }
            }
        }

        frameCounter++
        if (frameCounter != 1 && frameCounter % DETECT_INTERVAL != 0) return
        if (inferInFlight.get()) return

        val ai = ncnnDetector
        val targetSize = ai?.inputSize ?: DETECT_W
        ensureResources(targetSize, targetSize)
        val useOes = isVideoActive && enhanceTexId == 0
        val prog = if (useOes) pCopyOes else pCopy2d
        val inputTex = when {
            enhanceTexId != 0 -> enhanceTexId
            isVideoActive -> videoTexId
            else -> imageTexId
        }
        if (fboId == 0 || prog == 0 || inputTex <= 0) return

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, fboId)
        GLES20.glViewport(0, 0, targetSize, targetSize)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(
            if (useOes) GLES11Ext.GL_TEXTURE_EXTERNAL_OES else GLES20.GL_TEXTURE_2D,
            inputTex,
        )
        val texLoc = GLES20.glGetUniformLocation(prog, "uSrc")
        if (texLoc != -1) GLES20.glUniform1i(texLoc, 0)

        val posLoc = GLES20.glGetAttribLocation(prog, "aPos")
        val texCoordLoc = GLES20.glGetAttribLocation(prog, "aTex")
        halfQuad.position(0)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, halfQuad)
        GLES20.glEnableVertexAttribArray(posLoc)
        halfQuad.position(2)
        GLES20.glVertexAttribPointer(texCoordLoc, 2, GLES20.GL_FLOAT, false, 16, halfQuad)
        GLES20.glEnableVertexAttribArray(texCoordLoc)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(texCoordLoc)

        pixelBuf.position(0)
        GLES20.glReadPixels(0, 0, targetSize, targetSize, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, pixelBuf)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, displayWidth.coerceAtLeast(1), displayHeight.coerceAtLeast(1))

        if (ai == null) return
        pixelBuf.position(0)
        workBuf.position(0)
        workBuf.put(pixelBuf)
        workBuf.position(0)

        if (!inferInFlight.compareAndSet(false, true)) return
        worker.execute {
            try {
                if (released.get()) return@execute
                val detected = ai.detect(workBuf, targetSize, targetSize)
                synchronized(rectLock) {
                    if (detected != null) {
                        missStreak = 0
                        if (rect[2] <= rect[0]) {
                            System.arraycopy(detected, 0, rect, 0, 4)
                        } else {
                            val alpha = 0.35f
                            for (i in 0 until 4) {
                                rect[i] = rect[i] * (1f - alpha) + detected[i] * alpha
                            }
                        }
                    } else {
                        missStreak++
                        if (missStreak >= MAX_MISS_STREAK) {
                            rect[0] = 0f; rect[1] = 0f; rect[2] = 0f; rect[3] = 0f
                        }
                    }
                }
            } finally {
                inferInFlight.set(false)
            }
        }
    }

    private fun ensureResources(w: Int, h: Int) {
        if (texId == 0 || fboW != w || fboH != h) {
            if (fboId != 0) { GLES20.glDeleteFramebuffers(1, intArrayOf(fboId), 0); fboId = 0 }
            if (texId != 0) { GLES20.glDeleteTextures(1, intArrayOf(texId), 0); texId = 0 }
            texId = VRGLShaders.createFboTexture(w, h)
            fboId = VRGLShaders.createFboFor(texId)
            fboW = w
            fboH = h
            val needBytes = w * h * 4
            if (pixelBuf.capacity() < needBytes) {
                pixelBuf = ByteBuffer.allocateDirect(needBytes).order(ByteOrder.nativeOrder())
            }
            if (workBuf.capacity() < needBytes) {
                workBuf = ByteBuffer.allocateDirect(needBytes).order(ByteOrder.nativeOrder())
            }
        }
        if (pCopyOes == 0) pCopyOes = buildQuadProgram(copyFragmentShader(true))
        if (pCopy2d == 0) pCopy2d = buildQuadProgram(copyFragmentShader(false))
    }

    fun release() {
        released.set(true)
        worker.execute {
            runCatching { ncnnDetector?.close() }
            ncnnDetector = null
        }
        worker.shutdown()
        try {
            if (fboId != 0) { GLES20.glDeleteFramebuffers(1, intArrayOf(fboId), 0); fboId = 0 }
            if (texId != 0) { GLES20.glDeleteTextures(1, intArrayOf(texId), 0); texId = 0 }
            if (pCopyOes != 0) { GLES20.glDeleteProgram(pCopyOes); pCopyOes = 0 }
            if (pCopy2d != 0) { GLES20.glDeleteProgram(pCopy2d); pCopy2d = 0 }
        } catch (t: Throwable) {
            Log.w(TAG, "release failed", t)
        }
        reset()
    }

    companion object {
        private const val TAG = "VRGLMosaicDetector"
        internal const val DETECT_W = MosaicNcnnDetector.INPUT_SIZE
        internal const val DETECT_H = MosaicNcnnDetector.INPUT_SIZE
        private const val DETECT_INTERVAL = 4
        private const val MAX_MISS_STREAK = 3

        private const val CELL_W = 16
        private const val CELL_H = 16
        private const val FLAT_TOL = 6
        private const val STEP_THRESH = 10
        private const val MIN_RUN = 3
        private const val MAX_RUN = 24

        /**
         * 保留纯算法兜底（供单测与无原生库环境使用）。
         */
        internal fun detectGridAndRle(rgba: ByteBuffer, w: Int, h: Int): FloatArray? {
            if (rgba.capacity() < w * h * 4 || w < CELL_W * 2 || h < CELL_H * 2) return null

            val luma = IntArray(w * h)
            for (i in 0 until w * h) {
                val base = i * 4
                val r = rgba.get(base).toInt() and 0xFF
                val g = rgba.get(base + 1).toInt() and 0xFF
                val b = rgba.get(base + 2).toInt() and 0xFF
                luma[i] = (r * 77 + g * 150 + b * 29) shr 8
            }

            val cols = w / CELL_W
            val rows = h / CELL_H
            val hRle = IntArray(cols * rows)
            val vRle = IntArray(cols * rows)
            val hEdge = IntArray(cols * rows)
            val vEdge = IntArray(cols * rows)

            for (y in 0 until rows * CELL_H) {
                val cy = y / CELL_H
                var prevRunLen = 0
                var prevHadStep = false
                var x = 0
                while (x < w) {
                    val baseVal = luma[y * w + x]
                    var end = x + 1
                    while (end < w && abs(luma[y * w + end] - baseVal) <= FLAT_TOL && (end - x) <= MAX_RUN + 2) {
                        end++
                    }
                    val len = end - x
                    val stepAfter = end < w && abs(luma[y * w + end] - baseVal) >= STEP_THRESH
                    if (stepAfter && end < cols * CELL_W) {
                        hEdge[cy * cols + (end / CELL_W)]++
                    }
                    if (len in MIN_RUN..MAX_RUN && (stepAfter || prevHadStep)) {
                        if (prevRunLen in MIN_RUN..MAX_RUN && abs(len - prevRunLen) <= 1) {
                            val cx0 = (x / CELL_W).coerceIn(0, cols - 1)
                            val cx1 = ((end - 1) / CELL_W).coerceIn(0, cols - 1)
                            hRle[cy * cols + cx0]++
                            if (cx1 != cx0) hRle[cy * cols + cx1]++
                        }
                        prevRunLen = len
                        prevHadStep = stepAfter
                    } else {
                        prevRunLen = 0
                        prevHadStep = stepAfter
                    }
                    x = end
                }
            }

            for (x in 0 until cols * CELL_W) {
                val cx = x / CELL_W
                var prevRunLen = 0
                var prevHadStep = false
                var y = 0
                while (y < h) {
                    val baseVal = luma[y * w + x]
                    var end = y + 1
                    while (end < h && abs(luma[end * w + x] - baseVal) <= FLAT_TOL && (end - y) <= MAX_RUN + 2) {
                        end++
                    }
                    val len = end - y
                    val stepAfter = end < h && abs(luma[end * w + x] - baseVal) >= STEP_THRESH
                    if (stepAfter && end < rows * CELL_H) {
                        vEdge[(end / CELL_H) * cols + cx]++
                    }
                    if (len in MIN_RUN..MAX_RUN && (stepAfter || prevHadStep)) {
                        if (prevRunLen in MIN_RUN..MAX_RUN && abs(len - prevRunLen) <= 1) {
                            val cy0 = (y / CELL_H).coerceIn(0, rows - 1)
                            val cy1 = ((end - 1) / CELL_H).coerceIn(0, rows - 1)
                            vRle[cy0 * cols + cx]++
                            if (cy1 != cy0) vRle[cy1 * cols + cx]++
                        }
                        prevRunLen = len
                        prevHadStep = stepAfter
                    } else {
                        prevRunLen = 0
                        prevHadStep = stepAfter
                    }
                    y = end
                }
            }

            val active = BooleanArray(cols * rows)
            var activeCount = 0
            for (i in active.indices) {
                if (hRle[i] >= 2 && vRle[i] >= 2 && hEdge[i] >= 1 && vEdge[i] >= 1) {
                    active[i] = true
                    activeCount++
                }
            }
            if (activeCount < 2) return null

            val visited = BooleanArray(cols * rows)
            val queue = IntArray(cols * rows)
            var bestSize = 0
            var bestMinX = cols; var bestMaxX = -1
            var bestMinY = rows; var bestMaxY = -1

            for (cy in 0 until rows) {
                for (cx in 0 until cols) {
                    val start = cy * cols + cx
                    if (!active[start] || visited[start]) continue
                    var head = 0
                    var tail = 0
                    queue[tail++] = start
                    visited[start] = true
                    var minX = cx; var maxX = cx
                    var minY = cy; var maxY = cy
                    while (head < tail) {
                        val cur = queue[head++]
                        val x = cur % cols
                        val y = cur / cols
                        if (x < minX) minX = x
                        if (x > maxX) maxX = x
                        if (y < minY) minY = y
                        if (y > maxY) maxY = y
                        for (dy in -1..1) {
                            for (dx in -1..1) {
                                if (dx == 0 && dy == 0) continue
                                val nx = x + dx
                                val ny = y + dy
                                if (nx in 0 until cols && ny in 0 until rows) {
                                    val ni = ny * cols + nx
                                    if (active[ni] && !visited[ni]) {
                                        visited[ni] = true
                                        queue[tail++] = ni
                                    }
                                }
                            }
                        }
                    }
                    if (tail > bestSize) {
                        bestSize = tail
                        bestMinX = minX; bestMaxX = maxX
                        bestMinY = minY; bestMaxY = maxY
                    }
                }
            }
            if (bestSize < 2 || bestMaxX < bestMinX) return null

            val u0 = ((bestMinX - 1).coerceAtLeast(0) * CELL_W).toFloat() / w
            val v0 = ((bestMinY - 1).coerceAtLeast(0) * CELL_H).toFloat() / h
            val u1 = (((bestMaxX + 2) * CELL_W).coerceAtMost(w)).toFloat() / w
            val v1 = (((bestMaxY + 2) * CELL_H).coerceAtMost(h)).toFloat() / h
            return floatArrayOf(u0, v0, u1, v1)
        }

        private fun copyFragmentShader(externalOes: Boolean): String {
            val ext = if (externalOes) "#extension GL_OES_EGL_image_external : require\n" else ""
            val sampler = if (externalOes) "uniform samplerExternalOES uSrc;" else "uniform sampler2D uSrc;"
            return """
                $ext
                precision mediump float;
                varying vec2 vTex;
                $sampler
                void main() {
                    gl_FragColor = vec4(texture2D(uSrc, vTex).rgb, 1.0);
                }
            """.trimIndent()
        }
    }
}
