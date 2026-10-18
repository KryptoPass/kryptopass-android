import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Controls.Material
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Kirigami.ScrollablePage {
    id: page
    required property var app
    property string route: "HISTORY"
    property string reference: ""
    property string context: ""
    property var target: null

    readonly property var entry: app.entry(reference) || ({})

    title: {
        if (route === "ACTIVITY") return "Registro de actividad"
        if (route === "QR") return "Código QR"
        return "Historial de versiones"
    }

    onBackRequested: event => {
        event.accepted = true
        app.back()
    }

    topPadding: 16
    bottomPadding: 32
    leftPadding: 20
    rightPadding: 20
    verticalScrollBarPolicy: QQC2.ScrollBar.AlwaysOff

    ColumnLayout {
        width: page.width - page.leftPadding - page.rightPadding
        spacing: 16

        // ==========================================
        // 1. HISTORY SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "HISTORY"
            Layout.fillWidth: true
            spacing: 16

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: histInfoLayout.implicitHeight + 24
                radius: 12
                color: app.darkTheme ? "#132130" : "#eff6ff"
                border.width: 1
                border.color: "#60a5fa"

                RowLayout {
                    id: histInfoLayout
                    anchors.fill: parent
                    anchors.margins: 12
                    spacing: 12

                    Kirigami.Icon {
                        source: "kp-history"
                        implicitWidth: 22
                        implicitHeight: 22
                        isMask: true
                        color: "#3b82f6"
                    }

                    QQC2.Label {
                        Layout.fillWidth: true
                        text: "Historial de cambios guardados para \"" + (page.entry.title || "este elemento") + "\". Puedes consultar y restaurar cualquier versión anterior."
                        font.pixelSize: 13
                        wrapMode: Text.Wrap
                        color: app.uiColors.text
                    }
                }
            }

            Repeater {
                model: [
                    { title: "Versión 3 (Actual)", date: "16 de octubre de 2026 · 09:30", desc: "Modificado por Ana Martínez", current: true },
                    { title: "Versión 2", date: "12 de octubre de 2026 · 15:42", desc: "Contraseña actualizada con generador", current: false },
                    { title: "Versión 1", date: "1 de octubre de 2026 · 11:08", desc: "Creación inicial del elemento", current: false }
                ]

                delegate: Rectangle {
                    id: versionCard
                    required property var modelData
                    Layout.fillWidth: true
                    implicitHeight: vLayout.implicitHeight + 24
                    radius: 14
                    color: vMouse.pressed ? (app.darkTheme ? "#2c2a38" : "#ede9fe") : (app.darkTheme ? "#1c1b1f" : "#ffffff")
                    border.width: 1
                    border.color: modelData.current ? app.uiColors.accent : (app.darkTheme ? "#2c2c32" : "#e7e5ed")

                    RowLayout {
                        id: vLayout
                        anchors.fill: parent
                        anchors.leftMargin: 16
                        anchors.rightMargin: 16
                        spacing: 12

                        Kirigami.Icon {
                            source: "kp-history"
                            implicitWidth: 22
                            implicitHeight: 22
                            isMask: true
                            color: modelData.current ? app.uiColors.accent : app.uiColors.secondary
                        }

                        ColumnLayout {
                            Layout.fillWidth: true
                            spacing: 2

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 8

                                QQC2.Label {
                                    text: modelData.title
                                    font.pixelSize: 14
                                    font.weight: Font.DemiBold
                                    color: app.uiColors.text
                                }

                                Rectangle {
                                    visible: modelData.current
                                    implicitHeight: 18
                                    radius: 9
                                    implicitWidth: currLabel.implicitWidth + 12
                                    color: Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.15)

                                    QQC2.Label {
                                        id: currLabel
                                        anchors.centerIn: parent
                                        text: "Actual"
                                        font.pixelSize: 10
                                        font.weight: Font.Medium
                                        color: app.uiColors.accent
                                    }
                                }
                            }

                            QQC2.Label {
                                text: modelData.date
                                font.pixelSize: 12
                                color: app.uiColors.secondary
                            }

                            QQC2.Label {
                                text: modelData.desc
                                font.pixelSize: 11
                                color: app.uiColors.secondary
                            }
                        }

                        Kirigami.Icon {
                            source: "kp-chevron-right"
                            implicitWidth: 16
                            implicitHeight: 16
                            isMask: true
                            color: app.uiColors.secondary
                        }
                    }

                    MouseArea {
                        id: vMouse
                        anchors.fill: parent
                        onClicked: app.open("VERSION_DETAIL", page.reference)
                    }
                }
            }
        }

        // ==========================================
        // 2. ACTIVITY SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "ACTIVITY"
            Layout.fillWidth: true
            spacing: 16

            QQC2.Label {
                text: "Auditoría de eventos"
                font.pixelSize: 18
                font.weight: Font.Bold
                color: app.uiColors.text
            }

            Repeater {
                model: [
                    { event: "Elemento editado y guardado", date: "16 oct 2026 · 09:30", author: "Ana Martínez", icon: "kp-edit" },
                    { event: "Contraseña copiada al portapapeles", date: "14 oct 2026 · 18:20", author: "Sesión local", icon: "kp-copy" },
                    { event: "Contraseña actualizada", date: "12 oct 2026 · 15:42", author: "Ana Martínez", icon: "kp-key" },
                    { event: "Elemento creado", date: "1 oct 2026 · 11:08", author: "Ana Martínez", icon: "kp-add" }
                ]

                delegate: Rectangle {
                    required property var modelData
                    Layout.fillWidth: true
                    implicitHeight: actLayout.implicitHeight + 20
                    radius: 12
                    color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                    border.width: 1
                    border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                    RowLayout {
                        id: actLayout
                        anchors.fill: parent
                        anchors.leftMargin: 14
                        anchors.rightMargin: 14
                        spacing: 12

                        Rectangle {
                            implicitWidth: 36
                            implicitHeight: 36
                            radius: 18
                            color: Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.12)

                            Kirigami.Icon {
                                anchors.centerIn: parent
                                source: modelData.icon
                                implicitWidth: 18
                                implicitHeight: 18
                                isMask: true
                                color: app.uiColors.accent
                            }
                        }

                        ColumnLayout {
                            Layout.fillWidth: true
                            spacing: 2

                            QQC2.Label {
                                text: modelData.event
                                font.pixelSize: 13
                                font.weight: Font.Medium
                                color: app.uiColors.text
                            }

                            QQC2.Label {
                                text: modelData.date + " · " + modelData.author
                                font.pixelSize: 11
                                color: app.uiColors.secondary
                            }
                        }
                    }
                }
            }

            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 8
                implicitHeight: 48
                radius: 24
                color: expActMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "kp-download"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: "Exportar registro de actividad"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: expActMouse
                    anchors.fill: parent
                    onClicked: {
                        app.showPassiveNotification("Registro de auditoría exportado.")
                        app.back()
                    }
                }
            }
        }

        // ==========================================
        // 3. QR CODE / TOTP SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "QR"
            Layout.fillWidth: true
            spacing: 20

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: qrCardLayout.implicitHeight + 40
                radius: 20
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                ColumnLayout {
                    id: qrCardLayout
                    anchors.fill: parent
                    anchors.margins: 20
                    spacing: 16

                    QQC2.Label {
                        Layout.alignment: Qt.AlignHCenter
                        text: "Código QR TOTP"
                        font.pixelSize: 18
                        font.weight: Font.Bold
                        color: app.uiColors.text
                    }

                    // QR Matrix Card Container
                    Rectangle {
                        Layout.alignment: Qt.AlignHCenter
                        implicitWidth: 220
                        implicitHeight: 220
                        radius: 16
                        color: "#ffffff"
                        border.width: 1
                        border.color: "#e2e1e9"

                        Canvas {
                            anchors.centerIn: parent
                            width: 180
                            height: 180

                            onPaint: {
                                const ctx = getContext("2d")
                                ctx.clearRect(0, 0, width, height)
                                ctx.fillStyle = "#1c1b1f"
                                const grid = [
                                    "11111110010111111",
                                    "10000010101100001",
                                    "10111010010101101",
                                    "10111010110101101",
                                    "10111010001101101",
                                    "10000010110100001",
                                    "11111110101111111",
                                    "00000000011000000",
                                    "10110111010110101",
                                    "01001000111010010",
                                    "11011011100101110",
                                    "00000000110000010",
                                    "11111110101111001",
                                    "10000010111001010",
                                    "10111010001110101",
                                    "10000010110000110",
                                    "11111110101110101"
                                ]
                                const cell = width / 19
                                for (let y = 0; y < grid.length; y++) {
                                    for (let x = 0; x < grid[y].length; x++) {
                                        if (grid[y][x] === '1') {
                                            ctx.fillRect((x + 1) * cell, (y + 1) * cell, cell - 0.5, cell - 0.5)
                                        }
                                    }
                                }
                            }
                        }
                    }

                    QQC2.Label {
                        Layout.fillWidth: true
                        horizontalAlignment: Text.AlignHCenter
                        text: "Escanea este código con tu aplicación de autenticación TOTP (FreeOTP, Aegis, Google Authenticator) para vincular este inicio de sesión."
                        font.pixelSize: 13
                        wrapMode: Text.Wrap
                        color: app.uiColors.secondary
                    }
                }
            }

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: 48
                radius: 24
                color: closeQrMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "dialog-close"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: "Cerrar"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: closeQrMouse
                    anchors.fill: parent
                    onClicked: app.back()
                }
            }
        }
    }
}
