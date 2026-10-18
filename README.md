# KryptoPass Mobile · Qt / Kirigami

Migración de la UI Android a QML/Kirigami real, por módulos. La aplicación usa
`QtActivity`, Qt Quick y Kirigami; C++ llama al estado de ejemplo Kotlin mediante
`QJniObject`. No hay lógica criptográfica ni persistencia: todos los datos son
ficticios y las ediciones duran hasta cerrar el proceso.

## Primera entrega

- Bóveda: carpetas por pila, búsqueda global con rutas, chips de ámbito,
  filtro por nueve tipos, orden, favoritos y papelera. Sin sidebar.
- Selector de tipos en `Kirigami.OverlaySheet`.
- Detalle y editor de los nueve tipos: campos, secretos visibles/ocultos, notas,
  guardar/cancelar y confirmación al descartar cambios.
- Carpetas: crear, editar, eliminar, elegir destino, destinatarios e icono/color del elemento.
- Navegación móvil con `Kirigami.ApplicationWindow`, su `PageRow` y
  `Kirigami.NavigationTabBar` fija abajo. Acciones de página en la zona inferior.
- Formularios con `FormCard` de KDE y confirmaciones con `Kirigami.PromptDialog`.
- Claves y Herramientas aparecen como módulos pendientes. Ajustes solo ofrece tema.

La implementación Compose anterior se conserva en `legacy-compose/` como
referencia para las próximas entregas. No forma parte del APK Qt.
Las pruebas automatizadas y su workflow se retiraron por petición del usuario.
La revisión se realiza manualmente, por módulos, en el teléfono conectado.
El estilo KryptoPass reutiliza los controles Material y añade un puente central
entre la paleta Qt y Kirigami. Los componentes heredan el tema automáticamente;
los cambios Android se notifican por JNI sin reiniciar la interfaz.
La definición está en `style/`; la paleta de marca se configura una sola vez.
La entrega actual está centrada en revisar la pantalla principal; las demás
pantallas son provisionales.
Las capturas antiguas de `docs/screenshots/` corresponden a Compose.

## Compilar e instalar

Se utiliza Qt 6.10.3 para Android arm64 y su instalación host de la misma versión,
Kirigami 6.20.0 compilado para Android, JDK 17, Android SDK y NDK r27c.
La preparación inicial está en `tools/setup_android.sh` (requiere ECM 6.20 o
posterior y el SDK/NDK de Android instalados). Las rutas pueden configurarse con `KP_QT_ROOT`, `KP_KIRIGAMI_PREFIX`,
`ANDROID_SDK_ROOT`, `ANDROID_NDK_ROOT` y `JAVA_HOME`.

```bash
just build             # CMake + androiddeployqt + Gradle/Kotlin, genera el APK
just preview SERIAL    # compila, instala y abre en ese teléfono
just install SERIAL    # instala el APK ya compilado y lo abre
just desktop           # compila y abre una vista previa de escritorio
```

El APK usa `org.kryptopass.android.preview`, igual que la anterior vista previa.
Salida: `build/android/android-build/build/outputs/apk/debug/android-build-debug.apk`.
El empaquetado parte de la plantilla oficial de Qt 6.10, ampliada con el plugin
Kotlin y `MainActivity : QtActivity`. La compilación Android empieza en CMake;
no se ejecuta el Gradle de `legacy-compose/`.

## Código

- `qml/`: interfaz, navegación y borradores locales de formularios.
- `qml/vendor/kirigami-addons/`: subconjunto QML de FormCard v1.10.0,
  con fuente, atribuciones y licencias upstream. Imports locales documentados.
- `src/AndroidBackend.*`: contrato JSON con Kotlin por JNI; estado ficticio C++
  únicamente para la vista previa de escritorio.
- `android/src/org/kryptopass/android/KotlinBackend.kt`: estado de ejemplo en memoria,
  sin dependencias Compose. Las operaciones inválidas no alteran el estado.
- `android/assets/preview.json`: los mismos ejemplos de la UI original.
- `android/`: plantilla de empaquetado Qt, Gradle y recursos Android.
- `icons/breeze/`: subconjunto de iconos KDE Breeze para el APK.

La política de la vista previa original se mantiene: copiar, cifrar, importar,
QR y servicios externos no están implementados. No introducir secretos reales.

Referencias: [paquete Android de Qt](https://doc.qt.io/qt-6/cmake-target-property-qt-android-package-source-dir.html),
[Kirigami con CMake](https://develop.kde.org/docs/getting-started/kirigami/setup-cpp/).
Código del proyecto GPL-3.0-or-later; Qt, Kirigami, Breeze y el código de referencia
conservan sus licencias y atribuciones. Véase `COPYING` e `icons/README.md`.
