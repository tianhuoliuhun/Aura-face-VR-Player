#pragma once

#include <QHash>
#include <QNetworkAccessManager>
#include <QObject>
#include <QSet>
#include <QString>
#include <functional>

class SubtitleTranslator : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool enabled READ isEnabled WRITE setEnabled NOTIFY configChanged)
    Q_PROPERTY(QString engine READ engine WRITE setEngine NOTIFY configChanged)
    Q_PROPERTY(QString targetLang READ targetLang WRITE setTargetLang NOTIFY configChanged)
    Q_PROPERTY(QString displayMode READ displayMode WRITE setDisplayMode NOTIFY configChanged)
    Q_PROPERTY(QString customBaseUrl READ customBaseUrl WRITE setCustomBaseUrl NOTIFY configChanged)
    Q_PROPERTY(QString customApiKey READ customApiKey WRITE setCustomApiKey NOTIFY configChanged)
    Q_PROPERTY(QString customModel READ customModel WRITE setCustomModel NOTIFY configChanged)
    Q_PROPERTY(QString currentTranslation READ currentTranslation NOTIFY translationChanged)
    Q_PROPERTY(QString statusText READ statusText NOTIFY statusChanged)
    Q_PROPERTY(int cacheSize READ cacheSize NOTIFY translationChanged)

public:
    explicit SubtitleTranslator(QObject* parent = nullptr);

    bool isEnabled() const { return m_enabled; }
    QString engine() const { return m_engine; }
    QString targetLang() const { return m_targetLang; }
    QString displayMode() const { return m_displayMode; }
    QString customBaseUrl() const { return m_customBaseUrl; }
    QString customApiKey() const { return m_customApiKey; }
    QString customModel() const { return m_customModel; }
    QString currentTranslation() const { return m_currentTranslation; }
    QString statusText() const { return m_statusText; }
    int cacheSize() const { return m_cache.size(); }

    void setEnabled(bool v);
    void setEngine(const QString& e);
    void setTargetLang(const QString& lang);
    void setDisplayMode(const QString& mode);
    void setCustomBaseUrl(const QString& url);
    void setCustomApiKey(const QString& key);
    void setCustomModel(const QString& model);

    Q_INVOKABLE void translateText(const QString& text);
    Q_INVOKABLE void prefetchBatch(const QStringList& texts);
    Q_INVOKABLE void clear();

signals:
    void configChanged();
    void translationChanged();
    void statusChanged();

private:
    QString cacheKey(const QString& text) const;
    void setCurrentTranslation(const QString& t);
    void setStatus(const QString& s);
    void dispatchRequest(const QString& key, const QString& cleaned);
    void requestOpenAiCompat(const QString& endpoint, const QString& apiKey, const QString& model,
                             const QString& key, const QString& cleaned);
    void requestGoogle(const QString& key, const QString& cleaned);
    void requestMyMemory(const QString& key, const QString& cleaned);
    void requestBing(const QString& key, const QString& cleaned);
    void ensureBingToken(std::function<void()> onReady);
    void finishTranslation(const QString& key, const QString& cleaned, const QString& translated);

    QNetworkAccessManager m_nam;
    bool m_enabled = true;
    QString m_engine = QStringLiteral("bilibili"); // bilibili | bing | google | mymemory | openai
    QString m_targetLang = QStringLiteral("zh-CN");
    QString m_displayMode = QStringLiteral("bilingual"); // bilingual | translated | original
    QString m_customBaseUrl = QStringLiteral("https://api.deepseek.com/v1");
    QString m_customApiKey;
    QString m_customModel = QStringLiteral("deepseek-chat");
    QString m_activeSource;
    QString m_currentTranslation;
    QString m_statusText = QStringLiteral("就绪（B站节点）");
    QHash<QString, QString> m_cache;
    QSet<QString> m_inflight;
    QString m_bingToken;
    QString m_bingKey;
    QString m_bingIg;
    QString m_bingIid;
    bool m_bingFetching = false;
    QList<std::function<void()>> m_bingWaiters;
};
