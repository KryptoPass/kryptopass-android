# Siguiente paso: integración de Sync en Android

El núcleo Rust aislado de fase 4 ya define el contrato de
[revisiones v1](sync-model.md). Android conserva lógica Kotlin: se comparten
Protobuf y vectores, no el runtime Rust. `sync-core`, el ledger y el adaptador
SQLite ya están implementados; su API efectiva vive en
[sync-kotlin-api-v1.md](sync-kotlin-api-v1.md). También está implementado el
adaptador entre la bóveda Android y el ledger, documentado en
[vault-sync-adapter-v1.md](vault-sync-adapter-v1.md). El recorrido DEBUG
Desktop ↔ emulador ya fue comprobado con edición offline y borrado persistente;
ver [evidencia](vault-sync-evidence-2026-10-22.md). Sync de credenciales reales
no está habilitado para producción.

## Material preparado

- `core-protocol/src/main/proto/protocol.proto`: `SyncRevision`,
  `SyncRevisionBatch` y `SyncOperation`, iguales a Desktop.
- `fixtures/sync/sync_revision_v1.json`: claves sintéticas, IDs, bytes canónicos,
  firma Ed25519, hash de contenido y hash de objeto calculados independientemente.
- `fixtures/sync/sync_revision_unsigned_parent_order_v1.json`: vector adicional
  para ordenar padres que contienen bytes con el bit alto activo.
- `just check-protocol`: generación Kotlin, comprobación de hash y tests actuales
  del protocolo. `just test-sync` ejecuta los vectores y las pruebas del nuevo
  núcleo; `just verify-sync-interop` exige además tres pruebas directas con Rust.

## Orden de integración

1. **Implementado:** tipos inmutables y codec acotado antes de añadir pantallas.
   Copiar entradas `ByteArray` mutables y ordenar padres como bytes sin signo.
   Reproducir los vectores exactamente, incluidos enteros big-endian y dominios.
   Reutilizar el proveedor Ed25519 existente mediante una interfaz; no llevar
   claves de identidad a modelos de UI ni duplicar su almacenamiento.
2. **Implementado:** ledger causal con transacciones SQLite y CAS de cabezas. Conservar
   borrados, todas las ramas y los mismos límites. Validar autores explícitamente
   autorizados; el historial recibido no concede confianza a otros dispositivos.
3. **Implementado como extensión opt-in:** `SyncSession` negocia el vault y la
   huella OpenPGP, congela manifiestos, pide ancestros y transfiere lotes con
   fragmentos, commit y ACK tras escritura. El owner debug comparte Noise y
   secuencia; admite un binding local explícito por peer, desactivado por defecto.
   Ver [sync-session-v1.md](sync-session-v1.md). Falta configurar ese binding
   desde una configuración persistente de producto y persistir recibos por peer.
   Las rondas continuas ya están disponibles mediante
   [una capacidad bilateral](sync-rounds-v1.md).
4. **Implementado en Android:** `SyncedVaultRepository` proyecta el wrapper
   cifrado compartido desde cada head, guarda mediante `appendLocal` con CAS
   exacto y conserva ramas/tombstones sin elegir ganador. La migración desde la
   bóveda SQLite requiere invocación explícita, hasta 32 filas/8 MiB y una
   comprobación de destino vacío dentro de la transacción de lote. La SQLite
   fuente queda intacta. Ver [vault-sync-adapter-v1.md](vault-sync-adapter-v1.md).
5. **Comprobado con datos sintéticos:** recorrido DEBUG Desktop ↔ emulador con
   una clave fixture compartida, activación explícita y botón manual
   «Sincronizar» y rondas continuas negociadas sobre la misma sesión Noise.
   Pasaron intercambio en ambas
   direcciones, edición/lectura offline con Desktop apagado, reinicio de Android,
   borrado persistente y repetición sin duplicados. La selección durable del
   vault/backend habitual, UI de producción, recibos por peer y WorkManager
   siguen pendientes. Las rondas automáticas necesitan el proceso activo.

La transferencia de claves privadas sigue siendo independiente, con aprobación
local por operación. El camino de prueba no importa claves privadas reales ni
debilita Keystore. La revisión de seguridad independiente continúa pendiente.
