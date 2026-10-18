import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

ColumnLayout {
    id: root
    property var app: null
    property var field: ({})
    property string label: field?.label || ""
    property string value: field?.value !== undefined ? (field.value || "") : ""
    property bool secret: field?.secret || false
    property bool multiline: field?.multiline || false
    property bool revealed: false
    property string placeholder: ""
    signal edited(string text)

    Layout.fillWidth: true
    spacing: 0

    readonly property bool isDark: app ? app.darkTheme : (Kirigami.Theme.colorSet === Kirigami.Theme.Window && Kirigami.Theme.textColor.r > 0.5)
    readonly property color textColor: app ? app.uiColors.text : Kirigami.Theme.textColor
    readonly property color secondaryColor: app ? app.uiColors.secondary : Kirigami.Theme.disabledTextColor
    readonly property color accentColor: app ? app.uiColors.accent : Kirigami.Theme.highlightColor
    readonly property color containerBg: isDark ? "#202024" : "#ffffff"
    readonly property color normalBorder: isDark ? "#3f3f46" : "#cac4d0"

    readonly property bool hasFocus: singleField.activeFocus || (root.multiline && multiField.activeFocus)

    Rectangle {
        id: container
        Layout.fillWidth: true
        implicitHeight: root.multiline ? Math.max(120, multiLayout.implicitHeight + 20) : 58
        radius: 12
        color: root.containerBg
        border.width: root.hasFocus ? 2 : 1
        border.color: root.hasFocus ? root.accentColor : root.normalBorder
        Behavior on border.color { ColorAnimation { duration: 120 } }

        ColumnLayout {
            id: multiLayout
            anchors.fill: parent
            anchors.leftMargin: 16
            anchors.rightMargin: root.secret ? 6 : 16
            anchors.topMargin: 8
            anchors.bottomMargin: 8
            spacing: 2

            // Caption label
            QQC2.Label {
                visible: root.label.length > 0
                text: root.label
                font.pixelSize: 11
                font.weight: Font.Medium
                color: root.hasFocus ? root.accentColor : root.secondaryColor
                Layout.fillWidth: true
                elide: Text.ElideRight
            }

            // Single line text input
            RowLayout {
                visible: !root.multiline
                Layout.fillWidth: true
                Layout.fillHeight: true
                spacing: 4

                QQC2.TextField {
                    id: singleField
                    Layout.fillWidth: true
                    Layout.fillHeight: true
                    verticalAlignment: TextInput.AlignVCenter
                    font.pixelSize: 15
                    color: root.textColor
                    placeholderText: (!root.label && singleField.text.length === 0) ? root.placeholder : ""
                    placeholderTextColor: root.secondaryColor
                    text: root.value
                    echoMode: (root.secret && !root.revealed) ? TextInput.Password : TextInput.Normal
                    background: null
                    leftPadding: 0
                    rightPadding: 0
                    topPadding: 0
                    bottomPadding: 0
                    onTextEdited: root.edited(text)
                }

                QQC2.ToolButton {
                    visible: root.secret
                    Layout.preferredWidth: 36
                    Layout.preferredHeight: 36
                    icon.name: root.revealed ? "kp-eye-off" : "kp-eye"
                    icon.color: root.secondaryColor
                    icon.width: 22
                    icon.height: 22
                    display: QQC2.AbstractButton.IconOnly
                    background: Rectangle {
                        color: parent.pressed ? (root.isDark ? "#333338" : "#e4e3ec") : "transparent"
                        radius: 18
                    }
                    onClicked: root.revealed = !root.revealed
                }
            }

            // Multiline text input
            QQC2.ScrollView {
                id: scrollView
                visible: root.multiline
                Layout.fillWidth: true
                Layout.fillHeight: true
                QQC2.ScrollBar.vertical.policy: QQC2.ScrollBar.AsNeeded

                QQC2.TextArea {
                    id: multiField
                    width: scrollView.width
                    font.pixelSize: 14
                    color: root.textColor
                    placeholderText: (!root.label && multiField.text.length === 0) ? root.placeholder : ""
                    placeholderTextColor: root.secondaryColor
                    text: root.value
                    wrapMode: TextEdit.Wrap
                    background: null
                    leftPadding: 0
                    rightPadding: 0
                    topPadding: 0
                    bottomPadding: 0
                    onTextChanged: if (activeFocus) root.edited(text)
                }
            }
        }
    }
}
