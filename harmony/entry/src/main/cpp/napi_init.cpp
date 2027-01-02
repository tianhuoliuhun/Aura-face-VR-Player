#include "vr_renderer.h"
#include "audio_mirror_player.h"
#include "ffmpeg_fallback_player.h"

#include <ace/xcomponent/native_interface_xcomponent.h>
#include <hilog/log.h>
#include <napi/native_api.h>

#undef LOG_DOMAIN
#undef LOG_TAG
#define LOG_DOMAIN 0x0000
#define LOG_TAG "AuraLensNAPI"

namespace {

void OnSurfaceCreatedCB(OH_NativeXComponent* component, void* window) {
    uint64_t width = 0, height = 0;
    OH_NativeXComponent_GetXComponentSize(component, window, &width, &height);
    VrRenderer::Instance().OnSurfaceCreated(static_cast<OHNativeWindow*>(window), width, height);
}

void OnSurfaceChangedCB(OH_NativeXComponent* component, void* window) {
    uint64_t width = 0, height = 0;
    OH_NativeXComponent_GetXComponentSize(component, window, &width, &height);
    VrRenderer::Instance().OnSurfaceChanged(width, height);
}

void OnSurfaceDestroyedCB(OH_NativeXComponent*, void*) {
    VrRenderer::Instance().OnSurfaceDestroyed();
}

void DispatchTouchEventCB(OH_NativeXComponent*, void*) {}

napi_value SetProjectionMode(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    int32_t mode = 0;
    if (argc >= 1) napi_get_value_int32(env, args[0], &mode);
    VrRenderer::Instance().SetProjectionMode(mode);
    return nullptr;
}

napi_value SetStereoMode(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    int32_t mode = 0;
    if (argc >= 1) napi_get_value_int32(env, args[0], &mode);
    VrRenderer::Instance().SetStereoMode(mode);
    return nullptr;
}

napi_value SetSwapEyes(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    bool swap = false;
    if (argc >= 1) napi_get_value_bool(env, args[0], &swap);
    VrRenderer::Instance().SetSwapEyes(swap);
    return nullptr;
}

napi_value SetView(napi_env env, napi_callback_info info) {
    size_t argc = 3;
    napi_value args[3]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    double yaw = 0, pitch = 0, fov = 90;
    if (argc >= 1) napi_get_value_double(env, args[0], &yaw);
    if (argc >= 2) napi_get_value_double(env, args[1], &pitch);
    if (argc >= 3) napi_get_value_double(env, args[2], &fov);
    VrRenderer::Instance().SetView(static_cast<float>(yaw), static_cast<float>(pitch), static_cast<float>(fov));
    return nullptr;
}

napi_value Pan(napi_env env, napi_callback_info info) {
    size_t argc = 2;
    napi_value args[2]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    double dx = 0, dy = 0;
    if (argc >= 1) napi_get_value_double(env, args[0], &dx);
    if (argc >= 2) napi_get_value_double(env, args[1], &dy);
    VrRenderer::Instance().Pan(static_cast<float>(dx), static_cast<float>(dy));
    return nullptr;
}

napi_value ResetView(napi_env, napi_callback_info) {
    VrRenderer::Instance().ResetView();
    return nullptr;
}

napi_value GetVideoSurfaceId(napi_env env, napi_callback_info) {
    const std::string id = VrRenderer::Instance().GetVideoSurfaceId();
    napi_value out = nullptr;
    napi_create_string_utf8(env, id.c_str(), id.size(), &out);
    return out;
}

napi_value SetPanoramaRgba(napi_env env, napi_callback_info info) {
    size_t argc = 3;
    napi_value args[3]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    if (argc >= 3) {
        void* data = nullptr;
        size_t byteLen = 0;
        bool isTyped = false;
        napi_is_typedarray(env, args[0], &isTyped);
        if (isTyped) {
            napi_typedarray_type t;
            size_t len = 0, off = 0;
            napi_value buf = nullptr;
            napi_get_typedarray_info(env, args[0], &t, &len, &data, &buf, &off);
            byteLen = len;
        } else {
            napi_get_arraybuffer_info(env, args[0], &data, &byteLen);
        }
        int32_t w = 0, h = 0;
        napi_get_value_int32(env, args[1], &w);
        napi_get_value_int32(env, args[2], &h);
        if (data && w > 0 && h > 0 && byteLen >= static_cast<size_t>(w) * static_cast<size_t>(h) * 4) {
            VrRenderer::Instance().SetPanoramaRgba(static_cast<const uint8_t*>(data), w, h);
        }
    }
    return nullptr;
}

napi_value ClearPanorama(napi_env, napi_callback_info) {
    VrRenderer::Instance().ClearPanorama();
    return nullptr;
}

napi_value SetBeauty(napi_env env, napi_callback_info info) {
    size_t argc = 4;
    napi_value args[4]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    double smooth = 0, whiten = 0, rosy = 0, sharpen = 0;
    if (argc >= 1) napi_get_value_double(env, args[0], &smooth);
    if (argc >= 2) napi_get_value_double(env, args[1], &whiten);
    if (argc >= 3) napi_get_value_double(env, args[2], &rosy);
    if (argc >= 4) napi_get_value_double(env, args[3], &sharpen);
    VrRenderer::Instance().SetBeauty(
        static_cast<float>(smooth),
        static_cast<float>(whiten),
        static_cast<float>(rosy),
        static_cast<float>(sharpen));
    return nullptr;
}

napi_value SetLensOptions(napi_env env, napi_callback_info info) {
    size_t argc = 5;
    napi_value args[5]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    double fishFov = 180.0, ipd = 0.0;
    bool mirrorH = false, split = false, distort = false;
    if (argc >= 1) napi_get_value_double(env, args[0], &fishFov);
    if (argc >= 2) napi_get_value_bool(env, args[1], &mirrorH);
    if (argc >= 3) napi_get_value_bool(env, args[2], &split);
    if (argc >= 4) napi_get_value_double(env, args[3], &ipd);
    if (argc >= 5) napi_get_value_bool(env, args[4], &distort);
    VrRenderer::Instance().SetLensOptions(
        static_cast<float>(fishFov), mirrorH, split, static_cast<float>(ipd), distort);
    return nullptr;
}

napi_value RenderFrame(napi_env, napi_callback_info) {
    VrRenderer::Instance().RenderFrame();
    return nullptr;
}

napi_value AudioMirrorStart(napi_env env, napi_callback_info info) {
    size_t argc = 3;
    napi_value args[3]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    char uriBuf[1024] = {0};
    size_t uriLen = 0;
    if (argc >= 1) napi_get_value_string_utf8(env, args[0], uriBuf, sizeof(uriBuf) - 1, &uriLen);
    int64_t posMs = 0;
    if (argc >= 2) napi_get_value_int64(env, args[1], &posMs);
    double vol = 0.85;
    if (argc >= 3) napi_get_value_double(env, args[2], &vol);
    const bool ok = AudioMirrorPlayer::Instance().Start(std::string(uriBuf, uriLen), posMs, static_cast<float>(vol));
    napi_value out = nullptr;
    napi_get_boolean(env, ok, &out);
    return out;
}

napi_value AudioMirrorStop(napi_env, napi_callback_info) {
    AudioMirrorPlayer::Instance().Stop();
    return nullptr;
}

napi_value AudioMirrorSetPaused(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    bool paused = false;
    if (argc >= 1) napi_get_value_bool(env, args[0], &paused);
    AudioMirrorPlayer::Instance().SetPaused(paused);
    return nullptr;
}

napi_value AudioMirrorSetVolume(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    double vol = 0.85;
    if (argc >= 1) napi_get_value_double(env, args[0], &vol);
    AudioMirrorPlayer::Instance().SetVolume(static_cast<float>(vol));
    return nullptr;
}

napi_value AudioMirrorSeek(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    int64_t posMs = 0;
    if (argc >= 1) napi_get_value_int64(env, args[0], &posMs);
    AudioMirrorPlayer::Instance().Seek(posMs);
    return nullptr;
}

napi_value FfmpegPlay(napi_env env, napi_callback_info info) {
    size_t argc = 4;
    napi_value args[4]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    char uriBuf[1024] = {0};
    size_t uriLen = 0;
    if (argc >= 1) napi_get_value_string_utf8(env, args[0], uriBuf, sizeof(uriBuf) - 1, &uriLen);
    int64_t posMs = 0;
    if (argc >= 2) napi_get_value_int64(env, args[1], &posMs);
    double vol = 0.85;
    if (argc >= 3) napi_get_value_double(env, args[2], &vol);
    bool mirror = false;
    if (argc >= 4) napi_get_value_bool(env, args[3], &mirror);
    const bool ok = FfmpegFallbackPlayer::Instance().Start(
        std::string(uriBuf, uriLen), posMs, static_cast<float>(vol), mirror);
    napi_value out = nullptr;
    napi_get_boolean(env, ok, &out);
    return out;
}

napi_value FfmpegStop(napi_env, napi_callback_info) {
    FfmpegFallbackPlayer::Instance().Stop();
    return nullptr;
}

napi_value FfmpegSetPaused(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    bool paused = false;
    if (argc >= 1) napi_get_value_bool(env, args[0], &paused);
    FfmpegFallbackPlayer::Instance().SetPaused(paused);
    return nullptr;
}

napi_value FfmpegSeek(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    int64_t posMs = 0;
    if (argc >= 1) napi_get_value_int64(env, args[0], &posMs);
    FfmpegFallbackPlayer::Instance().Seek(posMs);
    return nullptr;
}

napi_value FfmpegSetVolume(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    double vol = 0.85;
    if (argc >= 1) napi_get_value_double(env, args[0], &vol);
    FfmpegFallbackPlayer::Instance().SetVolume(static_cast<float>(vol));
    return nullptr;
}

napi_value FfmpegSetAudioMirror(napi_env env, napi_callback_info info) {
    size_t argc = 1;
    napi_value args[1]{};
    napi_get_cb_info(env, info, &argc, args, nullptr, nullptr);
    bool mirror = false;
    if (argc >= 1) napi_get_value_bool(env, args[0], &mirror);
    FfmpegFallbackPlayer::Instance().SetAudioMirror(mirror);
    return nullptr;
}

napi_value FfmpegGetState(napi_env env, napi_callback_info) {
    const FfmpegPlayerState st = FfmpegFallbackPlayer::Instance().GetState();
    napi_value obj = nullptr;
    napi_create_object(env, &obj);
    napi_value vActive, vPaused, vPos, vDur, vW, vH;
    napi_get_boolean(env, st.active, &vActive);
    napi_get_boolean(env, st.paused, &vPaused);
    napi_create_int64(env, st.posMs, &vPos);
    napi_create_int64(env, st.durationMs, &vDur);
    napi_create_int32(env, st.width, &vW);
    napi_create_int32(env, st.height, &vH);
    napi_set_named_property(env, obj, "active", vActive);
    napi_set_named_property(env, obj, "paused", vPaused);
    napi_set_named_property(env, obj, "posMs", vPos);
    napi_set_named_property(env, obj, "durationMs", vDur);
    napi_set_named_property(env, obj, "width", vW);
    napi_set_named_property(env, obj, "height", vH);
    return obj;
}

static OH_NativeXComponent_Callback g_xcCallback = {
    .OnSurfaceCreated = OnSurfaceCreatedCB,
    .OnSurfaceChanged = OnSurfaceChangedCB,
    .OnSurfaceDestroyed = OnSurfaceDestroyedCB,
    .DispatchTouchEvent = DispatchTouchEventCB
};

} // namespace

EXTERN_C_START
static napi_value Init(napi_env env, napi_value exports) {
    napi_property_descriptor desc[] = {
        { "setProjectionMode", nullptr, SetProjectionMode, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "setStereoMode", nullptr, SetStereoMode, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "setSwapEyes", nullptr, SetSwapEyes, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "setView", nullptr, SetView, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "pan", nullptr, Pan, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "resetView", nullptr, ResetView, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "getVideoSurfaceId", nullptr, GetVideoSurfaceId, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "setPanoramaRgba", nullptr, SetPanoramaRgba, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "clearPanorama", nullptr, ClearPanorama, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "setBeauty", nullptr, SetBeauty, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "setLensOptions", nullptr, SetLensOptions, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "renderFrame", nullptr, RenderFrame, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "audioMirrorStart", nullptr, AudioMirrorStart, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "audioMirrorStop", nullptr, AudioMirrorStop, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "audioMirrorSetPaused", nullptr, AudioMirrorSetPaused, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "audioMirrorSetVolume", nullptr, AudioMirrorSetVolume, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "audioMirrorSeek", nullptr, AudioMirrorSeek, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "ffmpegPlay", nullptr, FfmpegPlay, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "ffmpegStop", nullptr, FfmpegStop, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "ffmpegSetPaused", nullptr, FfmpegSetPaused, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "ffmpegSeek", nullptr, FfmpegSeek, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "ffmpegSetVolume", nullptr, FfmpegSetVolume, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "ffmpegSetAudioMirror", nullptr, FfmpegSetAudioMirror, nullptr, nullptr, nullptr, napi_default, nullptr },
        { "ffmpegGetState", nullptr, FfmpegGetState, nullptr, nullptr, nullptr, napi_default, nullptr },
    };
    napi_define_properties(env, exports, sizeof(desc) / sizeof(desc[0]), desc);

    // Attach callbacks automatically when loaded by XComponent({ libraryname: 'vr_render' })
    napi_value exportInstance = nullptr;
    if (napi_get_named_property(env, exports, OH_NATIVE_XCOMPONENT_OBJ, &exportInstance) == napi_ok) {
        OH_NativeXComponent* nativeXComponent = nullptr;
        if (napi_unwrap(env, exportInstance, reinterpret_cast<void**>(&nativeXComponent)) == napi_ok && nativeXComponent) {
            OH_NativeXComponent_RegisterCallback(nativeXComponent, &g_xcCallback);
            OH_LOG_INFO(LOG_APP, "Registered XComponent callbacks for AuraLens VR renderer");
        }
    }
    return exports;
}
EXTERN_C_END

static napi_module g_vrModule = {
    .nm_version = 1,
    .nm_flags = 0,
    .nm_filename = nullptr,
    .nm_register_func = Init,
    .nm_modname = "vr_render",
    .nm_priv = nullptr,
    .reserved = { 0 },
};

extern "C" __attribute__((constructor)) void RegisterVrRenderModule(void) {
    napi_module_register(&g_vrModule);
}
