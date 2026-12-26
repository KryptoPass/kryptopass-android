# Cómo crear un componente

Guía para quien añada o cambie algo en `:design-system`. Objetivo: que se
comporte como Android, se vea como KDE y lo pueda usar cualquiera.
Qué es la librería y cómo se actualizan iconos y colores: `README.md`.

## 1. Decidir si hace falta

En este orden, y parar en el primero que sirva:

1. **Ya existe** un `K…` que lo hace, quizá con otro parámetro.
2. **Se compone** de varios `K…`. Si solo lo usa una pantalla, se queda en la app.
3. **Es nuevo:** se repite en varias pantallas, o necesita gestos, dibujo o
   semántica propios. Entonces va aquí.

La librería no sabe de bóvedas, claves ni Sync. Un componente recibe textos,
iconos y estados; `KListItem` sí, `KVaultEntryRow` no.

## 2. Mirar cómo lo hace KDE

No diseñar de memoria. Buscar el control equivalente y anotar conjunto de
color, bordes, estados y duraciones:

| Qué | Dónde |
| --- | --- |
| Controles básicos | [qqc2-breeze-style](https://invent.kde.org/plasma/qqc2-breeze-style), `style/impl` y `style/qtquickcontrols` |
| Tarjetas, chips, mensajes, navegación | [kirigami](https://invent.kde.org/frameworks/kirigami), `src/controls` |
| Formularios y piezas compuestas | [kirigami-addons](https://invent.kde.org/libraries/kirigami-addons) |

De KDE se toma el **aspecto**. La disposición, los gestos y los tamaños son los de
Android: nada de menús contextuales como única vía, acciones al pasar el ratón
ni botones pequeños de escritorio. Si KDE no tiene equivalente, se parte del
componente `K…` más parecido.

## 3. Elegir la base

1. **Material 3 por dentro** si resuelve algo difícil: ventanas, foco, insets,
   gestos de arrastre, posición. Así están `KSheet`, `KDialog`, `KMenu`,
   `KTopBar` y `KScaffold`.
2. **Foundation** (`clickable`, `toggleable`, `selectable`, `BasicTextField`) si
   lo difícil es solo el aspecto. Así están `KButton`, `KListItem` y los campos.
3. **`Canvas`** para la parte dibujada, con la interacción siempre en un
   modificador de Foundation. Así está `KSwitch`.

No capturar toques con `pointerInput` si existe un modificador que ya da rol,
foco y teclado. Ningún tipo de Material aparece en una firma pública. Al
envolver Material, quitarle elevación, tinte y forma propios; la onda ya está
desactivada en `KirigamiTheme`, así que hay que dar otra respuesta al pulsar.

## 4. Darle estilo

**Color.** Elegir el `ColorSet` por el papel de la superficie, con `KColorSet` o
`KSurface`, y leer `Kirigami.Theme` dentro:

| Conjunto | Para |
| --- | --- |
| `Window` | fondo de página, diálogos, hojas |
| `View` | listas, campos, tarjetas, menús |
| `Button` | botones, interruptores, casillas |
| `Header` | barras, pestañas, chips |
| `Tooltip`, `Complementary` | ayudas; avisos temporales |

En un componente no se usan `MaterialTheme.colorScheme`, `Color(0x…)` ni
`isSystemInDarkTheme()`.

**Estados.** Todos los que apliquen, y siempre igual:

| Estado | Aspecto |
| --- | --- |
| Reposo | fondo del conjunto, borde `separatorColor` |
| Pulsado | `highlightColor` al 30 %, o `alternateBackgroundColor` en botones |
| Seleccionado | `highlightColor` al 20 % y borde `highlightColor` |
| Con foco | borde `focusColor` de 2 |
| Error | borde `negativeTextColor`, icono y texto que lo explica |
| Desactivado | `DISABLED_ALPHA` |
| Ocupado | `KSpinner`, sin aceptar otra pulsación |

Lo pulsable sin selección ni otro estado propio usa `clickable` normal: `KirigamiIndication` ya
pinta pulsado y foco. Con `indication = null`, ambos corren por cuenta del componente.
Botones, chips e iconos además se hunden con `rememberPress` y `Modifier.sink`. Las
filas de lista no: se tocan demasiado para moverlas.

**Forma y medida.** Cuanto mayor la superficie, más redonda: `Shapes.corner` en
botones, campos y filas; `card` en tarjetas, mensajes y menús; `dialog` y `sheet` en
las que flotan. Borde `Units.border`, separación
con `Units.*Spacing` o múltiplos de `gridUnit`. Los planos se separan con líneas,
sin sombras. Un valor nuevo que se repite se convierte en token en
`Kirigami.kt`; si es una medida interna del dibujo, se queda en el componente.

**Texto.** `KText` y `KHeading` con `Kirigami.Fonts`. Negrita solo para títulos
de sección o diálogo. `fixedWidthFont` para contraseñas, huellas y códigos.

**Iconos.** `KIcon` con un nombre de `icons.txt`, a tamaños de `iconSizes`. Nunca
Material Icons ni caracteres Unicode haciendo de icono.

**Movimiento.** Muelles, nunca tiempos fijos (`tween`): si el usuario cambia de idea
a medias, siguen desde la velocidad que llevan. Aquí no se copia a Breeze.

| Muelle | Para |
| --- | --- |
| `Motion.fast()` | piezas pequeñas: pulsar, interruptor, casilla |
| `Motion.medium()` | lo que cruza parte de la pantalla o crece |
| `Motion.slow()` | pantallas completas |
| `Motion.color()` | color y opacidad, que no deben pasarse del final |

- Cada animación explica algo: qué se pulsó, de dónde viene, qué cambió. Si no, sobra.
- Nada espera a que termine una animación, y menos copiar o desbloquear.
- Lo que se arrastra sigue al dedo y al soltar conserva su velocidad (`SwitchHandle`).
- Una marca de selección viaja hasta el nuevo elemento (`SlidingSelection`).
- **Un solo brillo por elemento.** Pulsación y selección se pintan juntas, en la misma
  capa. En dos capas se suman al soltar el dedo y ese destello parece un tirón.
- Leer el valor animado al dibujar (`drawBehind`, `graphicsLayer`), no al componer.
- Limitar a 0..1 lo que se use como color o recorte: un muelle puede pasarse.
- Sin `delay`: así el ajuste de Android que quita animaciones se respeta solo.

**Vibración.** Solo con `rememberKHaptics()`: `confirm()` al copiar, desbloquear o
guardar y `reject()` cuando algo se rechaza, siempre con texto. El interruptor ya
trae la suya. Nunca al navegar, desplazarse o pulsar un botón corriente.

## 5. Hacerlo accesible

- **Toque:** área de al menos `Touch.target` (48 dp), aunque el dibujo sea menor
  (`minimumInteractiveComponentSize()`).
- **Rol y estado:** `Role.Button`, `Switch`, `Checkbox`, `RadioButton` o `Tab` en
  el modificador que recibe el toque. Opciones excluyentes, dentro de `selectableGroup()`.
- **Una sola parada:** una fila con interruptor se lee y se pulsa entera. El
  control interior recibe `null` como acción y solo se dibuja.
- **Nombre:** un icono suelto lleva `label`; con texto al lado, `null`. En un
  campo, la etiqueta va dentro de su caja, no como texto suelto encima.
- **Cambios:** un error o aviso que aparece solo usa `liveRegion` cortés.
- **Gestos:** arrastrar, deslizar o mantener pulsado siempre tiene otra vía
  visible, o `customActions` para TalkBack.
- **El color nunca va solo:** lo acompañan icono, texto o forma. El estado
  debe entenderse también en blanco y negro.
- **Letra al 200 %:** alturas con `heightIn(min = …)`, no fijas. El texto baja de
  línea; se corta solo si es un dato que se ve entero en otro sitio.
- **Derecha a izquierda:** `start` y `end`; en `Canvas`, mirar `layoutDirection`.
- **Textos:** los pasa la app, incluidos los de TalkBack. Aquí no hay cadenas.

**Contraste.** El texto necesita 4,5:1. Peor caso medido de Breeze entre `View`,
`Window`, `Button` y `Header`:

| Color | Claro | Oscuro | Uso |
| --- | --- | --- | --- |
| `textColor` | 11,5 | 13,7 | cualquier texto |
| `secondaryTextColor` | 6,2 | 7,9 | subtítulos y etiquetas |
| `disabledTextColor` | 3,2 | 5,9 | textos de ejemplo, iconos de adorno |
| `negativeTextColor` | 3,2 | 3,3 | bordes, fondos e iconos |
| `positiveTextColor` | 2,2 | 4,9 | bordes, fondos e iconos |
| `neutralTextColor` | 2,1 | 5,0 | bordes, fondos e iconos |
| `focusColor` | 1,9 | 5,6 | bordes, con otra señal además del color |

## 6. Escribir la API

- Nombre `K` + el de Kirigami si existe (`KInlineMessage`), en el archivo de su familia.
- Orden: contenido obligatorio, acción, `modifier`, opciones con valor por defecto,
  y el contenido `@Composable` al final. `modifier` se aplica al elemento exterior.
- El estado lo tiene quien llama (`value` y `onValueChange`). Dentro solo queda lo
  puramente visual, como mostrar una contraseña.
- Variantes con un `enum`, no con varios booleanos que se contradigan.
- Secretos: nunca en `rememberSaveable`, logs ni descripciones para TalkBack.
- KDoc breve en inglés, como el resto del código: para qué sirve y lo que no se ve en la firma.
- Un componente complejo se parte: estado y cálculo en funciones sin Compose,
  piezas privadas y un composable público que las une.

Ejemplo completo de composición:

```kotlin
/** How strong a password is. @param strength from 0 to 1. @param verdict the same, in words. */
@Composable
fun KStrengthMeter(strength: Float, verdict: String, modifier: Modifier = Modifier) {
    val shown by animateFloatAsState(strength, Kirigami.Motion.color(), label = "strength")
    Column(
        modifier.semantics(mergeDescendants = true) {},
        Arrangement.spacedBy(Kirigami.Units.smallSpacing),
    ) {
        KProgressBar(shown)
        KText(verdict, style = Kirigami.Fonts.smallFont)
    }
}
```

Usa solo tokens, el veredicto en palabras acompaña a la barra y TalkBack lee
todo de una vez.

## 7. Enseñarlo y comprobarlo

1. Añadirlo a `:design-gallery` con todos sus estados y un texto largo. Datos inventados.
2. `./gradlew :design-gallery:assembleDebug :design-system:lintDebug`, sin avisos nuevos.
3. Abrirlo con `just gallery SERIAL_ADB` y **mirarlo**, no solo compilarlo. En un
   teléfono, solo si el usuario lo pidió; si no, en un emulador.

Estado inicial de la galería: `--ei page 0..3`, `--ez dark true`, `--ez accent true`.

Antes de darlo por terminado:

- [ ] Claro, oscuro y con otro color de énfasis.
- [ ] Letra al 200 % (`adb shell settings put system font_scale 2.0`; volver a `1.0`).
- [ ] Todos los estados de la tabla que apliquen, también pulsado y con teclado físico.
- [ ] Movimiento a cámara lenta (`adb shell settings put global animator_duration_scale 10`),
  interrumpido a medias y con las animaciones quitadas (`0`; volver a `1`).
- [ ] TalkBack: nombre, rol y estado, una sola parada por elemento.
- [ ] Pantalla estrecha (320 dp), horizontal y de derecha a izquierda.
- [ ] Sin `Color(0x…)`, tamaños de letra sueltos ni Material en la API.

Al entregar, decir qué puntos se comprobaron y cuáles no. Lo que no se probó con
TalkBack no se describe como accesible.
