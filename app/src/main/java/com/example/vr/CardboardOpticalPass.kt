package com.example.vr

import android.opengl.GLES20
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.ShortBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Google Cardboard 光学网格与双目畸变纯数学建模（无 Android/GL 依赖，可直接单测）。
 *
 * 相比旧版「4 顶点 Quad + 片元着色器粗略纹理坐标扭曲」：
 * 1. 使用标准 40×40（3200 三角形/眼）光学畸变网格，在等物理纵横比空间计算 Brown-Conrady
 *    径向畸变（消除非正方形单眼视口导致的椭圆畸变）；
 * 2. 校准对齐 Google Cardboard v1 / v2 / 通用 VR 盒子的实测 (k1, k2) 透镜系数；
 * 3. 左/右眼根据物理瞳距偏移独立计算光轴中心，保证双眼光心与透镜中心对齐；
 * 4. 逐顶点输出透镜边缘光学暗角（Vignette）并与越界裁切配合，彻底消除边缘拉伸伪影。
 */
object CardboardOptics {
    const val GRID_SIZE = 40
    const val FLOATS_PER_VERTEX = 5 // xNdc, yNdc, uEye, vEye, vignette

    data class DistortionCoeffs(val k1: Float, val k2: Float)

    /**
     * 将 UI 曲率参数映射为校准后的 Brown-Conrady 透镜畸变系数 `(k1, k2)`：
     * - `0.22f` → 通用 VR Box `(0.22, 0.12)`
     * - `0.35f` → Google Cardboard v2 `(0.34, 0.55)`
     * - `0.45f` → Google Cardboard v1 `(0.441, 0.156)`
     */
    fun distortionCoefficients(curvature: Float): DistortionCoeffs {
        val c = curvature.coerceIn(0f, 1f)
        return when {
            c <= 0.22f -> {
                val t = if (0.22f > 0f) c / 0.22f else 0f
                DistortionCoeffs(
                    k1 = 0.22f * t,
                    k2 = 0.12f * t,
                )
            }
            c <= 0.35f -> {
                val t = (c - 0.22f) / (0.35f - 0.22f)
                DistortionCoeffs(
                    k1 = 0.22f + (0.34f - 0.22f) * t,
                    k2 = 0.12f + (0.55f - 0.12f) * t,
                )
            }
            c <= 0.45f -> {
                val t = (c - 0.35f) / (0.45f - 0.35f)
                DistortionCoeffs(
                    k1 = 0.34f + (0.441f - 0.34f) * t,
                    k2 = 0.55f + (0.156f - 0.55f) * t,
                )
            }
            else -> {
                val extra = c - 0.45f
                DistortionCoeffs(
                    k1 = (0.441f + extra * 0.75f).coerceAtMost(0.90f),
                    k2 = (0.156f + extra * 0.45f).coerceAtMost(0.60f),
                )
            }
        }
    }

    /**
     * 生成单眼光学畸变网格顶点数组，每顶点 5 个 float：`(xNdc, yNdc, uEye, vEye, vignette)`。
     *
     * @param isLeftEye true = 左眼视口，false = 右眼视口
     * @param eyeWidth 单眼视口宽度（像素）
     * @param eyeHeight 单眼视口高度（像素）
     * @param curvature 镜片曲率档位（0..1）
     * @param ipdOffsetRatio 瞳距偏移比例（-0.1..0.1）
     */
    fun buildEyeMeshVertices(
        isLeftEye: Boolean,
        eyeWidth: Int,
        eyeHeight: Int,
        curvature: Float,
        ipdOffsetRatio: Float,
        gridSize: Int = GRID_SIZE,
    ): FloatArray {
        val cols = gridSize + 1
        val rows = gridSize + 1
        val out = FloatArray(cols * rows * FLOATS_PER_VERTEX)

        val safeW = max(1, eyeWidth).toFloat()
        val safeH = max(1, eyeHeight).toFloat()
        val eyeAspect = safeW / safeH
        val (k1, k2) = distortionCoefficients(curvature)

        // 瞳距变宽（正值）时左镜片光心左移(-)、右镜片光心右移(+)；变窄时向鼻梁中心靠拢
        val ipdShiftNdc = (ipdOffsetRatio * 0.65f).coerceIn(-0.15f, 0.15f)
        val centerX = if (isLeftEye) -ipdShiftNdc else ipdShiftNdc
        val centerY = 0f

        var ptr = 0
        for (row in 0 until rows) {
            val yFrac = row.toFloat() / gridSize.toFloat()
            val yNdc = -1.0f + 2.0f * yFrac
            val dy = yNdc - centerY

            for (col in 0 until cols) {
                val xFrac = col.toFloat() / gridSize.toFloat()
                val xNdc = -1.0f + 2.0f * xFrac
                val dx = (xNdc - centerX) * eyeAspect

                val r2 = dx * dx + dy * dy
                val distFactor = 1.0f + k1 * r2 + k2 * r2 * r2
                val ux = (dx * distFactor) / eyeAspect
                val uy = dy * distFactor

                val uEye = 0.5f + ux * 0.5f
                val vEye = 0.5f + uy * 0.5f

                // 光学暗角：结合物理镜片径向半径与 [0,1] 视场边界做平滑衰减
                val edgeDist = min(
                    min(uEye, 1.0f - uEye),
                    min(vEye, 1.0f - vEye)
                )
                val edgeVignette = smoothstep(0.0f, 0.045f, edgeDist)
                val maxPhysicalR = sqrt(eyeAspect * eyeAspect + 1.0f)
                val radialNorm = sqrt(r2) / maxPhysicalR
                val lensVignette = 1.0f - smoothstep(0.78f, 1.02f, radialNorm) * 0.35f
                val vignette = (edgeVignette * lensVignette).coerceIn(0f, 1f)

                out[ptr++] = xNdc
                out[ptr++] = yNdc
                out[ptr++] = uEye
                out[ptr++] = vEye
                out[ptr++] = vignette
            }
        }
        return out
    }

    fun buildGridIndices(gridSize: Int = GRID_SIZE): ShortArray {
        val out = ShortArray(gridSize * gridSize * 6)
        val stride = gridSize + 1
        var ptr = 0
        for (row in 0 until gridSize) {
            for (col in 0 until gridSize) {
                val i0 = (row * stride + col).toShort()
                val i1 = (i0 + 1).toShort()
                val i2 = ((row + 1) * stride + col).toShort()
                val i3 = (i2 + 1).toShort()
                out[ptr++] = i0
                out[ptr++] = i2
                out[ptr++] = i1
                out[ptr++] = i1
                out[ptr++] = i2
                out[ptr++] = i3
            }
        }
        return out
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge1 <= edge0) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}

/**
 * Cardboard 双目光学网格后处理通道：
 * 将无畸变的双目离屏 FBO 纹理通过左右眼各自校准的 40×40 光学网格绘制到屏幕，
 * 附带轻量红蓝径向色差补偿、抗锯齿越界黑边裁切与镜片暗角。
 */
internal class CardboardOpticalPass {
    companion object {
        private const val TAG = "CardboardOpticalPass"
    }

    private var fboPool = GLFrameBufferPool()
    var fboId = 0
        private set
    var fboTexId = 0
        private set
    private var fboW = 0
    private var fboH = 0

    private var programId = 0
    private var aPosLoc = -1
    private var aEyeUvLoc = -1
    private var aVignetteLoc = -1
    private var uTexLoc = -1
    private var uEyeHalfOffsetLoc = -1
    private var uChromaticAberrationLoc = -1

    private var leftVertexBuf: FloatBuffer? = null
    private var rightVertexBuf: FloatBuffer? = null
    private var indexBuf: ShortBuffer? = null
    private var indexCount = 0

    private var cachedEyeW = -1
    private var cachedEyeH = -1
    private var cachedCurvature = Float.NaN
    private var cachedIpd = Float.NaN

    fun onSurfaceCreatedReset() {
        fboPool = GLFrameBufferPool()
        fboId = 0
        fboTexId = 0
        fboW = 0
        fboH = 0
        programId = 0
        aPosLoc = -1
        aEyeUvLoc = -1
        aVignetteLoc = -1
        uTexLoc = -1
        uEyeHalfOffsetLoc = -1
        uChromaticAberrationLoc = -1
    }

    fun ensureFbo(width: Int, height: Int): Int {
        val w = width.coerceAtLeast(2)
        val h = height.coerceAtLeast(2)
        if (fboId != 0 && fboTexId != 0 && fboW == w && fboH == h) {
            return fboId
        }
        val target = fboPool.acquire("cardboard_eye", w, h)
        fboTexId = target.texId
        fboId = target.fboId
        fboW = target.width
        fboH = target.height
        return fboId
    }

    fun release() {
        fboPool.releaseAll()
        fboTexId = 0
        fboId = 0
        fboW = 0
        fboH = 0
        if (programId != 0) {
            GLES20.glDeleteProgram(programId)
            programId = 0
        }
    }

    private fun ensureProgram(): Boolean {
        if (programId != 0) return true
        val vs = """
            attribute vec2 aPos;
            attribute vec2 aEyeUv;
            attribute float aVignette;
            varying vec2 vEyeUv;
            varying float vVignette;
            void main() {
                gl_Position = vec4(aPos, 0.0, 1.0);
                vEyeUv = aEyeUv;
                vVignette = aVignette;
            }
        """.trimIndent()
        val fs = """
            precision highp float;
            varying vec2 vEyeUv;
            varying float vVignette;
            uniform sampler2D uTex;
            uniform float uEyeHalfOffset;
            uniform float uChromaticAberration;

            vec2 toStereoTex(vec2 eyeUv) {
                return vec2(uEyeHalfOffset + eyeUv.x * 0.5, eyeUv.y);
            }

            void main() {
                // 越界软裁切：彻底消除边缘纹理拉伸伪影
                float edgeMask =
                    smoothstep(0.0, 0.006, vEyeUv.x) *
                    smoothstep(0.0, 0.006, 1.0 - vEyeUv.x) *
                    smoothstep(0.0, 0.006, vEyeUv.y) *
                    smoothstep(0.0, 0.006, 1.0 - vEyeUv.y);
                if (edgeMask <= 0.001 || vVignette <= 0.001) {
                    gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                    return;
                }

                vec2 centered = vEyeUv - vec2(0.5);
                float r2 = dot(centered, centered);
                float ca = uChromaticAberration * r2;
                vec2 uvR = clamp(vec2(0.5) + centered * (1.0 - ca), vec2(0.0), vec2(1.0));
                vec2 uvG = clamp(vEyeUv, vec2(0.0), vec2(1.0));
                vec2 uvB = clamp(vec2(0.5) + centered * (1.0 + ca * 1.25), vec2(0.0), vec2(1.0));

                float r = texture2D(uTex, toStereoTex(uvR)).r;
                float g = texture2D(uTex, toStereoTex(uvG)).g;
                float b = texture2D(uTex, toStereoTex(uvB)).b;
                vec3 rgb = vec3(r, g, b) * (edgeMask * vVignette);
                gl_FragColor = vec4(rgb, 1.0);
            }
        """.trimIndent()

        val vsId = compileShader(GLES20.GL_VERTEX_SHADER, vs)
        val fsId = compileShader(GLES20.GL_FRAGMENT_SHADER, fs)
        if (vsId == 0 || fsId == 0) return false
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vsId)
        GLES20.glAttachShader(prog, fsId)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vsId)
        GLES20.glDeleteShader(fsId)

        val linkStatus = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, linkStatus, 0)
        if (linkStatus[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(prog)}")
            GLES20.glDeleteProgram(prog)
            return false
        }
        programId = prog
        aPosLoc = GLES20.glGetAttribLocation(prog, "aPos")
        aEyeUvLoc = GLES20.glGetAttribLocation(prog, "aEyeUv")
        aVignetteLoc = GLES20.glGetAttribLocation(prog, "aVignette")
        uTexLoc = GLES20.glGetUniformLocation(prog, "uTex")
        uEyeHalfOffsetLoc = GLES20.glGetUniformLocation(prog, "uEyeHalfOffset")
        uChromaticAberrationLoc = GLES20.glGetUniformLocation(prog, "uChromaticAberration")
        return true
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        if (shader == 0) return 0
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        val status = IntArray(1)
        GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Shader compile error: ${GLES20.glGetShaderInfoLog(shader)}")
            GLES20.glDeleteShader(shader)
            return 0
        }
        return shader
    }

    private fun ensureMeshBuffers(eyeWidth: Int, eyeHeight: Int, curvature: Float, ipdOffsetRatio: Float) {
        if (indexBuf == null) {
            val indices = CardboardOptics.buildGridIndices()
            indexCount = indices.size
            indexBuf = ByteBuffer.allocateDirect(indices.size * 2)
                .order(ByteOrder.nativeOrder())
                .asShortBuffer()
                .apply {
                    put(indices)
                    position(0)
                }
        }
        if (cachedEyeW == eyeWidth &&
            cachedEyeH == eyeHeight &&
            cachedCurvature == curvature &&
            cachedIpd == ipdOffsetRatio &&
            leftVertexBuf != null &&
            rightVertexBuf != null
        ) {
            return
        }
        val leftVerts = CardboardOptics.buildEyeMeshVertices(
            isLeftEye = true,
            eyeWidth = eyeWidth,
            eyeHeight = eyeHeight,
            curvature = curvature,
            ipdOffsetRatio = ipdOffsetRatio,
        )
        val rightVerts = CardboardOptics.buildEyeMeshVertices(
            isLeftEye = false,
            eyeWidth = eyeWidth,
            eyeHeight = eyeHeight,
            curvature = curvature,
            ipdOffsetRatio = ipdOffsetRatio,
        )
        leftVertexBuf = fillFloatBuffer(leftVertexBuf, leftVerts)
        rightVertexBuf = fillFloatBuffer(rightVertexBuf, rightVerts)
        cachedEyeW = eyeWidth
        cachedEyeH = eyeHeight
        cachedCurvature = curvature
        cachedIpd = ipdOffsetRatio
    }

    private fun fillFloatBuffer(existing: FloatBuffer?, data: FloatArray): FloatBuffer {
        val buf = if (existing != null && existing.capacity() == data.size) {
            existing
        } else {
            ByteBuffer.allocateDirect(data.size * 4)
                .order(ByteOrder.nativeOrder())
                .asFloatBuffer()
        }
        buf.position(0)
        buf.put(data)
        buf.position(0)
        return buf
    }

    fun drawEyes(
        srcTex: Int,
        displayWidth: Int,
        displayHeight: Int,
        curvature: Float,
        ipdOffsetRatio: Float,
    ) {
        if (srcTex == 0 || displayWidth <= 1 || displayHeight <= 1) return
        if (!ensureProgram()) return

        val halfWidth = displayWidth / 2
        ensureMeshBuffers(halfWidth, displayHeight, curvature, ipdOffsetRatio)
        val idxBuf = indexBuf ?: return
        val leftBuf = leftVertexBuf ?: return
        val rightBuf = rightVertexBuf ?: return

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, displayWidth, displayHeight)
        GLES20.glClearColor(0f, 0f, 0f, 1f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        GLES20.glUseProgram(programId)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, srcTex)
        GLES20.glUniform1i(uTexLoc, 0)
        // 轻量径向色差补偿，随曲率缩放（0..0.020）
        GLES20.glUniform1f(uChromaticAberrationLoc, (curvature * 0.028f).coerceIn(0f, 0.025f))

        GLES20.glEnable(GLES20.GL_SCISSOR_TEST)

        // Left Eye
        GLES20.glScissor(0, 0, halfWidth, displayHeight)
        GLES20.glViewport(0, 0, halfWidth, displayHeight)
        GLES20.glUniform1f(uEyeHalfOffsetLoc, 0.0f)
        drawEyeMesh(leftBuf, idxBuf)

        // Right Eye
        GLES20.glScissor(halfWidth, 0, displayWidth - halfWidth, displayHeight)
        GLES20.glViewport(halfWidth, 0, displayWidth - halfWidth, displayHeight)
        GLES20.glUniform1f(uEyeHalfOffsetLoc, 0.5f)
        drawEyeMesh(rightBuf, idxBuf)

        GLES20.glDisable(GLES20.GL_SCISSOR_TEST)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, 0)
    }

    private fun drawEyeMesh(vBuf: FloatBuffer, idxBuf: ShortBuffer) {
        val strideBytes = CardboardOptics.FLOATS_PER_VERTEX * 4
        vBuf.position(0)
        GLES20.glEnableVertexAttribArray(aPosLoc)
        GLES20.glVertexAttribPointer(aPosLoc, 2, GLES20.GL_FLOAT, false, strideBytes, vBuf)

        vBuf.position(2)
        GLES20.glEnableVertexAttribArray(aEyeUvLoc)
        GLES20.glVertexAttribPointer(aEyeUvLoc, 2, GLES20.GL_FLOAT, false, strideBytes, vBuf)

        vBuf.position(4)
        GLES20.glEnableVertexAttribArray(aVignetteLoc)
        GLES20.glVertexAttribPointer(aVignetteLoc, 1, GLES20.GL_FLOAT, false, strideBytes, vBuf)

        idxBuf.position(0)
        GLES20.glDrawElements(GLES20.GL_TRIANGLES, indexCount, GLES20.GL_UNSIGNED_SHORT, idxBuf)

        GLES20.glDisableVertexAttribArray(aPosLoc)
        GLES20.glDisableVertexAttribArray(aEyeUvLoc)
        GLES20.glDisableVertexAttribArray(aVignetteLoc)
    }
}
