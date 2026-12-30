# Sync Kotlin v1 — contrato de implementación

Estado: núcleo, adaptador SQLite y binding opt-in de bóveda implementados. El
formato normativo sigue en `sync-model.md`. No se activa Sync automáticamente
ni se cambia por defecto la sesión de red existente.

La extensión opcional `SyncSession` y su binding al propietario debug de la
sesión están documentados en [sync-session-v1.md](sync-session-v1.md). Las
sesiones normales anuncian Sync desactivado hasta que un llamador configure
una bóveda existente para un peer autorizado; no hay migración automática.

`sync-core` es Kotlin/JVM 11, sin Android ni Rust. Paquete `org.kryptopass.sync`.
Se usan `okio.ByteString` inmutables para IDs, hashes, claves y ciphertext;
las listas recibidas se copian y exponen inmutables. Los errores solo contienen
un código fijo, sin payload ni excepciones de proveedores como causas.

## Rondas continuas

La extensión [sync-rounds-v1.md](sync-rounds-v1.md) negocia por separado
`SessionHello.sync_rounds_version=1`. Antes de `start`, el owner puede llamar
`enableContinuousRounds()` sólo tras validar ambos Hello; `requestRound()`
agrupa una petición sobre esa sesión. `tick()` detecta cambios del ledger y
reinicia únicamente estado de ronda después de COMPLETE. El default anterior
sigue siendo una ronda. El controller expone
`supportsContinuousSyncRounds(deviceId)` y `requestSyncRound(deviceId)`;
el primer método describe la sesión actual, no una promesa de conectividad.

## Modelo y codec

```kotlin
enum class Operation { WRITE, DELETE }
class SyncPublicIdentity(deviceId: ByteString, signingPublicKey: ByteString,
                         staticPublicKey: ByteString)
interface SyncIdentity {
    val publicIdentity: SyncPublicIdentity
    fun sign(message: ByteArray): ByteArray
}
fun interface TrustSource { fun lookup(deviceId: ByteString): SyncPublicIdentity? }
class Revision(vaultId: ByteString, recordId: ByteString, revisionId: ByteString,
               parentRevisionIds: List<ByteString>, authorDeviceId: ByteString,
               operation: Operation, ciphertext: ByteString,
               contentHash: ByteString, signature: ByteString) {
    fun canonicalBytes(): ByteArray
    fun objectHash(): ByteString
    fun verify(author: SyncPublicIdentity)
    companion object {
        fun sign(vaultId: ByteString, recordId: ByteString, revisionId: ByteString,
                 parents: List<ByteString>, operation: Operation,
                 ciphertext: ByteString, identity: SyncIdentity): Revision
    }
}
object RevisionCodec {
    fun encodeBatch(vaultId: ByteString, revisions: List<Revision>): ByteArray
    fun decodeBatch(bytes: ByteArray): RevisionBatch
}
class RevisionBatch(val vaultId: ByteString, val revisions: List<Revision>)
fun freshId(): ByteString // UUIDv4 aleatorio
```

`SyncError`/`SyncException` expresan errores fijos de validación, confianza,
conflicto de cabezas, límites, parsing y almacenamiento. `Revision` y sus tipos
de identidad tienen `toString` redactado. Firmar verifica la firma devuelta por
el signer contra su clave pública; el core no guarda ni genera claves privadas.

## Ledger y persistencia

```kotlin
class RevisionHead(val recordId: ByteString, val revisionId: ByteString,
                   val revisionHash: ByteString)
class RevisionMetadata(val recordId: ByteString, val revisionId: ByteString,
                       val revisionHash: ByteString,
                       val parentRevisionIds: List<ByteString>,
                       val ciphertextLength: Int)
interface LedgerTransaction {
    fun index(): List<RevisionMetadata>
    fun get(revisionId: ByteString): Revision?
    fun insert(revision: Revision)
}
interface LedgerStore : AutoCloseable {
    val vaultId: ByteString
    fun <T> transaction(block: (LedgerTransaction) -> T): T
}
class SyncLedger(store: LedgerStore, trust: TrustSource) {
    val vaultId: ByteString
    fun manifest(): List<RevisionHead>
    fun heads(recordId: ByteString): List<RevisionHead>
    fun get(revisionId: ByteString): Revision?
    fun revisionCount(): Int
    fun insertBatch(revisions: List<Revision>): InsertOutcome
    fun appendLocal(identity: SyncIdentity, recordId: ByteString,
                    expectedHeads: List<ByteString>, operation: Operation,
                    ciphertext: ByteString): Revision
}
fun reconcile(source: SyncLedger, destination: SyncLedger): ReconcileOutcome
```

Construir `SyncLedger` valida el historial existente contra la confianza
proporcionada. `MemoryLedgerStore` permite pruebas de dos nodos sin Android.
El adaptador Android usa SQLite de plataforma en una base separada bajo
`noBackupFilesDir/kryptopass-sync-ledgers-v1/`; distingue creación de apertura
y no migra la bóveda actual. La carpeta propia tiene modo 0700 y las bases 0600;
no cambia los permisos del directorio base del framework. Requiere API28+ y
ejecución fuera del hilo principal; falla de forma explícita si no se cumple.
Las transacciones revertidas no dejan objetos ni ACK; los contadores de recibo
de `reconcile` se actualizan después del commit, sin inventar un peer remoto.
El almacenamiento fragmenta objetos en filas pequeñas para respetar
`CursorWindow`, incluso con ciphertext de 2 MiB.

Las firmas, límites y reglas de DAG son idénticos a Rust. No hay aceptación
transitiva de autores ni alta automática de confianza. Todo I/O SQLite se
ejecuta fuera del hilo UI. Un handle de transacción solo vale durante el callback
y en su hilo; las transacciones anidadas se rechazan.

## Adaptadores de la app

`AndroidSyncLedgerStore.create(context, namespace, vaultId)` crea una base nueva;
`openExisting(context, namespace, vaultId)` abre exclusivamente una existente.
`namespace` admite de 1 a 48 caracteres `[A-Za-z0-9_-]`. No reintentar una
apertura corrupta mediante creación, reset o regeneración de identidad.
La capa de almacenamiento valida esquema/vault/integridad; construir
`SyncLedger(store, trust)` verifica además todas las firmas y el grafo.

En debug, `PairingSyncIdentity(LabIdentity)` toma prestada una identidad ya
cargada y `PairingSyncTrustSource(localPublicIdentity, TrustRepository)` reutiliza
la confianza persistente. Comprueba que el repositorio pertenece al mismo
dispositivo local. No exporta seeds ni crea identidades. El llamador conserva
la responsabilidad de cerrar la identidad y el store en su ciclo de vida.

La bóveda Android usa ahora estas primitivas mediante el binding opt-in de
`SyncedVaultRepository`; el caller debe configurarlo antes del unlock y conserva
la autoridad de seleccionar el ledger local. El binding al owner de sesión y
la negociación de Sync siguen desactivados por defecto. No hay todavía UI de
producción ni rondas de fondo; el contrato de la bóveda vive en
[vault-sync-adapter-v1.md](vault-sync-adapter-v1.md).
