# KDE Kirigami Addons: subconjunto QML

Fuente: https://invent.kde.org/libraries/kirigami-addons
Versión v1.10.0, commit aa5b65fa50d7b88a5a828b562cf770b3dcc4db7f.

Se incluyen únicamente los componentes QML de FormCard usados por esta entrega
y sus dependencias QML directas. Conservan el código, los autores y licencias
upstream. No se publica un módulo parcial con el nombre oficial: la aplicación
los importa mediante una ruta local.

Adaptación: los dos imports de FormComboBoxDelegate apuntan a los mismos
componentes upstream en directorios locales; qmldir declara el singleton privado.
Esto permite empaquetar los formularios sin incorporar los módulos nativos de
Addons que esta app todavía no utiliza. Licencias en LICENSES/.
