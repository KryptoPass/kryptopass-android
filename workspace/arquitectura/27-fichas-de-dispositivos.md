# C6. Fichas de los dispositivos

**Hace.** Recuerda lo que solo sirve para enseñar cada dispositivo: su nombre, cuándo se vio y qué claves dice que tiene. También el nombre de este teléfono y la última ronda de Sync.
**No hace.** No dice quién es de confianza (C8), ni la ruta (C10), ni si sincroniza (C9). Nada de aquí identifica a nadie ni permite nada.
**Nombre.** `DeviceCards`, no `DeviceBook` como decían las hojas anteriores: `kp-vault` ya tiene un `DeviceBook`, el que pide nombres para el historial.

## API, en `kp-devices` (sin Android)

```kotlin
/** A name that is safe to show, at most 64 bytes, which is what fits in the greeting. */
@JvmInline value class DeviceName private constructor(val text: String) { companion object { fun of(raw: String): DeviceName? } }

/** @param given by the person. @param announced by the device. @param keys that it says it has: 40 or 64 characters in upper case. */
data class DeviceCard(val given: DeviceName? = null, val announced: DeviceName? = null, val lastSeen: Long? = null, val keys: List<String> = emptyList()) {
    val name: DeviceName? get() = given ?: announced
}
/** @param own what the person calls this phone. Null: whatever Android calls it. @param lastRound only until C9 takes it: it is of no device. */
data class Cards(val own: DeviceName? = null, val lastRound: Long? = null, val devices: Map<DeviceId, DeviceCard> = emptyMap())

fun Cards.renamedSelf(name: DeviceName?): Cards
fun Cards.renamed(id: DeviceId, name: DeviceName?): Cards          // null: the one that it announces
fun Cards.met(id: DeviceId, announced: DeviceName?, at: Long): Cards // without a name, the one that there was stays
fun Cards.seen(id: DeviceId, at: Long): Cards
fun Cards.holding(id: DeviceId, keys: List<String>): Cards          // all of them
fun Cards.holdingAlso(id: DeviceId, key: String): Cards
fun Cards.rounded(at: Long): Cards                                  // goes away with lastRound
fun Cards.forgotten(id: DeviceId): Cards                            // the names stay: the history of the vault says who wrote

/** What this phone is called: what the person chose, or [phone]. */
fun CardsState.ownName(phone: DeviceName?): DeviceName?

sealed interface CardsState {
    data object Loading : CardsState
    /** @param startedOver the ones that there were could not be read, and they are set aside. */
    data class Known(val cards: Cards, val startedOver: Boolean) : CardsState
    data object Unknown : CardsState
}
interface DeviceCards {
    val state: StateFlow<CardsState>
    /** @return whether it is on the disk; [state] already says so. */
    suspend fun change(edit: (Cards) -> Cards): Boolean
    /** The same for who cannot wait, in the order of the calls. A failure is only logged. */
    fun note(edit: (Cards) -> Cards)
}
/** @param earlier what there is without a file. It is asked once. */
class FileDeviceCards(file: File, scope: CoroutineScope, earlier: () -> Cards) : DeviceCards
```

`toString` de `DeviceName`, `DeviceCard`, `Cards` y `Known` no enseña nombres, ids ni huellas. Las operaciones son puras y la hora se les da.

## Quién la usa

`app` crea **una** `FileDeviceCards` (`filesDir/devices/cards.pb`) y la pasa a `Connection.start(…, cards, phoneName)`. `phoneName: () -> String` es el nombre que da Android: leerlo pasa a `app`.
- **La sesión** apunta con `note`: no espera al disco. Recibir y enviar una llave usan `holdingAlso` dentro de `edit`: dos a la vez no se pisan.
- **El saludo** lleva `ownName(phoneName())`. En `Loading` espera a que se sepa, 2 s como mucho; después, y en `Unknown`, va el nombre de Android. El efecto: los otros Android enseñan ese y no el que puso
  la persona, hasta la siguiente conexión buena. Vacío sería peor: Desktop quita el que tenía y enseña el identificador, y `Unknown` puede durar.
- **Las pantallas**: `AppDevices` junta `state` y el nombre de Android con la misma `ownName`.
- **La persona** renombra con `change`; con `false`, «No se pudo guardar el nombre», como hoy.
- **El historial y los permisos** leen `state` al preguntar. Sin nombre, dicen lo de hoy.

## En el disco

Un archivo de `kp-sealed-file`: sobre con versión y suma, y reemplazo atómico. Único dueño: `FileDeviceCards`.

| El archivo | Qué pasa |
| --- | --- |
| Ausente | `earlier()`, y no se escribe hasta el primer cambio. Si `earlier` lanza, fichas vacías y se registra |
| Dañado | Copia a `cards.pb.damaged-N`, se empieza vacío (sin `earlier`, que es más viejo) y `startedOver = true` hasta que acabe el proceso |
| Más nuevo, ilegible, o falló la copia o el reemplazo | `Unknown`. `change` responde `false` y no se toca. La conexión sigue: esto no protege nada |

Los campos desconocidos se vuelven a escribir. Al leer, un nombre pasa otra vez por `DeviceName.of`; un id o una huella que no valen se saltan, sin tirar el resto.
**Cortes.** Cada cambio es una escritura entera: queda el de antes o el nuevo. Una nota de «visto»
que llegue después de olvidar deja una fecha que nadie enseña.
**Dos a la vez.** `change` y `note` pasan por el mismo turno. Cancelado mientras espera, no se hace; empezado, termina.

**De antes.** `earlier`, en `app`, lee los nombres puestos a mano en la versión de Git: archivo `kp_device_aliases`, id en hexadecimal → nombre. El id vale en mayúsculas o minúsculas; el nombre, que allí podía
medir 256 bytes, pasa por `DeviceName.of` y se recorta a 64. Lo que no valga se salta. El del prototipo, `kryptopass-devices-*`,
nunca salió: no se lee.

## Olvidar, hasta C8

Las fichas nunca impiden quitar la confianza. En `Forgetting` cambia ya el orden: primero `trust.forgetAuthorizedPeer` y refrescar la lista; después Sync y ruta, como hoy; al final `note { forgotten(id) }`, sin mirar si se guardó. La rama
que lo borra todo (`forget == null`) se borra: en producción nadie la llama, y desvincular todos va uno a uno. `forget` deja de poder ser nulo en `maintainProfile`; `VaultSync.disableAll` se queda, para C17. Cada paso se intenta aunque falle el anterior, y al final se dice si falló alguno: la persona ya no lo ve en la lista y no podría repetirlo. Ese dispositivo ya no entra. Terminar un olvido cortado sigue siendo de C8.

## Limpiar un nombre

Se conserva el algoritmo de `DeviceNotes.clean` (aprobado por el crítico): parte en palabras, un espacio entre ellas y corte en un carácter entero. Separa donde el Core (`display_device_name`) y además en U+061C y U+00AD: es más estricto, y
el comentario no debe decir que es igual. Los espacios, con `isWhitespace` o `isSpaceChar`, no con `\s`, que no significa lo mismo en Android y en el PC; así entran U+2028 y U+2029.

## De paso: «aún no se sabe» (E21)

`Connection.devices` pasa de una lista a `StateFlow<Linked>`: `Loading`, `Known(devices)` o `Unreadable`. En su archivo, una función pura lo saca de lo que ya hay: con lista de confianza leída, `Known`; sin identidad, `Known` vacío; identidad o
confianza que no se leen, `Unreadable`; si no, `Loading`. En `hostingTurn` (D3), `Loading` es nulo y `Unreadable` es `false`: no puede entrar nadie. Las pantallas siguen viendo una lista vacía hasta que se apruebe un aviso.

## Se borra y de qué depende

`DeviceNotes.kt` entero, con sus preferencias y `changes`; `systemName` pasa a `app`. De `Connection`: `nameOf`, `rename`, `renameSelf` y `ownName`; `app` usa `DeviceCards` directamente. `isSelf` se queda.
**Depende de** `kp-sealed-file` (`17-archivo-sellado.md`): `FileDeviceCards` es su `DisposableFile` más `note` y la conversión a `CardsState`, que es una función y no un flujo derivado. Usa solo `change`: `changeAnyway` partiría de vacío y perdería lo de `earlier`. Va **después de D3**, porque toca
`AppDevices` y `AppServices`. `lastRound` y `rounded` son provisionales: se van en C9, al dueño de Sync.
