import QtQuick
import org.kde.kirigami as Kirigami
Kirigami.Chip {
    id: chip
    required property var app
    closable: false
    iconMask: true
    implicitHeight: 32
    font.pixelSize: 14
    font.weight: Font.Medium
    Kirigami.Theme.textColor: app.uiColors.text
    icon.color: app.uiColors.accent
    background: Rectangle {
        radius: 8
        color: chip.checked ? app.uiColors.badge : "transparent"
        border.width: chip.checked ? 0 : 1
        border.color: app.uiColors.outline
    }
}
