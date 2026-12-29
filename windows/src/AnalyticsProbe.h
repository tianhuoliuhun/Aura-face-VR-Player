#pragma once

#include <QNetworkAccessManager>
#include <QObject>
#include <QString>
#include <QVariantMap>

class AnalyticsProbe : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool enabled READ isEnabled WRITE setEnabled NOTIFY configChanged)
    Q_PROPERTY(bool configured READ isConfigured NOTIFY configChanged)
    Q_PROPERTY(QString measurementId READ measurementId WRITE setMeasurementId NOTIFY configChanged)
    Q_PROPERTY(QString statusText READ statusText NOTIFY configChanged)

public:
    explicit AnalyticsProbe(QObject* parent = nullptr);

    bool isEnabled() const { return m_enabled; }
    bool isConfigured() const { return !m_measurementId.isEmpty() && !m_apiSecret.isEmpty(); }
    QString measurementId() const { return m_measurementId; }
    QString statusText() const;

    void setEnabled(bool v);
    void setMeasurementId(const QString& id);
    Q_INVOKABLE void setApiSecret(const QString& secret);
    Q_INVOKABLE void logEvent(const QString& name, const QVariantMap& params = {});

signals:
    void configChanged();

private:
    void loadConfig();
    void saveConfig();

    QNetworkAccessManager m_nam;
    bool m_enabled = true;
    QString m_clientId;
    QString m_measurementId;
    QString m_apiSecret;
};
