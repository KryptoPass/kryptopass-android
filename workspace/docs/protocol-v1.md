# Contrato Kotlin del protocolo P2P v1

El esquema normativo es
[`protocol.proto`](../migrating/modules/core-protocol/src/main/proto/protocol.proto), paquete
`org.kryptopass.protocol.v1`. Wire genera modelos Kotlin. El esquema coincide
byte a byte con Desktop; `:core-protocol:verifyProtocolSchema` comprueba su hash
registrado. Protobuf transporta datos; sus bytes no son una representación
canónica para firmas.

La fase 4 añade `SyncRevision` y `SyncRevisionBatch` al esquema compartido.
El contrato de firmas y grafo vive en [sync-model.md](sync-model.md).
Se transportarán como contenido reensamblado de `SyncChunk`; no cambian los
números del sobre. Generar estas clases no activa sincronización en Android.
El motor SQLite se valida primero en Rust y luego se implementará en Kotlin,
sin incorporar el runtime Rust a la aplicación.

## Frames y validación

Cada frame contiene un `Envelope` completo, sin prefijo adicional de longitud.
El transporte futuro debe conservar sus límites y el orden global por dirección,
incluidos los dos canales lógicos.

| Campo | Regla |
|---|---|
| `protocol_version` | Exactamente 1 |
| `session_id` | 16 bytes, no todos cero, igual a la sesión configurada |
| `message_id` | uint64 no cero; empieza en 1 y aumenta exactamente uno por dirección |
| `message_type` | Enum definido, no cero; `PairingInvite` está prohibido dentro de sesión |
| `payload` | Protobuf del tipo declarado, con validación de campos y límites |

`SessionCodec` mantiene contadores de envío y recepción independientes. Rechaza
repeticiones, saltos, sesión/versión incorrectas y mensajes malformados. Un error
de validación no consume el contador de recepción. `encode` sí consume el de
envío al devolver bytes: ante un envío fallido deben reintentarse esos mismos
bytes. Si se desconoce si el transporte los aceptó, se abandona esa sesión.
Los contadores no continúan tras reconectar. Los `Long` de Wire conservan los
bits de uint64; la comparación de secuencia es unsigned.

`decode(frame, channel)` verifica el canal recibido. La variante sin canal solo
valida el frame; no demuestra por qué transporte llegó. `SyncChunk` y
`KeyTransferChunk` usan DATA; los demás mensajes de sesión, CONTROL. El codec
no autentica, descifra ni verifica firmas.

| Recurso | Máximo |
|---|---|
| Frame | 65.536 bytes |
| Payload | 65.472 bytes |
| Invitación fuera de banda | 512 bytes |
| Datos por fragmento | 48 KiB |
| Transferencia declarada | 8 MiB / 256 fragmentos |
| Manifest / request / conflicto | 1.024 / 256 / 16 entradas |

El preflight acota listas y fragmentos antes de construir modelos. Los campos
desconocidos siguen las reglas Protobuf; los enums desconocidos se rechazan.
La futura capa de ensamblado deberá comprobar hash, tamaño final, metadatos,
presupuesto global, duplicados, cancelación y expiración. Esta entrega valida
fragmentos individuales; todavía no ensambla transferencias.

Las familias pairing, sync, key transfer y control de sesión están definidas en el esquema.
`PairingInvitation` valida, redacta y serializa la invitación fuera de banda.
Su token de 32 bytes es una credencial: los bytes QR y los modelos Wire no se
registran. Validar su fecha uint64 no comprueba expiración ni consumo único;
esas políticas pertenecen al futuro motor de pairing.

## Bytes canónicos compartidos

Todos los dominios siguientes son ASCII y terminan en un byte NUL. Los enteros
son big endian de ancho fijo. `version` es u32 = 1; `mode` es u8 = 1 para
pairing, 2 para reconexión. El orden es siempre iniciador Noise (`I`) y
respondedor Noise (`R`), no orden lexicográfico de claves. El anfitrión de la
invitación es R.

```text
tokenHash = SHA256("org.kryptopass.invitation-token-hash.v1\0" || token32)
deviceId  = SHA256("org.kryptopass.device-id.v1\0" || signingPublic32)

prologue = "org.kryptopass.noise-prologue.v1\0"
        || version_u32 || mode_u8 || session16 || invite16 || token32 || expiry_u64

C = "org.kryptopass.pairing.context.v1\0"
 || version_u32 || mode_u8 || session16 || invite16 || tokenHash32 || expiry_u64
 || finalNoiseHash32 || staticI32 || staticR32 || signingI32 || signingR32

proof = "org.kryptopass.pairing.identity-proof.v1\0" || signerRole_u8 || C
```

Las claves estáticas son X25519; las de firma, Ed25519. `signerRole` es 0 para I
y 1 para R. En reconexión los campos invite, token/tokenHash y expiry son cero.
La suite es `Noise_XX_25519_AESGCM_SHA256`. Los mensajes XX transportan payload
vacío en m1, clave Ed25519 de R en m2 y de I en m3. Las pruebas de posesión
Ed25519 deben intercambiarse después del handshake por el canal Noise.

`CanonicalContext` conserva copias del contexto y del mismo hash final usado
en él; la API SAS solo recibe ese objeto. HKDF-SHA256 usa salt = hash final,
IKM = C, info = ASCII `org.kryptopass.pairing.sas-emoji.v1\0`, salida = 6 bytes.
Los primeros 42 bits, de mayor a menor peso, se dividen en siete índices de
6 bits para el catálogo oficial Matrix de 64 entradas. Se reutiliza únicamente
la representación visual, no el protocolo Matrix.

El fixture compartido produce índices `[33, 49, 42, 55, 57, 17, 47]`:
Glasses, Telephone, Book, Trophy, Guitar, Cactus, Key. Los vectores bajo
`core-protocol/src/test/resources/fixtures/` contienen claves deterministas
exclusivamente de prueba; nunca deben usarse en producción.

## Límite de implementación Android

`NoiseHandshakeOrder` verifica turnos 1 → 2 → 3; no ejecuta Noise. Torann se
evalúa solo en tests JVM contra Snow. `PairingBackends.default` permanece
UNAVAILABLE. No hay identidad de dispositivo persistida, trust store ni
transición TRUSTED en Android todavía.

Un motor operativo deberá completar Noise, verificar posesión y asociación de
identidades, exigir aprobación humana local y confirmación remota autenticada,
y persistir la confianza transaccionalmente antes de exponerla. Ni un protobuf
válido, ni `PairingComplete`, ni coincidencia SAS calculada aisladamente hacen
confiable a un dispositivo. Ver
[fronteras de seguridad](android-security-foundation.md) y
[progreso](android-security-progress.md).

## Sesión sostenida del laboratorio

El esquema agrega SessionHello (19), SessionPing (20), SessionPong (21) y
SessionClose (22), todos CONTROL. Hello contiene session_version=1, el
device_id autenticado y reconnect_port opcional (0ausente o1..65535); Ping/Pong usan un nonce uint64 no cero y Close un motivo
entre 1 y 5. La extensión se ejecuta tras persistir confianza, sin cambiar
Envelope v1, firmas, SAS, estado Noise o contadores del codec. Ambas apps
deben estar actualizadas. Los plazos, secuencias, límites y APIs públicas
están descritos en [device-session-v1.md](device-session-v1.md). La sesión
no despacha mensajes Sync ni KeyTransfer.

La recuperación LAN usa el puerto anunciado solo dentro de Noise y una nueva
sesión por intento; ver [connection-recovery-v1.md](connection-recovery-v1.md).
El alias de UI no forma parte del esquema ni del material de identidad.

## Extensión Sync negociada — 2026-10-22

`SessionHello.sync_version` (campo 5) vale 0 por defecto. Solo si ambos extremos
anuncian 1 se inicia una ronda Sync sobre la secuencia Noise existente.
`SyncHello.openpgp_fingerprint` (campo 4) debe coincidir exactamente con la huella
OpenPGP local configurada (20/32 bytes). El codec admite vacío para mensajes
legacy, pero el motor negociado lo rechaza. La red no elige la bóveda, crea
identidades ni autoriza autores. Ninguna bóveda de usuario se configura o migra
automáticamente. Ver [sync-session-v1.md](sync-session-v1.md) para estados,
fragmentación, commits, ACK y límites efectivos.

## Encrypted vault object integration

The signed Sync revision ciphertext can contain the versioned OpenPGP vault
object documented in [vault-sync-adapter-v1.md](vault-sync-adapter-v1.md).
Its JSON bytes are encrypted as a complete object; revision signatures still
cover the canonical binary revision representation, never reserialized JSON
or Protobuf. Normal vault migration remains opt-in and pending product wiring;
the [debug exercise](synthetic-vault-sync-v1.md) uses only public synthetic
key material and fixed synthetic values.

## Continuous Sync rounds

`SessionHello.sync_rounds_version` is optional uint32 field 6: absent/0 keeps
one round; 1 enables repeats only when both authenticated peers also agree
on Sync v1 and locally supplied bindings. Other values disable the extension.
Capability tags 4–6 reject duplicate fields, non-varint encodings and values
over uint32 before decoding. See [the round contract](sync-rounds-v1.md) for
fresh snapshots, scheduling, resource limits and single-session ownership.

## Claves de bóveda anunciadas (VaultKeys) — 2026-10-25

`MESSAGE_TYPE_VAULT_KEYS = 29` (CONTROL) lleva `VaultKeys.openpgp_fingerprints`
(campo 1, repetido): las huellas públicas (20 o 32 bytes crudos) de las claves
de las que el emisor posee la clave PRIVADA. El orden no tiene significado para
Sync (el teléfono pone primero la clave por defecto, sin más efecto). Máximo 8 entradas, sin duplicados
ni huellas todo ceros; cualquier violación es error de protocolo. Se negocia con
`SessionHello.vault_keys_version` (campo 7): 0 no soportado, 1 acepta (y puede
enviar) VaultKeys; valores mayores son inválidos. Un VaultKeys solo es legal si
su emisor anunció 1 en su SessionHello de esa sesión.

El `vault_id` es un identificador opaco: en los vínculos nuevos lo elige Desktop
(16 bytes aleatorios no cero) y no depende de ninguna clave. En esos vínculos Desktop
ya no compara `SyncHello.openpgp_fingerprint` (solo exige 20/32 bytes no cero) y el
teléfono anuncia ahí una clave que posee (su clave por defecto). Los vínculos
**legacy** (id derivado de la clave principal) no cambian: mismo id, mismo ledger y
comparación estricta del fingerprint. Adopción: al activar Sync para un Desktop sin
vínculo legacy, el teléfono queda pendiente («Esperando a Desktop…»), no envía su
SyncHello ni crea ledger; al recibir el SyncHello válido de ese Desktop autenticado
adopta su `vault_id` (lo persiste, crea o abre el ledger y responde con el suyo). Solo
se adopta en estado pendiente y el id queda fijo; un `vault_id` distinto después es
`INVALID_HELLO`. Apagar y volver a activar vuelve a pendiente (el ledger anterior se
conserva en disco sin usarse). Sin claves privadas el teléfono pausa Sync (no envía
SyncHello ni toca el ledger, anuncia `sync_version` 0 y un VaultKeys vacío) y se
renegocia solo al añadir una. El teléfono siempre anuncia 1. Si el Desktop también lo anuncia, envía exactamente
un VaultKeys tras el intercambio de SessionHello y antes de cualquier SyncHello,
con independencia de que Vault Sync esté activo (lista vacía si no guarda ninguna
clave). Si el conjunto cambia durante la sesión (p. ej. importa una clave recibida
del Desktop) envía un VaultKeys nuevo que sustituye al anterior; nunca más de uno
por cambio. Con un Desktop antiguo no envía nada. El teléfono valida pero ignora
los VaultKeys que recibe. El Desktop usa la lista para sincronizar solo los
registros cifrados para claves que ese teléfono realmente posee.
