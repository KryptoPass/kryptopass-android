#include "AndroidBackend.h"
#include <QGuiApplication>
#include <QQmlApplicationEngine>
#include <QQmlContext>
#include <QQuickStyle>
#include <QQuickWindow>
#include <QIcon>
#include <QThread>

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
    if (qgetenv("KRYPTOPASS_THEME") == "light") {
        QVariantMap s; s["theme"] = 1; backend.command("settings", s);
    } else if (qgetenv("KRYPTOPASS_THEME") == "dark") {
        QVariantMap s; s["theme"] = 2; backend.command("settings", s);
    }
    QQmlApplicationEngine engine;
    engine.rootContext()->setContextProperty("Backend", &backend);
    QObject::connect(&engine, &QQmlApplicationEngine::objectCreationFailed, &app, [] { QCoreApplication::exit(1); }, Qt::QueuedConnection);
    engine.loadFromModule("org.kryptopass.mobile", "Main");

    if (!qEnvironmentVariableIsEmpty("KRYPTOPASS_SCREENSHOT")) {
        auto *window = qobject_cast<QQuickWindow *>(engine.rootObjects().value(0));
        if (window) {
            window->show();
            const QString route = QString::fromUtf8(qgetenv("KRYPTOPASS_ROUTE"));
            const QString ref = QString::fromUtf8(qgetenv("KRYPTOPASS_REF"));
            const QString ctx = QString::fromUtf8(qgetenv("KRYPTOPASS_CTX"));
            if (!route.isEmpty()) {
                QMetaObject::invokeMethod(window, "open", Q_ARG(QVariant, route), Q_ARG(QVariant, ref), Q_ARG(QVariant, ctx), Q_ARG(QVariant, QVariant()));
            }
            if (qgetenv("KRYPTOPASS_ACTION") == "chooseType") {
                QMetaObject::invokeMethod(window, "chooseType", Q_ARG(QVariant, QVariant()));
            }
            for (int i = 0; i < 35; ++i) {
                QCoreApplication::processEvents();
                QThread::msleep(30);
            }
            QImage img = window->grabWindow();
            img.save(QString::fromUtf8(qgetenv("KRYPTOPASS_SCREENSHOT")));
        }
        return 0;
    }

    return app.exec();
}

