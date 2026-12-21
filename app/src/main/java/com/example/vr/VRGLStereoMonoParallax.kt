package com.example.vr

import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.Matrix
import android.util.Log
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * VR180 双目 → 单目主观视角 + 3D 视差 GL 管线控制器（高精度版）。
 *
 * 设计要点：
 * 1. 全程不分配 8K 离屏 FBO，主渲染直接从 `samplerExternalOES` 采样并应用 `uSTMatrix`；
 * 2. 支持三档精度（`STANDARD` 256/32x32、`HIGH` 默认 512/128x128、`ULTRA` 640/160x160）；
 * 3. `STEREO_ME_FS` 消费上一帧平滑视差 `uPrevMv` 作为时域先验，并做混合代价与抛物线亚像素拟合；
 * 4. `STEREO_EMA_FS` 接入对应眼引导纹理 `uGuideTex` 执行边缘保持联合双边滤波；
 * 5. 4 相位拆分均摊到连续帧（默认 15Hz），并在持续 <55fps / <48fps 时自动降频或平滑回落。
 */
internal class VRGLStereoMonoParallax(
    private val quadBuf: FloatBuffer,
) {
    companion object {
        private const val TAG = "VRGLStereoMono"
        private const val THROTTLE_WINDOW_NS = 2_000_000_000L
    }

    private var fboPool = GLFrameBufferPool()

    private var pDownsample = 0
    private var dPosLoc = -1; private var dTexLoc = -1
    private var dSbsLoc = -1; private var dStMatLoc = -1
    private var dEyeOffsetLoc = -1; private var dHalfTexelLoc = -1

    private var pMe = 0
    private var mePosLoc = -1; private var meTexLoc = -1
    private var mePrevLoc = -1; private var meCurrLoc = -1
    private var mePrevMvLoc = -1; private var meUsePrevLoc = -1; private var meSweepPhaseLoc = -1
    private var meTexelLoc = -1; private var meFieldTexelLoc = -1; private var meMaxDispLoc = -1
    private var meBlockLoc = -1; private var meSadLoc = -1

    private var pEma = 0
    private var emaPosLoc = -1; private var emaTexLoc = -1
    private var emaPrevLoc = -1; private var emaCurrLoc = -1
    private var emaGuideLoc = -1
    private var emaFieldTexelLoc = -1; private var emaAlphaLoc = -1

    private var pRender = 0
    private var rPosLoc = -1; private var rTexLoc = -1
    private var rMvpLoc = -1; private var rSbsLoc = -1; private var rStMatLoc = -1
    private var rMvLrLoc = -1; private var rMvRlLoc = -1
    private var rLutTexLoc = -1; private var rLutMixLoc = -1
    private var rRectLoc = -1; private var rInvRotLoc = -1; private var rTanFovLoc = -1
    private var rWorkTexelLoc = -1; private var rFieldTexelLoc = -1; private var rMaxDispLoc = -1
    private var rEyeShiftLoc = -1; private var rScaleLoc = -1
    private var rGainLoc = -1; private var rDebugLoc = -1
    private var rOccLoc = -1; private var rSwapLoc = -1; private var rMirrorLoc = -1
    private val invRotMat3 = FloatArray(9)

    private var pRenderRect = 0
    private var rrPosLoc = -1; private var rrTexLoc = -1
    private var rrSbsLoc = -1; private var rrStMatLoc = -1
    private var rrMvLrLoc = -1; private var rrMvRlLoc = -1
    private var rrLutTexLoc = -1; private var rrLutMixLoc = -1
    private var rrRectLoc = -1; private var rrInvRotLoc = -1; private var rrTanFovLoc = -1
    private var rrWorkTexelLoc = -1; private var rrFieldTexelLoc = -1; private var rrMaxDispLoc = -1
    private var rrEyeShiftLoc = -1; private var rrScaleLoc = -1
    private var rrGainLoc = -1; private var rrDebugLoc = -1
    private var rrOccLoc = -1; private var rrSwapLoc = -1; private var rrMirrorLoc = -1

    // Step 1: 全场景真 3D 网格 + Orbit 轨道相机（Mimic 模式，支持 Step 2 外部深度直插）
    private var pMesh3D = 0
    private var m3UvLoc = -1; private var m3MvpLoc = -1
    private var m3DepthLoc = -1; private var m3FieldTexelLoc = -1
    private var m3DecodeModeLoc = -1; private var m3DepthStrengthLoc = -1
    private var m3ZNearLoc = -1; private var m3ZFarLoc = -1
    private var m3FovSpanXLoc = -1; private var m3FovSpanYLoc = -1
    private var m3SbsLoc = -1; private var m3StMatLoc = -1
    private var m3LutTexLoc = -1; private var m3LutMixLoc = -1
    private var m3SwapLoc = -1; private var m3UseRightLoc = -1
    private var m3DebugLoc = -1; private var m3MirrorLoc = -1

    private var meshUvBuf: FloatBuffer? = null
    private var meshVertexCount = 0
    private val orbitViewMat = FloatArray(16)
    private val orbitProjMat = FloatArray(16)
    private val orbitMvpMat = FloatArray(16)
    private var curOrbitYaw = 0f
    private var curOrbitPitch = 0f
    private var curOrbitDist = 2.2f
    private var curOrbitFov = 62f

    private var pingIdx = 0
    private var needsFullReset = true
    private var lastWorkSize = -1
    private var lastFieldSize = -1
    private var lastSwapEyes = false
    private var phase = 0
    private var sweepPhase = 0
    private var frameCounter = 0L
    private var logCounter = 0L

    private var low55StartNs = 0L
    private var low48StartNs = 0L
    private var effectiveInterval = StereoMonoParallaxConfig.DEFAULT_UPDATE_INTERVAL_FRAMES
    private var disparityFrozen = false
    private var smoothedScale = 1.0f

    fun invalidateHistory() {
        needsFullReset = true
        phase = 0
    }

    fun onSurfaceCreatedReset() {
        fboPool = GLFrameBufferPool()
        pDownsample = 0
        pMe = 0
        pEma = 0
        pRender = 0
        pRenderRect = 0
        pMesh3D = 0
        lastWorkSize = -1
        lastFieldSize = -1
        invalidateHistory()
    }

    fun release() {
        fboPool.releaseAll()
        if (pDownsample != 0) { GLES20.glDeleteProgram(pDownsample); pDownsample = 0 }
        if (pMe != 0) { GLES20.glDeleteProgram(pMe); pMe = 0 }
        if (pEma != 0) { GLES20.glDeleteProgram(pEma); pEma = 0 }
        if (pRender != 0) { GLES20.glDeleteProgram(pRender); pRender = 0 }
        if (pRenderRect != 0) { GLES20.glDeleteProgram(pRenderRect); pRenderRect = 0 }
        if (pMesh3D != 0) { GLES20.glDeleteProgram(pMesh3D); pMesh3D = 0 }
        lastWorkSize = -1
        lastFieldSize = -1
        invalidateHistory()
    }

    private fun ensurePrograms(): Boolean {
        if (pDownsample != 0 && pMe != 0 && pEma != 0 && pRender != 0 && pRenderRect != 0 && pMesh3D != 0) return true
        if (pDownsample == 0) {
            pDownsample = linkProgram(VideoEnhanceShaders.ENHANCE_VS, StereoMonoParallaxShaders.DOWNSAMPLE_EYE_FS)
            if (pDownsample == 0) return false
            dPosLoc = GLES20.glGetAttribLocation(pDownsample, "aPos")
            dTexLoc = GLES20.glGetAttribLocation(pDownsample, "aTex")
            dSbsLoc = GLES20.glGetUniformLocation(pDownsample, "uSbs")
            dStMatLoc = GLES20.glGetUniformLocation(pDownsample, "uSTMatrix")
            dEyeOffsetLoc = GLES20.glGetUniformLocation(pDownsample, "uEyeOffsetX")
            dHalfTexelLoc = GLES20.glGetUniformLocation(pDownsample, "uHalfTexel")
        }
        if (pMe == 0) {
            pMe = linkProgram(VideoEnhanceShaders.ENHANCE_VS, StereoMonoParallaxShaders.STEREO_ME_FS)
            if (pMe == 0) return false
            mePosLoc = GLES20.glGetAttribLocation(pMe, "aPos")
            meTexLoc = GLES20.glGetAttribLocation(pMe, "aTex")
            mePrevLoc = GLES20.glGetUniformLocation(pMe, "uTexPrev")
            meCurrLoc = GLES20.glGetUniformLocation(pMe, "uTexCurr")
            mePrevMvLoc = GLES20.glGetUniformLocation(pMe, "uPrevMv")
            meUsePrevLoc = GLES20.glGetUniformLocation(pMe, "uUsePrev")
            meSweepPhaseLoc = GLES20.glGetUniformLocation(pMe, "uSweepPhase")
            meTexelLoc = GLES20.glGetUniformLocation(pMe, "uTexelSize")
            meFieldTexelLoc = GLES20.glGetUniformLocation(pMe, "uFieldTexel")
            meMaxDispLoc = GLES20.glGetUniformLocation(pMe, "uMaxDispX")
            meBlockLoc = GLES20.glGetUniformLocation(pMe, "uBlockSize")
            meSadLoc = GLES20.glGetUniformLocation(pMe, "uSadThreshold")
        }
        if (pEma == 0) {
            pEma = linkProgram(VideoEnhanceShaders.ENHANCE_VS, StereoMonoParallaxShaders.STEREO_EMA_FS)
            if (pEma == 0) return false
            emaPosLoc = GLES20.glGetAttribLocation(pEma, "aPos")
            emaTexLoc = GLES20.glGetAttribLocation(pEma, "aTex")
            emaPrevLoc = GLES20.glGetUniformLocation(pEma, "uPrevMv")
            emaCurrLoc = GLES20.glGetUniformLocation(pEma, "uCurrMv")
            emaGuideLoc = GLES20.glGetUniformLocation(pEma, "uGuideTex")
            emaFieldTexelLoc = GLES20.glGetUniformLocation(pEma, "uFieldTexel")
            emaAlphaLoc = GLES20.glGetUniformLocation(pEma, "uAlpha")
        }
        if (pRender == 0) {
            pRender = linkProgram(
                StereoMonoParallaxShaders.STEREO_MONO_OES_VS,
                StereoMonoParallaxShaders.STEREO_MONO_OES_FS,
            )
            if (pRender == 0) return false
            rPosLoc = GLES20.glGetAttribLocation(pRender, "aPosition")
            rTexLoc = GLES20.glGetAttribLocation(pRender, "aTexCoord")
            rMvpLoc = GLES20.glGetUniformLocation(pRender, "uMVPMatrix")
            rSbsLoc = GLES20.glGetUniformLocation(pRender, "uSbs")
            rStMatLoc = GLES20.glGetUniformLocation(pRender, "uSTMatrix")
            rMvLrLoc = GLES20.glGetUniformLocation(pRender, "uTexMvLR")
            rMvRlLoc = GLES20.glGetUniformLocation(pRender, "uTexMvRL")
            rLutTexLoc = GLES20.glGetUniformLocation(pRender, "uLutTexture")
            rLutMixLoc = GLES20.glGetUniformLocation(pRender, "uLutMix")
            rRectLoc = GLES20.glGetUniformLocation(pRender, "uRectilinear")
            rInvRotLoc = GLES20.glGetUniformLocation(pRender, "uInvRotMat")
            rTanFovLoc = GLES20.glGetUniformLocation(pRender, "uTanHalfFov")
            rWorkTexelLoc = GLES20.glGetUniformLocation(pRender, "uWorkTexel")
            rFieldTexelLoc = GLES20.glGetUniformLocation(pRender, "uFieldTexel")
            rMaxDispLoc = GLES20.glGetUniformLocation(pRender, "uMaxDispX")
            rEyeShiftLoc = GLES20.glGetUniformLocation(pRender, "uEyeShift")
            rScaleLoc = GLES20.glGetUniformLocation(pRender, "uParallaxScale")
            rGainLoc = GLES20.glGetUniformLocation(pRender, "uParallaxGain")
            rDebugLoc = GLES20.glGetUniformLocation(pRender, "uDebugView")
            rOccLoc = GLES20.glGetUniformLocation(pRender, "uOcclusionThresh")
            rSwapLoc = GLES20.glGetUniformLocation(pRender, "uSwapEyes")
            rMirrorLoc = GLES20.glGetUniformLocation(pRender, "uIsMirrored")
        }
        if (pRenderRect == 0) {
            pRenderRect = linkProgram(
                VideoEnhanceShaders.ENHANCE_VS,
                StereoMonoParallaxShaders.STEREO_MONO_OES_FS,
            )
            if (pRenderRect == 0) return false
            rrPosLoc = GLES20.glGetAttribLocation(pRenderRect, "aPos")
            rrTexLoc = GLES20.glGetAttribLocation(pRenderRect, "aTex")
            rrSbsLoc = GLES20.glGetUniformLocation(pRenderRect, "uSbs")
            rrStMatLoc = GLES20.glGetUniformLocation(pRenderRect, "uSTMatrix")
            rrMvLrLoc = GLES20.glGetUniformLocation(pRenderRect, "uTexMvLR")
            rrMvRlLoc = GLES20.glGetUniformLocation(pRenderRect, "uTexMvRL")
            rrLutTexLoc = GLES20.glGetUniformLocation(pRenderRect, "uLutTexture")
            rrLutMixLoc = GLES20.glGetUniformLocation(pRenderRect, "uLutMix")
            rrRectLoc = GLES20.glGetUniformLocation(pRenderRect, "uRectilinear")
            rrInvRotLoc = GLES20.glGetUniformLocation(pRenderRect, "uInvRotMat")
            rrTanFovLoc = GLES20.glGetUniformLocation(pRenderRect, "uTanHalfFov")
            rrWorkTexelLoc = GLES20.glGetUniformLocation(pRenderRect, "uWorkTexel")
            rrFieldTexelLoc = GLES20.glGetUniformLocation(pRenderRect, "uFieldTexel")
            rrMaxDispLoc = GLES20.glGetUniformLocation(pRenderRect, "uMaxDispX")
            rrEyeShiftLoc = GLES20.glGetUniformLocation(pRenderRect, "uEyeShift")
            rrScaleLoc = GLES20.glGetUniformLocation(pRenderRect, "uParallaxScale")
            rrGainLoc = GLES20.glGetUniformLocation(pRenderRect, "uParallaxGain")
            rrDebugLoc = GLES20.glGetUniformLocation(pRenderRect, "uDebugView")
            rrOccLoc = GLES20.glGetUniformLocation(pRenderRect, "uOcclusionThresh")
            rrSwapLoc = GLES20.glGetUniformLocation(pRenderRect, "uSwapEyes")
            rrMirrorLoc = GLES20.glGetUniformLocation(pRenderRect, "uIsMirrored")
        }
        if (pMesh3D == 0) {
            pMesh3D = linkProgram(
                StereoMonoParallaxShaders.SCENE_3D_MESH_VS,
                StereoMonoParallaxShaders.SCENE_3D_MESH_FS,
            )
            if (pMesh3D == 0) return false
            m3UvLoc = GLES20.glGetAttribLocation(pMesh3D, "aGridUv")
            m3MvpLoc = GLES20.glGetUniformLocation(pMesh3D, "uMVPMatrix")
            m3DepthLoc = GLES20.glGetUniformLocation(pMesh3D, "uDepthTex")
            m3FieldTexelLoc = GLES20.glGetUniformLocation(pMesh3D, "uFieldTexel")
            m3DecodeModeLoc = GLES20.glGetUniformLocation(pMesh3D, "uDepthDecodeMode")
            m3DepthStrengthLoc = GLES20.glGetUniformLocation(pMesh3D, "uDepthStrength")
            m3ZNearLoc = GLES20.glGetUniformLocation(pMesh3D, "uZNear")
            m3ZFarLoc = GLES20.glGetUniformLocation(pMesh3D, "uZFar")
            m3FovSpanXLoc = GLES20.glGetUniformLocation(pMesh3D, "uFovSpanX")
            m3FovSpanYLoc = GLES20.glGetUniformLocation(pMesh3D, "uFovSpanY")
            m3SbsLoc = GLES20.glGetUniformLocation(pMesh3D, "uSbs")
            m3StMatLoc = GLES20.glGetUniformLocation(pMesh3D, "uSTMatrix")
            m3LutTexLoc = GLES20.glGetUniformLocation(pMesh3D, "uLutTexture")
            m3LutMixLoc = GLES20.glGetUniformLocation(pMesh3D, "uLutMix")
            m3SwapLoc = GLES20.glGetUniformLocation(pMesh3D, "uSwapEyes")
            m3UseRightLoc = GLES20.glGetUniformLocation(pMesh3D, "uUseRightEye")
            m3DebugLoc = GLES20.glGetUniformLocation(pMesh3D, "uDebugView")
            m3MirrorLoc = GLES20.glGetUniformLocation(pMesh3D, "uIsMirrored")
            ensureMeshBuffer()
        }
        return true
    }

    private fun ensureMeshBuffer(cols: Int = 96, rows: Int = 72) {
        if (meshUvBuf != null && meshVertexCount > 0) return
        val totalVerts = cols * rows * 6
        val bb = ByteBuffer.allocateDirect(totalVerts * 2 * 4).order(ByteOrder.nativeOrder())
        val fb = bb.asFloatBuffer()
        for (r in 0 until rows) {
            val v0 = r.toFloat() / rows.toFloat()
            val v1 = (r + 1).toFloat() / rows.toFloat()
            for (c in 0 until cols) {
                val u0 = c.toFloat() / cols.toFloat()
                val u1 = (c + 1).toFloat() / cols.toFloat()
                fb.put(u0); fb.put(v0)
                fb.put(u0); fb.put(v1)
                fb.put(u1); fb.put(v0)
                fb.put(u1); fb.put(v0)
                fb.put(u0); fb.put(v1)
                fb.put(u1); fb.put(v1)
            }
        }
        fb.position(0)
        meshUvBuf = fb
        meshVertexCount = totalVerts
    }

    private fun linkProgram(vs: String, fs: String): Int {
        val vsId = compileShader(GLES20.GL_VERTEX_SHADER, vs)
        val fsId = compileShader(GLES20.GL_FRAGMENT_SHADER, fs)
        if (vsId == 0 || fsId == 0) return 0
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vsId)
        GLES20.glAttachShader(prog, fsId)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vsId)
        GLES20.glDeleteShader(fsId)
        val status = IntArray(1)
        GLES20.glGetProgramiv(prog, GLES20.GL_LINK_STATUS, status, 0)
        if (status[0] == 0) {
            Log.e(TAG, "Program link failed: ${GLES20.glGetProgramInfoLog(prog)}")
            GLES20.glDeleteProgram(prog)
            return 0
        }
        return prog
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

    private fun updateThermalThrottle(config: StereoMonoParallaxConfig) {
        val snap = RenderStats.snapshot
        if (!snap.hasData || snap.fps <= 0) return
        val now = System.nanoTime()

        if (snap.fps < 48) {
            if (low48StartNs == 0L) low48StartNs = now
            if (now - low48StartNs >= THROTTLE_WINDOW_NS) {
                disparityFrozen = true
            }
        } else {
            low48StartNs = 0L
            if (snap.fps >= 52) disparityFrozen = false
        }

        if (snap.fps < 55) {
            if (low55StartNs == 0L) low55StartNs = now
            if (now - low55StartNs >= THROTTLE_WINDOW_NS) {
                effectiveInterval = StereoMonoParallaxConfig.THROTTLED_UPDATE_INTERVAL_FRAMES
            }
        } else {
            low55StartNs = 0L
            if (snap.fps >= 57) {
                effectiveInterval = config.updateIntervalFrames.coerceAtLeast(4)
            }
        }
    }

    /**
     * 按精度档位分配工作与视差场 FBO，分 4 相位更新视差并直采 OES 渲染 VR180 半球。
     */
    fun updateDisparityAndDraw(
        config: StereoMonoParallaxConfig,
        videoTexId: Int,
        stMatrix: FloatArray,
        spherePosBuf: FloatBuffer,
        sphereTexBuf: FloatBuffer,
        sphereVertexCount: Int,
        mvpMatrix: FloatArray,
        displayWidth: Int,
        displayHeight: Int,
        eyeShift: Float,
        swapEyes: Boolean,
        isMirrored: Boolean,
        lutTextureId: Int = -1,
        placeholderTextureId: Int = 0,
        lutMix: Float = 0f,
        mvMatrix: FloatArray? = null,
        fovDeg: Float = 75f,
        rectilinear: Boolean = true,
        externalDepthProvider: StereoMonoDepthProvider? = null,
    ) {
        if (videoTexId <= 0 || displayWidth <= 0 || displayHeight <= 0) return
        if (!ensurePrograms()) return

        val workSize = config.workSize.coerceIn(128, 2048)
        val fieldSize = (workSize / config.blockSize.coerceAtLeast(2)).coerceAtLeast(16)
        if (workSize != lastWorkSize || fieldSize != lastFieldSize || swapEyes != lastSwapEyes) {
            lastWorkSize = workSize
            lastFieldSize = fieldSize
            lastSwapEyes = swapEyes
            invalidateHistory()
        }

        val workL = fboPool.acquire("sm_work_l", workSize, workSize)
        val workR = fboPool.acquire("sm_work_r", workSize, workSize)
        val mvLrRaw = fboPool.acquire("sm_mv_lr_raw", fieldSize, fieldSize)
        val mvRlRaw = fboPool.acquire("sm_mv_rl_raw", fieldSize, fieldSize)
        val mvLr0 = fboPool.acquire("sm_mv_lr_0", fieldSize, fieldSize)
        val mvLr1 = fboPool.acquire("sm_mv_lr_1", fieldSize, fieldSize)
        val mvRl0 = fboPool.acquire("sm_mv_rl_0", fieldSize, fieldSize)
        val mvRl1 = fboPool.acquire("sm_mv_rl_1", fieldSize, fieldSize)

        updateThermalThrottle(config)

        GLES20.glDisable(GLES20.GL_BLEND)
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)

        val prevLr = if (pingIdx == 0) mvLr0 else mvLr1
        val currLr = if (pingIdx == 0) mvLr1 else mvLr0
        val prevRl = if (pingIdx == 0) mvRl0 else mvRl1
        val currRl = if (pingIdx == 0) mvRl1 else mvRl0

        val useExternalDepth = externalDepthProvider != null && externalDepthProvider.isExternal
        if (useExternalDepth) {
            externalDepthProvider!!.onNewFrame(videoTexId, stMatrix, workSize)
        }
        val externalTexId = if (useExternalDepth) externalDepthProvider!!.getDepthTextureId() else 0
        val hasValidExternalDepth = useExternalDepth && externalTexId > 0

        if (!hasValidExternalDepth) {
            if (needsFullReset) {
                runDownsample(videoTexId, stMatrix, workL, workR, workSize, swapEyes)
                runMe(workL.texId, workR.texId, prevLr.texId, false, mvLrRaw, workSize, fieldSize, config)
                runMe(workR.texId, workL.texId, prevRl.texId, false, mvRlRaw, workSize, fieldSize, config)
                runEma(prevLr.texId, mvLrRaw.texId, workL.texId, currLr, fieldSize, 1.0f)
                runEma(prevRl.texId, mvRlRaw.texId, workR.texId, currRl, fieldSize, 1.0f)
                pingIdx = 1 - pingIdx
                needsFullReset = false
                phase = 0
            } else if (!disparityFrozen) {
                val stepDiv = (effectiveInterval / 4).coerceAtLeast(1)
                if (frameCounter % stepDiv == 0L) {
                    when (phase) {
                        0 -> runDownsample(videoTexId, stMatrix, workL, workR, workSize, swapEyes)
                        1 -> runMe(workL.texId, workR.texId, prevLr.texId, true, mvLrRaw, workSize, fieldSize, config)
                        2 -> runMe(workR.texId, workL.texId, prevRl.texId, true, mvRlRaw, workSize, fieldSize, config)
                        3 -> {
                            runEma(prevLr.texId, mvLrRaw.texId, workL.texId, currLr, fieldSize, config.emaAlpha)
                            runEma(prevRl.texId, mvRlRaw.texId, workR.texId, currRl, fieldSize, config.emaAlpha)
                            pingIdx = 1 - pingIdx
                            sweepPhase = (sweepPhase + 1) % 3
                        }
                    }
                    phase = (phase + 1) and 3
                }
            }
        }
        frameCounter++

        val activeLr = if (pingIdx == 0) mvLr0 else mvLr1
        val activeRl = if (pingIdx == 0) mvRl0 else mvRl1

        val targetScale = if (disparityFrozen) 0f else config.strength.coerceIn(0f, 1f)
        smoothedScale += (targetScale - smoothedScale) * 0.12f

        val useRect = rectilinear && mvMatrix != null
        val workTexel = 1.0f / workSize.toFloat()
        val fieldTexel = 1.0f / fieldSize.toFloat()

        // 主渲染 Pass：默认直采 8K OES 做直线透视（Rectilinear）正中主观平视窗，
        // 彻底消除 180° 广角球面弯曲，所有三维直线保持笔直。
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0)
        GLES20.glViewport(0, 0, displayWidth, displayHeight)
        GLES20.glClearColor(0.04f, 0.05f, 0.07f, 1.0f)
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)

        if (config.scene3DMeshMode && meshUvBuf != null && meshVertexCount > 0) {
            val preset = config.orbitPreset
            val shiftDeg = (eyeShift.coerceIn(0f, 1f) - 0.5f) * 2.0f * 18.0f
            val targetYaw = preset.yawDeg + shiftDeg
            val targetPitch = preset.pitchDeg
            val targetDist = preset.distance
            val targetFov = preset.fovDeg

            curOrbitYaw += (targetYaw - curOrbitYaw) * 0.12f
            curOrbitPitch += (targetPitch - curOrbitPitch) * 0.12f
            curOrbitDist += (targetDist - curOrbitDist) * 0.12f
            curOrbitFov += (targetFov - curOrbitFov) * 0.12f

            val pivotZ = -2.6f
            val yawRad = Math.toRadians(curOrbitYaw.toDouble())
            val pitchRad = Math.toRadians(curOrbitPitch.toDouble())
            val cosP = kotlin.math.cos(pitchRad).toFloat()
            val eyeX = (kotlin.math.sin(yawRad) * cosP * curOrbitDist).toFloat()
            val eyeY = (kotlin.math.sin(pitchRad) * curOrbitDist).toFloat()
            val eyeZ = pivotZ + (kotlin.math.cos(yawRad) * cosP * curOrbitDist).toFloat()

            val aspect = displayWidth.toFloat() / displayHeight.toFloat().coerceAtLeast(1f)
            Matrix.perspectiveM(orbitProjMat, 0, curOrbitFov, aspect, 0.1f, 50.0f)
            Matrix.setLookAtM(orbitViewMat, 0, eyeX, eyeY, eyeZ, 0f, 0f, pivotZ, 0f, 1f, 0f)
            Matrix.multiplyMM(orbitMvpMat, 0, orbitProjMat, 0, orbitViewMat, 0)

            val depthTexId = if (hasValidExternalDepth) externalTexId else activeLr.texId
            val decodeMode = if (hasValidExternalDepth) 1.0f else 0.0f

            GLES20.glEnable(GLES20.GL_DEPTH_TEST)
            GLES20.glClear(GLES20.GL_DEPTH_BUFFER_BIT)
            GLES20.glUseProgram(pMesh3D)
            GLES20.glUniformMatrix4fv(m3MvpLoc, 1, false, orbitMvpMat, 0)
            GLES20.glUniformMatrix4fv(m3StMatLoc, 1, false, stMatrix, 0)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexId)
            GLES20.glUniform1i(m3SbsLoc, 0)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTexId)
            GLES20.glUniform1i(m3DepthLoc, 1)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
            if (lutTextureId != -1 && lutMix > 0.001f) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTextureId)
                GLES20.glUniform1i(m3LutTexLoc, 3)
                GLES20.glUniform1f(m3LutMixLoc, lutMix.coerceIn(0f, 1f))
            } else {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, placeholderTextureId)
                GLES20.glUniform1i(m3LutTexLoc, 3)
                GLES20.glUniform1f(m3LutMixLoc, 0f)
            }

            GLES20.glUniform2f(m3FieldTexelLoc, fieldTexel, fieldTexel)
            GLES20.glUniform1f(m3DecodeModeLoc, decodeMode)
            GLES20.glUniform1f(m3DepthStrengthLoc, (smoothedScale * config.parallaxGain).coerceIn(0f, 3.0f))
            GLES20.glUniform1f(m3ZNearLoc, 1.35f)
            GLES20.glUniform1f(m3ZFarLoc, 4.10f)
            GLES20.glUniform1f(m3FovSpanXLoc, Math.PI.toFloat() * 0.92f)
            GLES20.glUniform1f(m3FovSpanYLoc, Math.PI.toFloat() * 0.80f)
            GLES20.glUniform1f(m3SwapLoc, if (swapEyes) 1.0f else 0.0f)
            GLES20.glUniform1f(m3UseRightLoc, 0.0f)
            GLES20.glUniform1f(m3DebugLoc, if (config.debugDisparityView) 1.0f else 0.0f)
            GLES20.glUniform1i(m3MirrorLoc, if (isMirrored) 1 else 0)

            val buf = meshUvBuf!!
            buf.position(0)
            GLES20.glEnableVertexAttribArray(m3UvLoc)
            GLES20.glVertexAttribPointer(m3UvLoc, 2, GLES20.GL_FLOAT, false, 2 * 4, buf)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, meshVertexCount)
            GLES20.glDisableVertexAttribArray(m3UvLoc)
            GLES20.glDisable(GLES20.GL_DEPTH_TEST)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        } else if (useRect) {
            val mv = mvMatrix!!
            // Transpose of pure 3x3 rotation part of column-major 4x4 mvMatrix
            invRotMat3[0] = mv[0]; invRotMat3[1] = mv[4]; invRotMat3[2] = mv[8]
            invRotMat3[3] = mv[1]; invRotMat3[4] = mv[5]; invRotMat3[5] = mv[9]
            invRotMat3[6] = mv[2]; invRotMat3[7] = mv[6]; invRotMat3[8] = mv[10]

            val aspect = displayWidth.toFloat() / displayHeight.toFloat().coerceAtLeast(1f)
            // Unrestricted rectilinear FOV (matches ffmpeg v360 / mpv360):
            // Let user's fovDeg drive vertical FOV directly without locking hFOV.
            val tanHalfY = kotlin.math.tan(Math.toRadians(fovDeg.coerceIn(20f, 150f).toDouble() * 0.5)).toFloat()
            val tanHalfX = tanHalfY * aspect

            GLES20.glUseProgram(pRenderRect)
            GLES20.glUniformMatrix4fv(rrStMatLoc, 1, false, stMatrix, 0)
            GLES20.glUniform1f(rrRectLoc, 1.0f)
            GLES20.glUniformMatrix3fv(rrInvRotLoc, 1, false, invRotMat3, 0)
            GLES20.glUniform2f(rrTanFovLoc, tanHalfX, tanHalfY)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexId)
            GLES20.glUniform1i(rrSbsLoc, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, activeLr.texId)
            GLES20.glUniform1i(rrMvLrLoc, 1)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, activeRl.texId)
            GLES20.glUniform1i(rrMvRlLoc, 2)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
            if (lutTextureId != -1 && lutMix > 0.001f) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTextureId)
                GLES20.glUniform1i(rrLutTexLoc, 3)
                GLES20.glUniform1f(rrLutMixLoc, lutMix.coerceIn(0f, 1f))
            } else {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, placeholderTextureId)
                GLES20.glUniform1i(rrLutTexLoc, 3)
                GLES20.glUniform1f(rrLutMixLoc, 0f)
            }

            GLES20.glUniform2f(rrWorkTexelLoc, workTexel, workTexel)
            GLES20.glUniform2f(rrFieldTexelLoc, fieldTexel, fieldTexel)
            GLES20.glUniform1f(rrMaxDispLoc, config.maxDispX)
            GLES20.glUniform1f(rrEyeShiftLoc, eyeShift.coerceIn(0f, 1f))
            GLES20.glUniform1f(rrScaleLoc, smoothedScale)
            GLES20.glUniform1f(rrGainLoc, config.parallaxGain.coerceIn(0f, 5f))
            GLES20.glUniform1f(rrDebugLoc, if (config.debugDisparityView) 1.0f else 0.0f)
            GLES20.glUniform1f(rrOccLoc, config.occlusionThresh)
            GLES20.glUniform1f(rrSwapLoc, if (swapEyes) 1.0f else 0.0f)
            GLES20.glUniform1i(rrMirrorLoc, if (isMirrored) 1 else 0)

            drawQuad(rrPosLoc, rrTexLoc)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        } else {
            GLES20.glUseProgram(pRender)
            GLES20.glUniformMatrix4fv(rMvpLoc, 1, false, mvpMatrix, 0)
            GLES20.glUniformMatrix4fv(rStMatLoc, 1, false, stMatrix, 0)
            GLES20.glUniform1f(rRectLoc, 0.0f)

            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexId)
            GLES20.glUniform1i(rSbsLoc, 0)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, activeLr.texId)
            GLES20.glUniform1i(rMvLrLoc, 1)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, activeRl.texId)
            GLES20.glUniform1i(rMvRlLoc, 2)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE3)
            if (lutTextureId != -1 && lutMix > 0.001f) {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, lutTextureId)
                GLES20.glUniform1i(rLutTexLoc, 3)
                GLES20.glUniform1f(rLutMixLoc, lutMix.coerceIn(0f, 1f))
            } else {
                GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, placeholderTextureId)
                GLES20.glUniform1i(rLutTexLoc, 3)
                GLES20.glUniform1f(rLutMixLoc, 0f)
            }

            GLES20.glUniform2f(rWorkTexelLoc, workTexel, workTexel)
            GLES20.glUniform2f(rFieldTexelLoc, fieldTexel, fieldTexel)
            GLES20.glUniform1f(rMaxDispLoc, config.maxDispX)
            GLES20.glUniform1f(rEyeShiftLoc, eyeShift.coerceIn(0f, 1f))
            GLES20.glUniform1f(rScaleLoc, smoothedScale)
            GLES20.glUniform1f(rGainLoc, config.parallaxGain.coerceIn(0f, 5f))
            GLES20.glUniform1f(rDebugLoc, if (config.debugDisparityView) 1.0f else 0.0f)
            GLES20.glUniform1f(rOccLoc, config.occlusionThresh)
            GLES20.glUniform1f(rSwapLoc, if (swapEyes) 1.0f else 0.0f)
            GLES20.glUniform1i(rMirrorLoc, if (isMirrored) 1 else 0)

            spherePosBuf.position(0)
            GLES20.glEnableVertexAttribArray(rPosLoc)
            GLES20.glVertexAttribPointer(rPosLoc, 3, GLES20.GL_FLOAT, false, 3 * 4, spherePosBuf)

            sphereTexBuf.position(0)
            GLES20.glEnableVertexAttribArray(rTexLoc)
            GLES20.glVertexAttribPointer(rTexLoc, 2, GLES20.GL_FLOAT, false, 2 * 4, sphereTexBuf)

            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, sphereVertexCount)

            GLES20.glDisableVertexAttribArray(rPosLoc)
            GLES20.glDisableVertexAttribArray(rTexLoc)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        }

        if (logCounter++ % 120L == 0L) {
            Log.i(
                TAG,
                "StereoMonoParallax: quality=${config.quality.id} work=${workSize}x$workSize " +
                    "field=${fieldSize}x$fieldSize eyeShift=${"%.2f".format(eyeShift)} " +
                    "interval=$effectiveInterval frozen=$disparityFrozen source=${config.source.id}",
            )
        }
    }

    private fun runDownsample(
        videoTexId: Int,
        stMatrix: FloatArray,
        workL: GLFrameBufferPool.Slot,
        workR: GLFrameBufferPool.Slot,
        workSize: Int,
        swapEyes: Boolean,
    ) {
        GLES20.glUseProgram(pDownsample)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, videoTexId)
        GLES20.glUniform1i(dSbsLoc, 0)
        GLES20.glUniformMatrix4fv(dStMatLoc, 1, false, stMatrix, 0)
        val halfTexel = 0.25f / workSize.toFloat()
        GLES20.glUniform2f(dHalfTexelLoc, halfTexel, halfTexel)

        val offsetL = if (swapEyes) 0.5f else 0.0f
        val offsetR = if (swapEyes) 0.0f else 0.5f

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, workL.fboId)
        GLES20.glViewport(0, 0, workSize, workSize)
        GLES20.glUniform1f(dEyeOffsetLoc, offsetL)
        drawQuad(dPosLoc, dTexLoc)

        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, workR.fboId)
        GLES20.glViewport(0, 0, workSize, workSize)
        GLES20.glUniform1f(dEyeOffsetLoc, offsetR)
        drawQuad(dPosLoc, dTexLoc)
    }

    private fun runMe(
        prevTex: Int,
        currTex: Int,
        prevMvTex: Int,
        usePrev: Boolean,
        outSlot: GLFrameBufferPool.Slot,
        workSize: Int,
        fieldSize: Int,
        config: StereoMonoParallaxConfig,
    ) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outSlot.fboId)
        GLES20.glViewport(0, 0, fieldSize, fieldSize)
        GLES20.glUseProgram(pMe)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prevTex)
        GLES20.glUniform1i(mePrevLoc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, currTex)
        GLES20.glUniform1i(meCurrLoc, 1)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prevMvTex)
        GLES20.glUniform1i(mePrevMvLoc, 2)

        GLES20.glUniform1f(meUsePrevLoc, if (usePrev) 1.0f else 0.0f)
        GLES20.glUniform1f(meSweepPhaseLoc, sweepPhase.toFloat())
        val workTexel = 1.0f / workSize.toFloat()
        GLES20.glUniform2f(meTexelLoc, workTexel, workTexel)
        val fieldTexel = 1.0f / fieldSize.toFloat()
        GLES20.glUniform2f(meFieldTexelLoc, fieldTexel, fieldTexel)
        GLES20.glUniform1f(meMaxDispLoc, config.maxDispX)
        GLES20.glUniform1f(meBlockLoc, config.blockSize.toFloat())
        GLES20.glUniform1f(meSadLoc, config.sadThreshold)
        drawQuad(mePosLoc, meTexLoc)
    }

    private fun runEma(
        prevTex: Int,
        currTex: Int,
        guideTex: Int,
        outSlot: GLFrameBufferPool.Slot,
        fieldSize: Int,
        alpha: Float,
    ) {
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, outSlot.fboId)
        GLES20.glViewport(0, 0, fieldSize, fieldSize)
        GLES20.glUseProgram(pEma)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, prevTex)
        GLES20.glUniform1i(emaPrevLoc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, currTex)
        GLES20.glUniform1i(emaCurrLoc, 1)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE2)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, guideTex)
        GLES20.glUniform1i(emaGuideLoc, 2)

        val fieldTexel = 1.0f / fieldSize.toFloat()
        GLES20.glUniform2f(emaFieldTexelLoc, fieldTexel, fieldTexel)
        GLES20.glUniform1f(emaAlphaLoc, alpha)
        drawQuad(emaPosLoc, emaTexLoc)
    }

    private fun drawQuad(posLoc: Int, texLoc: Int) {
        quadBuf.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        quadBuf.position(2)
        GLES20.glEnableVertexAttribArray(texLoc)
        GLES20.glVertexAttribPointer(texLoc, 2, GLES20.GL_FLOAT, false, 16, quadBuf)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(texLoc)
    }
}
