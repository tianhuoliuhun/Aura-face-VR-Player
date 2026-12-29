#pragma once

#include <QMutex>
#include <QObject>
#include <QString>
#include <QStringList>
#include <QThread>
#include <atomic>
#include <vector>

struct tinyasr_models;
struct tinyasr_file;
struct TinylidModel;

struct SubtitleCueItem {
    qint64 startMs = 0;
    qint64 endMs = 0;
    QString text;
};

class TinyAsrEngine : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool linked READ isLinked CONSTANT)
    Q_PROPERTY(int version READ version CONSTANT)
    Q_PROPERTY(bool running READ isRunning NOTIFY stateChanged)
    Q_PROPERTY(QString statusText READ statusText NOTIFY stateChanged)
    Q_PROPERTY(QString activeLang READ activeLang NOTIFY stateChanged)
    Q_PROPERTY(QString currentSubtitle READ currentSubtitle NOTIFY subtitleChanged)
    Q_PROPERTY(int cueCount READ cueCount NOTIFY stateChanged)
    Q_PROPERTY(QString modelsDir READ modelsDir CONSTANT)
    Q_PROPERTY(QStringList availablePacks READ availablePacks NOTIFY stateChanged)

public:
    explicit TinyAsrEngine(QObject* parent = nullptr);
    ~TinyAsrEngine() override;

    bool isLinked() const;
    int version() const;
    bool isRunning() const { return m_running.load(); }
    QString statusText() const { return m_statusText; }
    QString activeLang() const { return m_activeLang; }
    QString currentSubtitle() const { return m_currentSubtitle; }
    int cueCount() const;
    QString modelsDir() const { return m_modelsDir; }
    QStringList availablePacks() const;

    Q_INVOKABLE void startForMedia(const QString& pathOrUrl, const QString& preferredLang, bool autoRoute);
    Q_INVOKABLE void stop();
    Q_INVOKABLE void updatePositionMs(qint64 posMs);
    Q_INVOKABLE QStringList upcomingTexts(qint64 fromMs, int limit = 8) const;
    Q_INVOKABLE void refreshModels();

signals:
    void stateChanged();
    void subtitleChanged();
    void cuesAdded(const QStringList& texts);

private:
    void setStatus(const QString& text);
    void appendMergedCuesFromJson(const QByteArray& json, const QString& lang);
    void runWorker(QString pathOrUrl, QString preferredLang, bool autoRoute, quint64 gen);

    QString m_modelsDir;
    QString m_statusText = QStringLiteral("空闲");
    QString m_activeLang;
    QString m_currentSubtitle;

    std::atomic<bool> m_running{false};
    std::atomic<bool> m_cancel{false};
    std::atomic<quint64> m_generation{0};
    qint64 m_lastPosMs = 0;

    mutable QMutex m_cueMutex;
    std::vector<SubtitleCueItem> m_cues;
    QThread* m_worker = nullptr;
};
