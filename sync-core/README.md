# sync-core

Motor Kotlin/JVM de revisiones inmutables, firmas Ed25519, codec Protobuf y
reconciliación causal. No depende de Android, Compose, Rust ni transportes.
Usa las identidades autorizadas suministradas por `TrustSource`, y un signer
prestado por `SyncIdentity`; no almacena claves privadas.

```bash
just test-sync
just verify-sync-interop
just verify-sync
```

La primera receta ejecuta las pruebas del módulo; las tres pruebas del puente
Rust son opt-in y la segunda receta las exige, compila el puente y las ejecuta.
La tercera comprueba la app completa: módulos JVM, lint, APK debug/test y Kotlin
release. SQLite se prueba con `just test-sync-storage <serial>` en un dispositivo
de pruebas, instalando en su lugar sin desinstalar ni limpiar datos.

`MemoryLedgerStore` sirve para dos nodos aislados. El adaptador Android
`AndroidSyncLedgerStore` persiste en una carpeta privada de `noBackupFilesDir`;
requiere API28+ e I/O fuera del hilo UI. `create` y `openExisting` son distintos.
Los objetos de 2 MiB se dividen en filas de 48 KiB, para respetar `CursorWindow`.

`SyncLedger` valida el historial al abrir. `appendLocal` exige todas las cabezas
esperadas dentro de la transacción. `insertBatch` rechaza el lote entero ante
una revisión inválida; repetir un objeto idéntico no lo duplica. `heads` conserva
conflictos y borrados; resolver requiere una nueva revisión explícita.

El contenido debe llegar ya cifrado, incluidos título, usuario y dominio. Los
bytes sintéticos de los tests no son OpenPGP real. Este módulo todavía no activa
Sync de las bóvedas, el intercambio sobre Noise ni tareas en segundo plano.

[Contrato](../docs/sync-model.md), [API](../docs/sync-kotlin-api-v1.md),
[pendientes de integración](../docs/sync-kotlin-next-step.md).
