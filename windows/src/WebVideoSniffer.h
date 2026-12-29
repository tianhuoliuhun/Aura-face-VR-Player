#pragma once

#include <QNetworkAccessManager>
#include <QNetworkReply>
#include <QObject>
#include <QString>
#include <QVariantList>

class WebVideoSniffer : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool busy READ isBusy NOTIFY stateChanged)
    Q_PROPERTY(QString statusText READ statusText NOTIFY stateChanged)
    Q_PROPERTY(QString pageTitle READ pageTitle NOTIFY stateChanged)
    Q_PROPERTY(QVariantList candidates READ candidates NOTIFY candidatesChanged)

public:
    explicit WebVideoSniffer(QObject* parent = nullptr);

    bool isBusy() const { return m_busy; }
    QString statusText() const { return m_statusText; }
    QString pageTitle() const { return m_pageTitle; }
    QVariantList candidates() const { return m_candidates; }

    Q_INVOKABLE void sniffUrl(const QString& rawUrl);
    Q_INVOKABLE void clear();

signals:
    void stateChanged();
    void candidatesChanged();

private:
    void addCandidate(const QString& title, const QString& url, const QString& kind, QSet<QString>& seen);
    void tryYtDlp(const QString& pageUrl, const QString& fallbackTitle);

    QNetworkAccessManager m_nam;
    QNetworkReply* m_reply = nullptr;
    bool m_busy = false;
    QString m_statusText = QStringLiteral("输入网页地址并点击「嗅探视频」");
    QString m_pageTitle;
    QVariantList m_candidates;
};
