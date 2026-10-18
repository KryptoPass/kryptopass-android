import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Controls.Material
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
import "vendor/kirigami-addons/formcard" as FormCard

Kirigami.ScrollablePage {
    id: page
    required property var app
    property string route: "SETTINGS"
    property string reference: ""
    property string context: ""
    property var target: null

    property int currentTheme: app.store.settings?.theme || 0
    property int clipboardTime: app.store.settings?.clipboard || 30
    property bool dynamicColors: true
    property bool biometricsEnabled: true
    property bool onlineEnabled: false

    title: {
        if (route === "ABOUT") return "Acerca de KryptoPass"
        if (route === "SHORTCUTS") return "Atajos de teclado"
        if (route === "ONLINE") return "Servicios online"
        if (route === "LOCKED") return "Bóveda bloqueada"
        if (route === "ERROR") return "Error"
        if (route === "EMPTY") return "Bóveda vacía"
        return "Ajustes"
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
        // 1. SETTINGS MAIN SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "SETTINGS"
            Layout.fillWidth: true
            spacing: 16

            QQC2.Label {
                text: "Apariencia"
                font.pixelSize: 16
                font.weight: Font.DemiBold
                color: app.uiColors.text
            }

            // Theme Selector Card
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: themeLayout.implicitHeight + 28
                radius: 16
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                ColumnLayout {
                    id: themeLayout
                    anchors.fill: parent
                    anchors.margins: 14
                    spacing: 12

                    QQC2.Label {
                        text: "Tema de la aplicación"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: app.uiColors.text
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 8

                        FilterChip {
                            text: "Sistema"
                            checked: page.currentTheme === 0
                            onClicked: {
                                page.currentTheme = 0
                                app.run("settings", { theme: 0, clipboard: page.clipboardTime })
                            }
                        }

                        FilterChip {
                            text: "Claro"
                            checked: page.currentTheme === 1
                            onClicked: {
                                page.currentTheme = 1
                                app.run("settings", { theme: 1, clipboard: page.clipboardTime })
                            }
                        }

                        FilterChip {
                            text: "Oscuro"
                            checked: page.currentTheme === 2
                            onClicked: {
                                page.currentTheme = 2
                                app.run("settings", { theme: 2, clipboard: page.clipboardTime })
                            }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        QQC2.Label {
                            text: "Colores dinámicos Material You"
                            font.pixelSize: 14
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }
                        QQC2.Switch {
                            checked: page.dynamicColors
                            onToggled: page.dynamicColors = checked
                        }
                    }
                }
            }

            QQC2.Label {
                text: "Seguridad y privacidad"
                font.pixelSize: 16
                font.weight: Font.DemiBold
                color: app.uiColors.text
                Layout.topMargin: 4
            }

            // Security Options Card
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: secLayout.implicitHeight + 28
                radius: 16
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                ColumnLayout {
                    id: secLayout
                    anchors.fill: parent
                    anchors.margins: 14
                    spacing: 12

                    RowLayout {
                        Layout.fillWidth: true
                        QQC2.Label {
                            text: "Desbloqueo biométrico con huella"
                            font.pixelSize: 14
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }
                        QQC2.Switch {
                            checked: page.biometricsEnabled
                            onToggled: page.biometricsEnabled = checked
                        }
                    }

                    QQC2.Label {
                        text: "Limpieza automática del portapapeles"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: app.uiColors.text
                        Layout.topMargin: 4
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 8

                        FilterChip {
                            text: "15s"
                            checked: page.clipboardTime === 15
                            onClicked: {
                                page.clipboardTime = 15
                                app.run("settings", { theme: page.currentTheme, clipboard: 15 })
                            }
                        }

                        FilterChip {
                            text: "30s"
                            checked: page.clipboardTime === 30
                            onClicked: {
                                page.clipboardTime = 30
                                app.run("settings", { theme: page.currentTheme, clipboard: 30 })
                            }
                        }

                        FilterChip {
                            text: "60s"
                            checked: page.clipboardTime === 60
                            onClicked: {
                                page.clipboardTime = 60
                                app.run("settings", { theme: page.currentTheme, clipboard: 60 })
                            }
                        }

                        FilterChip {
                            text: "Nunca"
                            checked: page.clipboardTime === 0
                            onClicked: {
                                page.clipboardTime = 0
                                app.run("settings", { theme: page.currentTheme, clipboard: 0 })
                            }
                        }
                    }
                }
            }

            QQC2.Label {
                text: "Configuraciones y atajos"
                font.pixelSize: 16
                font.weight: Font.DemiBold
                color: app.uiColors.text
                Layout.topMargin: 4
            }

            ActionRow {
                app: page.app
                title: "Atajos de teclado"
                subtitle: "Comandos rápidos para teclado físico"
                iconSource: "kp-keyboard"
                onClicked: app.open("SHORTCUTS")
            }

            ActionRow {
                app: page.app
                title: "Servicios online"
                subtitle: "Servidores de claves y consultas externas"
                iconSource: "globe"
                onClicked: app.open("ONLINE")
            }

            ActionRow {
                app: page.app
                title: "Acerca de KryptoPass"
                subtitle: "Versión, licencias y créditos"
                iconSource: "kp-info"
                onClicked: app.open("ABOUT")
            }

            QQC2.Label {
                text: "Estados de prueba"
                font.pixelSize: 16
                font.weight: Font.DemiBold
                color: app.uiColors.text
                Layout.topMargin: 4
            }

            ActionRow {
                app: page.app
                title: "Pantalla de bloqueo"
                subtitle: "Demostración del estado bloqueado"
                iconSource: "kp-lock"
                onClicked: app.open("LOCKED")
            }

            ActionRow {
                app: page.app
                title: "Pantalla de error"
                subtitle: "Demostración de fallo de conexión"
                iconSource: "dialog-error"
                iconColor: "#ef4444"
                onClicked: app.open("ERROR")
            }

            ActionRow {
                app: page.app
                title: "Bóveda vacía"
                subtitle: "Demostración de estado inicial sin datos"
                iconSource: "document-open"
                onClicked: app.open("EMPTY")
            }
        }

        // ==========================================
        // 2. ABOUT SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "ABOUT"
            Layout.fillWidth: true
            spacing: 16

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: aboutHeaderLayout.implicitHeight + 40
                radius: 20
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                ColumnLayout {
                    id: aboutHeaderLayout
                    anchors.fill: parent
                    anchors.margins: 20
                    spacing: 12

                    Rectangle {
                        Layout.alignment: Qt.AlignHCenter
                        implicitWidth: 72
                        implicitHeight: 72
                        radius: 36
                        color: Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.15)

                        Kirigami.Icon {
                            anchors.centerIn: parent
                            source: "kp-shield"
                            implicitWidth: 38
                            implicitHeight: 38
                            isMask: true
                            color: app.uiColors.accent
                        }
                    }

                    QQC2.Label {
                        Layout.alignment: Qt.AlignHCenter
                        text: "KryptoPass"
                        font.pixelSize: 22
                        font.weight: Font.Bold
                        color: app.uiColors.text
                    }

                    Rectangle {
                        Layout.alignment: Qt.AlignHCenter
                        implicitHeight: 24
                        radius: 12
                        implicitWidth: verLabel.implicitWidth + 20
                        color: app.darkTheme ? "#2c2b32" : "#f0eff6"

                        QQC2.Label {
                            id: verLabel
                            anchors.centerIn: parent
                            text: "Versión 0.2.0 Preview"
                            font.pixelSize: 11
                            font.weight: Font.Medium
                            color: app.uiColors.secondary
                        }
                    }

                    QQC2.Label {
                        Layout.fillWidth: true
                        horizontalAlignment: Text.AlignHCenter
                        text: "Gestor de contraseñas de código abierto soberano con criptografía OpenPGP de extremo a extremo."
                        font.pixelSize: 13
                        wrapMode: Text.Wrap
                        color: app.uiColors.secondary
                    }
                }
            }

            ValueCard {
                app: page.app
                label: "Licencia de software"
                value: "GNU General Public License v3.0 (GPL-3.0-or-later)"
            }

            ValueCard {
                app: page.app
                label: "Motor criptográfico"
                value: "OpenPGP (RFC 9580) · Sequoia PGP & Botan"
            }

            ValueCard {
                app: page.app
                label: "Framework de interfaz móvil"
                value: "Qt 6.8 & KDE Kirigami · Material Design 3"
            }

            ValueCard {
                app: page.app
                label: "Repositorio y código fuente"
                value: "github.com/KryptoPass/kryptopass-android"
            }

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: kdeLayout.implicitHeight + 24
                radius: 14
                color: app.darkTheme ? "#132130" : "#eff6ff"
                border.width: 1
                border.color: "#60a5fa"

                RowLayout {
                    id: kdeLayout
                    anchors.fill: parent
                    anchors.margins: 12
                    spacing: 12

                    Kirigami.Icon {
                        source: "kp-sparkle"
                        implicitWidth: 22
                        implicitHeight: 22
                        isMask: true
                        color: "#3b82f6"
                    }

                    QQC2.Label {
                        Layout.fillWidth: true
                        text: "Diseñado con el ecosistema KDE Kirigami para garantizar una experiencia táctil fluida, accesible y nativa en Android."
                        font.pixelSize: 12
                        wrapMode: Text.Wrap
                        color: app.uiColors.text
                    }
                }
            }
        }

        // ==========================================
        // 3. SHORTCUTS SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "SHORTCUTS"
            Layout.fillWidth: true
            spacing: 14

            QQC2.Label {
                text: "Atajos de teclado admitidos"
                font.pixelSize: 18
                font.weight: Font.Bold
                color: app.uiColors.text
            }

            Repeater {
                model: [
                    { action: "Nuevo elemento", key: "Ctrl + N" },
                    { action: "Nueva carpeta", key: "Ctrl + Shift + N" },
                    { action: "Buscar elementos", key: "Ctrl + F" },
                    { action: "Editar elemento", key: "F2" },
                    { action: "Recargar lista", key: "F5" },
                    { action: "Mover a papelera", key: "Supr" },
                    { action: "Bloquear aplicación", key: "Ctrl + L" }
                ]

                delegate: Rectangle {
                    required property var modelData
                    Layout.fillWidth: true
                    implicitHeight: 52
                    radius: 12
                    color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                    border.width: 1
                    border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                    RowLayout {
                        anchors.fill: parent
                        anchors.leftMargin: 16
                        anchors.rightMargin: 16
                        spacing: 12

                        QQC2.Label {
                            text: modelData.action
                            font.pixelSize: 14
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }

                        Rectangle {
                            implicitHeight: 26
                            implicitWidth: keyLabel.implicitWidth + 16
                            radius: 6
                            color: app.darkTheme ? "#2c2a38" : "#ede9fe"

                            QQC2.Label {
                                id: keyLabel
                                anchors.centerIn: parent
                                text: modelData.key
                                font.pixelSize: 12
                                font.weight: Font.DemiBold
                                font.family: "Monospace"
                                color: app.uiColors.accent
                            }
                        }
                    }
                }
            }
        }

        // ==========================================
        // 4. ONLINE SERVICES SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "ONLINE"
            Layout.fillWidth: true
            spacing: 16

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: 64
                radius: 14
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: 16
                    anchors.rightMargin: 16
                    QQC2.Label {
                        text: "Habilitar consultas online"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: app.uiColors.text
                        Layout.fillWidth: true
                    }
                    QQC2.Switch {
                        checked: page.onlineEnabled
                        onToggled: page.onlineEnabled = checked
                    }
                }
            }

            FieldEditor {
                app: page.app
                label: "Servidor de claves (Keyserver)"
                value: "hkps://keys.openpgp.org"
            }

            FieldEditor {
                app: page.app
                label: "Plantilla de búsqueda por huella"
                value: "https://keys.openpgp.org/search?q=$FPR$"
            }

            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 8
                implicitHeight: 48
                radius: 24
                color: saveOnlineMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "kp-check"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: "Guardar configuración"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: saveOnlineMouse
                    anchors.fill: parent
                    onClicked: {
                        app.showPassiveNotification("Configuración de red guardada.")
                        app.back()
                    }
                }
            }
        }

        // ==========================================
        // 5. LOCKED SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "LOCKED"
            Layout.fillWidth: true
            spacing: 24

            Item { Layout.preferredHeight: 40 }

            Rectangle {
                Layout.alignment: Qt.AlignHCenter
                implicitWidth: 88
                implicitHeight: 88
                radius: 44
                color: Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.15)

                Kirigami.Icon {
                    anchors.centerIn: parent
                    source: "kp-lock"
                    implicitWidth: 44
                    implicitHeight: 44
                    isMask: true
                    color: app.uiColors.accent
                }
            }

            ColumnLayout {
                Layout.fillWidth: true
                spacing: 8

                QQC2.Label {
                    Layout.alignment: Qt.AlignHCenter
                    text: "Bóveda protegida"
                    font.pixelSize: 22
                    font.weight: Font.Bold
                    color: app.uiColors.text
                }

                QQC2.Label {
                    Layout.alignment: Qt.AlignHCenter
                    text: "Usa tus credenciales de seguridad para desbloquear tus contraseñas"
                    font.pixelSize: 13
                    color: app.uiColors.secondary
                    horizontalAlignment: Text.AlignHCenter
                }
            }

            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 16
                implicitHeight: 52
                radius: 26
                color: unlockMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "wallet-open"
                        implicitWidth: 22
                        implicitHeight: 22
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: "Desbloquear bóveda"
                        font.pixelSize: 15
                        font.weight: Font.DemiBold
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: unlockMouse
                    anchors.fill: parent
                    onClicked: app.back()
                }
            }
        }

        // ==========================================
        // 6. ERROR SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "ERROR"
            Layout.fillWidth: true
            spacing: 20

            Item { Layout.preferredHeight: 30 }

            Rectangle {
                Layout.alignment: Qt.AlignHCenter
                implicitWidth: 72
                implicitHeight: 72
                radius: 36
                color: app.darkTheme ? "#2e1215" : "#fdf2f2"

                Kirigami.Icon {
                    anchors.centerIn: parent
                    source: "dialog-error"
                    implicitWidth: 36
                    implicitHeight: 36
                    isMask: true
                    color: "#ef4444"
                }
            }

            ColumnLayout {
                Layout.fillWidth: true
                spacing: 6

                QQC2.Label {
                    Layout.alignment: Qt.AlignHCenter
                    text: "No se pudo sincronizar"
                    font.pixelSize: 20
                    font.weight: Font.Bold
                    color: app.uiColors.text
                }

                QQC2.Label {
                    Layout.alignment: Qt.AlignHCenter
                    text: "Ocurrió un error al comunicar con el backend local o leer los datos cifrados."
                    font.pixelSize: 13
                    color: app.uiColors.secondary
                    horizontalAlignment: Text.AlignHCenter
                }
            }

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: 48
                radius: 24
                color: retryMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "kp-refresh"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: "Reintentar operación"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: retryMouse
                    anchors.fill: parent
                    onClicked: {
                        app.preview()
                        app.back()
                    }
                }
            }
        }

        // ==========================================
        // 7. EMPTY SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "EMPTY"
            Layout.fillWidth: true
            spacing: 20

            Item { Layout.preferredHeight: 30 }

            Rectangle {
                Layout.alignment: Qt.AlignHCenter
                implicitWidth: 72
                implicitHeight: 72
                radius: 36
                color: app.darkTheme ? "#202024" : "#f1f0f7"

                Kirigami.Icon {
                    anchors.centerIn: parent
                    source: "document-open"
                    implicitWidth: 36
                    implicitHeight: 36
                    isMask: true
                    color: app.uiColors.secondary
                }
            }

            ColumnLayout {
                Layout.fillWidth: true
                spacing: 6

                QQC2.Label {
                    Layout.alignment: Qt.AlignHCenter
                    text: "No hay elementos aquí"
                    font.pixelSize: 20
                    font.weight: Font.Bold
                    color: app.uiColors.text
                }

                QQC2.Label {
                    Layout.alignment: Qt.AlignHCenter
                    text: "Crea tu primer elemento para empezar a proteger tus datos"
                    font.pixelSize: 13
                    color: app.uiColors.secondary
                    horizontalAlignment: Text.AlignHCenter
                }
            }

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: 48
                radius: 24
                color: emptyCreateMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "kp-add"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: "Crear nuevo elemento"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: emptyCreateMouse
                    anchors.fill: parent
                    onClicked: {
                        app.back()
                        app.chooseType()
                    }
                }
            }
        }
    }
}
