#include <jni.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#include "gpu.h"
#include "mat.h"
#include "net.h"

namespace {

constexpr const char* kTag = "MosaicNcnnJni";
constexpr int kDefaultInputSize = 320;
constexpr int kDflRegMax = 16;
constexpr int kSegMaskCoeffs = 32;

std::once_flag gMosaicVkOnce;
int gMosaicVkCount = 0;

int ensureVulkanGpu() {
    std::call_once(gMosaicVkOnce, []() {
        const int ret = ncnn::create_gpu_instance();
        gMosaicVkCount = (ret == 0) ? ncnn::get_gpu_count() : 0;
        __android_log_print(
            ANDROID_LOG_INFO,
            kTag,
            "Mosaic NCNN Vulkan 初始化: ret=%d gpu_count=%d",
            ret,
            gMosaicVkCount
        );
    });
    return gMosaicVkCount;
}

struct DetBox {
    float x0;
    float y0;
    float x1;
    float y1;
    float score;
};

float iou(const DetBox& a, const DetBox& b) {
    const float ix0 = std::max(a.x0, b.x0);
    const float iy0 = std::max(a.y0, b.y0);
    const float ix1 = std::min(a.x1, b.x1);
    const float iy1 = std::min(a.y1, b.y1);
    const float iw = std::max(0.0f, ix1 - ix0);
    const float ih = std::max(0.0f, iy1 - iy0);
    const float inter = iw * ih;
    if (inter <= 0.0f) return 0.0f;
    const float areaA = (a.x1 - a.x0) * (a.y1 - a.y0);
    const float areaB = (b.x1 - b.x0) * (b.y1 - b.y0);
    return inter / std::max(1e-6f, areaA + areaB - inter);
}

struct MosaicNcnnHolder {
    ncnn::Net net;
    bool vulkanActive = false;
    int inputSize = kDefaultInputSize;
    int numClasses = 3;
    int targetClass = -1; // -1 = 全部类别取最高分; >=0 = 仅匹配指定类别
    bool isRawYoloSeg = false;
    std::mutex inferMutex;
    std::vector<uint8_t> uprightRgba;
};

void configureNet(
    MosaicNcnnHolder* holder,
    bool useVulkan,
    int inputSize,
    int numClasses,
    int targetClass,
    bool isRawYoloSeg
) {
    const bool useVk = useVulkan && (ensureVulkanGpu() > 0);
    holder->net.opt.use_vulkan_compute = useVk;
    holder->net.opt.use_fp16_packed = true;
    holder->net.opt.use_fp16_storage = true;
    holder->net.opt.use_fp16_arithmetic = true;
    holder->net.opt.use_packing_layout = true;
    holder->net.opt.num_threads = useVk ? 2 : 4;
    holder->vulkanActive = useVk;
    holder->inputSize = (inputSize > 0) ? inputSize : kDefaultInputSize;
    holder->numClasses = numClasses;
    holder->targetClass = targetClass;
    holder->isRawYoloSeg = isRawYoloSeg;
    holder->uprightRgba.resize(static_cast<size_t>(holder->inputSize) * holder->inputSize * 4);
}

inline float sigmoid(float x) {
    return 1.0f / (1.0f + std::exp(-x));
}

float dflSoftmaxExpectation(const ncnn::Mat& out, int rowBase, int anchorIdx) {
    float maxV = out.row(rowBase)[anchorIdx];
    for (int k = 1; k < kDflRegMax; ++k) {
        const float v = out.row(rowBase + k)[anchorIdx];
        if (v > maxV) maxV = v;
    }
    float sumExp = 0.0f;
    float acc = 0.0f;
    for (int k = 0; k < kDflRegMax; ++k) {
        const float e = std::exp(out.row(rowBase + k)[anchorIdx] - maxV);
        sumExp += e;
        acc += e * static_cast<float>(k);
    }
    return (sumExp > 0.0f) ? (acc / sumExp) : 0.0f;
}

void decodeRawYolo11Seg(
    const ncnn::Mat& out,
    int inputSize,
    int numClasses,
    int targetClass,
    float confThresh,
    float scale,
    float padX,
    float padY,
    int srcW,
    int srcH,
    std::vector<DetBox>& candidates
) {
    const int boxCh = 4 * kDflRegMax; // 64
    if (out.h < boxCh + numClasses || out.w <= 0) return;

    const int strides[3] = {8, 16, 32};
    int anchorOffset = 0;
    const float invSrcW = 1.0f / static_cast<float>(std::max(1, srcW));
    const float invSrcH = 1.0f / static_cast<float>(std::max(1, srcH));
    const float invScale = (scale > 1e-6f) ? (1.0f / scale) : 1.0f;

    for (int sIdx = 0; sIdx < 3; ++sIdx) {
        const int stride = strides[sIdx];
        const int grid = inputSize / stride;
        const int count = grid * grid;
        if (anchorOffset + count > out.w) break;

        for (int gy = 0; gy < grid; ++gy) {
            for (int gx = 0; gx < grid; ++gx) {
                const int idx = anchorOffset + gy * grid + gx;
                float bestLogit = -1e9f;
                if (targetClass >= 0 && targetClass < numClasses) {
                    bestLogit = out.row(boxCh + targetClass)[idx];
                } else {
                    for (int c = 0; c < numClasses; ++c) {
                        const float l = out.row(boxCh + c)[idx];
                        if (l > bestLogit) bestLogit = l;
                    }
                }
                const float bestScore = sigmoid(bestLogit);
                if (bestScore < confThresh) continue;

                const float dL = dflSoftmaxExpectation(out, 0 * kDflRegMax, idx) * stride;
                const float dT = dflSoftmaxExpectation(out, 1 * kDflRegMax, idx) * stride;
                const float dR = dflSoftmaxExpectation(out, 2 * kDflRegMax, idx) * stride;
                const float dB = dflSoftmaxExpectation(out, 3 * kDflRegMax, idx) * stride;

                const float ax = (static_cast<float>(gx) + 0.5f) * stride;
                const float ay = (static_cast<float>(gy) + 0.5f) * stride;

                const float x0 = ((ax - dL) - padX) * invScale * invSrcW;
                const float y0 = ((ay - dT) - padY) * invScale * invSrcH;
                const float x1 = ((ax + dR) - padX) * invScale * invSrcW;
                const float y1 = ((ay + dB) - padY) * invScale * invSrcH;

                DetBox b;
                b.x0 = std::clamp(x0, 0.0f, 1.0f);
                b.y0 = std::clamp(y0, 0.0f, 1.0f);
                b.x1 = std::clamp(x1, 0.0f, 1.0f);
                b.y1 = std::clamp(y1, 0.0f, 1.0f);
                b.score = bestScore;
                if (b.x1 > b.x0 && b.y1 > b.y0) candidates.push_back(b);
            }
        }
        anchorOffset += count;
    }
}

void prepareLetterboxMat(
    const uint8_t* uprightRgba,
    int srcW,
    int srcH,
    int dstSize,
    ncnn::Mat& outIn,
    float& outScale,
    float& outPadX,
    float& outPadY
) {
    const float r = std::min(
        static_cast<float>(dstSize) / static_cast<float>(std::max(1, srcW)),
        static_cast<float>(dstSize) / static_cast<float>(std::max(1, srcH))
    );
    const int newW = std::max(1, static_cast<int>(std::round(srcW * r)));
    const int newH = std::max(1, static_cast<int>(std::round(srcH * r)));
    const int dw = dstSize - newW;
    const int dh = dstSize - newH;
    const int padLeft = dw / 2;
    const int padRight = dw - padLeft;
    const int padTop = dh / 2;
    const int padBottom = dh - padTop;

    ncnn::Mat resized;
    if (newW == srcW && newH == srcH) {
        resized = ncnn::Mat::from_pixels(uprightRgba, ncnn::Mat::PIXEL_RGBA2RGB, srcW, srcH);
    } else {
        resized = ncnn::Mat::from_pixels_resize(
            uprightRgba,
            ncnn::Mat::PIXEL_RGBA2RGB,
            srcW,
            srcH,
            newW,
            newH
        );
    }

    if (dw > 0 || dh > 0) {
        ncnn::copy_make_border(
            resized,
            outIn,
            padTop,
            padBottom,
            padLeft,
            padRight,
            ncnn::BORDER_CONSTANT,
            114.0f
        );
    } else {
        outIn = resized;
    }

    const float normVals[3] = {1.0f / 255.0f, 1.0f / 255.0f, 1.0f / 255.0f};
    outIn.substract_mean_normalize(nullptr, normVals);
    outScale = r;
    outPadX = static_cast<float>(padLeft);
    outPadY = static_cast<float>(padTop);
}

std::string toStdString(JNIEnv* env, jstring s) {
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string res = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return res;
}

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_vr_MosaicNcnnDetector_nativeCreateFromAssets(
    JNIEnv* env,
    jclass /*clazz*/,
    jobject jAssetManager,
    jstring jParamAsset,
    jstring jBinAsset,
    jboolean jUseVulkan,
    jint numClasses,
    jint targetClass
) {
    if (!jAssetManager || !jParamAsset || !jBinAsset) return 0;
    AAssetManager* mgr = AAssetManager_fromJava(env, jAssetManager);
    if (!mgr) return 0;

    const std::string paramName = toStdString(env, jParamAsset);
    const std::string binName = toStdString(env, jBinAsset);

    auto holder = std::make_unique<MosaicNcnnHolder>();
    configureNet(holder.get(), jUseVulkan == JNI_TRUE, kDefaultInputSize, numClasses, targetClass, false);

    if (holder->net.load_param(mgr, paramName.c_str()) != 0 ||
        holder->net.load_model(mgr, binName.c_str()) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "从 assets 加载模型失败: %s", paramName.c_str());
        return 0;
    }

    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "Mosaic NCNN(assets) 加载成功: %s (vulkan=%d classes=%d target=%d)",
        paramName.c_str(),
        holder->vulkanActive ? 1 : 0,
        numClasses,
        targetClass
    );
    return reinterpret_cast<jlong>(holder.release());
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_vr_MosaicNcnnDetector_nativeCreateFromFiles(
    JNIEnv* env,
    jclass /*clazz*/,
    jstring jParamPath,
    jstring jBinPath,
    jboolean jUseVulkan,
    jint numClasses,
    jint targetClass
) {
    if (!jParamPath || !jBinPath) return 0;
    const std::string paramPath = toStdString(env, jParamPath);
    const std::string binPath = toStdString(env, jBinPath);

    auto holder = std::make_unique<MosaicNcnnHolder>();
    configureNet(holder.get(), jUseVulkan == JNI_TRUE, kDefaultInputSize, numClasses, targetClass, false);

    if (holder->net.load_param(paramPath.c_str()) != 0 ||
        holder->net.load_model(binPath.c_str()) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "从文件加载模型失败: %s", paramPath.c_str());
        return 0;
    }

    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "Mosaic NCNN(file) 加载成功: %s (vulkan=%d classes=%d target=%d)",
        paramPath.c_str(),
        holder->vulkanActive ? 1 : 0,
        numClasses,
        targetClass
    );
    return reinterpret_cast<jlong>(holder.release());
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_vr_MosaicNcnnDetector_nativeCreateFromFilesEx(
    JNIEnv* env,
    jclass /*clazz*/,
    jstring jParamPath,
    jstring jBinPath,
    jboolean jUseVulkan,
    jint inputSize,
    jint numClasses,
    jint targetClass,
    jboolean jIsRawYoloSeg
) {
    if (!jParamPath || !jBinPath) return 0;
    const std::string paramPath = toStdString(env, jParamPath);
    const std::string binPath = toStdString(env, jBinPath);

    auto holder = std::make_unique<MosaicNcnnHolder>();
    configureNet(
        holder.get(),
        jUseVulkan == JNI_TRUE,
        inputSize,
        numClasses,
        targetClass,
        jIsRawYoloSeg == JNI_TRUE
    );

    if (holder->net.load_param(paramPath.c_str()) != 0 ||
        holder->net.load_model(binPath.c_str()) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "从文件加载模型失败(Ex): %s", paramPath.c_str());
        return 0;
    }

    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "Mosaic NCNN(fileEx) 加载成功: %s (vulkan=%d size=%d classes=%d target=%d rawSeg=%d)",
        paramPath.c_str(),
        holder->vulkanActive ? 1 : 0,
        holder->inputSize,
        numClasses,
        targetClass,
        holder->isRawYoloSeg ? 1 : 0
    );
    return reinterpret_cast<jlong>(holder.release());
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_example_vr_MosaicNcnnDetector_nativeBenchmark(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jint warmup,
    jint runs
) {
    if (handle == 0 || runs <= 0) return nullptr;
    auto* holder = reinterpret_cast<MosaicNcnnHolder*>(handle);
    std::lock_guard<std::mutex> lock(holder->inferMutex);

    const int sz = holder->inputSize;
    std::vector<uint8_t> dummy(static_cast<size_t>(sz) * sz * 4, 128);
    ncnn::Mat in = ncnn::Mat::from_pixels(dummy.data(), ncnn::Mat::PIXEL_RGBA2RGB, sz, sz);
    const float normVals[3] = {1.0f / 255.0f, 1.0f / 255.0f, 1.0f / 255.0f};
    in.substract_mean_normalize(nullptr, normVals);

    const int safeWarmup = std::max(0, static_cast<int>(warmup));
    for (int i = 0; i < safeWarmup; ++i) {
        ncnn::Extractor ex = holder->net.create_extractor();
        ex.input("in0", in);
        ncnn::Mat out;
        ex.extract("out0", out);
    }

    double sumInfer = 0.0;
    double sumDecode = 0.0;
    double minTotal = 1e9;
    double maxTotal = 0.0;
    int lastW = 0, lastH = 0, lastDetCount = 0;
    std::vector<DetBox> cands;
    cands.reserve(64);

    for (int i = 0; i < runs; ++i) {
        cands.clear();
        const auto t0 = std::chrono::steady_clock::now();
        ncnn::Extractor ex = holder->net.create_extractor();
        if (ex.input("in0", in) != 0) return nullptr;
        ncnn::Mat out;
        if (ex.extract("out0", out) != 0) return nullptr;
        const auto t1 = std::chrono::steady_clock::now();
        lastW = out.w;
        lastH = out.h;
        if (holder->isRawYoloSeg) {
            decodeRawYolo11Seg(out, sz, holder->numClasses, holder->targetClass, 0.25f, 1.0f, 0.0f, 0.0f, sz, sz, cands);
        }
        const auto t2 = std::chrono::steady_clock::now();
        lastDetCount = static_cast<int>(cands.size());
        const double inferMs = std::chrono::duration<double, std::milli>(t1 - t0).count();
        const double decodeMs = std::chrono::duration<double, std::milli>(t2 - t1).count();
        const double totalMs = inferMs + decodeMs;
        sumInfer += inferMs;
        sumDecode += decodeMs;
        if (totalMs < minTotal) minTotal = totalMs;
        if (totalMs > maxTotal) maxTotal = totalMs;
    }

    const float avgInfer = static_cast<float>(sumInfer / runs);
    const float avgDecode = static_cast<float>(sumDecode / runs);
    const float avgTotal = avgInfer + avgDecode;
    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "BENCH(vulkan=%d size=%d rawSeg=%d): avg=%.2fms (infer=%.2fms decode=%.2fms) min=%.2fms max=%.2fms out=%dx%d dets=%d",
        holder->vulkanActive ? 1 : 0,
        sz,
        holder->isRawYoloSeg ? 1 : 0,
        avgTotal,
        avgInfer,
        avgDecode,
        minTotal,
        maxTotal,
        lastW,
        lastH,
        lastDetCount
    );

    jfloat res[7] = {
        avgTotal,
        static_cast<float>(minTotal),
        static_cast<float>(maxTotal),
        holder->vulkanActive ? 1.0f : 0.0f,
        static_cast<float>(lastW),
        static_cast<float>(lastH),
        avgDecode
    };
    jfloatArray arr = env->NewFloatArray(7);
    if (!arr) return nullptr;
    env->SetFloatArrayRegion(arr, 0, 7, res);
    return arr;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_vr_MosaicNcnnDetector_nativeIsVulkanActive(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    if (handle == 0) return JNI_FALSE;
    return reinterpret_cast<MosaicNcnnHolder*>(handle)->vulkanActive ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_example_vr_MosaicNcnnDetector_nativeDetect(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jobject jRgbaBuffer,
    jint width,
    jint height,
    jfloat confThresh
) {
    if (handle == 0 || !jRgbaBuffer || width <= 0 || height <= 0) {
        return nullptr;
    }
    auto* srcBytes = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jRgbaBuffer));
    const jlong cap = env->GetDirectBufferCapacity(jRgbaBuffer);
    if (!srcBytes || cap < static_cast<jlong>(width) * height * 4) return nullptr;

    auto* holder = reinterpret_cast<MosaicNcnnHolder*>(handle);
    std::lock_guard<std::mutex> lock(holder->inferMutex);

    const size_t needBytes = static_cast<size_t>(width) * height * 4;
    if (holder->uprightRgba.size() < needBytes) {
        holder->uprightRgba.resize(needBytes);
    }

    const size_t rowBytes = static_cast<size_t>(width) * 4;
    for (int y = 0; y < height; ++y) {
        std::memcpy(
            holder->uprightRgba.data() + static_cast<size_t>(y) * rowBytes,
            srcBytes + static_cast<size_t>(height - 1 - y) * rowBytes,
            rowBytes
        );
    }

    ncnn::Mat in;
    float lbScale = 1.0f, lbPadX = 0.0f, lbPadY = 0.0f;
    if (holder->isRawYoloSeg || width != holder->inputSize || height != holder->inputSize) {
        prepareLetterboxMat(
            holder->uprightRgba.data(),
            width,
            height,
            holder->inputSize,
            in,
            lbScale,
            lbPadX,
            lbPadY
        );
    } else {
        in = ncnn::Mat::from_pixels(
            holder->uprightRgba.data(),
            ncnn::Mat::PIXEL_RGBA2RGB,
            holder->inputSize,
            holder->inputSize
        );
        const float normVals[3] = {1.0f / 255.0f, 1.0f / 255.0f, 1.0f / 255.0f};
        in.substract_mean_normalize(nullptr, normVals);
    }

    ncnn::Extractor ex = holder->net.create_extractor();
    if (ex.input("in0", in) != 0) return nullptr;

    ncnn::Mat out;
    if (ex.extract("out0", out) != 0) return nullptr;

    std::vector<DetBox> candidates;
    const bool detectedRawSeg = holder->isRawYoloSeg ||
        (out.h == (4 * kDflRegMax + holder->numClasses + kSegMaskCoeffs));
    if (detectedRawSeg) {
        decodeRawYolo11Seg(
            out,
            holder->inputSize,
            holder->numClasses,
            holder->targetClass,
            confThresh,
            lbScale,
            lbPadX,
            lbPadY,
            width,
            height,
            candidates
        );
    } else {
        if (out.h < 4 + holder->numClasses || out.w <= 0) return nullptr;

        const float* rowCx = out.row(0);
        const float* rowCy = out.row(1);
        const float* rowBw = out.row(2);
        const float* rowBh = out.row(3);
        const float invIn = 1.0f / static_cast<float>(holder->inputSize);

        for (int i = 0; i < out.w; ++i) {
            float bestScore = 0.0f;
            if (holder->targetClass >= 0 && holder->targetClass < holder->numClasses) {
                bestScore = out.row(4 + holder->targetClass)[i];
            } else {
                for (int c = 0; c < holder->numClasses; ++c) {
                    const float s = out.row(4 + c)[i];
                    if (s > bestScore) bestScore = s;
                }
            }
            if (bestScore < confThresh) continue;

            const float cx = rowCx[i];
            const float cy = rowCy[i];
            const float bw = rowBw[i];
            const float bh = rowBh[i];
            if (bw <= 1.0f || bh <= 1.0f) continue;

            DetBox b;
            b.x0 = std::clamp((cx - bw * 0.5f) * invIn, 0.0f, 1.0f);
            b.y0 = std::clamp((cy - bh * 0.5f) * invIn, 0.0f, 1.0f);
            b.x1 = std::clamp((cx + bw * 0.5f) * invIn, 0.0f, 1.0f);
            b.y1 = std::clamp((cy + bh * 0.5f) * invIn, 0.0f, 1.0f);
            b.score = bestScore;
            if (b.x1 > b.x0 && b.y1 > b.y0) candidates.push_back(b);
        }
    }

    if (candidates.empty()) return nullptr;

    std::sort(candidates.begin(), candidates.end(), [](const DetBox& a, const DetBox& b) {
        return a.score > b.score;
    });

    std::vector<DetBox> kept;
    for (const auto& cand : candidates) {
        bool suppressed = false;
        for (const auto& k : kept) {
            if (iou(cand, k) >= 0.45f) {
                suppressed = true;
                break;
            }
        }
        if (!suppressed) kept.push_back(cand);
    }

    float u0 = 1.0f, topY = 1.0f, u1 = 0.0f, botY = 0.0f;
    for (const auto& k : kept) {
        u0 = std::min(u0, k.x0);
        topY = std::min(topY, k.y0);
        u1 = std::max(u1, k.x1);
        botY = std::max(botY, k.y1);
    }
    const float padX = (u1 - u0) * 0.06f + 0.015f;
    const float padY = (botY - topY) * 0.06f + 0.015f;
    u0 = std::clamp(u0 - padX, 0.0f, 1.0f);
    u1 = std::clamp(u1 + padX, 0.0f, 1.0f);
    const float v0 = std::clamp(1.0f - (botY + padY), 0.0f, 1.0f);
    const float v1 = std::clamp(1.0f - (topY - padY), 0.0f, 1.0f);

    if (u1 <= u0 || v1 <= v0) return nullptr;

    jfloat outRect[4] = {u0, v0, u1, v1};
    jfloatArray arr = env->NewFloatArray(4);
    if (!arr) return nullptr;
    env->SetFloatArrayRegion(arr, 0, 4, outRect);
    return arr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_vr_MosaicNcnnDetector_nativeRelease(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    if (handle == 0) return;
    delete reinterpret_cast<MosaicNcnnHolder*>(handle);
}

// ============================================================================
// MosaicNcnnRestorer: 256x256 single-frame LiteRestoreNetV2 (NCNN Vulkan FP16)
// ============================================================================

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_vr_MosaicNcnnRestorer_nativeCreate(
    JNIEnv* env,
    jclass /*clazz*/,
    jstring jParamPath,
    jstring jBinPath,
    jboolean jUseVulkan,
    jint inputSize
) {
    if (!jParamPath || !jBinPath) return 0;
    const std::string paramPath = toStdString(env, jParamPath);
    const std::string binPath = toStdString(env, jBinPath);

    auto holder = std::make_unique<MosaicNcnnHolder>();
    configureNet(holder.get(), jUseVulkan == JNI_TRUE, inputSize > 0 ? inputSize : 256, 0, -1, false);

    if (holder->net.load_param(paramPath.c_str()) != 0 ||
        holder->net.load_model(binPath.c_str()) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "MosaicNcnnRestorer 加载失败: %s", paramPath.c_str());
        return 0;
    }

    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "MosaicNcnnRestorer 加载成功: %s (vulkan=%d size=%d)",
        paramPath.c_str(),
        holder->vulkanActive ? 1 : 0,
        holder->inputSize
    );
    return reinterpret_cast<jlong>(holder.release());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_vr_MosaicNcnnRestorer_nativeIsVulkanActive(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    if (handle == 0) return JNI_FALSE;
    return reinterpret_cast<MosaicNcnnHolder*>(handle)->vulkanActive ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_vr_MosaicNcnnRestorer_nativeRestoreRgba(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jobject jRgbaIn,
    jobject jRgbaOut,
    jint width,
    jint height
) {
    if (handle == 0 || !jRgbaIn || !jRgbaOut || width <= 0 || height <= 0) return JNI_FALSE;
    auto* inBytes = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jRgbaIn));
    auto* outBytes = static_cast<uint8_t*>(env->GetDirectBufferAddress(jRgbaOut));
    const jlong inCap = env->GetDirectBufferCapacity(jRgbaIn);
    const jlong outCap = env->GetDirectBufferCapacity(jRgbaOut);
    const jlong need = static_cast<jlong>(width) * height * 4;
    if (!inBytes || !outBytes || inCap < need || outCap < need) return JNI_FALSE;

    auto* holder = reinterpret_cast<MosaicNcnnHolder*>(handle);
    std::lock_guard<std::mutex> lock(holder->inferMutex);

    const int sz = holder->inputSize;
    ncnn::Mat in = (width == sz && height == sz)
        ? ncnn::Mat::from_pixels(inBytes, ncnn::Mat::PIXEL_RGBA2RGB, width, height)
        : ncnn::Mat::from_pixels_resize(inBytes, ncnn::Mat::PIXEL_RGBA2RGB, width, height, sz, sz);
    const float normVals[3] = {1.0f / 255.0f, 1.0f / 255.0f, 1.0f / 255.0f};
    in.substract_mean_normalize(nullptr, normVals);

    ncnn::Extractor ex = holder->net.create_extractor();
    if (ex.input("in0", in) != 0) return JNI_FALSE;
    ncnn::Mat out;
    if (ex.extract("out0", out) != 0) return JNI_FALSE;

    const float meanVals[3] = {0.0f, 0.0f, 0.0f};
    const float denormVals[3] = {255.0f, 255.0f, 255.0f};
    out.substract_mean_normalize(meanVals, denormVals);

    if (out.w == width && out.h == height) {
        out.to_pixels(outBytes, ncnn::Mat::PIXEL_RGB2RGBA);
    } else {
        out.to_pixels_resize(outBytes, ncnn::Mat::PIXEL_RGB2RGBA, width, height);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_vr_MosaicNcnnRestorer_nativeRestoreTripletRgba(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jobject jPrevRgba,
    jobject jCurrRgba,
    jobject jNextRgba,
    jobject jMaskGray,
    jobject jRgbaOut,
    jint width,
    jint height
) {
    if (handle == 0 || !jPrevRgba || !jCurrRgba || !jNextRgba || !jRgbaOut || width <= 0 || height <= 0) {
        return JNI_FALSE;
    }
    auto* prevBytes = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jPrevRgba));
    auto* currBytes = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jCurrRgba));
    auto* nextBytes = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jNextRgba));
    auto* maskBytes = jMaskGray ? static_cast<const uint8_t*>(env->GetDirectBufferAddress(jMaskGray)) : nullptr;
    auto* outBytes = static_cast<uint8_t*>(env->GetDirectBufferAddress(jRgbaOut));

    const jlong needRgba = static_cast<jlong>(width) * height * 4;
    const jlong needMask = static_cast<jlong>(width) * height;
    if (!prevBytes || !currBytes || !nextBytes || !outBytes ||
        env->GetDirectBufferCapacity(jPrevRgba) < needRgba ||
        env->GetDirectBufferCapacity(jCurrRgba) < needRgba ||
        env->GetDirectBufferCapacity(jNextRgba) < needRgba ||
        env->GetDirectBufferCapacity(jRgbaOut) < needRgba ||
        (maskBytes && env->GetDirectBufferCapacity(jMaskGray) < needMask)) {
        return JNI_FALSE;
    }

    auto* holder = reinterpret_cast<MosaicNcnnHolder*>(handle);
    std::lock_guard<std::mutex> lock(holder->inferMutex);

    const int sz = holder->inputSize;
    auto toRgbNorm = [&](const uint8_t* src) {
        ncnn::Mat m = (width == sz && height == sz)
            ? ncnn::Mat::from_pixels(src, ncnn::Mat::PIXEL_RGBA2RGB, width, height)
            : ncnn::Mat::from_pixels_resize(src, ncnn::Mat::PIXEL_RGBA2RGB, width, height, sz, sz);
        const float normVals[3] = {1.0f / 255.0f, 1.0f / 255.0f, 1.0f / 255.0f};
        m.substract_mean_normalize(nullptr, normVals);
        return m;
    };

    ncnn::Mat mPrev = toRgbNorm(prevBytes);
    ncnn::Mat mCurr = toRgbNorm(currBytes);
    ncnn::Mat mNext = toRgbNorm(nextBytes);

    ncnn::Mat in10(sz, sz, 10);
    const size_t planeBytes = static_cast<size_t>(sz) * sz * sizeof(float);
    for (int c = 0; c < 3; ++c) {
        std::memcpy(in10.channel(c), mPrev.channel(c), planeBytes);
        std::memcpy(in10.channel(3 + c), mCurr.channel(c), planeBytes);
        std::memcpy(in10.channel(6 + c), mNext.channel(c), planeBytes);
    }
    float* maskDst = in10.channel(9);
    if (maskBytes) {
        ncnn::Mat mMask = (width == sz && height == sz)
            ? ncnn::Mat::from_pixels(maskBytes, ncnn::Mat::PIXEL_GRAY, width, height)
            : ncnn::Mat::from_pixels_resize(maskBytes, ncnn::Mat::PIXEL_GRAY, width, height, sz, sz);
        const float inv = 1.0f / 255.0f;
        const float* src = mMask.channel(0);
        const int count = sz * sz;
        for (int i = 0; i < count; ++i) maskDst[i] = src[i] * inv;
    } else {
        std::fill_n(maskDst, sz * sz, 1.0f);
    }

    ncnn::Extractor ex = holder->net.create_extractor();
    if (ex.input("in0", in10) != 0) return JNI_FALSE;
    ncnn::Mat out;
    if (ex.extract("out0", out) != 0) return JNI_FALSE;

    const float meanVals[3] = {0.0f, 0.0f, 0.0f};
    const float denormVals[3] = {255.0f, 255.0f, 255.0f};
    out.substract_mean_normalize(meanVals, denormVals);

    if (out.w == width && out.h == height) {
        out.to_pixels(outBytes, ncnn::Mat::PIXEL_RGB2RGBA);
    } else {
        out.to_pixels_resize(outBytes, ncnn::Mat::PIXEL_RGB2RGBA, width, height);
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_vr_MosaicNcnnRestorer_nativeRelease(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    if (handle == 0) return;
    delete reinterpret_cast<MosaicNcnnHolder*>(handle);
}
