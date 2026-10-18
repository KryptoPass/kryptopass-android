import QtQuick
import org.kde.kirigami as Kirigami
import "vendor/kirigami-addons/formcard" as FormCard
FormCard.FormCard {
    required property var app
    maximumWidth: Math.max(0, width - Kirigami.Units.largeSpacing * 2)
}
