import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
Kirigami.AbstractCard {
    id: card
    required property var app
    required property var entry
    property string subtitle: ""
    Layout.fillWidth: true
    padding: 16
    clip: true
    implicitHeight: 80
    Accessible.name: entry.title
    background: Kirigami.ShadowedRectangle {
        color: app.uiColors.card
        radius: 12
        border.width: app.darkTheme ? 0 : 1
        border.color: "#dedde5"
        shadow.size: app.darkTheme ? 0 : 3
        shadow.yOffset: 1
        shadow.color: Qt.rgba(0, 0, 0, 0.08)
    }
    contentItem: RowLayout {
        spacing: 14
        KindBadge { app: card.app; entry: card.entry; kind: card.entry.kind }
        ColumnLayout {
            spacing: 2
            Layout.fillWidth: true
            QQC2.Label { Layout.fillWidth: true; text: card.entry.title; color: app.uiColors.text; font.pixelSize: 16; font.weight: Font.Medium; elide: Text.ElideRight }
            QQC2.Label { Layout.fillWidth: true; text: card.subtitle; color: app.uiColors.secondary; font.pixelSize: 12; elide: Text.ElideRight }
        }
        Kirigami.Icon {
            visible: card.entry.favorite || false
            source: "kp-star"
            color: app.uiColors.accent
            isMask: true
            Layout.preferredWidth: 24
            Layout.preferredHeight: 24
            Layout.alignment: Qt.AlignVCenter
            implicitWidth: 24
            implicitHeight: 24
        }
    }
}
