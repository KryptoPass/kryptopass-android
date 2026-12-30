# C7. La identidad de este dispositivo

**Hace.** Guarda la identidad del teléfono, la crea una sola vez y termina o deshace una creación que se cortó. Cierra F5 en este lado.
**Va después de C6 y C8.**
**No hace.** No dice en quién se confía (C8), no pone nombres (C6) y no abre la bóveda. Que la bóveda se lea sin identidad, la otra mitad de F5, es de C9.

## API, en `kp-peers`

```kotlin
/** What there is. Asked again every time: nothing of it is written down. */
sealed interface OwnIdentity {
    /** The caller closes it. */
    class Ready(val identity: DeviceIdentity) : OwnIdentity
    data object None : OwnIdentity
    /** There is one, or there was, and it cannot be used. It is never replaced. */
    data object Damaged : OwnIdentity
    /** Made by a later version. */
    data object Newer : OwnIdentity
    /** The phone does not answer. It may in a while. */
    data object Unavailable : OwnIdentity
}
/** The only owner of the identity. There is one in the process. It blocks: not for the main thread. */
class Identities(files: IdentityFiles, key: IdentityKey, leftovers: () -> Boolean) {
    /** Ends or undoes a creation that was cut. It never begins one. */
    fun read(): OwnIdentity
    /** Only creates with [OwnIdentity.None]. It gives what is on the disk, read back. */
    fun readOrCreate(): OwnIdentity
}
/** The files, one step each. A failure of the disk is an IOException, and never «there is none». */
interface IdentityFiles {
    fun record(): ByteArray?
    /** Whole and durable when it returns, or it throws. */
    fun keep(record: ByteArray)
    fun creating(): Boolean
    /** Durable when it returns, the folder too, or it throws: the key is made after this. */
    fun beginCreating()
    fun endCreating()
    /** The record and what was half written. Only while [creating]. */
    fun dropCreated()
}
/** A key of this phone that never leaves it. */
interface IdentityKey {
    /** Throws if the phone fails. [NotSeen] is an absence that this Android cannot tell from a failure. */
    fun look(): KeyLook   // Here, Absent, NotSeen
    fun create()
    fun delete()
    fun seal(record: ByteArray): ByteArray
    /** @throws NotOpened if it is not what this key sealed. Anything else thrown is of the phone. */
    fun open(sealed: ByteArray): ByteArray
}
```

`Identities` no conoce Android. `AndroidIdentityFiles` y `AndroidIdentityKey`, en el mismo módulo, solo traducen. `leftovers` lo cumple `TrustStore.exists` (hay una lista de confianza sin identidad); si no puede mirar, lanza, y sale `Unavailable`.

**Mirar la llave** es `KeyStore.getKey(alias, null)`, nunca `containsAlias`, que contesta «no hay» también cuando falla. Desde Android 12, `getKey` da nulo solo si no existe (`Absent`) y lanza con lo demás. En Android 11 no se distinguen: nulo es `NotSeen`.

## En el disco: nada de lo que hay cambia

Las identidades de hoy se siguen leyendo: la misma carpeta (`noBackupFilesDir/peers-v1`), el mismo nombre de archivo y de llave, la misma cabecera `KPDR` con su versión, los mismos datos autenticados y el mismo AES-GCM. **Se conservan** tal cual esas cuatro
fórmulas y las comprobaciones de dueño y permisos, porque cambiarlas dejaría a los teléfonos sin identidad. Lo nuevo es un archivo vacío al lado, `….creating`.

**Crear.** 1, la marca, con `fsync` del archivo y de la carpeta; 2, la llave; 3, el registro: temporal, `fsync`, renombrar, `fsync` de la carpeta; 4, quitar la marca y `fsync`; 5, leerlo del disco y darlo. Sin el 4 no se da a nadie. De ahí la regla: **con marca, nadie la conoció nunca.**

| Marca | Registro | Llave | Sale |
| --- | --- | --- | --- |
| no | no | no | `None`; con `leftovers`, `Damaged`: hubo una y otros confiaban en ella |
| no | sí | sí | Se abre: `Ready`. No se abre o no se entiende: `Damaged`. Versión mayor: `Newer` |
| no | sí | no, o no se ve | `Damaged` |
| no | no | sí | `Damaged` |
| sí | no | da igual | Se cortó antes del 3: se borra lo escrito, la llave y la marca, en ese orden, y se vuelve a mirar |
| sí | sí | sí | Solo faltaba el 4: se hace, y se sigue como sin marca |
| sí | sí | no | El registro llegó al disco y la llave no. Nadie puede abrirlo ni lo conoció: se borra todo, como en la fila de «sí, no» |
| sí | sí | no se ve | `Unavailable`: no se borra por una duda |

Un paso que falla en cualquier fila: `Unavailable`, y se repite en la siguiente pregunta. Solo se borra algo con marca. En la primera fila, `NotSeen` cuenta como que no hay: sin registro, esa llave no abriría nada. Con una llave sin registro ni marca, que es lo que dejaba el corte del prototipo, sale `Damaged`: no se distingue de un registro
perdido, y no se regenera.

`Damaged` solo sale de algo comprobado. Un error del almacén de llaves o del disco es `Unavailable`: tomarlo por daño diría a la persona que ha perdido algo que sigue ahí. **Límite:** en Android 11, un fallo momentáneo puede salir como `Damaged`. No se apunta ni se borra nada, y la
siguiente pregunta lo corrige.

## Dos a la vez, y cancelar

Un cerrojo dentro de `Identities`: dos que crean a la vez reciben la misma. Se acaba el cerrojo global: `VaultSync` y `ProfileSyncIdentity`, que hoy hacen cada uno su `IdentityStore`, reciben la de siempre. No se cancela a mitad; quien pidió cancelar lo mira
al volver, y la identidad creada se queda para la próxima vez.

## Quién crea y quién solo lee

Crean, con `readOrCreate`: enseñar un código, leer uno de **vincular**, y abrir la bóveda para escribir. Todo lo demás usa `read`: reconectar nunca crea (`AGENTS.md`). Los tres, después de recibir `Ready`, abren siempre `TrustStore` (`open`, C8), y no solo si acaban de crearla: así, un corte entre dar la identidad y crear la lista de confianza se arregla en la siguiente, con una lista vacía. `Damaged` y `Newer` se dicen como hoy («está dañado»); `Unavailable`, como un fallo que se puede repetir. El registro
dice el caso y el paso, sin identificadores. Los bytes abiertos se borran de la memoria al acabar.

## Se borra

`IdentityStore.kt`, `ProfileState` y las tres copias de «leer o crear» de `Joining`, `Hosting` y `VaultSync`. También `reset` y `validateReset`: solo los usaba la rama de `Forgetting` que quita C6. Desvincular
todos conserva la identidad. También `ProfileId` y `SecurityResult`, que tras C8 ya no usa nadie más. `Profiles.kt`, de androidTest, usa los dos `reset` y dejará de compilar: se apunta y no se toca.

**Lo que no resuelve** y va a `decisiones.md`: con `Damaged`, ese teléfono no puede volver a vincularse nunca, salvo borrando los datos de la app, y con ellos la bóveda.
