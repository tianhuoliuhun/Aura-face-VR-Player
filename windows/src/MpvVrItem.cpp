#include "MpvVrItem.h"

#include <QCoreApplication>
#include <QDebug>
#include <QFileInfo>
#include <QMetaObject>
#include <QOpenGLBuffer>
#include <QOpenGLContext>
#include <QOpenGLFramebufferObject>
#include <QOpenGLFunctions>
#include <QOpenGLShaderProgram>
#include <QOpenGLVertexArrayObject>
#include <QQuickWindow>
#include <algorithm>
#include <cmath>
#include <memory>

#ifdef AURA_HAS_LIBMPV
static void* getMpvGlProcAddress(void* /*ctx*/, const char* name) {
    QOpenGLContext* glctx = QOpenGLContext::currentContext();
    if (!glctx) return nullptr;
    return reinterpret_cast<void*>(glctx->getProcAddress(QByteArray(name)));
}
#endif

namespace {

constexpr const char* kVertSrc = R"(#version 330 core
layout(location = 0) in vec2 aPos;
out vec2 vUv;
void main() {
    vUv = aPos * 0.5 + 0.5;
    gl_Position = vec4(aPos, 0.0, 1.0);
}
)";

// Desktop GLSL 330 VR projection shader supporting 2D / VR360 / VR180 / EAC / Fisheye + MONO/SBS/TAB + yaw/pitch/fov
constexpr const char* kFragSrc = R"(#version 330 core
in vec2 vUv;
out vec4 fragColor;

uniform sampler2D uTex;
uniform int uProjMode;     // 0=2D, 1=VR360, 2=VR180, 3=EAC, 4=Fisheye
uniform int uStereoMode;   // 0=MONO, 1=SBS, 2=TAB
uniform int uSwapEyes;     // 0/1
uniform float uAspect;     // viewport w/h
uniform float uFovDeg;     // 45..140
uniform float uYawRad;
uniform float uPitchRad;

const float PI = 3.14159265359;

vec2 applyStereoCrop(vec2 uv) {
    if (uStereoMode == 1) { // SBS -> left eye (or right if swapped)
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

vec2 dirToEac(vec3 d) {
    vec3 a = abs(d);
    float u = 0.0, v = 0.0;
    float col = 0.0, row = 0.0;
    if (a.z >= a.x && a.z >= a.y) {
        if (d.z < 0.0) { u = d.x / a.z; v = d.y / a.z; col = 1.0; row = 1.0; }
        else           { u = -d.x / a.z; v = d.y / a.z; col = 2.0; row = 0.0; }
    } else if (a.x >= a.y) {
        if (d.x < 0.0) { u = -d.z / a.x; v = d.y / a.x; col = 0.0; row = 1.0; }
        else           { u = d.z / a.x; v = d.y / a.x; col = 2.0; row = 1.0; }
    } else {
        if (d.y > 0.0) { u = d.x / a.y; v = -d.z / a.y; col = 1.0; row = 0.0; }
        else           { u = d.x / a.y; v = d.z / a.y; col = 0.0; row = 0.0; }
    }
    u = atan(u) * (4.0 / PI) * 0.5 + 0.5;
    v = atan(v) * (4.0 / PI) * 0.5 + 0.5;
    return vec2((col + u) / 3.0, (row + v) / 2.0);
}

void main() {
    if (uProjMode == 0) {
        fragColor = texture(uTex, applyStereoCrop(vUv));
        return;
    }

    vec2 ndc = vUv * 2.0 - 1.0;
    float tanHalf = tan(radians(uFovDeg) * 0.5);
    vec3 ray = normalize(vec3(ndc.x * uAspect * tanHalf, ndc.y * tanHalf, -1.0));
    vec3 d = rotateView(ray, uYawRad, uPitchRad);

    vec2 uv;
    if (uProjMode == 1) { // VR360
        uv = dirToEquirect(d);
    } else if (uProjMode == 2) { // VR180
        if (d.z > 0.0) {
            fragColor = vec4(0.02, 0.03, 0.05, 1.0);
            return;
        }
        float lon = atan(d.x, -d.z);
        float lat = asin(clamp(d.y, -1.0, 1.0));
        uv = vec2(lon / PI + 0.5, lat / PI + 0.5);
    } else if (uProjMode == 3) { // EAC
        uv = dirToEac(d);
    } else { // Fisheye (180° equidistant)
        float theta = acos(clamp(-d.z, -1.0, 1.0));
        float r = theta / (PI * 0.5) * 0.5;
        if (r > 0.5) {
            fragColor = vec4(0.02, 0.03, 0.05, 1.0);
            return;
        }
        float phi = atan(d.y, d.x);
        uv = vec2(0.5 + r * cos(phi), 0.5 + r * sin(phi));
    }

    fragColor = texture(uTex, applyStereoCrop(uv));
}
)";

int projModeToInt(const QString& m) {
    if (m == QStringLiteral("VR360")) return 1;
    if (m == QStringLiteral("VR180")) return 2;
    if (m == QStringLiteral("EAC")) return 3;
    if (m == QStringLiteral("Fisheye")) return 4;
    return 0;
}

int stereoModeToInt(const QString& m) {
    if (m == QStringLiteral("SBS")) return 1;
    if (m == QStringLiteral("TAB")) return 2;
    return 0;
}

} // namespace

class MpvVrRenderer : public QQuickFramebufferObject::Renderer, protected QOpenGLFunctions {
public:
    explicit MpvVrRenderer() = default;
    ~MpvVrRenderer() override = default;

    QOpenGLFramebufferObject* createFramebufferObject(const QSize& size) override {
        QOpenGLFramebufferObjectFormat fmt;
        fmt.setAttachment(QOpenGLFramebufferObject::CombinedDepthStencil);
        return new QOpenGLFramebufferObject(size, fmt);
    }

    void synchronize(QQuickFramebufferObject* item) override {
        auto* v = static_cast<MpvVrItem*>(item);
        m_item = v;
        m_proj = projModeToInt(v->projectionMode());
        m_stereo = stereoModeToInt(v->stereoMode());
        m_swap = v->swapEyes() ? 1 : 0;
        m_fov = static_cast<float>(v->fov());
        m_yaw = static_cast<float>(v->yaw() * M_PI / 180.0);
        m_pitch = static_cast<float>(v->pitch() * M_PI / 180.0);
    }

    void ensureGlResources(const QSize& size) {
        if (!m_glInit) {
            initializeOpenGLFunctions();
            m_prog = std::make_unique<QOpenGLShaderProgram>();
            m_prog->addShaderFromSourceCode(QOpenGLShader::Vertex, kVertSrc);
            m_prog->addShaderFromSourceCode(QOpenGLShader::Fragment, kFragSrc);
            m_prog->link();

            static const float quad[] = {
                -1.f, -1.f,
                 1.f, -1.f,
                -1.f,  1.f,
                 1.f,  1.f,
            };
            m_vao.create();
            m_vao.bind();
            m_vbo.create();
            m_vbo.bind();
            m_vbo.allocate(quad, sizeof(quad));
            m_prog->enableAttributeArray(0);
            m_prog->setAttributeBuffer(0, GL_FLOAT, 0, 2);
            m_vao.release();
            m_vbo.release();
            m_glInit = true;
        }
        if (!m_videoFbo || m_videoFbo->size() != size) {
            m_videoFbo = std::make_unique<QOpenGLFramebufferObject>(size);
        }
    }

    void render() override {
        const QSize sz = framebufferObject()->size();
        ensureGlResources(sz);

#ifdef AURA_HAS_LIBMPV
        if (m_item) {
            m_item->initMpvGlIfNeeded();
            if (auto* gl = m_item->mpvRenderContext()) {
                mpv_opengl_fbo mpfbo{
                    static_cast<int>(m_videoFbo->handle()),
                    sz.width(),
                    sz.height(),
                    0
                };
                int flipY = 0;
                mpv_render_param params[] = {
                    { MPV_RENDER_PARAM_OPENGL_FBO, &mpfbo },
                    { MPV_RENDER_PARAM_FLIP_Y, &flipY },
                    { MPV_RENDER_PARAM_INVALID, nullptr }
                };
                mpv_render_context_render(gl, params);
            }
        }
#endif

        framebufferObject()->bind();
        glViewport(0, 0, sz.width(), sz.height());
        glClearColor(0.035f, 0.047f, 0.067f, 1.0f);
        glClear(GL_COLOR_BUFFER_BIT);

        if (m_prog && m_prog->isLinked() && m_videoFbo) {
            m_prog->bind();
            glActiveTexture(GL_TEXTURE0);
            glBindTexture(GL_TEXTURE_2D, m_videoFbo->texture());
            m_prog->setUniformValue("uTex", 0);
            m_prog->setUniformValue("uProjMode", m_proj);
            m_prog->setUniformValue("uStereoMode", m_stereo);
            m_prog->setUniformValue("uSwapEyes", m_swap);
            m_prog->setUniformValue("uAspect", sz.height() > 0 ? float(sz.width()) / float(sz.height()) : 1.777f);
            m_prog->setUniformValue("uFovDeg", m_fov);
            m_prog->setUniformValue("uYawRad", m_yaw);
            m_prog->setUniformValue("uPitchRad", m_pitch);
            m_vao.bind();
            glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);
            m_vao.release();
            m_prog->release();
        }
    }

private:
    MpvVrItem* m_item = nullptr;
    bool m_glInit = false;
    std::unique_ptr<QOpenGLShaderProgram> m_prog;
    std::unique_ptr<QOpenGLFramebufferObject> m_videoFbo;
    QOpenGLVertexArrayObject m_vao;
    QOpenGLBuffer m_vbo{QOpenGLBuffer::VertexBuffer};

    int m_proj = 0;
    int m_stereo = 0;
    int m_swap = 0;
    float m_fov = 90.0f;
    float m_yaw = 0.0f;
    float m_pitch = 0.0f;
};

MpvVrItem::MpvVrItem(QQuickItem* parent) : QQuickFramebufferObject(parent) {
    setMirrorVertically(false);
#ifdef AURA_HAS_LIBMPV
    m_mpv = mpv_create();
    if (m_mpv) {
        mpv_set_option_string(m_mpv, "terminal", "no");
        mpv_set_option_string(m_mpv, "vo", "libmpv");
        mpv_set_option_string(m_mpv, "hwdec", "auto-safe");
        mpv_set_option_string(m_mpv, "keep-open", "yes");
        mpv_set_option_string(m_mpv, "ytdl", "yes");
        // Network buffering & auto-reconnect tuning for 1080p/4K VR HLS/DASH streams
        mpv_set_option_string(m_mpv, "cache", "yes");
        mpv_set_option_string(m_mpv, "demuxer-max-bytes", "150MiB");
        mpv_set_option_string(m_mpv, "demuxer-max-back-bytes", "50MiB");
        mpv_set_option_string(m_mpv, "demuxer-readahead-secs", "30");
        mpv_set_option_string(m_mpv, "network-timeout", "15");
        mpv_set_option_string(m_mpv, "hls-bitrate", "max");
        mpv_set_option_string(m_mpv, "demuxer-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=5");
        // Match Android HttpPlaybackHeaders.DESKTOP_UA (avoids CDN 403 on bare "libmpv" UA)
        mpv_set_option_string(
            m_mpv,
            "user-agent",
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        );
        // Optional Netscape cookies.txt (portable data/cookies.txt or next to exe)
        const QString appDir = QCoreApplication::applicationDirPath();
        const QString portableCookies = QFileInfo(appDir + QStringLiteral("/data/cookies.txt")).absoluteFilePath();
        const QString rootCookies = QFileInfo(appDir + QStringLiteral("/cookies.txt")).absoluteFilePath();
        const QString cookiesFile = QFileInfo::exists(portableCookies)
            ? portableCookies
            : (QFileInfo::exists(rootCookies) ? rootCookies : QString());
        if (!cookiesFile.isEmpty()) {
            const QByteArray cf = cookiesFile.toUtf8();
            mpv_set_option_string(m_mpv, "cookies-file", cf.constData());
            qInfo() << "mpv cookies-file:" << cookiesFile;
        }
        const QString localYtdlp = QFileInfo(appDir + QStringLiteral("/yt-dlp.exe")).absoluteFilePath();
        if (QFileInfo::exists(localYtdlp)) {
            const QByteArray opt = (QStringLiteral("ytdl_hook-ytdl_path=") + localYtdlp).toUtf8();
            const int rc = mpv_set_option_string(m_mpv, "script-opts", opt.constData());
            qInfo() << "mpv ytdl_hook path:" << localYtdlp << "rc=" << rc;
        } else {
            qWarning() << "mpv bundled yt-dlp.exe not found at:" << localYtdlp;
        }
        if (!cookiesFile.isEmpty()) {
            const QByteArray rawOpt = (QStringLiteral("cookies=") + cookiesFile).toUtf8();
            mpv_set_option_string(m_mpv, "ytdl-raw-options", rawOpt.constData());
        }
        mpv_set_option_string(m_mpv, "sid", "no"); // avoid duplicate subtitles under TinyASR overlay
        if (mpv_initialize(m_mpv) < 0) {
            mpv_terminate_destroy(m_mpv);
            m_mpv = nullptr;
        } else {
            mpv_request_log_messages(m_mpv, "warn");
            mpv_observe_property(m_mpv, 0, "time-pos", MPV_FORMAT_DOUBLE);
            mpv_observe_property(m_mpv, 0, "duration", MPV_FORMAT_DOUBLE);
            mpv_observe_property(m_mpv, 0, "pause", MPV_FORMAT_FLAG);
            mpv_set_wakeup_callback(m_mpv, onMpvWakeup, this);
            double vol = m_volume * 100.0;
            mpv_set_property(m_mpv, "volume", MPV_FORMAT_DOUBLE, &vol);
        }
    }
#endif
}

MpvVrItem::~MpvVrItem() {
#ifdef AURA_HAS_LIBMPV
    if (m_mpvGl) {
        mpv_render_context_free(m_mpvGl);
        m_mpvGl = nullptr;
    }
    if (m_mpv) {
        mpv_terminate_destroy(m_mpv);
        m_mpv = nullptr;
    }
#endif
}

QQuickFramebufferObject::Renderer* MpvVrItem::createRenderer() const {
    return new MpvVrRenderer();
}

bool MpvVrItem::isLibmpvEnabled() const {
#ifdef AURA_HAS_LIBMPV
    return m_mpv != nullptr;
#else
    return false;
#endif
}

void MpvVrItem::setProjectionMode(const QString& m) {
    if (m_projectionMode == m) return;
    m_projectionMode = m;
    emit renderParamsChanged();
    update();
}

void MpvVrItem::setStereoMode(const QString& m) {
    if (m_stereoMode == m) return;
    m_stereoMode = m;
    emit renderParamsChanged();
    update();
}

void MpvVrItem::setSwapEyes(bool v) {
    if (m_swapEyes == v) return;
    m_swapEyes = v;
    emit renderParamsChanged();
    update();
}

void MpvVrItem::setFov(double v) {
    const double c = std::clamp(v, 45.0, 140.0);
    if (qFuzzyCompare(m_fov, c)) return;
    m_fov = c;
    emit renderParamsChanged();
    update();
}

void MpvVrItem::setYaw(double v) {
    if (qFuzzyCompare(m_yaw, v)) return;
    m_yaw = v;
    emit renderParamsChanged();
    update();
}

void MpvVrItem::setPitch(double v) {
    const double c = std::clamp(v, -85.0, 85.0);
    if (qFuzzyCompare(m_pitch, c)) return;
    m_pitch = c;
    emit renderParamsChanged();
    update();
}

void MpvVrItem::setVolume(double v) {
    const double c = std::clamp(v, 0.0, 1.0);
    if (qFuzzyCompare(m_volume, c)) return;
    m_volume = c;
#ifdef AURA_HAS_LIBMPV
    if (m_mpv) {
        double pct = c * 100.0;
        mpv_set_property_async(m_mpv, 0, "volume", MPV_FORMAT_DOUBLE, &pct);
    }
#endif
    emit volumeChanged();
}

void MpvVrItem::setSpeed(double v) {
    const double c = std::clamp(v, 0.5, 3.0);
    if (qFuzzyCompare(m_speed, c)) return;
    m_speed = c;
#ifdef AURA_HAS_LIBMPV
    if (m_mpv) {
        double spd = c;
        mpv_set_property_async(m_mpv, 0, "speed", MPV_FORMAT_DOUBLE, &spd);
    }
#endif
    emit speedChanged();
}

void MpvVrItem::load(const QUrl& url) {
    loadRaw(url.isLocalFile() ? url.toLocalFile() : url.toString());
}

void MpvVrItem::loadRaw(const QString& pathOrUrl) {
#ifdef AURA_HAS_LIBMPV
    if (!m_mpv) return;
    QString clean = pathOrUrl.trimmed();
    if (clean.startsWith(QLatin1String("http"), Qt::CaseInsensitive)) {
        const int secondHttp = clean.indexOf(QLatin1String("http"), 8, Qt::CaseInsensitive);
        if (secondHttp > 0) clean = clean.left(secondHttp).trimmed();
    }
    if (clean.isEmpty()) return;
    m_lastLoadedUrl = clean;
    m_lastLoadFromBrowser = false;
    m_fallbackFiredForCurrent = false;
    qInfo() << "mpv loadfile:" << clean;
    const QByteArray utf8 = clean.toUtf8();
    const char* args[] = { "loadfile", utf8.constData(), nullptr };
    mpv_command_async(m_mpv, 0, args);
    int pauseFlag = 0;
    mpv_set_property_async(m_mpv, 0, "pause", MPV_FORMAT_FLAG, &pauseFlag);
    update();
#else
    Q_UNUSED(pathOrUrl);
#endif
}

void MpvVrItem::loadWithHeaders(const QString& url,
                                const QString& referer,
                                const QString& cookie,
                                const QString& userAgent) {
#ifdef AURA_HAS_LIBMPV
    if (!m_mpv) return;
    auto sanitize = [](const QString& s) {
        QString c = s;
        c.remove(QLatin1Char('\r'));
        c.remove(QLatin1Char('\n'));
        return c.trimmed();
    };
    const QString cleanUa = sanitize(userAgent);
    const QString cleanRef = sanitize(referer);
    const QString cleanCk = sanitize(cookie);

    if (!cleanUa.isEmpty()) {
        const QByteArray ua = cleanUa.toUtf8();
        mpv_set_property_string(m_mpv, "user-agent", ua.constData());
    }
    mpv_set_property_string(m_mpv, "referrer", cleanRef.isEmpty() ? "" : cleanRef.toUtf8().constData());

    // Set http-header-fields via MPV_FORMAT_NODE_ARRAY so commas inside UA/Cookie are preserved verbatim
    QList<QByteArray> fields;
    if (!cleanUa.isEmpty()) fields.append((QStringLiteral("User-Agent: ") + cleanUa).toUtf8());
    if (!cleanRef.isEmpty()) fields.append((QStringLiteral("Referer: ") + cleanRef).toUtf8());
    if (!cleanCk.isEmpty()) fields.append((QStringLiteral("Cookie: ") + cleanCk).toUtf8());

    QVector<mpv_node> nodes(fields.size());
    for (int i = 0; i < fields.size(); ++i) {
        nodes[i].format = MPV_FORMAT_STRING;
        nodes[i].u.string = const_cast<char*>(fields[i].constData());
    }
    mpv_node_list list{};
    list.num = nodes.size();
    list.values = nodes.isEmpty() ? nullptr : nodes.data();
    mpv_node arrNode{};
    arrNode.format = MPV_FORMAT_NODE_ARRAY;
    arrNode.u.list = &list;
    const int rc = mpv_set_property(m_mpv, "http-header-fields", MPV_FORMAT_NODE, &arrNode);
    qInfo() << "mpv loadWithHeaders rc=" << rc << "fields=" << fields.size()
            << "hasRef=" << !cleanRef.isEmpty() << "hasCookie=" << !cleanCk.isEmpty();

    loadRaw(url);
    m_lastLoadFromBrowser = true;
#else
    Q_UNUSED(referer);
    Q_UNUSED(cookie);
    Q_UNUSED(userAgent);
    loadRaw(url);
    m_lastLoadFromBrowser = true;
#endif
}

void MpvVrItem::play() {
#ifdef AURA_HAS_LIBMPV
    if (!m_mpv) return;
    int pauseFlag = 0;
    mpv_set_property_async(m_mpv, 0, "pause", MPV_FORMAT_FLAG, &pauseFlag);
#endif
}

void MpvVrItem::pause() {
#ifdef AURA_HAS_LIBMPV
    if (!m_mpv) return;
    int pauseFlag = 1;
    mpv_set_property_async(m_mpv, 0, "pause", MPV_FORMAT_FLAG, &pauseFlag);
#endif
}

void MpvVrItem::togglePlayPause() {
    if (m_playing) pause();
    else play();
}

void MpvVrItem::seekMs(qint64 ms) {
#ifdef AURA_HAS_LIBMPV
    if (!m_mpv) return;
    const QByteArray sec = QByteArray::number(std::max<qint64>(0, ms) / 1000.0, 'f', 3);
    const char* args[] = { "seek", sec.constData(), "absolute", nullptr };
    mpv_command_async(m_mpv, 0, args);
#else
    Q_UNUSED(ms);
#endif
}

void MpvVrItem::stop() {
#ifdef AURA_HAS_LIBMPV
    if (!m_mpv) return;
    const char* args[] = { "stop", nullptr };
    mpv_command_async(m_mpv, 0, args);
#endif
}

#ifdef AURA_HAS_LIBMPV
void MpvVrItem::initMpvGlIfNeeded() {
    if (m_mpvGl || m_mpvGlInitAttempted || !m_mpv) return;
    m_mpvGlInitAttempted = true;
    mpv_opengl_init_params glInit{ getMpvGlProcAddress, nullptr };
    mpv_render_param params[] = {
        { MPV_RENDER_PARAM_API_TYPE, const_cast<char*>(MPV_RENDER_API_TYPE_OPENGL) },
        { MPV_RENDER_PARAM_OPENGL_INIT_PARAMS, &glInit },
        { MPV_RENDER_PARAM_INVALID, nullptr }
    };
    if (mpv_render_context_create(&m_mpvGl, m_mpv, params) < 0) {
        qWarning() << "Failed to create mpv_render_context";
        m_mpvGl = nullptr;
        return;
    }
    mpv_render_context_set_update_callback(m_mpvGl, onMpvUpdate, this);
}

void MpvVrItem::onMpvUpdate(void* ctx) {
    auto* self = static_cast<MpvVrItem*>(ctx);
    QMetaObject::invokeMethod(self, [self]() {
        self->update();
        emit self->frameReady();
    }, Qt::QueuedConnection);
}

void MpvVrItem::onMpvWakeup(void* ctx) {
    auto* self = static_cast<MpvVrItem*>(ctx);
    QMetaObject::invokeMethod(self, [self]() {
        self->pollMpvEvents();
    }, Qt::QueuedConnection);
}

void MpvVrItem::pollMpvEvents() {
    while (m_mpv) {
        mpv_event* ev = mpv_wait_event(m_mpv, 0);
        if (ev->event_id == MPV_EVENT_NONE) break;
        if (ev->event_id == MPV_EVENT_LOG_MESSAGE) {
            auto* log = static_cast<mpv_event_log_message*>(ev->data);
            const QString msg = QString::fromUtf8(log->text).trimmed();
            qWarning() << "[mpv" << log->prefix << log->level << "]" << msg;
            if (msg.contains(QLatin1String("HTTP error 403"), Qt::CaseInsensitive)) {
                if (!m_lastLoadFromBrowser && !m_fallbackFiredForCurrent
                    && m_lastLoadedUrl.startsWith(QLatin1String("http"), Qt::CaseInsensitive)) {
                    m_fallbackFiredForCurrent = true;
                    const QString reason = QStringLiteral("遇到 HTTP 403，已自动拉起内置浏览器打开");
                    emit playbackError(reason);
                    emit browserFallbackRequested(m_lastLoadedUrl, reason);
                } else {
                    emit playbackError(QStringLiteral("播放失败：HTTP 403（站点需要 cookies.txt 或浏览器会话）"));
                }
            } else if (msg.contains(QLatin1String("HTTP error 404"), Qt::CaseInsensitive)) {
                emit playbackError(QStringLiteral("播放失败：HTTP 404（链接已失效或不存在）"));
            } else if (msg.contains(QLatin1String("PhantomJS not found"), Qt::CaseInsensitive)) {
                if (!m_lastLoadFromBrowser && !m_fallbackFiredForCurrent
                    && m_lastLoadedUrl.startsWith(QLatin1String("http"), Qt::CaseInsensitive)) {
                    m_fallbackFiredForCurrent = true;
                    const QString reason = QStringLiteral("该视频需要 JS 解析，已自动拉起内置浏览器打开");
                    emit playbackError(reason);
                    emit browserFallbackRequested(m_lastLoadedUrl, reason);
                } else {
                    emit playbackError(QStringLiteral("该视频需要浏览器 JS 解析，请点击「浏览器打开」播放"));
                }
            }
        } else if (ev->event_id == MPV_EVENT_END_FILE) {
            auto* ef = static_cast<mpv_event_end_file*>(ev->data);
            if (ef->reason == MPV_END_FILE_REASON_ERROR) {
                const QString errStr = QString::fromUtf8(mpv_error_string(ef->error));
                qWarning() << "[mpv end-file error]" << ef->error << errStr;
                emit playbackError(QStringLiteral("播放失败：%1").arg(errStr));
            }
        } else if (ev->event_id == MPV_EVENT_PROPERTY_CHANGE) {
            auto* prop = static_cast<mpv_event_property*>(ev->data);
            if (!prop->data) continue;
            if (strcmp(prop->name, "time-pos") == 0 && prop->format == MPV_FORMAT_DOUBLE) {
                const qint64 ms = static_cast<qint64>(*static_cast<double*>(prop->data) * 1000.0);
                if (ms != m_positionMs) {
                    m_positionMs = ms;
                    emit positionChanged();
                }
            } else if (strcmp(prop->name, "duration") == 0 && prop->format == MPV_FORMAT_DOUBLE) {
                const qint64 ms = static_cast<qint64>(*static_cast<double*>(prop->data) * 1000.0);
                if (ms != m_durationMs) {
                    m_durationMs = ms;
                    emit durationChanged();
                }
            } else if (strcmp(prop->name, "pause") == 0 && prop->format == MPV_FORMAT_FLAG) {
                const bool playing = (*static_cast<int*>(prop->data) == 0);
                if (playing != m_playing) {
                    m_playing = playing;
                    emit playbackStateChanged();
                }
            }
        }
    }
}
#endif
