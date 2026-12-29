#pragma once

#include <QHash>
#include <QNetworkAccessManager>
#include <QObject>
#include <QSet>
#include <QString>

class SubtitleTranslator : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool enabled READ isEnabled WRITE setEnabled NOTIFY configChanged)
    Q_PROPERTY(QString targetLang READ targetLang WRITE setTargetLang NOTIFY configChanged)
    Q_PROPERTY(QString displayMode READ displayMode WRITE setDisplayMode NOTIFY configChanged)
    Q_PROPERTY(QString currentTranslation READ currentTranslation NOTIFY translationChanged)
    Q_PROPERTY(int cacheSize READ cacheSize NOTIFY translationChanged)

public:
    explicit SubtitleTranslator(QObject* parent = nullptr);

    bool isEnabled() const { return m_enabled; }
    QString targetLang() const { return m_targetLang; }
    QString displayMode() const { return m_displayMode; }
    QString currentTranslation() const { return m_currentTranslation; }
    int cacheSize() const { return m_cache.size(); }

    void setEnabled(bool v);
    void setTargetLang(const QString& lang);
    void setDisplayMode(const QString& mode);

    Q_INVOKABLE void translateText(const QString& text);
    Q_INVOKABLE void clear();

signals:
    void configChanged();
    void translationChanged();

private:
    QString cacheKey(const QString& text) const;
    void setCurrentTranslation(const QString& t);

    QNetworkAccessManager m_nam;
    bool m_enabled = true;
    QString m_targetLang = QStringLiteral("zh-CN");
    QString m_displayMode = QStringLiteral("bilingual"); // bilingual | translated | original
    QString m_activeSource;
    QString m_currentTranslation;
    QHash<QString, QString> m_cache;
    QSet<QString> m_inflight;
};
