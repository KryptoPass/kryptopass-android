import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Rectangle {
    id: root
    property var app: (typeof appWindow !== "undefined") ? appWindow : null
    property string text: ""
    property string iconSource: ""
    property color iconColor: (app && app.uiColors) ? app.uiColors.accent : "#3daee9"
    signal clicked()

    implicitHeight: 34
    implicitWidth: chipRow.implicitWidth + 24
    radius: 8
    color: mouseArea.pressed ? ((app && app.darkTheme) ? "#323236" : "#e5e4ea") : "transparent"
    border.width: 1
    border.color: (app && app.uiColors) ? app.uiColors.outline : "#cccccc"
    Behavior on color { ColorAnimation { duration: 120 } }

    RowLayout {
        id: chipRow
        anchors.centerIn: parent
        spacing: 8

        Kirigami.Icon {
            visible: root.iconSource.length > 0
            implicitWidth: 18
            implicitHeight: 18
            source: root.iconSource
            isMask: true
            color: root.iconColor
        }

        QQC2.Label {
            text: root.text
            font.pixelSize: 13
            font.weight: Font.Medium
            color: (app && app.uiColors) ? app.uiColors.text : Kirigami.Theme.textColor
        }
    }

    MouseArea {
        id: mouseArea
        anchors.fill: parent
        onClicked: root.clicked()
    }
}
