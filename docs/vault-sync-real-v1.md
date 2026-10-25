# Sync de la bóveda real Desktop ↔ Android

Estado: implementado en las builds debug (2026-10-24). Revisión de seguridad
independiente solicitada.

## Clave

Desktop → Dispositivos → teléfono → **Enviar mi clave al teléfono**. Desktop
muestra el fingerprint de la clave principal de la bóveda y pide confirmación;
GnuPG pide su contraseña para exportarla. El teléfono muestra el mismo
fingerprint y pide aceptar; después pide la contraseña de la clave y biometría,
la guarda en el almacén normal (`OpenPgpKeyStoreProfile.NORMAL`, create-only) y
devuelve el recibo con el desafío descifrado. Una clave sin contraseña se
rechaza. Si el teléfono ya tiene una clave, la oferta se rechaza sin recibir
ningún byte secreto.

Protocolo: `SyntheticKeyOffer.key_purpose` (0 fixture sintética, 1 identidad de
la bóveda) y `SessionHello.synthetic_key_transfer_version = 2`. El propósito 1
requiere versión 2 negociada por ambos.

## Sync

- Vault ID: en vínculos nuevos es opaco y lo elige Desktop (16 bytes aleatorios); el
  teléfono lo adopta del primer SyncHello de ese Desktop y no depende de ninguna clave.
  Solo los vínculos **legacy** derivan el id (primeros 16 bytes de SHA-256(
  "org.kryptopass.vault-id.v1\0" || fingerprint de la clave principal)) y siguen igual.
- Desktop: **Sincronizar bóveda** por teléfono guarda la selección en
  `sync-vaults-v1/` (sustituye solo la de la prueba sintética). Con la bóveda
  desbloqueada, `vault_sync/mirror.rs` intercambia cada 5 s los cambios entre la
  bóveda SQLite y el ledger. Solo participan los elementos cifrados exactamente
  a la clave principal; Desktop manda en el árbol de carpetas (el teléfono solo
  ve la ruta), los enlaces quedan en Desktop y los iconos viajan (ver abajo). Si ambos
  lados editan, gana Desktop y la versión del teléfono queda como copia
  «(copia del teléfono)». El descifrado nunca abre pinentry.
- Android: Dispositivos → Desktop → **Sincronizar mi bóveda** (con la bóveda
  desbloqueada). Con un vínculo legacy las credenciales locales se migran al ledger
  vacío antes de conectar. En uno nuevo la app muestra «Esperando a Desktop…» hasta
  recibir el SyncHello de Desktop; entonces crea el ledger `vault-<id>` y migra lo local.
  El estado (legacy v1 / pendiente / adoptado v2) persiste por Desktop (`noBackupFilesDir/
  kryptopass-vault-sync-v1/`) y se borra al olvidar el dispositivo o resetear. Sin
  claves privadas: «En pausa: este teléfono no tiene claves», sin tocar vínculo ni ledger.
- Puerta de desbloqueo: `UnlockGate.requestUnlock(razón, continuación)` (`ui/UnlockGate.kt`,
  alojada por `UnlockGateHost` en `KryptoPassApp` y disponible con `LocalUnlockGate`). Con la bóveda
  abierta ejecuta la continuación al instante; si está bloqueada muestra el diálogo de desbloqueo
  existente (misma contraseña, biometría y error en línea) y ejecuta la continuación una sola vez al
  abrirse. Cancelar o salir de la app la descarta; con un diálogo abierto, una segunda llamada se ignora.
  Hoy la usa «Activar sincronización» en Dispositivos → Desktop.
- Estados mientras Sync está pendiente: sin conexión («Sin conexión con Desktop», se reintenta sola);
  conectado con Desktop sin Sync (versión remota 0: «Desktop todavía no activó la sincronización…», sin
  spinner); conectado con Sync en Desktop y sin SyncHello aún («Esperando la respuesta de Desktop…»). El
  botón **Reintentar** termina la sesión como SUPERSEDED para renegociar (antirrebote de 2 s). Si pasan
  ~20 s pendiente con Desktop en versión 1 sin SyncHello, renegocia sola una vez por Desktop.
- Razón de un registro cerrado: se leen los key IDs de destinatario del mensaje OpenPGP (paquetes
  PKESK, dato público) y se comparan con los IDs de las claves guardadas. Destinatario = clave guardada
  bloqueada → «Bloqueada: desbloquea la clave de …»; destinatarios desconocidos y alguna clave bloqueada →
  «Puede que necesite desbloquear una clave»; solo claves ajenas → «Cifrado con una clave que este teléfono
  no tiene». Un `WRONG_RECIPIENT` siempre significa «probar la siguiente clave».
- La vista Sync lista las claves (Desbloqueada/Bloqueada, Desbloquear) con un resumen de elementos
  abiertos/bloqueados/ajenos, y ofrece **Resincronizar** (confirmación y puerta de desbloqueo): marca el
  vínculo como pendiente, conserva el ledger anterior y reconecta.
- Orden recomendado: activar en Desktop y luego en el teléfono. Si se hace al
  revés, **Reconectar sync** en el teléfono renegocia la sesión.

## Iconos

Diseño completo en `entry-icons-sync-design.md` (fases 1–4 implementadas).

- El objeto `vault-object.v1` lleva un campo opcional `icon` tras `folder`:
  `{"kind":"theme","name":…}` o `{"kind":"image","sha256":…,"mediaType":"image/png"}`.
  Sin campo, el icono es automático y cada lado lo deriva de la URL (Desktop
  con favicon; Android sin red: icono del tipo, o servidor para una IP).
  `favicon` está reservado y se lee como automático. Un icono desconocido deja
  la entrada en solo lectura en Android y Desktop conserva el suyo.
- La imagen viaja una sola vez como registro propio `org.kryptopass.vault-asset.v1`
  (PNG normalizado en base64), cifrado a la clave principal. Su `record_id` es
  SHA-256("org.kryptopass.vault-asset-id.v1\0" ‖ vault_id ‖ sha256)[..16] con
  versión UUID 8, así que ambos lados lo saltan como entrada sin descifrarlo.
  Se escribe antes que el objeto y no se repite si ya existe.
- Al recibir: hash, dimensiones y PNG estricto (CRC, solo `IHDR IDAT IEND sRGB
  gAMA pHYs`, `IDAT` contiguo, 8 bits RGB/RGBA, ≤256 px, ≤512 KiB). Nunca se
  recodifica. Android guarda las imágenes solo en memoria (LRU de 8 MiB).
- Presupuesto por ledger: 512 imágenes y 16 MiB de texto cifrado.

## Límites

Solo con ambas apps abiertas y conectadas (sin WorkManager). Android edita
login y nota; el resto de tipos llegan en solo lectura. Solo builds debug: el
stack P2P vive en `app/src/debug`.

## Desktop cambia su vínculo de Sync

Si Desktop vuelve a crear su vínculo (por ejemplo tras apagar y encender Sync
allí), anuncia otro `vault_id`. El teléfono ya no falla en silencio: Sync queda
suspendido en esa sesión, el estado dice «Desktop cambió su vínculo de Sync» y
un botón «Aceptar y sincronizar» deja el vínculo en espera de adopción, sin
tocar el ledger anterior, y adopta el identificador nuevo al reconectar. Nunca
se adopta sin esa pulsación. La oferta vive solo en memoria y reaparece con el
siguiente hello de Desktop.

Mientras una importación o un envío de claves está en curso no se reinicia la
sesión por un cambio en las claves guardadas; se hace al terminar. Una operación
de mantenimiento que quedara colgada se limpia sola pasados 30 s.
