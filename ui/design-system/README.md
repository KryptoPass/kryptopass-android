# Sistema de diseño de KryptoPass para Android

Aspecto de KDE (unidades de Kirigami, colores e iconos de Breeze) con movimiento
propio basado en muelles, sobre Material 3. Material aporta gestos, accesibilidad, insets, hojas y
diálogos; es una dependencia interna (`implementation`), no parte de la API.

La app usa los componentes `K…` y los tokens de `Kirigami`, con los mismos
nombres que en QML:

```kotlin
KirigamiTheme {
    KFormCard(title = "Sincronización") {
        KSwitchItem("Sincronizar", checked, onChange)
    }
}
Kirigami.Units.largeSpacing      // 8
Kirigami.Theme.secondaryTextColor // según el ColorSet actual
```

## Reglas

- Sin números ni colores sueltos en las pantallas: si falta un token, se añade aquí.
- `Kirigami.Touch` guarda lo que un móvil necesita y Kirigami no define.
- Un color de estado (rojo, naranja, verde) va en bordes, fondos e iconos. El
  texto conserva `textColor`: los de Breeze no contrastan bastante con letra pequeña.
- `KirigamiTheme(accent = …)` cambia solo el color de énfasis, como en Plasma.
- Los textos, incluidos los de TalkBack, los pasa la app: aquí no hay traducciones.

Para crear o cambiar un componente, sigue [`AGENTS.md`](AGENTS.md).

## Iconos

`icons.txt` lista los iconos de Breeze que lleva la app. El build descarga la
versión fijada de `breeze-icons` (unos 8 MB, en la caché de Gradle), comprueba
su SHA-256, convierte solo los de la lista y genera `KdeIcons`. Para usar otro,
se añade su nombre y se recompila. Si KDE no lo tiene, el build falla.

Para actualizar Breeze: `breezeIcons` en `gradle/libs.versions.toml` y el
SHA-256 en `build.gradle.kts`.

## Colores

`schemes/*.colors` son los archivos de KDE sin cambios; el build genera de ellos
`BreezeLight` y `BreezeDark`.

## Galería

`just gallery SERIAL_ADB` instala `:design-gallery`, una app aparte con todos
los componentes. No forma parte de KryptoPass.

## Licencias

Noto Sans (OFL 1.1), Hack (MIT y Bitstream Vera) y Breeze Icons (LGPL 3) en
`licenses/`. Los esquemas de color llevan la suya en la cabecera.
