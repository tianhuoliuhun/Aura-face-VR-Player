#include "vr_renderer.h"

#include <GLES2/gl2ext.h>
#include <hilog/log.h>
#include <algorithm>
#include <chrono>
#include <cmath>

#undef LOG_DOMAIN
#undef LOG_TAG
#define LOG_DOMAIN 0x0000
#define LOG_TAG "AuraLensVR"

namespace {

constexpr const char* kVertSrc = R"(attribute vec2 aPos;
varying vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
)";

// Official HarmonyOS OH_NativeImage shader: ESSL 1.00 + GL_OES_EGL_image_external
// ensures hardware YUV->RGB conversion on Kirin/Maleoon GPUs (avoids green/magenta tint).
constexpr const char* kFragSrc = R"(#extension GL_OES_EGL_image_external : require
precision highp float;

varying vec2 vUv;

uniform samplerExternalOES uTex;
uniform sampler2D uPanoTex;
uniform mat4 uTexMatrix;
uniform int uHasFrame;
uniform int uHasPano;
uniform int uProjMode;     // 0=2D, 1=VR360, 2=VR180, 3=EAC, 4=Fisheye
uniform int uStereoMode;   // 0=MONO, 1=SBS, 2=TAB
uniform int uSwapEyes;     // 0/1
uniform float uAspect;     // viewport w/h
uniform float uFovDeg;     // 45..140
uniform float uYawRad;
uniform float uPitchRad;
uniform float uBeautySmooth;
uniform float uBeautyWhiten;
uniform float uBeautyRosy;
uniform float uBeautySharpen;
uniform float uFisheyeFovDeg;
uniform int uMirrorH;
uniform int uSplitScreen;
uniform float uIpdOffset;
uniform int uDistortion;

vec4 sampleSrc(vec2 uv) {
    vec2 vuv = vec2(uv.x, 1.0 - uv.y);
    if (uHasFrame == 1) {
        return texture2D(uTex, vuv);
    }
    return texture2D(uPanoTex, vuv);
}

vec3 applyBeauty(vec2 uv, vec3 base) {
    vec3 col = base;
    if (uBeautySmooth > 0.01 || uBeautySharpen > 0.01) {
        vec2 step = vec2(0.0022, 0.0044);
        vec3 s1 = sampleSrc(uv + vec2( step.x, 0.0)).rgb;
        vec3 s2 = sampleSrc(uv + vec2(-step.x, 0.0)).rgb;
        vec3 s3 = sampleSrc(uv + vec2(0.0,  step.y)).rgb;
        vec3 s4 = sampleSrc(uv + vec2(0.0, -step.y)).rgb;
        vec3 avg = (s1 + s2 + s3 + s4) * 0.25;
        if (uBeautySmooth > 0.01) {
            // Edge-preserving bilateral blend (smooth skin, keep eyes/hair crisp)
            float diff = length(base - avg);
            float edge = clamp(1.0 - diff * 5.2, 0.0, 1.0);
            col = mix(col, avg, uBeautySmooth * edge * 0.78);
        }
        if (uBeautySharpen > 0.01) {
            vec3 hp = col - avg;
            col = clamp(col + hp * (uBeautySharpen * 1.15), 0.0, 1.0);
        }
    }
    if (uBeautyWhiten > 0.01) {
        float w = uBeautyWhiten * 0.55;
        col = mix(col, log(1.0 + col * 2.4) / log(3.4), w);
        col = clamp(col + vec3(uBeautyWhiten * 0.045), 0.0, 1.0);
    }
    if (uBeautyRosy > 0.01) {
        vec3 warm = vec3(col.r + 0.09, col.g + 0.015, col.b + 0.025);
        col = clamp(mix(col, warm, uBeautyRosy * 0.75), 0.0, 1.0);
    }
    return col;
}

const float PI = 3.14159265359;

vec2 applyStereoCrop(vec2 uv) {
    if (uStereoMode == 1) { // SBS
        float ox = (uSwapEyes == 1) ? 0.5 : 0.0;
        return vec2(ox + clamp(uv.x, 0.001, 0.999) * 0.5, clamp(uv.y, 0.001, 0.999));
    } else if (uStereoMode == 2) { // TAB
        float oy = (uSwapEyes == 1) ? 0.0 : 0.5;
        return vec2(clamp(uv.x, 0.001, 0.999), oy + clamp(uv.y, 0.001, 0.999) * 0.5);
    }
    return clamp(uv, 0.001, 0.999);
}

vec3 rotateView(vec3 d, float yaw, float pitch) {
    float cp = cos(pitch), sp = sin(pitch);
    vec3 p = vec3(d.x, d.y * cp - d.z * sp, d.y * sp + d.z * cp);
    float cy = cos(yaw), sy = sin(yaw);
    return vec3(p.x * cy + p.z * sy, p.y, -p.x * sy + p.z * cy);
}

vec2 dirToEquirect(vec3 d) {
    float lon = atan(d.x, -d.z);
    float lat = asin(clamp(d.y, -1.0, 1.0));
    return vec2(lon / (2.0 * PI) + 0.5, lat / PI + 0.5);
}

// Ported from Android GeometryHelper.kt (JVET / YouTube 3x2 Equi-Angular Cubemap):
//   face 0 (+X): u=-z/nx, v=-y/nx   face 1 (-X): u= z/nx, v=-y/nx
//   face 2 (+Y): u= x/ny, v= z/ny   face 3 (-Y): u= x/ny, v=-z/ny
//   face 4 (+Z): u= x/nz, v=-y/nz   face 5 (-Z): u=-x/nz, v=-y/nz
// Atlas layout: col = face % 3, row = face / 3.
vec2 dirToEac(vec3 d) {
    vec3 a = abs(d);
    float face = 0.0;
    float tu = 0.0;
    float tv = 0.0;
    if (a.x >= a.y && a.x >= a.z) {
        float inv = 1.0 / d.x;
        tu = -d.z * inv;
        tv = -d.y * inv;
        face = (d.x >= 0.0) ? 0.0 : 1.0;
        if (face == 1.0) { tu = -tu; }
    } else if (a.y >= a.x && a.y >= a.z) {
        float inv = 1.0 / d.y;
        tu = d.x * inv;
        tv = d.z * inv;
        face = (d.y >= 0.0) ? 2.0 : 3.0;
        if (face == 3.0) { tv = -tv; }
    } else {
        float inv = 1.0 / d.z;
        tu = d.x * inv;
        tv = -d.y * inv;
        face = (d.z >= 0.0) ? 4.0 : 5.0;
        if (face == 5.0) { tu = -tu; }
    }
    tu = clamp(tu, -1.0, 1.0);
    tv = clamp(tv, -1.0, 1.0);
    float k = PI * 0.25;
    float s = (atan(tu) / k + 1.0) * 0.5;
    float t = (atan(tv) / k + 1.0) * 0.5;
    float col = mod(face, 3.0);
    float row = floor(face / 3.0);
    // sampleSrc flips V via (1.0 - uv.y), so invert row/t to align with top-down atlas
    return vec2((col + s) / 3.0, 1.0 - (row + t) / 2.0);
}

void main() {
    vec2 viewUv = vUv;
    float eyeIndex = 0.0; // 0 = left/mono, 1 = right
    float effAspect = uAspect;
    if (uSplitScreen == 1) {
        eyeIndex = (vUv.x >= 0.5) ? 1.0 : 0.0;
        viewUv = vec2(fract(vUv.x * 2.0), vUv.y);
        // Thin dark center divider between left/right eyes
        if (abs(vUv.x - 0.5) < 0.002) {
            gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
            return;
        }
        viewUv.x += (eyeIndex == 0.0 ? uIpdOffset : -uIpdOffset);
        effAspect = uAspect * 0.5;
        if (uDistortion == 1) {
            // Brown-Conrady Cardboard v2 coefficients matching Android VRGLShaders.kt (curv=0.35)
            vec2 p = viewUv * 2.0 - 1.0;
            float r2 = dot(p, p);
            float scaleFactor = clamp(1.0 + 0.34 * r2 + 0.18 * r2 * r2, 1.0, 3.5);
            p *= scaleFactor;
            viewUv = p * 0.5 + 0.5;
            if (viewUv.x < 0.0 || viewUv.x > 1.0 || viewUv.y < 0.0 || viewUv.y > 1.0) {
                gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                return;
            }
        }
    }

    vec2 uv;
    if (uProjMode == 0) {
        uv = clamp(viewUv, 0.001, 0.999);
    } else {
        vec2 ndc = viewUv * 2.0 - 1.0;
        float tanHalf = tan(radians(uFovDeg) * 0.5);
        vec3 ray = normalize(vec3(ndc.x * effAspect * tanHalf, ndc.y * tanHalf, -1.0));
        vec3 d = rotateView(ray, uYawRad, uPitchRad);
        if (uProjMode == 1) {
            uv = dirToEquirect(d);
        } else if (uProjMode == 2) {
            if (d.z > 0.0) {
                gl_FragColor = vec4(0.02, 0.03, 0.05, 1.0);
                return;
            }
            float lon = atan(d.x, -d.z);
            float lat = asin(clamp(d.y, -1.0, 1.0));
            uv = vec2(lon / PI + 0.5, lat / PI + 0.5);
        } else if (uProjMode == 3) {
            uv = dirToEac(d);
        } else {
            float theta = acos(clamp(-d.z, -1.0, 1.0));
            float halfFish = radians(clamp(uFisheyeFovDeg, 150.0, 240.0)) * 0.5;
            float r = theta / halfFish * 0.5;
            if (r > 0.5) {
                gl_FragColor = vec4(0.02, 0.03, 0.05, 1.0);
                return;
            }
            float phi = atan(d.y, d.x);
            uv = vec2(0.5 + r * cos(phi), 0.5 + r * sin(phi));
        }
        uv = clamp(uv, 0.001, 0.999);
    }

    // Mirror horizontally WITHIN the active eye segment (matches Android VRGLShaders.kt)
    // so mirroring never swaps Left/Right SBS eyes.
    if (uMirrorH == 1) {
        uv.x = 1.0 - uv.x;
    }

    if (uStereoMode == 1) { // SBS
        float ox = ((uSplitScreen == 1 ? int(eyeIndex) : 0) == uSwapEyes) ? 0.0 : 0.5;
        uv = vec2(ox + uv.x * 0.5, uv.y);
    } else if (uStereoMode == 2) { // TAB (top = left eye in standard VR convention)
        float oy = ((uSplitScreen == 1 ? int(eyeIndex) : 0) == uSwapEyes) ? 0.5 : 0.0;
        uv = vec2(uv.x, oy + uv.y * 0.5);
    }

    if (uHasFrame == 1 || uHasPano == 1) {
        vec3 c = sampleSrc(uv).rgb;
        if (uBeautySmooth > 0.01 || uBeautyWhiten > 0.01 || uBeautyRosy > 0.01 || uBeautySharpen > 0.01) {
            c = applyBeauty(uv, c);
        }
        gl_FragColor = vec4(c, 1.0);
    } else {
        // Subtle dark spherical grid before first decoded video frame arrives
        float gx = smoothstep(0.96, 1.0, abs(cos(uv.x * PI * 12.0)));
        float gy = smoothstep(0.96, 1.0, abs(cos(uv.y * PI * 6.0)));
        float g = max(gx, gy) * 0.16;
        gl_FragColor = vec4(0.03 + g * 0.25, 0.04 + g * 0.85, 0.07 + g * 0.90, 1.0);
    }
}
)";

constexpr float kQuadVerts[] = {
    -1.0f, -1.0f,
     1.0f, -1.0f,
    -1.0f,  1.0f,
     1.0f,  1.0f
};

constexpr float kDegToRad = 3.14159265359f / 180.0f;

} // namespace

VrRenderer& VrRenderer::Instance() {
    static VrRenderer inst;
    return inst;
}

VrRenderer::~VrRenderer() {
    StopRenderThread();
}

void VrRenderer::StopRenderThread() {
    {
        std::lock_guard<std::mutex> lock(m_mutex);
        m_running = false;
        m_dirty = true;
    }
    m_cv.notify_all();
    if (m_renderThread.joinable()) {
        m_renderThread.join();
    }
}

void VrRenderer::RequestDrawLocked() {
    m_dirty = true;
    m_cv.notify_all();
}

void VrRenderer::OnSurfaceCreated(OHNativeWindow* window, uint64_t width, uint64_t height) {
    StopRenderThread();
    {
        std::lock_guard<std::mutex> lock(m_mutex);
        m_window = window;
        m_width = width;
        m_height = height;
        m_running = true;
        m_initDone = false;
        m_dirty = true;
        m_videoFramePending = false;
    }
    m_renderThread = std::thread(&VrRenderer::RenderThreadMain, this);
    {
        std::unique_lock<std::mutex> lock(m_mutex);
        m_initCv.wait_for(lock, std::chrono::seconds(2), [this] { return m_initDone; });
    }
}

void VrRenderer::RenderThreadMain() {
    {
        std::lock_guard<std::mutex> lock(m_mutex);
        if (m_window && InitEgl(m_window) && InitShaders()) {
            InitNativeImage();
            m_dirty = true;
        }
        m_initDone = true;
    }
    m_initCv.notify_all();

    auto lastDraw = std::chrono::steady_clock::now() - std::chrono::milliseconds(20);
    while (true) {
        std::unique_lock<std::mutex> lock(m_mutex);
        m_cv.wait_for(lock, std::chrono::milliseconds(50), [this] {
            return !m_running || m_dirty || m_videoFramePending;
        });
        if (!m_running) {
            break;
        }
        if (!m_dirty && !m_videoFramePending) {
            continue;
        }

        // Default (m_lock60Fps == false): run at full screen refresh rate (120Hz/144Hz).
        // When m_lock60Fps == true: cap at ~60fps (16ms frame interval) to save battery.
        if (m_lock60Fps) {
            const auto now = std::chrono::steady_clock::now();
            const auto elapsed = std::chrono::duration_cast<std::chrono::milliseconds>(now - lastDraw).count();
            if (elapsed < 16) {
                lock.unlock();
                std::this_thread::sleep_for(std::chrono::milliseconds(16 - elapsed));
                lock.lock();
                if (!m_running) {
                    break;
                }
            }
        }
        DrawLocked();
        m_dirty = false;
        lastDraw = std::chrono::steady_clock::now();
    }
    DestroyEgl();
}

void VrRenderer::OnSurfaceChanged(uint64_t width, uint64_t height) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_width = width;
    m_height = height;
    RequestDrawLocked();
}

void VrRenderer::OnSurfaceDestroyed() {
    StopRenderThread();
    std::lock_guard<std::mutex> lock(m_mutex);
    m_window = nullptr;
}

bool VrRenderer::InitEgl(OHNativeWindow* window) {
    DestroyEgl();
    m_display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (m_display == EGL_NO_DISPLAY) {
        OH_LOG_ERROR(LOG_APP, "eglGetDisplay failed");
        return false;
    }
    if (!eglInitialize(m_display, nullptr, nullptr)) {
        OH_LOG_ERROR(LOG_APP, "eglInitialize failed");
        return false;
    }
    const EGLint attribs[] = {
        EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
        EGL_RED_SIZE, 8,
        EGL_GREEN_SIZE, 8,
        EGL_BLUE_SIZE, 8,
        EGL_ALPHA_SIZE, 8,
        EGL_NONE
    };
    EGLConfig config = nullptr;
    EGLint numConfigs = 0;
    if (!eglChooseConfig(m_display, attribs, &config, 1, &numConfigs) || numConfigs < 1) {
        OH_LOG_ERROR(LOG_APP, "eglChooseConfig failed");
        return false;
    }
    const EGLint ctxAttribs[] = { EGL_CONTEXT_CLIENT_VERSION, 3, EGL_NONE };
    m_context = eglCreateContext(m_display, config, EGL_NO_CONTEXT, ctxAttribs);
    if (m_context == EGL_NO_CONTEXT) {
        OH_LOG_ERROR(LOG_APP, "eglCreateContext failed");
        return false;
    }
    m_surface = eglCreateWindowSurface(m_display, config, reinterpret_cast<EGLNativeWindowType>(window), nullptr);
    if (m_surface == EGL_NO_SURFACE) {
        OH_LOG_ERROR(LOG_APP, "eglCreateWindowSurface failed");
        return false;
    }
    if (!eglMakeCurrent(m_display, m_surface, m_surface, m_context)) {
        OH_LOG_ERROR(LOG_APP, "eglMakeCurrent failed");
        return false;
    }
    OH_LOG_INFO(LOG_APP, "EGL/GLES3 initialized %{public}llux%{public}llu",
                static_cast<unsigned long long>(m_width), static_cast<unsigned long long>(m_height));
    return true;
}

void VrRenderer::DestroyEgl() {
    if (m_nativeImage) {
        OH_NativeImage_Destroy(&m_nativeImage);
        m_nativeImage = nullptr;
    }
    m_videoSurfaceId.clear();
    m_hasVideoFrame = false;

    if (m_display != EGL_NO_DISPLAY) {
        eglMakeCurrent(m_display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (m_program) { glDeleteProgram(m_program); m_program = 0; }
        if (m_vbo) { glDeleteBuffers(1, &m_vbo); m_vbo = 0; }
        if (m_vao) { glDeleteVertexArrays(1, &m_vao); m_vao = 0; }
        if (m_videoTex) { glDeleteTextures(1, &m_videoTex); m_videoTex = 0; }
        if (m_panoTex) { glDeleteTextures(1, &m_panoTex); m_panoTex = 0; }
        if (m_surface != EGL_NO_SURFACE) { eglDestroySurface(m_display, m_surface); m_surface = EGL_NO_SURFACE; }
        if (m_context != EGL_NO_CONTEXT) { eglDestroyContext(m_display, m_context); m_context = EGL_NO_CONTEXT; }
        eglTerminate(m_display);
        m_display = EGL_NO_DISPLAY;
    }
}

GLuint VrRenderer::CompileShader(GLenum type, const char* src) {
    GLuint s = glCreateShader(type);
    glShaderSource(s, 1, &src, nullptr);
    glCompileShader(s);
    GLint ok = 0;
    glGetShaderiv(s, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        char buf[512] = {0};
        glGetShaderInfoLog(s, sizeof(buf) - 1, nullptr, buf);
        OH_LOG_ERROR(LOG_APP, "Shader compile failed: %{public}s", buf);
        glDeleteShader(s);
        return 0;
    }
    return s;
}

bool VrRenderer::InitShaders() {
    GLuint vs = CompileShader(GL_VERTEX_SHADER, kVertSrc);
    GLuint fs = CompileShader(GL_FRAGMENT_SHADER, kFragSrc);
    if (!vs || !fs) return false;
    m_program = glCreateProgram();
    glAttachShader(m_program, vs);
    glAttachShader(m_program, fs);
    glBindAttribLocation(m_program, 0, "aPos");
    glLinkProgram(m_program);
    glDeleteShader(vs);
    glDeleteShader(fs);
    GLint ok = 0;
    glGetProgramiv(m_program, GL_LINK_STATUS, &ok);
    if (!ok) {
        char buf[512] = {0};
        glGetProgramInfoLog(m_program, sizeof(buf) - 1, nullptr, buf);
        OH_LOG_ERROR(LOG_APP, "Program link failed: %{public}s", buf);
        return false;
    }

    glGenVertexArrays(1, &m_vao);
    glBindVertexArray(m_vao);
    glGenBuffers(1, &m_vbo);
    glBindBuffer(GL_ARRAY_BUFFER, m_vbo);
    glBufferData(GL_ARRAY_BUFFER, sizeof(kQuadVerts), kQuadVerts, GL_STATIC_DRAW);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 2 * sizeof(float), nullptr);
    glBindVertexArray(0);

    glGenTextures(1, &m_videoTex);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, m_videoTex);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    glTexParameteri(GL_TEXTURE_EXTERNAL_OES, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

    glGenTextures(1, &m_panoTex);
    glBindTexture(GL_TEXTURE_2D, m_panoTex);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_REPEAT);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    if (!m_pendingPanoRgba.empty() && m_pendingPanoW > 0 && m_pendingPanoH > 0) {
        m_panoDirty = true;
    }

    // Cache all uniform locations once
    m_uTex = glGetUniformLocation(m_program, "uTex");
    m_uPanoTex = glGetUniformLocation(m_program, "uPanoTex");
    m_uTexMatrix = glGetUniformLocation(m_program, "uTexMatrix");
    m_uHasFrame = glGetUniformLocation(m_program, "uHasFrame");
    m_uHasPano = glGetUniformLocation(m_program, "uHasPano");
    m_uProjMode = glGetUniformLocation(m_program, "uProjMode");
    m_uStereoMode = glGetUniformLocation(m_program, "uStereoMode");
    m_uSwapEyes = glGetUniformLocation(m_program, "uSwapEyes");
    m_uAspect = glGetUniformLocation(m_program, "uAspect");
    m_uFovDeg = glGetUniformLocation(m_program, "uFovDeg");
    m_uYawRad = glGetUniformLocation(m_program, "uYawRad");
    m_uPitchRad = glGetUniformLocation(m_program, "uPitchRad");
    m_uBeautySmooth = glGetUniformLocation(m_program, "uBeautySmooth");
    m_uBeautyWhiten = glGetUniformLocation(m_program, "uBeautyWhiten");
    m_uBeautyRosy = glGetUniformLocation(m_program, "uBeautyRosy");
    m_uBeautySharpen = glGetUniformLocation(m_program, "uBeautySharpen");
    m_uFisheyeFovDeg = glGetUniformLocation(m_program, "uFisheyeFovDeg");
    m_uMirrorH = glGetUniformLocation(m_program, "uMirrorH");
    m_uSplitScreen = glGetUniformLocation(m_program, "uSplitScreen");
    m_uIpdOffset = glGetUniformLocation(m_program, "uIpdOffset");
    m_uDistortion = glGetUniformLocation(m_program, "uDistortion");
    return true;
}

bool VrRenderer::InitNativeImage() {
    m_nativeImage = OH_NativeImage_Create(m_videoTex, GL_TEXTURE_EXTERNAL_OES);
    if (!m_nativeImage) {
        OH_LOG_ERROR(LOG_APP, "OH_NativeImage_Create failed");
        return false;
    }
    uint64_t surfaceId = 0;
    if (OH_NativeImage_GetSurfaceId(m_nativeImage, &surfaceId) == 0) {
        m_videoSurfaceId = std::to_string(surfaceId);
        OH_LOG_INFO(LOG_APP, "OH_NativeImage surfaceId=%{public}s", m_videoSurfaceId.c_str());
    }
    OH_OnFrameAvailableListener listener{};
    listener.context = this;
    listener.onFrameAvailable = &VrRenderer::OnFrameAvailable;
    OH_NativeImage_SetOnFrameAvailableListener(m_nativeImage, listener);
    return true;
}

void VrRenderer::OnFrameAvailable(void* context) {
    auto* self = static_cast<VrRenderer*>(context);
    if (!self) return;
    std::lock_guard<std::mutex> lock(self->m_mutex);
    if (!self->m_hasVideoFrame) {
        OH_LOG_INFO(LOG_APP, "First video frame arrived via OH_NativeImage!");
    }
    self->m_hasVideoFrame = true;
    self->m_videoFramePending = true;
    self->m_dirty = true;
    self->m_cv.notify_all();
}

void VrRenderer::SetProjectionMode(int mode) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_projMode = std::clamp(mode, 0, 4);
    RequestDrawLocked();
}

void VrRenderer::SetStereoMode(int mode) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_stereoMode = std::clamp(mode, 0, 2);
    RequestDrawLocked();
}

void VrRenderer::SetSwapEyes(bool swap) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_swapEyes = swap ? 1 : 0;
    RequestDrawLocked();
}

void VrRenderer::SetView(float yawDeg, float pitchDeg, float fovDeg) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_yawDeg = yawDeg;
    m_pitchDeg = std::clamp(pitchDeg, -85.0f, 85.0f);
    m_fovDeg = std::clamp(fovDeg, 45.0f, 140.0f);
    RequestDrawLocked();
}

void VrRenderer::Pan(float deltaYawDeg, float deltaPitchDeg) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_yawDeg += deltaYawDeg;
    m_pitchDeg = std::clamp(m_pitchDeg + deltaPitchDeg, -85.0f, 85.0f);
    RequestDrawLocked();
}

void VrRenderer::ResetView() {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_yawDeg = 0.0f;
    m_pitchDeg = 0.0f;
    RequestDrawLocked();
}

std::string VrRenderer::GetVideoSurfaceId() {
    std::lock_guard<std::mutex> lock(m_mutex);
    return m_videoSurfaceId;
}

void VrRenderer::SetPanoramaRgba(const uint8_t* rgba, int width, int height) {
    if (!rgba || width <= 0 || height <= 0) return;
    const size_t bytes = static_cast<size_t>(width) * static_cast<size_t>(height) * 4;
    std::lock_guard<std::mutex> lock(m_mutex);
    m_pendingPanoRgba.assign(rgba, rgba + bytes);
    m_pendingPanoW = width;
    m_pendingPanoH = height;
    m_panoDirty = true;
    m_hasPano = true;
    m_hasVideoFrame = false;
    m_videoFramePending = false;
    RequestDrawLocked();
}

void VrRenderer::ClearPanorama() {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_hasPano = false;
    m_pendingPanoRgba.clear();
    m_pendingPanoW = 0;
    m_pendingPanoH = 0;
    m_panoDirty = false;
    RequestDrawLocked();
}

void VrRenderer::SetBeauty(float smooth, float whiten, float rosy, float sharpen) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_beautySmooth = std::clamp(smooth, 0.0f, 1.0f);
    m_beautyWhiten = std::clamp(whiten, 0.0f, 1.0f);
    m_beautyRosy = std::clamp(rosy, 0.0f, 1.0f);
    m_beautySharpen = std::clamp(sharpen, 0.0f, 1.0f);
    RequestDrawLocked();
}

void VrRenderer::SetLensOptions(float fisheyeFovDeg, bool mirrorH, bool splitScreen, float ipdOffset, bool distortion) {
    std::lock_guard<std::mutex> lock(m_mutex);
    m_fisheyeFovDeg = std::clamp(fisheyeFovDeg, 150.0f, 240.0f);
    m_mirrorH = mirrorH ? 1 : 0;
    m_splitScreen = splitScreen ? 1 : 0;
    m_ipdOffset = std::clamp(ipdOffset, -0.15f, 0.15f);
    m_distortion = distortion ? 1 : 0;
    RequestDrawLocked();
}

void VrRenderer::RenderFrame() {
    std::lock_guard<std::mutex> lock(m_mutex);
    RequestDrawLocked();
}

void VrRenderer::SetLock60Fps(bool lock) {
    std::lock_guard<std::mutex> guard(m_mutex);
    m_lock60Fps = lock;
}

void VrRenderer::DrawLocked() {
    if (m_display == EGL_NO_DISPLAY || m_surface == EGL_NO_SURFACE || m_context == EGL_NO_CONTEXT || !m_program) {
        return;
    }
    if (m_nativeImage && m_videoFramePending) {
        const int32_t rc = OH_NativeImage_UpdateSurfaceImage(m_nativeImage);
        if (rc != 0) {
            OH_LOG_ERROR(LOG_APP, "OH_NativeImage_UpdateSurfaceImage rc=%{public}d", rc);
        }
        OH_NativeImage_GetTransformMatrixV2(m_nativeImage, m_texMatrix);
        m_videoFramePending = false;
    }
    if (m_panoDirty && m_panoTex && !m_pendingPanoRgba.empty() && m_pendingPanoW > 0 && m_pendingPanoH > 0) {
        glBindTexture(GL_TEXTURE_2D, m_panoTex);
        glPixelStorei(GL_UNPACK_ALIGNMENT, 1);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, m_pendingPanoW, m_pendingPanoH, 0,
                     GL_RGBA, GL_UNSIGNED_BYTE, m_pendingPanoRgba.data());
        m_panoDirty = false;
    }

    const GLsizei w = static_cast<GLsizei>(m_width > 0 ? m_width : 1);
    const GLsizei h = static_cast<GLsizei>(m_height > 0 ? m_height : 1);
    glViewport(0, 0, w, h);
    glClearColor(0.03f, 0.04f, 0.06f, 1.0f);
    glClear(GL_COLOR_BUFFER_BIT);

    glUseProgram(m_program);
    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_EXTERNAL_OES, m_videoTex);
    glUniform1i(m_uTex, 0);
    glActiveTexture(GL_TEXTURE1);
    glBindTexture(GL_TEXTURE_2D, m_panoTex);
    glUniform1i(m_uPanoTex, 1);
    glUniformMatrix4fv(m_uTexMatrix, 1, GL_FALSE, m_texMatrix);
    glUniform1i(m_uHasFrame, m_hasVideoFrame ? 1 : 0);
    glUniform1i(m_uHasPano, m_hasPano ? 1 : 0);
    glUniform1i(m_uProjMode, m_projMode);
    glUniform1i(m_uStereoMode, m_stereoMode);
    glUniform1i(m_uSwapEyes, m_swapEyes);
    glUniform1f(m_uAspect, static_cast<float>(w) / static_cast<float>(h));
    glUniform1f(m_uFovDeg, m_fovDeg);
    glUniform1f(m_uYawRad, m_yawDeg * kDegToRad);
    glUniform1f(m_uPitchRad, m_pitchDeg * kDegToRad);
    glUniform1f(m_uBeautySmooth, m_beautySmooth);
    glUniform1f(m_uBeautyWhiten, m_beautyWhiten);
    glUniform1f(m_uBeautyRosy, m_beautyRosy);
    glUniform1f(m_uBeautySharpen, m_beautySharpen);
    glUniform1f(m_uFisheyeFovDeg, m_fisheyeFovDeg);
    glUniform1i(m_uMirrorH, m_mirrorH);
    glUniform1i(m_uSplitScreen, m_splitScreen);
    glUniform1f(m_uIpdOffset, m_ipdOffset);
    glUniform1i(m_uDistortion, m_distortion);

    glBindVertexArray(m_vao);
    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
    glBindVertexArray(0);
    eglSwapBuffers(m_display, m_surface);
}
