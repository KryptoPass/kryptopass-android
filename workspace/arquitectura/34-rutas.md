# C10. Rutas

**Hace.** Recuerda por dónde se llegó la última vez a cada dispositivo y si la persona quiere que se le busque.
**No hace.** No decide cuándo ni por dónde intentarlo (C11), no mira si la red lo permite (C4) y no dice quién es de confianza (C8). Una ruta no autentica a nadie: Noise lo hace siempre.
**Va después** de C8.

## API, en `kp-devices`, sin Android

```kotlin
class LanRoute(val host: String, val port: Int)          // a literal address of a local network
class RelayRoute(val origin: String, val room: ByteString)
/** Yes: it is looked for. LeftHere: the person disconnected it here. LeftThere: it was disconnected on the other device. */
enum class Wanted { Yes, LeftHere, LeftThere }
class Route(val lan: LanRoute?, val relay: RelayRoute?, val wanted: Wanted)

sealed interface Routes {
    data object Loading : Routes
    /** @param others whether a device without a record is looked for and let in. */
    class Known(val devices: Map<DeviceId, Route>, val others: Boolean) : Routes
    /** Nobody is looked for on its own. The person still can. */
    class Unusable(val why: Why) : Routes   // Damaged, Newer, Unreadable
}
class RouteBook(file: File, scope: CoroutineScope, earlier: () -> Map<DeviceId, Route>) {
    val state: StateFlow<Routes>
    suspend fun reachedBy(id: DeviceId, lan: LanRoute?, relay: RelayRoute?): Boolean
    /** The person connects it here, or links it. */
    suspend fun want(id: DeviceId): Boolean
    /** The person disconnects it here. [state] says so at once, even if it answers false. */
    suspend fun leave(id: DeviceId): Boolean
    /** The other device said that it was disconnected there. It never undoes LeftHere. */
    suspend fun leftThere(id: DeviceId): Boolean
    /** It called, and Noise says that it is [id]. LeftThere becomes Yes, and gets in even if that cannot be saved. */
    suspend fun admits(id: DeviceId): Admission          // In, LeftHere, NotKnown
    suspend fun forget(id: DeviceId): Boolean      // the ForgetStep of C8
}
```

Los cambios van de uno en uno, en el orden en que se piden, y al volver `true` están en el disco y en `state`. Con `false` no cambia nada, salvo en `leave`. Empezado, termina aunque se cancele.

## Reglas

- **`reachedBy` nunca toca `wanted`.** Hoy lo pone a `true`, sin mirar, y un cerrojo evita que un saludo tardío deshaga lo que la persona acaba de desconectar (E4). Separados, ese caso no existe.
- **Un dato no borra al otro (E2).** Llegar por la LAN conserva la sala; la sala anunciada conserva la dirección. Nulo es «no lo sé», no «quítalo».
- **Solo se escribe después de autenticar (E3):** el puerto, tras el saludo; la sala, con el anuncio dentro de la sesión. El dispositivo tiene que ser de confianza en ese momento.
- **`leave` va antes de cerrar la sesión.** Si no se puede guardar, se cierra igual y `state` ya dice `LeftHere`: `RouteBook` lo recuerda mientras viva la app, sigue siendo el único dueño, y lo escribe con el siguiente cambio. Se dice que al volver a abrirla podría reconectarse.
- **Lo que la persona desconectó aquí sigue desconectado hasta que ella lo conecte aquí.** También al reiniciar, y aunque el otro llame. Vincularlo otra vez cuenta como conectarlo: vincular llama a `want`.
- **Si fue el otro quien se desconectó, `LeftThere`:** no se le busca, pero cuando llama entra, porque alguien lo pidió allí. Sin esa diferencia, quien desconecta y luego vuelve a conectar desde su equipo se encontraría la puerta cerrada en este.
- **Al que llega y está `LeftHere`**, y solo a ese, se le contesta, después de Noise, con el cierre `USER_REQUESTED` que ya existe: Android, al recibirlo, deja de buscar. Si se contestara por un fallo de disco, el otro dejaría de buscar sin que nadie lo hubiera desconectado. Una vez por ejecución de la app, y `want` borra ese «ya se le dijo»; si aun así vuelve, se le rechaza antes de Noise, sin decir nada, y sus esperas crecientes hacen el resto. El formato no cambia. Desktop también rechaza al que se desconectó allí (`suppress_peer`).
- Una dirección que no es de LAN o un origen que no es válido no entran: se registra el motivo, y lo demás se guarda.

## En el disco

`no_backup/kryptopass-routes-v1`, con el sobre sellado de `kp-sealed-file`, formato 1. No es un `DisposableFile`: perderlo haría buscar a quien la persona desconectó. No tiene secretos, pero sí direcciones y salas: no se escriben en el registro ni en `toString`.

| Archivo | Qué hay | Al conectar la persona |
| --- | --- | --- |
| No hay | Lo de `earlier`; si tampoco, vacío y `others = true` | Se escribe |
| Bien | Lo que diga | Se escribe |
| Dañado | `Unusable`. No se toca hasta que la persona conecte con alguien | Se guarda una copia aparte y se rehace con ese dispositivo y **`others = false`**: a los demás no se les busca hasta que la persona conecte con ellos, porque no se sabe a cuál desconectó |
| Más nuevo, o el disco no lo da | `Unusable`, y se vuelve a leer en la siguiente pregunta | Se conecta igual, y no se guarda nada |

**Con `Unusable`, el que llama no entra**, en silencio y antes de Noise: podría ser el que la persona desconectó. Su llegada no rehace el archivo; solo lo hace que la persona conecte o vincule. Con `others = false`, igual para quien no tiene ficha, y `reachedBy` crea la suya con `LeftHere`, nunca con `Yes`.

Escribir es temporal, `fsync`, renombrar y `fsync` de la carpeta: queda lo de antes o lo de después. Rehacer nunca deja un momento sin archivo: la copia se hace antes, y se renombra encima.

**Lo de antes** son las preferencias `kryptopass-routes-<hash>`, que se leen una vez y solo sin archivo nuevo. Con el primer cambio se escribe todo en el nuevo, y después se borran. Si se corta en medio, manda el nuevo, y se borran en el siguiente arranque. Un registro viejo apagado, o que no se entiende, entra como
`LeftHere`: no dice quién lo apagó, y conectarlo aquí lo arregla. Lo que sea de otra identidad no entra.

## Hasta C11

`Reconnection` y `SessionRuntime` pasan a leer `state`, sin guardar otra copia. Con `Loading` no se busca ni se deja entrar a nadie, y al llegar a `Known` se llama a `resumeConnections`. El hilo principal nunca espera al disco.

## Se borra

`RecoveryMetadataStore.kt` con `RecoveryRoute`, su cerrojo global y el campo `metadataCommitFailed`. La ficha de la identidad local dentro de cada registro: la identidad no cambia sin borrar los datos de la app.
