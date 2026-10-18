#include "AndroidBackend.h"
#include <QGuiApplication>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QQuickStyle>
#include <QIcon>

int main(int argc, char *argv[]) {
    qputenv("QT_QUICK_CONTROLS_STYLE", "KryptoPass");
    QQuickStyle::setStyle("KryptoPass");
    QQuickStyle::setFallbackStyle("Material");
    QGuiApplication app(argc, argv);
    QIcon::setThemeSearchPaths({":/icons"});
    QIcon::setThemeName("breeze");
    app.setApplicationName("KryptoPass");
    app.setOrganizationDomain("kryptopass.org");
    AndroidBackend backend;
    QQmlApplicationEngine engine;
    engine.rootContext()->setContextProperty("Backend", &backend);
    QObject::connect(&engine, &QQmlApplicationEngine::objectCreationFailed, &app, [] { QCoreApplication::exit(1); }, Qt::QueuedConnection);
    engine.loadFromModule("org.kryptopass.mobile", "Main");
    return app.exec();
}
