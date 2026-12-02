#include <jni.h>
#include <android/log.h>

#include <cmath>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>

#include "gpu.h"
#include "mat.h"
#include "net.h"

namespace {

constexpr const char* kTag = "MdxNcnnJni";
constexpr int kChannels = 4;
constexpr int kFreqBins = 2048;
constexpr int kTimeFrames = 256;
constexpr int kPlaneElems = kFreqBins * kTimeFrames;
constexpr int kTotalElems = kChannels * kPlaneElems;

std::once_flag gVulkanInitOnce;
int gVulkanGpuCount = 0;

int ensureVulkanGpuCount() {
    std::call_once(gVulkanInitOnce, []() {
        const int ret = ncnn::create_gpu_instance();
        if (ret == 0) {
            gVulkanGpuCount = ncnn::get_gpu_count();
        } else {
            gVulkanGpuCount = 0;
        }
        __android_log_print(
            ANDROID_LOG_INFO,
            kTag,
            "Vulkan 初始化完成: create_gpu_instance=%d, gpu_count=%d",
            ret,
            gVulkanGpuCount
        );
    });
    return gVulkanGpuCount;
}

struct MdxNcnnHolder {
    ncnn::Net net;
    bool vulkanActive = false;
    std::mutex inferMutex;
};

} // namespace

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_vr_MdxNcnnBackend_nativeCreate(
    JNIEnv* env,
    jclass /*clazz*/,
    jstring jParamPath,
    jstring jBinPath,
    jboolean jUseVulkan
) {
    if (!jParamPath || !jBinPath) return 0;
    const char* paramCStr = env->GetStringUTFChars(jParamPath, nullptr);
    const char* binCStr = env->GetStringUTFChars(jBinPath, nullptr);
    std::string paramPath = paramCStr ? paramCStr : "";
    std::string binPath = binCStr ? binCStr : "";
    if (paramCStr) env->ReleaseStringUTFChars(jParamPath, paramCStr);
    if (binCStr) env->ReleaseStringUTFChars(jBinPath, binCStr);

    auto holder = std::make_unique<MdxNcnnHolder>();
    bool useVulkan = (jUseVulkan == JNI_TRUE) && (ensureVulkanGpuCount() > 0);
    holder->net.opt.use_vulkan_compute = useVulkan;
    holder->net.opt.use_fp16_packed = true;
    holder->net.opt.use_fp16_storage = true;
    // 复数 STFT 对底噪敏感，保持 FP32 算术运算
    holder->net.opt.use_fp16_arithmetic = false;
    holder->net.opt.use_packing_layout = true;
    holder->net.opt.num_threads = 2;
    holder->vulkanActive = useVulkan;

    if (holder->net.load_param(paramPath.c_str()) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "load_param 失败: %s", paramPath.c_str());
        return 0;
    }
    if (holder->net.load_model(binPath.c_str()) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "load_model 失败: %s", binPath.c_str());
        return 0;
    }

    __android_log_print(
        ANDROID_LOG_INFO,
        kTag,
        "MDX NCNN 网络加载成功 (vulkan=%d)",
        useVulkan ? 1 : 0
    );
    return reinterpret_cast<jlong>(holder.release());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_vr_MdxNcnnBackend_nativeIsVulkanActive(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    if (handle == 0) return JNI_FALSE;
    auto* holder = reinterpret_cast<MdxNcnnHolder*>(handle);
    return holder->vulkanActive ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_example_vr_MdxNcnnBackend_nativeInfer(
    JNIEnv* env,
    jclass /*clazz*/,
    jlong handle,
    jfloatArray jInput,
    jfloatArray jOutput
) {
    if (handle == 0 || !jInput || !jOutput) return JNI_FALSE;
    if (env->GetArrayLength(jInput) < kTotalElems || env->GetArrayLength(jOutput) < kTotalElems) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "输入/输出数组长度不足");
        return JNI_FALSE;
    }

    auto* holder = reinterpret_cast<MdxNcnnHolder*>(handle);
    std::lock_guard<std::mutex> lock(holder->inferMutex);

    ncnn::Mat in(kTimeFrames, kFreqBins, kChannels);
    if (in.empty()) return JNI_FALSE;

    jfloat* inPtr = env->GetFloatArrayElements(jInput, nullptr);
    if (!inPtr) return JNI_FALSE;
    for (int c = 0; c < kChannels; ++c) {
        std::memcpy(in.channel(c), inPtr + c * kPlaneElems, kPlaneElems * sizeof(float));
    }
    env->ReleaseFloatArrayElements(jInput, inPtr, JNI_ABORT);

    ncnn::Extractor ex = holder->net.create_extractor();
    if (ex.input("in0", in) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "NCNN ex.input(\"in0\") 失败");
        return JNI_FALSE;
    }

    ncnn::Mat out;
    if (ex.extract("out0", out) != 0) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "NCNN ex.extract(\"out0\") 失败");
        return JNI_FALSE;
    }
    if (out.w != kTimeFrames || out.h != kFreqBins || out.c != kChannels || out.elemsize != 4) {
        __android_log_print(
            ANDROID_LOG_ERROR,
            kTag,
            "NCNN 输出维度异常: w=%d h=%d c=%d elemsize=%zu",
            out.w,
            out.h,
            out.c,
            out.elemsize
        );
        return JNI_FALSE;
    }

    jfloat* outPtr = env->GetFloatArrayElements(jOutput, nullptr);
    if (!outPtr) return JNI_FALSE;
    bool finiteOk = true;
    for (int c = 0; c < kChannels; ++c) {
        const float* ch = out.channel(c);
        if (!std::isfinite(ch[0]) || !std::isfinite(ch[kPlaneElems / 2])) {
            finiteOk = false;
            break;
        }
        std::memcpy(outPtr + c * kPlaneElems, ch, kPlaneElems * sizeof(float));
    }
    env->ReleaseFloatArrayElements(jOutput, outPtr, finiteOk ? 0 : JNI_ABORT);

    if (!finiteOk) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "NCNN 输出含 NaN/Inf，放弃结果");
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_vr_MdxNcnnBackend_nativeRelease(
    JNIEnv* /*env*/,
    jclass /*clazz*/,
    jlong handle
) {
    if (handle == 0) return;
    auto* holder = reinterpret_cast<MdxNcnnHolder*>(handle);
    delete holder;
}
