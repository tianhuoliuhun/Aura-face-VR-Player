#include "TinyAsrEngine.h"

#include <QByteArray>
#include <QCoreApplication>
#include <QDebug>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMetaObject>
#include <QMutexLocker>
#include <QNetworkRequest>
#include <QProcess>
#include <QStandardPaths>
#include <QThread>
#include <QUrl>
#include <algorithm>
#include <memory>
#include <zlib.h>

#ifdef AURA_HAS_TINYASR
#include "tinyasr.h"
#include "tinylid.h"
#endif

namespace {

constexpr int kSampleRate = 16000;
constexpr size_t kChunkSamples = 8000; // 0.5s chunks
constexpr size_t kLidProbeSamples = kSampleRate * 8; // First 8s for tinylid routing

bool isCjkLang(const QString& lang) {
    const QString l = lang.toLower();
    return l.startsWith(QLatin1String("zh")) || l.startsWith(QLatin1String("ja")) || l.startsWith(QLatin1String("yue"));
}

bool isSentenceEnd(QChar c) {
    return c == u'。' || c == u'？' || c == u'！' || c == u'?' || c == u'!' || c == u'；' || c == u';';
}

bool isSoftBreak(QChar c) {
    return c == u'，' || c == u',' || c == u'、' || c == u'：' || c == u':';
}

QString resolvePackFile(const QString& modelsDir, const QString& lang) {
    const QString l = lang.toLower();
    const QString base = l.section(QLatin1Char('-'), 0, 0);
    // Exact match first
    const QString exact = modelsDir + QLatin1Char('/') + base + QStringLiteral(".tzf");
    if (QFileInfo::exists(exact)) return exact;
    // Multi-lang pack match (e.g. en-es-it-pt.tzf)
    QDir d(modelsDir);
    for (const QString& name : d.entryList({QStringLiteral("*.tzf")}, QDir::Files)) {
        const QString stem = name.left(name.size() - 4).toLower();
        if (stem.split(QLatin1Char('-')).contains(base)) {
            return d.absoluteFilePath(name);
        }
    }
    // Fallback to zh or any available .tzf
    const QString zh = modelsDir + QStringLiteral("/zh.tzf");
    if (QFileInfo::exists(zh)) return zh;
    const auto all = d.entryList({QStringLiteral("*.tzf")}, QDir::Files);
    return all.isEmpty() ? QString() : d.absoluteFilePath(all.first());
}

QString buildCandidatesCsv(const QString& modelsDir) {
    QDir d(modelsDir);
    QStringList codes;
    for (const QString& name : d.entryList({QStringLiteral("*.tzf")}, QDir::Files)) {
        const QString stem = name.left(name.size() - 4).toLower();
        for (const QString& tok : stem.split(QLatin1Char('-'))) {
            if (!tok.isEmpty() && !codes.contains(tok)) codes.append(tok);
        }
    }
    return codes.join(QLatin1Char(','));
}

QString resolveModelLangCode(tinyasr_models* m, const QString& want) {
#ifdef AURA_HAS_TINYASR
    const uint32_t cnt = tinyasr_lang_count(m);
    if (cnt == 0) return want;
    const QString w = want.toLower();
    const QString base = w.section(QLatin1Char('-'), 0, 0);
    for (uint32_t i = 0; i < cnt; ++i) {
        const QString c = QString::fromUtf8(tinyasr_lang(m, i));
        if (c.compare(w, Qt::CaseInsensitive) == 0) return c;
    }
    for (uint32_t i = 0; i < cnt; ++i) {
        const QString c = QString::fromUtf8(tinyasr_lang(m, i));
        if (c.toLower().startsWith(base + QLatin1Char('-'))) return c;
    }
    return QString::fromUtf8(tinyasr_lang(m, 0));
#else
    Q_UNUSED(m);
    return want;
#endif
}

QString normalizeMediaPath(const QString& raw) {
    const QUrl u(raw);
    if (u.isLocalFile()) return u.toLocalFile();
    return raw;
}

} // namespace

TinyAsrEngine::TinyAsrEngine(QObject* parent) : QObject(parent) {
    const QString appDir = QCoreApplication::applicationDirPath();
    if (QFileInfo::exists(appDir + QStringLiteral("/portable.flag"))) {
        m_modelsDir = appDir + QStringLiteral("/data/tinyasr_models");
    } else {
        const QString appData = QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation);
        m_modelsDir = appData + QStringLiteral("/AuraLens/tinyasr_models");
    }
    QDir().mkpath(m_modelsDir);
}

TinyAsrEngine::~TinyAsrEngine() {
    stop();
}

bool TinyAsrEngine::isLinked() const {
#ifdef AURA_HAS_TINYASR
    return true;
#else
    return false;
#endif
}

int TinyAsrEngine::version() const {
#ifdef AURA_HAS_TINYASR
    return static_cast<int>(tinyasr_version());
#else
    return 0;
#endif
}

int TinyAsrEngine::cueCount() const {
    QMutexLocker locker(&m_cueMutex);
    return static_cast<int>(m_cues.size());
}

QStringList TinyAsrEngine::upcomingTexts(qint64 fromMs, int limit) const {
    QStringList out;
    if (limit <= 0) return out;
    QMutexLocker locker(&m_cueMutex);
    for (const auto& c : m_cues) {
        if (c.endMs >= fromMs && !c.text.isEmpty()) {
            out.append(c.text);
            if (out.size() >= limit) break;
        }
    }
    return out;
}

QStringList TinyAsrEngine::availablePacks() const {
    QDir d(m_modelsDir);
    QStringList out;
    for (const QString& name : d.entryList({QStringLiteral("*.tzf")}, QDir::Files)) {
        out.append(name.left(name.size() - 4).toUpper());
    }
    return out;
}

void TinyAsrEngine::refreshModels() {
    emit stateChanged();
}

bool TinyAsrEngine::isLidReady() const {
    const QFileInfo fi(m_modelsDir + QStringLiteral("/tinylid.bin"));
    return fi.exists() && fi.size() >= 2000000LL;
}

bool TinyAsrEngine::isPackReady(const QString& packId) const {
    if (packId == QLatin1String("tinylid")) return isLidReady();
    const QFileInfo vad(m_modelsDir + QStringLiteral("/silero_vad.onnx"));
    if (!vad.exists() || vad.size() < 1000000LL) return false;
    const QString stem = packId.toLower();
    const QFileInfo exact(m_modelsDir + QLatin1Char('/') + stem + QStringLiteral(".tzf"));
    if (exact.exists() && exact.size() >= 15000000LL) return true;
    QDir d(m_modelsDir);
    for (const QString& name : d.entryList({QStringLiteral("*.tzf")}, QDir::Files)) {
        const QString s = name.left(name.size() - 4).toLower();
        if (s == stem || s.split(QLatin1Char('-')).contains(stem)) {
            const QFileInfo fi(d.absoluteFilePath(name));
            if (fi.size() >= 15000000LL) return true;
        }
    }
    return false;
}

bool TinyAsrEngine::gunzipFile(const QString& gzPath, const QString& dstPath) {
    const QByteArray gzUtf8 = gzPath.toUtf8();
    gzFile gz = gzopen(gzUtf8.constData(), "rb");
    if (!gz) return false;
    const QString tmpPath = dstPath + QStringLiteral(".tmp");
    QFile out(tmpPath);
    if (!out.open(QIODevice::WriteOnly)) {
        gzclose(gz);
        return false;
    }
    char buf[65536];
    int n = 0;
    while ((n = gzread(gz, buf, sizeof(buf))) > 0) {
        out.write(buf, n);
    }
    out.close();
    gzclose(gz);
    if (n < 0) {
        QFile::remove(tmpPath);
        return false;
    }
    QFile::remove(dstPath);
    return QFile::rename(tmpPath, dstPath);
}

void TinyAsrEngine::downloadFileWithFallback(const QString& remoteGz, const QString& destName,
                                             int pctBase, int pctSpan,
                                             std::function<void(bool)> done) {
    const QStringList bases = {
        QStringLiteral("https://github.com/tianhuoliuhun/Aura-face-VR-Player/releases/download/tinyasr-models-v1/"),
        QStringLiteral("https://hf-mirror.com/TelegramMessenger/TinyASR/resolve/main/"),
    };
    const QString gzPath = m_modelsDir + QLatin1Char('/') + remoteGz + QStringLiteral(".part");
    const QString dstPath = m_modelsDir + QLatin1Char('/') + destName;

    auto tryBase = std::make_shared<std::function<void(int)>>();
    *tryBase = [this, bases, remoteGz, gzPath, dstPath, pctBase, pctSpan, done, tryBase](int idx) {
        if (idx >= bases.size() || m_downloadingId.isEmpty()) {
            done(false);
            return;
        }
        QNetworkRequest req{QUrl(bases[idx] + remoteGz)};
        req.setAttribute(QNetworkRequest::RedirectPolicyAttribute, QNetworkRequest::NoLessSafeRedirectPolicy);
        req.setRawHeader("User-Agent", "AuraLensWindows/0.2");
        req.setTransferTimeout(60000);
        auto outFile = std::make_shared<QFile>(gzPath);
        if (!outFile->open(QIODevice::WriteOnly)) {
            (*tryBase)(idx + 1);
            return;
        }
        QNetworkReply* reply = m_nam.get(req);
        m_activeReply = reply;
        connect(reply, &QNetworkReply::readyRead, this, [reply, outFile]() {
            outFile->write(reply->readAll());
        });
        connect(reply, &QNetworkReply::downloadProgress, this, [this, pctBase, pctSpan](qint64 got, qint64 tot) {
            if (tot > 0) {
                const int p = pctBase + static_cast<int>((got * pctSpan) / tot);
                m_downloadProgress = std::clamp(p, 0, 99);
                m_downloadText = QStringLiteral("下载中 %1% (%2/%3 MB)")
                    .arg(m_downloadProgress)
                    .arg(got / 1048576.0, 0, 'f', 1)
                    .arg(tot / 1048576.0, 0, 'f', 1);
                emit downloadChanged();
            }
        });
        connect(reply, &QNetworkReply::finished, this, [this, reply, outFile, gzPath, dstPath, idx, tryBase, done]() {
            outFile->write(reply->readAll());
            outFile->close();
            const bool ok = (reply->error() == QNetworkReply::NoError && outFile->size() > 10000);
            m_activeReply = nullptr;
            reply->deleteLater();
            if (!ok) {
                QFile::remove(gzPath);
                (*tryBase)(idx + 1);
                return;
            }
            m_downloadText = QStringLiteral("解压中…");
            emit downloadChanged();
            const bool gunzOk = gunzipFile(gzPath, dstPath);
            QFile::remove(gzPath);
            done(gunzOk);
        });
    };
    (*tryBase)(0);
}

void TinyAsrEngine::downloadPack(const QString& packId, const QString& gzName) {
    if (isDownloading()) return;
    m_downloadingId = packId;
    m_downloadProgress = 0;
    m_downloadText = QStringLiteral("准备下载 %1…").arg(packId);
    emit downloadChanged();

    const QString destName = gzName.endsWith(QLatin1String(".gz")) ? gzName.left(gzName.size() - 3) : gzName;
    const QFileInfo vad(m_modelsDir + QStringLiteral("/silero_vad.onnx"));
    const bool needVad = (!vad.exists() || vad.size() < 1000000LL);

    auto finishAll = [this, packId](bool ok) {
        m_downloadingId.clear();
        m_downloadProgress = ok ? 100 : 0;
        m_downloadText = ok ? QStringLiteral("下载完成：%1").arg(packId) : QStringLiteral("下载失败或已取消");
        emit downloadChanged();
        emit stateChanged();
    };

    if (needVad) {
        downloadFileWithFallback(QStringLiteral("silero_vad.onnx.gz"), QStringLiteral("silero_vad.onnx"), 0, 15,
            [this, gzName, destName, finishAll](bool okVad) {
                if (!okVad) { finishAll(false); return; }
                downloadFileWithFallback(gzName, destName, 15, 85, finishAll);
            });
    } else {
        downloadFileWithFallback(gzName, destName, 0, 100, finishAll);
    }
}

void TinyAsrEngine::cancelDownload() {
    m_downloadingId.clear();
    if (m_activeReply) {
        m_activeReply->abort();
        m_activeReply = nullptr;
    }
    m_downloadText = QStringLiteral("已取消");
    emit downloadChanged();
}

void TinyAsrEngine::setStatus(const QString& text) {
    QMetaObject::invokeMethod(this, [this, text]() {
        m_statusText = text;
        emit stateChanged();
    }, Qt::QueuedConnection);
}

void TinyAsrEngine::stop() {
    m_cancel.store(true);
    m_generation.fetch_add(1);
    if (m_worker) {
        m_worker->wait(2500);
        delete m_worker;
        m_worker = nullptr;
    }
    m_running.store(false);
}

void TinyAsrEngine::setHttpContext(const QString& referer, const QString& cookie, const QString& userAgent) {
    m_httpReferer = referer;
    m_httpCookie = cookie;
    m_httpUserAgent = userAgent;
}

void TinyAsrEngine::startForMedia(const QString& pathOrUrl, const QString& preferredLang, bool autoRoute) {
    stop();
    if (!isLinked()) {
        setStatus(QStringLiteral("未链接 TinyASR 静态库"));
        return;
    }
    const QString media = normalizeMediaPath(pathOrUrl).trimmed();
    if (media.isEmpty() || media.startsWith(QLatin1String("magnet:"), Qt::CaseInsensitive)
        || media.startsWith(QLatin1String("ed2k://"), Qt::CaseInsensitive)) {
        setStatus(QStringLiteral("等待本地或 HTTP 视频"));
        return;
    }

    {
        QMutexLocker locker(&m_cueMutex);
        m_cues.clear();
    }
    m_currentSubtitle.clear();
    emit subtitleChanged();

    m_cancel.store(false);
    m_running.store(true);
    const quint64 gen = m_generation.fetch_add(1) + 1;
    setStatus(QStringLiteral("正在准备音频与模型…"));

    m_worker = QThread::create([this, media, preferredLang, autoRoute, gen]() {
        runWorker(media, preferredLang, autoRoute, gen);
    });
    m_worker->start();
}

void TinyAsrEngine::updatePositionMs(qint64 posMs) {
    m_lastPosMs = posMs;
    QString found;
    {
        QMutexLocker locker(&m_cueMutex);
        // Reverse scan matches latest overlapping cue cleanly
        for (auto it = m_cues.rbegin(); it != m_cues.rend(); ++it) {
            if (posMs >= it->startMs && posMs <= it->endMs) {
                found = it->text;
                break;
            }
        }
    }
    if (found != m_currentSubtitle) {
        m_currentSubtitle = found;
        emit subtitleChanged();
    }
}

void TinyAsrEngine::appendMergedCuesFromJson(const QByteArray& json, const QString& lang) {
    const QByteArray trimmed = json.trimmed();
    if (trimmed.isEmpty() || trimmed == "[]") return;
    const QJsonDocument doc = QJsonDocument::fromJson(trimmed);
    if (!doc.isArray()) return;
    const QJsonArray arr = doc.array();
    if (arr.isEmpty()) return;

    const bool cjk = isCjkLang(lang);
    QString buf;
    double cueStart = -1.0;
    double cueEnd = -1.0;
    std::vector<SubtitleCueItem> added;

    auto trimLeadingPunct = [](QString s) -> QString {
        int i = 0;
        while (i < s.size()) {
            const QChar c = s[i];
            if (c.isSpace() || c == u'，' || c == u',' || c == u'。' || c == u'、'
                || c == u'：' || c == u':' || c == u'；' || c == u';') {
                ++i;
            } else {
                break;
            }
        }
        return s.mid(i).trimmed();
    };

    auto flush = [&]() {
        const QString s = trimLeadingPunct(buf);
        if (!s.isEmpty() && cueStart >= 0.0) {
            const qint64 sMs = static_cast<qint64>(cueStart * 1000.0);
            const qint64 eMs = static_cast<qint64>(std::max(cueEnd, cueStart + 0.9) * 1000.0);
            added.push_back(SubtitleCueItem{sMs, eMs, s});
        }
        buf.clear();
        cueStart = -1.0;
        cueEnd = -1.0;
    };

    for (const QJsonValue& v : arr) {
        if (!v.isObject()) continue;
        const QJsonObject obj = v.toObject();
        const QString t = obj.value(QStringLiteral("text")).toString().trimmed();
        if (t.isEmpty()) continue;
        const double st = std::max(0.0, obj.value(QStringLiteral("start")).toDouble(cueEnd >= 0.0 ? cueEnd : 0.0));
        const double en = std::max(st + 0.1, obj.value(QStringLiteral("end")).toDouble(st + 0.3));

        if (cueEnd >= 0.0 && st - cueEnd > 0.55) flush();
        if (cueStart < 0.0) cueStart = st;
        if (!buf.isEmpty() && !cjk && !isSentenceEnd(t[0]) && !isSoftBreak(t[0]) && t[0] != u'.') {
            buf.append(QLatin1Char(' '));
        }
        buf.append(t);
        cueEnd = std::max(cueEnd, en);

        const QChar last = t[t.size() - 1];
        const double dur = cueEnd - cueStart;
        const bool hardEnd = isSentenceEnd(last);
        const bool softEnd = isSoftBreak(last) && buf.size() >= 8;
        const bool tooLong = buf.size() >= 20 || dur >= 4.5;
        if (hardEnd || softEnd) {
            flush();
        } else if (tooLong) {
            // Prefer splitting cleanly at the last comma/space instead of cutting mid-word
            int splitIdx = -1;
            for (int i = buf.size() - 1; i >= buf.size() / 3; --i) {
                const QChar c = buf[i];
                if (c == u'，' || c == u',' || c == u'、' || c == u' ') {
                    splitIdx = i;
                    break;
                }
            }
            if (splitIdx >= 0) {
                const QString tail = trimLeadingPunct(buf.mid(splitIdx + 1));
                buf = buf.left(splitIdx);
                const double splitEnd = cueEnd;
                flush();
                if (!tail.isEmpty()) {
                    buf = tail;
                    cueStart = st;
                    cueEnd = splitEnd;
                }
            } else {
                flush();
            }
        }
    }
    flush();

    if (!added.empty()) {
        QStringList newTexts;
        newTexts.reserve(static_cast<int>(added.size()));
        {
            QMutexLocker locker(&m_cueMutex);
            for (auto& c : added) {
                newTexts.append(c.text);
                m_cues.push_back(std::move(c));
            }
        }
        QMetaObject::invokeMethod(this, [this, newTexts]() {
            updatePositionMs(m_lastPosMs);
            emit cuesAdded(newTexts);
            emit stateChanged();
        }, Qt::QueuedConnection);
    }
}

void TinyAsrEngine::runWorker(QString pathOrUrl, QString preferredLang, bool autoRoute, quint64 gen) {
#ifdef AURA_HAS_TINYASR
    auto isStale = [&]() { return m_cancel.load() || m_generation.load() != gen; };

    const QString vadPath = m_modelsDir + QStringLiteral("/silero_vad.onnx");
    if (!QFileInfo::exists(vadPath)) {
        qWarning() << "TinyASR missing silero_vad.onnx at" << vadPath;
        setStatus(QStringLiteral("缺少 silero_vad.onnx，请先在「字幕」栏下载模型"));
        m_running.store(false);
        return;
    }

    QString chosenLang = preferredLang.toLower();
    if (resolvePackFile(m_modelsDir, chosenLang).isEmpty()) {
        qWarning() << "TinyASR no .tzf pack found in" << m_modelsDir;
        setStatus(QStringLiteral("未找到语言包，请先在「字幕」栏点击下载"));
        m_running.store(false);
        return;
    }

    // For online page URLs (e.g. Bilibili / YouTube / PornHub), resolve direct audio URL via bundled yt-dlp.exe
    QString inputUrl = pathOrUrl;
    QString effectiveReferer = m_httpReferer;
    QString effectiveOrigin;
    const QString lowerUrl = inputUrl.toLower();
    const bool isHttp = lowerUrl.startsWith(QLatin1String("http://")) || lowerUrl.startsWith(QLatin1String("https://"));
    if (isHttp) {
        const QUrl origUrl(inputUrl);
        const QString urlPath = origUrl.path().toLower();
        const bool looksDirect = urlPath.contains(QLatin1String(".m3u8"))
            || urlPath.contains(QLatin1String(".mp4"))
            || urlPath.contains(QLatin1String(".webm"))
            || urlPath.contains(QLatin1String(".flv"))
            || urlPath.contains(QLatin1String(".mkv"))
            || urlPath.contains(QLatin1String(".mp3"))
            || urlPath.contains(QLatin1String(".m4a"))
            || urlPath.contains(QLatin1String(".aac"));
        const QString localYtdlp = QCoreApplication::applicationDirPath() + QStringLiteral("/yt-dlp.exe");
        if (!looksDirect && QFileInfo::exists(localYtdlp)) {
            setStatus(QStringLiteral("正在通过 yt-dlp 解析音轨…"));
            QProcess yt;
            QProcessEnvironment env = QProcessEnvironment::systemEnvironment();
            env.insert(QStringLiteral("PYTHONUTF8"), QStringLiteral("1"));
            yt.setProcessEnvironment(env);
            QStringList ytArgs = {
                QStringLiteral("--no-warnings"),
                QStringLiteral("--no-playlist"),
                QStringLiteral("-f"), QStringLiteral("bestaudio/best"),
                QStringLiteral("-g")
            };
            const QString appDir = QCoreApplication::applicationDirPath();
            const QString portableCookies = appDir + QStringLiteral("/data/cookies.txt");
            const QString rootCookies = appDir + QStringLiteral("/cookies.txt");
            if (QFileInfo::exists(portableCookies)) ytArgs << QStringLiteral("--cookies") << portableCookies;
            else if (QFileInfo::exists(rootCookies)) ytArgs << QStringLiteral("--cookies") << rootCookies;
            ytArgs << inputUrl;
            yt.start(localYtdlp, ytArgs);
            if (yt.waitForFinished(20000) && yt.exitCode() == 0) {
                const QString out = QString::fromUtf8(yt.readAllStandardOutput()).trimmed();
                const QStringList lines = out.split(QLatin1Char('\n'), Qt::SkipEmptyParts);
                if (!lines.isEmpty()) {
                    // Use the original page origin as Referer/Origin (CDN rejects bare or wrong-origin requests)
                    if (effectiveReferer.isEmpty() && origUrl.isValid() && !origUrl.host().isEmpty()) {
                        effectiveOrigin = origUrl.scheme() + QStringLiteral("://") + origUrl.host();
                        effectiveReferer = effectiveOrigin + QLatin1Char('/');
                    }
                    inputUrl = lines.last().trimmed();
                    qInfo() << "TinyASR yt-dlp resolved audio URL:" << inputUrl.left(120) << "ref=" << effectiveReferer;
                }
            } else {
                const QString ytErr = QString::fromUtf8(yt.readAllStandardError()).left(200);
                qWarning() << "TinyASR yt-dlp failed exit=" << yt.exitCode() << ytErr;
                if (ytErr.contains(QLatin1String("PhantomJS"), Qt::CaseInsensitive)) {
                    setStatus(QStringLiteral("该视频需用「浏览器打开」播放后自动识别音轨"));
                } else {
                    setStatus(QStringLiteral("音轨解析失败（可使用「浏览器打开」播放）"));
                }
                m_running.store(false);
                return;
            }
        }
    }

    if (isStale()) {
        m_running.store(false);
        return;
    }

    // Spawn bundled ffmpeg.exe next to AuraLens.exe (fallback to system PATH)
    const QString localFfmpeg = QCoreApplication::applicationDirPath() + QStringLiteral("/ffmpeg.exe");
    const QString ffmpegBin = QFileInfo::exists(localFfmpeg) ? localFfmpeg : QStringLiteral("ffmpeg");
    QStringList ffArgs = { QStringLiteral("-v"), QStringLiteral("error") };
    if (isHttp) {
        const QString ua = m_httpUserAgent.isEmpty()
            ? QStringLiteral("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
            : m_httpUserAgent;
        ffArgs << QStringLiteral("-reconnect") << QStringLiteral("1")
               << QStringLiteral("-reconnect_streamed") << QStringLiteral("1")
               << QStringLiteral("-reconnect_on_network_error") << QStringLiteral("1")
               << QStringLiteral("-reconnect_delay_max") << QStringLiteral("5")
               << QStringLiteral("-rw_timeout") << QStringLiteral("15000000")
               << QStringLiteral("-user_agent") << ua;
        QString hdrs;
        if (!effectiveReferer.isEmpty()) hdrs += QStringLiteral("Referer: ") + effectiveReferer + QStringLiteral("\r\n");
        if (!effectiveOrigin.isEmpty()) hdrs += QStringLiteral("Origin: ") + effectiveOrigin + QStringLiteral("\r\n");
        if (!m_httpCookie.isEmpty()) hdrs += QStringLiteral("Cookie: ") + m_httpCookie + QStringLiteral("\r\n");
        if (!hdrs.isEmpty()) ffArgs << QStringLiteral("-headers") << hdrs;
    }
    ffArgs << QStringLiteral("-i") << inputUrl
           << QStringLiteral("-vn")
           << QStringLiteral("-ac") << QStringLiteral("1")
           << QStringLiteral("-ar") << QString::number(kSampleRate)
           << QStringLiteral("-f") << QStringLiteral("f32le")
           << QStringLiteral("pipe:1");

    QProcess ff;
    ff.setProcessChannelMode(QProcess::SeparateChannels);
    ff.start(ffmpegBin, ffArgs);
    if (!ff.waitForStarted(4000)) {
        qWarning() << "TinyASR failed to start ffmpeg:" << ffmpegBin;
        setStatus(QStringLiteral("无法启动 ffmpeg 提取音轨"));
        m_running.store(false);
        return;
    }
    qInfo() << "TinyASR ffmpeg started for" << inputUrl.left(120);

    // Buffer first ~8s for optional tinylid auto language routing
    std::vector<float> probe;
    QByteArray leftover;
    auto readMorePcm = [&](std::vector<float>& dst, size_t maxNewSamples) -> bool {
        const qint64 wantBytes = static_cast<qint64>(maxNewSamples * sizeof(float));
        while (dst.size() < maxNewSamples && !isStale()) {
            if (leftover.size() < static_cast<int>(sizeof(float))) {
                if (ff.bytesAvailable() <= 0) {
                    if (!ff.waitForReadyRead(200)) {
                        if (ff.state() == QProcess::NotRunning) break;
                        continue;
                    }
                }
                leftover.append(ff.read(std::max<qint64>(wantBytes, 32768)));
            }
            const int availFloats = leftover.size() / static_cast<int>(sizeof(float));
            if (availFloats <= 0) continue;
            const int take = std::min(availFloats, static_cast<int>(maxNewSamples - dst.size()));
            const size_t old = dst.size();
            dst.resize(old + take);
            std::memcpy(dst.data() + old, leftover.constData(), static_cast<size_t>(take) * sizeof(float));
            leftover.remove(0, take * static_cast<int>(sizeof(float)));
        }
        return !dst.empty();
    };

    const QString lidPath = m_modelsDir + QStringLiteral("/tinylid.bin");
    if (autoRoute && QFileInfo::exists(lidPath) && availablePacks().size() >= 2) {
        setStatus(QStringLiteral("tinylid 自动识别语种中…"));
        readMorePcm(probe, kLidProbeSamples);
        if (!isStale() && probe.size() >= kSampleRate) {
            QFile fLid(lidPath), fVad(vadPath);
            if (fLid.open(QIODevice::ReadOnly)) {
                const QByteArray lidBytes = fLid.readAll();
                if (auto* lid = tinylid_load(reinterpret_cast<const uint8_t*>(lidBytes.constData()), lidBytes.size())) {
                    if (fVad.open(QIODevice::ReadOnly)) {
                        const QByteArray vadBytes = fVad.readAll();
                        tinylid_set_vad(lid, reinterpret_cast<const uint8_t*>(vadBytes.constData()), vadBytes.size());
                    }
                    tinylid_set_threads(lid, 4);
                    char langOut[32] = {0};
                    float prob = 0.0f;
                    const QByteArray cands = buildCandidatesCsv(m_modelsDir).toUtf8();
                    const int32_t rc = tinylid_detect(lid, probe.data(), probe.size(), cands.constData(), langOut, sizeof(langOut), &prob);
                    if (rc == 1 && prob >= 0.45f && langOut[0] != '\0') {
                        chosenLang = QString::fromUtf8(langOut).toLower();
                        qInfo() << "Windows tinylid auto-routed:" << chosenLang << "prob=" << prob;
                    }
                    tinylid_free(lid);
                }
            }
        }
    }

    if (isStale()) {
        ff.kill();
        ff.waitForFinished(500);
        m_running.store(false);
        return;
    }

    const QString asrPath = resolvePackFile(m_modelsDir, chosenLang);
    char err[512] = {0};
    const QByteArray asrUtf8 = asrPath.toUtf8();
    const QByteArray vadUtf8 = vadPath.toUtf8();
    tinyasr_models* models = tinyasr_load_file(asrUtf8.constData(), vadUtf8.constData(), err, sizeof(err));
    if (!models) {
        qWarning() << "TinyASR load failed:" << err;
        setStatus(QStringLiteral("模型加载失败：%1").arg(QString::fromUtf8(err)));
        ff.kill();
        ff.waitForFinished(500);
        m_running.store(false);
        return;
    }
    tinyasr_set_threads(models, 4);
    const QString exactLang = resolveModelLangCode(models, chosenLang);
    const QByteArray langUtf8 = exactLang.toUtf8();
    tinyasr_file* tf = tinyasr_file_new(models, langUtf8.constData(), 1, err, sizeof(err));
    if (!tf) {
        qWarning() << "tinyasr_file_new failed:" << err;
        setStatus(QStringLiteral("创建转写器失败：%1").arg(QString::fromUtf8(err)));
        tinyasr_free(models);
        ff.kill();
        ff.waitForFinished(500);
        m_running.store(false);
        return;
    }

    QMetaObject::invokeMethod(this, [this, exactLang]() {
        m_activeLang = exactLang;
        m_statusText = QStringLiteral("识别中 · %1").arg(exactLang);
        emit stateChanged();
    }, Qt::QueuedConnection);

    // Push probed audio first so the opening sentences are never lost
    if (!probe.empty()) {
        tinyasr_file_push(tf, probe.data(), probe.size());
        while (const char* chunk = tinyasr_file_next(tf)) {
            appendMergedCuesFromJson(QByteArray(chunk), exactLang);
        }
        probe.clear();
    }

    std::vector<float> buf;
    while (!isStale()) {
        buf.clear();
        if (!readMorePcm(buf, kChunkSamples)) break;
        tinyasr_file_push(tf, buf.data(), buf.size());
        while (const char* chunk = tinyasr_file_next(tf)) {
            appendMergedCuesFromJson(QByteArray(chunk), exactLang);
        }
    }

    if (!isStale()) {
        tinyasr_file_finish(tf);
        while (const char* chunk = tinyasr_file_next(tf)) {
            appendMergedCuesFromJson(QByteArray(chunk), exactLang);
        }
        setStatus(QStringLiteral("已完成 · %1（%2 条）").arg(exactLang).arg(cueCount()));
    } else {
        setStatus(QStringLiteral("已停止"));
    }

    tinyasr_file_free(tf);
    tinyasr_free(models);
    if (ff.state() != QProcess::NotRunning) {
        ff.kill();
        ff.waitForFinished(500);
    }
    m_running.store(false);
#else
    Q_UNUSED(pathOrUrl);
    Q_UNUSED(preferredLang);
    Q_UNUSED(autoRoute);
    Q_UNUSED(gen);
#endif
}
