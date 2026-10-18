# Integración de tema

KryptoPass es un estilo Qt Quick mínimo que reutiliza Material como fallback.
No reimplementa los controles. Kirigami selecciona su Theme.qml por el nombre
del estilo; la definición adapta la paleta Qt global a los color sets de Kirigami.
Así, incluso FormCards y diálogos con Theme.inherit: false siguen el mismo tema.

Theme.qml adapta el puente org.kde.desktop de Kirigami v6.20.0 y conserva sus
atribuciones LGPL-2.0-or-later. La sincronización con Material decide Light/Dark
por la paleta global, en lugar de forzar Light para color sets normales.
La paleta de marca se define una vez en src/AndroidBackend.cpp. Las vistas usan
roles semánticos; no mantienen copias de colores claros/oscuros por componente.

Referencias:
https://doc.qt.io/qt-6/qtquickcontrols-customize.html#creating-a-custom-style
https://develop.kde.org/docs/getting-started/kirigami/style-colors/
