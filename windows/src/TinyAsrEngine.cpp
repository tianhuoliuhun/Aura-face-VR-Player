#include "TinyAsrEngine.h"

#include <QFile>
#include <QByteArray>
#include <QDebug>

#ifdef AURA_HAS_TINYASR
#include "tinyasr.h"
#include "tinylid.h"
#endif

TinyAsrEngine::TinyAsrEngine(QObject* parent) : QObject(parent) {}

TinyAsrEngine::~TinyAsrEngine() {
    unload();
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

bool TinyAsrEngine::loadModel(const QString& asrPath, const QString& vadPath, const QString& lang, int threads) {
#ifdef AURA_HAS_TINYASR
    if (m_models) {
        tinyasr_free(m_models);
        m_models = nullptr;
    }
    char err[512] = {0};
    const QByteArray asrUtf8 = asrPath.toUtf8();
    const QByteArray vadUtf8 = vadPath.toUtf8();
    m_models = tinyasr_load_file(asrUtf8.constData(), vadUtf8.constData(), err, sizeof(err));
    if (!m_models) {
        qWarning() << "TinyASR load failed:" << err;
        emit stateChanged();
        return false;
    }
    if (threads > 0) {
        tinyasr_set_threads(m_models, static_cast<uint32_t>(threads));
    }
    m_activeLang = lang;
    emit stateChanged();
    return true;
#else
    Q_UNUSED(asrPath);
    Q_UNUSED(vadPath);
    Q_UNUSED(lang);
    Q_UNUSED(threads);
    return false;
#endif
}

bool TinyAsrEngine::loadLid(const QString& lidPath, const QString& vadPath, int threads) {
#ifdef AURA_HAS_TINYASR
    if (m_lid) {
        tinylid_free(m_lid);
        m_lid = nullptr;
    }
    QFile fLid(lidPath);
    if (!fLid.open(QIODevice::ReadOnly)) return false;
    const QByteArray lidBytes = fLid.readAll();
    m_lid = tinylid_load(reinterpret_cast<const uint8_t*>(lidBytes.constData()), static_cast<size_t>(lidBytes.size()));
    if (!m_lid) {
        emit stateChanged();
        return false;
    }
    if (!vadPath.isEmpty()) {
        QFile fVad(vadPath);
        if (fVad.open(QIODevice::ReadOnly)) {
            const QByteArray vadBytes = fVad.readAll();
            tinylid_set_vad(m_lid, reinterpret_cast<const uint8_t*>(vadBytes.constData()), static_cast<size_t>(vadBytes.size()));
        }
    }
    if (threads > 0) {
        tinylid_set_threads(m_lid, static_cast<uint32_t>(threads));
    }
    emit stateChanged();
    return true;
#else
    Q_UNUSED(lidPath);
    Q_UNUSED(vadPath);
    Q_UNUSED(threads);
    return false;
#endif
}

QString TinyAsrEngine::detectLanguage(const std::vector<float>& pcm16k, const QString& candidates) {
#ifdef AURA_HAS_TINYASR
    if (!m_lid || pcm16k.empty()) return {};
    char langOut[32] = {0};
    float prob = 0.0f;
    const QByteArray cands = candidates.toUtf8();
    const int32_t rc = tinylid_detect(
        m_lid,
        pcm16k.data(),
        pcm16k.size(),
        cands.isEmpty() ? nullptr : cands.constData(),
        langOut,
        sizeof(langOut),
        &prob
    );
    if (rc != 1 || langOut[0] == '\0') return {};
    return QString::fromUtf8(langOut);
#else
    Q_UNUSED(pcm16k);
    Q_UNUSED(candidates);
    return {};
#endif
}

QString TinyAsrEngine::transcribeJson(const std::vector<float>& pcm16k) {
#ifdef AURA_HAS_TINYASR
    if (!m_models || m_activeLang.isEmpty() || pcm16k.empty()) return {};
    char err[512] = {0};
    const QByteArray langUtf8 = m_activeLang.toUtf8();
    tinyasr_file* f = tinyasr_file_new(m_models, langUtf8.constData(), 1, err, sizeof(err));
    if (!f) return {};
    tinyasr_file_push(f, pcm16k.data(), pcm16k.size());
    QString out;
    while (const char* chunk = tinyasr_file_next(f)) {
        out += QString::fromUtf8(chunk);
    }
    tinyasr_file_finish(f);
    while (const char* chunk = tinyasr_file_next(f)) {
        out += QString::fromUtf8(chunk);
    }
    tinyasr_file_free(f);
    return out;
#else
    Q_UNUSED(pcm16k);
    return {};
#endif
}

void TinyAsrEngine::unload() {
#ifdef AURA_HAS_TINYASR
    if (m_models) {
        tinyasr_free(m_models);
        m_models = nullptr;
    }
    if (m_lid) {
        tinylid_free(m_lid);
        m_lid = nullptr;
    }
    m_activeLang.clear();
    emit stateChanged();
#endif
}
