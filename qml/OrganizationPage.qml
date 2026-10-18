import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Controls.Material
import QtQuick.Layouts
import org.kde.kirigami as Kirigami

Kirigami.ScrollablePage {
    id: page
    required property var app
    property string route
    property string reference: ""
    property string context: ""
    property var target
    property var draft: ({ id: reference || "new", name: "", parent: context, color: "#3daee9" })
    property string savedSnapshot: ""
    property bool dirty: route === "FOLDER_EDITOR" && savedSnapshot !== "" && JSON.stringify(draft) !== savedSnapshot
    property string selected: {
        if (context === "related") {
            return (target && target.draft && target.draft.relatedEntry !== undefined) ? target.draft.relatedEntry : (app.entry(reference)?.relatedEntry || "")
        }
        return (target && target.draft && target.draft.folder !== undefined) ? target.draft.folder : (app.entry(reference)?.folder || "")
    }
    property var selectedKeys: {
        if (target && target.draft && target.draft.recipients) return target.draft.recipients.slice()
        const entry = app.entry(reference)
        if (entry && entry.recipients) return entry.recipients.slice()
        return (app.store.selectedKeys || ["ana"]).slice()
    }
    property string selectedIcon: (target && target.draft?.appearance?.icon) || app.entry(reference)?.appearance?.icon || "folder"
    property string selectedColor: (target && target.draft?.appearance?.color) || app.entry(reference)?.appearance?.color || "#3daee9"
    property string searchQuery: ""

    onBackRequested: event => { event.accepted = true; app.back() }
    title: {
        if (route === "MOVE_ENTRY") return context === "related" ? "Elemento relacionado" : "Elegir carpeta"
        if (route === "MOVE_FOLDER") return "Mover carpeta"
        if (route === "RECIPIENTS") return "Quién tiene acceso"
        if (route === "APPEARANCE") return "Icono y color"
        if (route === "FOLDERS") return "Gestionar carpetas"
        if (route === "FOLDER_EDITOR") return reference === "new" ? "Nueva carpeta" : "Editar carpeta"
        return app.pageTitle(route)
    }

    topPadding: 16
    bottomPadding: 32
    leftPadding: 20
    rightPadding: 20
    verticalScrollBarPolicy: QQC2.ScrollBar.AlwaysOff

    // Custom slim scrollbar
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

    Component.onCompleted: {
        if (route === "FOLDER_EDITOR") {
            const f = app.folder(reference)
            if (f) draft = JSON.parse(JSON.stringify(f))
            savedSnapshot = JSON.stringify(draft)
        }
    }

    function change(name, value) {
        const copy = Object.assign({}, draft)
        copy[name] = value
        draft = copy
    }

    function apply() {
        if (route === "FOLDER_EDITOR") {
            if (!app.run("saveFolder", {folder: draft})) return
            savedSnapshot = JSON.stringify(draft)
        } else if (route === "APPEARANCE") {
            if (target && target.editing) {
                target.change("appearance", {icon: selectedIcon, color: selectedColor})
            }
        } else if (route === "RECIPIENTS") {
            if (target && target.editing) {
                target.change("recipients", selectedKeys)
            } else {
                const entry = app.entry(reference)
                if (entry) {
                    const copy = JSON.parse(JSON.stringify(entry))
                    copy.recipients = selectedKeys
                    if (!app.run("saveEntry", {entry: copy})) return
                } else if (!app.run("recipients", {keys: selectedKeys})) return
            }
        } else if (context === "related") {
            if (target && target.editing) {
                target.change("relatedEntry", selected)
            } else {
                const entry = app.entry(reference)
                if (entry) {
                    const copy = JSON.parse(JSON.stringify(entry))
                    copy.relatedEntry = selected
                    if (!app.run("saveEntry", {entry: copy})) return
                }
            }
        } else {
            // Folder assignment
            if (target && target.editing) {
                target.change("folder", selected)
            } else if (route === "MOVE_ENTRY") {
                if (!app.run("moveEntry", {id: reference, folder: selected})) return
            } else if (route === "MOVE_FOLDER") {
                const f = app.folder(reference)
                if (f) {
                    const copy = JSON.parse(JSON.stringify(f))
                    copy.parent = selected
                    if (!app.run("saveFolder", {folder: copy})) return
                }
            }
        }
        app.back()
    }

    actions: route === "FOLDERS" ? [newFolderAction] : []
    Kirigami.Action {
        id: newFolderAction
        text: "Nueva carpeta"
        icon.name: "folder-new"
        onTriggered: app.open("FOLDER_EDITOR", "new")
    }

    ColumnLayout {
        width: page.width - page.leftPadding - page.rightPadding
        spacing: 16

        // ================= SEARCH FIELD (MOVE_ENTRY / MOVE_FOLDER) =================
        Rectangle {
            visible: ["MOVE_ENTRY", "MOVE_FOLDER"].includes(route)
            Layout.fillWidth: true
            implicitHeight: 48
            radius: 12
            color: app.uiColors.card
            border.width: searchInput.activeFocus ? 2 : 1
            border.color: searchInput.activeFocus ? app.uiColors.accent : (app.darkTheme ? "#3f3f46" : "#cac4d0")
            Behavior on border.color { ColorAnimation { duration: 120 } }

            RowLayout {
                anchors.fill: parent
                anchors.leftMargin: 14
                anchors.rightMargin: 14
                spacing: 10

                Kirigami.Icon {
                    source: "kp-search"
                    isMask: true
                    color: app.uiColors.secondary
                    implicitWidth: 20
                    implicitHeight: 20
                }

                QQC2.TextField {
                    id: searchInput
                    Layout.fillWidth: true
                    Layout.fillHeight: true
                    verticalAlignment: TextInput.AlignVCenter
                    placeholderText: page.context === "related" ? "Buscar elemento..." : "Buscar carpeta..."
                    placeholderTextColor: app.uiColors.secondary
                    color: app.uiColors.text
                    font.pixelSize: 14
                    background: null
                    leftPadding: 0
                    rightPadding: 0
                    topPadding: 0
                    bottomPadding: 0
                    text: page.searchQuery
                    onTextEdited: page.searchQuery = text
                }

                QQC2.ToolButton {
                    visible: page.searchQuery.length > 0
                    implicitWidth: 32
                    implicitHeight: 32
                    icon.name: "dialog-close"
                    icon.color: app.uiColors.secondary
                    display: QQC2.AbstractButton.IconOnly
                    background: null
                    onClicked: { page.searchQuery = ""; searchInput.text = "" }
                }
            }
        }

        // ================= FOLDER PICKER (MOVE_ENTRY / MOVE_FOLDER) =================
        ColumnLayout {
            visible: ["MOVE_ENTRY", "MOVE_FOLDER"].includes(route) && page.context !== "related"
            Layout.fillWidth: true
            spacing: 10

            // Option 1: Root folder ("Carpeta raíz")
            Rectangle {
                visible: page.searchQuery === "" || "carpeta raíz".includes(page.searchQuery.toLowerCase()) || "raíz".includes(page.searchQuery.toLowerCase())
                Layout.fillWidth: true
                implicitHeight: 64
                radius: 14
                readonly property bool isSelected: page.selected === ""
                color: isSelected ? (app.darkTheme ? "#1e293b" : "#eff6ff") : (rootMouse.pressed ? (app.darkTheme ? "#2d2d31" : "#eeedf3") : app.uiColors.card)
                border.width: isSelected ? 2 : (app.darkTheme ? 0 : 1)
                border.color: isSelected ? app.uiColors.accent : "#e2e1e9"
                Behavior on color { ColorAnimation { duration: 120 } }

                RowLayout {
                    anchors.fill: parent
                    anchors.leftMargin: 16
                    anchors.rightMargin: 16
                    spacing: 14

                    Rectangle {
                        implicitWidth: 40
                        implicitHeight: 40
                        radius: 12
                        color: app.darkTheme ? "#2d2d32" : "#f1f0f7"

                        Kirigami.Icon {
                            anchors.centerIn: parent
                            source: "kp-folder"
                            isMask: true
                            color: isSelected ? app.uiColors.accent : app.uiColors.text
                            implicitWidth: 22
                            implicitHeight: 22
                        }
                    }

                    ColumnLayout {
                        Layout.fillWidth: true
                        spacing: 2

                        QQC2.Label {
                            text: "Carpeta raíz"
                            font.pixelSize: 15
                            font.weight: isSelected ? Font.DemiBold : Font.Normal
                            color: app.uiColors.text
                            Layout.fillWidth: true
                            elide: Text.ElideRight
                        }

                        QQC2.Label {
                            text: "Sin carpeta superior"
                            font.pixelSize: 13
                            color: app.uiColors.secondary
                            Layout.fillWidth: true
                            elide: Text.ElideRight
                        }
                    }

                    // Radio indicator
                    Rectangle {
                        implicitWidth: 22
                        implicitHeight: 22
                        radius: 11
                        color: "transparent"
                        border.width: 2
                        border.color: isSelected ? app.uiColors.accent : app.uiColors.secondary

                        Rectangle {
                            anchors.centerIn: parent
                            implicitWidth: 12
                            implicitHeight: 12
                            radius: 6
                            color: app.uiColors.accent
                            visible: isSelected
                        }
                    }
                }

                MouseArea {
                    id: rootMouse
                    anchors.fill: parent
                    onClicked: page.selected = ""
                }
            }

            // Folder items list
            Repeater {
                model: {
                    const query = page.searchQuery.toLowerCase().trim()
                    const folders = app.store.folders || []
                    return folders.filter(f => {
                        if (page.route === "MOVE_FOLDER" && f.id === page.reference) return false
                        if (!query) return true
                        return (f.name || "").toLowerCase().includes(query) || (app.folderPath(f.parent) || "").toLowerCase().includes(query)
                    })
                }
                delegate: Rectangle {
                    id: folderCard
                    required property var modelData
                    required property int index
                    Layout.fillWidth: true
                    implicitHeight: 64
                    radius: 14
                    readonly property bool isSelected: page.selected === folderCard.modelData.id
                    color: isSelected ? (app.darkTheme ? "#1e293b" : "#eff6ff") : (folderMouse.pressed ? (app.darkTheme ? "#2d2d31" : "#eeedf3") : app.uiColors.card)
                    border.width: isSelected ? 2 : (app.darkTheme ? 0 : 1)
                    border.color: isSelected ? app.uiColors.accent : "#e2e1e9"
                    Behavior on color { ColorAnimation { duration: 120 } }

                    RowLayout {
                        anchors.fill: parent
                        anchors.leftMargin: 16
                        anchors.rightMargin: 16
                        spacing: 14

                        Rectangle {
                            implicitWidth: 40
                            implicitHeight: 40
                            radius: 12
                            color: Qt.alpha(folderCard.modelData.color || app.uiColors.accent, 0.15)

                            Kirigami.Icon {
                                anchors.centerIn: parent
                                source: "kp-folder"
                                isMask: true
                                color: folderCard.modelData.color || app.uiColors.accent
                                implicitWidth: 22
                                implicitHeight: 22
                            }
                        }

                        ColumnLayout {
                            Layout.fillWidth: true
                            spacing: 2

                            QQC2.Label {
                                text: folderCard.modelData.name || ""
                                font.pixelSize: 15
                                font.weight: isSelected ? Font.DemiBold : Font.Normal
                                color: app.uiColors.text
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }

                            QQC2.Label {
                                text: app.folderPath(folderCard.modelData.parent) || "Raíz"
                                font.pixelSize: 13
                                color: app.uiColors.secondary
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }
                        }

                        // Radio indicator
                        Rectangle {
                            implicitWidth: 22
                            implicitHeight: 22
                            radius: 11
                            color: "transparent"
                            border.width: 2
                            border.color: isSelected ? app.uiColors.accent : app.uiColors.secondary

                            Rectangle {
                                anchors.centerIn: parent
                                implicitWidth: 12
                                implicitHeight: 12
                                radius: 6
                                color: app.uiColors.accent
                                visible: isSelected
                            }
                        }
                    }

                    MouseArea {
                        id: folderMouse
                        anchors.fill: parent
                        onClicked: page.selected = folderCard.modelData.id
                    }
                }
            }
        }

        // ================= RELATED ENTRY PICKER (context === "related") =================
        ColumnLayout {
            visible: page.route === "MOVE_ENTRY" && page.context === "related"
            Layout.fillWidth: true
            spacing: 10

            // Button to remove link if one is set
            QQC2.Button {
                visible: !!page.selected
                Layout.fillWidth: true
                flat: true
                text: "Quitar vínculo con elemento"
                icon.name: "dialog-close"
                Material.foreground: "#ef4444"
                palette.buttonText: "#ef4444"
                font.pixelSize: 14
                font.weight: Font.Medium
                onClicked: { page.selected = ""; page.apply() }
            }

            Repeater {
                model: {
                    const query = page.searchQuery.toLowerCase().trim()
                    const entries = app.store.entries || []
                    return entries.filter(e => {
                        if (e.id === page.reference) return false
                        if (e.trashed) return false
                        if (!query) return true
                        return (e.title || "").toLowerCase().includes(query) || (app.kind(e.kind)?.title || "").toLowerCase().includes(query)
                    })
                }
                delegate: Rectangle {
                    id: entryCard
                    required property var modelData
                    required property int index
                    Layout.fillWidth: true
                    implicitHeight: 64
                    radius: 14
                    readonly property bool isSelected: page.selected === entryCard.modelData.id
                    color: isSelected ? (app.darkTheme ? "#1e293b" : "#eff6ff") : (entryMouse.pressed ? (app.darkTheme ? "#2d2d31" : "#eeedf3") : app.uiColors.card)
                    border.width: isSelected ? 2 : (app.darkTheme ? 0 : 1)
                    border.color: isSelected ? app.uiColors.accent : "#e2e1e9"
                    Behavior on color { ColorAnimation { duration: 120 } }

                    RowLayout {
                        anchors.fill: parent
                        anchors.leftMargin: 16
                        anchors.rightMargin: 16
                        spacing: 14

                        KindBadge {
                            app: page.app
                            entry: entryCard.modelData
                            kind: entryCard.modelData.kind || "LOGIN"
                            badgeSize: 40
                            radius: 12
                        }

                        ColumnLayout {
                            Layout.fillWidth: true
                            spacing: 2

                            QQC2.Label {
                                text: entryCard.modelData.title || ""
                                font.pixelSize: 15
                                font.weight: isSelected ? Font.DemiBold : Font.Normal
                                color: app.uiColors.text
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }

                            QQC2.Label {
                                text: app.kind(entryCard.modelData.kind)?.title || ""
                                font.pixelSize: 13
                                color: app.uiColors.secondary
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }
                        }

                        // Radio indicator
                        Rectangle {
                            implicitWidth: 22
                            implicitHeight: 22
                            radius: 11
                            color: "transparent"
                            border.width: 2
                            border.color: isSelected ? app.uiColors.accent : app.uiColors.secondary

                            Rectangle {
                                anchors.centerIn: parent
                                implicitWidth: 12
                                implicitHeight: 12
                                radius: 6
                                color: app.uiColors.accent
                                visible: isSelected
                            }
                        }
                    }

                    MouseArea {
                        id: entryMouse
                        anchors.fill: parent
                        onClicked: page.selected = entryCard.modelData.id
                    }
                }
            }
        }

        // ================= RECIPIENTS (KEY SELECTOR) =================
        ColumnLayout {
            visible: page.route === "RECIPIENTS"
            Layout.fillWidth: true
            spacing: 12

            // Info banner
            Rectangle {
                Layout.fillWidth: true
                implicitHeight: bannerLayout.implicitHeight + 24
                radius: 14
                color: app.darkTheme ? "#202024" : "#f0eff6"
                border.width: app.darkTheme ? 0 : 1
                border.color: "#e2e1e9"

                RowLayout {
                    id: bannerLayout
                    anchors.fill: parent
                    anchors.margins: 14
                    spacing: 12

                    Rectangle {
                        implicitWidth: 36
                        implicitHeight: 36
                        radius: 18
                        color: Qt.alpha(app.uiColors.accent, 0.15)

                        Kirigami.Icon {
                            anchors.centerIn: parent
                            source: "kp-key"
                            isMask: true
                            color: app.uiColors.accent
                            implicitWidth: 20
                            implicitHeight: 20
                        }
                    }

                    QQC2.Label {
                        Layout.fillWidth: true
                        text: "Elige qué claves OpenPGP podrán descifrar este elemento."
                        font.pixelSize: 13
                        color: app.uiColors.text
                        wrapMode: Text.Wrap
                    }
                }
            }

            // Key cards
            Repeater {
                model: page.route === "RECIPIENTS" ? (app.store.keys || []) : []
                delegate: Rectangle {
                    id: keyCard
                    required property var modelData
                    required property int index
                    Layout.fillWidth: true
                    implicitHeight: Math.max(72, keyRow.implicitHeight + 24)
                    radius: 14
                    readonly property bool isSelected: page.selectedKeys.includes(keyCard.modelData.id)
                    color: isSelected ? (app.darkTheme ? "#1e293b" : "#eff6ff") : (keyMouse.pressed ? (app.darkTheme ? "#2d2d31" : "#eeedf3") : app.uiColors.card)
                    border.width: isSelected ? 2 : (app.darkTheme ? 0 : 1)
                    border.color: isSelected ? app.uiColors.accent : "#e2e1e9"
                    Behavior on color { ColorAnimation { duration: 120 } }

                    RowLayout {
                        id: keyRow
                        anchors.fill: parent
                        anchors.leftMargin: 16
                        anchors.rightMargin: 16
                        spacing: 12

                        // Checkbox
                        Rectangle {
                            implicitWidth: 22
                            implicitHeight: 22
                            radius: 6
                            color: isSelected ? app.uiColors.accent : "transparent"
                            border.width: 2
                            border.color: isSelected ? app.uiColors.accent : app.uiColors.secondary

                            Kirigami.Icon {
                                anchors.centerIn: parent
                                source: "kp-check"
                                isMask: true
                                color: "#ffffff"
                                implicitWidth: 14
                                implicitHeight: 14
                                visible: isSelected
                            }
                        }

                        // Key avatar
                        Rectangle {
                            implicitWidth: 40
                            implicitHeight: 40
                            radius: 12
                            color: app.darkTheme ? "#2d2d32" : "#f1f0f7"

                            Kirigami.Icon {
                                anchors.centerIn: parent
                                source: "kp-key"
                                isMask: true
                                color: isSelected ? app.uiColors.accent : app.uiColors.text
                                implicitWidth: 22
                                implicitHeight: 22
                            }
                        }

                        ColumnLayout {
                            Layout.fillWidth: true
                            spacing: 2

                            RowLayout {
                                spacing: 8

                                QQC2.Label {
                                    text: keyCard.modelData.name || ""
                                    font.pixelSize: 15
                                    font.weight: Font.DemiBold
                                    color: app.uiColors.text
                                }

                                Rectangle {
                                    visible: !!keyCard.modelData.privateKey
                                    implicitHeight: 20
                                    implicitWidth: tuClaveText.implicitWidth + 12
                                    radius: 10
                                    color: app.darkTheme ? "#064e3b" : "#dcfce7"
                                    border.width: 1
                                    border.color: app.darkTheme ? "#059669" : "#86efac"

                                    QQC2.Label {
                                        id: tuClaveText
                                        anchors.centerIn: parent
                                        text: "Tu clave"
                                        font.pixelSize: 10
                                        font.weight: Font.DemiBold
                                        color: app.darkTheme ? "#34d399" : "#15803d"
                                    }
                                }
                            }

                            QQC2.Label {
                                text: keyCard.modelData.email || ""
                                font.pixelSize: 13
                                color: app.uiColors.secondary
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }

                            QQC2.Label {
                                visible: !!keyCard.modelData.fingerprint
                                text: keyCard.modelData.fingerprint || ""
                                font.pixelSize: 11
                                font.family: "monospace"
                                color: app.uiColors.secondary
                                Layout.fillWidth: true
                                elide: Text.ElideMiddle
                            }
                        }
                    }

                    MouseArea {
                        id: keyMouse
                        anchors.fill: parent
                        onClicked: {
                            const id = keyCard.modelData.id
                            let list = page.selectedKeys.slice()
                            const idx = list.indexOf(id)
                            if (idx >= 0) list.splice(idx, 1)
                            else list.push(id)
                            page.selectedKeys = list
                        }
                    }
                }
            }

            // Warning if no keys selected
            QQC2.Label {
                visible: page.selectedKeys.length === 0
                text: "Selecciona al menos una clave para poder cifrar el elemento."
                font.pixelSize: 13
                color: "#ef4444"
                Layout.alignment: Qt.AlignHCenter
            }
        }

        // ================= APPEARANCE (ICON AND COLOR) =================
        ColumnLayout {
            visible: page.route === "APPEARANCE"
            Layout.fillWidth: true
            spacing: 14

            QQC2.Label {
                text: "Icono"
                font.pixelSize: 14
                font.weight: Font.DemiBold
                color: app.uiColors.accent
            }

            GridLayout {
                columns: 3
                Layout.fillWidth: true
                rowSpacing: 10
                columnSpacing: 10

                Repeater {
                    model: [
                        { id: "kp-shield", name: "Escudo", icon: "kp-shield" },
                        { id: "folder", name: "Carpeta", icon: "kp-folder" },
                        { id: "wallet-open", name: "Bóveda", icon: "wallet-open" },
                        { id: "user-identity", name: "Persona", icon: "kp-identity" },
                        { id: "kp-star", name: "Estrella", icon: "kp-star" },
                        { id: "kp-key", name: "Clave", icon: "kp-key" }
                    ]
                    delegate: Rectangle {
                        id: iconTile
                        required property var modelData
                        Layout.fillWidth: true
                        implicitHeight: 56
                        radius: 14
                        readonly property bool isSelected: page.selectedIcon === iconTile.modelData.id || page.selectedIcon === iconTile.modelData.icon
                        color: isSelected ? (app.darkTheme ? "#1e293b" : "#eff6ff") : (iconMouse.pressed ? (app.darkTheme ? "#2d2d31" : "#eeedf3") : app.uiColors.card)
                        border.width: isSelected ? 2 : (app.darkTheme ? 0 : 1)
                        border.color: isSelected ? app.uiColors.accent : "#e2e1e9"

                        RowLayout {
                            anchors.centerIn: parent
                            spacing: 8

                            Kirigami.Icon {
                                source: iconTile.modelData.icon
                                isMask: true
                                color: isSelected ? app.uiColors.accent : app.uiColors.text
                                implicitWidth: 22
                                implicitHeight: 22
                            }

                            QQC2.Label {
                                text: iconTile.modelData.name
                                font.pixelSize: 13
                                font.weight: isSelected ? Font.DemiBold : Font.Normal
                                color: isSelected ? app.uiColors.accent : app.uiColors.text
                            }
                        }

                        MouseArea {
                            id: iconMouse
                            anchors.fill: parent
                            onClicked: page.selectedIcon = iconTile.modelData.id
                        }
                    }
                }
            }

            QQC2.Label {
                text: "Color"
                font.pixelSize: 14
                font.weight: Font.DemiBold
                color: app.uiColors.accent
                Layout.topMargin: 8
            }

            RowLayout {
                Layout.fillWidth: true
                spacing: 12

                Repeater {
                    model: ["#3daee9", "#27ae60", "#9b59b6", "#f67400", "#da4453", "#7f8c8d"]
                    delegate: Rectangle {
                        id: colorTile
                        required property string modelData
                        implicitWidth: 44
                        implicitHeight: 44
                        radius: 22
                        color: colorTile.modelData
                        border.width: page.selectedColor === colorTile.modelData ? 3 : 0
                        border.color: app.darkTheme ? "#ffffff" : "#232629"

                        Kirigami.Icon {
                            visible: page.selectedColor === colorTile.modelData
                            anchors.centerIn: parent
                            source: "kp-check"
                            isMask: true
                            color: "#ffffff"
                            implicitWidth: 20
                            implicitHeight: 20
                        }

                        MouseArea {
                            anchors.fill: parent
                            onClicked: page.selectedColor = colorTile.modelData
                        }
                    }
                }
            }
        }

        // ================= FOLDER EDITOR =================
        ColumnLayout {
            visible: page.route === "FOLDER_EDITOR"
            Layout.fillWidth: true
            spacing: 12

            FieldEditor {
                app: page.app
                label: "Nombre de la carpeta"
                value: page.draft.name || ""
                placeholder: "Ej. Finanzas, Trabajo..."
                onEdited: text => page.change("name", text)
            }

            ActionRow {
                app: page.app
                title: "Carpeta superior"
                subtitle: app.folderPath(page.draft.parent) || "Raíz"
                iconSource: "kp-folder"
                iconColor: app.uiColors.accent
                onClicked: app.open("MOVE_FOLDER", page.reference, "editor", page)
            }

            ActionRow {
                app: page.app
                title: "Icono y color"
                subtitle: "Personalizar apariencia"
                iconSource: "kp-palette"
                iconColor: page.draft.color || app.uiColors.accent
                onClicked: app.open("APPEARANCE", page.reference, "", page)
            }
        }

        // ================= FOLDERS MANAGEMENT =================
        ColumnLayout {
            visible: page.route === "FOLDERS"
            Layout.fillWidth: true
            spacing: 10

            Rectangle {
                Layout.fillWidth: true
                implicitHeight: 48
                radius: 24
                color: newFMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent

                RowLayout {
                    anchors.centerIn: parent
                    spacing: 8

                    Kirigami.Icon {
                        source: "folder-new"
                        implicitWidth: 20
                        implicitHeight: 20
                        isMask: true
                        color: "#ffffff"
                    }

                    QQC2.Label {
                        text: "Nueva carpeta"
                        font.pixelSize: 15
                        font.weight: Font.DemiBold
                        color: "#ffffff"
                    }
                }

                MouseArea {
                    id: newFMouse
                    anchors.fill: parent
                    onClicked: app.open("FOLDER_EDITOR", "new")
                }
            }

            Repeater {
                model: page.route === "FOLDERS" ? (app.store.folders || []) : []
                delegate: Rectangle {
                    id: mFolderCard
                    required property var modelData
                    required property int index
                    Layout.fillWidth: true
                    implicitHeight: 64
                    radius: 14
                    color: app.uiColors.card
                    border.width: app.darkTheme ? 0 : 1
                    border.color: "#e2e1e9"

                    RowLayout {
                        anchors.fill: parent
                        anchors.leftMargin: 16
                        anchors.rightMargin: 12
                        spacing: 12

                        Rectangle {
                            implicitWidth: 40
                            implicitHeight: 40
                            radius: 12
                            color: Qt.alpha(mFolderCard.modelData.color || app.uiColors.accent, 0.15)

                            Kirigami.Icon {
                                anchors.centerIn: parent
                                source: "kp-folder"
                                isMask: true
                                color: mFolderCard.modelData.color || app.uiColors.accent
                                implicitWidth: 22
                                implicitHeight: 22
                            }
                        }

                        ColumnLayout {
                            Layout.fillWidth: true
                            spacing: 2

                            QQC2.Label {
                                text: mFolderCard.modelData.name || ""
                                font.pixelSize: 15
                                font.weight: Font.DemiBold
                                color: app.uiColors.text
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }

                            QQC2.Label {
                                text: app.folderPath(mFolderCard.modelData.parent) || "Raíz"
                                font.pixelSize: 13
                                color: app.uiColors.secondary
                                Layout.fillWidth: true
                                elide: Text.ElideRight
                            }
                        }

                        QQC2.ToolButton {
                            icon.name: "kp-edit"
                            icon.color: app.uiColors.secondary
                            implicitWidth: 38
                            implicitHeight: 38
                            display: QQC2.AbstractButton.IconOnly
                            onClicked: app.open("FOLDER_EDITOR", mFolderCard.modelData.id)
                        }

                        QQC2.ToolButton {
                            icon.name: "kp-trash"
                            icon.color: "#ef4444"
                            implicitWidth: 38
                            implicitHeight: 38
                            display: QQC2.AbstractButton.IconOnly
                            onClicked: app.confirmAction("¿Eliminar carpeta " + mFolderCard.modelData.name + "?", () => {
                                app.run("deleteFolder", { id: mFolderCard.modelData.id })
                            })
                        }
                    }
                }
            }
        }

        // ================= BOTTOM PRIMARY BUTTON =================
        Rectangle {
            visible: route !== "FOLDERS"
            Layout.fillWidth: true
            Layout.topMargin: 8
            implicitHeight: 50
            radius: 25
            readonly property bool canApply: {
                if (route === "FOLDER_EDITOR") return !!(page.draft.name && page.draft.name.trim().length > 0)
                if (route === "RECIPIENTS") return page.selectedKeys.length > 0
                return true
            }
            color: applyMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : (canApply ? app.uiColors.accent : (app.darkTheme ? "#333338" : "#d0cfe0"))
            Behavior on color { ColorAnimation { duration: 100 } }

            RowLayout {
                anchors.centerIn: parent
                spacing: 8

                Kirigami.Icon {
                    source: "kp-check"
                    implicitWidth: 20
                    implicitHeight: 20
                    isMask: true
                    color: parent.parent.canApply ? "#ffffff" : (app.darkTheme ? "#666670" : "#8e8d9e")
                }

                QQC2.Label {
                    text: route === "FOLDER_EDITOR" ? "Guardar carpeta" : "Usar selección"
                    font.pixelSize: 15
                    font.weight: Font.DemiBold
                    color: parent.parent.canApply ? "#ffffff" : (app.darkTheme ? "#666670" : "#8e8d9e")
                }
            }

            MouseArea {
                id: applyMouse
                anchors.fill: parent
                enabled: parent.canApply
                onClicked: page.apply()
            }
        }

        // Bottom spacer
        Item {
            Layout.fillWidth: true
            implicitHeight: 24
        }
    }
}
