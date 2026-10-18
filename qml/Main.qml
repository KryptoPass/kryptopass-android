import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Controls.Material
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
import "vendor/kirigami-addons/formcard" as FormCard

Kirigami.ApplicationWindow {
    id: appWindow
    width: 430
    height: 860
    visible: true
    title: "KryptoPass"
    font.family: "Roboto"
    font.pixelSize: 14
    property var store: Backend.state
    property var roots: ["VAULT", "KEY_LIST", "TOOLS", "SETTINGS"]
    property bool locked: pageStack.currentItem?.route === "LOCKED"
    property bool darkTheme: store.settings?.theme === 2 || ((store.settings?.theme || 0) === 0 && (store.systemDark === true || (store.systemDark === undefined && Qt.styleHints.colorScheme === Qt.Dark)))
    readonly property SystemPalette systemPalette: SystemPalette { colorGroup: SystemPalette.Active }
    readonly property QtObject uiColors: QtObject {
        readonly property color background: systemPalette.window
        readonly property color bar: appWindow.palette.toolTipBase
        readonly property color nav: systemPalette.alternateBase
        readonly property color card: systemPalette.base
        readonly property color tile: systemPalette.base
        readonly property color text: systemPalette.windowText
        readonly property color secondary: systemPalette.placeholderText
        readonly property color badge: systemPalette.midlight
        readonly property color badgeText: appWindow.palette.brightText
        readonly property color accent: systemPalette.highlight
        readonly property color outline: systemPalette.mid
    }
    Material.theme: store.settings?.theme === 2 ? Material.Dark : store.settings?.theme === 1 ? Material.Light : Material.System
    Material.accent: uiColors.accent
    Kirigami.Theme.colorSet: Kirigami.Theme.Window

    function pageTitle(route) { return (store.pages || []).find(p => p.id === route)?.title || route }
    function entry(id) { return (store.entries || []).find(e => e.id === id) }
    function kind(id) { return (store.kinds || []).find(k => k.id === id) || store.kinds?.[0] }
    function folder(id) { return (store.folders || []).find(f => f.id === id) }
    function folderPath(id) {
        let names = [], visited = [], current = folder(id)
        while (current && !visited.includes(current.id)) { names.unshift(current.name); visited.push(current.id); current = folder(current.parent) }
        return names.join(" / ") || "Raíz"
    }
    function preview() { showPassiveNotification("Vista previa: operación simulada.") }
    function copyText(text, label) {
        if (text && text.length > 0) Backend.copyToClipboard(text)
        showPassiveNotification(label ? ("Copiado: " + label) : "Copiado al portapapeles")
    }
    function run(action, args) {
        const ok = Backend.command(action, args || {})
        if (!ok) showPassiveNotification(Backend.error || "No se pudo aplicar la operación.")
        return ok
    }
    function open(route, reference, context, target) {
        if (locked && route !== "LOCKED") return
        let component = utilityComponent
        if (route === "VAULT") component = vaultComponent
        else if (["ENTRY_DETAIL", "ENTRY_EDITOR", "VERSION_DETAIL"].includes(route)) component = entryComponent
        else if (["FOLDERS", "FOLDER_EDITOR", "MOVE_ENTRY", "MOVE_FOLDER", "APPEARANCE", "RECIPIENTS"].includes(route)) component = organizationComponent
        else if (["KEY_LIST", "KEY_DETAIL", "KEY_OPERATION", "CONTACTS", "CONTACT_LINK", "CONTACT_EDITOR"].includes(route)) component = keyComponent
        else if (["TOOLS", "PASSWORD_GENERATOR", "IMPORT", "IMPORT_REVIEW", "BACKUP", "RESTORE", "RESTORE_REVIEW", "BROWSER", "BROWSER_PAIRING", "BROWSER_ACCESS", "FILE_PICKER"].includes(route)) component = toolsComponent
        else if (["SETTINGS", "ABOUT", "SHORTCUTS", "ONLINE", "LOCKED", "ERROR", "EMPTY"].includes(route)) component = settingsComponent
        else if (["HISTORY", "ACTIVITY", "QR"].includes(route)) component = historyComponent
        pageStack.push(component, { app: appWindow, route: route, reference: reference || "", context: context || "", target: target || null })
    }
    function root(route) {
        if (locked) return
        if (pageStack.currentItem?.dirty) { pendingRoot = route; discard.open(); return }
        pageStack.clear(); open(route)
    }
    property string pendingRoot: ""
    function back() {
        if (pageStack.currentItem?.editing && pageStack.currentItem?.route !== "ENTRY_EDITOR") {
            if (pageStack.currentItem?.dirty) { pendingRoot = ""; discard.open() }
            else pageStack.currentItem.editing = false
            return
        }
        if (pageStack.currentItem?.dirty) { pendingRoot = ""; discard.open() }
        else if (pageStack.depth > 1) pageStack.pop()
    }
    function chooseType(target) { typeSheet.target = target || null; typeSheet.open() }
    function confirmAction(text, callback) { confirmDialog.title = text; confirmDialog.callback = callback; confirmDialog.open() }
    Component.onCompleted: open("VAULT")
    pageStack.columnView.columnResizeMode: Kirigami.ColumnView.SingleColumn

    pageStack.globalToolBar.style: Kirigami.ApplicationHeaderStyle.None
    header: QQC2.Control {
        topPadding: appWindow.SafeArea.margins.top
        implicitHeight: 64 + topPadding
        background: Rectangle { color: appWindow.uiColors.bar }
        contentItem: ColumnLayout {
            spacing: 0
            RowLayout {
                Layout.fillWidth: true
                Layout.preferredHeight: 64
                spacing: 4
                QQC2.ToolButton {
                    visible: appWindow.pageStack.depth > 1 || !!(appWindow.pageStack.currentItem?.editing && appWindow.pageStack.currentItem?.route !== "ENTRY_EDITOR")
                    Layout.preferredWidth: 48
                    Layout.leftMargin: 4
                    icon.name: "kp-back"
                    icon.color: appWindow.uiColors.text
                    text: "Volver"
                    display: QQC2.AbstractButton.IconOnly
                    onClicked: appWindow.back()
                }
                QQC2.Label {
                    Layout.fillWidth: true
                    Layout.leftMargin: (appWindow.pageStack.depth > 1 || !!(appWindow.pageStack.currentItem?.editing && appWindow.pageStack.currentItem?.route !== "ENTRY_EDITOR")) ? 0 : 20
                    text: appWindow.pageStack.currentItem?.title || appWindow.pageTitle(appWindow.pageStack.currentItem?.route || "VAULT")
                    color: appWindow.uiColors.text
                    font.pixelSize: 22
                    elide: Text.ElideRight
                }
                QQC2.ToolButton { visible: appWindow.pageStack.currentItem?.route === "VAULT"; icon.name: "kp-add"; icon.color: appWindow.uiColors.text; text: "Nuevo elemento"; display: QQC2.AbstractButton.IconOnly; implicitWidth: 48; onClicked: appWindow.chooseType(appWindow.pageStack.currentItem) }
                QQC2.ToolButton { visible: appWindow.roots.includes(appWindow.pageStack.currentItem?.route); icon.name: "kp-lock"; icon.color: appWindow.uiColors.text; text: "Bloquear"; display: QQC2.AbstractButton.IconOnly; implicitWidth: 48; onClicked: appWindow.open("LOCKED") }
            }
        }
    }
    footer: Kirigami.NavigationTabBar {
        id: navigation
        visible: !appWindow.locked && appWindow.roots.includes(appWindow.pageStack.currentItem?.route)
        implicitHeight: 64 + bottomPadding
        leftPadding: 8 + appWindow.SafeArea.margins.left
        rightPadding: 8 + appWindow.SafeArea.margins.right
        background: Rectangle { color: appWindow.uiColors.nav }
        tabGroup.buttons: contentItem.children.filter(child => child instanceof QQC2.AbstractButton)
        Repeater {
            model: [{route:"VAULT",label:"Bóveda",icon:"kp-shield"},{route:"KEY_LIST",label:"Claves",icon:"kp-key"},{route:"TOOLS",label:"Herramientas",icon:"kp-tools"},{route:"SETTINGS",label:"Ajustes",icon:"kp-settings"}]
            delegate: Kirigami.NavigationTabButton {
                id: tab
                required property var modelData
                parent: navigation.contentItem
                Layout.fillWidth: true
                Layout.fillHeight: true
                padding: 0
                topPadding: 0
                bottomPadding: 0
                leftPadding: 0
                rightPadding: 0
                topInset: 0
                bottomInset: 0
                leftInset: 0
                rightInset: 0
                text: modelData.label
                checked: appWindow.pageStack.currentItem?.route === modelData.route
                onClicked: appWindow.root(modelData.route)
                background: Item {}
                contentItem: Item {
                    Column {
                        anchors.centerIn: parent
                        spacing: 2
                        Rectangle {
                            anchors.horizontalCenter: parent.horizontalCenter
                            width: 56
                            height: 28
                            radius: 14
                            color: tab.checked ? appWindow.uiColors.badge : "transparent"
                            Kirigami.Icon {
                                anchors.centerIn: parent
                                width: 22
                                height: 22
                                source: tab.modelData.icon
                                isMask: true
                                color: tab.checked ? appWindow.uiColors.badgeText : appWindow.uiColors.text
                            }
                        }
                        QQC2.Label {
                            anchors.horizontalCenter: parent.horizontalCenter
                            text: tab.text
                            color: tab.checked ? appWindow.uiColors.badgeText : appWindow.uiColors.text
                            font.pixelSize: 11
                            font.weight: tab.checked ? Font.DemiBold : Font.Normal
                        }
                    }
                }
            }
        }
    }
    Kirigami.OverlaySheet {
        id: typeSheet
        property var target: null
        title: "Nuevo elemento"
        parent: appWindow.overlay
        contentItem: ColumnLayout {
            Repeater {
                model: appWindow.store.kinds || []
                delegate: FormCard.FormButtonDelegate {
                    required property var modelData
                    text: modelData.title
                    icon.name: modelData.icon
                    onClicked: { typeSheet.close(); appWindow.open("ENTRY_EDITOR", "new", modelData.id, typeSheet.target) }
                }
            }
        }
    }
    Kirigami.PromptDialog {
        id: discard
        title: "¿Descartar los cambios?"
        subtitle: "Los cambios de este formulario no se han guardado."
        standardButtons: Kirigami.Dialog.NoButton
        customFooterActions: [
            Kirigami.Action { text: "Seguir editando"; onTriggered: discard.close() },
            Kirigami.Action { text: "Descartar"; icon.name: "edit-delete"; onTriggered: {
                discard.close()
                if (appWindow.pendingRoot) {
                    const route = appWindow.pendingRoot
                    appWindow.pendingRoot = ""
                    appWindow.pageStack.clear()
                    appWindow.open(route)
                } else if (appWindow.pageStack.currentItem?.editing && appWindow.pageStack.currentItem?.route !== "ENTRY_EDITOR") {
                    appWindow.pageStack.currentItem.editing = false
                } else {
                    appWindow.pageStack.pop()
                }
            } }
        ]
    }
    Kirigami.PromptDialog {
        id: confirmDialog
        property var callback
        subtitle: "Confirma esta acción de la vista previa."
        standardButtons: Kirigami.Dialog.Ok | Kirigami.Dialog.Cancel
        onAccepted: if (callback) callback()
    }
    Connections { target: Backend; function onErrorChanged() { if (Backend.error) appWindow.showPassiveNotification(Backend.error) } }
    Shortcut { sequence: "Alt+Left"; onActivated: appWindow.back() }
    Shortcut { sequence: "Ctrl+N"; enabled: !appWindow.locked; onActivated: appWindow.chooseType() }
    Component { id: vaultComponent; VaultPage {} }
    Component { id: entryComponent; EntryPage {} }
    Component { id: organizationComponent; OrganizationPage {} }
    Component { id: keyComponent; KeyPage {} }
    Component { id: toolsComponent; ToolsPage {} }
    Component { id: settingsComponent; SettingsPage {} }
    Component { id: historyComponent; HistoryPage {} }
    Component { id: utilityComponent; UtilityPage {} }
}
