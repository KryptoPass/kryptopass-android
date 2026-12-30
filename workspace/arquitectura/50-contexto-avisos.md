# Encargo: las pantallas para cuando algo va mal

> Revisado con el arquitecto de datos el 2026-12-29 (segunda versión): si leíste la primera, vuelve a leerlo.

Para otra sesión de Claude, que **diseña y crea** estas pantallas en `:screens`. El usuario lo pidió el 2026-12-29: mensajes amigables. Este documento
trae el contexto; el diseño y los textos finales los decide quien lo recibe, y los enseña al usuario.

## Qué es la app y qué está pasando

KryptoPass es un gestor de contraseñas. En Android hay una bóveda cifrada (un archivo) y la clave de la persona (otro archivo). Sin la clave no se abre. Se
sincroniza directamente con sus otros dispositivos, sin cuenta ni nube.

Hoy la app solo pregunta «¿hay alguna clave?». Si no la hay, enseña la bienvenida, aunque haya una bóveda llena: le pasó al usuario al actualizar. Un equipo está
rehaciendo la parte de detrás y ya distingue los casos de abajo, pero ninguna pantalla los cuenta.

**Quién ve esto:** una persona corriente, asustada, que cree que ha perdido todas sus contraseñas. Lo primero que necesita saber es si sus datos siguen ahí; lo
segundo, qué puede hacer.

## A. En la puerta: no se puede entrar

Ocupan la pantalla entera, en lugar del candado o de la bienvenida.

| Caso | Qué ha pasado | Qué se puede hacer | Qué es verdad y se puede decir |
| --- | --- | --- | --- |
| **Falta la clave** | Hay una bóveda y ninguna clave de este teléfono la abre. Puede que haya otras claves | 1. Traer la clave de otro dispositivo. 2. Importarla de un archivo. 3. Apartar esta bóveda y empezar otra | La bóveda sigue en el teléfono. No se ha comprobado lo que lleva dentro: ni «entera» ni «con tus contraseñas» |
| **Falta la bóveda** | Está la clave, y el archivo de la bóveda no | 1. Intentar de nuevo. 2. Empezar una bóveda vacía con la misma clave | La clave está bien. La bóveda anterior no está en este teléfono. Otro dispositivo vinculado puede devolverla al sincronizar, pero **solo después** de empezar la vacía |
| **Bóveda dañada** | Lo que hay guardado no se entiende | 1. Intentar de nuevo. 2. Apartarla y empezar otra | No se ha borrado nada. No se puede prometer que se recupere |
| **Bóveda de otra versión** | La hizo otra versión de KryptoPass, más nueva **o más vieja**: no se sabe cuál | 1. Actualizar la app, sin prometer que sirva. 2. Apartarla | Esta versión no sabe leerla |
| **Bóveda que no se pudo leer** | Falló el teléfono al leer. Puede ser pasajero | Solo intentar de nuevo | No se sabe más. **No ofrecer apartarla** |
| **Claves dañadas** | Ya existe: `DamagedPage` en `LockPage.kt` | Intentar de nuevo | Siguen en el teléfono. Se puede rediseñar para que vaya a juego |

**«Apartar» no es borrar:** el archivo se queda guardado en el teléfono con otro nombre, pero la app deja de usarlo y hoy no hay ninguna pantalla para volver a él.
Hay que pedir confirmación y decirlo claro, también que empieza una bóveda nueva y vacía. Nunca es el botón principal. Después, si hay claves en el teléfono, la vacía se abre con ellas (o sale el
candado); si no hay ninguna, sale la bienvenida.

De la clave que falta solo se conoce su huella, no el nombre ni el correo. No se inventa de quién es. Con «Falta la clave» y otras claves presentes, la
persona puede creer que ya la tiene: hay que decirle que la que tiene es otra.

Para traer o importar la clave **ya hay pantallas** en `WelcomePage.kt`: `LinkPage` y `OwnKey`. Hay que llevar a ellas, no hacer otras. Crear una clave nueva
no sirve aquí: no abriría la bóveda. Importar una clave que no es la suya responde con un fallo y no guarda nada.

## B. Dentro de la app: los ajustes

| Caso | Qué ha pasado | Qué se puede hacer | Consecuencia |
| --- | --- | --- | --- |
| **Ajustes dañados** | El archivo no se entiende | Intentar de nuevo, o restablecerlos | Mientras tanto se usan los más seguros y **el teléfono no se conecta con otros dispositivos** |
| **Ajustes de otra versión** | Los guardó una versión más nueva | Actualizar la app | Igual. **No se pueden restablecer** |
| **Ajustes que no se pudieron leer** | Falló el teléfono. Puede ser pasajero | Intentar de nuevo | Igual. **No se pueden restablecer** |
| **Un ajuste no se guardó** | Por ejemplo, sin espacio. El interruptor vuelve solo a su sitio | Repetirlo | Todo sigue como antes del cambio |
| **No se sabe la fecha de la última copia** | No se pudo leer | Nada | Hoy pone «Última: ninguna», que es falso. Hay que decir que no se sabe |
| **Se quitaron los nombres de los dispositivos** | Se dañó el archivo con los nombres que les puso la persona | Volver a ponerlos | Siguen vinculados. Es un aviso que se cierra, en Dispositivos. Falta que el usuario lo apruebe: enseñarlo aparte |

- La bóveda se abre con normalidad en todos ellos: es un aviso, no una puerta cerrada. Pero tiene que verse sin entrar en Ajustes, porque explica por qué no sincroniza.
- **También tiene que verse en la puerta y en la bienvenida.** Mientras los ajustes no se pueden leer, el teléfono no se conecta con nadie: «Traer la clave de otro dispositivo» y «Traer mi bóveda del PC» no
  pueden funcionar. Las dos cosas pueden pasar a la vez. Importar de un archivo sí funciona.
- Al restablecer **no** se vuelve a los valores de fábrica, sino a los más seguros (`SettingsValues.Safest`, en `modules/kp-settings`): «Solo por VPN» queda encendido,
  «Red local con VPN» y la sincronización con la app cerrada quedan apagados, y se olvidan el servidor propio y la red elegida. También vuelve el aspecto de fábrica, no se permiten capturas y lo copiado se borra a los 15 segundos. El archivo dañado se guarda aparte. Sin una VPN, el teléfono seguirá sin conectarse por Internet
  hasta que la persona lo cambie. Hay que avisar de lo importante antes de confirmar.
- Mientras los ajustes no se pueden leer, cambiar uno no se guarda. Los interruptores no deben parecer que funcionan.

## Cómo se conecta: el contrato

Las pantallas solo hablan con las interfaces de `ui/screens/src/main/kotlin/org/kryptopass/screens/api/`. **Quien recibe este encargo decide la forma del contrato**; el equipo de
detrás se adapta. Una propuesta de partida:

```kotlin
// Access: valores nuevos en State, junto a Damaged (que sigue siendo «claves dañadas»)
KeyMissing, VaultMissing, VaultDamaged, VaultOtherVersion, VaultUnreadable

/** With [State.KeyMissing]: there are other keys here, and none opens this vault. */
val otherKeys: Boolean
/** Keeps the vault that cannot be used under another name and begins an empty one with the keys that are here. Without keys, [State.Missing]. */
suspend fun setAside(): Outcome<Unit>
/** With [State.VaultMissing]: an empty vault with the key that is here. */
suspend fun startEmpty(): Outcome<Unit>
// ya existe: suspend fun retry(): Outcome<Unit>

// Settings
enum class Health { Fine, Damaged, Newer, Unreadable }
val health: StateFlow<Health>
suspend fun reload(): Outcome<Unit>
/** Only with [Health.Damaged]. In any other, [Outcome.Failed] and nothing changes. */
suspend fun startOver(): Outcome<Unit>
/** One for each change that could not be kept. */
val notSaved: Flow<Unit>

// Choices: con saved = null, distingue «nunca» de «no se sabe»
val savedKnown: Boolean = true
```

Condiciones:

- **Todo lo nuevo lleva una implementación por defecto**, como ya hace `retry()`. Así la app compila antes de que el equipo lo conecte.
- No quitar ni cambiar lo que ya existe: `AppAccess.kt` y `AppSettings.kt` lo usan.
- Un solo estado manda: que no haya dos flujos que puedan contradecirse.
- `KryptoPassScreens.kt` decide qué página sale según `Access.State` (hacia las líneas 60 a 105). En ningún estado de la sección A debe salir la bienvenida ni el
  formulario de crear bóveda.
- `Missing` pasa a significar solo «no hay nada»: es la única situación en la que se crean clave y bóveda desde cero. No diseñar
  todavía nada para restos de una versión anterior: falta una decisión del usuario.

## Cómo tiene que verse

- Componentes de `:design-system` (`K…`, `Kirigami.*`), leyendo antes `ui/design-system/README.md` y su `AGENTS.md`. Sirven de base `KPlaceholderMessage` (página), `KInlineMessage` y `KNoticeRow` (avisos),
  `KPromptDialog` (confirmar) y `KFormCard` con `KNavigationItem` (varias salidas, como en la bienvenida).
- `KPlaceholderMessage` solo admite un botón. «Falta la clave» necesita tres salidas con pesos distintos.
- Nada de números ni colores sueltos, ni símbolos Unicode como iconos. Tema claro y oscuro, letra grande y TalkBack.
- El usuario quiere pantallas limpias, sin párrafos y sin avisos permanentes de más. El de los ajustes dura lo que dure el problema.

## Cómo tiene que hablar

Manda `../kryptopass-desktop/docs/guia-textos-ui.md`. Lo que más cuenta aquí:

- Qué le pasa a la persona y qué puede hacer; nada de cómo funciona por dentro. Ni «huella», «OpenPGP», «archivo dañado en la cabecera», «base de datos» ni códigos.
- Tranquilizar **solo con lo que es verdad** según las tablas. Nunca «no has perdido nada» si no se sabe.
- Sin culpar, sin exclamaciones, sin «ups», sin «por favor». De tú. Se dice «bóveda» y «copia de seguridad».
- Botones con verbo: «Traer la clave», «Intentar de nuevo». No «Aceptar».
- Un aviso en línea: dos frases y 140 caracteres. Una confirmación: tres frases y 200. Un título: cinco palabras.

Ejemplos de tono, no textos finales:

- Falta la clave: «Falta la clave de tu bóveda» / «La bóveda sigue en este teléfono. Trae su clave para abrirla.»
- Ajustes dañados: «No se pueden leer los ajustes. El teléfono no se conectará con otros dispositivos hasta que los restablezcas.»

## Dónde trabajar

- **Sí:** `ui/screens/`, `ui/design-system/` si falta un componente, y `workspace/design-gallery/`, la demo con datos inventados. `DemoServices.kt` tiene que poder enseñar cada caso desde el
  menú, como ya hace con los otros estados: es lo que el usuario mirará para aprobar.
- **No:** `app/`, `modules/` ni el resto de `workspace/arquitectura/`. Otro equipo está escribiendo ahí ahora mismo.
- Compilar la demo: `./gradlew :design-gallery:assembleDebug`. Puede tener que esperar si el otro equipo está compilando. No parar el daemon de Gradle.
- Sin tests en esta etapa. Sin commits. Instalar la demo en el teléfono del usuario (`just gallery SERIAL`), solo si lo pide.

## Al terminar

Añadir al final de este archivo una sección «Resultado» con el contrato final (qué se añadió en `api/`) y qué espera cada función. Con eso el equipo de detrás lo conecta.

## Resultado

Hecho el 2026-12-29 por la sesión de la interfaz: páginas, contrato y demo. Las páginas están en `ui/screens/.../Trouble.kt`. Para verlas: «KryptoPass demo», menú de
tres puntos, «Algo va mal». Los casos de los ajustes se pueden juntar con los de la bóveda.

### `Access`

| Qué | Qué se espera |
| --- | --- |
| `State.KeyMissing`, `VaultMissing`, `VaultDamaged`, `VaultOtherVersion`, `VaultUnreadable` | Como en la tabla A. `Damaged` sigue siendo «claves dañadas» y `Missing`, «no hay nada» |
| `otherKeys: Boolean` | Con `KeyMissing`: hay otras claves aquí. Se pregunta una vez, al salir la página, así que tiene que estar listo **antes** de cambiar `state` |
| `retry()` | Vale para todos los estados en los que no se puede entrar. Si nada cambió, **`Failed` con el motivo**: con `Done`, la persona no sabría que se intentó. Puede pasar por `Loading`; la página se queda |
| `setAside()` | Con `KeyMissing`, `VaultDamaged` y `VaultOtherVersion`. Después, `Missing` si no hay claves; si las hay, `Open` o `Closed` |
| `startEmpty()` | Con `VaultMissing`. Después, `Open` o `Closed` |
| `chooseKey()`, `receiveKey()` | Con `KeyMissing`, una clave que no abre la bóveda **falla aquí**, no en `begin`: su huella ya se conoce, y así no se pide una contraseña para nada. Texto: «Esa clave no abre esta bóveda» |

Al pasar a `Open`, el mismo candado de la página se abre y sale la bóveda. Tras traer o importar la clave sale antes «Tu bóveda está lista», para volver a
encender la huella.

### `Settings`

| Qué | Qué se espera |
| --- | --- |
| `health: StateFlow<Health>` | `Fine`, `Damaged`, `Newer`, `Unreadable`. Mientras no sea `Fine`, `choices` da los valores más seguros |
| `reload()` | `Failed` con el motivo si siguen igual |
| `startOver()` | Solo con `Damaged`. Deja `health` en `Fine` |
| `notSaved: Flow<Unit>` | Uno por cambio perdido, cuando `choices` ya volvió a su sitio. El texto lo pone la pantalla |
| `finger(on)` | La pantalla lo apaga si `health` no es `Fine`. Aun así debe responder `Failed` |
| `Choices.savedKnown` | `false`: «No se sabe cuándo fue la última». Con `saved` distinto de `null` no se mira |

### `Tools`

`openUpdates()`: dónde conseguir la última versión. De momento abre lo mismo que `openSource()`.

Todo lleva una implementación por defecto. La de `setAside` y `startEmpty` responde `Failed`: **no publicar los estados nuevos hasta que las dos funcionen**.

### Lo que pide la interfaz al resto

1. **Los textos que lee la persona no hablan de cómo funciona por dentro.** Hay que cambiar en `kp-connection/.../Reconnection.kt`:

   | Hoy | Mejor |
   | --- | --- |
   | «Sin ruta: LAN desactivada e Internet bloqueado.» | «Tus ajustes de VPN no dejan conectarse ahora.» |
   | «Sin ruta: activa «Red local con VPN». Este equipo aún no tiene ruta por Internet.» | «Para conectar por la red de casa, activa «Red local con VPN».» |
   | «Falta el permiso de red local.» | «Falta el permiso para usar la red de casa.» |
   | «No se encontró el equipo en la red local.» | «No se encontró el dispositivo en la red de casa.» |

   Y en `KeyReceiver.kt`, «Lo que llegó es una clave de prueba.» no debería poder salir en la app final.
2. **Mejor que `kp-*` devuelva el caso y no la frase.** `Answers.kt` y `VaultWords.kt`, en `app`, ya lo hacen así: los textos quedan en un sitio y se pueden traducir.
3. **Las pantallas nuevas se piden a esta sesión.** Lo que ya hay en `app` (autorrelleno, permisos, lector de QR) usa los componentes de la librería y encaja: se queda.

## Pedido a la interfaz

**No hay nada pedido. Lo que había aquí queda retirado (2026-12-29).**

Este apartado pedía `Access.losesPermissions`, `Device.toConfirm`, un texto en la confirmación de empezar otra bóveda y un aviso en Dispositivos para confirmarlos uno a uno. **No hay que hacer nada de eso, y si ya se empezó, se quita.** La pieza que lo necesitaba (C18) está aplazada.

En su lugar, cuando no se sabe a qué dispositivos se les quitó el permiso, `setAside()`, `startEmpty()` y `create()` no hacen nada y responden `Failed` con el motivo, en palabras de la persona. Basta con enseñarlo, como cualquier otro `Failed`.

**El texto ya está escrito, en `app`.** Dice por qué se niega, que para empezar de cero hay que borrar los datos de KryptoPass en los ajustes de Android, y qué se pierde con ello. Tiene una variante para `startEmpty()`, donde ya no hay bóveda que perder. Es más largo que los demás: la
página tiene que poder enseñarlo entero. No hace falta que lo hagáis; si queréis pulirlo más adelante, decidlo aquí.
