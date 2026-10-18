import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Rectangle {
    id: root
    property var app: (typeof appWindow !== "undefined") ? appWindow : null
    property string label: ""
    property string value: ""
    property bool secret: false
    property bool multiline: false
    property bool revealed: false
    signal copyClicked()

    Layout.fillWidth: true
    implicitHeight: Math.max(68, contentLayout.implicitHeight + 24)
    radius: 14
    color: (app && app.uiColors) ? app.uiColors.card : "#ffffff"
    border.width: (app && app.darkTheme) ? 0 : 1
    border.color: "#e2e1e9"

    RowLayout {
        id: contentLayout
        anchors.left: parent.left
        anchors.right: parent.right
        anchors.leftMargin: 16
        anchors.rightMargin: 6
        anchors.verticalCenter: parent.verticalCenter
        spacing: 8

        ColumnLayout {
            Layout.fillWidth: true
            spacing: 4

            QQC2.Label {
                text: root.label
                font.pixelSize: 12
                font.weight: Font.Medium
                color: app.uiColors.secondary
                Layout.fillWidth: true
                elide: Text.ElideRight
            }

            QQC2.Label {
                id: valueLabel
                text: root.secret && !root.revealed ? "••••••••••••" : (root.value.length > 0 ? root.value : "—")
                font.pixelSize: 16
                font.family: root.secret && !root.revealed ? "Monospace" : ""
                font.letterSpacing: root.secret && !root.revealed ? 2 : 0
                color: app.uiColors.text
                wrapMode: Text.Wrap
                textFormat: Text.PlainText
                Layout.fillWidth: true
            }
        }

        RowLayout {
            spacing: 2
            QQC2.ToolButton {
                visible: root.secret
                implicitWidth: 44
                implicitHeight: 44
                icon.name: root.revealed ? "kp-eye-off" : "kp-eye"
                icon.color: app.uiColors.text
                icon.width: 22
                icon.height: 22
                display: QQC2.AbstractButton.IconOnly
                onClicked: root.revealed = !root.revealed
            }

            QQC2.ToolButton {
                implicitWidth: 44
                implicitHeight: 44
                icon.name: "kp-copy"
                icon.color: app.uiColors.text
                icon.width: 22
                icon.height: 22
                display: QQC2.AbstractButton.IconOnly
                onClicked: {
                    root.copyClicked()
                    app.copyText(root.value, root.label)
                }
            }
        }
    }
}
