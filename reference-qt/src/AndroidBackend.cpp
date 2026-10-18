#include "AndroidBackend.h"
#include <QFile>
#include <QJsonDocument>
#include <QJsonObject>
#include <QUuid>
#include <QGuiApplication>
#include <QClipboard>
#include <QStyleHints>
#include <QPalette>
#include <QPointer>
#ifdef Q_OS_ANDROID
#include <QJniObject>
#include <QJniEnvironment>
#endif

namespace {
#ifdef Q_OS_ANDROID
QPointer<AndroidBackend> activeBackend;
void systemAppearanceChanged(JNIEnv *, jclass) {
    if (activeBackend) {
        QMetaObject::invokeMethod(activeBackend, [] {
            if (activeBackend) activeBackend->command("snapshot");
        }, Qt::QueuedConnection);
    }
}
#endif
void applyAppearance(const QVariantMap &state) {
    const int theme = state.value("settings").toMap().value("theme").toInt();
    const bool systemDark = state.value("systemDark", QGuiApplication::styleHints()->colorScheme() == Qt::ColorScheme::Dark).toBool();
    const bool dark = theme == 2 || (theme == 0 && systemDark);
    QGuiApplication::styleHints()->setColorScheme(dark ? Qt::ColorScheme::Dark : Qt::ColorScheme::Light);
    QPalette palette;
    const QColor text(dark ? "#eff0f1" : "#232629");
    palette.setColor(QPalette::Window, QColor(dark ? "#000000" : "#faf9fd"));
    palette.setColor(QPalette::Base, QColor(dark ? "#252528" : "#ffffff"));
    palette.setColor(QPalette::AlternateBase, QColor(dark ? "#3b3b40" : "#e9e7ec"));
    palette.setColor(QPalette::Button, QColor(dark ? "#252528" : "#eeedf2"));
    for (auto role : {QPalette::WindowText, QPalette::Text, QPalette::ButtonText, QPalette::ToolTipText}) palette.setColor(role, text);
    palette.setColor(QPalette::PlaceholderText, QColor(dark ? "#d4d5de" : "#46464f"));
    palette.setColor(QPalette::Mid, QColor(dark ? "#46474f" : "#797981"));
    palette.setColor(QPalette::Midlight, QColor(dark ? "#41485c" : "#dce2f9"));
    palette.setColor(QPalette::BrightText, QColor(dark ? "#e0e3f8" : "#30384e"));
    for (auto role : {QPalette::WindowText, QPalette::Text, QPalette::ButtonText})
        palette.setColor(QPalette::Disabled, role, QColor(dark ? "#96969e" : "#777780"));
    palette.setColor(QPalette::Highlight, QColor("#3b7bff"));
    palette.setColor(QPalette::HighlightedText, QColor("#ffffff"));
    palette.setColor(QPalette::Link, QColor("#3b7bff"));
    palette.setColor(QPalette::ToolTipBase, QColor(dark ? "#17171a" : "#f3f1f6"));
    QGuiApplication::setPalette(palette);
}
}

AndroidBackend::AndroidBackend(QObject *parent) : QObject(parent) {
#ifdef Q_OS_ANDROID
    activeBackend = this;
    const JNINativeMethod methods[] = {
        {"systemAppearanceChanged", "()V", reinterpret_cast<void *>(systemAppearanceChanged)}
    };
    QJniEnvironment environment;
    if (environment.registerNativeMethods("org/kryptopass/android/KotlinBackend", methods, 1))
        QJniObject::callStaticMethod<void>("org/kryptopass/android/KotlinBackend", "setNativeReady", "()V");
    command("snapshot");
#else
    QFile fixture(":/qt/qml/org/kryptopass/mobile/android/assets/preview.json");
    if (fixture.open(QIODevice::ReadOnly)) accept(fixture.readAll());
    else { m_error = tr("No se pudieron cargar los datos de ejemplo."); emit errorChanged(); }
#endif
}

bool AndroidBackend::accept(const QByteArray &json) {
    QJsonParseError parseError;
    const auto doc = QJsonDocument::fromJson(json, &parseError);
    if (parseError.error != QJsonParseError::NoError || !doc.isObject() || doc.object().contains("error")) {
        m_error = doc.object().value("error").toString(tr("Respuesta inválida del backend Kotlin."));
        emit errorChanged();
        return false;
    }
    m_state = doc.object().toVariantMap();
    applyAppearance(m_state);
    m_error.clear(); emit errorChanged(); emit stateChanged();
    return true;
}

bool AndroidBackend::command(const QString &action, const QVariantMap &arguments) {
#ifdef Q_OS_ANDROID
    const auto name = QJniObject::fromString(action);
    const auto payload = QJniObject::fromString(QString::fromUtf8(QJsonDocument(QJsonObject::fromVariantMap(arguments)).toJson(QJsonDocument::Compact)));
    const auto response = QJniObject::callStaticObjectMethod(
        "org/kryptopass/android/KotlinBackend", "dispatch",
        "(Ljava/lang/String;Ljava/lang/String;)Ljava/lang/String;",
        name.object<jstring>(), payload.object<jstring>());
    QJniEnvironment env;
    if (env->ExceptionCheck()) {
        env->ExceptionClear(); // Do not print payloads or exception contents containing fields.
        m_error = tr("No se pudo ejecutar la operación en Kotlin."); emit errorChanged(); return false;
    }
    return accept(response.toString().toUtf8());
#else
    // Desktop preview only. Android always dispatches to Kotlin above.
    auto entries = m_state.value("entries").toList();
    auto folders = m_state.value("folders").toList();
    auto update = [&](QVariantList &list, const QString &id, auto fn) {
        for (auto &item : list) { auto value = item.toMap(); if (value.value("id") == id) { fn(value); item = value; return; } }
    };
    const auto id = arguments.value("id").toString();
    if (action == "saveEntry") {
        auto entry = arguments.value("entry").toMap();
        if (entry.value("title").toString().trimmed().isEmpty()) return false;
        if (entry.value("id").toString().isEmpty() || entry.value("id") == "new") {
            entry["id"] = QUuid::createUuid().toString(QUuid::WithoutBraces); entries.append(entry);
        } else update(entries, entry.value("id").toString(), [&](auto &value) { value = entry; });
    } else if (action == "favorite" || action == "trash") {
        const auto field = action == "favorite" ? "favorite" : "trashed";
        update(entries, id, [&](auto &value) { value[field] = !value.value(field).toBool(); });
    } else if (action == "moveEntry") {
        update(entries, id, [&](auto &value) { value["folder"] = arguments.value("folder"); });
    } else if (action == "saveFolder") {
        auto folder = arguments.value("folder").toMap();
        if (folder.value("name").toString().trimmed().isEmpty()) return false;
        if (folder.value("id").toString().isEmpty() || folder.value("id") == "new") { folder["id"] = QUuid::createUuid().toString(); folders.append(folder); }
        else update(folders, folder.value("id").toString(), [&](auto &value) { value = folder; });
    } else if (action == "deleteFolder") {
        for (qsizetype i = folders.size() - 1; i >= 0; --i) if (folders[i].toMap().value("id") == id) folders.removeAt(i);
        for (auto &item : entries) { auto v = item.toMap(); if (v.value("folder") == id) v["folder"] = ""; item = v; }
        for (auto &item : folders) { auto v = item.toMap(); if (v.value("parent") == id) v["parent"] = ""; item = v; }
    } else if (action == "settings") {
        m_state["settings"] = arguments;
        applyAppearance(m_state);
    } else if (action == "selectFile") m_state["selectedFile"] = arguments.value("file");
    else if (action == "recipients") m_state["selectedKeys"] = arguments.value("keys");
    else if (action != "snapshot") { m_error = tr("Operación desconocida."); emit errorChanged(); return false; }
    m_state["entries"] = entries; m_state["folders"] = folders;
    emit stateChanged(); return true;
#endif
}

void AndroidBackend::copyToClipboard(const QString &text) {
    if (auto *cb = QGuiApplication::clipboard()) {
        cb->setText(text);
    }
}
