#include "WebBrowserWindow.h"

#include <QCoreApplication>
#include <QDebug>
#include <QDesktopServices>
#include <QDir>
#include <QEvent>
#include <QFileInfo>
#include <QHBoxLayout>
#include <QLabel>
#include <QLineEdit>
#include <QMetaObject>
#include <QPushButton>
#include <QStandardPaths>
#include <QUrl>
#include <QVBoxLayout>
#include <QWidget>
#include <atomic>
#include <functional>

#ifdef AURA_HAS_WEBVIEW2
#include <windows.h>
#include <unknwn.h>
#include "WebView2.h"

namespace {

using CreateEnvFn = HRESULT(STDAPICALLTYPE*)(
    PCWSTR browserExecutableFolder,
    PCWSTR userDataFolder,
    ICoreWebView2EnvironmentOptions* environmentOptions,
    ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler* environmentCreatedHandler);

QString sanitizeHeaderVal(const QString& raw) {
    QString s = raw;
    s.remove(QLatin1Char('\r'));
    s.remove(QLatin1Char('\n'));
    return s.trimmed();
}

bool isMediaStreamUrl(const QString& url) {
    const QString l = url.toLower();
    if (!l.startsWith(QLatin1String("http://")) && !l.startsWith(QLatin1String("https://"))) {
        return false;
    }
    const QUrl u(url);
    const QString path = u.path().toLower();
    // Skip non-media assets and individual HLS/DASH segments (e.g. .mp4/seg-11-v1-a1.ts)
    if (path.endsWith(QLatin1String(".html")) || path.endsWith(QLatin1String(".htm"))
        || path.endsWith(QLatin1String(".js")) || path.endsWith(QLatin1String(".css"))
        || path.endsWith(QLatin1String(".png")) || path.endsWith(QLatin1String(".jpg"))
        || path.endsWith(QLatin1String(".jpeg")) || path.endsWith(QLatin1String(".webp"))
        || path.endsWith(QLatin1String(".gif")) || path.endsWith(QLatin1String(".svg"))
        || path.endsWith(QLatin1String(".woff2")) || path.endsWith(QLatin1String(".json"))
        || path.endsWith(QLatin1String(".ts")) || path.endsWith(QLatin1String(".m4s"))
        || path.endsWith(QLatin1String(".vtt")) || path.endsWith(QLatin1String(".srt"))
        || path.contains(QLatin1String("/seg-")) || path.contains(QLatin1String("/segment-"))
        || path.contains(QLatin1String("/chunk-")) || path.contains(QLatin1String("init.mp4"))) {
        return false;
    }
    // Check file extension / playlist path cleanly
    return path.endsWith(QLatin1String(".m3u8"))
        || path.contains(QLatin1String(".m3u8"))
        || path.endsWith(QLatin1String(".mp4"))
        || path.endsWith(QLatin1String(".webm"))
        || path.endsWith(QLatin1String(".flv"))
        || path.endsWith(QLatin1String(".mkv"));
}

QString pickBestStreamUrl(const QStringList& urls) {
    if (urls.isEmpty()) return QString();
    // Strongly prefer index/master .m3u8 playlists over stray mp4 preview clips
    for (int i = urls.size() - 1; i >= 0; --i) {
        const QString p = QUrl(urls[i]).path().toLower();
        if (p.contains(QLatin1String(".m3u8")) && (p.contains(QLatin1String("master")) || p.contains(QLatin1String("index")))) {
            return urls[i];
        }
    }
    for (int i = urls.size() - 1; i >= 0; --i) {
        if (QUrl(urls[i]).path().toLower().contains(QLatin1String(".m3u8"))) {
            return urls[i];
        }
    }
    return urls.last();
}

// Minimal pure-COM handler base (no WRL / __uuidof required — works cleanly with MinGW g++)
template <typename Interface, typename... Args>
class SimpleComHandler final : public Interface {
public:
    using Fn = std::function<HRESULT(Args...)>;
    explicit SimpleComHandler(Fn fn) : m_fn(std::move(fn)) {}

    ULONG STDMETHODCALLTYPE AddRef() override { return ++m_ref; }
    ULONG STDMETHODCALLTYPE Release() override {
        const ULONG n = --m_ref;
        if (n == 0) delete this;
        return n;
    }
    HRESULT STDMETHODCALLTYPE QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown) {
            *ppv = static_cast<Interface*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    HRESULT STDMETHODCALLTYPE Invoke(Args... args) override {
        return m_fn ? m_fn(args...) : S_OK;
    }

private:
    std::atomic<ULONG> m_ref{1};
    Fn m_fn;
};

class WindowCloseFilter final : public QObject {
public:
    WindowCloseFilter(std::function<void()> onClose, QObject* parent)
        : QObject(parent), m_onClose(std::move(onClose)) {}
protected:
    bool eventFilter(QObject*, QEvent* ev) override {
        if (ev->type() == QEvent::Close && m_onClose) {
            m_onClose();
        }
        return false;
    }
private:
    std::function<void()> m_onClose;
};

class HostResizeFilter final : public QObject {
public:
    HostResizeFilter(std::function<void()> onResize, std::function<void(bool)> onVis, QObject* parent)
        : QObject(parent), m_onResize(std::move(onResize)), m_onVis(std::move(onVis)) {}
protected:
    bool eventFilter(QObject*, QEvent* ev) override {
        if (ev->type() == QEvent::Resize) {
            if (m_onResize) m_onResize();
        } else if (ev->type() == QEvent::Show) {
            if (m_onVis) m_onVis(true);
            if (m_onResize) m_onResize();
        } else if (ev->type() == QEvent::Hide) {
            if (m_onVis) m_onVis(false);
        }
        return false;
    }
private:
    std::function<void()> m_onResize;
    std::function<void(bool)> m_onVis;
};

QString webView2ProfileDir() {
    const QString appDir = QCoreApplication::applicationDirPath();
    if (QFileInfo::exists(appDir + QStringLiteral("/portable.flag"))) {
        const QString d = appDir + QStringLiteral("/data/webview2_profile");
        QDir().mkpath(d);
        return d;
    }
    const QString d = QStandardPaths::writableLocation(QStandardPaths::AppLocalDataLocation)
                      + QStringLiteral("/webview2_profile");
    QDir().mkpath(d);
    return d;
}

} // namespace
#endif

WebBrowserWindow::WebBrowserWindow(QObject* parent) : QObject(parent) {}

WebBrowserWindow::~WebBrowserWindow() {
    closeAndSilence();
#ifdef AURA_HAS_WEBVIEW2
    if (m_controller) {
        static_cast<ICoreWebView2Controller*>(m_controller)->Close();
        static_cast<ICoreWebView2Controller*>(m_controller)->Release();
        m_controller = nullptr;
    }
    if (m_webview) {
        static_cast<ICoreWebView2*>(m_webview)->Release();
        m_webview = nullptr;
    }
    if (m_env) {
        static_cast<ICoreWebView2Environment*>(m_env)->Release();
        m_env = nullptr;
    }
#endif
    delete m_window;
    m_window = nullptr;
}

void WebBrowserWindow::closeAndSilence() {
#ifdef AURA_HAS_WEBVIEW2
    if (m_webview) {
        static_cast<ICoreWebView2*>(m_webview)->ExecuteScript(
            L"document.querySelectorAll('video,audio').forEach(e=>{e.pause();e.muted=true;e.src='';});",
            nullptr);
        static_cast<ICoreWebView2*>(m_webview)->Navigate(L"about:blank");
    }
    if (m_controller) {
        static_cast<ICoreWebView2Controller*>(m_controller)->put_IsVisible(FALSE);
    }
#endif
    m_sniffedUrls.clear();
    m_currentPageUrl.clear();
    m_currentTitle.clear();
    updateSniffedButton();
    if (m_window && m_window->isVisible()) {
        m_window->hide();
    }
}

bool WebBrowserWindow::isAvailable() const {
#ifdef AURA_HAS_WEBVIEW2
    const QString dll = QCoreApplication::applicationDirPath() + QStringLiteral("/WebView2Loader.dll");
    return QFileInfo::exists(dll);
#else
    return false;
#endif
}

void WebBrowserWindow::ensureWindow() {
    if (m_window) return;

    m_window = new QWidget();
    m_window->setWindowTitle(QStringLiteral("Aura Lens 内置浏览器 (WebView2)"));
    m_window->resize(1180, 760);
    m_window->setStyleSheet(QStringLiteral(
        "QWidget { background: #0C1018; color: #E8EFF7; font-family: 'Microsoft YaHei UI', sans-serif; }"
        "QLineEdit { background: #151C28; border: 1px solid #2A3648; border-radius: 6px; padding: 5px 10px; color: #E8EFF7; }"
        "QPushButton { background: #1C2535; border: 1px solid #2E3B50; border-radius: 6px; padding: 5px 12px; color: #DCE4EF; }"
        "QPushButton:hover { background: #263348; }"
        "QPushButton:disabled { color: #5C6B80; }"
        "QPushButton#playBtn { background: #5CE0E6; color: #081016; font-weight: bold; border: none; }"
        "QPushButton#playBtn:disabled { background: #1C2535; color: #5C6B80; }"
    ));

    auto* root = new QVBoxLayout(m_window);
    root->setContentsMargins(0, 0, 0, 0);
    root->setSpacing(0);

    auto* bar = new QWidget(m_window);
    bar->setFixedHeight(46);
    auto* barLayout = new QHBoxLayout(bar);
    barLayout->setContentsMargins(8, 6, 8, 6);
    barLayout->setSpacing(6);

    auto* backBtn = new QPushButton(QStringLiteral("←"), bar);
    auto* fwdBtn = new QPushButton(QStringLiteral("→"), bar);
    auto* reloadBtn = new QPushButton(QStringLiteral("↻"), bar);
    backBtn->setFixedWidth(34);
    fwdBtn->setFixedWidth(34);
    reloadBtn->setFixedWidth(34);

    m_urlEdit = new QLineEdit(bar);
    m_urlEdit->setPlaceholderText(QStringLiteral("输入网址并回车，浏览/登录/过验证后自动嗅探视频流…"));

    auto* goBtn = new QPushButton(QStringLiteral("前往"), bar);
    m_playBtn = new QPushButton(QStringLiteral("等待嗅探…"), bar);
    m_playBtn->setObjectName(QStringLiteral("playBtn"));
    m_playBtn->setEnabled(false);

    auto* extBtn = new QPushButton(QStringLiteral("外置"), bar);
    extBtn->setToolTip(QStringLiteral("在系统默认浏览器中打开"));

    barLayout->addWidget(backBtn);
    barLayout->addWidget(fwdBtn);
    barLayout->addWidget(reloadBtn);
    barLayout->addWidget(m_urlEdit, 1);
    barLayout->addWidget(goBtn);
    barLayout->addWidget(m_playBtn);
    barLayout->addWidget(extBtn);

    m_statusLabel = new QLabel(QStringLiteral("就绪 — 请在下方正常浏览网页，检测到 .m3u8 / .mp4 后可一键带 Cookie 播放"), m_window);
    m_statusLabel->setStyleSheet(QStringLiteral("background:#0A0D14; color:#8EA0B8; padding:3px 10px; font-size:11px;"));

    m_hostWidget = new QWidget(m_window);
    m_hostWidget->setAttribute(Qt::WA_NativeWindow, true);
    m_hostWidget->setStyleSheet(QStringLiteral("background: #0C1018;"));

    root->addWidget(bar);
    root->addWidget(m_statusLabel);
    root->addWidget(m_hostWidget, 1);

#ifdef AURA_HAS_WEBVIEW2
    m_window->installEventFilter(new WindowCloseFilter([this]() {
        // Silence & unload the page on close so no audio keeps playing in background
        if (m_webview) {
            static_cast<ICoreWebView2*>(m_webview)->ExecuteScript(
                L"document.querySelectorAll('video,audio').forEach(e=>{e.pause();e.muted=true;e.src='';});",
                nullptr);
            static_cast<ICoreWebView2*>(m_webview)->Navigate(L"about:blank");
        }
        if (m_controller) {
            static_cast<ICoreWebView2Controller*>(m_controller)->put_IsVisible(FALSE);
        }
        m_sniffedUrls.clear();
        m_currentPageUrl.clear();
        m_currentTitle.clear();
        updateSniffedButton();
    }, m_window));
    m_hostWidget->installEventFilter(new HostResizeFilter(
        [this]() { resizeWebView(); },
        [this](bool vis) {
            if (m_controller) {
                static_cast<ICoreWebView2Controller*>(m_controller)->put_IsVisible(vis ? TRUE : FALSE);
            }
        },
        m_hostWidget));
    connect(backBtn, &QPushButton::clicked, this, [this]() {
        if (m_webview) static_cast<ICoreWebView2*>(m_webview)->GoBack();
    });
    connect(fwdBtn, &QPushButton::clicked, this, [this]() {
        if (m_webview) static_cast<ICoreWebView2*>(m_webview)->GoForward();
    });
    connect(reloadBtn, &QPushButton::clicked, this, [this]() {
        if (m_webview) static_cast<ICoreWebView2*>(m_webview)->Reload();
    });
#endif
    connect(goBtn, &QPushButton::clicked, this, [this]() { navigateTo(m_urlEdit->text()); });
    connect(m_urlEdit, &QLineEdit::returnPressed, this, [this]() { navigateTo(m_urlEdit->text()); });
    connect(m_playBtn, &QPushButton::clicked, this, [this]() {
        if (!m_sniffedUrls.isEmpty()) {
            requestPlayWithCookies(pickBestStreamUrl(m_sniffedUrls));
        } else if (!m_currentPageUrl.isEmpty()) {
            requestPlayWithCookies(m_currentPageUrl);
        }
    });
    connect(extBtn, &QPushButton::clicked, this, [this]() {
        const QString u = m_urlEdit->text().trimmed();
        if (!u.isEmpty()) QDesktopServices::openUrl(QUrl::fromUserInput(u));
    });
}

void WebBrowserWindow::showWindow() {
    ensureWindow();
    m_window->show();
    m_window->raise();
    m_window->activateWindow();
    initWebView2();
}

void WebBrowserWindow::openUrl(const QString& rawUrl) {
    QString trimmed = rawUrl.trimmed();
    if (trimmed.isEmpty()) trimmed = QStringLiteral("https://www.bilibili.com");
    const int secondHttp = trimmed.indexOf(QLatin1String("http"), 8, Qt::CaseInsensitive);
    if (secondHttp > 0) trimmed = trimmed.left(secondHttp).trimmed();
    const QUrl u = QUrl::fromUserInput(trimmed);
    const QString target = u.isValid() ? u.toString() : trimmed;

    if (!isAvailable()) {
        qWarning() << "WebView2Loader.dll not found; falling back to external browser";
        QDesktopServices::openUrl(QUrl(target));
        return;
    }

    ensureWindow();
    m_urlEdit->setText(target);
    m_pendingUrl = target;
    m_window->setWindowTitle(QStringLiteral("加载中… — Aura Lens 内置浏览器"));
    m_window->show();
    m_window->raise();
    m_window->activateWindow();

    if (m_wvReady) {
        if (m_controller) {
            static_cast<ICoreWebView2Controller*>(m_controller)->put_IsVisible(TRUE);
        }
        resizeWebView();
        navigateTo(target);
    } else {
        initWebView2();
    }
}

void WebBrowserWindow::initWebView2() {
#ifdef AURA_HAS_WEBVIEW2
    if (m_wvInitStarted) return;
    m_wvInitStarted = true;

    const QString dllPath = QCoreApplication::applicationDirPath() + QStringLiteral("/WebView2Loader.dll");
    HMODULE mod = LoadLibraryW(reinterpret_cast<LPCWSTR>(dllPath.utf16()));
    if (!mod) {
        qWarning() << "Failed to load WebView2Loader.dll from" << dllPath;
        m_statusLabel->setText(QStringLiteral("无法加载 WebView2Loader.dll，请使用「外置」浏览器打开"));
        return;
    }
    m_loaderModule = mod;

    auto createEnv = reinterpret_cast<CreateEnvFn>(GetProcAddress(mod, "CreateCoreWebView2EnvironmentWithOptions"));
    if (!createEnv) {
        qWarning() << "CreateCoreWebView2EnvironmentWithOptions missing";
        return;
    }

    const QString userData = webView2ProfileDir();
    HWND hwnd = reinterpret_cast<HWND>(m_hostWidget->winId());

    auto* envHandler = new SimpleComHandler<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler,
                                            HRESULT, ICoreWebView2Environment*>(
        [this, hwnd](HRESULT res, ICoreWebView2Environment* env) -> HRESULT {
            if (FAILED(res) || !env) {
                qWarning() << "WebView2 env creation failed:" << res;
                if (m_statusLabel) {
                    m_statusLabel->setText(QStringLiteral("未检测到系统 Edge WebView2 运行时，请点击「外置」打开"));
                }
                return res;
            }
            env->AddRef();
            m_env = env;

            auto* ctrlHandler = new SimpleComHandler<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler,
                                                     HRESULT, ICoreWebView2Controller*>(
                [this](HRESULT cres, ICoreWebView2Controller* ctrl) -> HRESULT {
                    if (FAILED(cres) || !ctrl) {
                        qWarning() << "WebView2 controller creation failed:" << cres;
                        return cres;
                    }
                    ctrl->AddRef();
                    m_controller = ctrl;

                    ICoreWebView2* wv = nullptr;
                    ctrl->get_CoreWebView2(&wv);
                    if (!wv) return E_FAIL;
                    m_webview = wv;

                    ICoreWebView2Settings* settings = nullptr;
                    if (SUCCEEDED(wv->get_Settings(&settings)) && settings) {
                        settings->put_AreDefaultContextMenusEnabled(TRUE);
                        settings->put_IsStatusBarEnabled(FALSE);
                        // Read the real Edge WebView2 UA so mpv/ffmpeg match Sec-CH-UA & cookies verbatim
                        ICoreWebView2Settings2* settings2 = nullptr;
                        if (SUCCEEDED(settings->QueryInterface(IID_ICoreWebView2Settings2, reinterpret_cast<void**>(&settings2))) && settings2) {
                            LPWSTR realUa = nullptr;
                            if (SUCCEEDED(settings2->get_UserAgent(&realUa)) && realUa) {
                                m_userAgent = QString::fromWCharArray(realUa);
                                CoTaskMemFree(realUa);
                                qInfo() << "WebView2 real UA:" << m_userAgent;
                            }
                            settings2->Release();
                        }
                        settings->Release();
                    }

                    // Listen for document title changes
                    EventRegistrationToken tok{};
                    wv->add_DocumentTitleChanged(
                        new SimpleComHandler<ICoreWebView2DocumentTitleChangedEventHandler,
                                             ICoreWebView2*, IUnknown*>(
                            [this](ICoreWebView2* sender, IUnknown*) -> HRESULT {
                                LPWSTR t = nullptr;
                                if (SUCCEEDED(sender->get_DocumentTitle(&t)) && t) {
                                    m_currentTitle = QString::fromWCharArray(t);
                                    CoTaskMemFree(t);
                                    if (m_window) {
                                        m_window->setWindowTitle(m_currentTitle.left(50) + QStringLiteral(" — Aura Lens 内置浏览器"));
                                    }
                                }
                                return S_OK;
                            }),
                        &tok);

                    // Track page URL and reset sniff list on new navigation
                    wv->add_SourceChanged(
                        new SimpleComHandler<ICoreWebView2SourceChangedEventHandler,
                                             ICoreWebView2*, ICoreWebView2SourceChangedEventArgs*>(
                            [this](ICoreWebView2* sender, ICoreWebView2SourceChangedEventArgs*) -> HRESULT {
                                LPWSTR u = nullptr;
                                if (SUCCEEDED(sender->get_Source(&u)) && u) {
                                    const QString src = QString::fromWCharArray(u);
                                    CoTaskMemFree(u);
                                    if (src != m_currentPageUrl) {
                                        m_currentPageUrl = src;
                                        if (m_urlEdit) m_urlEdit->setText(src);
                                        m_sniffedUrls.clear();
                                        updateSniffedButton();
                                    }
                                }
                                return S_OK;
                            }),
                        &tok);

                    // Auto-sniff real media streams requested by the browser page (ICoreWebView2_2)
                    ICoreWebView2_2* wv2 = nullptr;
                    if (SUCCEEDED(wv->QueryInterface(IID_ICoreWebView2_2, reinterpret_cast<void**>(&wv2))) && wv2) {
                        wv2->add_WebResourceResponseReceived(
                            new SimpleComHandler<ICoreWebView2WebResourceResponseReceivedEventHandler,
                                                 ICoreWebView2*, ICoreWebView2WebResourceResponseReceivedEventArgs*>(
                                [this](ICoreWebView2*, ICoreWebView2WebResourceResponseReceivedEventArgs* args) -> HRESULT {
                                    ICoreWebView2WebResourceRequest* req = nullptr;
                                    if (SUCCEEDED(args->get_Request(&req)) && req) {
                                        LPWSTR uri = nullptr;
                                        if (SUCCEEDED(req->get_Uri(&uri)) && uri) {
                                            const QString u = QString::fromWCharArray(uri);
                                            CoTaskMemFree(uri);
                                            if (isMediaStreamUrl(u)) {
                                                addSniffedUrl(u);
                                            }
                                        }
                                        req->Release();
                                    }
                                    return S_OK;
                                }),
                            &tok);
                        wv2->Release();
                    }

                    m_wvReady = true;
                    resizeWebView();
                    ctrl->put_IsVisible(TRUE);
                    if (!m_pendingUrl.isEmpty()) {
                        navigateTo(m_pendingUrl);
                        m_pendingUrl.clear();
                    }
                    return S_OK;
                });

            env->CreateCoreWebView2Controller(hwnd, ctrlHandler);
            ctrlHandler->Release();
            return S_OK;
        });

    const HRESULT hr = createEnv(nullptr,
                                 reinterpret_cast<LPCWSTR>(userData.utf16()),
                                 nullptr,
                                 envHandler);
    envHandler->Release();
    if (FAILED(hr)) {
        qWarning() << "CreateCoreWebView2EnvironmentWithOptions hr=" << hr;
    }
#endif
}

void WebBrowserWindow::resizeWebView() {
#ifdef AURA_HAS_WEBVIEW2
    if (!m_controller || !m_hostWidget) return;
    RECT rc{};
    HWND hwnd = reinterpret_cast<HWND>(m_hostWidget->winId());
    GetClientRect(hwnd, &rc);
    static_cast<ICoreWebView2Controller*>(m_controller)->put_Bounds(rc);
#endif
}

void WebBrowserWindow::navigateTo(const QString& url) {
#ifdef AURA_HAS_WEBVIEW2
    QString trimmed = url.trimmed();
    if (trimmed.isEmpty()) return;
    const QUrl u = QUrl::fromUserInput(trimmed);
    const QString target = u.isValid() ? u.toString() : trimmed;
    m_sniffedUrls.clear();
    updateSniffedButton();
    if (m_window) {
        m_window->setWindowTitle(QStringLiteral("加载中… — Aura Lens 内置浏览器"));
    }
    if (!m_webview) {
        m_pendingUrl = target;
        return;
    }
    static_cast<ICoreWebView2*>(m_webview)->Navigate(reinterpret_cast<LPCWSTR>(target.utf16()));
#else
    Q_UNUSED(url);
#endif
}

void WebBrowserWindow::addSniffedUrl(const QString& url) {
    if (m_sniffedUrls.contains(url)) return;
    m_sniffedUrls.append(url);
    qInfo() << "WebView2 sniffed stream:" << url;
    updateSniffedButton();
    emit sniffedChanged();
}

void WebBrowserWindow::updateSniffedButton() {
    if (!m_playBtn || !m_statusLabel) return;
    if (m_sniffedUrls.isEmpty()) {
        m_playBtn->setText(QStringLiteral("等待嗅探…"));
        m_playBtn->setEnabled(false);
        m_statusLabel->setText(QStringLiteral("请在下方点击播放视频或完成页面验证，检测到 .m3u8 / .mp4 后可一键带 Cookie 播放"));
    } else {
        m_playBtn->setText(QStringLiteral("播放嗅探流 (%1)").arg(m_sniffedUrls.size()));
        m_playBtn->setEnabled(true);
        const QUrl u(pickBestStreamUrl(m_sniffedUrls));
        m_statusLabel->setText(QStringLiteral("已嗅探到 %1 条视频流 · 推荐：%2（点击右上「播放嗅探流」携带会话 Cookie 播放）")
                                   .arg(m_sniffedUrls.size())
                                   .arg(u.fileName().isEmpty() ? u.host() : u.fileName()));
    }
}

void WebBrowserWindow::requestPlayWithCookies(const QString& streamUrl) {
#ifdef AURA_HAS_WEBVIEW2
    if (!m_webview) return;
    ICoreWebView2_2* wv2 = nullptr;
    if (SUCCEEDED(static_cast<ICoreWebView2*>(m_webview)->QueryInterface(IID_ICoreWebView2_2, reinterpret_cast<void**>(&wv2))) && wv2) {
        ICoreWebView2CookieManager* cm = nullptr;
        if (SUCCEEDED(wv2->get_CookieManager(&cm)) && cm) {
            const QString pageUrl = m_currentPageUrl;
            const QString title = m_currentTitle;
            const QString ua = m_userAgent;
            // Read cookies for the stream domain first, then page URL fallback
            const QString lookupUrl = pageUrl.isEmpty() ? streamUrl : pageUrl;
            auto* handler = new SimpleComHandler<ICoreWebView2GetCookiesCompletedHandler,
                                                 HRESULT, ICoreWebView2CookieList*>(
                [this, streamUrl, pageUrl, title, ua](HRESULT res, ICoreWebView2CookieList* list) -> HRESULT {
                    QStringList pairs;
                    if (SUCCEEDED(res) && list) {
                        UINT count = 0;
                        list->get_Count(&count);
                        for (UINT i = 0; i < count; ++i) {
                            ICoreWebView2Cookie* ck = nullptr;
                            if (SUCCEEDED(list->GetValueAtIndex(i, &ck)) && ck) {
                                LPWSTR name = nullptr;
                                LPWSTR val = nullptr;
                                ck->get_Name(&name);
                                ck->get_Value(&val);
                                if (name && val) {
                                    pairs.append(sanitizeHeaderVal(QString::fromWCharArray(name))
                                                 + QLatin1Char('=')
                                                 + sanitizeHeaderVal(QString::fromWCharArray(val)));
                                }
                                if (name) CoTaskMemFree(name);
                                if (val) CoTaskMemFree(val);
                                ck->Release();
                            }
                        }
                    }
                    const QString cookieHeader = pairs.join(QStringLiteral("; "));
                    qInfo() << "WebView2 play stream with" << pairs.size() << "cookies | url=" << streamUrl;
                    // Pause/mute the browser video when handing off playback to mpv (avoid double audio)
                    if (m_webview) {
                        static_cast<ICoreWebView2*>(m_webview)->ExecuteScript(
                            L"document.querySelectorAll('video,audio').forEach(e=>{e.pause();e.muted=true;});",
                            nullptr);
                    }
                    QMetaObject::invokeMethod(this, [this, streamUrl, pageUrl, cookieHeader, ua, title]() {
                        emit playStreamRequested(streamUrl, pageUrl, cookieHeader, ua, title);
                    }, Qt::QueuedConnection);
                    return S_OK;
                });
            cm->GetCookies(reinterpret_cast<LPCWSTR>(lookupUrl.utf16()), handler);
            handler->Release();
            cm->Release();
        }
        wv2->Release();
        return;
    }
#endif
    emit playStreamRequested(streamUrl, m_currentPageUrl, QString(), m_userAgent, m_currentTitle);
}
