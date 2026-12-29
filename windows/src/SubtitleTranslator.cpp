#include "SubtitleTranslator.h"

#include <QDebug>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QNetworkReply>
#include <QNetworkRequest>
#include <QRegularExpression>
#include <QUrl>
#include <QUrlQuery>

namespace {

QString targetLangDisplayName(const QString& code) {
    if (code.startsWith(QLatin1String("zh"), Qt::CaseInsensitive)) return QStringLiteral("Simplified Chinese");
    if (code.startsWith(QLatin1String("ja"), Qt::CaseInsensitive)) return QStringLiteral("Japanese");
    if (code.startsWith(QLatin1String("ko"), Qt::CaseInsensitive)) return QStringLiteral("Korean");
    return QStringLiteral("English");
}

QString stripThinkTags(QString s) {
    static const QRegularExpression reThink(
        QStringLiteral("<think>[\\s\\S]*?</think>"),
        QRegularExpression::CaseInsensitiveOption
    );
    s.remove(reThink);
    s = s.trimmed();
    if (s.startsWith(QLatin1Char('"')) && s.endsWith(QLatin1Char('"')) && s.size() >= 2) {
        s = s.mid(1, s.size() - 2).trimmed();
    }
    return s;
}

} // namespace

SubtitleTranslator::SubtitleTranslator(QObject* parent) : QObject(parent) {}

void SubtitleTranslator::setEnabled(bool v) {
    if (m_enabled == v) return;
    m_enabled = v;
    emit configChanged();
    if (!v) {
        setCurrentTranslation(QString());
        setStatus(QStringLiteral("已关闭"));
    } else if (!m_activeSource.isEmpty()) {
        translateText(m_activeSource);
    }
}

void SubtitleTranslator::setEngine(const QString& e) {
    if (m_engine == e || e.isEmpty()) return;
    m_engine = e;
    emit configChanged();
    setStatus(QStringLiteral("已切换引擎：%1").arg(e));
    if (m_enabled && !m_activeSource.isEmpty()) {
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

void SubtitleTranslator::setCustomBaseUrl(const QString& url) {
    if (m_customBaseUrl == url) return;
    m_customBaseUrl = url.trimmed();
    emit configChanged();
}

void SubtitleTranslator::setCustomApiKey(const QString& key) {
    if (m_customApiKey == key) return;
    m_customApiKey = key.trimmed();
    emit configChanged();
}

void SubtitleTranslator::setCustomModel(const QString& model) {
    if (m_customModel == model) return;
    m_customModel = model.trimmed();
    emit configChanged();
}

void SubtitleTranslator::clear() {
    m_activeSource.clear();
    setCurrentTranslation(QString());
}

QString SubtitleTranslator::cacheKey(const QString& text) const {
    return m_engine + QLatin1Char('|') + m_targetLang + QLatin1Char('|') + text;
}

void SubtitleTranslator::setCurrentTranslation(const QString& t) {
    if (m_currentTranslation == t) return;
    m_currentTranslation = t;
    emit translationChanged();
}

void SubtitleTranslator::setStatus(const QString& s) {
    if (m_statusText == s) return;
    m_statusText = s;
    emit statusChanged();
}

void SubtitleTranslator::finishTranslation(const QString& key, const QString& cleaned, const QString& translated) {
    const QString t = stripThinkTags(translated);
    if (t.isEmpty()) return;
    if (m_cache.size() > 2000) m_cache.clear();
    m_cache.insert(key, t);
    setStatus(QStringLiteral("正常（缓存 %1 条）").arg(m_cache.size()));
    if (m_activeSource == cleaned && m_enabled) {
        setCurrentTranslation(t);
    }
}

void SubtitleTranslator::dispatchRequest(const QString& key, const QString& cleaned) {
    if (m_inflight.contains(key)) return;
    m_inflight.insert(key);

    if (m_engine == QLatin1String("bing")) {
        requestBing(key, cleaned);
    } else if (m_engine == QLatin1String("google")) {
        requestGoogle(key, cleaned);
    } else if (m_engine == QLatin1String("mymemory")) {
        requestMyMemory(key, cleaned);
    } else if (m_engine == QLatin1String("openai")) {
        QString base = m_customBaseUrl;
        if (base.endsWith(QLatin1Char('/'))) base.chop(1);
        const QString endpoint = base.endsWith(QLatin1String("/chat/completions"))
            ? base : (base + QStringLiteral("/chat/completions"));
        requestOpenAiCompat(endpoint, m_customApiKey, m_customModel, key, cleaned);
    } else {
        requestOpenAiCompat(
            QStringLiteral("https://index-translate.bilibili.com/v1/chat/completions"),
            QStringLiteral("index"),
            QStringLiteral("Index-Translate-35B-A3B"),
            key,
            cleaned
        );
    }
}

void SubtitleTranslator::prefetchBatch(const QStringList& texts) {
    if (!m_enabled || texts.isEmpty()) return;
    int queued = 0;
    for (const QString& raw : texts) {
        if (m_inflight.size() >= 4 || queued >= 4) break;
        const QString cleaned = raw.trimmed();
        if (cleaned.isEmpty()) continue;
        const QString key = cacheKey(cleaned);
        if (m_cache.contains(key) || m_inflight.contains(key)) continue;
        dispatchRequest(key, cleaned);
        ++queued;
    }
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

    setCurrentTranslation(QString());
    if (m_inflight.contains(key)) return;
    setStatus(QStringLiteral("翻译中…"));
    dispatchRequest(key, cleaned);
}

void SubtitleTranslator::requestOpenAiCompat(const QString& endpoint, const QString& apiKey,
                                             const QString& model, const QString& key,
                                             const QString& cleaned) {
    QNetworkRequest req{QUrl(endpoint)};
    req.setAttribute(QNetworkRequest::Http2AllowedAttribute, false);
    req.setHeader(QNetworkRequest::ContentTypeHeader, QStringLiteral("application/json"));
    req.setRawHeader("Authorization", ("Bearer " + apiKey).toUtf8());
    req.setRawHeader("User-Agent", "AuraLensWindows/0.2");
    req.setTransferTimeout(10000);

    const QString sysPrompt = QStringLiteral(
        "Translate the following subtitle line into %1. Output ONLY the translated text without quotes, explanations, or notes."
    ).arg(targetLangDisplayName(m_targetLang));

    QJsonArray messages;
    messages.append(QJsonObject{{QStringLiteral("role"), QStringLiteral("system")}, {QStringLiteral("content"), sysPrompt}});
    messages.append(QJsonObject{{QStringLiteral("role"), QStringLiteral("user")}, {QStringLiteral("content"), cleaned}});

    QJsonObject payload{
        {QStringLiteral("model"), model},
        {QStringLiteral("messages"), messages},
        {QStringLiteral("temperature"), 0.1},
        {QStringLiteral("max_tokens"), 256},
        {QStringLiteral("stream"), false},
    };

    QNetworkReply* reply = m_nam.post(req, QJsonDocument(payload).toJson(QJsonDocument::Compact));
    connect(reply, &QNetworkReply::finished, this, [this, reply, endpoint, key, cleaned]() {
        m_inflight.remove(key);
        const int httpCode = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
        const QByteArray body = reply->readAll();
        const QString errStr = reply->errorString();
        const bool ok = (reply->error() == QNetworkReply::NoError);
        reply->deleteLater();
        if (!ok || body.isEmpty()) {
            qWarning() << "Translate error:" << endpoint << httpCode << errStr << body.left(200);
            setStatus(QStringLiteral("失败 HTTP %1：%2").arg(httpCode).arg(errStr));
            return;
        }
        const QJsonDocument doc = QJsonDocument::fromJson(body);
        const QJsonArray choices = doc.object().value(QStringLiteral("choices")).toArray();
        if (choices.isEmpty()) {
            setStatus(QStringLiteral("返回格式异常"));
            return;
        }
        const QString content = choices[0].toObject().value(QStringLiteral("message")).toObject().value(QStringLiteral("content")).toString();
        finishTranslation(key, cleaned, content);
    });
}

void SubtitleTranslator::requestGoogle(const QString& key, const QString& cleaned) {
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
        const QString errStr = reply->errorString();
        const bool ok = (reply->error() == QNetworkReply::NoError);
        reply->deleteLater();
        if (!ok || body.isEmpty()) {
            setStatus(QStringLiteral("Google 请求失败：%1").arg(errStr));
            return;
        }
        const QJsonDocument doc = QJsonDocument::fromJson(body);
        const QJsonArray outer = doc.array();
        if (outer.isEmpty() || !outer[0].isArray()) return;
        QString translated;
        for (const QJsonValue& seg : outer[0].toArray()) {
            if (seg.isArray() && !seg.toArray().isEmpty()) {
                translated.append(seg.toArray()[0].toString());
            }
        }
        finishTranslation(key, cleaned, translated);
    });
}

void SubtitleTranslator::ensureBingToken(std::function<void()> onReady) {
    if (!m_bingToken.isEmpty() && !m_bingKey.isEmpty() && !m_bingIg.isEmpty() && !m_bingIid.isEmpty()) {
        onReady();
        return;
    }
    m_bingWaiters.append(std::move(onReady));
    if (m_bingFetching) return;
    m_bingFetching = true;

    QNetworkRequest req{QUrl(QStringLiteral("https://cn.bing.com/translator"))};
    req.setAttribute(QNetworkRequest::Http2AllowedAttribute, false);
    req.setRawHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
    req.setTransferTimeout(6000);
    QNetworkReply* reply = m_nam.get(req);
    connect(reply, &QNetworkReply::finished, this, [this, reply]() {
        const QString html = QString::fromUtf8(reply->readAll());
        reply->deleteLater();
        static const QRegularExpression reParams(
            QStringLiteral("params_AbusePreventionHelper\\s*=\\s*\\[(\\d+),\"([^\"]+)\"")
        );
        static const QRegularExpression reIg(QStringLiteral("IG:\"([A-Za-z0-9]+)\""));
        static const QRegularExpression reIid(QStringLiteral("data-iid=\"([^\"]+)\""));
        const auto mP = reParams.match(html);
        if (mP.hasMatch()) {
            m_bingKey = mP.captured(1);
            m_bingToken = mP.captured(2);
        }
        const auto mIg = reIg.match(html);
        if (mIg.hasMatch()) m_bingIg = mIg.captured(1);
        const auto mIid = reIid.match(html);
        if (mIid.hasMatch()) m_bingIid = mIid.captured(1);
        qInfo() << "Bing token fetched (coalesced): ig=" << !m_bingIg.isEmpty()
                << "iid=" << !m_bingIid.isEmpty()
                << "key=" << !m_bingKey.isEmpty()
                << "waiters=" << m_bingWaiters.size();
        m_bingFetching = false;
        auto waiters = std::move(m_bingWaiters);
        m_bingWaiters.clear();
        for (auto& cb : waiters) cb();
    });
}

void SubtitleTranslator::requestBing(const QString& key, const QString& cleaned) {
    ensureBingToken([this, key, cleaned]() {
        QString urlStr = QStringLiteral("https://cn.bing.com/ttranslatev3");
        if (!m_bingIg.isEmpty() && !m_bingIid.isEmpty()) {
            urlStr += QStringLiteral("?isVertical=1&&IG=%1&IID=%2").arg(m_bingIg, m_bingIid);
        }
        QNetworkRequest req{QUrl(urlStr)};
        req.setAttribute(QNetworkRequest::Http2AllowedAttribute, false);
        req.setHeader(QNetworkRequest::ContentTypeHeader, QStringLiteral("application/x-www-form-urlencoded"));
        req.setRawHeader("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36");
        req.setRawHeader("Origin", "https://cn.bing.com");
        req.setRawHeader("Referer", "https://cn.bing.com/translator");
        req.setTransferTimeout(7000);

        QString tl = m_targetLang;
        if (tl.startsWith(QLatin1String("zh"), Qt::CaseInsensitive)) tl = QStringLiteral("zh-Hans");

        QUrlQuery body;
        body.addQueryItem(QStringLiteral("fromLang"), QStringLiteral("auto-detect"));
        body.addQueryItem(QStringLiteral("to"), tl);
        body.addQueryItem(QStringLiteral("text"), cleaned);
        if (!m_bingToken.isEmpty() && !m_bingKey.isEmpty()) {
            body.addQueryItem(QStringLiteral("token"), m_bingToken);
            body.addQueryItem(QStringLiteral("key"), m_bingKey);
        }

        QNetworkReply* reply = m_nam.post(req, body.query(QUrl::FullyEncoded).toUtf8());
        connect(reply, &QNetworkReply::finished, this, [this, reply, key, cleaned]() {
            m_inflight.remove(key);
            const int httpCode = reply->attribute(QNetworkRequest::HttpStatusCodeAttribute).toInt();
            const QByteArray raw = reply->readAll();
            const QString errStr = reply->errorString();
            const bool ok = (reply->error() == QNetworkReply::NoError);
            reply->deleteLater();
            if (!ok || raw.isEmpty() || raw.contains("statusCode")) {
                qWarning() << "Bing error:" << httpCode << errStr << raw.left(200);
                m_bingToken.clear();
                m_bingKey.clear();
                m_bingIg.clear();
                m_bingIid.clear();
                setStatus(QStringLiteral("Bing 失败 HTTP %1：%2").arg(httpCode).arg(errStr));
                return;
            }
            const QJsonDocument doc = QJsonDocument::fromJson(raw);
            if (!doc.isArray() || doc.array().isEmpty()) {
                m_bingToken.clear();
                m_bingKey.clear();
                setStatus(QStringLiteral("Bing 返回异常"));
                return;
            }
            const QJsonArray trans = doc.array()[0].toObject().value(QStringLiteral("translations")).toArray();
            if (trans.isEmpty()) {
                setStatus(QStringLiteral("Bing 无译文"));
                return;
            }
            finishTranslation(key, cleaned, trans[0].toObject().value(QStringLiteral("text")).toString());
        });
    });
}

void SubtitleTranslator::requestMyMemory(const QString& key, const QString& cleaned) {
    QUrl url(QStringLiteral("https://api.mymemory.translated.net/get"));
    QUrlQuery q;
    q.addQueryItem(QStringLiteral("q"), cleaned);
    const QString tl = m_targetLang.startsWith(QLatin1String("zh")) ? QStringLiteral("zh-CN") : m_targetLang;
    q.addQueryItem(QStringLiteral("langpair"), QStringLiteral("en|") + tl);
    url.setQuery(q);

    QNetworkRequest req(url);
    req.setTransferTimeout(7000);
    QNetworkReply* reply = m_nam.get(req);
    connect(reply, &QNetworkReply::finished, this, [this, reply, key, cleaned]() {
        m_inflight.remove(key);
        const QByteArray body = reply->readAll();
        const QString errStr = reply->errorString();
        const bool ok = (reply->error() == QNetworkReply::NoError);
        reply->deleteLater();
        if (!ok || body.isEmpty()) {
            setStatus(QStringLiteral("MyMemory 请求失败：%1").arg(errStr));
            return;
        }
        const QJsonDocument doc = QJsonDocument::fromJson(body);
        const QString translated = doc.object().value(QStringLiteral("responseData")).toObject().value(QStringLiteral("translatedText")).toString();
        finishTranslation(key, cleaned, translated);
    });
}
