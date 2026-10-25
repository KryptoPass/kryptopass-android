# Provisionamiento de la clave desde Desktop

Prioridad confirmada por el usuario el 2026-10-21: la preparación habitual de
Android será recibir la identidad OpenPGP seleccionada desde un Desktop ya
emparejado. Importar una copia protegida desde archivo es una alternativa con
pantalla dedicada (`Page.KEY_IMPORT`), no un requisito previo al pairing.

Actualización 2026-10-24: el envío de la identidad real está habilitado en las
builds debug a petición del usuario; ver [vault-sync-real-v1.md](vault-sync-real-v1.md).
El texto siguiente describe el estado anterior.

Estado de producción: **pendiente**, no habilitado para claves reales. El
laboratorio DEBUG integra ahora la extensión SyntheticKey sobre la sesión Noise
existente, con aprobación en ambos extremos y almacén biométrico aislado. Su
contrato/API está en [synthetic-key-transfer-api-v1.md](synthetic-key-transfer-api-v1.md).
Los mensajes genéricos KeyTransfer siguen reservados; el éxito de pruebas
sintéticas no concede permiso para exportar la identidad real del usuario.

## Pendiente: transferencia bidireccional (requisito del usuario, 2026-10-24)

El usuario establece que la transferencia de la identidad OpenPGP debe ser
**bidireccional**: Desktop → teléfono (implementado en debug) y también
teléfono → Desktop. Debió diseñarse así desde el inicio. Se implementará
después de validar Sync de la bóveda real; hasta entonces solo queda anotado.

Qué falta, reutilizando el protocolo existente (oferta, decisión, chunks,
recibo con desafío) en sentido contrario y con las mismas reglas de abajo:

- Android: elegir la identidad guardada, mostrar destinatario y fingerprint,
  confirmar localmente con biometría y exportar el bloque protegido por su
  contraseña OpenPGP, sin descifrarlo ni crear temporales.
- Desktop: recibir la oferta, mostrar emisor y fingerprint, aceptar o rechazar,
  importar en GnuPG en modo create-only (nunca pisar una clave existente),
  comprobar el desafío y devolver el recibo.
- Protocolo: negociar la capacidad en ambos sentidos y fijar quién es emisor
  en cada `transfer_id`; un extremo no puede ser emisor y receptor a la vez.
- Autorización: la habilitación actual cubre solo Desktop → teléfono. El
  sentido teléfono → Desktop necesita la autorización explícita del usuario al
  empezar su implementación, y queda sujeto a la revisión de seguridad.

Decisión vigente sobre biometría al recibir en Android: se mantienen dos
huellas (guardar y releer para comprobar el desafío con la copia guardada).
La clave del almacén exige autenticación por operación.

## Flujo esperado

1. Completar pairing y comparación SAS, o reconectar comprobando exactamente
   las identidades autorizadas. Si falta trust, primero se vincula.
2. En Desktop, seleccionar el teléfono conectado y la identidad OpenPGP
   concreta. Mostrar destinatario, fingerprint completo y alcance del envío.
3. Solicitar autorización local de esa exportación con bóveda desbloqueada.
   Una confirmación anterior, la mera conexión o el QR no sirven de permiso.
4. Enviar una oferta autenticada y acotada sin material secreto. Android
   muestra quién ofrece la clave y su fingerprint, y pide aceptar o rechazar.
5. Solo tras la aceptación autenticada del teléfono, exportar mediante
   GnuPG el material protegido de esa única identidad y transmitirlo
   fragmentado **dentro del canal Noise existente**. Nada pasa por señalización.
6. Android comprueba tamaño, digest, formato, fingerprint, protección del
   bloque y capacidad de descifrado. Pide la contraseña OpenPGP localmente y
   biometría para guardarlo con el mismo almacén sellado de la importación.
7. Confirmar importación al Desktop únicamente tras persistencia correcta y
   prueba de descifrado de un desafío no sensible. Una descarga completa
   no se muestra como identidad importada si el usuario cancela la protección.

## Gestión de claves en el teléfono (2026-10-25)

La lista de claves muestra una tarjeta por identidad (Principal, Bloqueada o
Desbloqueada), «Desbloquear» con la contraseña propia de esa clave y un menú
con «Enviar a Desktop» (cualquier clave), «Quitar de este teléfono» (solo local,
no revoca ni toca Desktop) y «Avanzado» (edición y revocación OpenPGP, solo la
principal). Detalle en [openpgp-local-vault-v1.md](openpgp-local-vault-v1.md).

## Reglas que debe cumplir el siguiente hito

- Operación independiente de Sync: nunca transmitir automáticamente claves
  junto con credenciales ni al reconectar.
- Autorización de un solo uso vinculada a la sesión Noise/generación, los
  dos DeviceId, el transfer_id aleatorio y el fingerprint. Un cambio de sesión,
  desconexión, bloqueo, revocación o timeout la invalida; no se reanuda sola.
- Aceptación explícita previa a chunks y confirmación final distinta de esa
  aceptación. El esquema reservado necesita formalizar ambos mensajes y
  negociar la capacidad antes de habilitar el intercambio con otras versiones.
- Un único destinatario y transferencia activa, límites de memoria/tiempo,
  fragmentos ordenados y digest completo. El digest verifica integridad del
  objeto; la autenticación corresponde a Noise y al trust local.
- Sin claves, contraseñas, payloads Protobuf ni SDP en logs o reportes; sin
  temporales persistentes de exportación. El secreto nunca atraviesa QML/Compose.
- Importación create-only: una clave con otro fingerprint se **añade** como
  identidad adicional (hasta 8; ver
  [openpgp-local-vault-v1.md](openpgp-local-vault-v1.md)); el mismo
  fingerprint, el límite o un almacenamiento incoherente producen error; nunca
  reemplazo silencioso de una identidad guardada. La UI debe explicar la recuperación
  sin reiniciar trust ni borrar la bóveda existente.
- Pruebas con claves sintéticas y el mismo código de producto, incluyendo
  ausencia de aprobaciones, rechazo, repetición, sesión sustituida, cortes,
  expiración, fingerprint incorrecto, corrupción y fallo de persistencia.

Antes de habilitar claves privadas reales se mantiene la revisión de seguridad
independiente exigida por AGENTS.md y el plan. La autorización interactiva en
ambas apps sigue siendo necesaria incluso después de esa revisión. Esta
documentación no sustituye esa revisión ni convierte el laboratorio en una
transferencia de producción.
