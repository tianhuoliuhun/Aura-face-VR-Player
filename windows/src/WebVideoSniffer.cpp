#include "WebVideoSniffer.h"

#include <QCoreApplication>
#include <QFileInfo>
#include <QNetworkRequest>
#include <QProcess>
#include <QRegularExpression>
#include <QSet>
#include <QStandardPaths>
#include <QUrl>
#include <QVariantMap>

namespace {

QString classifyStream(const QString& url) {
    const QString l = url.toLower();
    if (l.contains(QLatin1String(".m3u8"))) return QStringLiteral("HLS");
    if (l.contains(QLatin1String(".mp4"))) return QStringLiteral("MP4");
    if (l.contains(QLatin1String(".webm"))) return QStringLiteral("WEBM");
    if (l.contains(QLatin1String(".mkv"))) return QStringLiteral("MKV");
    if (l.contains(QLatin1String(".flv"))) return QStringLiteral("FLV");
    return QStringLiteral("直链");
}

bool isHtmlPageUrl(const QString& url) {
    const QUrl u(url);
    const QString path = u.path().toLower();
    if (path.endsWith(QLatin1String(".html")) || path.endsWith(QLatin1String(".htm"))
        || path.endsWith(QLatin1String(".php")) || path.endsWith(QLatin1String(".asp"))
        || path.endsWith(QLatin1String(".aspx")) || path.endsWith(QLatin1String(".jsp"))
        || path.contains(QLatin1String("/embed/"))) {
        return true;
    }
    const QString host = u.host().toLower();
    if (host.startsWith(QLatin1String("player.")) && path.contains(QLatin1String("player"))) {
        return true;
    }
    return false;
}

bool isYtDlpPreferredSite(const QString& url) {
    const QString host = QUrl(url).host().toLower();
    return host.contains(QLatin1String("bilibili.com"))
        || host.contains(QLatin1String("b23.tv"))
        || host.contains(QLatin1String("youtube.com"))
        || host.contains(QLatin1String("youtu.be"))
        || host.contains(QLatin1String("twitch.tv"))
        || host.contains(QLatin1String("douyin.com"))
        || host.contains(QLatin1String("nicovideo.jp"))
        || host.contains(QLatin1String("vimeo.com"))
        || host.contains(QLatin1String("twitter.com"))
        || host.contains(QLatin1String("x.com"))
        || host.contains(QLatin1String("pornhub.com"))
        || host.contains(QLatin1String("pornhubpremium.com"));
}

QString findYtDlp() {
    const QString local = QCoreApplication::applicationDirPath() + QStringLiteral("/yt-dlp.exe");
    if (QFileInfo::exists(local)) return local;
    return QStandardPaths::findExecutable(QStringLiteral("yt-dlp"));
}

QString findCookiesFile() {
    const QString appDir = QCoreApplication::applicationDirPath();
    const QString portableCookies = QFileInfo(appDir + QStringLiteral("/data/cookies.txt")).absoluteFilePath();
    if (QFileInfo::exists(portableCookies)) return portableCookies;
    const QString rootCookies = QFileInfo(appDir + QStringLiteral("/cookies.txt")).absoluteFilePath();
    if (QFileInfo::exists(rootCookies)) return rootCookies;
    return QString();
}

} // namespace

WebVideoSniffer::WebVideoSniffer(QObject* parent) : QObject(parent) {}

void WebVideoSniffer::clear() {
    if (m_reply) {
        m_reply->abort();
        m_reply = nullptr;
    }
    m_busy = false;
    m_pageTitle.clear();
    m_candidates.clear();
    m_statusText = QStringLiteral("输入网页地址并点击「嗅探视频」");
    emit stateChanged();
    emit candidatesChanged();
}

void WebVideoSniffer::addCandidate(const QString& title, const QString& url,
                                   const QString& kind, QSet<QString>& seen) {
    const QString clean = url.trimmed();
    if (clean.isEmpty() || seen.contains(clean)) return;
    if (!clean.startsWith(QLatin1String("http://"), Qt::CaseInsensitive)
        && !clean.startsWith(QLatin1String("https://"), Qt::CaseInsensitive)) {
        return;
    }
    if (kind != QLatin1String("YTDL") && isHtmlPageUrl(clean)) {
        qInfo() << "Sniff skipped HTML embed page:" << clean;
        return;
    }
    seen.insert(clean);
    QVariantMap m;
    m[QStringLiteral("title")] = title.isEmpty() ? classifyStream(clean) : title;
    m[QStringLiteral("url")] = clean;
    m[QStringLiteral("kind")] = kind;
    m_candidates.append(m);
}

void WebVideoSniffer::sniffUrl(const QString& rawUrl) {
    QString trimmed = rawUrl.trimmed();
    // Handle accidentally duplicated paste like "https://a...https://a..."
    const int secondHttp = trimmed.indexOf(QLatin1String("http"), 8, Qt::CaseInsensitive);
    if (secondHttp > 0) trimmed = trimmed.left(secondHttp).trimmed();
    if (trimmed.isEmpty()) return;

    const QUrl baseUrl = QUrl::fromUserInput(trimmed);
    if (!baseUrl.isValid() || baseUrl.scheme().isEmpty()) {
        m_statusText = QStringLiteral("网页地址无效");
        emit stateChanged();
        return;
    }

    clear();
    const QString urlStr = baseUrl.toString();

    // Direct media stream URL? Add immediately!
    const QString l = urlStr.toLower();
    if (l.contains(QLatin1String(".m3u8")) || l.contains(QLatin1String(".mp4"))
        || l.contains(QLatin1String(".webm")) || l.contains(QLatin1String(".mkv"))
        || l.contains(QLatin1String(".flv"))) {
        QSet<QString> seen;
        addCandidate(baseUrl.fileName(), urlStr, classifyStream(urlStr), seen);
        m_statusText = QStringLiteral("已识别直链媒体（点击播放）");
        emit stateChanged();
        emit candidatesChanged();
        return;
    }

    // Fast-path: route known yt-dlp sites directly without waiting for static HTML fetch
    const QString earlyYtdlp = findYtDlp();
    if (!earlyYtdlp.isEmpty() && isYtDlpPreferredSite(urlStr)) {
        m_busy = true;
        emit stateChanged();
        tryYtDlp(urlStr, QString());
        return;
    }

    m_busy = true;
    m_statusText = QStringLiteral("正在抓取网页并嗅探视频流…");
    emit stateChanged();

    QNetworkRequest req(baseUrl);
    req.setAttribute(QNetworkRequest::Http2AllowedAttribute, false);
    req.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::NoLessSafeRedirectPolicy);
    req.setRawHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
    req.setTransferTimeout(10000);

    m_reply = m_nam.get(req);
    connect(m_reply, &QNetworkReply::finished, this, [this, baseUrl, urlStr]() {
        QNetworkReply* reply = m_reply;
        m_reply = nullptr;
        if (!reply) return;

        const QByteArray bytes = reply->readAll();
        const int httpCode = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        const bool ok = (reply->error() == QNetworkReply::NoError);
        const QString errStr = reply->errorString();
        reply->deleteLater();
        qInfo() << "Sniff HTTP" << httpCode << "bytes=" << bytes.size() << "url=" << urlStr << (ok ? "OK" : errStr);

        QSet<QString> seen;
        QString title;
        if (ok && !bytes.isEmpty()) {
            QString html = QString::fromUtf8(bytes);
            // Unescape JSON-encoded slashes & unicode escapes inside script tags
            html.replace(QStringLiteral("\\/"), QStringLiteral("/"));
            html.replace(QStringLiteral("\\u002F"), QStringLiteral("/"));
            html.replace(QStringLiteral("\\u002f"), QStringLiteral("/"));
            html.replace(QStringLiteral("\\u0026"), QStringLiteral("&"));
            html.replace(QStringLiteral("&amp;"), QStringLiteral("&"));

            static const QRegularExpression reTitle(QStringLiteral("<title[^>]*>([^<]+)</title>"), QRegularExpression::CaseInsensitiveOption);
            const auto mt = reTitle.match(html);
            if (mt.hasMatch()) title = mt.captured(1).trimmed().left(80);
            m_pageTitle = title;

            // 1) Absolute stream URLs (.m3u8 / .mp4 / .webm / .flv / .mkv)
            static const QRegularExpression reAbs(
                QStringLiteral("(https?://[^\"'\\s<>\\\\]+\\.(?:m3u8|mp4|webm|flv|mkv)(?:\\?[^\"'\\s<>\\\\]*)?)"),
                QRegularExpression::CaseInsensitiveOption
            );
            auto it = reAbs.globalMatch(html);
            while (it.hasNext() && m_candidates.size() < 24) {
                const QString u = it.next().captured(1);
                addCandidate(QUrl(u).fileName(), u, classifyStream(u), seen);
            }

            // 2) Protocol-relative stream URLs (//cdn.example.com/...mp4/.m3u8)
            static const QRegularExpression reProtoRel(
                QStringLiteral("[\"'](//[A-Za-z0-9._-]+/[^\"'\\s<>\\\\]+\\.(?:m3u8|mp4|webm|flv|mkv)(?:\\?[^\"'\\s<>\\\\]*)?)[\"']"),
                QRegularExpression::CaseInsensitiveOption
            );
            auto itPr = reProtoRel.globalMatch(html);
            while (itPr.hasNext() && m_candidates.size() < 24) {
                const QUrl resolved = baseUrl.resolved(QUrl(itPr.next().captured(1)));
                addCandidate(resolved.fileName(), resolved.toString(), classifyStream(resolved.toString()), seen);
            }

            // 3) <meta property="og:video..."> tags
            static const QRegularExpression reMeta(
                QStringLiteral("<meta[^>]+property=[\"']og:video(?::url|:secure_url)?[\"'][^>]+content=[\"']([^\"']+)[\"']"),
                QRegularExpression::CaseInsensitiveOption
            );
            auto itM = reMeta.globalMatch(html);
            while (itM.hasNext() && m_candidates.size() < 24) {
                const QUrl resolved = baseUrl.resolved(QUrl(itM.next().captured(1)));
                addCandidate(title.isEmpty() ? resolved.fileName() : title, resolved.toString(), classifyStream(resolved.toString()), seen);
            }

            // 4) <video>/<source> src="..." attributes (resolving relative paths)
            static const QRegularExpression reSrc(
                QStringLiteral("<(?:video|source)[^>]+src=[\"']([^\"']+)[\"']"),
                QRegularExpression::CaseInsensitiveOption
            );
            auto it2 = reSrc.globalMatch(html);
            while (it2.hasNext() && m_candidates.size() < 24) {
                const QUrl resolved = baseUrl.resolved(QUrl(it2.next().captured(1)));
                addCandidate(resolved.fileName(), resolved.toString(), classifyStream(resolved.toString()), seen);
            }
        }
        qInfo() << "Sniff static candidates:" << m_candidates.size();

        const QString ytdlp = findYtDlp();
        // Prefer yt-dlp -> libmpv ytdl_hook on SPA video sites (preserves DASH audio+video & Referer)
        if (!ytdlp.isEmpty() && isYtDlpPreferredSite(urlStr)) {
            m_candidates.clear();
            tryYtDlp(urlStr, title);
            return;
        }

        if (!m_candidates.isEmpty()) {
            m_busy = false;
            m_statusText = QStringLiteral("嗅探到 %1 个视频流").arg(m_candidates.size());
            emit stateChanged();
            emit candidatesChanged();
            return;
        }

        // Try optional yt-dlp fallback for SPA sites (Bilibili / YouTube / etc.)
        if (!ytdlp.isEmpty()) {
            tryYtDlp(urlStr, title);
            return;
        }

        // Always offer direct libmpv playback fallback
        m_busy = false;
        m_statusText = ok
            ? QStringLiteral("未在 HTML 中找到直链（可点「直接播放」交由 mpv 解析，或用浏览器打开）")
            : QStringLiteral("抓取失败：%1（可点「直接播放」交由 mpv 尝试）").arg(errStr);
        emit stateChanged();
        emit candidatesChanged();
    });
}

void WebVideoSniffer::tryYtDlp(const QString& pageUrl, const QString& fallbackTitle) {
    const QString bin = findYtDlp();
    auto* proc = new QProcess(this);
    QProcessEnvironment env = QProcessEnvironment::systemEnvironment();
    env.insert(QStringLiteral("PYTHONUTF8"), QStringLiteral("1"));
    env.insert(QStringLiteral("PYTHONIOENCODING"), QStringLiteral("utf-8"));
    proc->setProcessEnvironment(env);
    m_statusText = QStringLiteral("正在调用 yt-dlp 解析…");
    emit stateChanged();
    connect(proc, QOverload<int, QProcess::ExitStatus>::of(&QProcess::finished), this,
            [this, proc, pageUrl, fallbackTitle](int code, QProcess::ExitStatus) {
        const QString out = QString::fromUtf8(proc->readAllStandardOutput()).trimmed();
        const QString err = QString::fromUtf8(proc->readAllStandardError()).trimmed();
        proc->deleteLater();
        qInfo() << "yt-dlp exit=" << code << "out=" << out.left(200) << "err=" << err.left(200);
        QSet<QString> seen;
        if (code == 0 && !out.isEmpty()) {
            const QString firstLine = out.split(QLatin1Char('\n'), Qt::SkipEmptyParts).first().trimmed();
            const QString title = firstLine.isEmpty()
                ? (fallbackTitle.isEmpty() ? QStringLiteral("解析视频") : fallbackTitle)
                : firstLine.left(80);
            // Pass the original page URL so libmpv's ytdl_hook handles DASH video+audio merge & Referer headers
            addCandidate(title, pageUrl, QStringLiteral("YTDL"), seen);
        }
        m_busy = false;
        if (m_candidates.isEmpty()) {
            if (err.contains(QLatin1String("PhantomJS"), Qt::CaseInsensitive)) {
                m_statusText = QStringLiteral("该视频需要浏览器 JS 解析，请点击「浏览器打开」播放");
            } else {
                m_statusText = QStringLiteral("未解析出视频（可点「浏览器打开」或「直接播放」）");
            }
        } else {
            m_statusText = QStringLiteral("yt-dlp 已识别视频（点击播放）");
        }
        emit stateChanged();
        emit candidatesChanged();
    });
    QStringList args = {QStringLiteral("--no-warnings"), QStringLiteral("--no-playlist"),
                        QStringLiteral("--encoding"), QStringLiteral("utf-8"),
                        QStringLiteral("--print"), QStringLiteral("%(title)s")};
    const QString cookiesFile = findCookiesFile();
    if (!cookiesFile.isEmpty()) {
        args << QStringLiteral("--cookies") << cookiesFile;
    }
    args << pageUrl;
    proc->start(bin, args);
}
