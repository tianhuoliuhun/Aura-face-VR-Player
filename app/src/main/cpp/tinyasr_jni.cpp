#include <jni.h>
#include <android/log.h>
#include <sched.h>
#include <cstdio>
#include <cstring>
#include <string>

#include "tinyasr.h"
#include "tinylid.h"

namespace {

constexpr const char* kTag = "TinyAsrJni";

static int pinToBigCores() {
    int cap[CPU_SETSIZE];
    int n = 0, maxCap = 0, big = 0;
    for (; n < CPU_SETSIZE; ++n) {
        char path[64];
        std::snprintf(path, sizeof(path), "/sys/devices/system/cpu/cpu%d/cpu_capacity", n);
        FILE* f = std::fopen(path, "r");
        if (!f) break;
        if (std::fscanf(f, "%d", &cap[n]) != 1) cap[n] = 0;
        std::fclose(f);
        if (cap[n] > maxCap) maxCap = cap[n];
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    for (int i = 0; i < n; ++i) {
        if (maxCap > 0 && cap[i] * 10 >= maxCap * 9) {
            CPU_SET(i, &set);
            ++big;
        }
    }
    if (big > 0) sched_setaffinity(0, sizeof(set), &set);
    return big;
}

std::string jstrToStd(JNIEnv* env, jstring s) {
    if (!s) return {};
    const char* c = env->GetStringUTFChars(s, nullptr);
    std::string out = c ? c : "";
    if (c) env->ReleaseStringUTFChars(s, c);
    return out;
}

} // namespace

extern "C" JNIEXPORT jint JNICALL
Java_com_example_vr_TinyAsrNative_nativeVersion(JNIEnv*, jclass) {
    return static_cast<jint>(tinyasr_version());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_vr_TinyAsrNative_nativePinToBigCores(JNIEnv*, jclass) {
    return static_cast<jint>(pinToBigCores());
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_vr_TinyAsrNative_nativeLoadFile(
    JNIEnv* env,
    jclass,
    jstring jAsrPath,
    jstring jVadPath,
    jint threads
) {
    const std::string asrPath = jstrToStd(env, jAsrPath);
    const std::string vadPath = jstrToStd(env, jVadPath);
    char err[512] = {0};
    tinyasr_models* m = tinyasr_load_file(asrPath.c_str(), vadPath.c_str(), err, sizeof(err));
    if (!m) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "tinyasr_load_file failed: %s", err);
        return 0;
    }
    if (threads > 0) {
        tinyasr_set_threads(m, static_cast<uint32_t>(threads));
    }
    return reinterpret_cast<jlong>(m);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_example_vr_TinyAsrNative_nativeLangCount(JNIEnv*, jclass, jlong handle) {
    if (!handle) return 0;
    return static_cast<jint>(tinyasr_lang_count(reinterpret_cast<const tinyasr_models*>(handle)));
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_vr_TinyAsrNative_nativeLang(JNIEnv* env, jclass, jlong handle, jint idx) {
    if (!handle || idx < 0) return nullptr;
    const char* s = tinyasr_lang(reinterpret_cast<const tinyasr_models*>(handle), static_cast<uint32_t>(idx));
    return s ? env->NewStringUTF(s) : nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_vr_TinyAsrNative_nativeFreeModels(JNIEnv*, jclass, jlong handle) {
    if (handle) tinyasr_free(reinterpret_cast<tinyasr_models*>(handle));
}

// --- File transcription (bounded ~2-3 MiB RAM even for hour-long videos) ---

extern "C" JNIEXPORT jlong JNICALL
Java_com_example_vr_TinyAsrNative_nativeFileNew(
    JNIEnv* env,
    jclass,
    jlong modelsHandle,
    jstring jLang,
    jint beam
) {
    if (!modelsHandle) return 0;
    const std::string lang = jstrToStd(env, jLang);
    char err[512] = {0};
    tinyasr_file* f = tinyasr_file_new(
        reinterpret_cast<const tinyasr_models*>(modelsHandle),
        lang.c_str(),
        static_cast<uint32_t>(beam > 0 ? beam : 0),
        err,
        sizeof(err)
    );
    if (!f) {
        __android_log_print(ANDROID_LOG_ERROR, kTag, "tinyasr_file_new failed: %s", err);
        return 0;
    }
    return reinterpret_cast<jlong>(f);
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_vr_TinyAsrNative_nativeFilePush(
    JNIEnv* env,
    jclass,
    jlong fileHandle,
    jfloatArray jPcm,
    jint count
) {
    if (!fileHandle || !jPcm || count <= 0) return;
    jfloat* pcm = env->GetFloatArrayElements(jPcm, nullptr);
    if (!pcm) return;
    tinyasr_file_push(reinterpret_cast<tinyasr_file*>(fileHandle), pcm, static_cast<size_t>(count));
    env->ReleaseFloatArrayElements(jPcm, pcm, JNI_ABORT);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_vr_TinyAsrNative_nativeFileNext(JNIEnv* env, jclass, jlong fileHandle) {
    if (!fileHandle) return nullptr;
    const char* json = tinyasr_file_next(reinterpret_cast<tinyasr_file*>(fileHandle));
    return json ? env->NewStringUTF(json) : nullptr;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_vr_TinyAsrNative_nativeFileFinish(JNIEnv*, jclass, jlong fileHandle) {
    if (fileHandle) tinyasr_file_finish(reinterpret_cast<tinyasr_file*>(fileHandle));
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_example_vr_TinyAsrNative_nativeFileProgress(JNIEnv*, jclass, jlong fileHandle) {
    return fileHandle ? tinyasr_file_progress(reinterpret_cast<tinyasr_file*>(fileHandle)) : -1.0f;
}

extern "C" JNIEXPORT void JNICALL
Java_com_example_vr_TinyAsrNative_nativeFileFree(JNIEnv*, jclass, jlong fileHandle) {
    if (fileHandle) tinyasr_file_free(reinterpret_cast<tinyasr_file*>(fileHandle));
}
