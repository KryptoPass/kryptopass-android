# 36. D9: partir `VaultRepository`

En `kp-vault` y en quien lo usa desde `app`. Hoy son 481 líneas que siguen a las claves, cuentan el trabajo, piden claves, leen, escriben, comparan versiones, juntan conflictos, hacen copias y traducen errores. Resuelve el fallo 12 en este módulo y parte del 14.

**Hace**: una clase por motivo de cambio, e interfaces pequeñas para cada pantalla.
**No hace**: cambiar qué se escribe, cómo se cifra, ni una respuesta (`VaultAnswer`) o un texto. Tampoco cambia quién abre la bóveda: es D15, que entra con C9 de conexión.
**Va después de** D7, que cambia este mismo archivo. No depende de D8.

## Quién hace qué

| Clase | Lo único que sabe | Sale de |
| --- | --- | --- |
| `VaultSession` | Si la bóveda está abierta: sigue a `keystore.keys` y `vaultKey`, apunta el trabajo en curso, y `letGo`. **Es dueña de `gate`, de `content` y de la señal «hay que releer»** | `start`, `follow`, `gate`, `letGo`, `mutableContent`, `wake` |
| `VaultWork` | Hacer un trabajo: sesión, almacén, claves prestadas, y convertir lo que falla en `VaultAnswer` | `working`, `lent`, `guarded`, `answer`, `opened` |
| `VaultList` | Leer la lista sin secretos, y releerla cuando la sesión lo señala | `read`, `why` |
| `VaultWrites` | Escribir: de uno en uno, reintentar, y no responder hasta que la lista lo tiene | `write`, `writing`, `retrying` |
| `ItemReader` | Abrir un elemento, enseñar o copiar un valor, el código de un solo uso, los valores para rellenar | `open`, `reveal`, `copyable`, `code`, `values` |
| `ItemWriter` | Formulario, guardar, favorito, papelera | `blank`, `edit`, `save`, `favorite`, `trash` |
| `ItemHistory` | Versiones, comparar y recuperar | `history`, `compare`, `recover` |
| `ItemPartings` | Lo que cambió en dos sitios, y juntarlo | `parting`, `join` |
| `VaultBackups` | La copia que lee Desktop, y restaurarla | `backUp`, `restore` |

**Las dependencias van en un sentido**: `VaultWrites` → `VaultList` → `VaultWork` → `VaultSession`. Las cinco de abajo usan `VaultWork` para leer y `VaultWrites` para escribir. Hoy hay tres flechas al revés, y así se quitan, sin funciones que vuelvan hacia arriba:

- **`write` acaba en `read`.** Por eso no va en `VaultWork`, sino en `VaultWrites`, que conoce a las dos: hace el trabajo, y si salió bien llama a `VaultList.read` con la misma sesión antes de responder.
- **El almacén avisa de que cambió.** `VaultWork` pone de oyente a `VaultSession.stale()`, que solo deja la señal. `VaultList` la espera, con una sola lectura pendiente como mucho, igual que `wake` hoy. `back` de `VaultReader` (D7) es esa misma señal.
- **Bloquear borra `content`.** Lo hace `VaultSession` en `follow`, dentro de `gate` y en el hilo que bloquea, **no un flujo que alguien observe**: eso lo borraría un poco después. `VaultList` no escribe en `content`: llama a `VaultSession.publish(mine, read)`, que en `gate` mira si la sesión sigue siendo esa y, si no, no hace nada. Si lo es, guarda lo leído en la sesión y cambia `content` en ese mismo paso: de lo guardado salen las carpetas, y no pueden dejar de coincidir.

Ninguna de las cinco conoce a otra; lo que comparten (`detail`, `folders`, `infoOf`) son funciones sobre `OpenedItem`, en `Entries.kt`
o `ItemFields.kt`, que ya existen.

Todo es `internal`. Lo público son las interfaces y una función que lo construye:

```kotlin
interface VaultContents { val content: StateFlow<VaultContent?>; val kinds: List<VaultKind> }
interface VaultItems { /* open, reveal, copyable, code */ }
interface VaultFilling { /* values */ }
interface VaultEditing { /* blank, edit, save, favorite, trash */ }
interface VaultVersions { /* history, compare, recover */ }
interface VaultPartings { /* parting, join */ }
interface VaultCopying { /* backUp, restore */ }

/** The vault of the phone, in the parts that each one asks for. One in the whole process. */
class OpenVaultParts internal constructor(/* one of each, letGo and back */) { fun start() }
fun openVaultParts(/* what VaultRepository takes today, and [clock] and [backups] */): OpenVaultParts
```

Con las mismas firmas que hoy. `app` reparte: `AppVault` recibe las que usa, `FillService` solo `VaultContents`, `AutofillActivity` `VaultContents` y `VaultFilling`, `VaultCopies` solo `VaultCopying`, y `VaultChange` (D7) solo `letGo` y `back`.

## Lo que deja de leerse en medio

- **La hora**: `clock: () -> Long`, dada. Hoy está en `codeOf`.
- **`Context`**: solo lo usan las copias, para su carpeta. La interfaz `BackupFile`, con `write(store, fingerprint)` y `read(plain)`, es de `kp-store`, que es quien conoce el formato, y la cumple allí `DesktopBackupFile(context)` con `DesktopBackupSnapshot` y `DesktopBackupImport`. `app` la construye y `VaultBackups` la recibe. Así `kp-vault` → `kp-store` sigue siendo el único sentido. Ninguna otra clase de `kp-vault` conoce Android, salvo `Log`.

## Reglas que no se pueden perder al mover

- Al bloquear no queda nada: `follow` va en el hilo que bloquea, borra la sesión y pone `content` en null, todo dentro de `gate`, mirando los dos `.value` ahí (D6).
- Cada trabajo comprueba la sesión y se apunta en un solo paso, y se borra al acabar, pase lo que pase (D7).
- Lo leído antes de bloquear no se entrega después. **Lo escrito sí se dice**: quien creyera que no se guardó lo escribiría dos veces.
- Una escritura cada vez, y no responde hasta que la lista ya la tiene.
- La clave de la bóveda va la primera. Las demás solo ayudan si ya están abiertas; nunca se pide su contraseña. **La excepción es restaurar**: sí puede pedir la clave de la copia, que puede no ser la de la bóveda. Se pide antes de tomar el turno de escribir, y al volver se mira otra vez la sesión.
- El texto en claro de la copia se borra siempre, al hacerla y al restaurarla, también si algo falla.
- Al releer, un elemento ya leído solo se aprovecha si tiene las mismas cabezas y alguna de sus claves sigue abierta.
- `join` vuelve a pasar las reglas de la plantilla cuando la persona eligió.
- `STALE` se reintenta 5 veces, y `CancellationException` nunca se convierte en una respuesta.
- Al registro van tipos y códigos propios, nunca mensajes ni nombres.
- Las marcas de contraseñas repetidas y las bases de edición son de la sesión, y mueren con ella.

## En dos pasos

1. `VaultSession`, `VaultWork`, `VaultList` y `VaultWrites`. `VaultRepository` se queda con el resto, encima de ellas.
2. Las otras cinco, las interfaces y `app`. Se borra `VaultRepository`.

Cada paso compila y lo mira el crítico antes del siguiente.

## Se acepta con

- Leerlo y compilar `:kp-vault` y `:app`.
- `VaultRepository` borrado, y ningún archivo de los nuevos pasa de unas 200 líneas.
- `grep` de `android.content.Context` en `kp-vault`: solo `SiteLogos`, que no es de esta pieza.
- Ninguna clase recibe una función o un flujo de otra que la conozca a ella, y `content` solo se escribe en `VaultSession`.
- Los tests que usan `VaultRepository` se apuntan en `40-casos-para-probar.md`; no se tocan.

## Después: D15, quién abre la bóveda

Hoy la abre conexión, y para leer hace falta la identidad del dispositivo: si se daña, no se leen las contraseñas propias (fallos 5 y 15). En D15 la bóveda abierta y el préstamo de C17 pasan a `kp-vault`, y el autor que firma se pide solo al escribir. Necesita ficha propia,
acordada con conexión, porque entra a la vez que C9. Con esta partición solo cambian `VaultSession` y `VaultWork`.

Acordado con conexión para D15 y C9 (`37-la-boveda-para-sync.md`):

- `VaultLoans` se muda a `kp-vault` sin `SyncBinding`. La comprobación de claves (`HeldKeyTrust`) también, hecha sobre `Keystore` y `OpenPgp`, y le llega a Sync con el préstamo.
- Cada bóveda abierta tiene un número, solo en memoria, que cambia cada vez que `letGo` la suelta, aunque después el trabajo falle. `once` lo da junto con el almacén, para saber que es la misma que antes de firmar.
- Lo que se hace antes de cambiarla llega al construir como una función sin nombre de Sync. Si lanza, no hay trabajo.
- El autor tiene dos preguntas: quién es este teléfono, si ya se sabe, que no crea nada ni falla, para leer («hecho aquí»); y el que firma, que puede crearlo, solo al escribir.
- `VaultReader` y `VaultBorrower` quedan en uno, y `back` se llama cuando la bóveda ya se presta otra vez.
- La interfaz del autor es de `kp-vault`, pero `DeviceAuthor` no la cumple directamente: la une `app`, como `SyncPort`, para que conexión no dependa de `kp-vault` ni de `kp-store`.
