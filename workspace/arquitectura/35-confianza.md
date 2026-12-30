# C8. Confianza y olvidar

**Hace.** Dice en qué dispositivos confía este teléfono y olvida uno del todo, aunque se corte a medias. Cierra F3, V10, V11, V12, V15 y V16.
**No hace.** No crea la identidad (C7), no pone nombres (C6) y no retira permisos: eso es una revocación, y la hace la bóveda. Desvincular nunca la hizo.
**Va después** de C6 y **antes de C7**, por el fallo V16. No necesita C7: solo pide el identificador de este teléfono, que hoy da `IdentityStore`.

## `TrustStore`, en `kp-peers`

```kotlin
sealed interface Trusted {
    /** @param leaving no longer trusted, with something still to clean. */
    class Known(val peers: List<PublicIdentity>, val leaving: Set<ByteString>) : Trusted
    data object Damaged : Trusted
    data object Newer : Trusted
    /** The disk does not answer. It may in a while. */
    data object Unavailable : Trusted
}
/** The only owner of who is trusted. One in the process, it blocks: not for the main thread. */
class TrustStore(file: File) {
    /** There is a list. For C7: with no identity, somebody trusted another one. @throws IOException */
    fun exists(): Boolean
    /** A missing list is made again, empty: it trusts nobody. */
    fun open(own: ByteArray): Trusted
    /** In one transaction: not trusted, and noted as leaving. Of one already leaving, or never linked, nothing. @throws TrustStoreException */
    fun leave(own: ByteArray, peer: ByteString)
    /** Everything of it is clean. @throws TrustStoreException */
    fun left(own: ByteArray, peer: ByteString)
    /** What the core asks. Committing one that is leaving, or whose keys changed, throws. */
    fun of(own: ByteArray): TrustRepository
}
```

Se mira el disco en cada pregunta, como ahora: nadie guarda una copia de en quién confía. Solo `Known` da a alguien; con lo demás no se confía en nadie y no se borra nada.

## En el disco

El mismo archivo SQLite, en el mismo sitio y con la misma cabecera y tablas: los teléfonos de hoy siguen vinculados. Una tabla más, `leaving(device_id)`, y versión 2. Se pasa de 1 a 2 en la transacción del primer olvido; hasta entonces se lee la 1 tal cual. Se conservan los
límites, las comprobaciones de dueño y permisos, el diario `DELETE` con sincronización completa y las filas `revoked = 1`, que nunca son de confianza ni se pueden volver a vincular.

**Fallo de hoy (V16):** una escritura cortada deja un `-journal`, y el código toma cualquier `-journal` por daño: la confianza queda dañada para siempre. SQLite sabe deshacerlo, pero solo si se abre para escribir. Desde ahora se abre siempre para escribir, también para leer. Con base de datos,
un `-journal` nuestro es normal; un `-wal` o un `-shm`, `Damaged`. Sin base de datos, lo que quede suelto se borra y se empieza vacía, como ya se hace.

**Crearla también se puede cortar.** Android crea el archivo, y su tabla `android_metadata`, antes de nuestra transacción. Un archivo de 0 bytes, o uno sano de versión 0 sin ninguna tabla nuestra, es el resto de eso: nunca hubo nadie de confianza. Cuenta como ausente, también en `exists`, y se crea de nuevo. Versión 0 **con** tablas nuestras es `Damaged`.

`Damaged` solo sale de algo comprobado: cabecera, versión 0 con tablas, tablas, dueño, ser de otra identidad, o que SQLite diga que está corrupto («malformed», «not a database»), al abrir o al leer. Un error de disco o de «no se puede abrir» es `Unavailable`. El manejador de errores de SQLite no hace nada: el que trae Android borra el archivo.

## `Forgetting`, en `kp-connection`

```kotlin
/** What Forgetting needs of the trust. It is given the identity of this phone; it is not for the main thread. */
interface Leaving {
    /** @throws TrustStoreException */
    fun leave(device: DeviceId)
    /** @throws TrustStoreException */
    fun left(device: DeviceId)
    /** Empty without an identity. Null: the list cannot be read. */
    fun all(): Set<DeviceId>?
}
/** It returns when nothing of [device] runs any more: its session, its attempts and what waits to look for it. */
fun interface SessionEnd { suspend fun end(device: DeviceId, unpaired: Boolean) }
/** Something kept about a device. Doing it twice is harmless, and it does not know the others. It throws if it is not clean. */
fun interface ForgetStep { suspend fun forget(device: DeviceId) }
class Forgetting(trust: Leaving, steps: List<ForgetStep>, sessions: SessionEnd, scope: CoroutineScope) {
    /** Done as soon as it is not trusted. Cleaning goes on alone. */
    suspend fun forget(device: DeviceId, theyLeft: Boolean): Boolean
    /** Before linking and before looking for anybody. It repeats 2 to 4. @return the ones that still are leaving; null if the list cannot be read. */
    suspend fun finish(): Set<DeviceId>?
}
```

1. `trust.leave`. Si falla, `false`: sigue vinculado, no se avisa a nadie y nada más cambió.
2. Se cierra su sesión, con `UNPAIRED` si está abierta y no fue el otro quien se fue. Se espera a que termine del todo, 8 s como mucho.
3. Los pasos: permiso de contraseñas recordadas, salas, marca de Sync, ruta y ficha. Se intentan todos aunque uno falle. El nombre se queda, para el historial.
4. Si salieron todos **y la sesión terminó**, `trust.left`: una sesión atascada aún podría escribir su marca o su ruta después de limpiarlas. Si no, queda apuntado y se registra qué paso falló, sin identificadores.

| Se corta o falla | Queda |
| --- | --- |
| Antes o en el 1 | Vinculado |
| Entre el 1 y el 4 | Ya no es de confianza. `finish` lo termina al arrancar, antes de conectar y de escuchar. El otro equipo puede creer que sigue vinculado: no podrá entrar |
| Al arrancar vuelve a fallar | Se conecta con los demás igual. No se puede volver a vincular ese hasta que acabe |

**Volver a vincularlo** empieza por `finish`. Si sigue en `leaving`, lo rechaza el `commit`: así no hereda una marca de Sync vieja (V15). **Límite:** el núcleo no dice quién es el otro hasta el `commit`, y para entonces el otro equipo ya puede darse por vinculado; al conectar se le rechaza, y se arregla vinculando otra vez. Solo pasa si `finish` acaba de fallar con ese mismo. Pedido al núcleo en `decisiones.md`. Lo que quede de un dispositivo no impide vincular otro; con nulo no se vincula ni se busca a nadie.
**Dos a la vez:** de uno en uno, en orden. Olvidar ya no ocupa la operación de `Controller` ni contesta «ocupado». Si a la vez entra una sesión del mismo, o empezó antes de `leave` y el paso 2 la ve, o lo primero que hace es mirar la confianza y termina sin escribir nada. Quien llama puede cancelar su espera; lo empezado termina. **Olvidar todos** va uno a uno, sigue aunque uno falle y dice si alguno no se pudo.
**El otro nos olvidó:** lo mismo, con `theyLeft`. Solo lo provoca un cierre `UNPAIRED` dentro de una sesión autenticada. El olvido toma su turno **antes** de que esa sesión cuente como terminada, sin esperarlo allí. Vincular empieza por `finish`, que va por el mismo turno: así, si el otro vuelve a vincularse enseguida, el olvido ya está hecho y no se lleva el vínculo nuevo. Desaparece el reintento cada segundo de `forgetDeparted`.

## Se borra

El `TrustStore` de `kp-connection`, `Forgetting.kt`, `PeerTrust.kt` salvo comparar identidades, `validateNewProfileCreation` (los tres sitios que crean la identidad preguntan a `exists()`) y sus `reset`. `ProfileId` y `SecurityResult` los usa aún `IdentityStore`: se van con C7. Los `ForgetStep` los da cada dueño; `SessionEnd` lo cumple hoy `Controller`, con todo lo que `maintainProfile` quita de la memoria, y `SessionSlot` en C11. También se borra `maintenance` de `Operation`, con `healStaleMaintenanceLocked`.
Con `Damaged`, la salida es la misma pregunta de C7 en `decisiones.md`: «Empezar de nuevo con los dispositivos».
