# Trabajo en KryptoPass Android

La aplicación activa está en `app/` y utiliza Kotlin + Compose. `reference-qt/`
es una referencia histórica, no el destino del backend actual.

## Backend y seguridad

- El usuario pidió explícitamente backend 100% Kotlin, sin Rust ni JNI.
  Reutilizar el contrato de bytes y vectores del núcleo Desktop, no su runtime.
  Excepción autorizada el 2026-10-18: permite el SDK WebRTC estándar con C++/JNI
  como dependencia. La lógica de la app permanece en Kotlin y no incorpora Rust.
- Leer `docs/p2p-implementation-plan.md` y `docs/android-security-progress.md`
  antes de ampliar el backend. La petición posterior del usuario adelanta esta
  base Android respecto al orden del plan original, que se conserva intacto.
- Conservar los cambios previos de UI; no sustituirlos por versiones antiguas.
  El estado de demostración no puede presentarse como una bóveda protegida.
- Implementación y tests se asignan por separado. Los revisores solo leen
  salvo asignación explícita de un nuevo rol de implementación.
- Usar bibliotecas de protocolo y primitivas criptográficas estándar.
  No implementar manualmente Noise, AES-GCM, HKDF o Ed25519.
- Ninguna identidad puede volverse confiable por parsing, descubrimiento,
  una bandera de UI o una confirmación remota sin aprobación humana local.
- No regenerar material privado cuando faltan claves o hay corrupción.
  No almacenar secretos en texto plano como fallback ni incluirlos en logs.
- No habilitar transferencia de claves OpenPGP de producción sin revisión
  independiente y autorización local vinculada a la operación concreta.

## Verificación

Petición vigente para la integración Desktop/emulador: mantener detenidos los
agentes de tests y seguridad hasta que el usuario indique reactivarlos. Solo
implementación y comprobaciones básicas de compilación/apertura; no presentar
este laboratorio como validado. Ver `docs/desktop-emulator-pairing.md`.

Usar las recetas de `justfile`. Las pruebas nuevas cubren el backend, no
restauran la antigua automatización de pantallas. No declarar validado el
Keystore o la biometría de un dispositivo por pasar tests con un fake JVM.
Registrar en el progreso los comandos, resultados y limitaciones reales.
No crear commits, publicar ni instalar en teléfonos sin solicitud del usuario.

Petición del usuario (2026-10-18): preparar primitivas observables de dispositivos
y mantener la sesión autenticada, sin implementar UI nueva. Las futuras pantallas
se construirán aparte con sus frameworks. Ver `docs/device-session-v1.md`.

Petición posterior del usuario (2026-10-18): el agente implementa UI/UX de
dispositivos en Desktop; el usuario implementa Android. Los ajustes comunes
y contratos de UI se registran también en docs Android. Ver
`docs/desktop-devices-ui-contract.md`. Las pausas de tests/seguridad continúan.

Petición vigente posterior (2026-10-18): reparar la integración funcional de
dispositivos en ambas apps, lector QR, ingreso de códigos y eliminación/reset
explícitos del perfil de vinculación. El usuario autoriza pruebas de estos
flujos al terminar; el agente de seguridad independiente continúa pausado.
El borrado de vinculación no elimina la bóveda ni claves OpenPGP.

Petición posterior vigente (2026-10-18): simplificar Android a Buscar en red y
Manual y QR. La identidad inicial se prepara automáticamente al confirmar
Emparejar una invitación válida si no existe identidad ni trust residual.
Esta autorización sustituye el paso manual Crear perfil, no permite regenerar
identidades existentes/corruptas ni reparar trust faltante automáticamente.

Petición posterior vigente (2026-10-18): implementar recuperación de conexión
tras corte Wi-Fi, cambio de dirección y reinicio de apps sin repetir QR/SAS
para identidades autorizadas. Escucha local de proceso y metadatos de routing
persistentes; nunca generar identidades/trust al reanudar. Desconexión humana
detiene recuperación; olvidar/reset eliminan su estado antes de borrar claves.
Pruebas funcionales autorizadas; seguridad independiente continúa pausada.
Ver docs/connection-recovery-v1.md.

Petición vigente posterior (2026-10-18): adelantar fase 6 para comunicación
por Internet con relay de señalización no confiable, Cloudflare Tunnel y
subdominio signal.kryptopass.org en proyecto separado. Mantener LAN, Noise/SAS,
pinning de identidades y limpieza existentes. STUN/TURN configurables; no
transferencia GPG ni sincronización. No atribuir seguridad de producción a
compilación o pruebas funcionales. Ver docs/internet-transport-v1.md.


Petición vigente posterior (2026-10-19): implementar respaldo TURN real mediante
Cloudflare Realtime y un emisor HTTPS independiente en el proyecto relay.
Credenciales temporales por petición firmada con identidad existente; token del
proveedor solo en configuración privada del servidor. La lista de uso TURN es
independiente del trust P2P y se provisiona por el operador, sin alta pública.
No regenerar identidades para habilitar TURN. El modo relay-only es una prueba
explícita y no admite fallback directo. Ver docs/turn-credentials-v1.md.
Pruebas funcionales autorizadas; revisión independiente sigue pausada.
