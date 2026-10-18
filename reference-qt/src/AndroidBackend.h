#pragma once
#include <QObject>
#include <QVariantMap>

// The only interface QML uses to access Kotlin. Desktop is a fixture-only harness.
class AndroidBackend : public QObject {
    Q_OBJECT
    Q_PROPERTY(QVariantMap state READ state NOTIFY stateChanged)
    Q_PROPERTY(QString error READ error NOTIFY errorChanged)
public:
    explicit AndroidBackend(QObject *parent = nullptr);
    QVariantMap state() const { return m_state; }
    QString error() const { return m_error; }
    Q_INVOKABLE bool command(const QString &action, const QVariantMap &arguments = {});
    Q_INVOKABLE void copyToClipboard(const QString &text);
signals:
    void stateChanged();
    void errorChanged();
private:
    bool accept(const QByteArray &json);
    QVariantMap m_state;
    QString m_error;
};
