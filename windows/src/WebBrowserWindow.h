#pragma once

#include <QObject>
#include <QString>
#include <QStringList>
#include <QUrl>

class QLabel;
class QLineEdit;
class QPushButton;
class QWidget;

class WebBrowserWindow : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool available READ isAvailable CONSTANT)
    Q_PROPERTY(int sniffedCount READ sniffedCount NOTIFY sniffedChanged)

public:
    explicit WebBrowserWindow(QObject* parent = nullptr);
    ~WebBrowserWindow() override;

    bool isAvailable() const;
    int sniffedCount() const { return m_sniffedUrls.size(); }

    Q_INVOKABLE void openUrl(const QString& rawUrl);
    Q_INVOKABLE void showWindow();
    Q_INVOKABLE void closeAndSilence();

signals:
    void sniffedChanged();
    void playStreamRequested(const QString& streamUrl,
                             const QString& pageUrl,
                             const QString& cookie,
                             const QString& userAgent,
                             const QString& title);

private:
    void ensureWindow();
    void initWebView2();
    void navigateTo(const QString& url);
    void resizeWebView();
    void addSniffedUrl(const QString& url);
    void requestPlayWithCookies(const QString& streamUrl);
    void updateSniffedButton();

    QWidget* m_window = nullptr;
    QWidget* m_hostWidget = nullptr;
    QLineEdit* m_urlEdit = nullptr;
    QPushButton* m_playBtn = nullptr;
    QLabel* m_statusLabel = nullptr;

    QString m_pendingUrl;
    QString m_currentPageUrl;
    QString m_currentTitle;
    QString m_userAgent = QStringLiteral(
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
        "(KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
    QStringList m_sniffedUrls;
    bool m_wvInitStarted = false;
    bool m_wvReady = false;

#ifdef AURA_HAS_WEBVIEW2
    void* m_loaderModule = nullptr;
    void* m_env = nullptr;         // ICoreWebView2Environment*
    void* m_controller = nullptr;  // ICoreWebView2Controller*
    void* m_webview = nullptr;     // ICoreWebView2*
#endif
};
