import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

QQC2.Popup {
    id: root
    property var app: (typeof appWindow !== "undefined") ? appWindow : null
    property var target: null

    parent: app ? app.overlay : null
    x: 0
    y: parent ? (parent.height - implicitHeight) : 0
    width: parent ? parent.width : 400
    implicitHeight: Math.min(parent ? (parent.height * 0.82) : 600, sheetColumn.implicitHeight + 24)

    modal: true
    focus: true
    closePolicy: QQC2.Popup.CloseOnEscape | QQC2.Popup.CloseOnPressOutside
    padding: 0
    topPadding: 0
    bottomPadding: 0
    leftPadding: 0
    rightPadding: 0

    background: Rectangle {
        color: (app && app.darkTheme) ? "#1c1b1f" : "#ffffff"
        topLeftRadius: 28
        topRightRadius: 28
        bottomLeftRadius: 0
        bottomRightRadius: 0
        border.width: (app && app.darkTheme) ? 1 : 0
        border.color: "#2c2c32"
    }

    QQC2.Overlay.modal: Rectangle {
        color: "#66000000"
        Behavior on opacity { NumberAnimation { duration: 180 } }
    }

    enter: Transition {
        NumberAnimation {
            property: "y"
            from: root.parent ? root.parent.height : 800
            to: root.parent ? (root.parent.height - root.implicitHeight) : 200
            duration: 260
            easing.type: Easing.OutCubic
        }
    }

    exit: Transition {
        NumberAnimation {
            property: "y"
            to: root.parent ? root.parent.height : 800
            duration: 200
            easing.type: Easing.InCubic
        }
    }

    readonly property var kindDetails: [
        {
            id: "LOGIN",
            title: "Inicio de sesión",
            desc: "Usuario, contraseña y sitios web",
            icon: "kp-login",
            color: "#3b82f6"
        },
        {
            id: "NOTE",
            title: "Nota segura",
            desc: "Texto enriquecido y notas con Markdown",
            icon: "kp-note",
            color: "#f59e0b"
        },
        {
            id: "CARD",
            title: "Tarjeta de pago",
            desc: "Crédito, débito, CVV y código PIN",
            icon: "kp-card",
            color: "#10b981"
        },
        {
            id: "TOTP",
            title: "Autenticador TOTP",
            desc: "Generador de códigos temporales de 2 factores (2FA)",
            icon: "kp-totp",
            color: "#8b5cf6"
        },
        {
            id: "IDENTITY",
            title: "Identidad",
            desc: "DNI, pasaporte, dirección y datos personales",
            icon: "kp-identity",
            color: "#06b6d4"
        },
        {
            id: "WIFI",
            title: "Red Wi-Fi",
            desc: "Nombre SSID, clave de seguridad y cifrado",
            icon: "kp-wifi",
            color: "#6366f1"
        },
        {
            id: "SSH",
            title: "Clave SSH",
            desc: "Claves públicas, privadas y host de servidor",
            icon: "kp-ssh",
            color: "#14b8a6"
        },
        {
            id: "LICENSE",
            title: "Licencia de software",
            desc: "Claves de activación y datos de licencia",
            icon: "kp-license",
            color: "#f97316"
        },
        {
            id: "CUSTOM",
            title: "Secreto personalizado",
            desc: "Campos flexibles adaptados a tu necesidad",
            icon: "kp-custom",
            color: "#64748b"
        }
    ]

    contentItem: ColumnLayout {
        id: sheetColumn
        spacing: 0

        // Drag Handle Indicator
        Rectangle {
            Layout.alignment: Qt.AlignHCenter
            Layout.topMargin: 12
            Layout.bottomMargin: 8
            implicitWidth: 36
            implicitHeight: 4
            radius: 2
            color: (app && app.darkTheme) ? "#48474e" : "#cac4d0"
        }

        // Header
        RowLayout {
            Layout.fillWidth: true
            Layout.leftMargin: 20
            Layout.rightMargin: 12
            Layout.topMargin: 4
            Layout.bottomMargin: 12
            spacing: 8

            ColumnLayout {
                Layout.fillWidth: true
                spacing: 2

                QQC2.Label {
                    text: "Nuevo elemento"
                    font.pixelSize: 20
                    font.weight: Font.Bold
                    color: (app && app.uiColors) ? app.uiColors.text : "#000000"
                }

                QQC2.Label {
                    text: "¿Qué deseas guardar en tu bóveda?"
                    font.pixelSize: 13
                    color: (app && app.uiColors) ? app.uiColors.secondary : "#666666"
                }
            }

            QQC2.ToolButton {
                implicitWidth: 40
                implicitHeight: 40
                display: QQC2.AbstractButton.IconOnly
                icon.name: "dialog-close"
                icon.color: (app && app.uiColors) ? app.uiColors.secondary : "#666666"
                background: Rectangle {
                    radius: 20
                    color: parent.pressed ? ((app && app.darkTheme) ? "#2c2c34" : "#e5e4ed") : "transparent"
                }
                onClicked: root.close()
            }
        }

        // Divider
        Rectangle {
            Layout.fillWidth: true
            implicitHeight: 1
            color: (app && app.darkTheme) ? "#2c2c32" : "#ecebf2"
        }

        // Scrollable List of Kinds
        QQC2.ScrollView {
            Layout.fillWidth: true
            Layout.fillHeight: true
            Layout.topMargin: 8
            Layout.bottomMargin: 12
            clip: true
            QQC2.ScrollBar.vertical.policy: QQC2.ScrollBar.AsNeeded

            ColumnLayout {
                width: root.width - 32
                anchors.horizontalCenter: parent.horizontalCenter
                spacing: 10

                Repeater {
                    model: root.kindDetails

                    delegate: Rectangle {
                        id: kindCard
                        required property var modelData
                        Layout.fillWidth: true
                        implicitHeight: itemRow.implicitHeight + 20
                        radius: 16
                        color: kindMouse.pressed ? ((app && app.darkTheme) ? "#2a2932" : "#edeaf5") : ((app && app.darkTheme) ? "#201f25" : "#f6f5fb")
                        border.width: 1
                        border.color: (app && app.darkTheme) ? "#2c2b33" : "#e8e7ef"

                        Behavior on color { ColorAnimation { duration: 100 } }

                        RowLayout {
                            id: itemRow
                            anchors.fill: parent
                            anchors.leftMargin: 14
                            anchors.rightMargin: 14
                            spacing: 14

                            // Icon Container
                            Rectangle {
                                implicitWidth: 46
                                implicitHeight: 46
                                radius: 14
                                color: {
                                    const c = Qt.color(kindCard.modelData.color)
                                    return Qt.rgba(c.r, c.g, c.b, 0.16)
                                }

                                Kirigami.Icon {
                                    anchors.centerIn: parent
                                    source: kindCard.modelData.icon
                                    implicitWidth: 24
                                    implicitHeight: 24
                                    isMask: true
                                    color: kindCard.modelData.color
                                }
                            }

                            // Texts
                            ColumnLayout {
                                Layout.fillWidth: true
                                spacing: 2

                                QQC2.Label {
                                    text: kindCard.modelData.title
                                    font.pixelSize: 15
                                    font.weight: Font.DemiBold
                                    color: (app && app.uiColors) ? app.uiColors.text : "#000000"
                                }

                                QQC2.Label {
                                    text: kindCard.modelData.desc
                                    font.pixelSize: 12
                                    color: (app && app.uiColors) ? app.uiColors.secondary : "#666666"
                                    Layout.fillWidth: true
                                    elide: Text.ElideRight
                                }
                            }

                            Kirigami.Icon {
                                source: "kp-chevron-right"
                                implicitWidth: 16
                                implicitHeight: 16
                                isMask: true
                                color: (app && app.uiColors) ? app.uiColors.secondary : "#888888"
                            }
                        }

                        MouseArea {
                            id: kindMouse
                            anchors.fill: parent
                            onClicked: {
                                const kindId = kindCard.modelData.id
                                const tgt = root.target
                                root.close()
                                if (app) app.open("ENTRY_EDITOR", "new", kindId, tgt)
                            }
                        }
                    }
                }
            }
        }
    }
}
