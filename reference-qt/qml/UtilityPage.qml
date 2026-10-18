import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
import "vendor/kirigami-addons/formcard" as FormCard
Kirigami.ScrollablePage {
    id: page
    required property var app
    property string route
    property string reference: ""
    property string context: ""
    property var target
    onBackRequested: event => { event.accepted = true; app.back() }
    title: app.pageTitle(route)
    ColumnLayout {
        spacing: Kirigami.Units.largeSpacing
        FormCard.FormHeader { title: route === "LOCKED" ? "Vista previa bloqueada" : route === "SETTINGS" ? "Apariencia" : "Próximo módulo" }
        AppCard {
            app: page.app
            FormCard.FormTextDelegate { text: route === "LOCKED" ? "Bloqueo de muestra" : "Migración por módulos"; description: route === "LOCKED" ? "Solo demuestra la navegación; no protege datos reales." : "Bóveda, editor y carpetas usan Kirigami. Claves y Herramientas se migrarán en las próximas entregas."; descriptionItem.wrapMode: Text.Wrap }
            FormCard.FormButtonDelegate { visible: route === "LOCKED"; text: "Abrir vista previa"; icon.name: "wallet-open"; onClicked: app.back() }
            FormCard.FormComboBoxDelegate {
                visible: route === "SETTINGS"
                text: "Tema"
                model: ["Sistema", "Claro", "Oscuro"]
                currentIndex: app.store.settings?.theme || 0
                onActivated: index => app.run("settings", {theme: index, clipboard: 30})
            }
            FormCard.FormButtonDelegate { visible: route === "SETTINGS"; text: "Bloquear vista previa"; icon.name: "system-lock-screen"; onClicked: app.open("LOCKED") }
        }
    }
}
