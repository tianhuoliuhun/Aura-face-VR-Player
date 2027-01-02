#pragma once

#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <native_window/external_window.h>
#include <native_image/native_image.h>
#include <condition_variable>
#include <mutex>
#include <string>
#include <thread>
#include <vector>

class VrRenderer {
public:
    static VrRenderer& Instance();

    void OnSurfaceCreated(OHNativeWindow* window, uint64_t width, uint64_t height);
    void OnSurfaceChanged(uint64_t width, uint64_t height);
    void OnSurfaceDestroyed();

    void SetProjectionMode(int mode);
    void SetStereoMode(int mode);
    void SetSwapEyes(bool swap);
    void SetView(float yawDeg, float pitchDeg, float fovDeg);
    void Pan(float deltaYawDeg, float deltaPitchDeg);
    void ResetView();

    std::string GetVideoSurfaceId();
    void SetPanoramaRgba(const uint8_t* rgba, int width, int height);
    void ClearPanorama();
    void SetBeauty(float smooth, float whiten, float rosy, float sharpen);
    void SetLensOptions(float fisheyeFovDeg, bool mirrorH, bool splitScreen, float ipdOffset, bool distortion);
    void SetLock60Fps(bool lock);
    void RenderFrame();

private:
    VrRenderer() = default;
    ~VrRenderer();

    bool InitEgl(OHNativeWindow* window);
    void DestroyEgl();
    bool InitShaders();
    bool InitNativeImage();
    GLuint CompileShader(GLenum type, const char* src);
    void DrawLocked();
    void RenderThreadMain();
    void StopRenderThread();
    void RequestDrawLocked();

    static void OnFrameAvailable(void* context);

    std::mutex m_mutex;
    std::condition_variable m_cv;
    std::condition_variable m_initCv;
    std::thread m_renderThread;
    bool m_running = false;
    bool m_dirty = true;
    bool m_initDone = false;
    bool m_videoFramePending = false;

    OHNativeWindow* m_window = nullptr;
    EGLDisplay m_display = EGL_NO_DISPLAY;
    EGLContext m_context = EGL_NO_CONTEXT;
    EGLSurface m_surface = EGL_NO_SURFACE;
    uint64_t m_width = 0;
    uint64_t m_height = 0;

    GLuint m_program = 0;
    GLuint m_vao = 0;
    GLuint m_vbo = 0;
    GLuint m_videoTex = 0;
    GLuint m_panoTex = 0;
    std::vector<uint8_t> m_pendingPanoRgba;
    int m_pendingPanoW = 0;
    int m_pendingPanoH = 0;
    bool m_panoDirty = false;
    bool m_hasPano = false;

    // Cached uniform locations (avoid glGetUniformLocation every frame)
    GLint m_uTex = -1;
    GLint m_uPanoTex = -1;
    GLint m_uTexMatrix = -1;
    GLint m_uHasFrame = -1;
    GLint m_uHasPano = -1;
    GLint m_uProjMode = -1;
    GLint m_uStereoMode = -1;
    GLint m_uSwapEyes = -1;
    GLint m_uAspect = -1;
    GLint m_uFovDeg = -1;
    GLint m_uYawRad = -1;
    GLint m_uPitchRad = -1;
    GLint m_uBeautySmooth = -1;
    GLint m_uBeautyWhiten = -1;
    GLint m_uBeautyRosy = -1;
    GLint m_uBeautySharpen = -1;
    GLint m_uFisheyeFovDeg = -1;
    GLint m_uMirrorH = -1;
    GLint m_uSplitScreen = -1;
    GLint m_uIpdOffset = -1;
    GLint m_uDistortion = -1;

    float m_texMatrix[16] = {
        1, 0, 0, 0,
        0, 1, 0, 0,
        0, 0, 1, 0,
        0, 0, 0, 1
    };

    OH_NativeImage* m_nativeImage = nullptr;
    std::string m_videoSurfaceId;
    bool m_hasVideoFrame = false;

    int m_projMode = 0;     // 0=2D, 1=VR360, 2=VR180, 3=EAC, 4=Fisheye
    int m_stereoMode = 0;   // 0=MONO, 1=SBS, 2=TAB
    int m_swapEyes = 0;     // 0/1
    float m_yawDeg = 0.0f;
    float m_pitchDeg = 0.0f;
    float m_fovDeg = 90.0f;
    float m_beautySmooth = 0.0f;
    float m_beautyWhiten = 0.0f;
    float m_beautyRosy = 0.0f;
    float m_beautySharpen = 0.0f;
    float m_fisheyeFovDeg = 180.0f;
    int m_mirrorH = 0;
    int m_splitScreen = 0;
    float m_ipdOffset = 0.0f;
    int m_distortion = 0;
    bool m_lock60Fps = false; // Default false = full/unlimited screen refresh rate
};
