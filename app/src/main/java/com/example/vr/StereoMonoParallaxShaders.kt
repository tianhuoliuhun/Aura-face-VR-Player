package com.example.vr

/**
 * VR180 双目 → 单目主观视角 + 3D 视差全套 ESSL 100 着色器（AD-Census + PatchMatch 增强版）。
 *
 * 严格遵守项目 GLSL 约定：
 * 1. 全量采用 GLSL ES 1.00 (ESSL 100)，兼容 ES3 上下文；
 * 2. 着色器字符串字面量内部仅允许纯 ASCII 字符；
 * 3. 离屏全屏 Pass 统一复用 [VideoEnhanceShaders.ENHANCE_VS]；
 * 4. 采样 `samplerExternalOES` 时必须应用 `uSTMatrix`，并在传入前完成顶底翻转对齐。
 *
 * 借鉴开源算法升级：
 * - **AD-Census**（参考 `ethan-li-coding/AD-Census`）：结合指数截断绝对色差 ρ(AD, λ_AD)
 *   与软化 8 邻域相对亮度序 ρ(Census, λ_C)，对左右鱼眼镜头曝光/白平衡/暗角差高度鲁棒；
 * - **PatchMatch 传播**（参考 `qq456cvb/PatchMatchStereo`）：引入左/右/上/下 4 方向
 *   邻域视差传播 + 时域先验种子 + 紧凑全局兜底扫描 + 抛物线亚像素拟合；
 * - **2-Ring 扩张联合双边滤波 + 单调色盒钳制主导眼合成**：
 *   保持灯杆/墙面/脸部轮廓笔直、零波浪轮廓线、零 50/50 双影，8K60 主渲染每像素仅 4 次采样。
 */
internal object StereoMonoParallaxShaders {

    const val DOWNSAMPLE_EYE_FS = """
        #extension GL_OES_EGL_image_external : require
        precision mediump float;
        varying vec2 vTex;
        uniform samplerExternalOES uSbs;
        uniform mat4 uSTMatrix;
        uniform float uEyeOffsetX;
        uniform vec2 uHalfTexel;

        vec2 mapOes(vec2 eyeUv) {
            vec2 safe = clamp(eyeUv, vec2(0.001, 0.001), vec2(0.999, 0.999));
            vec2 sbsUv = vec2(uEyeOffsetX + safe.x * 0.5, 1.0 - safe.y);
            return (uSTMatrix * vec4(sbsUv, 0.0, 1.0)).xy;
        }

        void main() {
            vec3 c0 = texture2D(uSbs, mapOes(vTex + vec2(-uHalfTexel.x, -uHalfTexel.y))).rgb;
            vec3 c1 = texture2D(uSbs, mapOes(vTex + vec2( uHalfTexel.x, -uHalfTexel.y))).rgb;
            vec3 c2 = texture2D(uSbs, mapOes(vTex + vec2(-uHalfTexel.x,  uHalfTexel.y))).rgb;
            vec3 c3 = texture2D(uSbs, mapOes(vTex + vec2( uHalfTexel.x,  uHalfTexel.y))).rgb;
            gl_FragColor = vec4((c0 + c1 + c2 + c3) * 0.25, 1.0);
        }
    """

    const val STEREO_ME_FS = """
        precision highp float;
        varying vec2 vTex;
        uniform sampler2D uTexPrev;
        uniform sampler2D uTexCurr;
        uniform sampler2D uPrevMv;
        uniform float uUsePrev;
        uniform vec2 uTexelSize;
        uniform vec2 uFieldTexel;
        uniform float uMaxDispX;
        uniform float uBlockSize;
        uniform float uSadThreshold;

        vec2 decodeMv(vec4 enc) {
            return (enc.rg * 2.0 - 1.0) * uMaxDispX;
        }

        float luma(vec3 c) {
            return dot(c, vec3(0.299, 0.587, 0.114));
        }

        // Classic AD-Census robust cost:
        // rho(c, lambda) = 1.0 - exp(-c / lambda)
        // Soft Census compares 8 surrounding taps against the center luma,
        // making matching invariant to monotonic L/R lens exposure/gamma shifts.
        float adCensusCost(vec2 center, float dxPx, vec2 patchSpan, float regPenalty) {
            vec2 off = vec2(dxPx * uTexelSize.x, 0.0);
            vec2 cUv0 = clamp(center, vec2(0.0), vec2(1.0));
            vec2 cUv1 = clamp(center + off, vec2(0.0), vec2(1.0));

            vec3 pCenter = texture2D(uTexPrev, cUv0).rgb;
            vec3 qCenter = texture2D(uTexCurr, cUv1).rgb;
            float lpC = luma(pCenter);
            float lqC = luma(qCenter);

            float adSum = abs(pCenter.r - qCenter.r) + abs(pCenter.g - qCenter.g) + abs(pCenter.b - qCenter.b);
            float adW = 2.0;
            float censusSum = 0.0;
            float censusW = 0.0;

            for (int dy = -1; dy <= 1; dy++) {
                for (int dx = -1; dx <= 1; dx++) {
                    if (dx == 0 && dy == 0) continue;
                    vec2 stepUv = vec2(float(dx) * patchSpan.x, float(dy) * patchSpan.y);
                    float w = (dx == 0 || dy == 0) ? 1.25 : 0.90;

                    vec3 pS = texture2D(uTexPrev, clamp(cUv0 + stepUv, vec2(0.0), vec2(1.0))).rgb;
                    vec3 qS = texture2D(uTexCurr, clamp(cUv1 + stepUv, vec2(0.0), vec2(1.0))).rgb;

                    adSum += w * (abs(pS.r - qS.r) + abs(pS.g - qS.g) + abs(pS.b - qS.b));
                    adW += w;

                    // Soft rank bit (immune to flat-wall quantization flicker)
                    float bitP = clamp((lpC - luma(pS)) * 18.0 + 0.5, 0.0, 1.0);
                    float bitQ = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
                    censusSum += w * abs(bitP - bitQ);
                    censusW += w;
                }
            }

            // Secondary outer ring check (4 cardinal taps) stabilizes large featureless patches
            vec2 outer = patchSpan * 2.0;
            vec3 pO; vec3 qO; float bp; float bq;
            pO = texture2D(uTexPrev, clamp(cUv0 + vec2( outer.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            qO = texture2D(uTexCurr, clamp(cUv1 + vec2( outer.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.85 * (abs(pO.r - qO.r) + abs(pO.g - qO.g) + abs(pO.b - qO.b));
            bp = clamp((lpC - luma(pO)) * 18.0 + 0.5, 0.0, 1.0);
            bq = clamp((lqC - luma(qO)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.85 * abs(bp - bq);

            pO = texture2D(uTexPrev, clamp(cUv0 + vec2(-outer.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            qO = texture2D(uTexCurr, clamp(cUv1 + vec2(-outer.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.85 * (abs(pO.r - qO.r) + abs(pO.g - qO.g) + abs(pO.b - qO.b));
            bp = clamp((lpC - luma(pO)) * 18.0 + 0.5, 0.0, 1.0);
            bq = clamp((lqC - luma(qO)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.85 * abs(bp - bq);

            pO = texture2D(uTexPrev, clamp(cUv0 + vec2(0.0,  outer.y), vec2(0.0), vec2(1.0))).rgb;
            qO = texture2D(uTexCurr, clamp(cUv1 + vec2(0.0,  outer.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.85 * (abs(pO.r - qO.r) + abs(pO.g - qO.g) + abs(pO.b - qO.b));
            bp = clamp((lpC - luma(pO)) * 18.0 + 0.5, 0.0, 1.0);
            bq = clamp((lqC - luma(qO)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.85 * abs(bp - bq);

            pO = texture2D(uTexPrev, clamp(cUv0 + vec2(0.0, -outer.y), vec2(0.0), vec2(1.0))).rgb;
            qO = texture2D(uTexCurr, clamp(cUv1 + vec2(0.0, -outer.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.85 * (abs(pO.r - qO.r) + abs(pO.g - qO.g) + abs(pO.b - qO.b));
            bp = clamp((lpC - luma(pO)) * 18.0 + 0.5, 0.0, 1.0);
            bq = clamp((lqC - luma(qO)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.85 * abs(bp - bq);
            adW += 3.4;
            censusW += 3.4;

            float adMean = adSum / adW;
            float censusMean = censusSum / max(censusW, 1e-4);

            // Robust exponential fusion (Xing Mei AD-Census formulation)
            float rhoAd = 1.0 - exp(-adMean / 0.28);
            float rhoCensus = 1.0 - exp(-censusMean / 0.40);
            return 0.58 * rhoAd + 0.42 * rhoCensus + regPenalty;
        }

        void testCandidate(
            vec2 center,
            float candDx,
            vec2 patchSpan,
            float invR,
            bool hasPrev,
            float prevDx,
            inout float bestCost,
            inout float bestDx
        ) {
            float reg = 0.015 * abs(candDx) * invR + (hasPrev ? 0.008 * abs(candDx - prevDx) * invR : 0.0);
            float cost = adCensusCost(center, candDx, patchSpan, reg);
            if (cost < bestCost) {
                bestCost = cost;
                bestDx = candDx;
            }
        }

        void main() {
            vec2 center = vTex;
            // Decouple matching window span from output field density to avoid aperture wobble
            vec2 patchSpan = vec2(max(uBlockSize * uTexelSize.x, 0.011));
            float r = uMaxDispX;
            float invR = 1.0 / max(r, 1e-4);

            bool hasPrev = (uUsePrev > 0.5);
            float prevDx = 0.0;
            if (hasPrev) {
                prevDx = clamp(decodeMv(texture2D(uPrevMv, center)).x, -r, r);
            }

            float bestDx = 0.0;
            float reg0 = hasPrev ? (0.008 * abs(prevDx) * invR) : 0.0;
            float bestCost = adCensusCost(center, 0.0, patchSpan, reg0);

            // PatchMatch: temporal prior + 4-direction spatial neighbor propagation
            if (hasPrev) {
                testCandidate(center, prevDx, patchSpan, invR, true, prevDx, bestCost, bestDx);

                vec2 stepF = uFieldTexel * 3.0;
                vec4 nL = texture2D(uPrevMv, clamp(center + vec2(-stepF.x, 0.0), vec2(0.0), vec2(1.0)));
                vec4 nR = texture2D(uPrevMv, clamp(center + vec2( stepF.x, 0.0), vec2(0.0), vec2(1.0)));
                vec4 nU = texture2D(uPrevMv, clamp(center + vec2(0.0, -stepF.y), vec2(0.0), vec2(1.0)));
                vec4 nD = texture2D(uPrevMv, clamp(center + vec2(0.0,  stepF.y), vec2(0.0), vec2(1.0)));

                if (nL.a > 0.15) testCandidate(center, clamp(decodeMv(nL).x, -r, r), patchSpan, invR, true, prevDx, bestCost, bestDx);
                if (nR.a > 0.15) testCandidate(center, clamp(decodeMv(nR).x, -r, r), patchSpan, invR, true, prevDx, bestCost, bestDx);
                if (nU.a > 0.15) testCandidate(center, clamp(decodeMv(nU).x, -r, r), patchSpan, invR, true, prevDx, bestCost, bestDx);
                if (nD.a > 0.15) testCandidate(center, clamp(decodeMv(nD).x, -r, r), patchSpan, invR, true, prevDx, bestCost, bestDx);
            }

            // Compact 9-step global horizontal sweep captures newly entering objects immediately
            for (int k = -4; k <= 4; k++) {
                float dx = (float(k) / 4.0) * r;
                testCandidate(center, dx, patchSpan, invR, hasPrev, prevDx, bestCost, bestDx);
            }

            // Local binary refinement around winning hypothesis
            float d1 = max(r * 0.125, 2.0);
            testCandidate(center, clamp(bestDx - d1, -r, r), patchSpan, invR, hasPrev, prevDx, bestCost, bestDx);
            testCandidate(center, clamp(bestDx + d1, -r, r), patchSpan, invR, hasPrev, prevDx, bestCost, bestDx);

            float d2 = max(d1 * 0.5, 1.0);
            testCandidate(center, clamp(bestDx - d2, -r, r), patchSpan, invR, hasPrev, prevDx, bestCost, bestDx);
            testCandidate(center, clamp(bestDx + d2, -r, r), patchSpan, invR, hasPrev, prevDx, bestCost, bestDx);

            // Parabolic sub-pixel fit (+/-1.0px neighbors)
            float xL = clamp(bestDx - 1.0, -r, r);
            float xR = clamp(bestDx + 1.0, -r, r);
            float sL = adCensusCost(center, xL, patchSpan, 0.015 * abs(xL) * invR);
            float sR = adCensusCost(center, xR, patchSpan, 0.015 * abs(xR) * invR);
            float sC = bestCost;
            if (sL < sC) { bestDx = xL; bestCost = sL; }
            else if (sR < sC) { bestDx = xR; bestCost = sR; }
            else {
                float denom = sL - 2.0 * sC + sR;
                if (denom > 1e-4) {
                    float sub = clamp(0.5 * (sL - sR) / denom, -0.5, 0.5);
                    bestDx = clamp(bestDx + sub, -r, r);
                }
            }

            // Texture energy gate over matching span
            vec3 e0 = texture2D(uTexCurr, clamp(center + vec2(patchSpan.x * 1.5, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 e1 = texture2D(uTexCurr, clamp(center - vec2(patchSpan.x * 1.5, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 e2 = texture2D(uTexCurr, clamp(center + vec2(0.0, patchSpan.y * 1.5), vec2(0.0), vec2(1.0))).rgb;
            vec3 e3 = texture2D(uTexCurr, clamp(center - vec2(0.0, patchSpan.y * 1.5), vec2(0.0), vec2(1.0))).rgb;
            float energy = abs(e0.r - e1.r) + abs(e0.g - e1.g) + abs(e0.b - e1.b)
                         + abs(e2.r - e3.r) + abs(e2.g - e3.g) + abs(e2.b - e3.b);

            // AD-Census cost is bounded in [0, 1]; map with generous sensitivity threshold
            float confThresh = max(uSadThreshold * 1.65, 0.25);
            float rawConf = clamp(1.0 - bestCost / confThresh, 0.0, 1.0);
            float conf = rawConf * rawConf;
            conf *= smoothstep(0.05, 0.35, energy);

            float edgeDist = min(min(center.x, 1.0 - center.x), min(center.y, 1.0 - center.y));
            conf *= clamp(edgeDist * 16.0, 0.0, 1.0);

            // Strictly horizontal epipolar disparity (mv.y = 0 -> encoded 0.5)
            gl_FragColor = vec4(
                bestDx * invR * 0.5 + 0.5,
                0.5,
                clamp(energy * 0.5, 0.0, 1.0),
                conf
            );
        }
    """

    /**
     * 2-Ring 扩张边缘保持联合双边滤波 + EMA 时域平滑。
     */
    const val STEREO_EMA_FS = """
        precision mediump float;
        varying vec2 vTex;
        uniform sampler2D uPrevMv;
        uniform sampler2D uCurrMv;
        uniform sampler2D uGuideTex;
        uniform vec2 uFieldTexel;
        uniform float uAlpha;

        void accumulateTap(
            vec2 offset,
            float spatialW,
            vec3 gCenter,
            inout vec4 sumMv,
            inout float sumW
        ) {
            vec2 uv = clamp(vTex + offset, vec2(0.0), vec2(1.0));
            vec4 sampleMv = texture2D(uCurrMv, uv);
            vec3 gSample = texture2D(uGuideTex, uv).rgb;
            vec3 cd = gSample - gCenter;
            float colorDist2 = dot(cd, cd);
            float rangeW = exp(-colorDist2 * 38.0);
            float confW = max(sampleMv.a, 0.02);
            float w = spatialW * rangeW * confW;
            sumMv += sampleMv * w;
            sumW += w;
        }

        void main() {
            vec2 s = uFieldTexel;
            vec3 gCenter = texture2D(uGuideTex, vTex).rgb;
            vec4 cCenter = texture2D(uCurrMv, vTex);

            vec4 sumMv = cCenter * max(cCenter.a, 0.04);
            float sumW = max(cCenter.a, 0.04);

            accumulateTap(vec2( s.x, 0.0), 0.80, gCenter, sumMv, sumW);
            accumulateTap(vec2(-s.x, 0.0), 0.80, gCenter, sumMv, sumW);
            accumulateTap(vec2(0.0,  s.y), 0.80, gCenter, sumMv, sumW);
            accumulateTap(vec2(0.0, -s.y), 0.80, gCenter, sumMv, sumW);

            vec2 d3 = s * 3.0;
            accumulateTap(vec2( d3.x, 0.0), 0.50, gCenter, sumMv, sumW);
            accumulateTap(vec2(-d3.x, 0.0), 0.50, gCenter, sumMv, sumW);
            accumulateTap(vec2(0.0,  d3.y), 0.50, gCenter, sumMv, sumW);
            accumulateTap(vec2(0.0, -d3.y), 0.50, gCenter, sumMv, sumW);
            accumulateTap(vec2( d3.x,  d3.y), 0.30, gCenter, sumMv, sumW);
            accumulateTap(vec2(-d3.x,  d3.y), 0.30, gCenter, sumMv, sumW);
            accumulateTap(vec2( d3.x, -d3.y), 0.30, gCenter, sumMv, sumW);
            accumulateTap(vec2(-d3.x, -d3.y), 0.30, gCenter, sumMv, sumW);

            vec4 filtered = (sumW > 1e-4) ? (sumMv / sumW) : cCenter;
            filtered.a = mix(cCenter.a, filtered.a, 0.4);

            vec4 prev = texture2D(uPrevMv, vTex);
            gl_FragColor = mix(prev, filtered, clamp(uAlpha, 0.0, 1.0));
        }
    """

    const val STEREO_MONO_OES_VS = """
        attribute vec4 aPosition;
        attribute vec2 aTexCoord;
        uniform mat4 uMVPMatrix;
        varying vec2 vTex;

        void main() {
            gl_Position = uMVPMatrix * aPosition;
            vTex = aTexCoord;
        }
    """

    const val STEREO_MONO_OES_FS = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        varying vec2 vTex;
        uniform samplerExternalOES uSbs;
        uniform mat4 uSTMatrix;
        uniform sampler2D uTexMvLR;
        uniform sampler2D uTexMvRL;
        uniform vec2 uWorkTexel;
        uniform float uMaxDispX;
        uniform float uEyeShift;
        uniform float uParallaxScale;
        uniform float uOcclusionThresh;
        uniform float uSwapEyes;
        uniform int uIsMirrored;

        vec2 decodeMv(vec4 enc) {
            return (enc.rg * 2.0 - 1.0) * uMaxDispX;
        }

        vec2 toSbsOesUv(vec2 eyeUv, float isRight) {
            float eye = abs(isRight - uSwapEyes);
            vec2 safe = clamp(eyeUv, vec2(0.001, 0.001), vec2(0.999, 0.999));
            vec2 sbsUv = vec2(eye * 0.5 + safe.x * 0.5, safe.y);
            vec2 glUv = vec2(sbsUv.x, 1.0 - safe.y);
            return (uSTMatrix * vec4(glUv, 0.0, 1.0)).xy;
        }

        void main() {
            vec2 eyeUv = vec2((uIsMirrored == 1) ? vTex.x : (1.0 - vTex.x), vTex.y);

            float t = clamp(uEyeShift, 0.0, 1.0);
            float effT = mix(0.5, t, clamp(uParallaxScale, 0.0, 1.0));

            vec4 mvLRs = texture2D(uTexMvLR, eyeUv);
            vec4 mvRLs = texture2D(uTexMvRL, eyeUv);
            float dxLR = decodeMv(mvLRs).x;
            float dxRL = decodeMv(mvRLs).x;
            float conf = min(mvLRs.a, mvRLs.a);

            // Strict horizontal Left-Right consistency gate
            float lrcLo = max(1.0, uMaxDispX * 0.06);
            float lrcHi = max(3.5, uMaxDispX * 0.16);
            float lrc = 1.0 - smoothstep(lrcLo, lrcHi, abs(dxLR + dxRL));
            float trust = clamp(conf * lrc, 0.0, 1.0);

            float safeLimit = uMaxDispX * 0.65;
            float dx = clamp((dxLR - dxRL) * 0.5, -safeLimit, safeLimit) * trust;
            vec2 mv = vec2(dx, 0.0);

            vec2 uvL = eyeUv - mv * effT * uWorkTexel;
            vec2 uvR = eyeUv + mv * (1.0 - effT) * uWorkTexel;

            vec3 colL = texture2D(uSbs, toSbsOesUv(uvL, 0.0)).rgb;
            vec3 colR = texture2D(uSbs, toSbsOesUv(uvR, 1.0)).rgb;

            // Monotone color-clamped dominant-eye synthesis
            float domIsRight = step(0.5, effT);
            vec3 domCol = mix(colL, colR, domIsRight);
            vec3 secCol = mix(colR, colL, domIsRight);
            float eps = max(uOcclusionThresh, 0.02);
            vec3 clampedSec = clamp(secCol, domCol - vec3(eps), domCol + vec3(eps));
            float secWeight = min(effT, 1.0 - effT) * trust;

            gl_FragColor = vec4(mix(domCol, clampedSec, secWeight), 1.0);
        }
    """
}
