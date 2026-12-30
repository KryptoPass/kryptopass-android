# 13. D2: recuerdos

En `kp-settings`, después de D1. Paquete `org.kryptopass.settings`.

**Hace**: recordar cosas que pasaron y que solo sirven para enseñarlas: cuándo se guardó la última copia de la bóveda y de cada clave, y cuántas
veces se usó cada gesto de la lista.
**No hace**: decidir nada. Perderlo no quita ninguna protección, y por eso no va en el archivo de los ajustes ni sigue sus reglas ante un daño.
Tampoco lee la hora: se la dan.

## API

```kotlin
/** @param vaultSaved of the vault that there is now. @param keysSaved by fingerprint, which toString does not show. Times in milliseconds. */
data class Reminders(val vaultSaved: Long? = null, val keysSaved: Map<String, Long> = emptyMap(), val gestures: Gestures = Gestures())
data class Gestures(val toEnd: Int = 0, val toStart: Int = 0)

sealed interface RemindersState {
    data object Loading : RemindersState
    data class Known(val reminders: Reminders) : RemindersState
    /** There is a file and it says nothing that can be trusted. It is not «never». */
    data object Unknown : RemindersState
}
interface RemindersStore {
    val state: StateFlow<RemindersState>
    /** @return whether it was kept. */
    suspend fun change(edit: (Reminders) -> Reminders): Boolean
}
/** For who is about to create a vault or to set one aside. */
interface VaultDate {
    /** Forgets [Reminders.vaultSaved]. In [RemindersState.Unknown] it sets the file aside and starts empty.
     * @return false if nothing could be written: then the vault must not change either. */
    suspend fun forgetVault(): Boolean
}
class FileReminders(file: File, scope: CoroutineScope) : RemindersStore, VaultDate
```

Mismo contrato que D1 para el orden, la cancelación, `edit` que lanza, y que `state` ya esté al día al volver `true`. Mientras carga, `change` espera.
Un cambio que no cambia nada responde `true` sin escribir, salvo en `Unknown`.

## En el disco

Único dueño de `reminders.pb`: `FileReminders`. El mismo sobre de D1 (`format`, `body`, `sum`), con otro contenido.

| El archivo | Qué pasa |
| --- | --- |
| Ausente | `Known(Reminders())` |
| Dañado | Copia a `reminders.pb.damaged-N`, **reemplaza el original por uno vacío** y `Known(Reminders())`. La app dirá «ninguna»: anima a hacer otra copia, que es el lado bueno del error |
| Más nuevo, no se puede leer, o falló la copia o el reemplazo del dañado | `Unknown`. `change` responde `false` y el archivo no se toca. Si la copia ya estaba hecha y falló el reemplazo, se borra esa copia: el original sigue en su sitio |

**Orden.** Quien guarda una copia de seguridad escribe primero el archivo de la persona y después el recuerdo. Cortado en medio, la app dice
una fecha más vieja que la real, nunca una más nueva.

**De qué bóveda es la fecha.** `vaultSaved` se quita con `forgetVault` **antes** de apartar, crear o reemplazar la bóveda, y si responde `false` no se sigue.
En `Unknown` aparta el archivo a `reminders.pb.damaged-N` y empieza vacío: un archivo que no decide nada no puede impedir crear una bóveda. Cortado en
medio dice «ninguna», nunca la fecha de otra. Restaurar una copia la une a la bóveda que hay, así que la fecha no cambia: sigue siendo la de la última
copia que se hizo, y si no había, «ninguna». El código de hoy responde `true` con solo mover el archivo, aunque no se pueda escribir; con D13 (`17-archivo-sellado.md`) pasa a `false`.
El paso y su test van en D4 al crear, en la parte de
`AppAccess`, y en D7 al apartar.

Al borrar una clave, su fecha se quita después; si se corta, sobra una línea que nadie enseña.

La lectura y la escritura con DataStore son las de D1. El sobre se comparte. Si al escribirlo sale más código repetido, dilo antes de tocar D1.

## Se acepta con

El contrato sobre la real y la falsa; cada fila de la tabla, con el archivo igual donde no se toca; reabrir; dañar y abrir tres veces: una sola copia; con un archivo más nuevo, `forgetVault` funciona, dice «ninguna» y conserva el apartado; sin
poder escribir, `false`; no se puede escribir: `false` y nada
cambia; un ejemplo de la versión 1 en los recursos de test. **No está hecha** hasta que D3 borre `key-backups` y los recuerdos de `settings`.
Las fechas del prototipo no se pasan: dirá «ninguna».

En D3, cada servicio recibe solo su parte: claves, bóveda o gestos.
