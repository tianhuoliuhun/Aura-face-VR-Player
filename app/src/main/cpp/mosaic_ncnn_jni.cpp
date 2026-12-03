#include <jni.h>
#include <android/asset_manager.h>
#include <android/asset_manager_jni.h>
#include <android/log.h>

#include <algorithm>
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
constexpr int kInputSize = 320;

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
    int numClasses = 3;
    int targetClass = -1; // -1 = 全部类别取最高分; >=0 = 仅匹配指定类别
    std::mutex inferMutex;
    std::vector<uint8_t> uprightRgba;
};

void configureNet(MosaicNcnnHolder* holder, bool useVulkan, int numClasses, int targetClass) {
    const bool useVk = useVulkan && (ensureVulkanGpu() > 0);
    holder->net.opt.use_vulkan_compute = useVk;
    holder->net.opt.use_fp16_packed = true;
    holder->net.opt.use_fp16_storage = true;
    holder->net.opt.use_fp16_arithmetic = true;
    holder->net.opt.use_packing_layout = true;
    holder->net.opt.num_threads = 2;
    holder->vulkanActive = useVk;
    holder->numClasses = numClasses;
    holder->targetClass = targetClass;
    holder->uprightRgba.resize(kInputSize * kInputSize * 4);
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
    configureNet(holder.get(), jUseVulkan == JNI_TRUE, numClasses, targetClass);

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
    configureNet(holder.get(), jUseVulkan == JNI_TRUE, numClasses, targetClass);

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
    if (handle == 0 || !jRgbaBuffer || width != kInputSize || height != kInputSize) {
        return nullptr;
    }
    auto* srcBytes = static_cast<const uint8_t*>(env->GetDirectBufferAddress(jRgbaBuffer));
    const jlong cap = env->GetDirectBufferCapacity(jRgbaBuffer);
    if (!srcBytes || cap < static_cast<jlong>(width) * height * 4) return nullptr;

    auto* holder = reinterpret_cast<MosaicNcnnHolder*>(handle);
    std::lock_guard<std::mutex> lock(holder->inferMutex);

    const size_t rowBytes = static_cast<size_t>(width) * 4;
    for (int y = 0; y < height; ++y) {
        std::memcpy(
            holder->uprightRgba.data() + static_cast<size_t>(y) * rowBytes,
            srcBytes + static_cast<size_t>(height - 1 - y) * rowBytes,
            rowBytes
        );
    }

    ncnn::Mat in = ncnn::Mat::from_pixels(
        holder->uprightRgba.data(),
        ncnn::Mat::PIXEL_RGBA2RGB,
        kInputSize,
        kInputSize
    );
    const float normVals[3] = {1.0f / 255.0f, 1.0f / 255.0f, 1.0f / 255.0f};
    in.substract_mean_normalize(nullptr, normVals);

    ncnn::Extractor ex = holder->net.create_extractor();
    if (ex.input("in0", in) != 0) return nullptr;

    ncnn::Mat out;
    if (ex.extract("out0", out) != 0) return nullptr;

    if (out.h < 4 + holder->numClasses || out.w <= 0) return nullptr;

    const float* rowCx = out.row(0);
    const float* rowCy = out.row(1);
    const float* rowBw = out.row(2);
    const float* rowBh = out.row(3);

    std::vector<DetBox> candidates;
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
        b.x0 = std::clamp((cx - bw * 0.5f) / kInputSize, 0.0f, 1.0f);
        b.y0 = std::clamp((cy - bh * 0.5f) / kInputSize, 0.0f, 1.0f);
        b.x1 = std::clamp((cx + bw * 0.5f) / kInputSize, 0.0f, 1.0f);
        b.y1 = std::clamp((cy + bh * 0.5f) / kInputSize, 0.0f, 1.0f);
        b.score = bestScore;
        if (b.x1 > b.x0 && b.y1 > b.y0) candidates.push_back(b);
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
