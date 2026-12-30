# 31. D14: las revocaciones no se van con la bóveda

En `kp-store`, con una ampliación pequeña de `kp-sealed-file`. Va antes de D7, y no depende de D6.

Retirar el permiso a un dispositivo es una declaración firmada, y hoy solo vive dentro de la bóveda. Si la bóveda se aparta, se daña o falta, la nueva empezaría sin ella y el retirado podría volver a entrar.

**Hace**: guardar una copia fuera de la carpeta de la bóveda, ponerla en toda bóveda nueva, y negarse a empezar otra si se perdieron.
**No hace**: decidir quién puede escribir (`Authority`), ni guardar certificados: volver a dar un permiso pide siempre a la persona. La dueña sigue siendo la bóveda; esto es su copia. Tampoco deja seguir confirmando dispositivos uno a uno: es C18, aplazada.

## API

```kotlin
// kp-sealed-file. For who reads and writes the file itself, and blocks. sealedSerializer is written over them.
fun <T> FileFormat<T>.seal(value: T): ByteArray
/** @throws NewerFormatException @throws CorruptionException */
fun <T> FileFormat<T>.unseal(file: ByteArray): T

// kp-store
/** What outlives a vault. It blocks, and calls nobody. */
internal interface RevocationCopy {
    /**
     * Adds those that are missing. When it returns they are on the disk.
     *
     * @param vault all that the vault has, with the new ones, and never only the new ones: a damaged copy is made again from it.
     * @throws SyncException [SyncError.STORAGE] if they are not on the disk.
     */
    fun keep(vault: List<Revocation>)
    /** Changes nothing. @throws SyncException [SyncError.STORAGE] if it cannot be known. */
    fun look(): Copied
}
internal sealed interface Copied {
    data class Whole(val revocations: List<Revocation>) : Copied
    data object Absent : Copied
    data object Damaged : Copied
}
internal class FileRevocationCopy(file: File) : RevocationCopy

// VaultPlace. It changes.
enum class NewVaultResult {
    Done,
    /** Nothing was touched: the devices that were taken their permission back are not known, and they would come in again. */
    WouldForget,
    /** It could not, or could not make sure of it: look again. */
    Failed,
}
/** Only over [VaultFile.Absent]. @param afterAnother this phone already had a vault: no copy means lost, and not «none». */
suspend fun create(afterAnother: Boolean): NewVaultResult
```

Hay una sola copia, de `SqliteVaultPlace`, que se la da a cada `AndroidVaultStore` que abre. Fuera del módulo no se ve. `setAside` (D7) responde también con `NewVaultResult`.

## En el disco

`no_backup/kryptopass-revocations-v1`, permisos 0600, en el sobre sellado, formato 1. El cuerpo es una fila por revocación: dispositivo, huella y firma, cada uno con su largo delante (2 bytes, big endian), y la fecha (8 bytes, big endian).
La firma llega a `SYNC_MAX_KEY_SIGNATURE_BYTES`, 8192. Al escribir, un largo fuera de rango lanza y nunca se recorta; al leer, un largo que no cuadre o bytes de sobra son un archivo dañado. Una por dispositivo y huella, la primera que llegó, como en la tabla
de la bóveda. No va cifrada: no tiene secretos, y la bóveda guarda lo mismo en claro.

Se escribe entera en un archivo al lado, se asegura, se renombra encima y se asegura la carpeta. Rehacer una dañada es lo mismo, después de guardar una copia aparte (`setAside` de `kp-sealed-file`, que deja el original en su sitio): en ningún momento falta el archivo.
Si no hay nada nuevo no se escribe, salvo la primera vez: al mirar, abrir o crear una bóveda queda siempre el archivo, aunque no haya ninguna. Así, que no exista significa algo. Con cerrojo propio, que nunca se coge antes que el de la bóveda.

## Cuándo

| Pasa | Qué se hace |
| --- | --- |
| Se guarda una: retirada aquí, llegada por Sync o en una copia restaurada | En `insertStatements`, el único sitio por el que entran, **dentro de la transacción y antes de confirmarla**: `keep` con toda la tabla, ya con las nuevas. Si lanza, la transacción se deshace y no se guardó nada. Sin ninguna nueva no se llama: un certificado nunca falla por la copia |
| `look()` da `Present`, por primera vez en el proceso | Se lee la tabla y se llama a `keep`. **Es lo que hace la primera copia**: `StartWatch` mira al arrancar, antes de que nadie abra la bóveda, y la tabla no va cifrada, así que no hace falta ninguna clave. Un teléfono de hoy la tiene desde el primer arranque tras actualizar. Si falla, se registra, la respuesta de `look` no cambia, y se repite en la siguiente mirada |
| `open()` | Lo mismo, si aún no se ha hecho. Si no se puede, la bóveda se abre igual y se registra: no poder copiar no deja a nadie fuera de sus contraseñas |
| `create()` | Las de la copia se escriben en `vault.new`, antes del renombrado. Si no hay copia y es la primera bóveda, se deja una vacía antes de renombrar. Si se perdieron, `WouldForget` |
| Se aparta una bóveda (D7) | Antes de renombrar se lee su tabla y se llama a `keep`: en «Falta la clave» puede que nadie la haya abierto. Con `Present` se abre como en `open()`, que deshace una escritura cortada; si no se puede, `Failed`. Con `Damaged` u `OtherVersion` se intenta, solo con cabecera nuestra y en solo lectura; si no se puede, basta con una copia sana, y sin ella, `WouldForget` |

Una bóveda recién creada con revocaciones sigue contando como vacía: no son objetos.

## Cuándo se han perdido

No saber a quién se le retiró el permiso no es lo mismo que no habérselo retirado a nadie.

| Hay | Se entiende |
| --- | --- |
| Copia sana, aunque esté vacía | Lo que diga |
| Sin copia, y es la primera bóveda del teléfono (`NewVault`, `afterAnother = false`) | Nunca hubo ninguna |
| Sin copia, la bóveda ha desaparecido y hay claves (`startEmpty`, `afterAnother = true`) | Perdidas |
| Copia dañada, y ninguna bóveda de la que rehacerla, también en `NewVault` | Perdidas |
| Se aparta una bóveda de la que no se pudo leer la tabla, y no hay copia sana | Perdidas |

**Perdidas: no se empieza otra bóveda.** `WouldForget`, y en el disco no cambia nada, tampoco la copia dañada: el siguiente intento ve lo mismo. No hay marca ni estado nuevo. Quien llama lo explica (D7).

**Límite:** hace falta que falten o se dañen las dos cosas. Ese teléfono no puede empezar otra bóveda sin borrar los datos de la app. La salida buena es C18, aplazada (`decisiones.md`).

## Cuando algo va mal

| Falla | Qué pasa |
| --- | --- |
| Corte o fallo entre la copia y la bóveda | La copia tiene una de más. Es una declaración firmada por la clave de la persona: como mucho, la siguiente bóveda es más estricta |
| `keep` lanza con Sync en marcha | La ronda falla antes de aplicar nada, y el otro equipo las vuelve a mandar (comprobado por conexión en `SyncSession.learn`) |
| Copia dañada, con bóveda | El siguiente `keep` la rehace entera con las de la bóveda: al abrirla, al apartarla o al llegar una nueva |
| Copia de un formato posterior, o el disco no la da | No se toca. `keep` y `look` lanzan; `create` y `setAside` responden `Failed` |

Al registro van cuántas son y el motivo; nunca dispositivos ni huellas.

## Se acepta con

Leerlo y compilar `:kp-sealed-file`, `:kp-store` y `:app`. Los casos van en `40-casos-para-probar.md`. Se borra el `create()` sin parámetro.
