#include <hilog/log.h>
#include <napi/native_api.h>
#include <fstream>
#include <mutex>
#include <string>
#include <vector>

#ifdef AURA_HAS_TINYASR
#include "tinyasr.h"
#include "tinylid.h"
#endif

#undef LOG_DOMAIN
#undef LOG_TAG
#define LOG_DOMAIN 0x0000
#define LOG_TAG "AuraLensTinyASR"

namespace {

std::mutex g_mtx;
#ifdef AURA_HAS_TINYASR
tinyasr_models* g_models = nullptr;
tinyasr_session* g_session = nullptr;
#endif

std::string GetStringArg(napi_env env, napi_value val) {
    size_t len = 0;
    if (napi_get_value_string_utf8(env, val, nullptr, 0, &len) != napi_ok) return {};
    std::string out(len, '\0');
    napi_get_value_string_utf8(env, val, out.data(), len + 1, &len);
    return out;
}

bool ReadFileBytes(const std::string& path, std::vector<uint8_t>& out) {
    std::ifstream ifs(path, std::ios::binary | std::ios::ate);
    if (!ifs.is_open()) return false;
    const std::streamsize sz = ifs.tellg();
    if (sz <= 0) return false;
    out.resize(static_cast<size_t>(sz));
    ifs.seekg(0, std::ios::beg);
    return static_cast<bool>(ifs.read(reinterpret_cast<char*>(out.data()), sz));
}

napi_value GetVersion(napi_env env, napi_callback_info) {
    int32_t v = 0;
#ifdef AURA_HAS_TINYASR
    v = static_cast<int32_t>(tinyasr_version());
#endif
    napi_value out = nullptr;
    napi_create_int32(env, v, &out);
    return out;
}

napi_value IsLoaded(napi_env env, napi_callback_info) {
    bool loaded = false;
#ifdef AURA_HAS_TINYASR
    std::lock_guard<std::mutex> lock(g_mtx);
    loaded = (g_models != nullptr);
#endif
    napi_value out = nullptr;
    napi_get_boolean(env, loaded, &out);
    return out;
}

napi_value LoadModel(napi_env env, napi_callback_info info) {
    bool ok = false;
#ifdef AURA_HAS_TINYASR
    size_t argc = 3;
    napi_value args[3]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 2) {
        const std::string tzfPath = GetStringArg(env, args[0]);
        const std::string vadPath = GetStringArg(env, args[1]);
        int32_t threads = 2;
        if (argc >= 3) napi_get_value_int32(env, args[2], &threads);
        std::lock_guard<std::mutex> lock(g_mtx);
        if (g_session) { tinyasr_session_free(g_session); g_session = nullptr; }
        if (g_models) { tinyasr_free(g_models); g_models = nullptr; }
        char err[512] = {0};
        g_models = tinyasr_load_file(tzfPath.c_str(), vadPath.c_str(), err, sizeof(err));
        if (g_models) {
            tinyasr_set_threads(g_models, threads > 0 ? static_cast<uint32_t>(threads) : 1);
            ok = true;
            OH_LOG_INFO(LOG_APP, "Loaded TinyASR model %{public}s", tzfPath.c_str());
        } else {
            OH_LOG_ERROR(LOG_APP, "tinyasr_load_file failed: %{public}s", err);
        }
    }
#endif
    napi_value out = nullptr;
    napi_get_boolean(env, ok, &out);
    return out;
}

napi_value FreeModel(napi_env, napi_callback_info) {
#ifdef AURA_HAS_TINYASR
    std::lock_guard<std::mutex> lock(g_mtx);
    if (g_session) { tinyasr_session_free(g_session); g_session = nullptr; }
    if (g_models) { tinyasr_free(g_models); g_models = nullptr; }
#endif
    return nullptr;
}

napi_value CreateSession(napi_env env, napi_callback_info info) {
    bool ok = false;
#ifdef AURA_HAS_TINYASR
    size_t argc = 2;
    napi_value args[2]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 1) {
        const std::string lang = GetStringArg(env, args[0]);
        int32_t beam = 1;
        if (argc >= 2) napi_get_value_int32(env, args[1], &beam);
        std::lock_guard<std::mutex> lock(g_mtx);
        if (g_session) { tinyasr_session_free(g_session); g_session = nullptr; }
        if (g_models) {
            char err[512] = {0};
            g_session = tinyasr_session_new(g_models, lang.c_str(), nullptr,
                                            beam > 0 ? static_cast<uint32_t>(beam) : 1,
                                            0, err, sizeof(err));
            ok = (g_session != nullptr);
            if (!ok) OH_LOG_ERROR(LOG_APP, "tinyasr_session_new failed: %{public}s", err);
        }
    }
#endif
    napi_value out = nullptr;
    napi_get_boolean(env, ok, &out);
    return out;
}

napi_value PushPcm(napi_env env, napi_callback_info info) {
    std::string json = "[]";
#ifdef AURA_HAS_TINYASR
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 1) {
        napi_typedarray_type type;
        size_t len = 0;
        void* data = nullptr;
        napi_value buf = nullptr;
        size_t offset = 0;
        if (napi_get_typedarray_info(env, args[0], &type, &len, &data, &buf, &offset) == napi_ok
            && type == napi_float32_array && data && len > 0) {
            std::lock_guard<std::mutex> lock(g_mtx);
            if (g_session) {
                const char* res = tinyasr_session_push(g_session, static_cast<const float*>(data), len);
                if (res && res[0] != '\0') json = res;
            }
        }
    }
#endif
    napi_value out = nullptr;
    napi_create_string_utf8(env, json.c_str(), json.size(), &out);
    return out;
}

napi_value FinishSession(napi_env env, napi_callback_info) {
    std::string json = "[]";
#ifdef AURA_HAS_TINYASR
    std::lock_guard<std::mutex> lock(g_mtx);
    if (g_session) {
        const char* res = tinyasr_session_finish(g_session);
        if (res && res[0] != '\0') json = res;
        tinyasr_session_free(g_session);
        g_session = nullptr;
    }
#endif
    napi_value out = nullptr;
    napi_create_string_utf8(env, json.c_str(), json.size(), &out);
    return out;
}

napi_value FreeSession(napi_env, napi_callback_info) {
#ifdef AURA_HAS_TINYASR
    std::lock_guard<std::mutex> lock(g_mtx);
    if (g_session) { tinyasr_session_free(g_session); g_session = nullptr; }
#endif
    return nullptr;
}

napi_value DetectLanguage(napi_env env, napi_callback_info info) {
    std::string lang;
#ifdef AURA_HAS_TINYASR
    size_t argc = 5;
    napi_value args[5]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 4) {
        const std::string lidPath = GetStringArg(env, args[0]);
        const std::string vadPath = GetStringArg(env, args[1]);
        const std::string candidates = GetStringArg(env, args[3]);
        int32_t threads = 2;
        if (argc >= 5) napi_get_value_int32(env, args[4], &threads);

        napi_typedarray_type type;
        size_t len = 0;
        void* data = nullptr;
        napi_value buf = nullptr;
        size_t offset = 0;
        std::vector<uint8_t> lidBytes, vadBytes;
        if (napi_get_typedarray_info(env, args[2], &type, &len, &data, &buf, &offset) == napi_ok
            && type == napi_float32_array && data && len >= 16000
            && ReadFileBytes(lidPath, lidBytes)) {
            if (TinylidModel* lid = tinylid_load(lidBytes.data(), lidBytes.size())) {
                if (ReadFileBytes(vadPath, vadBytes)) {
                    tinylid_set_vad(lid, vadBytes.data(), vadBytes.size());
                }
                tinylid_set_threads(lid, threads > 0 ? static_cast<uint32_t>(threads) : 1);
                char langOut[32] = {0};
                float prob = 0.0f;
                const int32_t rc = tinylid_detect(lid, static_cast<const float*>(data), len,
                                                  candidates.c_str(), langOut, sizeof(langOut), &prob);
                if (rc == 1 && prob >= 0.45f && langOut[0] != '\0') {
                    lang = langOut;
                    OH_LOG_INFO(LOG_APP, "tinylid auto-routed: %{public}s prob=%{public}.3f", lang.c_str(), prob);
                }
                tinylid_free(lid);
            }
        }
    }
#endif
    napi_value out = nullptr;
    napi_create_string_utf8(env, lang.c_str(), lang.size(), &out);
    return out;
}

} // namespace

EXTERN_C_START
static napi_value Init(napi_env env, napi_value exports) {
    napi_property_descriptor desc[] = {
        { "getVersion", nullptr, GetVersion, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "isLoaded", nullptr, IsLoaded, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "loadModel", nullptr, LoadModel, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "freeModel", nullptr, FreeModel, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "createSession", nullptr, CreateSession, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "pushPcm", nullptr, PushPcm, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "finishSession", nullptr, FinishSession, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "freeSession", nullptr, FreeSession, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "detectLanguage", nullptr, DetectLanguage, nullptr, nullptr, nullptr, napi_default, nullptr },
    };
    napi_define_properties(env, exports, sizeof(desc) / sizeof(desc[0]), desc);
    return exports;
}
EXTERN_C_END

static napi_module g_tinyAsrModule = {
    .nm_version = 1,
    .nm_flags = 0,
    .nm_filename = nullptr,
    .nm_register_func = Init,
    .nm_modname = "tinyasr_napi",
    .nm_priv = nullptr,
    .reserved = { 0 },
};

extern "C" __attribute__((constructor)) void RegisterTinyAsrModule(void) {
    napi_module_register(&g_tinyAsrModule);
}
