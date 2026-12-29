#pragma once

#include <QObject>
#include <QString>
#include <vector>

struct tinyasr_models;
struct tinyasr_file;
struct TinylidModel;

class TinyAsrEngine : public QObject {
    Q_OBJECT
    Q_PROPERTY(bool linked READ isLinked CONSTANT)
    Q_PROPERTY(int version READ version CONSTANT)
    Q_PROPERTY(bool modelLoaded READ isModelLoaded NOTIFY stateChanged)
    Q_PROPERTY(bool lidLoaded READ isLidLoaded NOTIFY stateChanged)
    Q_PROPERTY(QString activeLang READ activeLang NOTIFY stateChanged)

public:
    explicit TinyAsrEngine(QObject* parent = nullptr);
    ~TinyAsrEngine() override;

    bool isLinked() const;
    int version() const;
    bool isModelLoaded() const { return m_models != nullptr; }
    bool isLidLoaded() const { return m_lid != nullptr; }
    QString activeLang() const { return m_activeLang; }

    Q_INVOKABLE bool loadModel(const QString& asrPath, const QString& vadPath, const QString& lang, int threads = 4);
    Q_INVOKABLE bool loadLid(const QString& lidPath, const QString& vadPath, int threads = 4);
    Q_INVOKABLE QString detectLanguage(const std::vector<float>& pcm16k, const QString& candidates = QString());
    Q_INVOKABLE QString transcribeJson(const std::vector<float>& pcm16k);
    Q_INVOKABLE void unload();

signals:
    void stateChanged();

private:
    tinyasr_models* m_models = nullptr;
    TinylidModel* m_lid = nullptr;
    QString m_activeLang;
};
