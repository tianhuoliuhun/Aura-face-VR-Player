#include <QApplication>
#include <QDateTime>
#include <QFile>
#include <QIcon>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QQuickStyle>
#include <QQuickWindow>
#include <QSurfaceFormat>
#include <QTextStream>

#include "AnalyticsProbe.h"
#include "MpvVrItem.h"
#include "PlayerController.h"
#include "SubtitleTranslator.h"
#include "TinyAsrEngine.h"
#include "WebBrowserWindow.h"
#include "WebVideoSniffer.h"

namespace {
void auraMessageHandler(QtMsgType type, const QMessageLogContext& ctx, const QString& msg) {
    QFile f(QCoreApplication::applicationDirPath() + QStringLiteral("/auralens_debug.log"));
    if (f.open(QIODevice::Append | QIODevice::Text)) {
        QTextStream ts(&f);
        const char* tag = "INFO";
        switch (type) {
            case QtDebugMsg: tag = "DEBUG"; break;
            case QtWarningMsg: tag = "WARN"; break;
            case QtCriticalMsg: tag = "CRIT"; break;
            case QtFatalMsg: tag = "FATAL"; break;
            default: break;
        }
        ts << QDateTime::currentDateTime().toString(Qt::ISODate)
           << " [" << tag << "] " << msg << "\n";
        if (ctx.file) ts << "  @ " << ctx.file << ":" << ctx.line << "\n";
        ts.flush();
    }
}
} // namespace

int main(int argc, char* argv[]) {
    qInstallMessageHandler(auraMessageHandler);

    // Force OpenGL backend so Qt Quick and libmpv render_gl share the exact same GL context
    QQuickWindow::setGraphicsApi(QSGRendererInterface::OpenGL);
    QSurfaceFormat fmt;
    fmt.setVersion(3, 3);
    fmt.setProfile(QSurfaceFormat::CoreProfile);
    QSurfaceFormat::setDefaultFormat(fmt);

    QApplication app(argc, argv);
    app.setOrganizationName(QStringLiteral("AuraLens"));
    app.setApplicationName(QStringLiteral("Aura Lens Windows"));
    app.setWindowIcon(QIcon(QStringLiteral(":/qt/qml/AuraLens/assets/app_icon.png")));
    QQuickStyle::setStyle(QStringLiteral("Basic"));

    qmlRegisterType<MpvVrItem>("AuraLens", 1, 0, "MpvVrItem");

    PlayerController controller;
    TinyAsrEngine tinyAsr;
    SubtitleTranslator translator;
    AnalyticsProbe analytics;
    WebVideoSniffer webSniffer;
    WebBrowserWindow webBrowser;

    QQmlApplicationEngine engine;
    engine.rootContext()->setContextProperty(QStringLiteral("playerCtrl"), &controller);
    engine.rootContext()->setContextProperty(QStringLiteral("tinyAsr"), &tinyAsr);
    engine.rootContext()->setContextProperty(QStringLiteral("translator"), &translator);
    engine.rootContext()->setContextProperty(QStringLiteral("analytics"), &analytics);
    engine.rootContext()->setContextProperty(QStringLiteral("webSniffer"), &webSniffer);
    engine.rootContext()->setContextProperty(QStringLiteral("webBrowser"), &webBrowser);

    analytics.logEvent(QStringLiteral("app_launch"));

    qInfo() << "Aura Lens Windows started | TinyASR linked:" << tinyAsr.isLinked()
            << "v" << tinyAsr.version();

    QObject::connect(
        &engine,
        &QQmlApplicationEngine::objectCreationFailed,
        &app,
        []() { QCoreApplication::exit(-1); },
        Qt::QueuedConnection
    );

    QObject::connect(&app, &QCoreApplication::aboutToQuit, [&]() {
        tinyAsr.stop();
        webBrowser.closeAndSilence();
    });

    engine.loadFromModule("AuraLens", "Main");
    return app.exec();
}
