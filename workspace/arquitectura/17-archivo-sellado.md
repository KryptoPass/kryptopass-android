# 17. D13: el archivo sellado, compartido

**Módulo nuevo** `modules/kp-sealed-file`, Kotlin sin Android, paquete `org.kryptopass.sealedfile`. Sale de `kp-settings`; lo pide C6 (`27-fichas-de-dispositivos.md`) y después C7, C8 y C10.

**Hace**: guardar un archivo pequeño que se lee entero, saber si está ausente, dañado, más nuevo o ilegible, y reemplazarlo sin perder el anterior.
**No hace**: saber qué hay dentro, decidir qué se obedece mientras no se puede leer, ni cifrar: sella contra daños, no contra quien pueda escribir en la carpeta. Nada secreto va aquí.
**No cambia nada visible.** `settings.pb` y `reminders.pb` siguen siendo iguales byte a byte, y las API públicas de `kp-settings` también.
**Va después de D3**, y antes de C6. No depende de nada más.

## API

```kotlin
/** How one kind of file is written. @param number the format that [encode] writes, from 1. @param decode is told the format of the
 * body, which can be an earlier one, and throws if it does not know it or it is not one. */
class FileFormat<T>(val number: Int, val encode: (T) -> ByteArray, val decode: (number: Int, body: ByteArray) -> T)
/** An intact file of a format after [FileFormat.number]. Not an IOException, which DataStore would wrap. */
class NewerFormatException : RuntimeException
/** The envelope around [format], for DataStore. @param absent what there is with no file. */
fun <T> sealedSerializer(absent: T, format: FileFormat<T>): Serializer<T>

class Turn                                    // as it is
fun setAside(file: File): File                // copies; the original stays
fun discardCopy(copy: File, original: File)

/** What is known of a [DisposableFile]. */
sealed interface Kept<out T> {
    data object Loading : Kept<Nothing>
    /** @param startedOver what there was could not be used, and is set aside. True until the process ends. */
    data class Known<T>(val value: T, val startedOver: Boolean) : Kept<T>   // toString without the value
    data object Unknown : Kept<Nothing>
}
/** The only owner of [file], for what protects nothing: a damaged one is set aside and it starts from [empty].
 * @param absent what there is without a file. It is asked once, and not written until the first change.
 * @param show what [state] says of it. Pure. */
class DisposableFile<T, S>(file: File, scope: CoroutineScope, format: FileFormat<T>, empty: T, show: (Kept<T>) -> S, absent: () -> T = { empty }) {
    val state: StateFlow<S>
    suspend fun change(edit: (T) -> T): Boolean
    /** Like [change], but a file that cannot be used does not stop it: it is moved aside and [edit] starts from [empty].
     * Only for who would rather lose what there is than not go on. */
    suspend fun changeAnyway(edit: (T) -> T): Boolean
}
```

El sobre (`Envelope` y su mensaje) y mover el archivo son internos del módulo.

- **`show` y no un `map`**: `state` se cambia dentro del mismo turno que escribe, así que al volver `true` ya lo dice. Un flujo derivado llegaría tarde.
- `change` y `changeAnyway` cumplen el contrato de D2: de uno en uno, en orden; cancelado mientras espera no se hace, y empezado termina; si `edit` lanza, sale y no cambia nada; sin cambio, `true` sin escribir, salvo que no haya archivo: entonces se escribe.
- **«No hay archivo» no es «hay uno vacío».** La clase los distingue por dentro, como `Stored.Absent` en D1: el valor por defecto que recibe DataStore es una marca, nunca `empty`. Si no, DataStore vería que nada
  cambia y no escribiría. Caso: `absent()` trae un nombre de antes, la persona lo quita, queda igual a `empty`, y al reabrir volvería. Todo cambio sobre lo ausente se escribe.
- `changeAnyway`: si no se puede con lo que hay, vuelve a leer y lo intenta otra vez. Si sigue sin conocerse, mueve el archivo y escribe `edit(empty)` **siempre**, aunque sea igual a `empty`: sin archivo, la próxima vez se
  preguntaría a `absent`. Escrito, `true` y `startedOver`. Si no se puede escribir, devuelve el archivo a su sitio, responde `false` y sigue `Unknown`. Si ni eso se puede, también `false`: el archivo queda apartado, y la próxima
  vez cuenta como ausente.
- **Cortado entre mover y escribir** no queda archivo, y al reabrir se pregunta a `absent`. Por eso `changeAnyway` no es para quien tenga un `absent` propio, como C6. Con los recuerdos da vacío, y está bien.
- **Cambia `forgetVault`**: hoy, tras mover el archivo, responde `true` sin escribir. Ahora, con el disco lleno responde `false` y no se crea la bóveda, que es lo que ya decía su contrato en `13-recuerdos.md`.
- Si `absent` lanza: `empty`. Quien lo da registra por qué. Tras un daño no se pregunta: es más viejo que lo dañado.
- Los campos desconocidos van dentro de `T`, como hoy en `KeptReminders`.

**El nombre avisa.** `DisposableFile` es solo para lo que se puede perder. Lo que protege algo (ajustes, confianza, rutas) **no puede usarla**: monta su propia regla con el serializador, el turno y `setAside`, como `FileSettings`.
Mover el archivo es interno por eso: para los ajustes, un archivo ausente es `Factory` y apagaría «Solo por VPN». Si C7, C8 y C10 acaban repitiendo entre sí la regla de `FileSettings`, se saca entonces, no antes.

## En el disco

| El archivo | `DisposableFile` |
| --- | --- |
| Ausente | `Known(absent())`, sin escribir |
| Dañado | Copia a `.damaged-N`, reemplaza por `empty`, `Known(empty, startedOver = true)`. Si falla el reemplazo, se borra esa copia y queda `Unknown` |
| De un formato anterior que `decode` conoce | `Known`. Se escribe en el nuevo con el primer cambio |
| Más nuevo, ilegible, o falló la copia o el reemplazo | `Unknown`; `change` responde `false` y no se toca |

El sobre no cambia: campos 1, 2 y 3, y la suma sobre `format` (4 bytes, el mayor primero) y `body`. El mensaje pasa de `SettingsEnvelope` a `SealedEnvelope`: el nombre no va en el archivo. El número de formato es de cada
clase de archivo; los dos de hoy son 1. Solo es «más nuevo» lo que pasa de `number`. Uno anterior llega a `decode` con su número: subir el formato no convierte en dañado lo que ya estaba guardado. El 0 es dañado. Los cortes son los de D1 y D2, que ya están aceptados.

## Qué queda en `kp-settings`

`FileSettings` con su regla, usando el módulo. `FileReminders` se queda en `Reminders` ↔ `KeptReminders` y dos llamadas: `change`, y `forgetVault` con `changeAnyway`. El módulo no se ve en su API pública (`implementation`).

**Se borra** de `kp-settings`: `Envelope.kt`, `SealedSerializer.kt`, `Turn.kt`, `SetAside.kt`, `SettingsEnvelope` y todo lo que `FileReminders` tiene de disco. No queda ninguna copia.

**Tests.** No se escribe ni se ejecuta ninguno. Los de `kp-settings` que usan esas piezas internas dejarán de compilar, y no se tocan: se apunta en `40-casos-para-probar.md` para la etapa de pruebas. Se acepta leyendo, y compilando
`:kp-sealed-file`, `:kp-settings` y `:app`.
