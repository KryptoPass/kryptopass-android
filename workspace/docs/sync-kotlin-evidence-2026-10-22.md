# Fase 4 — núcleo Kotlin y SQLite — 2026-10-22

## Entrega

`sync-core` implementa en Kotlin/JVM el mismo modelo canónico que Rust:
revisiones Ed25519 inmutables, grafo causal, conflicto explícito, tombstones,
CAS de cabezas, lotes Protobuf acotados y reconciliación idempotente. No contiene
Compose, Android, runtime Rust ni una implementación nueva de criptografía.
Usa Bouncy Castle y el esquema Wire existente.

El adaptador Android persiste en
`noBackupFilesDir/kryptopass-sync-ledgers-v1/`, con carpeta 0700 y bases 0600.
Requiere API28+ e I/O fuera del hilo principal. Distingue crear de abrir; valida
owner, symlinks, header, esquema, vault ID, integridad y claves foráneas antes
de aceptar el store. La construcción de `SyncLedger` verifica además firmas y
parentescos. Falla preservando los archivos, sin reset ni recreación automática.
Divide ciphertext en filas de 48 KiB para evitar el límite de `CursorWindow`.

Los adaptadores debug toman prestados `LabIdentity` y `TrustRepository` ya
cargados. Comprueban el vínculo del perfil local, no exportan seeds ni conceden
confianza al recibir revisiones. No se conectaron todavía al flujo de bóveda.
La [API efectiva](sync-kotlin-api-v1.md) documenta ciclo de vida y threading.

## Comprobaciones

- `just test-sync`: **21 tests del núcleo aprobados**. Los tres casos de Rust
  son opt-in en esta tarea; no se presentan como ejecutados por la suite normal.
  Incluye vectores independientes, orden de bytes sin signo, inmutabilidad,
  tampering, modelos de conflicto/borrado, lotes atómicos, CAS y reintento tras
  un lote ya confirmado. Dos bucles deterministas prueban 128 entradas de hasta
  4 KiB y 128 mutaciones de un lote válido sin ocultar errores inesperados.
- `just verify-sync-interop`: **3/3 tests directos, sin omitidos**. Rust exporta
  un write de 128 KiB y su tombstone, Kotlin los verifica y almacena. Kotlin
  firma su propio grafo y Rust lo acepta en SQLite. Firmas y claves sustituidas
  se rechazan. Se usa un puente stdin/stdout con identidad sintética fija,
  nunca un endpoint público ni confianza derivada de claves recibidas.
- `just verify-sync`: **BUILD SUCCESSFUL**. Comprueba módulos JVM, lint, APK
  debug/instrumentación y compilación Kotlin release. Resultado JVM normal:
  core-protocol 22, pairing-lab 15, openpgp-core 6, app 37 y sync-core 21
  aprobados (**101 aprobados**, cero fallos; los tres opt-in se ejecutaron aparte).
- `just test-sync-storage emulator-5580`: **7/7 tests, 1,8 s**, en Android API36.
  Cubre crear/reabrir, apertura ausente, vault incorrecto/corrupción/symlinks sin
  reparación, rollback, dos handles concurrentes con un solo CAS ganador,
  transacciones anidadas/escapadas/otro hilo, ciphertext de 2 MiB y rechazo de
  firmas/autores inválidos. Los casos usan namespaces UUID y limpieza acotada.
- Desktop: el nuevo puente `sync_interop` compila; formato de `kp-sync` y
  Clippy all-targets con `-D warnings` pasan. El core Rust no cambió su formato.

El emulador se inició con `-read-only -no-snapshot-load -no-snapshot-save` y se
cerró al terminar. No se instaló en el teléfono ni se borraron datos normales.
No se acredita hardware Keystore/biometría por estas pruebas de SQLite.

## Correcciones verificadas

El ensayo en Android detectó restricciones de ruta/permisos que no aparecen en
JVM: el directorio base del framework puede ser 0771 y tener un alias de sistema.
Se normaliza únicamente esa raíz confiable y se crea una subcarpeta privada;
no se cambian sus permisos. Se conserva el rechazo de symlinks y UID incorrecto.
La apertura usa `NO_LOCALIZED_COLLATORS` para impedir creación implícita de
`android_metadata` y valida el límite de páginas por conexión después de abrir.

Se corrigió también una carrera en la prueba antigua de rechazo local: esperaba
que el responder leyera una confirmación después de que su send ya pudiera
fallar por cierre. Una barrera explícita deja al peer listo antes del rechazo;
se conservan todas las aserciones. El caso focalizado y la clase adversarial
completa pasaron tres ejecuciones seguidas. No cambió el pairing de producto.

## Pendientes

Negociación de bóveda/capacidad/autores, dispatcher de mensajes Sync dentro de
Noise, progreso persistente por peer y adaptación transaccional de las bóvedas
GnuPG/PGPainless siguen pendientes. Las credenciales reales aún no se sincronizan.
Los bytes de estos tests son sintéticos opacos; no validan el recorrido completo
OpenPGP + Sync + WebRTC. Tampoco se añadió WorkManager, UI ni transferencia de
claves privadas. No se midieron 10000 revisiones, capacidad de 64 MiB en Kotlin,
rendimiento de producción o recuperación de Sync en segundo plano.

La revisión independiente continúa pausada. Los pasos restantes están en
[sync-kotlin-next-step.md](sync-kotlin-next-step.md).
