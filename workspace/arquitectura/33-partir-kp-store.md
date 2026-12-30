# 33. D8: partir `kp-store`

Solo `kp-store`. `AndroidVaultStore.kt` tiene 904 líneas y siete motivos para cambiar: abrir el archivo, permisos, transacciones, y cuatro grupos de tablas. Resuelve los fallos 12 y 14 en este módulo.

**Hace**: dar a cada motivo su sitio, quitar las comprobaciones repetidas y el ciclo entre `VaultLayout`, `VaultInspection` y `AndroidVaultStore`.
**No hace**: cambiar el esquema, el SQL, el orden de lo que se escribe, ni nada que se vea fuera. `AndroidVaultStore`, `SqliteVaultPlace` y `VaultPlace` conservan nombre y firmas públicas: conexión y `kp-vault` no se tocan.
**Va después de** D14 y D7, que cambian estos mismos archivos.

## Quién hace qué

Todo es `internal`, menos lo que ya es público.

| Archivo | Lo único que sabe | Sale de |
| --- | --- | --- |
| `VaultFolder` | Los nombres, los tamaños y los permisos de la carpeta y sus archivos; crearlos privados y asegurarlos en el disco | constantes y `makePrivate…` de `AndroidVaultStore`, `stat` y permisos de `VaultInspection`, `sync` de `SqliteVaultPlace` |
| `VaultLayout` | Qué hace de un archivo una bóveda: marca, versión, tablas. Se queda con el tamaño de página | igual que hoy |
| `VaultConnection` | Abrir SQLite sin que borre un archivo dañado, configurarlo y traducir sus errores a `SyncException` | `openDatabase`, `configureWritableDatabase`, `guardedStorage` |
| `VaultInspection` | Decir qué hay (`VaultFile`) | igual, sin permisos propios |
| `Rows` | Consultas con bytes, filas y trozos de 48 KiB sobre una base abierta | `rows`, `bind`, `execute`, `readChunks`, `writeChunks`, `blob`, `kind` |
| `ObjectTables` | Versiones, borrados y blobs; las cabezas; `StoreView` | `load…`, `insertVersion`, `insertDeletion`, `insertBlob`, `purge`, `collectGarbage`, `headsOf`, `view`, `index` |
| `StatementTables` | Certificados y revocaciones. No conoce la copia de D14 | `statements`, `insertStatements` |
| `SetAsideTable` | Lo apartado, y su límite por equipo | `…SetAside…` |
| `RecoverableTable` | Lo que otro borró hace poco, y sus 30 días | `recoverable`, `keepRecoverable`, `oldestKept` |
| `SharedTable` | Qué se intercambió con cada equipo | `sharedRecords`, `allSharedRecords`, `markSharedRow` |
| `AndroidVaultStore` | El turno, las transacciones, los avisos de cambio, y en qué orden se llama a las tablas para cada operación | lo que queda, con `apply`, `reconsider` y `carryOut` |

**Las dependencias van en un sentido**: `AndroidVaultStore` → tablas → `Rows`; `SqliteVaultPlace` → `VaultInspection` → `VaultConnection`, `VaultLayout` y `VaultFolder`. `VaultLayout` no conoce a nadie del módulo; `VaultFolder` solo le pide el tamaño de página. El máximo del archivo es página × 65 536 y se calcula una vez, en `VaultFolder`; `VaultConnection` toma de ahí el límite de páginas.

## Reglas que no se pueden perder al mover

- **Las tablas no cogen el turno ni abren transacciones.** Solo las usa `AndroidVaultStore` dentro de su `read` o `write`, y reciben `Rows` por constructor. Ninguna es pública.
  Una excepción: `SqliteVaultPlace` usa `StatementTables` sobre una base que abre él, con su turno y sin nadie más, para leer las revocaciones y ponerlas en la bóveda nueva. La transacción es suya. Solo usa «leer» e «insertar una».
- `RevocationCopy` crea su archivo privado con `VaultFolder.makePrivateFile`; el permiso `0600` está escrito en un solo sitio.
- **Una operación, una transacción**, como hoy: `apply`, `reconsider`, `revokeDevice`, `join`, `appendLocal` y `removeLocal`. Los avisos salen después, fuera del cerrojo.
- La copia de las revocaciones se escribe antes de confirmar la transacción (D14). La llama quien lleva la operación, `AndroidVaultStore` o `SqliteVaultPlace`, donde lo hace hoy; `StatementTables` nunca, para que ni leer ni crear la escriban por su cuenta.
- `requireBackgroundThread` y «cerrado» se miran en `read` y `write`, en un solo sitio.
- El manejador de daños nunca es el de fábrica, que borra el archivo.
- `VaultException` sigue saliendo tal cual por `guardedStorage`.

## Una sola comprobación

Hoy los permisos, los tamaños, la cabecera y las tablas se miran dos veces: en `VaultInspection` y, al abrir, en `ensurePrivateDirectory`, `ensureDatabaseFilesSafe`, `validateHeader` y `checkSchema`. `SqliteVaultPlace.open()` ya mira antes, con el mismo turno,
y solo abre un `Present`. Queda **la de `VaultInspection`**, y abrir es solo `VaultConnection`.

Por eso, abrir sin mirar antes pasa a ser peligroso: `AndroidVaultStore` solo se construye en `SqliteVaultPlace.open()`, un comentario lo dice en el constructor, y se comprueba con `grep`.

Lo que hoy mira solo la segunda, y por qué no se pierde nada:

| Se quita | Por qué |
| --- | --- |
| La suma de tamaños (`LIMIT_EXCEEDED`) | No puede saltar: los límites de cada archivo ya suman como mucho ese total, y un `-wal` o `-shm` es `Damaged` |
| Que la ruta de la carpeta sea la canónica | `lstat` ya rechaza un enlace en su sitio, y la raíz la comprueba `canonicalRoot`, que pasa a `VaultFolder` |
| `restrictPrivateFiles` al abrir | Un archivo con permisos abiertos es `Damaged` antes de llegar aquí. SQLite crea el diario con los permisos de la base |

Al crear se sigue comprobando que lo escrito tiene nuestra cabecera y versión, antes de renombrar. El límite de páginas y `synchronous=FULL` se ponen al abrir, igual que hoy.

## En dos pasos

1. `VaultFolder`, `VaultConnection`, la comprobación única y el ciclo.
2. `Rows` y las tablas. Es mover, sin tocar el SQL.

Cada paso compila y lo mira el crítico antes del siguiente.

## Se acepta con

- Leerlo y compilar `:kp-store`, `:kp-vault`, `:kp-connection` y `:app`.
- Ninguna frase SQL cambia: las mismas antes y después, comparadas con `grep`. El esquema, tampoco.
- Ningún archivo del módulo pasa de unas 250 líneas, y ninguno importa hacia arriba.
- Se borran de `AndroidVaultStore` el `companion` entero y todo lo movido. Los tests que usen lo interno se apuntan en `40-casos-para-probar.md`; no se tocan.
