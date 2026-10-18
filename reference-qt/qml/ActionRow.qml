import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Rectangle {
    id: root
    property var app: (typeof appWindow !== "undefined") ? appWindow : null
    property string title: ""
    property string subtitle: ""
    property string iconSource: ""
    property color iconColor: (app && app.uiColors) ? app.uiColors.text : Kirigami.Theme.textColor
    signal clicked()

    Layout.fillWidth: true
    implicitHeight: Math.max(56, contentLayout.implicitHeight + 24)
    radius: 14
    color: mouseArea.pressed ? ((app && app.darkTheme) ? "#323236" : "#eeedf3") : ((app && app.uiColors) ? app.uiColors.card : "#ffffff")
    border.width: (app && app.darkTheme) ? 0 : 1
    border.color: "#e2e1e9"
    Behavior on color { ColorAnimation { duration: 120 } }

    RowLayout {
        id: contentLayout
        anchors.fill: parent
        anchors.leftMargin: 16
        anchors.rightMargin: 16
        spacing: 16

        Kirigami.Icon {
            visible: root.iconSource.length > 0
            implicitWidth: 24
            implicitHeight: 24
            source: root.iconSource
            isMask: true
            color: root.iconColor
        }

        ColumnLayout {
            Layout.fillWidth: true
            spacing: 2

            QQC2.Label {
                text: root.title
                font.pixelSize: 15
                font.weight: Font.Normal
                color: app.uiColors.text
                Layout.fillWidth: true
                elide: Text.ElideRight
            }

            QQC2.Label {
                visible: root.subtitle.length > 0
                text: root.subtitle
                font.pixelSize: 13
                color: app.uiColors.secondary
                Layout.fillWidth: true
                elide: Text.ElideRight
            }
        }

        Kirigami.Icon {
            implicitWidth: 20
            implicitHeight: 20
            source: "kp-chevron-right"
            isMask: true
            color: app.uiColors.secondary
        }
    }

    MouseArea {
        id: mouseArea
        anchors.fill: parent
        onClicked: root.clicked()
    }
}
