#include "PlayerController.h"

#include <QClipboard>
#include <QCoreApplication>
#include <QDir>
#include <QFileInfo>
#include <QGuiApplication>
#include <QSettings>
#include <QVariantMap>
#include <algorithm>

namespace {
constexpr int kMaxRecentItems = 8;

QSettings makeSettings() {
    const QString appDir = QCoreApplication::applicationDirPath();
    if (QFileInfo::exists(appDir + QStringLiteral("/portable.flag"))) {
        QDir().mkpath(appDir + QStringLiteral("/data"));
        return QSettings(appDir + QStringLiteral("/data/settings.ini"), QSettings::IniFormat);
    }
    return QSettings();
}
}

PlayerController::PlayerController(QObject* parent) : QObject(parent) {
    loadRecent();
    loadSubtitleStyle();
}

void PlayerController::setAlwaysOnTop(bool v) {
    if (m_alwaysOnTop == v) return;
    m_alwaysOnTop = v;
    emit alwaysOnTopChanged();
}

void PlayerController::setProjectionMode(const QString& mode) {
    if (m_projectionMode == mode) return;
    m_projectionMode = mode;
    emit vrStateChanged();
}

void PlayerController::setStereoMode(const QString& mode) {
    if (m_stereoMode == mode) return;
    m_stereoMode = mode;
    emit vrStateChanged();
}

void PlayerController::setSwapEyes(bool v) {
    if (m_swapEyes == v) return;
    m_swapEyes = v;
    emit vrStateChanged();
}

void PlayerController::setFov(double v) {
    const double clamped = std::clamp(v, 45.0, 140.0);
    if (qFuzzyCompare(m_fov, clamped)) return;
    m_fov = clamped;
    emit vrStateChanged();
}

void PlayerController::setYaw(double v) {
    if (qFuzzyCompare(m_yaw, v)) return;
    m_yaw = v;
    emit vrStateChanged();
}

void PlayerController::setPitch(double v) {
    const double clamped = std::clamp(v, -85.0, 85.0);
    if (qFuzzyCompare(m_pitch, clamped)) return;
    m_pitch = clamped;
    emit vrStateChanged();
}

void PlayerController::setAiSubEnabled(bool v) {
    if (m_aiSubEnabled == v) return;
    m_aiSubEnabled = v;
    emit aiStateChanged();
    showToast(v ? QStringLiteral("AI 实时字幕已开启") : QStringLiteral("AI 实时字幕已关闭"));
}

void PlayerController::setAutoLangRoute(bool v) {
    if (m_autoLangRoute == v) return;
    m_autoLangRoute = v;
    emit aiStateChanged();
}

void PlayerController::setAsrPack(const QString& pack) {
    if (m_asrPack == pack) return;
    m_asrPack = pack;
    emit aiStateChanged();
}

void PlayerController::setRestoreEngine(const QString& engine) {
    if (m_restoreEngine == engine) return;
    m_restoreEngine = engine;
    emit aiStateChanged();
    showToast(QStringLiteral("画质修复：%1").arg(engine));
}

void PlayerController::setSubFontSize(int v) {
    const int c = std::clamp(v, 14, 38);
    if (m_subFontSize == c) return;
    m_subFontSize = c;
    saveSubtitleStyle();
    emit subtitleStyleChanged();
}

void PlayerController::setSubBottomMargin(int v) {
    const int c = std::clamp(v, 0, 220);
    if (m_subBottomMargin == c) return;
    m_subBottomMargin = c;
    saveSubtitleStyle();
    emit subtitleStyleChanged();
}

void PlayerController::setSubBgOpacity(double v) {
    const double c = std::clamp(v, 0.0, 0.95);
    if (qFuzzyCompare(m_subBgOpacity, c)) return;
    m_subBgOpacity = c;
    saveSubtitleStyle();
    emit subtitleStyleChanged();
}

void PlayerController::setSubTextColor(const QString& c) {
    if (m_subTextColor == c || c.isEmpty()) return;
    m_subTextColor = c;
    saveSubtitleStyle();
    emit subtitleStyleChanged();
}

void PlayerController::setSubTransColor(const QString& c) {
    if (m_subTransColor == c || c.isEmpty()) return;
    m_subTransColor = c;
    saveSubtitleStyle();
    emit subtitleStyleChanged();
}

void PlayerController::setSubBold(bool v) {
    if (m_subBold == v) return;
    m_subBold = v;
    saveSubtitleStyle();
    emit subtitleStyleChanged();
}

void PlayerController::setSubHidePunctuation(bool v) {
    if (m_subHidePunctuation == v) return;
    m_subHidePunctuation = v;
    saveSubtitleStyle();
    emit subtitleStyleChanged();
}

void PlayerController::loadSubtitleStyle() {
    QSettings s = makeSettings();
    m_subFontSize = std::clamp(s.value(QStringLiteral("sub/fontSize"), 20).toInt(), 14, 38);
    m_subBottomMargin = std::clamp(s.value(QStringLiteral("sub/bottomMargin"), 16).toInt(), 0, 220);
    m_subBgOpacity = std::clamp(s.value(QStringLiteral("sub/bgOpacity"), 0.76).toDouble(), 0.0, 0.95);
    m_subTextColor = s.value(QStringLiteral("sub/textColor"), QStringLiteral("#F6FAFF")).toString();
    m_subTransColor = s.value(QStringLiteral("sub/transColor"), QStringLiteral("#5CE1E6")).toString();
    m_subBold = s.value(QStringLiteral("sub/bold"), true).toBool();
    m_subHidePunctuation = s.value(QStringLiteral("sub/hidePunctuation"), true).toBool();
}

void PlayerController::saveSubtitleStyle() {
    QSettings s = makeSettings();
    s.setValue(QStringLiteral("sub/fontSize"), m_subFontSize);
    s.setValue(QStringLiteral("sub/bottomMargin"), m_subBottomMargin);
    s.setValue(QStringLiteral("sub/bgOpacity"), m_subBgOpacity);
    s.setValue(QStringLiteral("sub/textColor"), m_subTextColor);
    s.setValue(QStringLiteral("sub/transColor"), m_subTransColor);
    s.setValue(QStringLiteral("sub/bold"), m_subBold);
    s.setValue(QStringLiteral("sub/hidePunctuation"), m_subHidePunctuation);
}

void PlayerController::openLocalFile(const QUrl& url) {
    if (!url.isValid()) return;
    const QString localPath = url.isLocalFile() ? url.toLocalFile() : url.toString();
    const QFileInfo fi(localPath);
    const QString ext = fi.suffix().toLower();
    if (ext == QStringLiteral("torrent")) {
        showToast(QStringLiteral("已识别 .torrent（待接入 libtorrent 会话）"));
        return;
    }
    if (ext == QStringLiteral("srt") || ext == QStringLiteral("ass") || ext == QStringLiteral("vtt")) {
        showToast(QStringLiteral("已加载外挂字幕：%1").arg(fi.fileName()));
        return;
    }
    m_mediaSource = url;
    m_sourceTitle = fi.fileName().isEmpty() ? url.toString() : fi.fileName();
    autoDetectVrFromName(m_sourceTitle);
    pushRecent(m_sourceTitle, url.toString());
    emit sourceChanged();
    showToast(QStringLiteral("已打开：%1（%2 · %3）").arg(m_sourceTitle, m_projectionMode, m_stereoMode));
}

void PlayerController::openStreamOrLink(const QString& rawInput) {
    const QString trimmed = rawInput.trimmed();
    if (trimmed.isEmpty()) return;
    if (trimmed.startsWith(QStringLiteral("magnet:"), Qt::CaseInsensitive)) {
        showToast(QStringLiteral("已识别磁力链接（待接入 libtorrent4j/libtorrent 引擎）"));
        return;
    }
    if (trimmed.startsWith(QStringLiteral("ed2k://"), Qt::CaseInsensitive)) {
        showToast(QStringLiteral("已识别 ed2k 链接（待接入 :jed2k / libed2k 桥接）"));
        return;
    }
    const QUrl url = QUrl::fromUserInput(trimmed);
    if (!url.isValid()) {
        showToast(QStringLiteral("链接格式无效"));
        return;
    }
    m_mediaSource = url;
    m_sourceTitle = url.fileName().isEmpty() ? url.host() : url.fileName();
    autoDetectVrFromName(m_sourceTitle);
    pushRecent(m_sourceTitle, trimmed);
    emit sourceChanged();
    showToast(QStringLiteral("已打开流：%1（%2 · %3）").arg(m_sourceTitle, m_projectionMode, m_stereoMode));
}

void PlayerController::openFromClipboard() {
    if (auto* cb = QGuiApplication::clipboard()) {
        const QString text = cb->text().trimmed();
        if (!text.isEmpty()) {
            openStreamOrLink(text);
        } else {
            showToast(QStringLiteral("剪贴板为空"));
        }
    }
}

void PlayerController::handleDroppedUrls(const QList<QUrl>& urls) {
    for (const QUrl& u : urls) {
        if (u.isValid()) {
            openLocalFile(u);
            return;
        }
    }
}

void PlayerController::closeMedia() {
    m_mediaSource = QUrl();
    m_sourceTitle.clear();
    emit sourceChanged();
}

void PlayerController::recenterVr() {
    m_yaw = 0.0;
    m_pitch = 0.0;
    m_fov = 90.0;
    emit vrStateChanged();
    showToast(QStringLiteral("视角已归中"));
}

void PlayerController::panVr(double deltaYaw, double deltaPitch) {
    if (m_projectionMode == QStringLiteral("2D")) return;
    setYaw(m_yaw + deltaYaw);
    setPitch(m_pitch + deltaPitch);
}

void PlayerController::zoomFov(double delta) {
    setFov(m_fov + delta);
}

void PlayerController::autoDetectVrFromName(const QString& titleOrPath) {
    const QString s = titleOrPath.toLower();
    QString proj = QStringLiteral("2D");
    QString stereo = QStringLiteral("MONO");

    const bool hasSbs = s.contains(QLatin1String("sbs")) || s.contains(QLatin1String("hsbs"))
        || s.contains(QLatin1String("fsbs")) || s.contains(QStringLiteral("左右"))
        || s.contains(QLatin1String("_lr")) || s.contains(QLatin1String("-lr"))
        || s.contains(QLatin1String(".lr.")) || s.contains(QLatin1String(" lr "));
    const bool hasTab = s.contains(QLatin1String("tab")) || s.contains(QLatin1String("htab"))
        || s.contains(QLatin1String("ftab")) || s.contains(QStringLiteral("上下"))
        || s.contains(QLatin1String("_tb")) || s.contains(QLatin1String("-tb"))
        || s.contains(QLatin1String("_ou")) || s.contains(QLatin1String("-ou"));

    if (hasSbs) stereo = QStringLiteral("SBS");
    else if (hasTab) stereo = QStringLiteral("TAB");

    if (s.contains(QLatin1String("eac"))) {
        proj = QStringLiteral("EAC");
    } else if (s.contains(QLatin1String("fisheye")) || s.contains(QStringLiteral("鱼眼"))
               || s.contains(QLatin1String("mkx200"))) {
        proj = QStringLiteral("Fisheye");
    } else if (s.contains(QLatin1String("vr360")) || s.contains(QLatin1String("360°"))
               || s.contains(QLatin1String("360")) || s.contains(QLatin1String("equirect"))) {
        proj = QStringLiteral("VR360");
    } else if (s.contains(QLatin1String("vr180")) || s.contains(QLatin1String("180°"))
               || s.contains(QLatin1String("180")) || hasSbs || hasTab) {
        proj = QStringLiteral("VR180");
        if (stereo == QLatin1String("MONO") && s.contains(QLatin1String("3d"))) {
            stereo = QStringLiteral("SBS");
        }
    }

    const bool changed = (m_projectionMode != proj) || (m_stereoMode != stereo);
    m_projectionMode = proj;
    m_stereoMode = stereo;
    m_yaw = 0.0;
    m_pitch = 0.0;
    m_fov = (proj == QLatin1String("2D")) ? 90.0 : 100.0;
    if (changed) emit vrStateChanged();
}

void PlayerController::showToast(const QString& message) {
    m_statusToast = message;
    emit statusToastChanged();
}

void PlayerController::clearRecent() {
    m_recentItems.clear();
    QSettings s = makeSettings();
    s.remove(QStringLiteral("recent"));
    emit recentItemsChanged();
}

QString PlayerController::formatMs(qint64 ms) const {
    if (ms < 0) ms = 0;
    const qint64 totalSec = ms / 1000;
    const qint64 h = totalSec / 3600;
    const qint64 m = (totalSec % 3600) / 60;
    const qint64 sec = totalSec % 60;
    if (h > 0) {
        return QStringLiteral("%1:%2:%3")
            .arg(h)
            .arg(m, 2, 10, QLatin1Char('0'))
            .arg(sec, 2, 10, QLatin1Char('0'));
    }
    return QStringLiteral("%1:%2")
        .arg(m, 2, 10, QLatin1Char('0'))
        .arg(sec, 2, 10, QLatin1Char('0'));
}

void PlayerController::loadRecent() {
    QSettings s = makeSettings();
    const int n = s.beginReadArray(QStringLiteral("recent"));
    m_recentItems.clear();
    for (int i = 0; i < n; ++i) {
        s.setArrayIndex(i);
        QVariantMap item;
        item[QStringLiteral("title")] = s.value(QStringLiteral("title")).toString();
        item[QStringLiteral("source")] = s.value(QStringLiteral("source")).toString();
        if (!item[QStringLiteral("source")].toString().isEmpty()) {
            m_recentItems.append(item);
        }
    }
    s.endArray();
}

void PlayerController::pushRecent(const QString& title, const QString& source) {
    m_recentItems.erase(
        std::remove_if(m_recentItems.begin(), m_recentItems.end(), [&](const QVariant& v) {
            return v.toMap().value(QStringLiteral("source")).toString() == source;
        }),
        m_recentItems.end()
    );
    QVariantMap entry;
    entry[QStringLiteral("title")] = title;
    entry[QStringLiteral("source")] = source;
    m_recentItems.prepend(entry);
    while (m_recentItems.size() > kMaxRecentItems) {
        m_recentItems.removeLast();
    }

    QSettings s = makeSettings();
    s.beginWriteArray(QStringLiteral("recent"));
    for (int i = 0; i < m_recentItems.size(); ++i) {
        s.setArrayIndex(i);
        const auto m = m_recentItems[i].toMap();
        s.setValue(QStringLiteral("title"), m.value(QStringLiteral("title")));
        s.setValue(QStringLiteral("source"), m.value(QStringLiteral("source")));
    }
    s.endArray();
    emit recentItemsChanged();
}
