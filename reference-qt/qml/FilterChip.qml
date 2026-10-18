import QtQuick
import org.kde.kirigami as Kirigami

Kirigami.Chip {
    id: chip
    property var app: (typeof appWindow !== "undefined") ? appWindow : null
    closable: false
    iconMask: true
    implicitHeight: 32
    font.pixelSize: 13
    font.weight: Font.Medium
    Kirigami.Theme.textColor: (app && app.uiColors) ? app.uiColors.text : Kirigami.Theme.textColor
    icon.color: (app && app.uiColors) ? app.uiColors.accent : Kirigami.Theme.highlightColor
    background: Rectangle {
        radius: 8
        color: chip.checked ? ((app && app.uiColors) ? app.uiColors.badge : Kirigami.Theme.highlightColor) : "transparent"
        border.width: chip.checked ? 0 : 1
        border.color: (app && app.uiColors) ? app.uiColors.outline : "#cccccc"
    }
}
