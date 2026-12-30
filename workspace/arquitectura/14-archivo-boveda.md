# 14. D4: el archivo de la bóveda, mirarlo y crearlo

En `kp-store`. Resuelve el fallo 4 y prepara el arranque (D5).

**Hace**: decir qué hay en el sitio de la bóveda, crear una vacía, entera o nada, y dar la única que hay abierta.
**No hace**: elegir pantalla, abrir claves, leer elementos, apartar una bóveda (D7) ni partir `AndroidVaultStore` (D8).

## API

```kotlin
sealed interface VaultFile {
    data object Absent : VaultFile
    /** @param objects versions and deletion marks. @param keys the fingerprints of both: any of them may open part of it. */
    data class Present(val objects: Int, val keys: Set<String>) : VaultFile
    data object Damaged : VaultFile
    /** It is a vault, of a layout that this app does not know. */
    data object OtherVersion : VaultFile
    data object Unreadable : VaultFile
}
interface VaultPlace {
    suspend fun look(): VaultFile
    /** Only over [VaultFile.Absent]. With anything else it touches nothing and answers false; also if it could not. */
    suspend fun create(): Boolean
}
/** One in the whole app, made by it. */
class SqliteVaultPlace(noBackup: File, io: CoroutineDispatcher) : VaultPlace {
    /** Never creates. Fails if the one that it gave is still open. */
    fun open(): AndroidVaultStore
}
```

**El turno** es de ese objeto, que `app` crea y reparte: `look`, `create` y `open` van de uno en uno. `AndroidVaultStore.open` deja de ser pública.
Con la bóveda abierta, `look` le pregunta a ella y no al archivo: si Sync está escribiendo hay un diario legítimo, y no es un daño.

## Qué cuenta como qué

Manda la primera fila que se cumpla. «Diario» es `vault.db-journal`, `-wal` o `-shm`. El orden: se mira en crudo que la marca es nuestra;
si lo es y hay un `-journal`, se deja que SQLite se recupere; después se decide la fila.

| # | En `kryptopass-vault-v1/` | `look` |
| --- | --- | --- |
| 1 | Error del disco al mirar | `Unreadable` |
| 2 | Nada, ni carpeta; o solo `vault.new` y su diario | `Absent`. Si la carpeta está vacía y con permisos abiertos, `create` los corrige: es el corte entre crearla y cerrarla |
| 3 | Carpeta con algo más y permisos abiertos a otros, o el archivo con ellos | `Damaged` |
| 4 | `vault.db` de 0 bytes, sin diario | `Absent` |
| 5 | `vault.db` de **4096 bytes exactos** y sin diario, cabecera nuestra, ninguna tabla y `user_version` 0 o 1 | `Absent`. Es una sola página sin tablas: lo que dejaba el prototipo al cortarse, también entre poner una marca y la otra |
| 6 | Hay `-wal` o `-shm` | `Damaged`, sin abrirlo: esta app nunca los usa |
| 7 | Cabecera nuestra, `user_version` 1 y todas las tablas | `Present`. Si SQLite dice «corrupt» al contar, `Damaged` |
| 8 | Cabecera nuestra, y otra `user_version` o solo algunas de las tablas: hubo formatos anteriores con la misma cabecera | `OtherVersion` |
| 9 | Cualquier otra cosa. Entre ellas: más de una página y ninguna tabla, 0 bytes con diario, diario sin `vault.db`, no es SQLite o no es nuestra | `Damaged`: puede haber datos que rescatar |

`look` no crea ni cambia nada en la bóveda, con una excepción (la copia de las revocaciones, que va fuera, es de `31-revocaciones.md`): si la app murió guardando, hay un diario y SQLite deshace ese cambio a medias al abrir. Es la
recuperación normal, y solo se le deja si la cabecera es nuestra. El manejador de daños nunca es el de fábrica, que borra el archivo.

La comprobación de cabecera, versión y tablas es **una sola**, para `look` y para `open`.

## Orden al crear

1. Borrar `vault.new` y `vault.new-journal` si quedaron de un corte: nunca han tenido datos.
2. Crear `vault.new` con su esquema y cerrarlo. 3. Asegurarlo en el disco.
4. Volver a mirar: si ya no es `Absent`, **o hay cualquier diario de `vault.db`**, parar. SQLite podría aplicar ese diario viejo a la bóveda nueva.
5. Renombrar a `vault.db`, y asegurar la carpeta.

| Se corta | Queda | La próxima vez |
| --- | --- | --- |
| Antes de 5 | Como mucho `vault.new` y su diario | `Absent`, y se crea otra vez |
| Después de 5 | La bóveda vacía entera | `Present(0, {})`, que el arranque trata como vacía |

## Quién lo usa y qué se borra

Decidido con el arquitecto de conexión: **`openStore` solo abre** (`app` le pasa `SqliteVaultPlace.open`). Esa función no
sabe quién la llama, y Sync también abre por ahí: si creara, una bóveda perdida se convertiría desde segundo plano en una vacía, sin que nadie se entere.

Quien crea es `app` (`AppAccess`), con la persona delante, y siempre **antes de guardar la clave**. Lo decide lo que diga `look`:

| `look` | Crear una clave (`create`) | Clave de un archivo o recibida (`begin`, `beginWithFinger`) |
| --- | --- | --- |
| `Absent` | `forgetVault` (`13-recuerdos.md`), `create`, y después la clave. Si uno falla, no se hace lo siguiente | Igual |
| `Present(0, {})`: queda de un corte | La clave | La clave |
| `Present` con contenido | Se para siempre | Si la clave que llega está en `keys`, se guarda sin crear nada, y la bóveda se abre con ella. Si no, se para y se dice |
| Lo demás | Se para | Se para |

**Esta tabla es solo de `AppAccess`**: entrar en la app cuando ninguna clave del teléfono abre la bóveda. Con la bóveda ya abierta, añadir otra clave desde
la pantalla de claves (`AppKeys`), elegida o recibida, es legítimo aunque no abra nada: va detrás de las que hay y no pasa por aquí.

Cortado entre la bóveda y la clave queda una bóveda vacía sin clave, que cuenta como vacío. Con una clave recibida, guardarla certifica el dispositivo, y
eso ya necesita la bóveda.

La huella de una clave elegida la da `OpenPgp.inspect`. La de una recibida la tiene conexión: `KeyOwner.fingerprint` llega con C2
(`24-ajustes-dados.md`), que tiene que estar escrita antes de tocar `AppAccess`.

Abrir con una clave que ya estaba no crea nada: si falta la bóveda, es «Clave sin bóveda», y eso lo enseña D6. Hasta entonces la pantalla no lo dice, así
que D4 no se da por entregada sin D6.

**Cómo se escribe la parte de `app`.** La tabla va en una clase propia, `NewVault` (`app`, `services`), no dentro de `AppAccess`:

```kotlin
/** Leaves a vault that the key about to be kept can open, or says why not. It never keeps the key. */
internal class NewVault(private val place: VaultPlace, private val date: VaultDate) {
    /** @param fingerprint of the key that comes. Null: one that is made now. */
    suspend fun before(fingerprint: String?): Outcome<Unit>
}
```

- `AppAccess.create`, `begin` y `beginWithFinger` llaman a `before` y solo siguen con `Done`. Si `begin` se para, borra la contraseña, como hoy en cada salida.
- `AppAccess` recuerda la huella de la clave que espera, elegida o recibida, junto a ella, y la olvida a la vez. Si la clave cambió mientras `before` trabajaba (`dropped`), no se guarda nada.
- Una contraseña equivocada después de crear la bóveda deja `Present(0, {})`, y el segundo intento sigue desde ahí.
- `AppServices` crea **un** `SqliteVaultPlace` antes que la conexión y le pasa `{ place.open() }` como `openStore`.

**Orden para borrar lo viejo**, compilando en cada paso. D4 no está hecha hasta el tercero:

1. El escritor de datos: lo de arriba.
2. El de conexión: hace que, si la bóveda no se puede abrir, Sync quede en pausa y la sesión siga (hoy la termina, y con «Falta la bóveda» ese equipo no podría conectarse); y quita los cuatro valores por defecto `AndroidVaultStore::open` de `kp-connection` (`VaultSync`, `Controller` y dos en `Connection`). Mientras quede uno, Sync puede crear una bóveda vacía.
3. El de datos: borra `AndroidVaultStore.open(context)` y la rama que crea de `openIn`, con su parámetro. Los tests viejos que lo usen dejarán de compilar: se apunta y no se tocan.

## Se acepta con

Los tests de contrato sobre la real (Robolectric, con el SQLite de verdad, como ahora) y una falsa en `testFixtures`.

- Cada fila, con el archivo igual byte a byte después de `look`, menos el caso del diario, que tiene que conservar lo guardado antes.
- El corte entre `application_id` y `user_version`: `Absent`, y `create` funciona. Una bóveda grande cuya primera página dice que no hay tablas:
  `Damaged`, y `create` no la toca.
- Un diario viejo de `vault.db` impide crear, también con 0 bytes. Un corte del prototipo justo en su primera escritura cae aquí y queda `Damaged`: se
  acepta, porque no se distingue a simple vista de un daño, y D7 deja apartarlo. `vault.new-journal` de un corte no. Carpeta vacía con permisos abiertos: se crea y quedan cerrados.
- `create` dos veces, a la vez y sobre cada estado que no es `Absent`: no toca nada. Sin poder escribir: `false`, y después funciona.
- `look` con la bóveda abierta y otro hilo escribiendo: `Present`. `open` sin bóveda: falla y no deja ningún archivo.
- `keys` y `objects` con una bóveda de dos claves, y con una que solo tiene un elemento borrado: `keys` lleva la huella de su marca.
- Cada casilla de la tabla de `AppAccess`, con el corte entre la bóveda y la clave. Con `forgetVault` que responde `false`: ni bóveda ni clave. Y con la bóveda abierta, añadir una segunda clave que no la abre: se
  guarda, y la bóveda sigue abriéndose con la primera.

Los tests que ya hay de `AndroidVaultStore` siguen pasando, sin aflojar ninguno. Lo que Robolectric no demuestra (permisos reales) queda dicho.
