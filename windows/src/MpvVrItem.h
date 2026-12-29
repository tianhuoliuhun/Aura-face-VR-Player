#pragma once

#include <QQuickFramebufferObject>
#include <QUrl>
#include <QString>

#ifdef AURA_HAS_LIBMPV
#include <mpv/client.h>
#include <mpv/render_gl.h>
#endif

class MpvVrItem : public QQuickFramebufferObject {
    Q_OBJECT
    Q_PROPERTY(QString projectionMode READ projectionMode WRITE setProjectionMode NOTIFY renderParamsChanged)
    Q_PROPERTY(QString stereoMode READ stereoMode WRITE setStereoMode NOTIFY renderParamsChanged)
    Q_PROPERTY(bool swapEyes READ swapEyes WRITE setSwapEyes NOTIFY renderParamsChanged)
    Q_PROPERTY(double fov READ fov WRITE setFov NOTIFY renderParamsChanged)
    Q_PROPERTY(double yaw READ yaw WRITE setYaw NOTIFY renderParamsChanged)
    Q_PROPERTY(double pitch READ pitch WRITE setPitch NOTIFY renderParamsChanged)
    Q_PROPERTY(bool playing READ isPlaying NOTIFY playbackStateChanged)
    Q_PROPERTY(qint64 positionMs READ positionMs NOTIFY positionChanged)
    Q_PROPERTY(qint64 durationMs READ durationMs NOTIFY durationChanged)
    Q_PROPERTY(double volume READ volume WRITE setVolume NOTIFY volumeChanged)
    Q_PROPERTY(double speed READ speed WRITE setSpeed NOTIFY speedChanged)
    Q_PROPERTY(bool libmpvEnabled READ isLibmpvEnabled CONSTANT)

public:
    explicit MpvVrItem(QQuickItem* parent = nullptr);
    ~MpvVrItem() override;

    Renderer* createRenderer() const override;

    QString projectionMode() const { return m_projectionMode; }
    QString stereoMode() const { return m_stereoMode; }
    bool swapEyes() const { return m_swapEyes; }
    double fov() const { return m_fov; }
    double yaw() const { return m_yaw; }
    double pitch() const { return m_pitch; }
    bool isPlaying() const { return m_playing; }
    qint64 positionMs() const { return m_positionMs; }
    qint64 durationMs() const { return m_durationMs; }
    double volume() const { return m_volume; }
    double speed() const { return m_speed; }
    bool isLibmpvEnabled() const;

    void setProjectionMode(const QString& m);
    void setStereoMode(const QString& m);
    void setSwapEyes(bool v);
    void setFov(double v);
    void setYaw(double v);
    void setPitch(double v);
    void setVolume(double v);
    void setSpeed(double v);

    Q_INVOKABLE void load(const QUrl& url);
    Q_INVOKABLE void loadRaw(const QString& pathOrUrl);
    Q_INVOKABLE void loadWithHeaders(const QString& url,
                                     const QString& referer,
                                     const QString& cookie,
                                     const QString& userAgent);
    Q_INVOKABLE void play();
    Q_INVOKABLE void pause();
    Q_INVOKABLE void togglePlayPause();
    Q_INVOKABLE void seekMs(qint64 ms);
    Q_INVOKABLE void stop();

#ifdef AURA_HAS_LIBMPV
    mpv_handle* mpvHandle() const { return m_mpv; }
    mpv_render_context* mpvRenderContext() const { return m_mpvGl; }
    void initMpvGlIfNeeded();
    void pollMpvEvents();
#endif

signals:
    void renderParamsChanged();
    void playbackStateChanged();
    void positionChanged();
    void durationChanged();
    void volumeChanged();
    void speedChanged();
    void frameReady();
    void playbackError(const QString& message);
    void browserFallbackRequested(const QString& url, const QString& reason);

private:
#ifdef AURA_HAS_LIBMPV
    static void onMpvUpdate(void* ctx);
    static void onMpvWakeup(void* ctx);
    mpv_handle* m_mpv = nullptr;
    mpv_render_context* m_mpvGl = nullptr;
    bool m_mpvGlInitAttempted = false;
#endif

    QString m_projectionMode = QStringLiteral("2D");
    QString m_stereoMode = QStringLiteral("MONO");
    bool m_swapEyes = false;
    double m_fov = 90.0;
    double m_yaw = 0.0;
    double m_pitch = 0.0;
    bool m_playing = false;
    qint64 m_positionMs = 0;
    qint64 m_durationMs = 0;
    double m_volume = 0.85;
    double m_speed = 1.0;
    QString m_lastLoadedUrl;
    bool m_lastLoadFromBrowser = false;
    bool m_fallbackFiredForCurrent = false;
};
