import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Controls.Material
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
import "vendor/kirigami-addons/formcard" as FormCard

Kirigami.ScrollablePage {
    id: page
    required property var app
    property string route: "TOOLS"
    property string reference: ""
    property string context: ""
    property var target: null

    // Password generator state
    property int passLength: 20
    property bool useLower: true
    property bool useUpper: true
    property bool useNumbers: true
    property bool useSymbols: true
    property bool excludeSimilar: true
    property string excludedChars: ""
    property int passSeed: 0

    readonly property var samplePasswords: [
        "K9#mQ2$vL8!zW4*pT7@bX1",
        "8v#N4$kL9@zP2!mQ7*wT5",
        "X3!mQ8*zT2#pL7$vK4@bN9",
        "zW7$bX2!mQ9#kL4*pT8@vN3",
        "mQ4*pT9@vN2#zW8$bX3!kL7"
    ]
    readonly property string currentPassword: samplePasswords[passSeed % samplePasswords.length]

    // Browser access candidate selection
    property string selectedLoginId: ""

    title: {
        if (route === "PASSWORD_GENERATOR") return "Generador de contraseñas"
        if (route === "IMPORT") return "Importar bóveda"
        if (route === "IMPORT_REVIEW") return "Revisar importación"
        if (route === "BACKUP") return "Copia de seguridad"
        if (route === "RESTORE") return "Restaurar copia"
        if (route === "RESTORE_REVIEW") return "Revisar restauración"
        if (route === "BROWSER") return "Extensión de navegador"
        if (route === "BROWSER_PAIRING") return "Vincular navegador"
        if (route === "BROWSER_ACCESS") return "Solicitud de autorrelleno"
        if (route === "FILE_PICKER") return "Elegir archivo"
        return "Herramientas"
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
        // 1. TOOLS OVERVIEW SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "TOOLS"
            Layout.fillWidth: true
            spacing: 16

            QQC2.Label {
                text: "Herramientas de bóveda y seguridad"
                font.pixelSize: 18
                font.weight: Font.Bold
                color: app.uiColors.text
            }

            ActionRow {
                app: page.app
                title: "Generador de contraseñas"
                subtitle: "Genera claves seguras, aleatorias y personalizadas"
                iconSource: "kp-key"
                onClicked: app.open("PASSWORD_GENERATOR")
            }

            ActionRow {
                app: page.app
                title: "Importar datos"
                subtitle: "Migra contraseñas desde Proton Pass, Bitwarden o ZIP"
                iconSource: "kp-download"
                onClicked: app.open("IMPORT")
            }

            ActionRow {
                app: page.app
                title: "Crear copia de seguridad"
                subtitle: "Exporta un respaldo cifrado completo (.kpb)"
                iconSource: "document-save"
                onClicked: app.open("BACKUP")
            }

            ActionRow {
                app: page.app
                title: "Restaurar copia de seguridad"
                subtitle: "Restaura datos desde un archivo de respaldo"
                iconSource: "kp-restore"
                onClicked: app.open("RESTORE")
            }

            ActionRow {
                app: page.app
                title: "Integración con navegador"
                subtitle: "Vincula Firefox o Chrome para autorrelleno automático"
                iconSource: "globe"
                onClicked: app.open("BROWSER")
            }

            ActionRow {
                app: page.app
                title: "Contactos OpenPGP"
                subtitle: "Directorio de contactos con claves públicas asociadas"
                iconSource: "kp-person"
                onClicked: app.open("CONTACTS")
            }

            ActionRow {
                app: page.app
                title: "Servicios online"
                subtitle: "Configurar servidores de claves y verificación"
                iconSource: "kp-link"
                onClicked: app.open("ONLINE")
            }
        }

        // ==========================================
        // 2. PASSWORD GENERATOR SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "PASSWORD_GENERATOR"
            Layout.fillWidth: true
            spacing: 16

            // Password Hero Display Card
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: passHeroLayout.implicitHeight + 36
                radius: 20
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                ColumnLayout {
                    id: passHeroLayout
                    anchors.fill: parent
                    anchors.margins: 18
                    spacing: 14

                    QQC2.Label {
                        text: "CONTRASEÑA GENERADA"
                        font.pixelSize: 11
                        font.weight: Font.DemiBold
                        color: app.uiColors.secondary
                    }

                    // Monospace Password Box
                    Rectangle {
                        Layout.fillWidth: true
                        implicitHeight: 52
                        radius: 12
                        color: app.darkTheme ? "#121214" : "#f3f2f8"

                        QQC2.Label {
                            anchors.centerIn: parent
                            width: parent.width - 24
                            text: page.currentPassword
                            font.pixelSize: 16
                            font.weight: Font.DemiBold
                            font.family: "Monospace"
                            color: app.uiColors.text
                            horizontalAlignment: Text.AlignHCenter
                            elide: Text.ElideMiddle
                        }
                    }

                    // Strength indicator
                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 8

                        Rectangle {
                            implicitHeight: 22
                            radius: 11
                            implicitWidth: strengthLabel.implicitWidth + 16
                            color: app.darkTheme ? "#132d1e" : "#e6f4ea"

                            QQC2.Label {
                                id: strengthLabel
                                anchors.centerIn: parent
                                text: "Seguridad: Muy alta (128 bits)"
                                font.pixelSize: 11
                                font.weight: Font.Medium
                                color: "#1e8e3e"
                            }
                        }

                        Item { Layout.fillWidth: true }
                    }

                    // Quick Action Buttons
                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 10

                        // Regenerate Button
                        Rectangle {
                            Layout.fillWidth: true
                            implicitHeight: 44
                            radius: 22
                            color: regenMouse.pressed ? (app.darkTheme ? "#32313a" : "#e4e3ec") : (app.darkTheme ? "#26252b" : "#eeeef6")

                            RowLayout {
                                anchors.centerIn: parent
                                spacing: 6

                                Kirigami.Icon {
                                    source: "kp-refresh"
                                    implicitWidth: 18
                                    implicitHeight: 18
                                    isMask: true
                                    color: app.uiColors.text
                                }

                                QQC2.Label {
                                    text: "Otra contraseña"
                                    font.pixelSize: 13
                                    font.weight: Font.Medium
                                    color: app.uiColors.text
                                }
                            }

                            MouseArea {
                                id: regenMouse
                                anchors.fill: parent
                                onClicked: page.passSeed++
                            }
                        }

                        // Copy Button
                        Rectangle {
                            Layout.fillWidth: true
                            implicitHeight: 44
                            radius: 22
                            color: copyPassMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                            RowLayout {
                                anchors.centerIn: parent
                                spacing: 6

                                Kirigami.Icon {
                                    source: "kp-copy"
                                    implicitWidth: 18
                                    implicitHeight: 18
                                    isMask: true
                                    color: "#ffffff"
                                }

                                QQC2.Label {
                                    text: "Copiar"
                                    font.pixelSize: 13
                                    font.weight: Font.Medium
                                    color: "#ffffff"
                                }
                            }

                            MouseArea {
                                id: copyPassMouse
                                anchors.fill: parent
                                onClicked: app.copyText(page.currentPassword, "Contraseña")
                            }
                        }
                    }
                }
            }

            // Options Card
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: optsLayout.implicitHeight + 36
                radius: 20
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                ColumnLayout {
                    id: optsLayout
                    anchors.fill: parent
                    anchors.margins: 18
                    spacing: 14

                    // Length Slider
                    RowLayout {
                        Layout.fillWidth: true
                        QQC2.Label {
                            text: "Longitud de la contraseña"
                            font.pixelSize: 14
                            font.weight: Font.Medium
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }
                        Rectangle {
                            implicitWidth: 38
                            implicitHeight: 28
                            radius: 14
                            color: Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.15)
                            QQC2.Label {
                                anchors.centerIn: parent
                                text: Math.round(lengthSlider.value).toString()
                                font.pixelSize: 13
                                font.weight: Font.Bold
                                color: app.uiColors.accent
                            }
                        }
                    }

                    QQC2.Slider {
                        id: lengthSlider
                        Layout.fillWidth: true
                        from: 8
                        to: 64
                        stepSize: 1
                        value: page.passLength
                        onMoved: {
                            page.passLength = Math.round(value)
                            page.passSeed++
                        }
                    }

                    // Toggles
                    RowLayout {
                        Layout.fillWidth: true
                        QQC2.Label {
                            text: "Letras minúsculas (a-z)"
                            font.pixelSize: 14
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }
                        QQC2.Switch {
                            checked: page.useLower
                            onToggled: { page.useLower = checked; page.passSeed++ }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        QQC2.Label {
                            text: "Letras mayúsculas (A-Z)"
                            font.pixelSize: 14
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }
                        QQC2.Switch {
                            checked: page.useUpper
                            onToggled: { page.useUpper = checked; page.passSeed++ }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        QQC2.Label {
                            text: "Números (0-9)"
                            font.pixelSize: 14
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }
                        QQC2.Switch {
                            checked: page.useNumbers
                            onToggled: { page.useNumbers = checked; page.passSeed++ }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        QQC2.Label {
                            text: "Símbolos especiales (!@#$%...)"
                            font.pixelSize: 14
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }
                        QQC2.Switch {
                            checked: page.useSymbols
                            onToggled: { page.useSymbols = checked; page.passSeed++ }
                        }
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        QQC2.Label {
                            text: "Excluir caracteres confusos (l, 1, I, O, 0)"
                            font.pixelSize: 14
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }
                        QQC2.Switch {
                            checked: page.excludeSimilar
                            onToggled: { page.excludeSimilar = checked; page.passSeed++ }
                        }
                    }
                }
            }

            // Button to apply to entry if opened from editor
            Rectangle {
                visible: !!page.target
                Layout.fillWidth: true
                Layout.topMargin: 4
                implicitHeight: 48
                radius: 24
                color: usePassMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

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
                        text: "Usar en el elemento"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: usePassMouse
                    anchors.fill: parent
                    onClicked: {
                        if (page.target && page.context !== "") {
                            const idx = parseInt(page.context)
                            if (!isNaN(idx)) page.target.fieldChange(idx, page.currentPassword)
                        }
                        app.back()
                    }
                }
            }
        }

        // ==========================================
        // 3. IMPORT SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "IMPORT"
            Layout.fillWidth: true
            spacing: 16

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: impInfo.implicitHeight + 24
                radius: 12
                color: app.darkTheme ? "#132130" : "#eff6ff"
                border.width: 1
                border.color: "#60a5fa"

                RowLayout {
                    id: impInfo
                    anchors.fill: parent
                    anchors.margins: 12
                    spacing: 12

                    Kirigami.Icon {
                        source: "kp-info"
                        implicitWidth: 22
                        implicitHeight: 22
                        isMask: true
                        color: "#3b82f6"
                    }

                    QQC2.Label {
                        Layout.fillWidth: true
                        text: "Importa credenciales desde otras herramientas para centralizar toda tu seguridad en KryptoPass."
                        font.pixelSize: 13
                        wrapMode: Text.Wrap
                        color: app.uiColors.text
                    }
                }
            }

            QQC2.Label {
                text: "Formato del archivo de origen"
                font.pixelSize: 14
                font.weight: Font.DemiBold
                color: app.uiColors.text
            }

            RowLayout {
                Layout.fillWidth: true
                spacing: 8
                FilterChip { text: "Proton Pass (JSON)"; checked: true; onClicked: {} }
                FilterChip { text: "Bitwarden (JSON)"; checked: false; onClicked: {} }
                FilterChip { text: "KryptoPass (ZIP/PGP)"; checked: false; onClicked: {} }
            }

            ActionRow {
                app: page.app
                title: "Archivo a importar"
                subtitle: app.store.selectedFile || "protonpass-export.json"
                iconSource: "document-open"
                onClicked: app.open("FILE_PICKER", "", "import")
            }

            ActionRow {
                app: page.app
                title: "Destinatarios y cifrado"
                subtitle: "Clave de Ana Martínez vinculada"
                iconSource: "kp-key"
                onClicked: app.open("RECIPIENTS")
            }

            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 8
                implicitHeight: 48
                radius: 24
                color: impRevMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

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
                        text: "Revisar importación"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: impRevMouse
                    anchors.fill: parent
                    onClicked: app.open("IMPORT_REVIEW")
                }
            }
        }

        // ==========================================
        // 4. IMPORT REVIEW SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "IMPORT_REVIEW"
            Layout.fillWidth: true
            spacing: 16

            QQC2.Label {
                text: "Resumen de la importación"
                font.pixelSize: 18
                font.weight: Font.Bold
                color: app.uiColors.text
            }

            RowLayout {
                Layout.fillWidth: true
                spacing: 10

                Rectangle {
                    Layout.fillWidth: true
                    implicitHeight: 70
                    radius: 12
                    color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                    border.width: 1
                    border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                    ColumnLayout {
                        anchors.centerIn: parent
                        spacing: 2
                        QQC2.Label { text: "9"; font.pixelSize: 20; font.weight: Font.Bold; color: app.uiColors.accent; Layout.alignment: Qt.AlignHCenter }
                        QQC2.Label { text: "Elementos"; font.pixelSize: 11; color: app.uiColors.secondary; Layout.alignment: Qt.AlignHCenter }
                    }
                }

                Rectangle {
                    Layout.fillWidth: true
                    implicitHeight: 70
                    radius: 12
                    color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                    border.width: 1
                    border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                    ColumnLayout {
                        anchors.centerIn: parent
                        spacing: 2
                        QQC2.Label { text: "4"; font.pixelSize: 20; font.weight: Font.Bold; color: app.uiColors.accent; Layout.alignment: Qt.AlignHCenter }
                        QQC2.Label { text: "Carpetas"; font.pixelSize: 11; color: app.uiColors.secondary; Layout.alignment: Qt.AlignHCenter }
                    }
                }

                Rectangle {
                    Layout.fillWidth: true
                    implicitHeight: 70
                    radius: 12
                    color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                    border.width: 1
                    border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                    ColumnLayout {
                        anchors.centerIn: parent
                        spacing: 2
                        QQC2.Label { text: "0"; font.pixelSize: 20; font.weight: Font.Bold; color: "#1e8e3e"; Layout.alignment: Qt.AlignHCenter }
                        QQC2.Label { text: "Conflictos"; font.pixelSize: 11; color: app.uiColors.secondary; Layout.alignment: Qt.AlignHCenter }
                    }
                }
            }

            QQC2.Label {
                text: "Datos detectados"
                font.pixelSize: 15
                font.weight: Font.DemiBold
                color: app.uiColors.text
                Layout.topMargin: 8
            }

            Repeater {
                model: [
                    { title: "Inicios de sesión", count: "5", icon: "kp-login" },
                    { title: "Notas seguras", count: "2", icon: "kp-note" },
                    { title: "Tarjetas bancarias", count: "1", icon: "kp-card" },
                    { title: "Servicios SSH y Wifi", count: "1", icon: "kp-ssh" }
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
                        anchors.leftMargin: 14
                        anchors.rightMargin: 14
                        spacing: 12

                        Kirigami.Icon {
                            source: modelData.icon
                            implicitWidth: 20
                            implicitHeight: 20
                            isMask: true
                            color: app.uiColors.accent
                        }

                        QQC2.Label {
                            text: modelData.title
                            font.pixelSize: 14
                            color: app.uiColors.text
                            Layout.fillWidth: true
                        }

                        QQC2.Label {
                            text: modelData.count
                            font.pixelSize: 13
                            font.weight: Font.DemiBold
                            color: app.uiColors.secondary
                        }
                    }
                }
            }

            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 8
                implicitHeight: 48
                radius: 24
                color: confImpMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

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
                        text: "Confirmar importación"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: confImpMouse
                    anchors.fill: parent
                    onClicked: {
                        app.showPassiveNotification("Bóveda importada correctamente.")
                        app.root("VAULT")
                    }
                }
            }
        }

        // ==========================================
        // 5. BACKUP SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "BACKUP"
            Layout.fillWidth: true
            spacing: 16

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: bkInfo.implicitHeight + 24
                radius: 12
                color: app.darkTheme ? "#132130" : "#eff6ff"
                border.width: 1
                border.color: "#60a5fa"

                RowLayout {
                    id: bkInfo
                    anchors.fill: parent
                    anchors.margins: 12
                    spacing: 12

                    Kirigami.Icon {
                        source: "kp-shield"
                        implicitWidth: 22
                        implicitHeight: 22
                        isMask: true
                        color: "#3b82f6"
                    }

                    QQC2.Label {
                        Layout.fillWidth: true
                        text: "La copia de seguridad se cifra con tus claves OpenPGP elegidas. Nadie sin acceso a esas claves podrá descifrarla."
                        font.pixelSize: 13
                        wrapMode: Text.Wrap
                        color: app.uiColors.text
                    }
                }
            }

            ActionRow {
                app: page.app
                title: "Destino del archivo"
                subtitle: "kryptopass-backup-2026.kpb"
                iconSource: "document-save"
                onClicked: app.open("FILE_PICKER", "", "destination")
            }

            ActionRow {
                app: page.app
                title: "Destinatarios autorizados"
                subtitle: "Ana Martínez (ana@example.test)"
                iconSource: "kp-key"
                onClicked: app.open("RECIPIENTS")
            }

            ActionRow {
                app: page.app
                title: "Incluir copia de clave privada"
                subtitle: "Respaldar material privado protegido por contraseña"
                iconSource: "kp-lock"
                onClicked: app.open("KEY_OPERATION", "ana", "BACKUP_PRIVATE")
            }

            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 8
                implicitHeight: 48
                radius: 24
                color: makeBkMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "document-save"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: "Crear copia cifrada"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: makeBkMouse
                    anchors.fill: parent
                    onClicked: {
                        app.showPassiveNotification("Copia de seguridad guardada con éxito.")
                        app.back()
                    }
                }
            }
        }

        // ==========================================
        // 6. RESTORE SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "RESTORE"
            Layout.fillWidth: true
            spacing: 16

            ActionRow {
                app: page.app
                title: "Archivo de respaldo a restaurar"
                subtitle: "kryptopass-backup-2026.kpb"
                iconSource: "document-open"
                onClicked: app.open("FILE_PICKER", "", "backup")
            }

            ActionRow {
                app: page.app
                title: "Importar clave privada de descifrado"
                subtitle: "Necesaria si estás en un dispositivo nuevo"
                iconSource: "kp-key"
                onClicked: app.open("KEY_OPERATION", "", "IMPORT")
            }

            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 8
                implicitHeight: 48
                radius: 24
                color: restRevMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "kp-restore"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: "Verificar y restaurar"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: restRevMouse
                    anchors.fill: parent
                    onClicked: {
                        app.showPassiveNotification("Bóveda restaurada con éxito.")
                        app.root("VAULT")
                    }
                }
            }
        }

        // ==========================================
        // 7. BROWSER EXTENSION INTEGRATION
        // ==========================================
        ColumnLayout {
            visible: page.route === "BROWSER"
            Layout.fillWidth: true
            spacing: 16

            QQC2.Label {
                text: "Navegadores vinculados"
                font.pixelSize: 16
                font.weight: Font.DemiBold
                color: app.uiColors.text
            }

            ActionRow {
                app: page.app
                title: "Firefox · Portátil Gabriel"
                subtitle: "Vinculado el 15 oct · Cifrado punto a punto"
                iconSource: "globe"
                onClicked: app.confirmAction("¿Desvincular Firefox?", () => { app.preview() })
            }

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: 48
                radius: 24
                color: pairMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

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
                        text: "Vincular nuevo navegador"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: pairMouse
                    anchors.fill: parent
                    onClicked: app.open("BROWSER_PAIRING")
                }
            }

            QQC2.Label {
                text: "Peticiones de autorrelleno"
                font.pixelSize: 16
                font.weight: Font.DemiBold
                color: app.uiColors.text
                Layout.topMargin: 8
            }

            ActionRow {
                app: page.app
                title: "correo.example.test"
                subtitle: "Firefox solicita credenciales de inicio de sesión"
                iconSource: "kp-login"
                onClicked: app.open("BROWSER_ACCESS")
            }
        }

        // ==========================================
        // 8. BROWSER PAIRING SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "BROWSER_PAIRING"
            Layout.fillWidth: true
            spacing: 20

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: pairBox.implicitHeight + 40
                radius: 20
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                ColumnLayout {
                    id: pairBox
                    anchors.fill: parent
                    anchors.margins: 20
                    spacing: 16

                    Kirigami.Icon {
                        Layout.alignment: Qt.AlignHCenter
                        source: "globe"
                        implicitWidth: 56
                        implicitHeight: 56
                        isMask: true
                        color: app.uiColors.accent
                    }

                    QQC2.Label {
                        Layout.alignment: Qt.AlignHCenter
                        text: "Código de emparejamiento"
                        font.pixelSize: 16
                        font.weight: Font.DemiBold
                        color: app.uiColors.text
                    }

                    Rectangle {
                        Layout.alignment: Qt.AlignHCenter
                        implicitWidth: 200
                        implicitHeight: 56
                        radius: 14
                        color: app.darkTheme ? "#121214" : "#f1f0f8"

                        QQC2.Label {
                            anchors.centerIn: parent
                            text: "824 195"
                            font.pixelSize: 24
                            font.weight: Font.Bold
                            font.letterSpacing: 4
                            color: app.uiColors.accent
                        }
                    }

                    QQC2.Label {
                        Layout.fillWidth: true
                        horizontalAlignment: Text.AlignHCenter
                        text: "Introduce este código de 6 dígitos en la extensión KryptoPass para autorizar la conexión cifrada."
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
                color: confPairMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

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
                        text: "Completar vinculación"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: confPairMouse
                    anchors.fill: parent
                    onClicked: {
                        app.showPassiveNotification("Navegador emparejado correctamente.")
                        app.back()
                    }
                }
            }
        }

        // ==========================================
        // 9. BROWSER ACCESS / AUTOFILL SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "BROWSER_ACCESS"
            Layout.fillWidth: true
            spacing: 16

            QQC2.Label {
                text: "Solicitud de credenciales"
                font.pixelSize: 18
                font.weight: Font.Bold
                color: app.uiColors.text
            }

            ValueCard {
                app: page.app
                label: "Sitio web solicitante"
                value: "https://correo.example.test"
            }

            QQC2.Label {
                text: "Elige la credencial a suministrar"
                font.pixelSize: 14
                font.weight: Font.DemiBold
                color: app.uiColors.text
                Layout.topMargin: 4
            }

            Repeater {
                model: (app.store.entries || []).filter(e => e.kind === "LOGIN")

                delegate: Rectangle {
                    id: loginChoiceCard
                    required property var modelData
                    Layout.fillWidth: true
                    implicitHeight: 64
                    radius: 14
                    color: (page.selectedLoginId === modelData.id) ? (app.darkTheme ? "#2c2a38" : "#ede9fe") : (app.darkTheme ? "#1c1b1f" : "#ffffff")
                    border.width: (page.selectedLoginId === modelData.id) ? 2 : 1
                    border.color: (page.selectedLoginId === modelData.id) ? app.uiColors.accent : (app.darkTheme ? "#2c2c32" : "#e7e5ed")

                    RowLayout {
                        anchors.fill: parent
                        anchors.leftMargin: 16
                        anchors.rightMargin: 16
                        spacing: 12

                        Rectangle {
                            implicitWidth: 36
                            implicitHeight: 36
                            radius: 18
                            color: Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.15)
                            Kirigami.Icon {
                                anchors.centerIn: parent
                                source: "kp-login"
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
                                text: loginChoiceCard.modelData.title
                                font.pixelSize: 14
                                font.weight: Font.DemiBold
                                color: app.uiColors.text
                            }
                            QQC2.Label {
                                text: loginChoiceCard.modelData.fields?.[0]?.value || ""
                                font.pixelSize: 12
                                color: app.uiColors.secondary
                            }
                        }

                        Rectangle {
                            implicitWidth: 20
                            implicitHeight: 20
                            radius: 10
                            border.width: 2
                            border.color: (page.selectedLoginId === loginChoiceCard.modelData.id) ? app.uiColors.accent : app.uiColors.secondary
                            color: "transparent"

                            Rectangle {
                                anchors.centerIn: parent
                                implicitWidth: 10
                                implicitHeight: 10
                                radius: 5
                                color: app.uiColors.accent
                                visible: page.selectedLoginId === loginChoiceCard.modelData.id
                            }
                        }
                    }

                    MouseArea {
                        anchors.fill: parent
                        onClicked: page.selectedLoginId = loginChoiceCard.modelData.id
                    }
                }
            }

            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 8
                implicitHeight: 48
                radius: 24
                color: page.selectedLoginId ? (allowFillMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent) : (app.darkTheme ? "#333338" : "#e2e1e9")

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "kp-check"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: page.selectedLoginId ? "#ffffff" : app.uiColors.secondary
                    }

                    QQC2.Label {
                        text: "Autorizar autorrelleno"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: page.selectedLoginId ? "#ffffff" : app.uiColors.secondary
                    }
                }

                MouseArea {
                    id: allowFillMouse
                    anchors.fill: parent
                    enabled: !!page.selectedLoginId
                    onClicked: {
                        app.showPassiveNotification("Credencial enviada al navegador de forma segura.")
                        app.back()
                    }
                }
            }
        }

        // ==========================================
        // 10. FILE PICKER SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "FILE_PICKER"
            Layout.fillWidth: true
            spacing: 12

            QQC2.Label {
                text: "Archivos disponibles"
                font.pixelSize: 18
                font.weight: Font.Bold
                color: app.uiColors.text
            }

            Repeater {
                model: [
                    { name: "kryptopass-backup-2026.kpb", desc: "Copia de seguridad KryptoPass (64 KB)", icon: "document-save" },
                    { name: "protonpass-export.json", desc: "Exportación Proton Pass (128 KB)", icon: "document-open" },
                    { name: "bitwarden-export.json", desc: "Exportación Bitwarden (85 KB)", icon: "document-open" },
                    { name: "clave-publica-ana.asc", desc: "Clave pública OpenPGP (3 KB)", icon: "kp-key" },
                    { name: "clave-privada-ana.key", desc: "Clave privada OpenPGP cifrada (7 KB)", icon: "kp-lock" }
                ]

                delegate: ActionRow {
                    id: fileRow
                    required property var modelData
                    app: page.app
                    title: fileRow.modelData.name
                    subtitle: fileRow.modelData.desc
                    iconSource: fileRow.modelData.icon
                    onClicked: {
                        app.showPassiveNotification("Seleccionado: " + fileRow.modelData.name)
                        app.back()
                    }
                }
            }
        }
    }
}
