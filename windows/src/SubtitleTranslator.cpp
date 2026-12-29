#include "SubtitleTranslator.h"

#include <QJsonArray>
#include <QJsonDocument>
#include <QNetworkReply>
#include <QNetworkRequest>
#include <QUrl>
#include <QUrlQuery>

SubtitleTranslator::SubtitleTranslator(QObject* parent) : QObject(parent) {}

void SubtitleTranslator::setEnabled(bool v) {
    if (m_enabled == v) return;
    m_enabled = v;
    emit configChanged();
    if (!v) {
        setCurrentTranslation(QString());
    } else if (!m_activeSource.isEmpty()) {
        translateText(m_activeSource);
    }
}

void SubtitleTranslator::setTargetLang(const QString& lang) {
    if (m_targetLang == lang || lang.isEmpty()) return;
    m_targetLang = lang;
    emit configChanged();
    if (m_enabled && !m_activeSource.isEmpty()) {
        translateText(m_activeSource);
    }
}

void SubtitleTranslator::setDisplayMode(const QString& mode) {
    if (m_displayMode == mode) return;
    m_displayMode = mode;
    emit configChanged();
}

void SubtitleTranslator::clear() {
    m_activeSource.clear();
    setCurrentTranslation(QString());
}

QString SubtitleTranslator::cacheKey(const QString& text) const {
    return m_targetLang + QLatin1Char('|') + text;
}

void SubtitleTranslator::setCurrentTranslation(const QString& t) {
    if (m_currentTranslation == t) return;
    m_currentTranslation = t;
    emit translationChanged();
}

void SubtitleTranslator::translateText(const QString& text) {
    const QString cleaned = text.trimmed();
    m_activeSource = cleaned;
    if (!m_enabled || cleaned.isEmpty()) {
        setCurrentTranslation(QString());
        return;
    }

    const QString key = cacheKey(cleaned);
    auto it = m_cache.constFind(key);
    if (it != m_cache.constEnd()) {
        setCurrentTranslation(it.value());
        return;
    }

    // Clear stale line while fetching a new one
    setCurrentTranslation(QString());
    if (m_inflight.contains(key)) return;
    m_inflight.insert(key);

    QUrl url(QStringLiteral("https://translate.googleapis.com/translate_a/single"));
    QUrlQuery q;
    q.addQueryItem(QStringLiteral("client"), QStringLiteral("gtx"));
    q.addQueryItem(QStringLiteral("sl"), QStringLiteral("auto"));
    q.addQueryItem(QStringLiteral("tl"), m_targetLang);
    q.addQueryItem(QStringLiteral("dt"), QStringLiteral("t"));
    q.addQueryItem(QStringLiteral("q"), cleaned);
    url.setQuery(q);

    QNetworkRequest req(url);
    req.setTransferTimeout(6000);
    req.setRawHeader("User-Agent", "Mozilla/5.0 AuraLensWindows");

    QNetworkReply* reply = m_nam.get(req);
    connect(reply, &QNetworkReply::finished, this, [this, reply, key, cleaned]() {
        m_inflight.remove(key);
        const QByteArray body = reply->readAll();
        const bool ok = (reply->error() == QNetworkReply::NoError);
        reply->deleteLater();
        if (!ok || body.isEmpty()) return;

        const QJsonDocument doc = QJsonDocument::fromJson(body);
        if (!doc.isArray()) return;
        const QJsonArray outer = doc.array();
        if (outer.isEmpty() || !outer[0].isArray()) return;
        QString translated;
        for (const QJsonValue& seg : outer[0].toArray()) {
            if (seg.isArray() && !seg.toArray().isEmpty()) {
                translated.append(seg.toArray()[0].toString());
            }
        }
        translated = translated.trimmed();
        if (translated.isEmpty()) return;

        if (m_cache.size() > 2000) m_cache.clear();
        m_cache.insert(key, translated);
        if (m_activeSource == cleaned && m_enabled) {
            setCurrentTranslation(translated);
        }
    });
}
