import QtQuick
import org.kde.kirigami as Kirigami

Rectangle {
    id: badge
    required property var app
    property var entry: null
    property string kind: entry?.kind || "LOGIN"
    property string image: entry?.appearance?.image || entry?.presentation?.appearance?.image || entry?.image || ""
    property string iconName: entry?.appearance?.icon || entry?.presentation?.appearance?.icon || ""
    property string faviconUrl: entry?.appearance?.favicon || entry?.favicon || (image === "kp-google" || iconName === "kp-google" || (entry?.title && entry?.title.toLowerCase().includes("correo")) ? "https://www.google.com/favicon.ico" : "")
    property int badgeSize: 48
    property bool hasFavicon: faviconUrl.length > 0 || image === "kp-google" || iconName === "kp-google"

    implicitWidth: badgeSize
    implicitHeight: badgeSize
    radius: 14

    readonly property var kindColors: ({
        "LOGIN": {
            bgDark: "#1a2e4c",
            fgDark: "#60a5fa",
            bgLight: "#dbeafe",
            fgLight: "#1d4ed8"
        },
        "NOTE": {
            bgDark: "#3d2a08",
            fgDark: "#fbbf24",
            bgLight: "#fef3c7",
            fgLight: "#b45309"
        },
        "CARD": {
            bgDark: "#064030",
            fgDark: "#34d399",
            bgLight: "#d1fae5",
            fgLight: "#047857"
        },
        "TOTP": {
            bgDark: "#32164a",
            fgDark: "#c084fc",
            bgLight: "#f3e8ff",
            fgLight: "#7e22ce"
        },
        "WIFI": {
            bgDark: "#113847",
            fgDark: "#38bdf8",
            bgLight: "#cffafe",
            fgLight: "#0369a1"
        },
        "SSH": {
            bgDark: "#1e293b",
            fgDark: "#94a3b8",
            bgLight: "#e2e8f0",
            fgLight: "#334155"
        },
        "LICENSE": {
            bgDark: "#3d1428",
            fgDark: "#fb7185",
            bgLight: "#ffe4e6",
            fgLight: "#be123c"
        },
        "IDENTITY": {
            bgDark: "#24154d",
            fgDark: "#818cf8",
            bgLight: "#e0e7ff",
            fgLight: "#4338ca"
        },
        "CUSTOM": {
            bgDark: "#27272a",
            fgDark: "#a1a1aa",
            bgLight: "#f4f4f5",
            fgLight: "#52525b"
        },
        "FOLDER": {
            bgDark: "#3d2a08",
            fgDark: "#f59e0b",
            bgLight: "#fef3c7",
            fgLight: "#d97706"
        }
    })

    readonly property var paletteForKind: kindColors[badge.kind] || kindColors["LOGIN"]

    // When showing a brand/website favicon, use a clean container so the logo's colors pop
    color: hasFavicon ? (app.darkTheme ? "#ffffff" : "#ffffff") : (app.darkTheme ? paletteForKind.bgDark : paletteForKind.bgLight)
    border.width: hasFavicon && !app.darkTheme ? 1 : 0
    border.color: "#dedde5"

    // Network / fetched favicon Image with high-DPI scaling
    Image {
        id: faviconImage
        visible: badge.hasFavicon && status === Image.Ready
        anchors.centerIn: parent
        width: parent.badgeSize * 0.62
        height: width
        source: badge.faviconUrl
        sourceSize: Qt.size(Math.ceil(width * Screen.devicePixelRatio), Math.ceil(height * Screen.devicePixelRatio))
        asynchronous: true
        fillMode: Image.PreserveAspectFit
    }

    // Full-color SVG fallback if image is still loading or offline
    Kirigami.Icon {
        id: faviconIcon
        visible: badge.hasFavicon && faviconImage.status !== Image.Ready
        anchors.centerIn: parent
        width: parent.badgeSize * 0.62
        height: width
        source: badge.image.length > 0 ? badge.image : "kp-google"
        isMask: false
    }

    // Semantic category icon with high-contrast tint
    Kirigami.Icon {
        visible: !badge.hasFavicon
        anchors.centerIn: parent
        width: parent.badgeSize * 0.52
        height: width
        source: badge.kind === "FOLDER" ? "kp-folder" : ("kp-" + badge.kind.toLowerCase())
        isMask: true
        color: app.darkTheme ? badge.paletteForKind.fgDark : badge.paletteForKind.fgLight
    }
}
