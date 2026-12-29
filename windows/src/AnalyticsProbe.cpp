#include "AnalyticsProbe.h"

#include <QCoreApplication>
#include <QDebug>
#include <QDir>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkReply>
#include <QNetworkRequest>
#include <QSettings>
#include <QUrl>
#include <QUrlQuery>
#include <QUuid>

namespace {
QSettings makeProbeSettings() {
    const QString appDir = QCoreApplication::applicationDirPath();
    if (QFileInfo::exists(appDir + QStringLiteral("/portable.flag"))) {
        QDir().mkpath(appDir + QStringLiteral("/data"));
        return QSettings(appDir + QStringLiteral("/data/settings.ini"), QSettings::IniFormat);
    }
    return QSettings();
}
} // namespace

AnalyticsProbe::AnalyticsProbe(QObject* parent) : QObject(parent) {
    loadConfig();
}

QString AnalyticsProbe::statusText() const {
    if (!m_enabled) return QStringLiteral("已关闭匿名统计");
    if (!isConfigured()) return QStringLiteral("待配置 Measurement ID / API Secret");
    return QStringLiteral("GA4 已就绪 (%1)").arg(m_measurementId);
}

void AnalyticsProbe::loadConfig() {
    QSettings s = makeProbeSettings();
    m_enabled = s.value(QStringLiteral("analytics/enabled"), true).toBool();
    m_clientId = s.value(QStringLiteral("analytics/clientId")).toString();
    if (m_clientId.isEmpty()) {
        m_clientId = QUuid::createUuid().toString(QUuid::WithoutBraces);
        s.setValue(QStringLiteral("analytics/clientId"), m_clientId);
    }

    m_measurementId = s.value(QStringLiteral("analytics/measurementId")).toString().trimmed();
    m_apiSecret = s.value(QStringLiteral("analytics/apiSecret")).toString().trimmed();

#ifdef AURA_GA4_MEASUREMENT_ID
    if (m_measurementId.isEmpty()) {
        m_measurementId = QStringLiteral(AURA_GA4_MEASUREMENT_ID);
    }
#endif
#ifdef AURA_GA4_API_SECRET
    if (m_apiSecret.isEmpty()) {
        m_apiSecret = QStringLiteral(AURA_GA4_API_SECRET);
    }
#endif
}

void AnalyticsProbe::saveConfig() {
    QSettings s = makeProbeSettings();
    s.setValue(QStringLiteral("analytics/enabled"), m_enabled);
    s.setValue(QStringLiteral("analytics/measurementId"), m_measurementId);
    s.setValue(QStringLiteral("analytics/apiSecret"), m_apiSecret);
}

void AnalyticsProbe::setEnabled(bool v) {
    if (m_enabled == v) return;
    m_enabled = v;
    saveConfig();
    emit configChanged();
}

void AnalyticsProbe::setMeasurementId(const QString& id) {
    const QString cleaned = id.trimmed();
    if (m_measurementId == cleaned) return;
    m_measurementId = cleaned;
    saveConfig();
    emit configChanged();
}

void AnalyticsProbe::setApiSecret(const QString& secret) {
    const QString cleaned = secret.trimmed();
    if (m_apiSecret == cleaned) return;
    m_apiSecret = cleaned;
    saveConfig();
    emit configChanged();
}

void AnalyticsProbe::logEvent(const QString& name, const QVariantMap& params) {
    if (!m_enabled || !isConfigured() || name.trimmed().isEmpty()) return;

    QJsonObject pObj = QJsonObject::fromVariantMap(params);
    pObj.insert(QStringLiteral("platform"), QStringLiteral("windows"));
    pObj.insert(QStringLiteral("app_version"), QStringLiteral("0.2.0"));

    QJsonArray events;
    events.append(QJsonObject{
        {QStringLiteral("name"), name.trimmed()},
        {QStringLiteral("params"), pObj},
    });

    QJsonObject body{
        {QStringLiteral("client_id"), m_clientId},
        {QStringLiteral("events"), events},
    };

    QUrl url(QStringLiteral("https://www.google-analytics.com/mp/collect"));
    QUrlQuery q;
    q.addQueryItem(QStringLiteral("measurement_id"), m_measurementId);
    q.addQueryItem(QStringLiteral("api_secret"), m_apiSecret);
    url.setQuery(q);

    QNetworkRequest req(url);
    req.setAttribute(QNetworkRequest::Http2AllowedAttribute, false);
    req.setHeader(QNetworkRequest::ContentTypeHeader, QStringLiteral("application/json"));
    req.setTransferTimeout(5000);

    QNetworkReply* reply = m_nam.post(req, QJsonDocument(body).toJson(QJsonDocument::Compact));
    connect(reply, &QNetworkReply::finished, this, [reply, name]() {
        if (reply->error() != QNetworkReply::NoError) {
            qDebug() << "GA4 event failed:" << name << reply->errorString();
        }
        reply->deleteLater();
    });
}
