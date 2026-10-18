import QtQuick
import QtQuick.Controls as QQC2
import QtQuick.Controls.Material
import QtQuick.Layouts
import org.kde.kirigami as Kirigami
Kirigami.ScrollablePage {
    id: page
    Kirigami.Theme.colorSet: Kirigami.Theme.Window
    required property var app
    property string route: "VAULT"
    property string reference: ""
    property string context: ""
    property var target
    property string mode: reference ? "browse" : "all"
    property string filter: ""
    property bool sortByName: false
    property string query: ""
    property bool searching: query.trim().length > 0
    property var shownFolders: mode === "browse" && !searching ? (app.store.folders || []).filter(f => f.parent === reference) : []
    property var matching: (app.store.entries || []).filter(e => {
        const inScope = mode === "trash" ? e.trashed : !e.trashed && (mode !== "favorites" || e.favorite)
        const location = searching || mode !== "browse" || e.folder === reference
        const term = page.query.trim().toLocaleLowerCase()
        return inScope && location && (!filter || e.kind === filter) && (!term || (e.title + " " + app.kind(e.kind).title + " " + app.folderPath(e.folder)).toLocaleLowerCase().includes(term))
    })
    property var shown: sortByName ? matching.slice().sort((a,b) => a.title.localeCompare(b.title)) : matching
    onBackRequested: event => { event.accepted = true; app.back() }
    title: reference ? app.folder(reference)?.name || "Carpeta" : "Bóveda"
    leftPadding: 0
    rightPadding: 0
    topPadding: 0
    bottomPadding: 0
    actions: []
    verticalScrollBarPolicy: QQC2.ScrollBar.AlwaysOff
    ListView {
        id: entriesView
        clip: true
        spacing: 8
        boundsBehavior: Flickable.StopAtBounds
        QQC2.ScrollBar.vertical: QQC2.ScrollBar {
            id: vbar
            parent: entriesView.parent
            anchors.top: entriesView.top
            anchors.right: entriesView.right
            anchors.bottom: entriesView.bottom
            anchors.rightMargin: 4
            policy: QQC2.ScrollBar.AsNeeded
            width: 4
            contentItem: Rectangle {
                implicitWidth: 4
                implicitHeight: 48
                radius: 2
                color: app.uiColors.secondary
                opacity: vbar.active ? 0.7 : 0.0
                Behavior on opacity { NumberAnimation { duration: 250 } }
            }
        }
        model: page.shownFolders.map(f => ({folder: true, data: f})).concat(page.shown.map(e => ({folder: false, data: e})))
        delegate: Item {
            required property var modelData
            width: entriesView.width
            height: 80
            EntryCard {
                x: 20
                app: page.app
                width: parent.width - 40
                height: 80
                entry: parent.modelData.folder ? ({title: parent.modelData.data.name, kind: "FOLDER", favorite: false}) : parent.modelData.data
                subtitle: parent.modelData.folder ? app.folderPath(parent.modelData.data.id) : page.searching ? app.folderPath(parent.modelData.data.folder) : parent.modelData.data.kind === "LOGIN" ? parent.modelData.data.fields[0]?.value || "" : app.kind(parent.modelData.data.kind).title
                onClicked: parent.modelData.folder ? app.open("VAULT", parent.modelData.data.id) : app.open("ENTRY_DETAIL", parent.modelData.data.id)
            }
        }
        header: Item {
            width: entriesView.width
            implicitHeight: headerLayout.implicitHeight + 24
            ColumnLayout {
                id: headerLayout
                x: 20
                y: 12
                width: parent.width - 40
                spacing: 8
        QQC2.Label { Layout.fillWidth: true; text: reference ? app.folderPath(reference) : "Todo lo importante, a mano"; font.pixelSize: 22; color: app.uiColors.text; wrapMode: Text.Wrap }
        QQC2.Label { Layout.fillWidth: true; text: "Organiza tus accesos, notas y documentos."; font.pixelSize: 12; color: app.uiColors.secondary; wrapMode: Text.Wrap }
        Kirigami.SearchField {
            id: search
            text: page.query
            onTextEdited: page.query = text
            Layout.fillWidth: true
            Layout.topMargin: 16
            Layout.bottomMargin: 8
            implicitHeight: 56
            clip: true
            placeholderText: ""
            Material.accent: app.uiColors.accent
            topInset: 0
            topPadding: 0
            bottomPadding: 0
            verticalAlignment: TextInput.AlignVCenter
            selectionColor: app.uiColors.accent
            selectedTextColor: "#ffffff"
            Accessible.name: "Buscar en toda la bóveda"
            font.pixelSize: 16
            color: app.uiColors.text
            placeholderTextColor: app.uiColors.secondary
            leftPadding: 52
            rightPadding: 44
            background: Rectangle { color: "transparent"; radius: 4; border.width: search.activeFocus ? 2 : 1; border.color: search.activeFocus ? app.uiColors.accent : app.uiColors.outline }
            QQC2.Label { anchors.left: parent.left; anchors.leftMargin: 52; anchors.right: parent.right; anchors.rightMargin: 44; anchors.verticalCenter: parent.verticalCenter; visible: search.text.length === 0; text: "Buscar"; color: app.uiColors.secondary; font.pixelSize: 16; elide: Text.ElideRight }
            Kirigami.Icon { anchors.left: parent.left; anchors.leftMargin: 16; anchors.verticalCenter: parent.verticalCenter; width: 24; height: 24; source: "kp-search"; color: app.uiColors.text; isMask: true }
        }
        ListView {
            Layout.fillWidth: true
            implicitHeight: 40
            orientation: ListView.Horizontal
            spacing: 8
            clip: true
            model: [{id:"all",title:"Todos",icon:""},{id:"favorites",title:"Favoritos",icon:"kp-star-outline"},{id:"trash",title:"Papelera",icon:"kp-trash"},{id:"browse",title:"Carpetas",icon:"kp-folder"}]
            delegate: FilterChip { required property var modelData; app: page.app; text: modelData.title; icon.name: modelData.icon; checked: page.mode === modelData.id; onClicked: page.mode = modelData.id; anchors.verticalCenter: parent.verticalCenter }
        }
        RowLayout {
            Layout.fillWidth: true
            Layout.topMargin: 8
            implicitHeight: 48
            QQC2.Label { Layout.fillWidth: true; text: page.shown.length === 1 ? "1 elemento" : (page.shown.length + " elementos"); font.pixelSize: 14; font.weight: Font.Medium; color: app.uiColors.text }
            QQC2.ToolButton { text: page.sortByName ? "Nombre" : "Recientes"; icon.name: "kp-sort"; icon.color: app.uiColors.accent; palette.buttonText: app.uiColors.accent; Material.foreground: app.uiColors.accent; font.pixelSize: 14; onClicked: page.sortByName = !page.sortByName }
        }
        ListView {
            Layout.fillWidth: true
            implicitHeight: 40
            orientation: ListView.Horizontal
            spacing: 8
            clip: true
            model: app.store.kinds || []
            delegate: FilterChip { required property var modelData; app: page.app; text: modelData.title; checked: page.filter === modelData.id; onClicked: page.filter = page.filter === modelData.id ? "" : modelData.id; anchors.verticalCenter: parent.verticalCenter }
        }
            Kirigami.PlaceholderMessage { Layout.fillWidth: true; visible: page.shown.length === 0 && page.shownFolders.length === 0; text: "Sin coincidencias"; explanation: "Prueba otra búsqueda o cambia los filtros."; icon.name: "kp-search" }
            Item { Layout.fillWidth: true; implicitHeight: 8 }
            }
        }
    }

    // Material 3 Floating Action Button (FAB)
    Rectangle {
        id: fab
        z: 99
        anchors.right: parent.right
        anchors.bottom: parent.bottom
        anchors.rightMargin: 20
        anchors.bottomMargin: 20
        implicitWidth: 58
        implicitHeight: 58
        radius: 18
        color: fabMouse.pressed ? Qt.darker(app.uiColors.accent, 1.15) : app.uiColors.accent
        Behavior on color { ColorAnimation { duration: 100 } }

        Rectangle {
            z: -1
            anchors.fill: parent
            anchors.topMargin: 4
            radius: 18
            color: "#40000000"
            visible: !fabMouse.pressed
        }

        Kirigami.Icon {
            anchors.centerIn: parent
            source: "kp-add"
            implicitWidth: 28
            implicitHeight: 28
            isMask: true
            color: "#ffffff"
        }

        MouseArea {
            id: fabMouse
            anchors.fill: parent
            onClicked: app.chooseType(page)
        }
    }
}
