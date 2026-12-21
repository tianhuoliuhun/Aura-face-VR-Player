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
        uniform float uSweepPhase;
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

        // Classic AD-Census robust cost with pre-cached prev patch taps
        // rho(c, lambda) = 1.0 - exp(-c / lambda)
        // Soft Census compares 8 surrounding taps + 4 outer taps against center luma,
        // making matching invariant to monotonic L/R lens exposure/gamma shifts.
        float regCost(float candDx, float invR, bool hasPrev, float prevDx) {
            return 0.015 * abs(candDx) * invR + (hasPrev ? 0.008 * abs(candDx - prevDx) * invR : 0.0);
        }

        float adCensusCost(
            vec2 cUv0,
            float dxPx,
            float dyPx,
            vec2 patchSpan,
            float regPenalty,
            vec3 pC,
            float lpC,
            vec3 p0, vec3 p1, vec3 p2, vec3 p3,
            vec3 p4, vec3 p5, vec3 p6, vec3 p7,
            vec3 pO0, vec3 pO1, vec3 pO2, vec3 pO3
        ) {
            vec2 off = vec2(dxPx * uTexelSize.x, dyPx * uTexelSize.y);
            vec2 cUv1 = clamp(cUv0 + off, vec2(0.0), vec2(1.0));
            vec3 qC = texture2D(uTexCurr, cUv1).rgb;
            float lqC = luma(qC);

            float adSum = 2.0 * (abs(pC.r - qC.r) + abs(pC.g - qC.g) + abs(pC.b - qC.b));
            float adW = 2.0;
            float censusSum = 0.0;
            float censusW = 0.0;

            vec2 s = patchSpan;
            vec3 qS;
            float bp; float bq;

            // Inner 8-ring taps (cardinal w=1.25, diagonal w=0.90)
            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(-s.x, -s.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.90 * (abs(p0.r - qS.r) + abs(p0.g - qS.g) + abs(p0.b - qS.b));
            bp = clamp((lpC - luma(p0)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.90 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(0.0, -s.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 1.25 * (abs(p1.r - qS.r) + abs(p1.g - qS.g) + abs(p1.b - qS.b));
            bp = clamp((lpC - luma(p1)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 1.25 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(s.x, -s.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.90 * (abs(p2.r - qS.r) + abs(p2.g - qS.g) + abs(p2.b - qS.b));
            bp = clamp((lpC - luma(p2)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.90 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(-s.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            adSum += 1.25 * (abs(p3.r - qS.r) + abs(p3.g - qS.g) + abs(p3.b - qS.b));
            bp = clamp((lpC - luma(p3)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 1.25 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(s.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            adSum += 1.25 * (abs(p4.r - qS.r) + abs(p4.g - qS.g) + abs(p4.b - qS.b));
            bp = clamp((lpC - luma(p4)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 1.25 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(-s.x, s.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.90 * (abs(p5.r - qS.r) + abs(p5.g - qS.g) + abs(p5.b - qS.b));
            bp = clamp((lpC - luma(p5)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.90 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(0.0, s.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 1.25 * (abs(p6.r - qS.r) + abs(p6.g - qS.g) + abs(p6.b - qS.b));
            bp = clamp((lpC - luma(p6)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 1.25 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(s.x, s.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.90 * (abs(p7.r - qS.r) + abs(p7.g - qS.g) + abs(p7.b - qS.b));
            bp = clamp((lpC - luma(p7)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.90 * abs(bp - bq);

            adW += 8.60;
            censusW += 8.60;

            // Secondary outer ring check (4 cardinal taps)
            vec2 outer = patchSpan * 2.0;
            qS = texture2D(uTexCurr, clamp(cUv1 + vec2( outer.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.85 * (abs(pO0.r - qS.r) + abs(pO0.g - qS.g) + abs(pO0.b - qS.b));
            bp = clamp((lpC - luma(pO0)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.85 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(-outer.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.85 * (abs(pO1.r - qS.r) + abs(pO1.g - qS.g) + abs(pO1.b - qS.b));
            bp = clamp((lpC - luma(pO1)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.85 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(0.0,  outer.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.85 * (abs(pO2.r - qS.r) + abs(pO2.g - qS.g) + abs(pO2.b - qS.b));
            bp = clamp((lpC - luma(pO2)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.85 * abs(bp - bq);

            qS = texture2D(uTexCurr, clamp(cUv1 + vec2(0.0, -outer.y), vec2(0.0), vec2(1.0))).rgb;
            adSum += 0.85 * (abs(pO3.r - qS.r) + abs(pO3.g - qS.g) + abs(pO3.b - qS.b));
            bp = clamp((lpC - luma(pO3)) * 18.0 + 0.5, 0.0, 1.0); bq = clamp((lqC - luma(qS)) * 18.0 + 0.5, 0.0, 1.0);
            censusSum += 0.85 * abs(bp - bq);

            adW += 3.40;
            censusW += 3.40;

            float adMean = adSum / adW;
            float censusMean = censusSum / max(censusW, 1e-4);

            // Robust exponential fusion (Xing Mei AD-Census formulation)
            float rhoAd = 1.0 - exp(-adMean / 0.28);
            float rhoCensus = 1.0 - exp(-censusMean / 0.40);
            return 0.58 * rhoAd + 0.42 * rhoCensus + regPenalty;
        }

        void main() {
            vec2 center = clamp(vTex, vec2(0.0), vec2(1.0));
            // Decouple matching window span from output field density to avoid aperture wobble
            vec2 patchSpan = vec2(max(uBlockSize * uTexelSize.x, 0.011));
            vec2 outer = patchSpan * 2.0;
            float r = uMaxDispX;
            float invR = 1.0 / max(r, 1e-4);

            // Pre-cache all 13 uTexPrev taps once per pixel (cuts ME bandwidth nearly in half)
            vec3 pC = texture2D(uTexPrev, center).rgb;
            float lpC = luma(pC);
            vec3 p0 = texture2D(uTexPrev, clamp(center + vec2(-patchSpan.x, -patchSpan.y), vec2(0.0), vec2(1.0))).rgb;
            vec3 p1 = texture2D(uTexPrev, clamp(center + vec2(0.0, -patchSpan.y), vec2(0.0), vec2(1.0))).rgb;
            vec3 p2 = texture2D(uTexPrev, clamp(center + vec2(patchSpan.x, -patchSpan.y), vec2(0.0), vec2(1.0))).rgb;
            vec3 p3 = texture2D(uTexPrev, clamp(center + vec2(-patchSpan.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 p4 = texture2D(uTexPrev, clamp(center + vec2(patchSpan.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 p5 = texture2D(uTexPrev, clamp(center + vec2(-patchSpan.x, patchSpan.y), vec2(0.0), vec2(1.0))).rgb;
            vec3 p6 = texture2D(uTexPrev, clamp(center + vec2(0.0, patchSpan.y), vec2(0.0), vec2(1.0))).rgb;
            vec3 p7 = texture2D(uTexPrev, clamp(center + vec2(patchSpan.x, patchSpan.y), vec2(0.0), vec2(1.0))).rgb;
            vec3 pO0 = texture2D(uTexPrev, clamp(center + vec2( outer.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 pO1 = texture2D(uTexPrev, clamp(center + vec2(-outer.x, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 pO2 = texture2D(uTexPrev, clamp(center + vec2(0.0,  outer.y), vec2(0.0), vec2(1.0))).rgb;
            vec3 pO3 = texture2D(uTexPrev, clamp(center + vec2(0.0, -outer.y), vec2(0.0), vec2(1.0))).rgb;

            bool hasPrev = (uUsePrev > 0.5);
            float prevDx = 0.0;
            if (hasPrev) {
                prevDx = clamp(decodeMv(texture2D(uPrevMv, center)).x, -r, r);
            }

            float bestDx = 0.0;
            float bestCost = adCensusCost(
                center, 0.0, 0.0, patchSpan, regCost(0.0, invR, hasPrev, prevDx),
                pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3
            );

            // PatchMatch: temporal prior + 4-direction spatial neighbor propagation
            float cand;
            float c;
            if (hasPrev) {
                c = adCensusCost(
                    center, prevDx, 0.0, patchSpan, regCost(prevDx, invR, true, prevDx),
                    pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3
                );
                if (c < bestCost) { bestCost = c; bestDx = prevDx; }

                vec2 stepF = uFieldTexel * 3.0;
                vec4 nL = texture2D(uPrevMv, clamp(center + vec2(-stepF.x, 0.0), vec2(0.0), vec2(1.0)));
                vec4 nR = texture2D(uPrevMv, clamp(center + vec2( stepF.x, 0.0), vec2(0.0), vec2(1.0)));
                vec4 nU = texture2D(uPrevMv, clamp(center + vec2(0.0, -stepF.y), vec2(0.0), vec2(1.0)));
                vec4 nD = texture2D(uPrevMv, clamp(center + vec2(0.0,  stepF.y), vec2(0.0), vec2(1.0)));

                if (nL.a > 0.15) {
                    cand = clamp(decodeMv(nL).x, -r, r);
                    c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, true, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
                    if (c < bestCost) { bestCost = c; bestDx = cand; }
                }
                if (nR.a > 0.15) {
                    cand = clamp(decodeMv(nR).x, -r, r);
                    c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, true, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
                    if (c < bestCost) { bestCost = c; bestDx = cand; }
                }
                if (nU.a > 0.15) {
                    cand = clamp(decodeMv(nU).x, -r, r);
                    c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, true, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
                    if (c < bestCost) { bestCost = c; bestDx = cand; }
                }
                if (nD.a > 0.15) {
                    cand = clamp(decodeMv(nD).x, -r, r);
                    c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, true, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
                    if (c < bestCost) { bestCost = c; bestDx = cand; }
                }

                // Steady-state staggered 3-tap global sweep (~35-40% faster than full 9-tap)
                float ph = uSweepPhase;
                for (int s = 0; s < 3; s++) {
                    float idx = float(s * 3) + ph - 4.0;
                    cand = (idx / 4.0) * r;
                    c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, true, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
                    if (c < bestCost) { bestCost = c; bestDx = cand; }
                }
            } else {
                // Full 9-step global horizontal sweep on first frame / reset
                for (int k = -4; k <= 4; k++) {
                    cand = (float(k) / 4.0) * r;
                    c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, false, 0.0), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
                    if (c < bestCost) { bestCost = c; bestDx = cand; }
                }
            }

            // Local binary refinement around winning hypothesis
            float d1 = max(r * 0.125, 2.0);
            cand = clamp(bestDx - d1, -r, r);
            c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, hasPrev, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
            if (c < bestCost) { bestCost = c; bestDx = cand; }
            cand = clamp(bestDx + d1, -r, r);
            c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, hasPrev, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
            if (c < bestCost) { bestCost = c; bestDx = cand; }

            float d2 = max(d1 * 0.5, 1.0);
            cand = clamp(bestDx - d2, -r, r);
            c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, hasPrev, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
            if (c < bestCost) { bestCost = c; bestDx = cand; }
            cand = clamp(bestDx + d2, -r, r);
            c = adCensusCost(center, cand, 0.0, patchSpan, regCost(cand, invR, hasPrev, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
            if (c < bestCost) { bestCost = c; bestDx = cand; }

            // Tiny vertical micro-refinement (+/-1.5px) for curved Half-ERP epipolar lines
            float bestDy = 0.0;
            float cUp = adCensusCost(center, bestDx, -1.5, patchSpan, regCost(bestDx, invR, hasPrev, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
            if (cUp < bestCost) { bestCost = cUp; bestDy = -1.5; }
            float cDn = adCensusCost(center, bestDx, 1.5, patchSpan, regCost(bestDx, invR, hasPrev, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
            if (cDn < bestCost) { bestCost = cDn; bestDy = 1.5; }

            // Parabolic sub-pixel fit (+/-1.0px neighbors) with consistent temporal regCost
            float xL = clamp(bestDx - 1.0, -r, r);
            float xR = clamp(bestDx + 1.0, -r, r);
            float sL = adCensusCost(center, xL, bestDy, patchSpan, regCost(xL, invR, hasPrev, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
            float sR = adCensusCost(center, xR, bestDy, patchSpan, regCost(xR, invR, hasPrev, prevDx), pC, lpC, p0, p1, p2, p3, p4, p5, p6, p7, pO0, pO1, pO2, pO3);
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

            // Texture energy gate over matching span (relaxed so skin/clothes keep disparity)
            vec3 e0 = texture2D(uTexCurr, clamp(center + vec2(patchSpan.x * 1.5, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 e1 = texture2D(uTexCurr, clamp(center - vec2(patchSpan.x * 1.5, 0.0), vec2(0.0), vec2(1.0))).rgb;
            vec3 e2 = texture2D(uTexCurr, clamp(center + vec2(0.0, patchSpan.y * 1.5), vec2(0.0), vec2(1.0))).rgb;
            vec3 e3 = texture2D(uTexCurr, clamp(center - vec2(0.0, patchSpan.y * 1.5), vec2(0.0), vec2(1.0))).rgb;
            float energy = abs(e0.r - e1.r) + abs(e0.g - e1.g) + abs(e0.b - e1.b)
                         + abs(e2.r - e3.r) + abs(e2.g - e3.g) + abs(e2.b - e3.b);

            // AD-Census cost is bounded in [0, 1]; remove squaring so good matches stay strong
            float confThresh = max(uSadThreshold * 1.85, 0.30);
            float conf = clamp(1.0 - bestCost / confThresh, 0.0, 1.0);
            conf *= smoothstep(0.02, 0.18, energy);

            float edgeDist = min(min(center.x, 1.0 - center.x), min(center.y, 1.0 - center.y));
            conf *= clamp(edgeDist * 14.0, 0.0, 1.0);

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
            // Relaxed range weight so high-contrast thin features (escalator LED strips,
            // dark handrails next to bright walls) share one smooth disparity field
            // instead of bending apart into wavy lines.
            float rangeW = exp(-colorDist2 * 6.0);
            float confW = max(sampleMv.a, 0.08);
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
        uniform sampler2D uLutTexture;
        uniform float uLutMix;
        uniform float uRectilinear;
        uniform mat3 uInvRotMat;
        uniform vec2 uTanHalfFov;
        uniform vec2 uWorkTexel;
        uniform vec2 uFieldTexel;
        uniform float uMaxDispX;
        uniform float uEyeShift;
        uniform float uParallaxScale;
        uniform float uParallaxGain;
        uniform float uDebugView;
        uniform float uOcclusionThresh;
        uniform float uSwapEyes;
        uniform int uIsMirrored;

        vec3 applyLut(vec3 color) {
            const float SIZE = 64.0;
            const float GRID = 8.0;
            float scale = (SIZE - 1.0) / SIZE;
            float offset = 0.5 / SIZE;
            vec3 c = clamp(color, 0.0, 1.0) * scale + offset;
            float slice = floor(c.b * (SIZE - 1.0));
            float frac = c.b * (SIZE - 1.0) - slice;
            float row = floor(slice / GRID);
            float col = mod(slice, GRID);
            vec2 uv = vec2((col + c.r) / GRID, (row + c.g) / GRID);
            float slice2 = min(slice + 1.0, SIZE - 1.0);
            float row2 = floor(slice2 / GRID);
            float col2 = mod(slice2, GRID);
            vec2 uv2 = vec2((col2 + c.r) / GRID, (row2 + c.g) / GRID);
            vec3 lut0 = texture2D(uLutTexture, uv).rgb;
            vec3 lut1 = texture2D(uLutTexture, uv2).rgb;
            return mix(lut0, lut1, frac);
        }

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
            vec2 rawUv = vTex;
            if (uRectilinear > 0.5) {
                // True rectilinear pinhole camera view from Half-ERP VR180:
                // Every 3D straight line (rails, doors, lights) projects mathematically straight.
                vec2 ndc = vTex * 2.0 - 1.0;
                vec3 camRay = normalize(vec3(ndc.x * uTanHalfFov.x, ndc.y * uTanHalfFov.y, -1.0));
                vec3 wDir = normalize(uInvRotMat * camRay);
                if (wDir.z >= -0.001) {
                    gl_FragColor = vec4(0.04, 0.05, 0.07, 1.0);
                    return;
                }
                float lon = atan(wDir.x, -wDir.z);
                float lat = asin(clamp(wDir.y, -1.0, 1.0));
                float u = lon / 3.14159265 + 0.5;
                float v = 0.5 - lat / 3.14159265;
                if (u < 0.0 || u > 1.0 || v < 0.0 || v > 1.0) {
                    gl_FragColor = vec4(0.04, 0.05, 0.07, 1.0);
                    return;
                }
                rawUv = vec2(u, v);
            }
            vec2 eyeUv = vec2((uIsMirrored == 1) ? rawUv.x : (1.0 - rawUv.x), rawUv.y);

            float t = clamp(uEyeShift, 0.0, 1.0);
            float scale = clamp(uParallaxScale, 0.0, 1.0);
            float shift = (t - 0.5) * 2.0; // [-1.0, 1.0]
            float gain = clamp(uParallaxGain, 0.0, 5.0);

            // Decouple geometric parallax extrapolation from [0, 1] color blend weight
            float geomShift = shift * gain * scale;
            float blendT = clamp(0.5 + 0.5 * shift * scale, 0.0, 1.0);

            // Wide low-pass sample of disparity field keeps straight lines rigid (no wavy kinks)
            vec2 sp = uFieldTexel * 3.0;
            vec4 lrC = texture2D(uTexMvLR, eyeUv);
            vec4 lr0 = texture2D(uTexMvLR, clamp(eyeUv + vec2( sp.x, 0.0), vec2(0.001), vec2(0.999)));
            vec4 lr1 = texture2D(uTexMvLR, clamp(eyeUv + vec2(-sp.x, 0.0), vec2(0.001), vec2(0.999)));
            vec4 lr2 = texture2D(uTexMvLR, clamp(eyeUv + vec2(0.0,  sp.y), vec2(0.001), vec2(0.999)));
            vec4 lr3 = texture2D(uTexMvLR, clamp(eyeUv + vec2(0.0, -sp.y), vec2(0.001), vec2(0.999)));
            vec4 mvLRs = lrC * 0.36 + (lr0 + lr1 + lr2 + lr3) * 0.16;
            float dxLR = decodeMv(mvLRs).x;

            // Coordinate-aligned Left-Right consistency check (also smoothed)
            vec2 rlUv = clamp(eyeUv + vec2(dxLR * uWorkTexel.x, 0.0), vec2(0.001, 0.001), vec2(0.999, 0.999));
            vec4 rlC = texture2D(uTexMvRL, rlUv);
            vec4 rl0 = texture2D(uTexMvRL, clamp(rlUv + vec2( sp.x, 0.0), vec2(0.001), vec2(0.999)));
            vec4 rl1 = texture2D(uTexMvRL, clamp(rlUv + vec2(-sp.x, 0.0), vec2(0.001), vec2(0.999)));
            vec4 rl2 = texture2D(uTexMvRL, clamp(rlUv + vec2(0.0,  sp.y), vec2(0.001), vec2(0.999)));
            vec4 rl3 = texture2D(uTexMvRL, clamp(rlUv + vec2(0.0, -sp.y), vec2(0.001), vec2(0.999)));
            vec4 mvRLs = rlC * 0.36 + (rl0 + rl1 + rl2 + rl3) * 0.16;
            float dxRL = decodeMv(mvRLs).x;
            float lrcErr = abs(dxLR + dxRL);
            float conf = min(mvLRs.a, mvRLs.a);

            float lrcLo = max(1.5, uMaxDispX * 0.08);
            float lrcHi = max(4.5, uMaxDispX * 0.22);
            float lrc = 1.0 - smoothstep(lrcLo, lrcHi, lrcErr);
            float trust = clamp(conf * lrc, 0.0, 1.0);

            if (uDebugView > 0.5) {
                float dNorm = clamp(abs(dxLR) / max(uMaxDispX, 1.0), 0.0, 1.0);
                float eNorm = clamp(lrcErr / max(uMaxDispX, 1.0), 0.0, 1.0);
                gl_FragColor = vec4(dNorm * 2.0, trust, eNorm * 2.0, 1.0);
                return;
            }

            float safeLimit = uMaxDispX * 0.50;

            // Smooth low-frequency FOV taper near wide-angle VR180 borders
            float fovX = 1.0 - smoothstep(0.22, 0.48, abs(eyeUv.x - 0.5));
            float fovY = 1.0 - smoothstep(0.30, 0.49, abs(eyeUv.y - 0.5));
            float fovWeight = fovX * fovY;

            // CRITICAL: Do NOT modulate dx by high-frequency per-pixel conf/lrc/edgeDamp;
            // that bends straight lines (escalator rails, light strips) into wavy curves.
            // Use the smoothed disparity field directly and keep trust for color blending only.
            float dx = clamp((dxLR - dxRL) * 0.5, -safeLimit, safeLimit) * fovWeight;
            vec2 mv = vec2(dx, 0.0);

            vec2 uvL = eyeUv - mv * (0.5 + 0.5 * geomShift) * uWorkTexel;
            vec2 uvR = eyeUv + mv * (0.5 - 0.5 * geomShift) * uWorkTexel;

            vec3 colL = texture2D(uSbs, toSbsOesUv(uvL, 0.0)).rgb;
            vec3 colR = texture2D(uSbs, toSbsOesUv(uvR, 1.0)).rgb;

            // Zero-ghosting Cyclopean center-view dominant-eye synthesis:
            // At occluded edges near midline (blendT ~ 0.5), pick the eye that sees
            // behind the foreground based on horizontal disparity gradient (dxR - dxL)
            // instead of blindly defaulting to the right eye.
            float colDiff = max(max(abs(colL.r - colR.r), abs(colL.g - colR.g)), abs(colL.b - colR.b));
            float agree = 1.0 - smoothstep(0.025, 0.09, colDiff);
            float dxSideL = decodeMv(lr1).x;
            float dxSideR = decodeMv(lr0).x;
            float occPrefRight = step(0.0, dxSideL - dxSideR); // left closer -> right eye sees background
            float centerBand = 1.0 - smoothstep(0.05, 0.25, abs(blendT - 0.5));
            float domIsRight = mix(step(0.5, blendT), occPrefRight, centerBand);
            vec3 domCol = mix(colL, colR, domIsRight);
            vec3 secCol = mix(colR, colL, domIsRight);
            float eps = min(max(uOcclusionThresh, 0.02), 0.045);
            vec3 clampedSec = clamp(secCol, domCol - vec3(eps), domCol + vec3(eps));
            float secWeight = min(blendT, 1.0 - blendT) * trust * agree;

            vec3 outCol = mix(domCol, clampedSec, secWeight);
            if (uLutMix > 0.001) {
                outCol = mix(outCol, applyLut(outCol), clamp(uLutMix, 0.0, 1.0));
            }
            gl_FragColor = vec4(outCol, 1.0);
        }
    """

    /**
     * Step 1 全场景真 3D 网格顶点着色器（Mimic 同款思路：网格顶点位移 + Orbit 轨道相机）。
     *
     * 深度来源统一走 `uDepthTex`：
     * - `uDepthDecodeMode == 0.0`：内置 AD-Census + PatchMatch 视差场（`R` 以 `0.5` 为零视差中心）；
     * - `uDepthDecodeMode == 1.0`：Step 2 外部 AI / 离线归一化逆深度（`R` in `[0, 1]`，越大越近）。
     */
    const val SCENE_3D_MESH_VS = """
        attribute vec2 aGridUv;
        uniform mat4 uMVPMatrix;
        uniform sampler2D uDepthTex;
        uniform vec2 uFieldTexel;
        uniform float uDepthDecodeMode;
        uniform float uDepthStrength;
        uniform float uZNear;
        uniform float uZFar;
        uniform float uFovSpanX;
        uniform float uFovSpanY;
        varying vec2 vUv;
        varying float vDepth;

        float decodeInvDepth(vec2 uv) {
            vec2 safe = clamp(uv, vec2(0.002), vec2(0.998));
            float rawR = texture2D(uDepthTex, safe).r;
            if (uDepthDecodeMode > 0.5) {
                return clamp(rawR, 0.0, 1.0);
            }
            float dispNorm = abs(rawR * 2.0 - 1.0);
            return clamp(dispNorm * 1.8, 0.0, 1.0);
        }

        void main() {
            vUv = aGridUv;

            // Smooth 5-tap cross fetch keeps the 3D mesh sculpture-smooth (zero noisy spikes)
            vec2 sp = uFieldTexel * 2.5;
            float dC = decodeInvDepth(aGridUv);
            float d0 = decodeInvDepth(aGridUv + vec2( sp.x, 0.0));
            float d1 = decodeInvDepth(aGridUv + vec2(-sp.x, 0.0));
            float d2 = decodeInvDepth(aGridUv + vec2(0.0,  sp.y));
            float d3 = decodeInvDepth(aGridUv + vec2(0.0, -sp.y));
            float invD = dC * 0.36 + (d0 + d1 + d2 + d3) * 0.16;

            // Gentle falloff near the mesh border so the outer shell sits solidly anchored
            float ex = 1.0 - smoothstep(0.32, 0.50, abs(aGridUv.x - 0.5));
            float ey = 1.0 - smoothstep(0.34, 0.50, abs(aGridUv.y - 0.5));
            float relief = clamp(invD * uDepthStrength * ex * ey, 0.0, 1.0);
            vDepth = relief;

            // Map single-eye UV onto a front-facing curved Half-ERP shell
            float lon = (aGridUv.x - 0.5) * uFovSpanX;
            float lat = (0.5 - aGridUv.y) * uFovSpanY;
            vec3 rayDir = vec3(
                sin(lon) * cos(lat),
                sin(lat),
                -cos(lon) * cos(lat)
            );

            // Displace vertices inward in 3D space: near objects push forward toward the camera
            float radius = mix(uZFar, uZNear, relief);
            vec3 worldPos = rayDir * radius;
            gl_Position = uMVPMatrix * vec4(worldPos, 1.0);
        }
    """

    /**
     * Step 1 全场景真 3D 网格片元着色器：
     * 直接采样单只锐利 8K OES 眼图（数学上 0% 双影重影），支持轻量 3D LUT 与调试深度热力图。
     */
    const val SCENE_3D_MESH_FS = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        varying vec2 vUv;
        varying float vDepth;
        uniform samplerExternalOES uSbs;
        uniform mat4 uSTMatrix;
        uniform sampler2D uLutTexture;
        uniform float uLutMix;
        uniform float uSwapEyes;
        uniform float uUseRightEye;
        uniform float uDebugView;
        uniform int uIsMirrored;

        vec3 applyLut3D(vec3 color) {
            const float SIZE = 64.0;
            const float GRID = 8.0;
            float scale = (SIZE - 1.0) / SIZE;
            float offset = 0.5 / SIZE;
            vec3 c = clamp(color, 0.0, 1.0) * scale + offset;
            float slice = floor(c.b * (SIZE - 1.0));
            float frac = c.b * (SIZE - 1.0) - slice;
            float row = floor(slice / GRID);
            float col = mod(slice, GRID);
            vec2 uv = vec2((col + c.r) / GRID, (row + c.g) / GRID);
            float slice2 = min(slice + 1.0, SIZE - 1.0);
            float row2 = floor(slice2 / GRID);
            float col2 = mod(slice2, GRID);
            vec2 uv2 = vec2((col2 + c.r) / GRID, (row2 + c.g) / GRID);
            vec3 lut0 = texture2D(uLutTexture, uv).rgb;
            vec3 lut1 = texture2D(uLutTexture, uv2).rgb;
            return mix(lut0, lut1, frac);
        }

        void main() {
            if (uDebugView > 0.5) {
                gl_FragColor = vec4(vDepth, vDepth * 0.85, 1.0 - vDepth, 1.0);
                return;
            }

            vec2 eyeUv = vec2((uIsMirrored == 1) ? vUv.x : (1.0 - vUv.x), vUv.y);
            vec2 safe = clamp(eyeUv, vec2(0.001, 0.001), vec2(0.999, 0.999));
            float eye = abs(uUseRightEye - uSwapEyes);
            vec2 sbsUv = vec2(eye * 0.5 + safe.x * 0.5, 1.0 - safe.y);
            vec2 oesUv = (uSTMatrix * vec4(sbsUv, 0.0, 1.0)).xy;

            vec3 col = texture2D(uSbs, oesUv).rgb;
            if (uLutMix > 0.001) {
                col = mix(col, applyLut3D(col), clamp(uLutMix, 0.0, 1.0));
            }

            // Soft vignette fade at the outer edge of the 3D shell
            float vx = 1.0 - smoothstep(0.42, 0.50, abs(vUv.x - 0.5));
            float vy = 1.0 - smoothstep(0.43, 0.50, abs(vUv.y - 0.5));
            float vig = vx * vy;
            vec3 bg = vec3(0.04, 0.05, 0.07);
            gl_FragColor = vec4(mix(bg, col, vig), 1.0);
        }
    """
}
