import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Controls.Material
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
import "vendor/kirigami-addons/formcard" as FormCard

Kirigami.ScrollablePage {
    id: page
    required property var app
    property string route
    property string reference: ""
    property string context: ""
    property var target
    property var draft: ({})
    property string savedSnapshot: ""
    property bool editing: route === "ENTRY_EDITOR"
    property var current: editing ? draft : app.entry(reference) || ({})
    readonly property var related: current?.relatedEntry ? app.entry(current.relatedEntry) : null
    readonly property var displayFields: {
        const list = page.current.fields || []
        if (page.current.kind === "LOGIN") {
            return list.filter(f => {
                const l = (f.label || "").toLowerCase()
                return !l.includes("totp") && !l.includes("semilla")
            })
        }
        return list
    }
    property bool dirty: editing && savedSnapshot !== "" && JSON.stringify(draft) !== savedSnapshot
    readonly property bool canSave: (draft.title || "").trim().length > 0 && (draft.recipients || []).length > 0
    property bool notePreviewMode: false
    onBackRequested: event => {
        event.accepted = true
        app.back()
    }
    title: editing ? (reference === "new" ? "Nuevo elemento" : "Editar elemento") : "Detalle del elemento"

    topPadding: 16
    bottomPadding: 32
    leftPadding: 20
    rightPadding: 20
    verticalScrollBarPolicy: QQC2.ScrollBar.AlwaysOff

    function change(name, value) { const next = JSON.parse(JSON.stringify(draft)); next[name] = value; draft = next }
    function fieldChange(index, value) { const fields = JSON.parse(JSON.stringify(draft.fields)); fields[index].value = value; change("fields", fields) }
    function startEditing() {
        const existing = app.entry(reference)
        if (existing) draft = JSON.parse(JSON.stringify(existing))
        savedSnapshot = JSON.stringify(draft)
        editing = true
    }
    function save() {
        if (app.run("saveEntry", { entry: draft })) {
            savedSnapshot = JSON.stringify(draft)
            if (page.route !== "ENTRY_EDITOR") page.editing = false
            else app.back()
        }
    }

    Component.onCompleted: {
        if (!editing) return
        const existing = app.entry(reference)
        if (existing) draft = JSON.parse(JSON.stringify(existing))
        else {
            const kind = app.kind(context)
            draft = {
                id: "new",
                title: "",
                kind: kind.id,
                folder: target?.route === "VAULT" ? target.reference : "",
                fields: kind.fields.map(f => Object.assign({}, f, { value: "" })),
                notes: "",
                favorite: false,
                trashed: false,
                recipients: ["ana"],
                relatedEntry: "",
                appearance: { icon: kind.icon, color: "#3daee9" }
            }
        }
        savedSnapshot = JSON.stringify(draft)
    }

    actions: editing ? [saveAction, cancelAction] : []
    Kirigami.Action { id: saveAction; text: "Guardar"; icon.name: "document-save"; enabled: page.canSave; onTriggered: page.save() }
    Kirigami.Action { id: cancelAction; text: "Cancelar"; icon.name: "dialog-close"; onTriggered: app.back() }

    // Custom slim scrollbar matching VaultPage
    QQC2.ScrollBar.vertical: QQC2.ScrollBar {
        id: vbar
        parent: page.flickable
        anchors.top: page.flickable ? page.flickable.top : undefined
        anchors.right: page.flickable ? page.flickable.right : undefined
        anchors.bottom: page.flickable ? page.flickable.bottom : undefined
        anchors.rightMargin: 2
        policy: QQC2.ScrollBar.AsNeeded
        contentItem: Rectangle {
            implicitWidth: 4
            implicitHeight: 48
            radius: 2
            color: app.uiColors.secondary
            opacity: vbar.active ? 0.7 : 0.0
            Behavior on opacity { NumberAnimation { duration: 250 } }
        }
    }

    // ================= DETAIL VIEW =================
    ColumnLayout {
        visible: !page.editing
        width: page.width - page.leftPadding - page.rightPadding
        spacing: 16

        // 1. Header Row (KindBadge, Title, Kind Subtitle, Favorite Toggle)
        RowLayout {
            Layout.fillWidth: true
            spacing: 16

            KindBadge {
                app: page.app
                entry: page.current
                kind: page.current.kind || "LOGIN"
                badgeSize: 64
                radius: 18
            }

            ColumnLayout {
                Layout.fillWidth: true
                spacing: 2

                QQC2.Label {
                    text: page.current.title || ""
                    font.pixelSize: 22
                    font.weight: Font.DemiBold
                    color: app.uiColors.text
                    Layout.fillWidth: true
                    wrapMode: Text.Wrap
                }

                QQC2.Label {
                    text: app.kind(page.current.kind)?.title || ""
                    font.pixelSize: 14
                    color: app.uiColors.secondary
                    Layout.fillWidth: true
                }
            }

            QQC2.ToolButton {
                implicitWidth: 48
                implicitHeight: 48
                icon.name: page.current.favorite ? "kp-star" : "kp-star-outline"
                icon.color: page.current.favorite ? "#f59e0b" : app.uiColors.secondary
                icon.width: 26
                icon.height: 26
                display: QQC2.AbstractButton.IconOnly
                onClicked: app.run("favorite", { id: page.reference })
            }
        }

        // 2. Assist Chips (Folder and Recipients)
        RowLayout {
            Layout.fillWidth: true
            spacing: 8

            AssistChip {
                app: page.app
                iconSource: "kp-folder"
                iconColor: app.uiColors.accent
                text: app.folder(page.current.folder)?.name || "Sin carpeta"
                onClicked: app.open("MOVE_ENTRY", page.current.id, "", page)
            }

            AssistChip {
                app: page.app
                iconSource: "kp-key"
                iconColor: app.uiColors.accent
                text: {
                    const count = (page.current.recipients || []).length || 1
                    return count === 1 ? "1 clave con acceso" : (count + " claves con acceso")
                }
                onClicked: app.open("RECIPIENTS", page.current.id, "", page)
            }

            Item { Layout.fillWidth: true }
        }

        // 3. Historical Version Notice (if VERSION_DETAIL)
        Rectangle {
            visible: page.route === "VERSION_DETAIL"
            Layout.fillWidth: true
            radius: 14
            color: app.darkTheme ? "#2a2215" : "#fef3c7"
            border.width: app.darkTheme ? 0 : 1
            border.color: "#f59e0b"
            implicitHeight: Math.max(52, versionNoticeLayout.implicitHeight + 20)

            RowLayout {
                id: versionNoticeLayout
                anchors.fill: parent
                anchors.margins: 14
                spacing: 12

                Kirigami.Icon {
                    source: "dialog-warning"
                    implicitWidth: 20
                    implicitHeight: 20
                    color: "#f59e0b"
                }

                QQC2.Label {
                    text: "Versión histórica · solo lectura"
                    color: app.uiColors.text
                    font.pixelSize: 13
                    Layout.fillWidth: true
                    wrapMode: Text.Wrap
                }
            }
        }

        // 4. TOTP Authenticator Card (for LOGIN and TOTP kinds)
        Rectangle {
            visible: page.current.kind === "LOGIN" || page.current.kind === "TOTP"
            Layout.fillWidth: true
            radius: 16
            color: app.darkTheme ? "#1e3050" : "#dbe4f6"
            border.width: app.darkTheme ? 0 : 1
            border.color: "#bfdbfe"
            implicitHeight: totpLayout.implicitHeight + 40

            ColumnLayout {
                id: totpLayout
                anchors.fill: parent
                anchors.margins: 20
                spacing: 8

                QQC2.Label {
                    text: "Código de ejemplo"
                    font.pixelSize: 12
                    font.weight: Font.Medium
                    color: app.darkTheme ? "#93c5fd" : "#1d4ed8"
                }

                QQC2.Label {
                    text: "123  456"
                    font.pixelSize: 34
                    font.family: "Monospace"
                    font.weight: Font.Normal
                    font.letterSpacing: 2
                    color: app.darkTheme ? "#ffffff" : "#0f172a"
                }

                Item {
                    Layout.fillWidth: true
                    implicitHeight: 4

                    Rectangle {
                        anchors.fill: parent
                        radius: 2
                        color: app.darkTheme ? Qt.rgba(1, 1, 1, 0.15) : Qt.rgba(0, 0, 0, 0.1)
                    }

                    Rectangle {
                        anchors.left: parent.left
                        anchors.top: parent.top
                        anchors.bottom: parent.bottom
                        width: parent.width * 0.65
                        radius: 2
                        color: app.uiColors.accent
                    }
                }

                QQC2.Label {
                    text: "Vista estática. No es un código de autenticación válido."
                    font.pixelSize: 12
                    color: app.darkTheme ? "#94a3b8" : "#475569"
                    wrapMode: Text.Wrap
                    Layout.fillWidth: true
                }

                RowLayout {
                    Layout.fillWidth: true
                    spacing: 8
                    Layout.topMargin: 4

                    AssistChip {
                        text: "Ver código QR"
                        iconSource: "kp-qr"
                        onClicked: app.open("QR", page.reference)
                    }

                    AssistChip {
                        text: "Copiar semilla"
                        iconSource: "kp-copy"
                        onClicked: app.copyText("JBSWY3DPEHPK3PXP", "Semilla TOTP")
                    }
                }
            }
        }

        // 5. Note Markdown Content (if NOTE kind)
        Rectangle {
            visible: page.current.kind === "NOTE" && (page.current.fields?.length || 0) > 0
            Layout.fillWidth: true
            radius: 14
            color: app.uiColors.card
            border.width: app.darkTheme ? 0 : 1
            border.color: "#e2e1e9"
            implicitHeight: noteLayout.implicitHeight + 36

            ColumnLayout {
                id: noteLayout
                anchors.fill: parent
                anchors.margins: 18
                spacing: 6

                QQC2.Label {
                    text: page.current.fields?.[0]?.label || "Contenido"
                    font.pixelSize: 12
                    font.weight: Font.Medium
                    color: app.uiColors.secondary
                }

                QQC2.Label {
                    text: page.current.fields?.[0]?.value || ""
                    font.pixelSize: 15
                    color: app.uiColors.text
                    wrapMode: Text.Wrap
                    textFormat: Text.MarkdownText
                    Layout.fillWidth: true
                }
            }
        }

        // 6. Value Cards for Fields
        Repeater {
            model: page.current.kind === "NOTE" ? (page.current.fields?.slice(1) || []) : page.displayFields
            delegate: ValueCard {
                required property var modelData
                app: page.app
                label: modelData.label || ""
                value: modelData.value || ""
                secret: modelData.secret || false
                multiline: modelData.multiline || false
            }
        }

        // 7. Notes Card (if present)
        ValueCard {
            visible: !!page.current.notes && page.current.notes.length > 0
            app: page.app
            label: "Notas"
            value: page.current.notes || ""
            multiline: true
        }

        // 8. Show QR Action Row (for WIFI, TOTP, and LOGIN)
        ActionRow {
            visible: ["WIFI", "TOTP", "LOGIN"].includes(page.current.kind)
            app: page.app
            title: "Mostrar código QR"
            iconSource: "kp-qr"
            onClicked: app.open("QR", page.current.id)
        }

        // 9. Organization Section
        QQC2.Label {
            text: "Organización"
            font.pixelSize: 14
            font.weight: Font.DemiBold
            color: app.uiColors.accent
            Layout.topMargin: 8
        }

        // Related entry row (if exists)
        ActionRow {
            visible: !!page.related
            app: page.app
            title: page.related?.title || ""
            subtitle: "Elemento relacionado"
            iconSource: page.related ? ("kp-" + page.related.kind.toLowerCase()) : ""
            onClicked: if (page.related) app.open("ENTRY_DETAIL", page.related.id)
        }

        // Link / Change Relation
        ActionRow {
            app: page.app
            title: "Cambiar relación"
            subtitle: page.related ? "Toca para cambiar o quitar el vínculo" : "Sin elemento relacionado"
            iconSource: "kp-link"
            onClicked: app.open("MOVE_ENTRY", page.current.id, "related", page)
        }

        // History & Activity (for LOGIN)
        ActionRow {
            visible: page.current.kind === "LOGIN"
            app: page.app
            title: "Historial"
            subtitle: "Versiones anteriores de este elemento"
            iconSource: "kp-history"
            onClicked: app.open("HISTORY", page.current.id)
        }

        ActionRow {
            visible: page.current.kind === "LOGIN"
            app: page.app
            title: "Actividad"
            iconSource: "kp-timeline"
            onClicked: app.open("ACTIVITY", page.current.id)
        }

        // 10. Footer Action Buttons
        Rectangle {
            visible: page.route === "VERSION_DETAIL"
            Layout.fillWidth: true
            Layout.topMargin: 12
            implicitHeight: 48
            radius: 24
            color: restVerMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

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
                    text: "Restaurar esta versión"
                    font.pixelSize: 14
                    font.weight: Font.Medium
                    color: "#ffffff"
                }
            }

            MouseArea {
                id: restVerMouse
                anchors.fill: parent
                onClicked: {
                    app.showPassiveNotification("Versión restaurada con éxito.")
                    app.back()
                }
            }
        }

        Rectangle {
            visible: !page.current.trashed && page.route !== "VERSION_DETAIL"
            Layout.fillWidth: true
            Layout.topMargin: 12
            implicitHeight: 48
            radius: 24
            color: editMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent
            Behavior on color { ColorAnimation { duration: 100 } }

            RowLayout {
                anchors.centerIn: parent
                spacing: 8

                Kirigami.Icon {
                    source: "kp-edit"
                    implicitWidth: 20
                    implicitHeight: 20
                    isMask: true
                    color: "#ffffff"
                }

                QQC2.Label {
                    text: "Editar elemento"
                    font.pixelSize: 14
                    font.weight: Font.Medium
                    color: "#ffffff"
                }
            }

            MouseArea {
                id: editMouse
                anchors.fill: parent
                onClicked: page.startEditing()
            }
        }

        Rectangle {
            visible: !!page.current.trashed
            Layout.fillWidth: true
            implicitHeight: 48
            radius: 24
            color: restoreMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent
            Behavior on color { ColorAnimation { duration: 100 } }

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
                    text: "Restaurar elemento"
                    font.pixelSize: 14
                    font.weight: Font.Medium
                    color: "#ffffff"
                }
            }

            MouseArea {
                id: restoreMouse
                anchors.fill: parent
                onClicked: {
                    if (app.run("trash", { id: page.reference })) app.back()
                }
            }
        }

        QQC2.Button {
            Layout.fillWidth: true
            Layout.preferredHeight: 44
            flat: true
            text: page.current.trashed ? "Eliminar definitivamente" : "Mover a la papelera"
            palette.buttonText: "#ef4444"
            Material.foreground: "#ef4444"
            font.pixelSize: 14
            font.weight: Font.Medium
            onClicked: app.confirmAction(text, () => {
                if (app.run("trash", { id: page.reference })) app.back()
            })
        }

        // Bottom spacer for safe insets
        Item {
            Layout.fillWidth: true
            implicitHeight: 16
        }
    }

    // ================= EDITOR VIEW =================
    ColumnLayout {
        visible: page.editing
        width: page.width - page.leftPadding - page.rightPadding
        spacing: 16

        // 1. Header: Kind Badge, Kind Title & Hint, Palette Button
        RowLayout {
            Layout.fillWidth: true
            spacing: 14

            KindBadge {
                app: page.app
                entry: page.draft
                kind: page.draft.kind || "LOGIN"
                badgeSize: 48
                radius: 14
            }

            ColumnLayout {
                Layout.fillWidth: true
                spacing: 2

                QQC2.Label {
                    text: app.kind(page.draft.kind)?.title || "Elemento"
                    font.pixelSize: 20
                    font.weight: Font.DemiBold
                    color: app.uiColors.text
                    Layout.fillWidth: true
                    elide: Text.ElideRight
                }

                QQC2.Label {
                    text: "Usa únicamente información ficticia."
                    font.pixelSize: 13
                    color: app.uiColors.secondary
                    Layout.fillWidth: true
                    elide: Text.ElideRight
                }
            }

            QQC2.ToolButton {
                implicitWidth: 44
                implicitHeight: 44
                icon.name: "kp-palette"
                icon.color: app.uiColors.text
                icon.width: 22
                icon.height: 22
                display: QQC2.AbstractButton.IconOnly
                background: Rectangle {
                    color: parent.pressed ? (app.darkTheme ? "#323236" : "#eeedf3") : app.uiColors.card
                    radius: 22
                    border.width: app.darkTheme ? 0 : 1
                    border.color: "#e2e1e9"
                }
                onClicked: app.open("APPEARANCE", page.reference, "", page)
            }
        }

        // 2. Title Field
        FieldEditor {
            app: page.app
            label: "Título"
            value: page.draft.title || ""
            onEdited: text => page.change("title", text)
        }

        // 3. Folder Selector Row
        ActionRow {
            app: page.app
            title: "Carpeta"
            subtitle: app.folder(page.draft.folder)?.name || "Sin carpeta"
            iconSource: "kp-folder"
            iconColor: app.uiColors.accent
            onClicked: app.open("MOVE_ENTRY", page.reference, "editor", page)
        }

        // 4. Section: Información del elemento
        QQC2.Label {
            text: "Información del elemento"
            font.pixelSize: 14
            font.weight: Font.DemiBold
            color: app.uiColors.accent
            Layout.topMargin: 4
        }

        // If NOTE: Edit / Preview chips
        RowLayout {
            visible: page.draft.kind === "NOTE"
            spacing: 8

            Rectangle {
                implicitWidth: 80
                implicitHeight: 32
                radius: 16
                color: !page.notePreviewMode ? (app.darkTheme ? "#3b4460" : "#dbeafe") : (app.darkTheme ? "#202024" : "#f1f0f7")
                border.width: 1
                border.color: !page.notePreviewMode ? app.uiColors.accent : (app.darkTheme ? "#3f3f46" : "#cac4d0")
                QQC2.Label {
                    anchors.centerIn: parent
                    text: "Editar"
                    font.pixelSize: 13
                    font.weight: !page.notePreviewMode ? Font.DemiBold : Font.Normal
                    color: !page.notePreviewMode ? (app.darkTheme ? "#93c5fd" : "#1d4ed8") : app.uiColors.secondary
                }
                MouseArea {
                    anchors.fill: parent
                    onClicked: page.notePreviewMode = false
                }
            }

            Rectangle {
                implicitWidth: 104
                implicitHeight: 32
                radius: 16
                color: page.notePreviewMode ? (app.darkTheme ? "#3b4460" : "#dbeafe") : (app.darkTheme ? "#202024" : "#f1f0f7")
                border.width: 1
                border.color: page.notePreviewMode ? app.uiColors.accent : (app.darkTheme ? "#3f3f46" : "#cac4d0")
                QQC2.Label {
                    anchors.centerIn: parent
                    text: "Previsualizar"
                    font.pixelSize: 13
                    font.weight: page.notePreviewMode ? Font.DemiBold : Font.Normal
                    color: page.notePreviewMode ? (app.darkTheme ? "#93c5fd" : "#1d4ed8") : app.uiColors.secondary
                }
                MouseArea {
                    anchors.fill: parent
                    onClicked: page.notePreviewMode = true
                }
            }
        }

        // Preview card for NOTE
        Rectangle {
            visible: page.draft.kind === "NOTE" && page.notePreviewMode
            Layout.fillWidth: true
            implicitHeight: Math.max(140, previewNoteLabel.implicitHeight + 32)
            radius: 12
            color: app.darkTheme ? "#202024" : "#ffffff"
            border.width: 1
            border.color: app.darkTheme ? "#3f3f46" : "#cac4d0"

            QQC2.Label {
                id: previewNoteLabel
                anchors.fill: parent
                anchors.margins: 16
                text: ((page.draft.fields && page.draft.fields[0] ? page.draft.fields[0].value : "") || page.draft.notes || "").trim() || "Vista previa vacía."
                textFormat: Text.MarkdownText
                wrapMode: Text.Wrap
                color: app.uiColors.text
                font.pixelSize: 14
            }
        }

        // Dynamic fields list
        Repeater {
            model: page.draft.fields || []
            delegate: ColumnLayout {
                id: fieldRow
                required property var modelData
                required property int index
                Layout.fillWidth: true
                spacing: 6
                visible: !(page.draft.kind === "NOTE" && fieldRow.index === 0 && page.notePreviewMode)

                FieldEditor {
                    app: page.app
                    field: fieldRow.modelData
                    label: fieldRow.modelData.label || ""
                    value: fieldRow.modelData.value || ""
                    secret: !!fieldRow.modelData.secret
                    multiline: !!fieldRow.modelData.multiline
                    onEdited: text => page.fieldChange(fieldRow.index, text)
                }

                // Password generator button
                QQC2.Button {
                    visible: {
                        const l = (fieldRow.modelData.label || "").toLowerCase()
                        return l.includes("contraseña") || l.includes("password")
                    }
                    Layout.alignment: Qt.AlignLeft
                    flat: true
                    icon.name: "kp-sparkle"
                    icon.color: app.uiColors.accent
                    icon.width: 18
                    icon.height: 18
                    text: "Generador de contraseñas"
                    Material.foreground: app.uiColors.accent
                    palette.buttonText: app.uiColors.accent
                    font.pixelSize: 13
                    font.weight: Font.Medium
                    onClicked: app.open("PASSWORD_GENERATOR", page.reference, fieldRow.index.toString(), page)
                }
            }
        }

        // If CUSTOM: Add field button
        Rectangle {
            visible: page.draft.kind === "CUSTOM"
            Layout.fillWidth: true
            implicitHeight: 44
            radius: 22
            color: addFieldMouse.pressed ? (app.darkTheme ? "#323236" : "#eeedf3") : "transparent"
            border.width: 1
            border.color: app.uiColors.accent

            RowLayout {
                anchors.centerIn: parent
                spacing: 8

                Kirigami.Icon {
                    source: "kp-add"
                    isMask: true
                    color: app.uiColors.accent
                    implicitWidth: 18
                    implicitHeight: 18
                }

                QQC2.Label {
                    text: "Añadir campo"
                    font.pixelSize: 14
                    font.weight: Font.Medium
                    color: app.uiColors.accent
                }
            }

            MouseArea {
                id: addFieldMouse
                anchors.fill: parent
                onClicked: {
                    const fields = (page.draft.fields || []).slice()
                    fields.push({ label: "Campo adicional", value: "", secret: false, multiline: false })
                    page.change("fields", fields)
                }
            }
        }

        // Additional notes for non-NOTE kinds
        FieldEditor {
            visible: page.draft.kind !== "NOTE"
            app: page.app
            label: "Notas adicionales"
            value: page.draft.notes || ""
            multiline: true
            placeholder: "Notas o comentarios adicionales..."
            onEdited: text => page.change("notes", text)
        }

        // 5. Section: Acceso
        QQC2.Label {
            text: "Acceso"
            font.pixelSize: 14
            font.weight: Font.DemiBold
            color: app.uiColors.accent
            Layout.topMargin: 4
        }

        ActionRow {
            app: page.app
            title: "Destinatarios"
            subtitle: {
                const count = (page.draft.recipients || []).length
                return count === 1 ? "1 clave con acceso" : (count + " claves con acceso")
            }
            iconSource: "kp-key"
            iconColor: app.uiColors.secondary
            onClicked: app.open("RECIPIENTS", page.reference, "", page)
        }

        ActionRow {
            app: page.app
            title: "Elemento relacionado"
            subtitle: {
                if (!page.draft.relatedEntry) return "Sin elemento relacionado"
                const e = app.entry(page.draft.relatedEntry)
                return e ? (e.title || "Elemento relacionado") : "Sin elemento relacionado"
            }
            iconSource: "kp-link"
            iconColor: app.uiColors.secondary
            onClicked: app.open("MOVE_ENTRY", page.reference, "related", page)
        }

        // 6. Favorite Toggle Row
        Rectangle {
            Layout.fillWidth: true
            implicitHeight: 52
            radius: 14
            color: app.uiColors.card
            border.width: app.darkTheme ? 0 : 1
            border.color: "#e2e1e9"

            RowLayout {
                anchors.fill: parent
                anchors.leftMargin: 16
                anchors.rightMargin: 16
                spacing: 12

                Kirigami.Icon {
                    source: page.draft.favorite ? "kp-star" : "kp-star-outline"
                    isMask: true
                    color: page.draft.favorite ? "#f59e0b" : app.uiColors.secondary
                    implicitWidth: 22
                    implicitHeight: 22
                }

                QQC2.Label {
                    text: "Marcar como favorito"
                    font.pixelSize: 15
                    color: app.uiColors.text
                    Layout.fillWidth: true
                }

                QQC2.Switch {
                    checked: !!page.draft.favorite
                    onToggled: page.change("favorite", checked)
                }
            }
        }

        // 7. Bottom Primary Save Button
        Rectangle {
            Layout.fillWidth: true
            Layout.topMargin: 8
            implicitHeight: 50
            radius: 25
            color: saveMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : (page.canSave ? app.uiColors.accent : (app.darkTheme ? "#333338" : "#d0cfe0"))
            Behavior on color { ColorAnimation { duration: 100 } }

            RowLayout {
                anchors.centerIn: parent
                spacing: 8

                Kirigami.Icon {
                    source: "kp-check"
                    implicitWidth: 20
                    implicitHeight: 20
                    isMask: true
                    color: page.canSave ? "#ffffff" : (app.darkTheme ? "#666670" : "#8e8d9e")
                }

                QQC2.Label {
                    text: "Guardar elemento"
                    font.pixelSize: 15
                    font.weight: Font.DemiBold
                    color: page.canSave ? "#ffffff" : (app.darkTheme ? "#666670" : "#8e8d9e")
                }
            }

            MouseArea {
                id: saveMouse
                anchors.fill: parent
                enabled: page.canSave
                onClicked: page.save()
            }
        }

        QQC2.Label {
            visible: !page.canSave
            text: (page.draft.title || "").trim().length === 0 ? "El título es obligatorio para guardar." : "Selecciona al menos una clave en destinatarios."
            font.pixelSize: 12
            color: "#ef4444"
            Layout.alignment: Qt.AlignHCenter
        }

        // Bottom spacer
        Item {
            Layout.fillWidth: true
            implicitHeight: 24
        }
    }
}
