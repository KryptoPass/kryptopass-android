# Historial de peticiones

Copia literal del `AGENTS.md` anterior (hasta el 2026-11-07), con las peticiones
fechadas del usuario. Es registro histórico: las reglas vigentes están en
`AGENTS.md` y, si algo de aquí choca con ellas, mandan las de `AGENTS.md`.

---

## Trabajo en KryptoPass Android

La aplicación activa está en `app/` y utiliza Kotlin + Compose. `reference-qt/`
es una referencia histórica, no el destino del backend actual.

### Backend y seguridad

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

### Verificación

Petición posterior vigente del usuario (2026-10-24): no desarrollar ni ejecutar
tests. Compilar, actualizar las apps conservando datos, dejar que el usuario
pruebe los flujos reales, leer sus logs y corregir. Sustituye la reactivación
del agente de tests indicada abajo; no iniciar suites ni instrumentación.

Petición vigente del usuario (2026-10-24): reactivar los agentes de tests y
seguridad con `gpt-6-luna`, esfuerzo `max`. Sustituye las pausas de ambos roles
citadas aquí y en documentos anteriores. El agente de tests debe revisar los
flujos reales, entradas hostiles y soporte aislado de
`../kryptopass-desktop/crates/kp-keyring/tests/` como referencia de pruebas
realistas y útiles. Seguridad revisa y reporta sin editar producto. La
reactivación no valida el laboratorio ni habilita transferencia de claves
OpenPGP de producción. Ver `docs/desktop-emulator-pairing.md`.

Usar las recetas de `justfile`. Las pruebas nuevas cubren el backend, no
restauran la antigua automatización de pantallas. No declarar validado el
Keystore o la biometría de un dispositivo por pasar tests con un fake JVM.
Registrar en el progreso los comandos, resultados y limitaciones reales.
No crear commits, publicar ni instalar en teléfonos sin solicitud del usuario.

El flujo pedido por el usuario para empezar una ronda desde cero está guardado
en `scripts/fresh.sh`: ejecutar `just fresh SERIAL_ADB` desde este repositorio
cuando pida ese reset. Compila ambas apps antes de apartar datos Desktop,
desinstala/reinstala Android y abre ambas; conserva el respaldo de `dev-reset`
y el llavero GnuPG. Guarda logs en `${XDG_STATE_HOME:-~/.local/state}/kryptopass-dev`.
Ver `docs/fresh-development-round.md`. No depender de la copia original en `/tmp`.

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


Petición vigente posterior (2026-10-21): integrar la bóveda local Android real
con PGPainless en Kotlin/JVM y reutilizar GnuPG Desktop. Pruebas funcionales con
claves sintéticas autorizadas, revisión independiente todavía pausada.
La recepción de la clave desde Desktop tras pairing, autorización local del
emisor y aceptación del teléfono será el flujo principal; importación manual
en pantalla dedicada como alternativa. El envío privado por red aún está
pendiente y mantiene su puerta de revisión/autorización por operación. Ver
docs/key-provisioning-flow.md y documentación local OpenPGP de Android.

Petición vigente posterior (2026-10-21): priorizar privacidad de red antes de
Sync/provisionamiento. Respetar rutas del sistema y la VPN del usuario; no añadir
interfaces físicas arbitrarias a ICE. La política «Exigir VPN» debe bloquear si
no se puede verificar su cumplimiento, con excepción LAN explícita y persistente.
Probar con perfiles aislados y conservar datos al actualizar las apps. El usuario
dejó el Samsung por USB para estas comprobaciones. No modificar VPN/firewall del
sistema ni prometer protección contra fugas por observar solo el par ICE final.
Ver docs/network-privacy-policy-v1.md. Pruebas funcionales autorizadas;
revisión independiente y transferencia de claves reales continúan pausadas.

Petición del usuario (2026-10-23): retirar de Git el material privado OpenPGP
sintético y continuar las pruebas con claves generadas localmente. No versionar
claves privadas OpenPGP de prueba en binarios, assets ni constantes Base64. Compartir la
fixture local entre builds debug mediante `KP_SYNTHETIC_FIXTURE_DIR`; release
no incorpora las claves de laboratorio. No regenerar silenciosamente una
fixture existente ni borrar ledgers para cambiarla. La revisión independiente
y la habilitación de claves privadas reales siguen pendientes.

Petición vigente posterior (2026-10-24): habilitar en las builds debug el envío
de la identidad OpenPGP real de la bóveda Desktop → teléfono (extensión v2,
`key_purpose = 1`) y la sincronización de la bóveda real con Desktop. Sustituye
la prohibición de transferencia privada real para este flujo: sigue exigiendo
confirmación local en Desktop (y la contraseña de GnuPG al exportar), aceptación
en el teléfono, contraseña y biometría al guardar, almacén create-only y recibo
con desafío. El usuario pidió una revisión de seguridad independiente de solo
lectura al terminar. Ver docs/key-provisioning-flow.md y docs/vault-sync-real-v1.md.

Petición del usuario (2026-10-24), pendiente: la transferencia de la identidad
OpenPGP debe ser bidireccional (también teléfono → Desktop). Se implementará
después de validar Sync de la bóveda real. Lo que falta está en
docs/key-provisioning-flow.md, sección «Pendiente: transferencia bidireccional».

Petición del usuario (2026-11-05), sustituye lo anterior donde choque: Android es
un igual de Desktop, nunca su cliente. Identidad y bóveda propias, sin depender de
ningún otro dispositivo; mismas capas que Desktop con prácticas de Android
(`sync-core`, `vault-core`, `vault-store`, capa de aplicación, `peers`, UI). Debe
poder invitar y aceptar conexiones: siempre con la app abierta y, si el usuario lo
activa, con un servicio en primer plano con notificación. Pendiente: sacar el
backend de `src/debug` y el rol de anfitrión. Ver docs/sync-contract.md.

Petición del usuario (2026-11-05), sustituye lo anterior donde choque: la
transferencia de claves privadas es una característica de la aplicación, no una
función de debug; no se limita por tipo de build y debe ser segura por sí misma
(confirmación local, aceptación, contraseña y biometría, almacén create-only).
El módulo `pairing-lab` pasa a llamarse `peers`, como `kp-peers` en Desktop: la
palabra «lab» no va, tampoco en disco (`peers-v1`). Estamos en desarrollo: un
cambio de formato o de ruta se resuelve volviendo a vincular, sin migraciones. Ante una instrucción vieja de este
archivo que parezca chocar con el producto, preguntar al usuario.

Petición del usuario (2026-11-07): mejorar la interfaz de la bóveda desbloqueada
en el teléfono y permitir activar o desactivar las capturas de pantalla. La lista
real mantiene búsqueda, carpetas, filtros, favoritos y papelera con una cabecera
más simple y entradas agrupadas. «Permitir capturas de pantalla», en Ajustes →
Seguridad y privacidad, es una preferencia persistente, desactivada por defecto,
que actualiza la ventana abierta y también se aplica al lector de QR. Se ajusta
el contraste de los iconos del sistema al elegir el tema de la aplicación.

Ampliación del usuario (2026-11-07): los filtros deben ser badges pequeños y
bajos, ajustados al texto, con menos espacio vertical y sin apariencia de botones
grandes. Aplicar a Todos/Favoritos/Papelera, carpetas y filtros activos. Autoriza
compilar e instalar la actualización en su Samsung, conservando los datos.

Corrección solicitada (2026-11-07): la hoja de filtros rebota indefinidamente
al lanzarla con fuerza hacia arriba. Separar el margen superior del sistema de
la superficie arrastrable para que el desplazamiento no altere la altura medida
y el anclaje expandido de Material 3 1.4. Mantener los gestos, el scroll y las
acciones de aplicar, limpiar y descartar; actualizar el Samsung conservando datos.

Petición del usuario (2026-11-09): aprobar desde el teléfono, niveles 1 y 2
(contrato en `../kryptopass-desktop/docs/aprobacion-desde-telefono.md`). El
teléfono anuncia `approval_version = 1` y solo responde: notificación propia
(«Aprobaciones») con equipo, solicitante, clave y descripción; confirmar exige
biometría o bloqueo de pantalla; la contraseña se escribe en el teléfono o se
envía la guardada tras biometría (guardarla es opcional, cifrada con una clave
del Keystore que exige biometría, por equipo y `key_info`). Sin respuesta no se
envía nada; al caducar o cerrarse la sesión se retira la notificación. Las
contraseñas guardadas se olvidan desde el detalle del equipo y al desvincularlo.

Petición del usuario (2026-11-10): una sola contraseña recordada por clave,
configurable, para abrir la bóveda con huella y para responder a cada PC
permitido (`docs/shared-key-passphrase.md`). Sustituye al almacén por equipo y
`key_info`, que se elimina. «Claves → Contraseña y huella» activa el uso local,
quita equipos, reemplaza u olvida la contraseña. Olvidar un PC o borrar todas
las vinculaciones revoca permisos sin borrar la contraseña.
