#include "TinyAsrEngine.h"

#include <QByteArray>
#include <QDebug>
#include <QDir>
#include <QFile>
#include <QFileInfo>
#include <QJsonArray>
#include <QJsonDocument>
#include <QJsonObject>
#include <QMetaObject>
#include <QMutexLocker>
#include <QProcess>
#include <QStandardPaths>
#include <QThread>
#include <QUrl>
#include <algorithm>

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
    const QString appData = QStandardPaths::writableLocation(QStandardPaths::GenericDataLocation);
    m_modelsDir = appData + QStringLiteral("/AuraLens/tinyasr_models");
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

    auto flush = [&]() {
        const QString s = buf.trimmed();
        if (!s.isEmpty() && cueStart >= 0.0) {
            const qint64 sMs = static_cast<qint64>(cueStart * 1000.0);
            const qint64 eMs = static_cast<qint64>(std::max(cueEnd, cueStart + 0.8) * 1000.0);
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

        if (cueEnd >= 0.0 && st - cueEnd > 0.60) flush();
        if (cueStart < 0.0) cueStart = st;
        if (!buf.isEmpty() && !cjk && !isSentenceEnd(t[0]) && !isSoftBreak(t[0]) && t[0] != u'.') {
            buf.append(QLatin1Char(' '));
        }
        buf.append(t);
        cueEnd = std::max(cueEnd, en);

        const QChar last = t[t.size() - 1];
        const double dur = cueEnd - cueStart;
        const bool hardEnd = isSentenceEnd(last);
        const bool softEnd = (buf.size() >= 16 || dur >= 4.0) && isSoftBreak(last);
        const bool tooLong = buf.size() >= 26 || dur >= 5.5;
        if (hardEnd || softEnd || tooLong) flush();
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
        setStatus(QStringLiteral("缺少 silero_vad.onnx（%1）").arg(m_modelsDir));
        m_running.store(false);
        return;
    }

    QString chosenLang = preferredLang.toLower();
    if (resolvePackFile(m_modelsDir, chosenLang).isEmpty()) {
        setStatus(QStringLiteral("未找到语言包 .tzf（%1）").arg(m_modelsDir));
        m_running.store(false);
        return;
    }

    // Spawn ffmpeg to decode mono 16kHz float32 PCM stream
    QProcess ff;
    ff.setProcessChannelMode(QProcess::SeparateChannels);
    ff.start(QStringLiteral("ffmpeg"), {
        QStringLiteral("-v"), QStringLiteral("quiet"),
        QStringLiteral("-i"), pathOrUrl,
        QStringLiteral("-vn"),
        QStringLiteral("-ac"), QStringLiteral("1"),
        QStringLiteral("-ar"), QString::number(kSampleRate),
        QStringLiteral("-f"), QStringLiteral("f32le"),
        QStringLiteral("pipe:1")
    });
    if (!ff.waitForStarted(4000)) {
        setStatus(QStringLiteral("无法启动 ffmpeg 提取音轨"));
        m_running.store(false);
        return;
    }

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
