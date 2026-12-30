#pragma once

#include <QObject>
#include <QString>
#include <QStringList>
#include <QUrl>
#include <QVariantList>

class PlayerController : public QObject {
    Q_OBJECT
    Q_PROPERTY(QString sourceTitle READ sourceTitle NOTIFY sourceChanged)
    Q_PROPERTY(QUrl mediaSource READ mediaSource NOTIFY sourceChanged)
    Q_PROPERTY(bool hasMedia READ hasMedia NOTIFY sourceChanged)
    Q_PROPERTY(bool alwaysOnTop READ alwaysOnTop WRITE setAlwaysOnTop NOTIFY alwaysOnTopChanged)

    // VR projection state (ready to bind directly to GLSL/Vulkan shaders)
    Q_PROPERTY(QString projectionMode READ projectionMode WRITE setProjectionMode NOTIFY vrStateChanged)
    Q_PROPERTY(QString stereoMode READ stereoMode WRITE setStereoMode NOTIFY vrStateChanged)
    Q_PROPERTY(bool swapEyes READ swapEyes WRITE setSwapEyes NOTIFY vrStateChanged)
    Q_PROPERTY(double fov READ fov WRITE setFov NOTIFY vrStateChanged)
    Q_PROPERTY(double yaw READ yaw WRITE setYaw NOTIFY vrStateChanged)
    Q_PROPERTY(double pitch READ pitch WRITE setPitch NOTIFY vrStateChanged)

    // AI subtitle & deblocking state (ready to bind to TinyASR/tinylid & NCNN/Lada core)
    Q_PROPERTY(bool aiSubEnabled READ aiSubEnabled WRITE setAiSubEnabled NOTIFY aiStateChanged)
    Q_PROPERTY(bool autoLangRoute READ autoLangRoute WRITE setAutoLangRoute NOTIFY aiStateChanged)
    Q_PROPERTY(QString asrPack READ asrPack WRITE setAsrPack NOTIFY aiStateChanged)
    Q_PROPERTY(QString restoreEngine READ restoreEngine WRITE setRestoreEngine NOTIFY aiStateChanged)
    Q_PROPERTY(int subFontSize READ subFontSize WRITE setSubFontSize NOTIFY subtitleStyleChanged)
    Q_PROPERTY(int subBottomMargin READ subBottomMargin WRITE setSubBottomMargin NOTIFY subtitleStyleChanged)
    Q_PROPERTY(double subBgOpacity READ subBgOpacity WRITE setSubBgOpacity NOTIFY subtitleStyleChanged)
    Q_PROPERTY(QString subTextColor READ subTextColor WRITE setSubTextColor NOTIFY subtitleStyleChanged)
    Q_PROPERTY(QString subTransColor READ subTransColor WRITE setSubTransColor NOTIFY subtitleStyleChanged)
    Q_PROPERTY(bool subBold READ subBold WRITE setSubBold NOTIFY subtitleStyleChanged)
    Q_PROPERTY(bool subHidePunctuation READ subHidePunctuation WRITE setSubHidePunctuation NOTIFY subtitleStyleChanged)
    Q_PROPERTY(QString statusToast READ statusToast NOTIFY statusToastChanged)
    Q_PROPERTY(QVariantList recentItems READ recentItems NOTIFY recentItemsChanged)

public:
    explicit PlayerController(QObject* parent = nullptr);

    QString sourceTitle() const { return m_sourceTitle; }
    QUrl mediaSource() const { return m_mediaSource; }
    bool hasMedia() const { return m_mediaSource.isValid() && !m_mediaSource.isEmpty(); }
    bool alwaysOnTop() const { return m_alwaysOnTop; }

    QString projectionMode() const { return m_projectionMode; }
    QString stereoMode() const { return m_stereoMode; }
    bool swapEyes() const { return m_swapEyes; }
    double fov() const { return m_fov; }
    double yaw() const { return m_yaw; }
    double pitch() const { return m_pitch; }

    bool aiSubEnabled() const { return m_aiSubEnabled; }
    bool autoLangRoute() const { return m_autoLangRoute; }
    QString asrPack() const { return m_asrPack; }
    QString restoreEngine() const { return m_restoreEngine; }
    int subFontSize() const { return m_subFontSize; }
    int subBottomMargin() const { return m_subBottomMargin; }
    double subBgOpacity() const { return m_subBgOpacity; }
    QString subTextColor() const { return m_subTextColor; }
    QString subTransColor() const { return m_subTransColor; }
    bool subBold() const { return m_subBold; }
    bool subHidePunctuation() const { return m_subHidePunctuation; }
    QString statusToast() const { return m_statusToast; }
    QVariantList recentItems() const { return m_recentItems; }

    void setAlwaysOnTop(bool v);
    void setProjectionMode(const QString& mode);
    void setStereoMode(const QString& mode);
    void setSwapEyes(bool v);
    void setFov(double v);
    void setYaw(double v);
    void setPitch(double v);
    void setAiSubEnabled(bool v);
    void setAutoLangRoute(bool v);
    void setAsrPack(const QString& pack);
    void setRestoreEngine(const QString& engine);
    void setSubFontSize(int v);
    void setSubBottomMargin(int v);
    void setSubBgOpacity(double v);
    void setSubTextColor(const QString& c);
    void setSubTransColor(const QString& c);
    void setSubBold(bool v);
    void setSubHidePunctuation(bool v);

    Q_INVOKABLE void openLocalFile(const QUrl& url);
    Q_INVOKABLE void openStreamOrLink(const QString& rawInput);
    Q_INVOKABLE void openFromClipboard();
    Q_INVOKABLE void handleDroppedUrls(const QList<QUrl>& urls);
    Q_INVOKABLE void closeMedia();
    Q_INVOKABLE void recenterVr();
    Q_INVOKABLE void panVr(double deltaYaw, double deltaPitch);
    Q_INVOKABLE void zoomFov(double delta);
    Q_INVOKABLE void autoDetectVrFromName(const QString& titleOrPath);
    Q_INVOKABLE void showToast(const QString& message);
    Q_INVOKABLE void clearRecent();
    Q_INVOKABLE QString formatMs(qint64 ms) const;

signals:
    void sourceChanged();
    void alwaysOnTopChanged();
    void vrStateChanged();
    void aiStateChanged();
    void subtitleStyleChanged();
    void statusToastChanged();
    void recentItemsChanged();

private:
    void loadRecent();
    void pushRecent(const QString& title, const QString& source);
    void loadSubtitleStyle();
    void saveSubtitleStyle();

    QString m_sourceTitle;
    QUrl m_mediaSource;
    bool m_alwaysOnTop = false;

    QString m_projectionMode = QStringLiteral("2D");
    QString m_stereoMode = QStringLiteral("MONO");
    bool m_swapEyes = false;
    double m_fov = 90.0;
    double m_yaw = 0.0;
    double m_pitch = 0.0;

    bool m_aiSubEnabled = true;
    bool m_autoLangRoute = true;
    QString m_asrPack = QStringLiteral("zh");
    QString m_restoreEngine = QStringLiteral("Off");
    int m_subFontSize = 20;
    int m_subBottomMargin = 16;
    double m_subBgOpacity = 0.76;
    QString m_subTextColor = QStringLiteral("#F6FAFF");
    QString m_subTransColor = QStringLiteral("#5CE1E6");
    bool m_subBold = true;
    bool m_subHidePunctuation = true;
    QString m_statusToast;
    QVariantList m_recentItems;
};
