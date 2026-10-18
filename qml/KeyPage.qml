import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Controls.Material
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
import "vendor/kirigami-addons/formcard" as FormCard

Kirigami.ScrollablePage {
    id: page
    required property var app
    property string route: "KEY_LIST"
    property string reference: ""
    property string context: ""
    property var target: null

    property string searchQuery: ""
    property bool privateOnly: false
    property int selectedTab: 0

    readonly property var currentKey: (app.store.keys || []).find(k => k.id === reference) || (app.store.keys && app.store.keys[0]) || ({})

    readonly property var filteredKeys: (app.store.keys || []).filter(k => {
        if (page.privateOnly && !k.privateKey) return false
        const q = page.searchQuery.trim().toLowerCase()
        if (!q) return true
        return (k.name || "").toLowerCase().includes(q) ||
               (k.email || "").toLowerCase().includes(q) ||
               (k.fingerprint || "").toLowerCase().includes(q)
    })

    title: {
        if (route === "KEY_DETAIL") return page.currentKey.name || "Detalle de clave"
        if (route === "KEY_OPERATION") {
            const act = (app.store.keyActions || []).find(a => a.id === context)
            return act ? act.title : "Gestionar clave"
        }
        if (route === "CONTACTS") return "Contactos OpenPGP"
        if (route === "CONTACT_EDITOR") return reference === "new" ? "Nuevo contacto" : "Editar contacto"
        if (route === "CONTACT_LINK") return "Vincular contacto"
        return "Claves OpenPGP"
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
        // 1. KEY LIST SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "KEY_LIST"
            Layout.fillWidth: true
            spacing: 16

            // Search Bar
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: 52
                radius: 26
                color: app.darkTheme ? "#202024" : "#f1f0f7"
                border.width: searchInput.activeFocus ? 2 : 1
                border.color: searchInput.activeFocus ? app.uiColors.accent : (app.darkTheme ? "#333338" : "#e2e1e9")

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: 16
                    anchors.rightMargin: 12
                    spacing: 10

                    Kirigami.Icon {
                        source: "kp-search"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: app.uiColors.secondary
                    }

                    QQC2.TextField {
                        id: searchInput
                        Layout.fillWidth: true
                        Layout.fillHeight: true
                        verticalAlignment: TextInput.AlignVCenter
                        placeholderText: "Buscar por nombre, correo o huella..."
                        placeholderTextColor: app.uiColors.secondary
                        color: app.uiColors.text
                        font.pixelSize: 14
                        background: null
                        text: page.searchQuery
                        onTextChanged: page.searchQuery = text
                    }

                    QQC2.ToolButton {
                        visible: page.searchQuery.length > 0
                        implicitWidth: 32
                        implicitHeight: 32
                        display: QQC2.AbstractButton.IconOnly
                        icon.name: "dialog-close"
                        icon.color: app.uiColors.secondary
                        background: Item {}
                        onClicked: { page.searchQuery = ""; searchInput.text = "" }
                    }
                }
            }

            // Filter Chips
            RowLayout {
                Layout.fillWidth: true
                spacing: 8

                FilterChip {
                    text: "Todas"
                    checked: !page.privateOnly
                    onClicked: page.privateOnly = false
                }

                FilterChip {
                    text: "Con clave privada"
                    checked: page.privateOnly
                    onClicked: page.privateOnly = true
                }

                Item { Layout.fillWidth: true }

                AssistChip {
                    iconSource: "kp-refresh"
                    text: "Refrescar"
                    onClicked: app.preview()
                }
            }

            // Key List
            Repeater {
                model: page.filteredKeys

                delegate: Rectangle {
                    id: keyCard
                    required property var modelData
                    Layout.fillWidth: true
                    implicitHeight: cardLayout.implicitHeight + 28
                    radius: 16
                    color: keyMouse.pressed ? (app.darkTheme ? "#28282e" : "#eae9f2") : (app.darkTheme ? "#1c1b1f" : "#ffffff")
                    border.width: 1
                    border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                    Behavior on color { ColorAnimation { duration: 120 } }

                    ColumnLayout {
                        id: cardLayout
                        anchors.fill: parent
                        anchors.margins: 14
                        spacing: 12

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 12

                            // Avatar Circle
                            Rectangle {
                                implicitWidth: 44
                                implicitHeight: 44
                                radius: 22
                                color: keyCard.modelData.privateKey ? Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.15) : (app.darkTheme ? "#2a2930" : "#f0eff6")

                                Kirigami.Icon {
                                    anchors.centerIn: parent
                                    source: keyCard.modelData.privateKey ? "kp-key" : "kp-shield"
                                    implicitWidth: 22
                                    implicitHeight: 22
                                    isMask: true
                                    color: keyCard.modelData.privateKey ? app.uiColors.accent : app.uiColors.secondary
                                }
                            }

                            // Info
                            ColumnLayout {
                                Layout.fillWidth: true
                                spacing: 2

                                QQC2.Label {
                                    text: keyCard.modelData.name || "Clave OpenPGP"
                                    font.pixelSize: 15
                                    font.weight: Font.DemiBold
                                    color: app.uiColors.text
                                    Layout.fillWidth: true
                                    elide: Text.ElideRight
                                }

                                QQC2.Label {
                                    text: keyCard.modelData.email || ""
                                    font.pixelSize: 12
                                    color: app.uiColors.secondary
                                    Layout.fillWidth: true
                                    elide: Text.ElideRight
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

                        // Fingerprint snippet
                        Rectangle {
                            Layout.fillWidth: true
                            implicitHeight: 28
                            radius: 6
                            color: app.darkTheme ? "#141416" : "#f4f3f8"

                            RowLayout {
                                anchors.fill: parent
                                anchors.leftMargin: 10
                                anchors.rightMargin: 10
                                spacing: 8

                                Kirigami.Icon {
                                    source: "kp-fingerprint"
                                    implicitWidth: 14
                                    implicitHeight: 14
                                    isMask: true
                                    color: app.uiColors.secondary
                                }

                                QQC2.Label {
                                    text: keyCard.modelData.fingerprint || ""
                                    font.pixelSize: 11
                                    font.family: "Monospace"
                                    color: app.uiColors.secondary
                                    Layout.fillWidth: true
                                    elide: Text.ElideMiddle
                                }
                            }
                        }

                        // Badges Row
                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 8

                            Rectangle {
                                implicitHeight: 24
                                radius: 12
                                implicitWidth: privLabel.implicitWidth + 18
                                color: keyCard.modelData.privateKey ? Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.15) : (app.darkTheme ? "#2c2b32" : "#f0eff6")

                                QQC2.Label {
                                    id: privLabel
                                    anchors.centerIn: parent
                                    text: keyCard.modelData.privateKey ? "Tu clave privada" : "Solo clave pública"
                                    font.pixelSize: 11
                                    font.weight: Font.Medium
                                    color: keyCard.modelData.privateKey ? app.uiColors.accent : app.uiColors.secondary
                                }
                            }

                            Rectangle {
                                implicitHeight: 24
                                radius: 12
                                implicitWidth: validRow.implicitWidth + 16
                                color: app.darkTheme ? "#132d1e" : "#e6f4ea"

                                RowLayout {
                                    id: validRow
                                    anchors.centerIn: parent
                                    spacing: 4

                                    Kirigami.Icon {
                                        source: "kp-check"
                                        implicitWidth: 12
                                        implicitHeight: 12
                                        isMask: true
                                        color: "#1e8e3e"
                                    }

                                    QQC2.Label {
                                        text: "Válida"
                                        font.pixelSize: 11
                                        font.weight: Font.Medium
                                        color: "#1e8e3e"
                                    }
                                }
                            }
                        }
                    }

                    MouseArea {
                        id: keyMouse
                        anchors.fill: parent
                        onClicked: app.open("KEY_DETAIL", keyCard.modelData.id)
                    }
                }
            }

            // Empty state
            Rectangle {
                visible: page.filteredKeys.length === 0
                Layout.fillWidth: true
                implicitHeight: 160
                radius: 16
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                ColumnLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        Layout.alignment: Qt.AlignHCenter
                        source: "kp-search"
                        implicitWidth: 36
                        implicitHeight: 36
                        isMask: true
                        color: app.uiColors.secondary
                    }

                    QQC2.Label {
                        Layout.alignment: Qt.AlignHCenter
                        text: "No se encontraron claves"
                        font.pixelSize: 15
                        font.weight: Font.DemiBold
                        color: app.uiColors.text
                    }

                    QQC2.Label {
                        Layout.alignment: Qt.AlignHCenter
                        text: "Prueba con otro término o limpia los filtros"
                        font.pixelSize: 13
                        color: app.uiColors.secondary
                    }
                }
            }

            // Section: Gestión de claves
            QQC2.Label {
                text: "Gestión de claves"
                font.pixelSize: 16
                font.weight: Font.DemiBold
                color: app.uiColors.text
                Layout.topMargin: 8
            }

            ActionRow {
                app: page.app
                title: "Crear clave OpenPGP"
                subtitle: "Genera un nuevo par de claves privada y pública"
                iconSource: "kp-add"
                onClicked: app.open("KEY_OPERATION", "", "CREATE")
            }

            ActionRow {
                app: page.app
                title: "Importar clave OpenPGP"
                subtitle: "Desde un archivo .asc, .key o texto blindado"
                iconSource: "kp-download"
                onClicked: app.open("KEY_OPERATION", "", "IMPORT")
            }

            ActionRow {
                app: page.app
                title: "Obtener de servidor de claves"
                subtitle: "Descarga claves públicas desde keys.openpgp.org"
                iconSource: "globe"
                onClicked: app.open("KEY_OPERATION", "", "FETCH")
            }

            ActionRow {
                app: page.app
                title: "Contactos OpenPGP"
                subtitle: "Administra contactos y sus identidades vinculadas"
                iconSource: "kp-person"
                onClicked: app.open("CONTACTS")
            }
        }

        // ==========================================
        // 2. KEY DETAIL SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "KEY_DETAIL"
            Layout.fillWidth: true
            spacing: 16

            // Hero Card
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: heroLayout.implicitHeight + 36
                radius: 20
                color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                border.width: 1
                border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                ColumnLayout {
                    id: heroLayout
                    anchors.fill: parent
                    anchors.margins: 18
                    spacing: 12

                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 14

                        Rectangle {
                            implicitWidth: 56
                            implicitHeight: 56
                            radius: 28
                            color: page.currentKey.privateKey ? Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.15) : (app.darkTheme ? "#2a2930" : "#f0eff6")

                            Kirigami.Icon {
                                anchors.centerIn: parent
                                source: page.currentKey.privateKey ? "kp-key" : "kp-shield"
                                implicitWidth: 28
                                implicitHeight: 28
                                isMask: true
                                color: page.currentKey.privateKey ? app.uiColors.accent : app.uiColors.secondary
                            }
                        }

                        ColumnLayout {
                            Layout.fillWidth: true
                            spacing: 2

                            QQC2.Label {
                                text: page.currentKey.name || "Clave OpenPGP"
                                font.pixelSize: 18
                                font.weight: Font.Bold
                                color: app.uiColors.text
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }

                            QQC2.Label {
                                text: page.currentKey.email || ""
                                font.pixelSize: 13
                                color: app.uiColors.secondary
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }
                        }
                    }

                    // Full Fingerprint Box with Copy Button
                    Rectangle {
                        Layout.fillWidth: true
                        implicitHeight: fprintLayout.implicitHeight + 16
                        radius: 10
                        color: app.darkTheme ? "#141416" : "#f4f3f8"

                        RowLayout {
                            id: fprintLayout
                            anchors.fill: parent
                            anchors.leftMargin: 12
                            anchors.rightMargin: 8
                            spacing: 8

                            ColumnLayout {
                                Layout.fillWidth: true
                                spacing: 2

                                QQC2.Label {
                                    text: "HUELLA DIGITAL OPENPGP"
                                    font.pixelSize: 10
                                    font.weight: Font.DemiBold
                                    color: app.uiColors.secondary
                                }

                                QQC2.Label {
                                    text: page.currentKey.fingerprint || "Sin huella"
                                    font.pixelSize: 12
                                    font.family: "Monospace"
                                    color: app.uiColors.text
                                    Layout.fillWidth: true
                                    wrapMode: Text.WrapAnywhere
                                }
                            }

                            QQC2.ToolButton {
                                implicitWidth: 36
                                implicitHeight: 36
                                display: QQC2.AbstractButton.IconOnly
                                icon.name: "kp-copy"
                                icon.color: app.uiColors.accent
                                background: Rectangle {
                                    radius: 18
                                    color: parent.pressed ? (app.darkTheme ? "#2c2c34" : "#e5e4ed") : "transparent"
                                }
                                onClicked: app.copyText(page.currentKey.fingerprint || "", "Huella digital")
                            }
                        }
                    }
                }
            }

            // Tab Buttons
            RowLayout {
                Layout.fillWidth: true
                spacing: 8

                FilterChip {
                    text: "Resumen"
                    checked: page.selectedTab === 0
                    onClicked: page.selectedTab = 0
                }

                FilterChip {
                    text: "Identidades"
                    checked: page.selectedTab === 1
                    onClicked: page.selectedTab = 1
                }

                FilterChip {
                    text: "Subclaves"
                    checked: page.selectedTab === 2
                    onClicked: page.selectedTab = 2
                }

                FilterChip {
                    text: "Acciones"
                    checked: page.selectedTab === 3
                    onClicked: page.selectedTab = 3
                }
            }

            // --- Tab 0: Resumen ---
            ColumnLayout {
                visible: page.selectedTab === 0
                Layout.fillWidth: true
                spacing: 12

                ValueCard {
                    app: page.app
                    label: "Tipo de material"
                    value: page.currentKey.privateKey ? "Clave privada y pública disponibles" : "Solo clave pública"
                }

                ValueCard {
                    app: page.app
                    label: "Algoritmo y longitud"
                    value: "RSA · 3072 bits (Cifrado y firma)"
                }

                ValueCard {
                    app: page.app
                    label: "Caducidad"
                    value: "16 de octubre de 2028 (Válida)"
                }

                QQC2.Label {
                    text: "Acciones rápidas"
                    font.pixelSize: 15
                    font.weight: Font.DemiBold
                    color: app.uiColors.text
                    Layout.topMargin: 6
                }

                ActionRow {
                    app: page.app
                    title: "Copiar clave pública"
                    subtitle: "Formato blindado ASCII Armor"
                    iconSource: "kp-copy"
                    onClicked: app.open("KEY_OPERATION", page.currentKey.id, "COPY_PUBLIC")
                }

                ActionRow {
                    app: page.app
                    title: "Exportar clave pública"
                    subtitle: "Guardar como archivo .asc"
                    iconSource: "kp-upload"
                    onClicked: app.open("KEY_OPERATION", page.currentKey.id, "EXPORT_PUBLIC")
                }

                ActionRow {
                    app: page.app
                    title: "Cambiar caducidad"
                    subtitle: "Extender o modificar fecha límite"
                    iconSource: "chronometer"
                    onClicked: app.open("KEY_OPERATION", page.currentKey.id, "EXPIRY")
                }

                ActionRow {
                    visible: page.currentKey.privateKey
                    app: page.app
                    title: "Cambiar frase de contraseña"
                    subtitle: "Protege la clave privada en disco"
                    iconSource: "kp-lock"
                    onClicked: app.open("KEY_OPERATION", page.currentKey.id, "PASSPHRASE")
                }
            }

            // --- Tab 1: Identidades ---
            ColumnLayout {
                visible: page.selectedTab === 1
                Layout.fillWidth: true
                spacing: 12

                Rectangle {
                    Layout.fillWidth: true
                    implicitHeight: idenLayout.implicitHeight + 28
                    radius: 16
                    color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                    border.width: 1
                    border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                    ColumnLayout {
                        id: idenLayout
                        anchors.fill: parent
                        anchors.margins: 14
                        spacing: 10

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 8

                            QQC2.Label {
                                text: (page.currentKey.name || "") + " <" + (page.currentKey.email || "") + ">"
                                font.pixelSize: 15
                                font.weight: Font.DemiBold
                                color: app.uiColors.text
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }

                            Rectangle {
                                implicitHeight: 22
                                radius: 11
                                implicitWidth: mainLabel.implicitWidth + 14
                                color: Qt.rgba(app.uiColors.accent.r, app.uiColors.accent.g, app.uiColors.accent.b, 0.15)

                                QQC2.Label {
                                    id: mainLabel
                                    anchors.centerIn: parent
                                    text: "Principal"
                                    font.pixelSize: 10
                                    font.weight: Font.Medium
                                    color: app.uiColors.accent
                                }
                            }
                        }

                        QQC2.Label {
                            text: "Nivel de confianza: Totalmente válida · Certificada localmente"
                            font.pixelSize: 12
                            color: app.uiColors.secondary
                        }

                        RowLayout {
                            Layout.fillWidth: true
                            spacing: 8

                            AssistChip {
                                text: "Certificar"
                                iconSource: "kp-check"
                                onClicked: app.open("KEY_OPERATION", page.currentKey.id, "CERTIFY")
                            }

                            AssistChip {
                                text: "Revocar identidad"
                                iconSource: "dialog-warning"
                                onClicked: app.open("KEY_OPERATION", page.currentKey.id, "REVOKE_IDENTITY")
                            }
                        }
                    }
                }

                ActionRow {
                    app: page.app
                    title: "Añadir nueva identidad"
                    subtitle: "Agrega un alias con otro nombre o correo"
                    iconSource: "kp-add"
                    onClicked: app.open("KEY_OPERATION", page.currentKey.id, "ADD_IDENTITY")
                }
            }

            // --- Tab 2: Subclaves ---
            ColumnLayout {
                visible: page.selectedTab === 2
                Layout.fillWidth: true
                spacing: 12

                Repeater {
                    model: [
                        { title: "Clave primaria", algo: "RSA · 3072 bits", uses: "Certificación y Firma", id: "0x1A2B3C" },
                        { title: "Subclave de cifrado", algo: "RSA · 3072 bits", uses: "Cifrado de datos", id: "0x4D5E6F" },
                        { title: "Subclave de autenticación", algo: "Ed25519", uses: "Autenticación SSH y firmas rápidas", id: "0x7A8B9C" }
                    ]

                    delegate: Rectangle {
                        required property var modelData
                        Layout.fillWidth: true
                        implicitHeight: subLayout.implicitHeight + 24
                        radius: 14
                        color: app.darkTheme ? "#1c1b1f" : "#ffffff"
                        border.width: 1
                        border.color: app.darkTheme ? "#2c2c32" : "#e7e5ed"

                        ColumnLayout {
                            id: subLayout
                            anchors.fill: parent
                            anchors.margins: 14
                            spacing: 6

                            RowLayout {
                                Layout.fillWidth: true
                                spacing: 8

                                QQC2.Label {
                                    text: modelData.title
                                    font.pixelSize: 14
                                    font.weight: Font.DemiBold
                                    color: app.uiColors.text
                                    Layout.fillWidth: true
                                }

                                QQC2.Label {
                                    text: modelData.id
                                    font.pixelSize: 11
                                    font.family: "Monospace"
                                    color: app.uiColors.secondary
                                }
                            }

                            QQC2.Label {
                                text: modelData.algo + " — " + modelData.uses
                                font.pixelSize: 12
                                color: app.uiColors.secondary
                            }
                        }
                    }
                }

                ActionRow {
                    app: page.app
                    title: "Añadir subclave"
                    subtitle: "Crea una subclave adicional para cifrado o firma"
                    iconSource: "kp-add"
                    onClicked: app.open("KEY_OPERATION", page.currentKey.id, "ADD_SUBKEY")
                }
            }

            // --- Tab 3: Respaldo y Acciones ---
            ColumnLayout {
                visible: page.selectedTab === 3
                Layout.fillWidth: true
                spacing: 12

                ActionRow {
                    visible: page.currentKey.privateKey
                    app: page.app
                    title: "Respaldar clave privada"
                    subtitle: "Exporta una copia segura protegida por contraseña"
                    iconSource: "kp-download"
                    onClicked: app.open("KEY_OPERATION", page.currentKey.id, "BACKUP_PRIVATE")
                }

                ActionRow {
                    app: page.app
                    title: "Generar certificado de revocación"
                    subtitle: "Guarda un archivo de emergencia para invalidar la clave"
                    iconSource: "document-save"
                    onClicked: app.open("KEY_OPERATION", page.currentKey.id, "REVOCATION_CERTIFICATE")
                }

                ActionRow {
                    app: page.app
                    title: "Eliminar material local"
                    subtitle: "Borra la clave de este dispositivo"
                    iconSource: "kp-trash"
                    iconColor: "#ef4444"
                    onClicked: app.open("KEY_OPERATION", page.currentKey.id, "DELETE")
                }
            }
        }

        // ==========================================
        // 3. KEY OPERATION SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "KEY_OPERATION"
            Layout.fillWidth: true
            spacing: 16

            QQC2.Label {
                text: page.title
                font.pixelSize: 20
                font.weight: Font.Bold
                color: app.uiColors.text
            }

            // Info Notice Banner
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: bannerLayout.implicitHeight + 24
                radius: 12
                color: (page.context === "DELETE" || page.context === "BACKUP_PRIVATE") ? (app.darkTheme ? "#2e1215" : "#fdf2f2") : (app.darkTheme ? "#132130" : "#eff6ff")
                border.width: 1
                border.color: (page.context === "DELETE" || page.context === "BACKUP_PRIVATE") ? "#f87171" : "#60a5fa"

                RowLayout {
                    id: bannerLayout
                    anchors.fill: parent
                    anchors.margins: 12
                    spacing: 12

                    Kirigami.Icon {
                        source: (page.context === "DELETE" || page.context === "BACKUP_PRIVATE") ? "dialog-warning" : "kp-info"
                        implicitWidth: 22
                        implicitHeight: 22
                        isMask: true
                        color: (page.context === "DELETE" || page.context === "BACKUP_PRIVATE") ? "#ef4444" : "#3b82f6"
                    }

                    QQC2.Label {
                        Layout.fillWidth: true
                        text: {
                            if (page.context === "CREATE") return "Crea tu par de claves para cifrar y firmar tus credenciales con total soberanía criptográfica."
                            if (page.context === "IMPORT") return "Puedes importar cualquier clave pública o privada OpenPGP desde un archivo o pegando el bloque de texto blindado."
                            if (page.context === "FETCH") return "Descarga y actualiza claves públicas directamente desde la red de servidores OpenPGP federados."
                            if (page.context === "BACKUP_PRIVATE") return "¡ADVERTENCIA! Nunca expongas tu clave privada sin cifrar. Guárdala únicamente en almacenamiento seguro y bajo contraseña fuerte."
                            if (page.context === "DELETE") return "Esta acción borrará el material de la clave localmente. Si no tienes copia de seguridad, no podrás volver a descifrar tus secretos."
                            if (page.context === "REVOCATION_CERTIFICATE") return "Un certificado de revocación te permite invalidar tu clave si alguna vez pierdes el acceso o se ve comprometida."
                            return "Configura los parámetros para aplicar la operación en tu llavero OpenPGP."
                        }
                        font.pixelSize: 13
                        wrapMode: Text.Wrap
                        color: app.uiColors.text
                    }
                }
            }

            // Dynamic Form Fields based on operation
            ColumnLayout {
                Layout.fillWidth: true
                spacing: 12

                // CREATE / ADD_IDENTITY
                ColumnLayout {
                    visible: page.context === "CREATE" || page.context === "ADD_IDENTITY"
                    Layout.fillWidth: true
                    spacing: 12

                    FieldEditor {
                        app: page.app
                        label: "Nombre completo"
                        placeholder: "Ej. Gabriel Maizo"
                    }

                    FieldEditor {
                        app: page.app
                        label: "Correo electrónico"
                        placeholder: "usuario@ejemplo.com"
                    }

                    QQC2.Label {
                        text: "Algoritmo criptográfico"
                        font.pixelSize: 14
                        font.weight: Font.DemiBold
                        color: app.uiColors.text
                        Layout.topMargin: 4
                    }

                    RowLayout {
                        Layout.fillWidth: true
                        spacing: 8
                        FilterChip { text: "Ed25519 (Moderno)"; checked: true; onClicked: {} }
                        FilterChip { text: "RSA 3072"; checked: false; onClicked: {} }
                        FilterChip { text: "RSA 4096"; checked: false; onClicked: {} }
                    }
                }

                // IMPORT
                ColumnLayout {
                    visible: page.context === "IMPORT"
                    Layout.fillWidth: true
                    spacing: 12

                    ActionRow {
                        app: page.app
                        title: "Elegir archivo OpenPGP"
                        subtitle: "Archivos .asc, .key o .gpg"
                        iconSource: "document-open"
                        onClicked: app.open("FILE_PICKER", "", "key")
                    }

                    FieldEditor {
                        app: page.app
                        label: "O pega el texto blindado ASCII Armor"
                        placeholder: "-----BEGIN PGP PUBLIC KEY BLOCK-----..."
                        multiline: true
                    }
                }

                // FETCH
                ColumnLayout {
                    visible: page.context === "FETCH"
                    Layout.fillWidth: true
                    spacing: 12

                    FieldEditor {
                        app: page.app
                        label: "Huella digital o correo"
                        placeholder: "A10B... o correo@ejemplo.com"
                    }

                    FieldEditor {
                        app: page.app
                        label: "Servidor de claves (Keyserver)"
                        value: "hkps://keys.openpgp.org"
                    }
                }

                // EXPORT_PUBLIC / COPY_PUBLIC
                ColumnLayout {
                    visible: page.context === "EXPORT_PUBLIC" || page.context === "COPY_PUBLIC"
                    Layout.fillWidth: true
                    spacing: 12

                    FieldEditor {
                        app: page.app
                        label: "Bloque de clave pública"
                        value: "-----BEGIN PGP PUBLIC KEY BLOCK-----\nVersion: KryptoPass OpenPGP 2.0\n\nmQGNBGba...DEMOSTRACION-SIN-MATERIAL-REAL...788=\n-----END PGP PUBLIC KEY BLOCK-----"
                        multiline: true
                    }
                }
            }

            // Primary Action Button
            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 12
                implicitHeight: 48
                radius: 24
                color: page.context === "DELETE" ? (opMouse.pressed ? "#b91c1c" : "#dc2626") : (opMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent)
                Behavior on color { ColorAnimation { duration: 100 } }

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: page.context === "DELETE" ? "kp-trash" : "kp-check"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: page.context === "DELETE" ? "Confirmar eliminación" : "Aplicar operación"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: opMouse
                    anchors.fill: parent
                    onClicked: {
                        if (page.context === "DELETE") {
                            app.confirmAction("¿Eliminar clave del dispositivo?", () => {
                                app.preview()
                                app.back()
                            })
                        } else {
                            app.preview()
                            app.back()
                        }
                    }
                }
            }
        }

        // ==========================================
        // 4. CONTACTS SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "CONTACTS" || page.route === "CONTACT_LINK"
            Layout.fillWidth: true
            spacing: 16

            QQC2.Label {
                text: "Contactos conocidos"
                font.pixelSize: 18
                font.weight: Font.Bold
                color: app.uiColors.text
            }

            Repeater {
                model: app.store.keys || []

                delegate: ActionRow {
                    id: contactRow
                    required property var modelData
                    app: page.app
                    title: contactRow.modelData.name || "Contacto"
                    subtitle: contactRow.modelData.email || ""
                    iconSource: "kp-person"
                    onClicked: {
                        if (page.route === "CONTACT_LINK") {
                            app.preview()
                            app.back()
                        } else {
                            app.open("CONTACT_EDITOR", contactRow.modelData.id)
                        }
                    }
                }
            }

            Rectangle {
                visible: page.route === "CONTACTS"
                Layout.fillWidth: true
                Layout.topMargin: 8
                implicitHeight: 48
                radius: 24
                color: newContactMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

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
                        text: "Nuevo contacto"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: newContactMouse
                    anchors.fill: parent
                    onClicked: app.open("CONTACT_EDITOR", "new")
                }
            }
        }

        // ==========================================
        // 5. CONTACT EDITOR SCREEN
        // ==========================================
        ColumnLayout {
            visible: page.route === "CONTACT_EDITOR"
            Layout.fillWidth: true
            spacing: 14

            FieldEditor {
                app: page.app
                label: "Nombre completo"
                value: page.reference === "new" ? "" : (page.currentKey.name || "")
            }

            FieldEditor {
                app: page.app
                label: "Correo electrónico"
                value: page.reference === "new" ? "" : (page.currentKey.email || "")
            }

            FieldEditor {
                app: page.app
                label: "Teléfono"
                placeholder: "+34 600 000 000"
            }

            FieldEditor {
                app: page.app
                label: "Organización"
                placeholder: "Empresa o equipo"
            }

            ActionRow {
                app: page.app
                title: "Huella digital vinculada"
                subtitle: page.currentKey.fingerprint || "Ninguna clave vinculada"
                iconSource: "kp-key"
                onClicked: app.open("RECIPIENTS")
            }

            Rectangle {
                Layout.fillWidth: true
                Layout.topMargin: 12
                implicitHeight: 48
                radius: 24
                color: saveContactMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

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
                        text: "Guardar contacto"
                        font.pixelSize: 14
                        font.weight: Font.Medium
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: saveContactMouse
                    anchors.fill: parent
                    onClicked: {
                        app.preview()
                        app.back()
                    }
                }
            }
        }
    }
}
