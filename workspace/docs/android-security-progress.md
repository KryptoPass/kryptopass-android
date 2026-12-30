# Progreso del backend de seguridad Android

Actualizado: 2026-10-24. El usuario reactivó tests y seguridad independiente con
`gpt-6-luna`, esfuerzo `max`; coordinación e implementación por el agente
principal. Los registros anteriores conservan su fecha y alcance.

## Revisión y regresiones del 2026-10-24

La revisión detectó que olvidar un peer conservaba su autorización durable de
Sync sintético. Se revocan sus markers antes de quitar trust; reset limpia los
del perfil e invalida el binding cacheado, conservando el ledger. El cierre
impide enables tardíos y espera el drenaje antes de liberar el store. La pantalla
de laboratorio comparte el owner del proceso; no mantiene otro controller.
Los perfiles instrumentados tienen namespaces de markers separados.

Verificación: 37 tests JVM de `:app:testDebugUnitTest`, lint debug y ambos APKs
compilaron. En `emulator-5554` pasaron 27 tests de almacenamiento local,
adaptador de bóveda, sesión Sync, opt-ins sintéticos, reconexión sin confianza y
arranque de la actividad. `SyntheticSyncOptInTest` recorre el `forgetDevice`
real, conserva datos al reactivar, rechaza enables tras cierre y comprueba que
un perfil no limpie los markers de otro. La fixture generada ya existente se
validó con el lector del generador; se excluyó su tarea de preparación de esta
build porque otra preparación había cambiado los assets durante el trabajo.
No se sustituyeron fixtures ni se instaló en el teléfono físico.

Seguridad revisó los bloques modificados sin encontrar repoblación de markers
ni borrado del ledger en esas rutas. No certifica WebRTC, la transferencia
completa entre plataformas ni la política biométrica de producción. Si el
drenaje falla, el owner queda cerrado hasta reiniciar el proceso.

El usuario autorizó adelantar Android y pidió lógica **100% Kotlin, sin Rust**.
El 2026-10-18 permitió el SDK WebRTC nativo C++/JNI como dependencia.
El [plan original](p2p-implementation-plan.md) se conserva completo;
su restricción temporal anterior de no comenzar Android queda sustituida por
esta petición. El protocolo y sus vectores siguen siendo el contrato común.

| Trabajo | Estado | Evidencia requerida |
|---|---|---|
| Inspección | Completa | App Compose activa; Qt archivado en reference-qt; datos ficticios en memoria |
| Preservar trabajo previo | Verificado | 23 archivos previos de UI/recursos/capturas idénticos por SHA-256; cambios aditivos en app/build.gradle.kts y justfile |
| Contrato Kotlin/Protobuf | Implementado | Módulo core-protocol, schema idéntico al Rust, generación Kotlin, hash integrado en check |
| Límites, secuencias y helpers canónicos | Implementado | Frames y payload acotados, unsigned, canales, repetición, contexto y siete emojis con vectores compartidos |
| Almacenamiento Android Keystore | Implementado, dispositivo pendiente | AES-256-GCM, hardware y biometría fuerte por uso, perfil/AAD, creación y carga separadas; adapter de archivos API 27+ |
| Integración Application | Implementada | Graph lazy sin generar identidades ni activar capacidades sensibles al arrancar |
| Tests de backend | Pasan | 18 tests core-protocol y 9 app, incluyendo propiedades deterministas y Noise Kotlin frente a Snow |
| APK y lint | Verificado | just verify-security completo; lint sin errores, APK debug generado |
| Keystore/biometría de producción en dispositivo | Pendiente | Las pruebas del perfil debug en Samsung no validan la política biométrica de producción |
| Pairing y reconexión Desktop/emulador | Funcionamiento manual confirmado por el usuario | Noise, SAS y confianza persistente debug; suites del laboratorio pendientes |
| WebRTC y descubrimiento LAN | Implementados en debug, prueba manual satisfactoria | Desktop ↔ Samsung: descubrimiento, pairing con confianza recíproca y reconexión confirmados; suites y revisión pendientes |
| Primitivas de dispositivos / sesión activa | Integradas en UI Android y Desktop | `device-core`, snapshots, actor de sesión y acciones de conexión/limpieza; prueba sostenida pendiente |
| Recuperación tras Wi-Fi / reinicio / nueva IP | Implementada; pruebas automáticas satisfactorias, LAN real pendiente | Routing público persistente, NSD de recuperación y nuevo Noise contra claves autorizadas; ver connection-recovery-v1.md |
| Internet / fase 6 adelantada por el usuario | WAN directa y TURN verificados con Samsung | WSS, broker firmado, relay/relay forzado, datos móviles y vuelta a Wi-Fi; quedan sesiones largas y selección automática |
| Bóveda local Android real | Base implementada, pruebas funcionales satisfactorias | PGPainless, accesos/notas cifrados, Keystore/biometría por validar manualmente; ver openpgp-local-vault-v1.md |
| Sincronización de credenciales | Pendiente | Sin ledger firmado ni intercambio de objetos todavía |
| OpenPGP y transferencia privada | Cifrado local interoperable; envío por red pendiente | Seis tests GnuPG/PGPainless y prueba ART; autorización por operación y revisión independiente antes de producción |

## Integración posterior: Desktop ↔ emulador

Se añadió un laboratorio debug Kotlin con pantalla Android, identidad de
pruebas cifrada en Keystore, confianza SQLite y adaptador local hacia Desktop.
El crash del botón era ClassNotFoundException: el APK nuevo contiene la Activity
y abre desde Ajustes. Las dos apps compilan; la ruta de producción sigue inactiva.

El usuario detuvo a los agentes de tests y seguridad el 2026-10-17 y reactivó
posteriormente las pruebas funcionales. Seguridad independiente sigue pausada.
Los 27 tests y hashes siguientes pertenecen a la base anterior. Torann ahora
se incluye **solo en debug**; su ausencia del APK describe el artefacto anterior.
Ver [instrucciones y límites](desktop-emulator-pairing.md).

## Alcance de la base inicial (registro histórico)

Este bloque describe la entrega previa a integrar el laboratorio de pairing.
El estado de la integración posterior se registra arriba y al final del documento.
Se construyen las bases del backend y sus interfaces. La UI de demostración
conserva su estado ficticio. Un codec compatible no autentica dispositivos, y
una prueba de Noise aislada no crea una relación de confianza. El backend de
pairing permanece no disponible hasta completar sus adaptadores y controles.

Las operaciones criptográficas locales usan Android Keystore y primitivas
de bibliotecas existentes. El código nuevo de aplicación y los modelos
Protobuf se escriben/generan en Kotlin. Las APIs estándar de Android/JVM y
sus bibliotecas son dependencias, no un núcleo Rust embebido.

## Validación y limitaciones

Comando final ejecutado: `just verify-security` → **BUILD SUCCESSFUL**.
Incluye `:core-protocol:check`, `:app:testDebugUnitTest`, `:app:lintDebug` y
`:app:assembleDebug`. Resultado: **27 tests, 0 fallos, 0 errores, 0 omitidos**.
`git diff --check` también pasa.

Lint termina con 0 errores y 55 avisos: 53 recursos sin uso, un parámetro
Modifier en la UI existente y una actualización disponible del Gradle Wrapper.
Se corrigieron las incompatibilidades detectadas en la nueva capa de archivos
y las reglas de backup, y el aviso de versión de Gson añadido para tests.
No se silenció lint ni se cambió el código previo de UI.

APK generado: `app/build/outputs/apk/debug/app-debug.apk` (26.328.039 bytes),
SHA-256 `25f401f25c656ef55a141047e5ba51b3e235550cb9b7863d6025daca7544a158`.
El manifiesto fusionado confirma Application nueva, backup y cleartext
deshabilitados, y ausencia de permiso INTERNET. La inspección del APK y
`debugRuntimeClasspath` confirma que Torann no se distribuye; Gson también
queda solo en tests.

Los tests JVM pasaron sin fallos, errores ni omisiones. Cubren versión,
secuencia, canales, uint64, enums desconocidos, límites, Protobuf malformado,
los 64 emojis y los bytes canónicos/SAS compartidos. Tres propiedades usan
256 iteraciones deterministas cada una; no constituyen una campaña de fuzzing
guiada por cobertura. La prueba Torann reproduce los tres mensajes Noise XX
y el hash final de Snow, pero no es un pairing Android completo.

Los fakes de almacenamiento cubren creación/carga cifrada, operación sin
autenticación, cancelación, cifrado alterado, otro perfil/AAD, clave invalidada,
repetición, fallos de escritura y limpieza. No ejecutan el proveedor real de
Keystore ni el adapter de archivos en Android.

El plan original coincide byte a byte con el adjunto del usuario, SHA-256
`f0a55603f8972a1a6d51eeb5913d6f4d4c7f543303daf22bab827a3952e7e58f`.
El esquema de aquella base coincidía con Desktop y su hash fijado era
`f1c88a251ab854f95bc7718437ad57b1593b47d2c939a32824a48fbd66c0c827`.
También se compararon con Desktop los fixtures de pairing y del catálogo:
`d3d2e199e44a5840842cbecdb8bbb2aebd6f85d13be8661eac4f6104e9c603d3`
y `6d5ff38e8d7e74305c6749468666689f2ce812e943c9b7a8dd8d91d2928a73ff`.

## Auditoría de esta entrega

- El SAS toma la sal del mismo contexto inmutable que contiene el hash Noise;
  no se puede pasar un hash independiente al derivarlo.
- Los buffers de entrada al codec se copian después de comprobar límites.
  Contexto y sal conservan la misma copia de H.
- Las creaciones del mismo perfil se reservan durante la autenticación y el
  commit, con exclusión entre procesos. No se sustituye una clave existente.
- Un fallo de escritura que pueda haber ocurrido después del commit conserva
  la clave; no se destruye el acceso al registro cifrado posiblemente guardado.
- Cierre, cancelación y fallo limpian los buffers propios y liberan reservas
  incluso si otro recurso falla al cerrarse.
- No se imprimen secretos ni excepciones del proveedor. Los modelos Wire
  generados no están redactados: no deben registrarse.

## Trabajo que sigue pendiente

La integración real debe verificar `device_id` contra la clave Ed25519,
posesión mediante firma sobre rol/C y transcript actual, antes de persistir
confianza. Faltan identidad persistente, trust store, máquina completa de
pairing, expiración/consumo único, transporte, sincronización y OpenPGP.
No se autoriza ni transfiere material GPG privado. La composición criptográfica
requiere revisión independiente antes de operaciones sensibles de producción.

No se han usado claves privadas reales, ni instalado una APK en un teléfono.
La selección de Noise, la política API 27+ del almacenamiento y las limitaciones
de limpieza de memoria se documentan en
[android-security-foundation.md](android-security-foundation.md). El contrato
de bytes está en [protocol-v1.md](protocol-v1.md).

## Actualización: pairing manual Desktop/emulador, 2026-10-18

El usuario informó que el pairing ya muestra éxito en Android. Se confirmó
mediante lectura de SQLite que hay un peer autorizado persistido, con esquema
v1 y las claves públicas esperadas de 32 bytes. La APK debug compiló e instaló.
Se corrigieron inicialización/reapertura de SQLite y el cierre del intento en
curso. Detalles, evidencia y límites en
[desktop-emulator-pairing.md](desktop-emulator-pairing.md).

La identidad y la confianza del laboratorio ya están implementadas; las
limitaciones anteriores que las describen como pendientes corresponden a la
base inicial. No son backend de producción. Desktop ya implementa la carga de
peers persistidos y selección para reconectar tras reinicio. El usuario confirmó
que esa reconexión funcionó en su prueba manual. Siguen pendientes la
aceptación de las suites, la prueba LAN entre dispositivos, sincronización y
OpenPGP. Los agentes de
tests y seguridad siguen detenidos por petición del usuario. No se ejecutaron
suites nuevas en esta corrección.

## Ampliación LAN debug — 2026-10-18

Se implementaron parsing estricto de `kplan1`, IP locales literales, búsqueda
NSD y `DebugWebRtcTransport` en Kotlin con el SDK nativo autorizado. WebSocket
local intercambia SDP; DataChannel binario fiable/ordenado transporta frames
Noise, con fragmentación, backpressure, colas y tiempos acotados. EOF remoto
conserva frames completos pendientes; cancelar aborta y libera los recursos
nativos fuera de UI. No cambia la identidad ni la confianza persistida.

La pantalla añade permisos LAN, búsqueda y dirección manual. Dependencias de
red, SDK nativo y cleartext del WebSocket local se limitan a debug. El SDP local
filtra interfaces no admitidas antes de validarse; el remoto sigue siendo
estricto. El socket de señalización limita bytes antes del parsing. Contrato:
[lan-transport-v1.md](lan-transport-v1.md).

`:app:assembleDebug` y `git diff --check` pasaron. APK: 76.282.238 bytes,
SHA-256 `58121556cde7ef8cf047dcfe6f26498b1642c0fb7bc45ba0c429a3182076a189`.
Se actualizó con `adb install -r` en Samsung SM-S918U / API 36, conservando sus
datos. Se observó «Desktop y red local» y el proceso continuó activo; los
diagnósticos seleccionados no mostraron crash ni error LAN de arranque.

Eso no ejecuta la negociación WebRTC ni valida el proveedor nativo. Faltan
conexión real, NSD entre equipos y aceptación adversarial. No se automatizó
aprobación SAS ni se transfirieron claves o credenciales. No se ejecutaron tests
ni lint; los agentes de tests y seguridad siguen pausados.

### Corrección de descubrimiento en Samsung — 2026-10-18

Al reproducir la búsqueda se detectaron dos filtros incorrectos: exigir TXT
en `onServiceFound`, antes de resolver, y comparar el tipo sin normalizar los
puntos separadores. Ahora se resuelve primero y se validan los atributos en
el resultado; el tipo se normaliza y la instancia conserva su comparación
exacta. No cambian aprobación SAS, pinning ni persistencia de confianza.

Se confirmó por consulta mDNS en la interfaz Wi-Fi que Desktop responde con
los TXT `v=1` y `transport=webrtc`. Los diagnósticos añadidos en Android
mostraron primero `FOUND → INVALID_ENDPOINT`; tras corregir el tipo mostraron
`START_REQUESTED → STARTED → FOUND → RESOLVED` en el Samsung real. Los mensajes
de diagnóstico tienen cuota por búsqueda y no incluyen datos controlados por
peers. El permiso de dispositivos cercanos ya estaba concedido.

`:app:assembleDebug` y `git diff --check` pasan. Se instaló la actualización con
`adb install -r`, conservando datos, tras reconectar ADB a la dirección nueva
del teléfono. Esta observación acepta únicamente el descubrimiento observado;
el handshake WebRTC/Noise entre ambos y las suites siguen pendientes. No se
ejecutaron tests ni se reactivaron agentes de tests o seguridad.

La pantalla del Samsung mostró **«Encontrados: 1»** y habilitó **Elegir Desktop
encontrado** después de la actualización. SHA-256 de la APK instalada:
`0ce67fc76e0bf0934651451c99f8b3d680a7f7e8dc86cdb80c1d45894ec8f580`.

### Diagnóstico del botón Vincular — 2026-10-18

Los intentos reales mostraron `WebRTC REMOTE_ANSWER IO`. Se comprobó en Desktop
que la oferta se aceptaba y fallaba la creación de PeerConnection: al desactivar
las features predeterminadas faltaba el proveedor DTLS. Desktop habilita ahora
`crypto-ring` explícitamente. El fallo ocurría antes de Noise, con el perfil
Android ya cargado; no se borraron ni regeneraron identidades.

Android captura la excepción de transporte y muestra un mensaje de apertura del
canal con la instrucción de generar otro código. Tras un fallo, el puerto de la
invitación anterior queda cerrado. También se movió el filtro que desactiva la
compresión WebSocket a un interceptor de aplicación: los de red no se ejecutan
en upgrades WebSocket en el
[código de OkHttp 5.5.0](https://github.com/square/okhttp/blob/parent-5.5.0/okhttp/src/commonJvmAndroid/kotlin/okhttp3/internal/connection/RealCall.kt#L196).

`:app:assembleDebug` pasó y la APK se actualizó con `adb install -r`, conservando
los datos. Desktop recompiló y se reabrió con el perfil anterior. El siguiente
intento detectó también el componente ICE 2 extra que webrtc 0.21 añadía a su
respuesta; Desktop filtra ese duplicado local y conserva su validación remota.

Después de ambas correcciones, los logs Desktop mostraron respuesta SDP enviada
y DataChannel abierto. El usuario confirmó los emojis y el pairing terminó:
una lectura de las bases públicas comprobó que el Samsung autoriza a Desktop y
Desktop autoriza al Samsung. Android conserva un peer autorizado. El usuario
confirmó además **reconexión LAN correcta** mediante el botón específico, con
el mismo dispositivo guardado. No se automatizó la aprobación SAS ni se leyeron
claves privadas para esa comprobación.

APK instalada final: 76.282.238 bytes, SHA-256
`091a47d381d207decf844dcb48d5d632bceb1d1b0b40ff90f855e1d656b6145d`.
`git diff --check` pasa. Las comprobaciones manuales no sustituyen las suites
ni revisión independiente; no se ejecutaron tests ni lint. Los agentes de
tests y seguridad siguen pausados.

## Primitivas de dispositivos y sesión activa — 2026-10-18

Petición posterior: preparar el backend para futuras pantallas sin implementar
su UI. Coordinación principal y dos agentes integrados Luna max de implementación;
los agentes de tests y seguridad permanecen detenidos.

Contrato: [dispositivos y sesión v1](device-session-v1.md). Se separa confianza
persistida de conexión transitoria; hay snapshots observables con revisión y
generación por sesión. Tras pairing/reconexión se retienen el mismo Noise y
SessionCodec. Se agregan SessionHello (19), Ping (20), Pong (21) y Close (22)
al esquema compartido, con extensión versión 1; el Envelope permanece en v1.
El esquema actualizado tiene SHA-256
`606210d03c4e6d03cbda080ccfc2b8baf7a92fece407211dd9783a9de4080aa3`.

La sesión usa hello con límite de 30 s, latidos cada 10 s, respuesta máxima
30 s y procesamiento acotado a 32 controles por segundo. Desconectar conserva
la confianza. Los cambios de identidad, sustituciones y callbacks antiguos
no pueden promover otra sesión. No se agregan pantallas ni controles nuevos;
no hay GPG, transferencia de claves ni sincronización de secretos.

El propietario sigue siendo el laboratorio debug: cerrar el diálogo o salir
de la Activity termina el enlace. El servicio Android de segundo plano y la
reconexión automática quedan para una integración posterior. Las suites y
revisión independiente de esta extensión siguen pendientes por petición del usuario.

Comprobaciones de esta implementación Android:

- `./gradlew :app:assembleDebug`: BUILD SUCCESSFUL. No tests ni lint.
- `git diff --check`: satisfactorio.
- APK actualizado instalado con `adb install -r` en Samsung SM-S918U; apertura real de MainActivity satisfactoria, proceso vivo y sin FATAL EXCEPTION en su log actual.
- Inspección del APK: contiene DeviceDirectory, SessionRuntime y SessionHello.
- APK: 76.282.238 bytes; SHA-256 `e94835ee80d95269f7288e19d4e52da1d3c297095cf01751cbeb9881876755aa`.
- Trust store existente conservado: un Desktop autorizado en Android y dos dispositivos autorizados en Desktop. Solo se consultó metadata pública; no se borraron perfiles ni identidades.
- No hay cambios en Activity, Compose, QML ni recursos de pantalla; tampoco se modificaron tests.

Se corrigieron cierre por handle ya retirado, publicación de snapshots fuera de
orden, suscripción antes de cargar el perfil, preservación de bindings completos,
updates de actores antiguos y reintentos tras errores que consumieron contadores
Noise/codec. Se ajustaron las secuencias exactas de ping y el rechazo de hello o
pong vencidos. El cierre WebRTC normal drena salida hasta dos segundos en su
worker de limpieza; la cancelación y los errores siguen siendo abortivos.

La conexión sostenida nueva aún necesita una comprobación manual entre los dos
equipos actualizados, además de las suites y revisión pausadas. El éxito manual
anterior cubre pairing/reconexión LAN, no acepta automáticamente esta extensión.

## Recuperación de conexión y API de pantallas — 2026-10-18

Petición posterior del usuario: continuar punto2 mientras él implementa UI.
Solo backend/docs y comprobaciones de compilación; suites/tests/security
siguen pausados. Los cambios concurrentes de pantallas y de preferencia LAN
del usuario se conservan. No se editan Activity, Compose, QML ni recursos.

Contratos: [recuperación LAN](connection-recovery-v1.md) y
[API de pantallas / alias](device-backend-api.md). Alias persistentes todavía
no implementados: el nombre propuesto es una etiqueta opcional local distinta
de DeviceId y de la confianza criptográfica.

Se añade puerto de recuperación opcional a SessionHello (`reconnect_port=3`,
0ausente o1..65535); solo se consume tras autenticar el Hello. El esquema
compartido actualizado tiene SHA-256
`88758f347c3a1bc77256d4cbcb6a9a1cb1c61a2d03146e20b31ce20327da356f`.
La señalización resume asigna una sesión aleatoria nueva antes de oferta SDP
y requiere Noise XX reconnect contra la identidad completa guardada. Las
identidades privadas y la confianza existente no se regeneran ni se borran.

Android expone propietario de proceso debug y leases de UI; metadata de
RECONNECTING/attempt/deadline; cinco intentos/5min con jitter. Desktop retiene
listener por episodio, máximo diez fallos/5min. Cierre explícito o fallo de
autenticación no causan reintentos. El presupuesto solo se renueva tras una
conexión estable>=30s; no se convierte un flapping en un bucle ilimitado.

Límites: todavía sin servicio Android en primer plano, persistencia de endpoint,
recuperación de cambio de IP/reinicio de procesos, sincronización o GPG. El
laboratorio legacy conserva el cierre al salir de su Activity/diálogo; la
nueva UI debe usar DebugConnectionOwner y liberar solo su lease.

Compilación Android: `./gradlew :app:assembleDebug --rerun-tasks`
satisfactorio; 47 tareas ejecutadas, sin tests/lint. Se corrigieron errores
locales de etapa resume y retorno de reconnectOnce antes del build final.
La UI concurrente añadió su caso RECONNECTING; el backend mantuvo compatible
el enum legacy del laboratorio usando CONNECTING para ese status visual.
El contrato documenta nombres opcionales sin prometer alias persistentes.

Se comprobó por lectura que recovery metadata no se construya fuera del
presupuesto y que su representación de fecha no sustituya al reloj monotónico.
Una sesión Noise nueva pendiente se cierra si falla la revalidación de trust.
La compilación no certifica la recuperación real frente a cortes de red.

`git diff --check` del backend/docs pasa. El diff global detectó una línea vacía
final añadida en Components.kt, archivo de UI que el usuario está editando;
no se modificó ese archivo para corregir estilo ajeno al alcance.

APK preparado de esta continuación: 75.390.447 bytes, SHA-256
`26c1f7c0d720966e130d08329d0728678a8dfc7a732477ca700e94fc93c59a5d`.
Inspección del APK confirma DebugConnectionOwner y DeviceRecoveryInfo. No se
reinstaló en el teléfono durante esta continuación de trabajo concurrente de UI.

## UI/UX Desktop y coordinación Android — 2026-10-18

El usuario asignó Desktop al agente y conserva la implementación Android.
Se actualiza Dispositivos en Qt/QML sobre datos reales del backend: lista de
peers autorizados, confianza separada de conexión, alias locales persistentes,
detalles de ID, reconexión/desconexión, QR del bootstrap exacto y comparación
SAS en cuadrícula. La entrada vive en Preferencias → Dispositivos.

El controller se aloja a nivel de Main para conservar el enlace al cerrar la
vista. releaseUi cancela una vinculación no completada y limpia códigos/SAS;
no desconecta la sesión activa. Cierre explícito conserva la confianza.
El puente Qt tiene códigos de estado estables y proyecciones de metadata;
los errores de metadata local no conceden ni eliminan autorización.

Los alias Desktop se guardan en una base SQLite separada privada, versionada
y ligada al ID local; solo peers confiables pueden recibir un alias. Trim,
64 puntos de código/256 bytes UTF-8, rechazo de controles y marcadores bidi;
vacío elimina alias. No se cambia el esquema Protobuf ni se envía el nombre
por la red. El código QR sigue siendo kplan1/kpdev1/kpdevr1 sin wrapper nuevo.

La selección de interfaces Desktop prioriza nombres Wi-Fi/Ethernet sobre
VPN/bridges y conserva la IP elegida entre refresh. Es una heurística de
presentación, no autorización ni una clasificación por prefijo IP.

Contrato para ambos frentes: [UI Desktop ↔ Android](desktop-devices-ui-contract.md).
El trabajo actual solo modifica producto Desktop y docs Android; no instala
ni cambia código, recursos o pantallas Android que el usuario está editando.
Los agentes de tests/seguridad siguen pausados. Un agente de implementación
se detuvo por límite de uso; el coordinador completó ese backend directamente.

La primera captura offscreen de la app real abrió la lista de dos dispositivos
confiables del perfil existente sin errores QML. Se ajustaron después márgenes,
jerarquía, iconos y controles para anchos reducidos; la captura final y el build
se registran al cerrar esta continuación. Orca no pudo arrancar por su AppImage
ausente; no se sustituyó por otra automatización de escritorio.

Comprobaciones de esta UI Desktop:

- `cargo check -p kp-pairing-lab -p kp-lan`: satisfactorio para alias y selección de interfaz.
- `just build`: satisfactorio con el bridge y los QML nuevos; el binario incluye las fuentes editadas.
- `just fmt-rust fmt-qml` y `git diff --check`: satisfactorios.
- Captura offscreen de la aplicación real con el perfil aislado anterior: apertura limpia, dos peers autorizados recuperados, sin errores QML. Captura Desktop en `docs/screenshots/devices-desktop.png`.
- Apertura de la ventana nativa con el mismo perfil; conserva los peers y no cambia identidades.
- El plan original y el esquema Protobuf conservan sus hashes; no se editan tests ni código Android en esta continuación de UI Desktop.

Queda pendiente la interacción manual completa de cambiar nombres, QR y SAS
en esta vista, además de corte Wi-Fi/reconexión y suites/revisión pausadas.
No se declara seguridad de producción ni una bóveda sincronizada por compilar
y renderizar la pantalla. El fondo del diálogo se hizo explícitamente opaco
tras detectar un artefacto de la captura entre tarjetas.

## Reparación funcional y limpieza de dispositivos — 2026-10-18

El usuario reasigna prioridad a funcionamiento de ambas UI y autoriza pruebas.
Se corrigen reconexión con código vacío, selección pair/reconnect, dependencia
incorrecta de textos traducidos, falta de permiso LAN, estados/snapshots al
volver a la pantalla, falta de perfil explícito y éxitos simulados sin backend.
Se añaden lector QR, entrada manual/IP alternativa, olvidar peer y reset del
perfil de pairing con confirmación. El reset no toca bóveda ni GPG.

Contrato, pruebas, incidente de limpieza automática del runner Android y pasos
manuales pendientes: [Dispositivos y QA](device-cleanup-and-qa.md).
El incidente eliminó el perfil Android preview; Desktop conserva los peers.
No se ejecutaron APIs nuevas de borrado sobre perfiles reales.

Diagnóstico LAN del intento posterior: perfil Android creado; fallo previo a
Noise en LOCAL_ICE por monitor de interfaces aún sin Wi-Fi. Se espera candidato
LAN con deadline y estabilización de 250ms; no se afloja la validación del SDP.
El reset Desktop del usuario dejó cero peers. Requiere nuevo pairing manual.
La compilación Android pasa; pendiente repetir en el teléfono con el arreglo.

Evidencia posterior: el usuario completó pairing y Desktop registró conectado
(09:24 Samsung / 13:24 UTC). Ocurrió antes de instalar el ajuste de ICE y demuestra
el fallo intermitente de primer arranque. APK instalada con perfil conservado y
PROFILE_READY; se solicita repetir con el ajuste sin declarar validación aún.
Gates: Desktop fmt/clippy workspace -D warnings/288 tests/build; Android build,
lintDebug y 35 tests JVM. Parser instrumentado conserva la limitación del runner.

## Simplificación Android solicitada por el usuario

El usuario confirmó que QR → conexión → SAS → confianza funciona, y solicita
reducir el flujo a Buscar Desktop en red y Manual y QR. Se implementan dos
formularios: equipo encontrado con IP fija y entrada manual con destino extraído
automáticamente del QR/código. Se eliminan pasos de perfil, campos alternativos
y explicaciones de protocolo de la pantalla normal. Auto-init solo en primer
pairing válido sin identidad/trust residual, con validación estricta existente.
Ver [Flujo simple Android](android-pairing-ux.md). La reconexión conserva su límite
de presupuesto/endpoints en RAM; el usuario comprobó reconnect sin SAS.

Entrega del flujo simple instalada en Samsung mediante actualización in situ.
Android build/lint/35 tests JVM correctos y runner directo del parser con
`OK (3 tests)`. Checksum de identidad pública/trust idéntico antes y después;
sin desinstalar ni limpiar datos. Desktop abierto con el mismo perfil.
Ver [evidencia de entrega](device-cleanup-and-qa.md). La primera identidad
automática aún requiere una prueba desde ausencia real en perfil aislado;
no se declara revisión de seguridad independiente ni recuperación ilimitada.

## QR de reconexión después de borrar la vinculación Android — 2026-10-18

El usuario detectó que reiniciar la vinculación Android y escanear un QR de
Reconectar generado por Desktop no mostraba error. Sus logs confirmaron
CONNECTING → NO_PROFILE repetido: el formulario oculta ese estado de reposo.
El controlador devuelve ahora NEEDS_PAIRING cuando recibe Reconnect sin
identidad, igual que cuando existe identidad pero ya no autoriza a ese peer.
No crea claves ni abre transporte. La UI mantiene el formulario y muestra
un error con la acción Vincular dispositivo en Desktop, con color de error
y anuncio accesible. WRONG_DEVICE conserva su significado independiente.

Verificación: `just build`, `just check` y `just test` correctos;
`just test-reconnect-trust SERIAL` instalado in situ y runner directo en
Samsung con `OK (2 tests)`. Regresiones: perfil ausente (incluido reintento)
y peer autorizado después olvidado; ambas rechazan con NEEDS_PAIRING,
sin SAS ni sesión; se comprueba ausencia de nueva identidad/trust en el
primer caso y conservación de identidad en el segundo. Usan perfiles
únicos instrumented-test-* y limpieza restringida a ellos. No prueban
visualmente Compose ni la cámara. El estado de trust normal del usuario
coincidió antes y después. APK actualizada con install -r, sin desinstalar
ni limpiar el perfil normal; se abrió Dispositivos para comprobar el mensaje.

## Generador de contraseñas funcional

Se sustituyen las contraseñas de demostración de Herramientas por generación
local con `SecureRandom`. Hay dos modos: aleatorio (longitud 8–64, clases de
caracteres, exclusión de confusos) y memorizable (4–8 palabras, separador,
capitalización y listas BIP-39 en español e inglés de 2048 palabras).

La fuerza se estima con zxcvbn4j 1.9.0 (MIT) y se muestra la entropía del
proceso de generación. La copia usa el portapapeles del sistema y marca el
contenido como sensible en Android 13+. Esa marca es solo una pista: Samsung
Keyboard/One UI la ignora y puede conservar el historial. El generador usa un
`Handler` a nivel de proceso y un token en `ClipDescription.extras`, no un
coroutine ligado a la pantalla: al salir del generador el plazo sigue vivo.
Si en segundo plano no puede leer el token, fuerza el borrado (puede eliminar
un portapapeles nuevo copiado durante el plazo). Si el proceso muere antes del
plazo, no hay limpieza. El plazo sale de Ajustes → Autolimpieza del portapapeles
(15/30/60 s o Nunca), persistido en `SharedPreferences`; antes el selector era
estado local y no tenía efecto. La limpieza actual no borra el historial privado
de Samsung Keyboard, que no tiene API pública. El generador no persiste ni
envía la contraseña; la bóveda sigue demostrativa.

Verificación: `compileReleaseKotlin` y `lintRelease` pasan con el `Handler` y
el token. La APK debug con el `Handler` se instaló conservando datos en el
Samsung con `just install 192.168.1.187:44871`. La puerta completa debug no se
pudo repetir porque una edición concurrente del usuario dejó
`DebugPairingController.kt:1615` con una anotación repetida; no se tocó ese
archivo. No se añadieron tests automatizados de la pantalla ni del generador;
zxcvbn es una estimación y no una auditoría criptográfica.

## Recuperación persistente de conexión — 2026-10-18

Implementada la escucha Desktop durante la vida del proceso, independiente del
modal y de la invitación. Se anuncia por mDNS como mode=resume con DeviceId
público y se limita la ruta de señalización al iniciador autorizado. Cada intento
negocia WebRTC y Noise nuevos y vuelve a comprobar las claves guardadas.

Android conserva únicamente routing público y la intención de reconectar,
ligados al ID local. Al abrir la app carga la identidad y trust existentes;
NSD permite localizar el mismo peer tras un cambio de IP/puerto. Un cambio real
de Wi-Fi permite reintentar un destino ya visto. El destino durable verificado
se puede intentar sin esperar al descubrimiento. No se regeneran identidades.
Desconectar desactiva la recuperación; Reconectar la reactiva explícitamente.
Olvidar/reset drenan las tareas y eliminan sus metadatos antes de borrar trust.
Los errores de autenticación detienen la recuperación sin promover confianza.

Evidencia automática de esta entrega:

- Desktop: formato Rust/C++/QML y Clippy workspace con -D warnings correctos;
  check, lint QML y cargo test --workspace correctos: 290 tests, cero fallos
  ni ignorados. Dos pruebas nuevas cubren la ruta WS, autorización previa,
  sesiones nuevas y cancelación de accept. No prueban SDP/ICE/mDNS completos.
- Android: just check test build correcto; lintDebug y 35 tests JVM pasan.
  La APK actualizada y el APK de tests se instalaron con adb install -r.
  just test-recovery en el Samsung terminó con OK (6 tests): cuatro de
  persistencia/aislamiento de routing y dos de confianza ausente/olvidada.
  Estos seis casos no prueban cámara, UI Compose ni recuperación LAN completa.
- Se comparó el estado público normal de confianza antes y después del runner:
  sin cambios. No se desinstaló la app ni se limpiaron sus datos. Cada test
  usa su propio perfil instrumented-test-*, sin claves OpenPGP reales.
- Plan original y esquema Protobuf idénticos entre ambos repositorios y con
  sus hashes anteriores; la ruta durable reutiliza los mensajes existentes.

Prueba real posterior: el usuario completó un nuevo pairing con SAS el
2026-10-18 a las 17:08:52 UTC; ambos guardaron confianza y Desktop mostró una
sesión conectada. En la recuperación posterior Android publicó RECONNECTED,
pero Desktop cerró el canal unos cinco segundos después. El usuario confirmó
que la prueba de Wi-Fi no pasó. No se considera validada esta recuperación.

Diagnóstico: el supervisor Desktop trataba SessionEvent::Connected publicado
en lifecycle como SessionEnded. Esperaba cinco segundos a un cierre que no
había ocurrido y retiraba el handle, provocando AppClosing en el actor de
sesión. Se corrige para procesar solo Disconnected/Failed como terminales y
programar una sola comprobación de estabilidad. También se procesa el valor
watch ya publicado al suscribirse. La vinculación existente se conserva.
Verificación del arreglo: dos pruebas del watcher real sobre MemoryTransport
pasan. Cubren Connected antes y después de suscribirse, conservación del handle
y eliminación tras un cierre terminal real. Pasan formato, Clippy del paquete
con --all-targets -- -D warnings y just smoke con el binario actualizado.
No se ejecutó una mutación roja del watcher original en el checkout compartido.

Desktop se relanzó con el mismo perfil y fingerprint público de confianza.
La nueva reconexión quedó conectada a las 17:17:49 UTC y superó el cierre anterior
de cinco segundos. Tras otro corte, los logs muestran desconexión a las 17:18:41
y nueva conexión a las 17:18:49, conservada a las 17:19:48. El usuario confirmó
que se encontraron al cambiar de Wi-Fi, aunque con demora. Se conserva la
validación pendiente de todos los escenarios de IP/reinicio/olvidar en conjunto;
una prueba manual satisfactoria no sustituye esa matriz ni revisión de seguridad.

Ajuste adicional de Android: agrupar anuncios por DeviceId y seleccionar la mayor
prioridad de dirección, con desempate estable. Antes, el último servicio mDNS
resuelto podía sustituir IPv4 por ULA aunque tuviera menor prioridad. Se mantiene
la validación de modo, host y puerto y la comprobación de autorización posterior.
Cuatro tests nuevos de selección pasan; la suite JVM completa pasa con 39 tests
(13 app, 18 core-protocol, 8 pairing-lab), sin fallos ni omitidos. compileDebugKotlin,
lintDebug y just build correctos. La APK se actualizó por USB con install -r;
el fingerprint público de identidad/trust normal es idéntico y conserva un peer.

Una sesión anterior puede seguir ocupando el peer hasta vencer su liveness;
los reintentos nuevos aplican backoff y límites. La recuperación no es inmediata
ni requiere otro pairing por agotarse un intento de transporte. Esta entrega
sigue limitada a LAN alcanzable; cambiar a otra red sin ruta al Desktop no
habilita conexión remota por Internet. El USB se usa solo para instalación/logs.

Nota de ejecución: una invocación combinada inicial de Just pasó check/lint/tests
pero su receta build absorbió smoke como argumento de Cargo; se repitieron build
y smoke por separado con éxito. No fue un fallo de compilación del producto.

La app debe estar abierta para reanudar; no hay servicio Android de primer
plano. mDNS puede fallar por red/firewall, y un puerto guardado puede quedar
obsoleto al reiniciar Desktop. La revisión de seguridad independiente permanece
pausada. No se habilitan sincronización de bóveda ni transferencia privada GPG.
Contrato vigente: [recuperación LAN v1](connection-recovery-v1.md).

Confirmación posterior a la actualización Android por USB: la nueva app cargó
su perfil persistente y publicó RECONNECTED a las 17:23:51 UTC; Desktop abrió
DataChannel y confirmó una sesión conectada sin otro QR/SAS. El intento esperó
la expiración del canal anterior y su backoff; la prioridad de direcciones no
elimina esos plazos. Se conserva la revisión de seguridad pendiente.

Seguimiento a las 17:25 UTC: no hubo otro cierre tras RECONNECTED; Desktop
mantuvo una sesión conectada y no reapareció la caída a los cinco segundos.


## Internet y relay independiente — 2026-10-18

El usuario autorizó adelantar la fase 6 y publicar señalización mediante su
cuenta Cloudflare. Se creó el proyecto Git local independiente kryptopass-relay
(sin commits/push), el túnel exclusivo kryptopass-signal y DNS
signal.kryptopass.org. No se modificaron el dominio principal ni Outline.
El binario release sirve en loopback, con unidades systemd de usuario separadas
para origen y túnel, endurecidas y habilitadas. Esto depende del equipo/gestor
de usuario y no equivale a un host independiente disponible 24/7.

Contrato compartido [Internet v1](internet-transport-v1.md): código kpnet1
estricto, WSS ready/request/resume/offer/answer, STUN Cloudflare por defecto,
TURN configurable localmente sin credenciales por QR o señalización. Noise,
pruebas de identidad y pinning no se delegan al relay. Cada recuperación abre
transporte y Noise nuevos contra el peer autorizado; routing público ligado
a IDs local/remoto. Olvidar/reset/desconexión humana conservan sus barreras.
No hay sincronización ni transferencia GPG en esta entrega.

Auditoría del coordinador corrigió dos casos de cierre: el relay envía cierre
normal 1000, y Android separa la vida del DataChannel de la señalización,
permitiendo también cierre normal después de answer antes de su callback OPEN.
La espera de apertura conserva su deadline. Se admiten los raddr/rport
redactados de ICE (unspecified con 0/9 para candidatos no host), sin relajar
la validación de la dirección destino. mDNS no sustituye una ruta Internet
ya autenticada. Se conserva una sola ruta durable por peer; aún no hay fallback
automático simultáneo entre LAN e Internet para el mismo peer.

Evidencia a esta altura:

- Desktop: cargo fmt --all --check y cargo clippy --workspace --all-targets
  -- -D warnings correctos. cargo test --workspace: 301 tests, cero fallos ni
  ignorados. Incluye seis casos nuevos de transporte Internet y tres de routing;
  no simulan una conexión ICE real por Internet.
- Android: just check test build correcto; lintDebug y 44 tests JVM sin fallos.
  Un fallo interno inicial UAST/FIR de lint no se reprodujo en el gate final.
- Relay: formato/Clippy y seis tests de contrato satisfactorios; release compilado
  y desplegado. HTTPS público y WebSocket público con TLS válido comprobados:
  ready en ambos roles, intercambio sintético completo, cierre 1000 y reutilización
  de sala. Esto comprueba señalización, no una sesión Noise entre redes.
- Al crear DNS, el resolver VPN del Desktop conservó NXDOMAIN; Cloudflare y Google
  ya devolvían el registro. La comprobación pública usó resolución por proceso
  con SNI/certificado originales. No se alteraron VPN, hosts ni TLS de las apps.
  Android sí resolvió el dominio normalmente. Se espera expiración de caché local.
- El plan original y esquema Protobuf mantienen los hashes anteriores y son
  idénticos entre Desktop y Android.

TURN no está desplegado. Falta prueba real Desktop/Samsung en redes distintas,
selección ICE y recuperación remota; no declarar aceptada toda fase 6 ni seguridad
de producción por pasar las suites locales. La revisión independiente continúa
pausada. [Operación y retirada del relay](../../../kryptopass-relay/OPERATIONS.es.md).


Cierre de instalación de esta entrega: Desktop pasó `just fmt-qml`, `just lint`
y `just smoke` con el binario nuevo; se abrió el mismo perfil aislado preservado.
Android pasó de nuevo `just check test build` después del ajuste de preferencia
de rutas. `just test-internet R5CW11Z9WVM` instaló APK principal y de pruebas con
install -r y ejecutó runner filtrado directo: OK (12 tests), seis Internet,
cuatro recovery y dos trust ausente/olvidado. Los perfiles de test son únicos
instrumented-test-*; no se usó connectedDebugAndroidTest, uninstall ni pm clear.
Los hashes del estado público local/trust Android y del trust Desktop coinciden
antes y después. Se conserva un peer autorizado en cada app. Se abrió Android
en Dispositivos. Estas pruebas no cubren cámara/Compose ni una conexión WAN real.


Prueba manual posterior del 2026-10-18, 14:18–14:23 America/Caracas:
se creó otra vinculación LAN con SAS y ambos quedaron conectados. Desktop
registró connected_devices=1 a las 18:18:30 UTC y 0 a las 18:19:22 UTC;
Android registró fallo del canal y luego búsquedas NSD sin respuesta/reintentos
agotados. Se comprobó que Desktop no tenía rutas Internet guardadas y Android
solo tenía routing LAN habilitado. Esta prueba no ejercitó el relay ni prueba
un fallo ICE por Internet. Hace falta establecer primero la ruta kpnet1 para
probar el paso Wi-Fi → datos móviles con el contrato actual de ruta única.
El DNS normal del Desktop ya resolvió signal.kryptopass.org y HTTPS /healthz
respondió correctamente, sin override, tras caducar la respuesta negativa VPN.


Diagnóstico de los intentos Internet 2026-10-18 14:25 y 14:27 America/Caracas:
la oferta llegó a Desktop por relay WSS, pero falló `offer_sdp` antes de abrir
WebRTC/Noise. El coordinador identificó que Internet rechazaba el loopback del
campo de metadatos o= usado por WebRTC nativo; los candidatos seguían teniendo
su validación independiente. Android también habilitaba candidatos ICE TCP,
incompatibles con la política UDP del adaptador Rust.

Se corrige en kp-lan admitiendo el placeholder loopback solo en o=, manteniendo
el rechazo en destinos candidatos Internet y c=. Android deshabilita candidatos
ICE TCP y los excluye del offer; normaliza solo o=/c= del offer local Internet
a IN IP4 0.0.0.0 conservando ID/versión y los candidatos permitidos. No normaliza
answers remotos ni amplía los destinos permitidos. Referencia JSEP RFC9429 §5.2.1.
TURN con transporte al servidor TCP mantiene su configuración independiente.
La etiqueta de log compartida cambia a WebRTC negotiation failed para distinguir
transporte de la política LAN/Internet.

Cinco regresiones privadas nuevas del parser Rust pasan, incluyendo origen
loopback/unspecified, raddr redactado, rechazo de destinos loopback/TCP/multicast/
documentación, rechazo audio/video y conservación de LAN privada. También pasan
las dos pruebas de resume LAN y seis de transporte relay (13 tests kp-lan), fmt
global y Clippy del paquete con all-targets y warnings denegados. Esto todavía
no prueba que el enlace entre redes supere ICE; falta repetir en apps actualizadas.


Entrega del ajuste SDP: Desktop recompilado y relanzado con el mismo perfil;
Android pasó just check test build (lint y 44 pruebas JVM) y se actualizó mediante
install -r. Se añadieron cuatro pruebas instrumentadas sin sockets, identidad
ni PeerConnection: filtrado TCP/CGNAT/loopback local conservando UDP, campos o=/c=
normalizados conservando ID/versión, rechazo de ofertas sin candidatos admitidos,
rechazo de TCP en answer y conservación de política LAN. Se corrigió un fixture
que usaba un guion bajo en rport; se recompiló y repitió la suite tras el ajuste.
just test-internet con runner filtrado directo terminó OK (16 tests) en Samsung:
cuatro SDP, seis bootstrap/migración Internet, cuatro recovery y dos trust.
Los hashes públicos de identidad/trust Android y trust Desktop se conservaron.
No se borró la vinculación ni se desactivó TLS o pinning. Prueba WAN real aún
pendiente de repetir con el nuevo binario y APK. El USB intermitente se recuperó
tras cambiar puerto/cable para completar instalación y runner.


Siguiente intento a las 14:42 America/Caracas: Desktop aceptó offer y envió
answer, pero Android terminó REMOTE_ANSWER IO. Se identificó otra asimetría:
Rust podía anunciar host IPv6 ULA y Android rechazaba todo answer al verlo.
Se añade opt-in explícito allowPrivateIpv6, únicamente para host y metadatos
raddr; srflx/prflx/relay siguen exigiendo destino global, y loopback/link-local
siguen rechazados. Se añaden motivos estáticos candidate_policy y fallo de
setRemoteDescription sin texto SDP/IP/credenciales/errores del SDK.

Lint, 44 pruebas JVM y build Android pasan de nuevo. Se añadió una quinta
regresión SDP que acepta host ULA y rechaza ULA como destino no host, loopback
y link-local. just test-internet instalado in situ terminó OK (17 tests).
Identidad/trust públicos Android coinciden con el snapshot anterior. Se abrió
la app actualizada. El estado del sistema mostraba default CELLULAR validado
en el intento anterior; se solicita volver a Wi-Fi para separar prueba inicial
y cambio posterior a datos. Aún no se declara enlace WAN completo.


Primera conexión WAN real verificada el 2026-10-18 a las 14:46:44
America/Caracas (18:46:44 UTC), después del ajuste ULA. El usuario confirmó
Conectado en ambas. Desktop aceptó offer, envió answer y abrió DataChannel;
registró connected_devices=1 desde las 18:46:44 y lo mantuvo al menos hasta
las 18:47:28 UTC. Android registró ICE local=srflx, remote=prflx, familia IPv4,
seguido de handshake, verificación de identidad y RECONNECTED. No hubo nuevo SAS.

La comprobación del sistema Android mostró default CELLULAR validado y Wi-Fi
radio deshabilitado, sin conexión Wi-Fi. Por tanto esta evidencia sí corresponde
a un enlace con datos móviles, además del relay WSS y el canal Noise. El USB
se usa para ADB/logs. Desktop tiene una ruta Internet persistida y Android tiene
la ruta Internet enabled=true. Esto verifica un recorrido directo específico
con STUN; no demuestra cobertura de todos los NAT ni un TURN operativo.
Se solicita ahora alternar Wi-Fi/datos para verificar recuperación sin QR.


## Confirmación posterior del usuario — registrada el 2026-10-19

El usuario respondió «Se recuperó en ambos» a la prueba solicitada de alternar
Wi-Fi y datos móviles, manteniendo las apps abiertas y sin otro QR. Se registra
como prueba manual satisfactoria de recuperación en ambos cambios para estos
dispositivos y redes. La conexión WAN previa sí contó con evidencia de logs y
estado CELLULAR/Wi-Fi apagado; esta confirmación posterior no dispone de una
correlación nueva de logs en la sesión actual (los archivos temporales de la
sesión anterior ya no están disponibles). No se presenta como matriz completa
de NAT, reinicios, segundo plano o TURN.

Siguiente cierre propuesto de fase 6: TURN operativo como respaldo con
credenciales temporales y prueba forzada de candidato relay; verificar reinicios
de apps/relay y desconexión/olvido; preparar selección LAN/Internet sin pedir al
usuario conocer el transporte. Cloudflare Tunnel cubre señalización WSS, no
ese respaldo WebRTC. Después, fase 4: motor de revisiones firmadas y sincronización
de objetos cifrados con SQLite, idempotencia, conflictos y borrados persistentes.
La bóveda/OpenPGP real y transferencia de claves privadas conservan sus puertas
independientes. La revisión de seguridad independiente sigue pausada.


## TURN operativo — 2026-10-19

Cierre del respaldo TURN solicitado: emisor HTTPS separado en kryptopass-relay,
Cloudflare Realtime con credenciales temporales de una hora, petición Ed25519
firmada por la identidad existente y lista de acceso independiente de trust.
Se provisionaron administrativamente las dos identidades públicas actuales.
El token del proveedor permanece fuera de Git en un archivo 0600; no se añade
a la APK, QR ni señalización. Contrato y vector común:
[TURN credentials v1](turn-credentials-v1.md).

Cliente Rust y Kotlin integrados en pairing/reconexión Internet y recuperación.
LAN conserva su flujo sin fetch TURN. Caché en memoria; modo normal conserva
STUN/directo si falla el emisor. El modo de prueba Relay exige relay y no
permite fallback. Se corrigió una espera indefinida de gathering del SDK en
interfaces/servidores sin respuesta mediante snapshot real validado y ventana
máxima diez segundos; no se cambió Noise, SAS, pinning o trust.

Pruebas finales: fmt global, Clippy workspace/all-targets con warnings denegados,
319 tests Rust aprobados y un smoke live omitido por defecto, ejecutado aparte
contra Cloudflare con éxito. La regresión real local envía Allocate a un socket
silencioso: All abre canal directo con datos en ambos sentidos; Relay falla
acotado. Pasa con el arreglo (10.42s) y falla al restaurar temporalmente la espera
anterior (25.01s). Producto corregido repuesto al terminar el control.
QML lint y arranque offscreen limpios. Relay: fmt, Clippy, 24 tests y build release.
Android: lint/build, 44 tests JVM, 7 tests TURN instrumentados y 17 regresiones
Internet/recovery/trust en Samsung, sin borrar datos.

Prueba real Desktop/Samsung a las 20:59 America/Caracas: relay/relay IPv4 bajo
política forzada, DataChannel, Noise y RECONNECTED sin QR ni SAS nuevos. También
se observó una recuperación automática después de un corte. A las 21:00 se
restauró modo normal en ambos; conexión relay/prflx con default CELLULAR validado
y Wi-Fi apagada, mantenida más de dos minutos. Al volver a Wi-Fi, default WIFI
validado y conexión mantenida. Trust Android coincide con el snapshot previo a
la instalación; no se regeneraron identidades.

Apps abiertas en modo normal, TURN disponible como respaldo. El lanzador local
Desktop de desarrollo quedó configurado con KP_TURN_BROKER_ORIGIN, sin la opción
relay-only. Android conserva configuración pública privada relay_only=false.
La receta install-dev-desktop regenera ese lanzador y podría quitar el prefijo:
se documenta cómo reponer la configuración; la superficie persistente de UI y
selección LAN/Internet automática son el siguiente paso.

[Evidencia detallada y límites](turn-functional-evidence-2026-10-19.md).
No se declara terminada toda la fase 6: faltan rotación en vivo para sesiones
largas, TURN TCP/TLS en Desktop, mayor matriz de NAT/reinicios/segundo plano,
provisionamiento público y despliegue independiente del PC. La revisión de
seguridad independiente sigue pausada. Sincronización/OpenPGP siguen pendientes.


## Ruta activa en las pantallas — 2026-10-19

Petición del usuario: reflejar el transporte realmente usado, con campos breves
y separados. Se presentan Transporte (LAN, Directo o TURN) y Red (IPv4, IPv6 o
IPv4 / IPv6), sin concatenar valores con puntos ni explicaciones en la fila.
La observación proviene del par ICE seleccionado, no del modo configurado.
Quitado el texto fijo Red local de las conexiones reales de Android.

Rust expone metadata opcional del transporte, la reenvía por LabTransport y
la publica solo para la generación conectada. Kotlin consulta getStats de forma
asíncrona, con caché acotada y entrega para el dispositivo conectado vigente.
No se leen/escriben frames Noise para observar la ruta. Errores de diagnóstico
no conceden confianza ni terminan la sesión; los estados no conectados limpian
los valores anteriores. [Contrato y APIs](connection-path-ui-v1.md).

Evidencia inicial de conexión real: Android mostró el par host/host IPv4;
Desktop actualizado publicó Local/Ipv4 y Connected el 2026-10-19 a las 21:30:46
America/Caracas. Se conservó exactamente el archivo trust Android previo a
la actualización. Ambas apps se instalaron/abrieron sin regenerar identidad. La lectura de UI
Android confirmó después los campos separados Transporte: LAN y Red: IPv4
en un dispositivo Connected; Desktop conservó Local/Ipv4 durante más de
un minuto sin cerrar el canal por las consultas de diagnóstico.

Pruebas: workspace Rust 319 aprobadas, 0 fallidas y 1 smoke live omitido por
defecto (el smoke TURN real se ejecutó en el hito anterior). Android lint y
assembleDebug pasan; app/core-protocol suman 36 pruebas JVM satisfactorias.
La suite completa JVM tuvo ejecuciones previas con 44 aprobadas, pero las
últimas mostraron intermitencia en authenticatedRemoteCancelCannotCreateTrust
y localRejectAndLocalCancellationDoNotPersistTrust. El transporte simulado
LabMemoryLink elimina frames pendientes al cerrar; el diagnóstico inicial
es una carrera con el Abort/Confirmation y el cierre del emisor. Esa
ejecución completa no estaba en verde; la corrección posterior se registra
en el cierre de cancelación y recuperación de este documento.
No se alteraron ni relajaron esos tests para esta UI. Revisión independiente
de seguridad todavía pausada.

Cierre de UI: formato Rust/QML, Clippy all-targets con -D warnings, QML lint,
build y arranque offscreen limpios para los campos finales separados. Apps
abiertas en modo normal, sin forzar TURN. Sin cambios de formato de protocolo.


## Cancelación estable y recuperación comprobada — 2026-10-19

Resuelta la intermitencia JVM: el transporte de tests eliminaba confirmaciones
aceptadas al cerrar/cancelar. Se corrigió su drenaje y se añadieron siete
regresiones sin relajar pruebas ni modificar el pairing de producto. Auditoría
del agente principal: separación de condiciones para barreras y datos, evitando
despertares mutuos sin progreso. Control negativo satisfactorio al reponer
temporalmente clear(); fixture correcta restaurada. Diez ejecuciones seguidas
de pairing pasan; suite completa JVM: 51 sin fallos. Android lint/build pasan.

Comprobado en Desktop y Samsung: corte completo, regreso de Wi-Fi, reinicio de
Desktop, reinicio rápido Android, parada del relay con canal abierto, desconexión
humana, persistencia de esa decisión al reabrir/cambiar de red y reconexión
manual sin QR/SAS nuevos. Seis regresiones Rust de lifecycle/routing/reset y
seis pruebas Android instrumentadas de metadatos/trust pasan.

Los tiempos de detección pueden llegar a unos 40s; reinicio Android necesitó
un reintento al seguir activo el canal anterior en Desktop. No se interpreta
ese retardo como pérdida de confianza ni se vuelve a pedir pairing. Matriz,
horarios y límites en [evidencia de fiabilidad](connection-reliability-evidence-2026-10-19.md).

Cierre real: Wi-Fi → datos a las 21:49:16 recuperó TURN a las 21:50:03 sin QR;
ambas apps quedaron conectadas y los dos archivos trust conservaron su hash
inicial. Se restauraron Wi-Fi apagada y datos activados como al inicio. El
SDK Android no entregó las dos familias en el último par y la UI mostró Red: —;
Desktop sí observó IPv4. No se deduce una familia de la configuración ni del peer.


## Diagnóstico de recuperaciones lentas — 2026-10-20

La mayor demora medida se concentra antes de abrir el canal: heartbeat de 10s
y pong de 30s, sesión anterior que bloquea aceptar otra del mismo peer y una
espera RESUME_READY que puede terminar justo antes de liberar el peer. En el
cambio Wi-Fi/datos de 47s, aceptar oferta→DataChannel tomó 1.64s y activar la
sesión autenticada 0.68s. El monitor de red tampoco despierta el backoff del
runtime que ya está recuperándose. [Análisis, cronología y ajustes](recovery-latency-analysis-2026-10-20.md).
Diagnóstico por lectura de código y logs existentes; optimización pendiente
de implementación y medición. No se modificaron tiempos ni criptografía.


## Recuperación acelerada y VPN — 2026-10-20

Aplicado ping cada 3s/pong hasta 6s con Hello inicial 30s independiente. Desktop deja de
notificar ProtocolError por cortes de transporte/heartbeat. Android sondea ante
cambios de red y despierta backoff mediante revisiones; pausa rutas Internet
sin red y conserva los límites de 5 intentos/5min y la desconexión humana.
La observación física adicional permite detectar cortes con VPN presentes sin
cambiar el enrutamiento de la app ni desactivar esas VPN.

Pruebas Rust workspace, Clippy -D warnings, formato, QML lint y smoke pasan.
Android lint/test/build pasan; 56 tests JVM y seis instrumentados en perfiles
separados, sin borrar datos. Cuatro regresiones nuevas Rust usan Noise real y
reloj pausado; cinco Kotlin cubren la señal concurrente de recuperación.

Mediciones Samsung/Desktop: Wi-Fi→datos 11.6s (antes 47s), reinicio Android 14.9s
(antes unos 44s), regreso tras corte completo 13.1s. En el corte de 20s no se
crearon nuevos intentos/configuraciones ICE. Desconectar persiste al reabrir;
Reconectar manual vuelve sin QR/SAS. Trust conserva los hashes iniciales.
Son muestras de este entorno; el socket inicial puede seguir esperando 10s si
la ruta Internet/VPN todavía no está lista. Mayor consumo por heartbeat de 3s,
segundo plano y revisión independiente siguen pendientes.

[Implementación, cronología, pruebas y límites](fast-recovery-evidence-2026-10-20.md).
La sincronización real de bóveda/OpenPGP aún no está implementada. WorkManager
se evaluará después del motor idempotente de revisiones cifradas; no se agregó
worker ni servicio Android en este hito. El diseño futuro está en
`docs/background-sync-evaluation.md` del repositorio Android.


## Bóveda local Android y PGPainless — 2026-10-21

Petición posterior: conectar la bóveda real Android con OpenPGP y preparar el
recorrido que reutilizará la sincronización. Implementación Kotlin/JVM con
PGPainless 2.0.4 y Bouncy Castle 1.86, almacén Keystore/biometría existente,
SQLite de ciphertext y primeras operaciones reales de accesos/notas.
Las pantallas de Bóveda/Claves dejan de presentar fixtures como datos guardados.
No se incorpora transferencia privada por red ni se sustituye GnuPG Desktop.

La interoperabilidad criptográfica con GnuPG 2.4.9 pasó seis tests JVM,
incluyendo RSA y Ed25519/cv25519 en ambos sentidos. La primera ejecución
instrumentada Samsung detectó fallos SQLite y un error de normalización
de excepciones de parsing; la puerta del almacenamiento aún no está cerrada.
Se registrarán abajo las correcciones y la ejecución final.
El ledger firmado de revisiones, conflictos y sincronización sigue pendiente;
compilar mensajes Sync no equivale a implementar ese motor.

Cierre posterior de esta base local: 62 tests JVM satisfactorios y diez
pruebas instrumentadas satisfactorias en Samsung, incluido cifrado y descifrado
PGPainless real sobre ART, SQLite/CAS y reapertura. Se corrigieron
android_metadata, los permisos 0660 que impone SQLiteOpenHelper y las
excepciones de parsing. El trust store normal conserva su hash.
Las pruebas del almacén usan proveedor AEAD aislado y no validan biometría
o hardware Keystore de producción.

Ajuste del usuario: recibir la clave desde Desktop con autorización es el
flujo principal; importar desde archivo queda en una pantalla Android dedicada.
Contrato del siguiente hito: [provisionamiento](key-provisioning-flow.md).
Aún no hay envío de claves por red. Tras reconectar USB, la APK final con
pantalla dedicada se instaló conservando datos; las diez pruebas instrumentadas
volvieron a pasar (2,554 s) y el trust store normal conservó su hash.
`am start -W` abrió `KEY_IMPORT` en frío (697 ms), con título y selector de
archivo visibles. `just verify-local-vault` finalizó correctamente tras el
ajuste (1 min 27 s): 62 tests JVM, lint/build debug y compilación Kotlin release.
No se automatizaron importaciones reales ni biometría. El ledger firmado y el
intercambio Sync siguen pendientes.

## Prioridad del transporte — 2026-10-21

El usuario pidió analizar ICE/mDNS/VPN antes de continuar el provisionamiento
sintético. Esa implementación está parcial y sus agentes detenidos; no se ha
habilitado ni instalado envío de claves. El log acredita una espera de gathering
de unos 11 s y una caída `PingTimeout` posterior a autenticar. LAN pura ya usa
cero servidores STUN/TURN; no se aceptan como hechos todas las conclusiones de
los análisis externos. Se recomienda cerrar fiabilidad/latencia y retomar después
la transferencia sintética. [Evidencia y orden recomendado](transport-priority-review-2026-10-21.md).
No se cambió el transporte durante esta revisión; seguridad independiente pausada.

Correlación posterior con log completo y ADB: los dos primeros Answer llegaron
4,075 s y 2,857 s después del timeout Android. El PingTimeout siguió a la muerte
del proceso Android por `remove task`, y luego hay al menos 6 min 53 s conectados.
La prioridad comprobada es la demora de negociación y sus plazos; esta caída no
demuestra un fallo espontáneo de VPN/Noise. Ver el agregado del mismo análisis.

El usuario aclaró que usar VPN expresa una preferencia de privacidad. La revisión
local detecta que Internet agrega otras interfaces a ICE y puede anunciar IP
física en SDP aunque la ruta final use VPN. No se ha medido un bypass de tráfico;
el transporte actual no debe presentarse como protección contra fugas de IP.
Se prioriza [política de privacidad de red](network-privacy-policy-v1.md), aún
propuesta, antes de optimizar Trickle ICE o reanudar provisionamiento.


## Recuperación y política de rutas — 2026-10-21

Se revisó el árbol después de los ajustes externos de compilación. Los fallos
funcionales abordados son la preferencia pegada a una ruta WAN guardada, el
intento que seguía esperando tras cambiar de red y la invalidación por datos
transitorios del Wi-Fi. La recuperación debe elegir una LAN disponible y
permitida, mantener la ruta WAN autenticada como respaldo y crear Noise nuevo.
Un cambio real de red/política invalida operaciones previas; variar RSSI/ancho de
banda no cambia por sí solo la generación. La carga local de identidad y las
operaciones de mantenimiento no se cancelan por notificaciones de red.

Desktop ya restringe ICE de Internet a la dirección seleccionada por el sistema;
Android captura el Network y enlaza DNS/señalización/broker, con restricción del
tipo de adaptador nativo. Los controles de privacidad son persistentes y se
validan en backend. Solo TURN bloquea LAN y restringe únicamente nuestro extremo
ICE; no exige candidatos relay al remoto. Los avisos de paquetes conocidos se
resumen en Desktop sin sus direcciones, preservando fallos de autenticación.

Límites: Exigir VPN no está disponible sin cobertura verificable y permanece
bloqueado; Android también bloquea Internet con VPN efectiva no verificable.
NSD con excepción LAN no prueba confinamiento a una interfaz. No se implementó
Trickle ICE ni se certificó ausencia de fugas. No se habilitó sincronización ni
transferencia OpenPGP. Ver `network-privacy-policy-v1.md` para el contrato y sus
límites. La revisión de seguridad independiente sigue pendiente.

Verificación reproducible: Desktop `just verify`, `just smoke`; Android
`just verify-network-privacy` y `just test-network-privacy <serial>`. Este último
instala sin limpiar datos y usa contextos/perfiles de prueba aislados. Los
resultados de la ejecución se registran debajo una vez terminada la puerta.


### Evidencia Android de esta ejecución

`just verify-network-privacy` terminó correctamente: 33 tests JVM de app,
22 de core-protocol y 15 de pairing-lab, lint y builds debug/instrumentación,
además de compilación Kotlin release. `just test-network-privacy R5CW11Z9WVM`
instaló ambas APK sin limpiar datos y terminó con **19 tests, cero fallos** en el
Samsung. Los tests de política usan preferencias con un namespace UUID y rutas
sintéticas; no cambian VPN, Wi-Fi, confianza ni la bóveda del perfil normal.
El test que construye IpPrefix se limita a API33+, los demás conservan API28.
El hash del archivo normal de confianza se mantuvo idéntico tras las pruebas.

La recuperación real encontró una marca persistente de desconexión manual y la
respetó. Se pulsó Reconectar desde la UI para iniciar el ensayo autorizado.
El primer intento esperó RESUME_READY mientras Desktop no se ejecutaba. Tras
abrir Desktop, Android completó la reconexión con la confianza existente:
20:19:45 hora local (2026-10-22 00:19:45 UTC), ruta Internet con candidato local
relay, seguida de latidos continuos por más de 45 segundos. No hubo QR ni SAS.
Este ensayo no demuestra todavía el cambio real VPN→LAN: no se modificó la VPN
del sistema. La comprobación final después de recompilar Desktop sigue abajo.


### Puertas finales y reinicio Android

Desktop: **`just verify smoke` terminó con exit 0** antes del último ajuste de preservación de política LAN.
Formato Rust/C++/QML, check, Clippy con `-D warnings`, lint QML, tests nativos,
259 pruebas QML, 347 tests Rust (cero fallos, un smoke TURN opt-in ignorado),
13 pruebas de empaquetado, metadatos, traducciones y licencias pasaron.
El arranque offscreen del ejecutable final fue limpio. Se actualizó el catálogo
por las nuevas cadenas y se anotó la licencia de los fixtures sintéticos.

Android: el gate final combinado de verificación e instalación volvió a
terminar con exit0 y **19/19 tests instrumentados**. Después se cerró el proceso
Android y se abrió de nuevo sin tocar la vinculación: retomó automáticamente
la sesión por Internet en ~14.5s (intento ~13.9s), sin QR/SAS ni regenerar claves.
La negociación ICE consumió ~10.8s de ese intento; Trickle ICE y esa latencia
siguen pendientes de optimización. Se mantuvo conectado hasta el reinicio
controlado de Desktop del siguiente ensayo.

Corrección final Desktop: crear una invitación WAN o cambiar privacidad ya no
fija como LAN la dirección temporal del sistema. Una dirección LAN configurada
que deja de estar asignada da paso únicamente a la fuente actual elegida por el
SO, nunca a la primera interfaz disponible. Abrir una operación con un archivo
de política corrupto bloquea, sin sobrescribirlo con una política de UI obsoleta.


### Recuperación real con Desktop definitivo y corte Wi-Fi

El Desktop recompilado se reinició a 2026-10-22 00:24:36 UTC. Android detectó
la pérdida a 00:24:43 y volvió a RECONNECTED a 00:24:50.896: ~15s desde el
cierre, con intento de transporte/Noise de ~5.4s. Desktop confirmó Hello
mutuamente autenticado y `connected_devices=1`, ruta TURN e IPv4.

Se cortó únicamente la Wi-Fi del Samsung durante ocho segundos y se restauró
su estado anterior. No se modificaron la VPN ni el firewall del PC, el modo
avión ni los datos móviles del teléfono. Restauración solicitada 00:26:11.543,
red disponible 00:26:15.491, RECONNECTED 00:26:23.681: ~12.1s desde activar
Wi-Fi y ~8.2s desde disponibilidad de red. El primer intento corto se canceló
al cambiar de nuevo la generación durante la configuración de IP/DNS; el
siguiente usó una captura nueva y se autenticó correctamente. Ambas apps
permanecieron conectadas más de 50s, con latidos y UI Android «Conectado».
Los hashes de los archivos normales de confianza de ambas apps permanecieron
idénticos. No hubo QR, SAS, borrado de perfiles ni transferencia OpenPGP.

Queda pendiente comprobar físicamente VPN apagada→LAN en esta instalación:
la VPN del sistema se ha dejado intacta. Las pruebas sintéticas sí cubren el
cambio de generación, elección de IP nueva y rechazo de IP ausente/no asignada.
La restricción VPN verificable, la captura de tráfico para fugas y la revisión
independiente siguen pendientes; no se presenta como garantía de producción.

## Contrato de sincronización preparado — 2026-10-22

Se retoma el plan original con el ledger Rust aislado de fase 4. Android recibe
los mismos mensajes `SyncRevision`/`SyncRevisionBatch`, el hash del esquema,
el contrato [sync-model.md](sync-model.md) y dos vectores sintéticos de firma
y orden de padres en `fixtures/sync/`. `just check-protocol` pasa: generación
Kotlin y **22 tests, cero fallos** con el esquema final compartido.

Esto no implementa todavía el ledger Kotlin ni activa mensajes Sync en las
sesiones de la app. Tampoco migra SQLite, añade WorkManager ni transfiere claves.
El siguiente recorrido está en [sync-kotlin-next-step.md](sync-kotlin-next-step.md).
La revisión independiente continúa pausada.


## Fase 4 — ledger Kotlin y SQLite comprobados — 2026-10-22

`sync-core` ya reproduce el modelo firmado de Rust y sus vectores canónicos.
Incluye conflictos/tombstones, CAS, lotes atómicos, reconciliación idempotente,
store en memoria y adaptador SQLite Android en una carpeta privada separada.
Reutiliza identidades/trust mediante puertos y adaptadores debug sin exportar
claves. No migra la bóveda actual ni activa handlers de Sync en la sesión.

Puertas finales: `just verify-sync` **BUILD SUCCESSFUL**, con **101 tests JVM
aprobados**, lint, APK debug/test y compilación Kotlin release. El núcleo aporta
21 tests activos; `just verify-sync-interop` ejecutó aparte **3/3 tests reales
Rust ↔ Kotlin**, sin omitir. `just test-sync-storage emulator-5580` pasó **7/7
instrumentados**, incluidos 2 MiB/CursorWindow, reopen, rollback y CAS concurrente.
El emulador fue temporal/read-only y se cerró; no se instaló en el Samsung.

Faltan negociación de vault/autores, dispatcher Noise y adaptación de las
bóvedas reales. No hay sincronización de credenciales de usuario, Worker ni
transferencia de claves privadas. Revisión independiente aún pausada.
[API](sync-kotlin-api-v1.md), [evidencia y límites](sync-kotlin-evidence-2026-10-22.md),
[siguiente integración](sync-kotlin-next-step.md).

## Suite completa en emulador y regresión de latidos — 2026-10-22

`just test-emulator emulator-5580` pasó **57/57 instrumentados** en API36/x86_64,
incluyendo el nuevo recorrido Noise/SAS, aprobaciones independientes, trust
SQLite reabierto, reconexión sin SAS y ping/pong/cierre cifrados. Otro recorrido
nuevo usa dos ledgers SQLite Android y ciphertext PGPainless sintético para
probar conflictos offline, resolución, tombstones, replay, reintento y reapertura.
La instancia fue temporal/read-only; no se instaló en el Samsung. La app abrió
tras force-stop y el buffer de crashes quedó vacío.

Se encontró y corrigió un defecto real del codec: los selectores internos de
puerto y nonce compartían valor y rechazaban nonces mayores que 65535. Ahora son
únicos, con cuatro tests de regresión para uint64, puertos y motivos de cierre.
No se modificó el formato público. La receta antigua de interoperabilidad de
pairing tenía una clase ausente y podía pasar como NO-SOURCE: ahora exige casos
y ejecuta un test Kotlin ↔ host Rust real con SAS, pinning y reconexión.

Resultado final: **105 tests JVM normales aprobados**, **3/3 interop Sync** y
**1/1 interop pairing**, cero fallos. `just verify-sync` pasó compilación debug,
instrumentación, Kotlin release y lint (0 errores, 130 advertencias del proyecto).
`test-backend` y las tareas opt-in fuerzan reejecución de los tests.

Los recorridos Sync siguen aislados del transporte y de las bóvedas de usuario.
No se prueba aquí una sesión Sync Desktop ↔ Android por WebRTC, cambios físicos
de red, cámara QR ni biometría hardware. Dispatcher Noise, negociación de vault
y adaptación de bóvedas siguen pendientes; revisión independiente pausada.
[Evidencia y comandos](emulator-validation-2026-10-22.md).

## Fase 4 — Sync negociado en el owner Noise — 2026-10-22

`SyncSession` ya ejecuta una ronda sobre la secuencia autenticada existente:
capacidad bilateral, binding vault/device/huella, snapshots, ancestros, lotes,
fragmentación, commit y ACK tras SQLite. El owner debug admite un binding local
explícito por dispositivo autorizado; lo normal sigue anunciando sync_version=0.
No configura la bóveda del usuario ni importa confianza desde mensajes.

Puertas: **119 JVM normales aprobados**, más **5 opt-in de interop** (3 revisión,
1 ronda Sync Kotlin ↔ Rust y 1 pairing Kotlin ↔ Snow). Build/lint/release Kotlin
pasan con 0 errores y 130 advertencias de lint del proyecto. En el emulador
API36 temporal/read-only pasó la suite completa **58/58**, incluido el nuevo
ensayo de corte tras fragmentos, reapertura, reintento idempotente, conflicto
offline y tombstone persistente. Arranque sin crash; no se tocó el Samsung.
Desktop pasó formato, Clippy y 100 tests de los crates P2P afectados, incluido
Sync por Noise real manteniendo latidos durante una transferencia de 2 MiB.

Queda adaptar/migrar las bóvedas reales con escritura atómica, configurar el
vault ID/autores, guardar recibos por peer y programar nuevas rondas. No se
acredita Sync completo entre las apps por WebRTC ni segundo plano/Worker.
Las claves privadas reales y revisión independiente siguen pausadas.
[API y estados](sync-session-v1.md), [evidencia](sync-session-evidence-2026-10-22.md).

## Estado visible después de vincular — 2026-10-22

En el emulador del usuario `emulator-5554`, los logs de la app mostraron Noise,
SAS aprobado, guardado de confianza, reconexión y latidos posteriores. Esto
confirma la conexión de ese intento, no la sincronización de la bóveda.

La pantalla sin clave OpenPGP enviaba al usuario a Dispositivos «para continuar»,
aunque allí no existe todavía una operación disponible para provisionar su
bóveda. Se eliminó esa indicación: muestra conexión y configuración de bóveda
como estados distintos, ofrece la importación local existente como acción
principal y conserva Dispositivos como navegación secundaria. Ambas pantallas
aclaran que la sincronización de bóveda aún no está disponible en la app.
No se habilitó transferencia privada ni se cambió confianza, claves o política
de red. La captura del emulador permanece protegida por FLAG_SECURE.

Comprobación: `just build` aprobado; `just install emulator-5554` instaló con
`-r -d`, conservando los datos. MainActivity abrió sin crash registrado del
nuevo proceso y la jerarquía de UI muestra los nuevos textos y acciones.
No se repitieron las suites del motor por este ajuste de presentación.

## Falso aviso de corrupción con el directorio Android estándar — 2026-10-22

El emulador habitual mostró «La clave o el almacenamiento no corresponden o
están dañados». `VaultCiphertextRepository` exigía 0700 incluso en la raíz
`Context.noBackupFilesDir`, que Android había creado legítimamente con 0771 y
UID/GID de la app. Fallaba antes de crear la base; los tests previos utilizaban
un directorio aislado 0700 y no reproducían esa condición de plataforma.

El preflight de directorio ahora exige dueño del UID de la app, acceso
completo del dueño y ausencia de lectura/escritura para otros; si concede
permisos al grupo, este debe ser el del UID de la app. Conserva el modo
del directorio gestionado por Android. Las bases y sidecars siguen requiriendo
archivos regulares del UID, 0600, límites y validación de esquema; no se rebajan
los controles de su contenido ni se borra/repara una base existente. La UI no
presenta la configuración de bóveda como lista si falló su carga inicial.

`just build` e instalación con conservación de datos pasaron. En
`emulator-5554` desapareció el aviso y se creó la base de bóveda con 0600.
No se regeneró la identidad de vinculación ni se leyó material privado.

Regresión separada de implementación: dos tests nuevos cubren 0771 con
persistencia/reapertura y BD 0600, y rechazo de 0777 sin modificar la BD previa.
`just test-local-vault emulator-5554` pasó **12/12**. Se conserva también la
compatibilidad con directorios 0700 sin acceso de grupo aunque Android les
asigne un GID de caché distinto; el fixture 0771 fija el grupo real de la app.
Los tests usan directorios y material sintéticos, no la bóveda del usuario.


## Bóveda Sync conectada y prueba Desktop/emulador — 2026-10-22

Se añadió `SyncedVaultRepository` sobre el ledger firmado: wrapper cifrado
compartido con Rust, CAS de heads, firmas Ed25519, ramas conservadas y tombstones.
`LocalVaultController` admite un binding explícito mientras está listo,
bloqueado e inactivo; no hace doble escritura ni retorna silenciosamente a la
SQLite heredada después de activar la nueva autoridad. La migración preflight
es atómica sobre destino vacío y conserva el origen. Tipos/historial/TOTP que
esta UI no puede editar se mantienen en lectura sin sobrescribir su contenido.
El wrapper exterior sigue siendo estricto aunque el contenido sea desconocido.

El recorrido DEBUG añade una bóveda aislada con clave sintética preinstalada y
valores fijos. Se activa para un Desktop ya autorizado y persiste el binding;
las sesiones sin opt-in siguen con Sync desactivado. «Sincronizar» reemplaza la
sesión por otra Noise sin revocar confianza, QR ni aprobación humana simulada.
El refresco pasivo no inactiva los botones ni pisa resultados posteriores.

Linux y `emulator-5554` intercambiaron dos credenciales y descifraron ciphertext
GnuPG/PGPainless en ambas direcciones. Con Desktop cerrado se editó una de ellas;
Android reinició/actualizó y siguió descifrando la revisión local. Al reabrir
Desktop llegó esa edición. Un borrado posterior se conservó en ambos y repetir
la ronda dejó 4 revisiones/2 heads, sin duplicados ni resurrección. No se
modificó la bóveda habitual, se automatizó aprobación SAS ni se usaron claves
privadas reales. La edición simultánea entre las dos apps no formó parte de
este recorrido; conflictos y CAS están cubiertos por pruebas aisladas.

`just verify-sync` pasó con 119 tests JVM normales y compilación/lint debug y
Kotlin release. Los tres casos interop de la tarea normal siguen opt-in; la
suite interop independiente no se volvió a correr en este bloque. Lint:
0 errores, 131 advertencias y una sugerencia. `just test-vault-sync emulator-5554`
pasó 20/20 y `just test-emulator emulator-5554` pasó 67/67, con contextos aislados
y actualización con `-r`. El último ajuste sólo de polling de UI volvió a pasar
`verify-sync`; se instaló y usó en la prueba offline y las rondas posteriores.
No se atribuye hardware biométrico a pruebas con proveedores falsos.

Faltan selección durable/migración de la bóveda habitual, rondas automáticas,
recibos por peer, resolución de conflictos y política de autores históricos
revocados. WorkManager, revisión independiente y transferencia de claves
privadas reales siguen pendientes. Ver [evidencia completa](vault-sync-evidence-2026-10-22.md),
[API de adaptadores](vault-sync-adapter-v1.md) y [cómo probar](synthetic-vault-sync-v1.md).


## Sync automático sobre la misma sesión — 2026-10-23

El owner Kotlin anuncia `sync_rounds_version=1` sólo con binding de ledger y
habilita rondas continuas tras negociación bilateral de esa capacidad y Sync v1.
El core sigue single-round por defecto. Un Hello tras COMPLETE inicia otro
snapshot; durante RUNNING sigue siendo un duplicado inválido. Se conserva la
misma Noise, DataChannel, secuencia y receptor. Solicitudes manuales se agrupan
sin reconectar; versiones anteriores conservan el fallback probado con Noise
nuevo. El panel muestra «Modo: automático» sólo en la sesión negociada.

La vigilancia acotada de COUNT distingue snapshot+inserciones únicas recibidas
de cambios locales, sin cargar el grafo completo dos veces por segundo sólo
para vigilarlo. Los cambios disparan nuevas rondas al terminar la actual, sin
eco de lo recibido; los objetos conservan firmas, trust, grafo y ACK posterior
al commit. Presupuesto 128 inicios/60 s, debounce local 1 s. No se crean trust,
ledgers ni claves por mensajes de red ni se desbloquea la bóveda automáticamente.

`just verify-sync` pasó con 125 JVM normales, debug/Kotlin release y lint sin
errores; el motor focalizado pasó 19 y `verify-sync-interop` pasó cuatro casos
Rust/Kotlin. La tarea normal omite sus tres casos opt-in de revisiones que la
receta dedicada sí ejecuta. `just test-emulator emulator-5554` pasó 67/67 con
instalación en el sitio y datos conservados. Desktop pasó la puerta completa:
406 Rust, 233 QML y formato/Clippy/nativo/meta.

En la prueba entre apps se propagaron automáticamente creación de Desktop,
edición/borrado desde Android y creación Android. Durante ese tramo no hubo
CONNECTING/RECONNECTED nuevos. Se detuvo Desktop, Android guardó otra edición
(11 frente a 10 revisiones), y reabrir Desktop bastó para entregar la pendiente
sin QR/SAS ni botón. Ambos terminaron en 12 revisiones/5 heads. Se conservó la
bóveda sintética existente y la bóveda habitual quedó sin cambios.

No es WorkManager ni ejecución garantizada con el proceso cerrado. Faltan
selección/migración de la bóveda habitual, recibos durables, UI de conflictos
y política de autores históricos revocados. Revisión independiente y claves
privadas reales siguen pendientes. Ver [contrato y APIs](sync-rounds-v1.md) y
[evidencia](sync-rounds-evidence-2026-10-23.md).

## Fixture OpenPGP local, sin material privado en Git — 2026-10-23

Por petición del usuario se retiraron el bloque privado sintético versionado en
Desktop y sus copias de assets y constantes Base64 en Android. La retirada del
archivo en el índice no limpia commits históricos: el bloque estuvo publicado
en Desktop (`8e261c0`). No se reescribieron ramas ni se realizó force-push.
El incidente de GitGuardian puede seguir señalando ese commit anterior.

Las builds debug preparan una fixture aleatoria GnuPG ed25519/cv25519 fuera del
repositorio, en `~/.cache/kryptopass/synthetic-sync-v1/` (override
`KP_SYNTHETIC_FIXTURE_DIR`). El manifiesto local fija fingerprint, SHA-256,
tamaño y contraseña de laboratorio; ambos extremos consumen esos metadatos en
vez de constantes privadas. Las herramientas idénticas de ambos repos permiten
compilar Android por separado. Caché 0700, archivos 0600, sin fallback ni
regeneración de una fixture corrupta. La fixture anterior fue migrada a ese
caché antes de retirarla, para conservar las revisiones del emulador.

`just prepare-synthetic-sync-fixture` prepara explícitamente la prueba. Android
empaqueta sus assets generados sólo en debug; se comprobó el resultado de
`mergeReleaseAssets`, sin clave ni manifiesto de la fixture. Los tests ahora
leen los assets generados o el manifiesto local. El escaneo de fuentes
versionables no encontró el bloque anterior ni su codificación Base64, y las
rutas antiguas quedan ignoradas en Git. No se alteraron claves reales,
identidades de pairing ni la bóveda habitual.

Verificación: `just verify-sync` Android aprobado (125 JVM normales, 3 opt-in
omitidos, compilación debug/release Kotlin y lint). `just test-emulator
emulator-5554` pasó 67/67, instalando con `-r` sin borrar datos. El emulador
se cerró durante el primer intento; se reabrió el mismo AVD sin wipe y el
segundo completó la suite. El generador pasó en `just test-packaging` (14
pruebas): generación independiente, staging idéntico, permisos, reutilización
y rechazo de corrupción sin sobrescritura. Desktop: formato/Clippy aprobados,
406 tests Rust y 233 QML aprobados, dos opt-in omitidos, puertas nativas aprobadas.
`just verify` terminó con error en translations-check por catálogo desactualizado;
se ejecutó `just translations` y la rama de metadatos repetida pasó. REUSE detectó
un bytecode Python local generado durante el desarrollo; se retiró ese artefacto
ignorado y `just licenses handbook` pasó. Ninguno de esos fallos afectó al
resultado de las suites Rust/QML. Las comprobaciones finales y registros están
en `/tmp/kryptopass-local-fixture-{desktop-gate,meta-gate,android-gate,emulator}.log`.

El intercambio de claves por red sigue pendiente de implementación: esta
limpieza no es una transferencia. Claves privadas reales y revisión
independiente mantienen sus puertas anteriores. Ver [preparación y prueba de
Sync](synthetic-vault-sync-v1.md) y [contrato de transferencia](synthetic-key-transfer-v1.md).


## 2026-10-23 — Separación visual de Bóveda y Claves

Bóveda deja de mostrar el panel provisional de preparación/conexión. Sin clave
presenta un estado vacío con acceso a Claves; con clave bloqueada solicita
desbloquear y con la bóveda abierta muestra elementos o papelera con estados
vacíos propios. Claves muestra su identidad local o la entrada a importación
desde archivo, que conserva su pantalla dedicada. Los errores de carga no se
presentan como una bóveda vacía. No se modificaron los componentes originales
de `VaultScreens.kt`, `KeyScreens.kt` ni `Components.kt`, ni el almacenamiento.

Validación: `just build` y `just check` aprobados. APK instalada con
`adb install --user 0 -r` en el Samsung USB, conservando datos; apertura
correcta y estado «Tu bóveda está vacía» visible mediante jerarquía UI.
No se probaron importación ni desbloqueo biométrico en esta modificación visual.


## 2026-10-23 — Diagnóstico de pairing por Internet y configuración TURN

El aviso inicial de «Sync» correspondía al emparejamiento por Internet, antes
de intercambiar revisiones. Android tenía `relay_only=true` en su política
local, pero faltaba `no_backup/turn-broker-v1.json`: `iceServers` lanzaba una
excepción antes de abrir el transporte. Se añadió el estado UI
`turn_unavailable`, se valida esta condición antes de crear WebRTC y se aplica
la unión de las restricciones TURN de política y configuración local al fetch.
Nunca se relaja «solo TURN» como recuperación automática. Los diagnósticos
registran categorías y ubicaciones de código, sin mensajes de excepción, SDP,
credenciales ni direcciones. Los cierres Android registran su motivo tipado.

El usuario eligió explícitamente directa cifrada con TURN de respaldo. Se
aplicó esa preferencia y se preparó la configuración pública del broker en
Android. La identidad Desktop actual no figuraba en el acceso TURN: se añadió
su clave pública exportada del perfil local existente, conservando entradas
anteriores, y se reinició únicamente el broker. El lanzador Desktop perdió el
prefijo `KP_TURN_BROKER_ORIGIN`: se restauró y el instalador de desarrollo
conserva ese prefijo conocido cuando reinstala una entrada propia existente.
No hay registro TURN público automático ni cambios al trust por el broker.

Comprobaciones: Android `just build` y `just check` aprobados, instalación
`-r --user 0` sin borrar datos; Desktop `just test-packaging` 14/14 y
`just install-dev-desktop` conservó la configuración. El primer intento
posterior llegó a SAS, confirmación, persistencia y TRUSTED (18:12 local).
Después aparecieron CLOSED y un reset explícito Android; se está repitiendo
el recorrido sin reset para verificar estabilidad y distinguir su cierre.
Esta observación no valida todavía Sync, una ruta ICE concreta ni una
transferencia de claves; la revisión independiente continúa pendiente.


Repetición posterior sin reset: a las 18:16:00 se registraron confirmación,
persistencia y TRUSTED; continuaron latidos hasta al menos las 18:16:38,
superando la comprobación solicitada de 30 segundos sin un cierre nuevo.
El usuario observó TURN aun con «solo TURN» apagado: es válido, porque esa
opción permite selección directa más respaldo y no fuerza conexión directa.
Se añadió también al acceso TURN la identidad pública del teléfono, obtenida
del trust Desktop después de la nueva confirmación SAS. No se habilitó
autorregistro ni se cambiaron claves. Esta repetición comprueba pairing y
sesión, no una ronda de sincronización ni recuperación entre redes.


## 2026-10-23 — Investigación de conformidad ICE

Se contrastó el código Android/Desktop/relay con RFC 8445, 8838, 8828,
8656 y la documentación TURN oficial del proveedor. Se confirmaron snapshots
tempranos en ambos extremos y ausencia de señalización Trickle; no se atribuye
todavía la selección TURN a esos hallazgos ni se certifica conformidad completa.
Informe, evidencias y pruebas pendientes en
[revisión ICE](ice-standards-review-2026-10-23.md). Investigación sin cambios
de producto ni interrupción de la sesión activa.


## 2026-10-24 — Gathering ICE acotado y telemetría por fase

Diagnóstico previo con el Samsung por USB: PC y teléfono usan Proton VPN y
ambos reciben `10.2.0.2` como dirección del túnel. Desde el PC, STUN por la
ruta VPN responde (88 ms) y el mapeo cambia de puerto según el destino (NAT
dependiente del endpoint); por `wlan0` STUN no responde. Con ese perfil la
ruta Internet viable es TURN. Es una observación de esta red, no una
propiedad del producto, y no se modificó VPN ni firewall.

Cambios, sin alterar Noise, SAS, trust, filtros de privacidad ni el contrato
del relay:

- Desktop (`kp-lan/src/host.rs`): sin TURN pero con STUN, el Answer ya no
  espera COMPLETE; sale 300 ms después del primer srflx permitido o a los 3 s.
  El plazo con TURN baja de 10 s a 5 s. LAN sin servidores conserva COMPLETE.
  Se registran tipos de candidato del Offer y del Answer (solo conteos),
  motivo del snapshot y milisegundos desde el Offer hasta Answer y DataChannel.
- Android (`DebugWebRtcTransport.kt`): crea y aplica el Offer antes del
  WebSocket, de modo que el gathering se solapa con la cita en el relay; el
  Offer se envía igual tras READY/RESUME. Con TURN espera hasta 5 s un relay
  permitido y con STUN 3 s un srflx, en lugar de cortar tras 250 ms de quietud.
  Se registra cada etapa con milisegundos desde `connect`, conteos por tipo del
  Offer/Answer y el tiempo transcurrido en los fallos.

Sin cambios: heartbeat 3 s/6 s (Desktop no sustituye una sesión previa, así
que alargarlo ralentizaría la recuperación ya medida), Trickle ICE y
selección de interfaces. La telemetría nueva debe medir antes de decidirlos.

Comprobaciones: Desktop `cargo fmt --all --check`, `cargo clippy -p kp-lan
--all-targets -- -D warnings` y `cargo test -p kp-lan` (37 aprobados, incluida
la regresión de TURN silencioso). Android `:app:testDebugUnitTest`,
`:app:lintDebug` y `:app:compileDebugAndroidTestKotlin` aprobados con
`-x prepareSyntheticSyncDebugAssets`: en este entorno sin
`KP_SYNTHETIC_FIXTURE_DIR`, el asset generado no coincide con la caché y el
script se niega a reemplazarlo; no se regeneró. No se instaló en el teléfono
ni se ejecutaron pruebas instrumentadas o de red real con estos cambios.

## 2026-10-24 — Desbloqueo OpenPGP sin repetir S2K por entrada

El Samsung registraba 166,682 s entre aceptar la huella y terminar la carga
de la bóveda. `unlockPrivateKey` comprobaba la contraseña descifrando las
subclaves y descartaba el resultado; cada `decrypt` repetía S2K con la frase
retenida. Además, cada descifrado reservaba 1 MiB aunque el registro fuera
pequeño (2 MiB al cifrar).

`openpgp-core` abre una vez los componentes de `decryptionSubkeys` con las
APIs de Bouncy Castle y conserva un llavero exclusivamente en memoria durante
la sesión. Las claves de cifrado actuales siguen exigiendo la misma frase;
los componentes históricos y primarias capaces de descifrar se incluyen si
abren con ella. No se retiene la contraseña ni se escribe ese llavero abierto.
Se conserva el consumidor normal de PGPainless para destinatarios visibles
y ocultos, con las mismas comprobaciones de integridad e identidad. Los
búferes empiezan en 8 KiB y crecen dentro de los límites anteriores, borrando
cada reserva sustituida.

El controlador registra también las claves provisionales durante importación
y carga para cerrarlas al bloquear. Ambas rutas de proyección comprueban la
vigencia de la sesión antes y después de cada descifrado; la frase de la
operación se limpia al abrir la clave. `close` descarta referencias, sin
garantizar borrado físico de objetos BC/JVM. El KDF síncrono inicial no puede
interrumpirse dentro de la biblioteca; su resultado se descarta si el epoch
ya cambió. El cierre puede esperar al descifrado acotado del registro activo.

Evidencia:

- Agente de tests separado: `:openpgp-core:test --rerun --console=plain --info`,
  10 pruebas aprobadas, ninguna omitida. Llaveros GnuPG sintéticos aislados;
  64 mensajes distintos, destinatario oculto, primaria RSA forzada, subclave
  expirada junto a una activa, corrupción, cierre de sesión y búferes de
  8 KiB + 1 y 1 MiB exacto. Benchmark JVM: 64 descifrados de 14,23 s antes
  a 0,089 s en la ejecución final; no hay aserciones temporales.
- Compilación debug/release, APK y `:app:lintDebug` aprobados. Revisión
  independiente de solo lectura completada para estos cambios.
- Samsung actualizado en el mismo paquete, conservando datos: huella a las
  20:45:13.734 y carga terminada a las 20:45:20.970, 7,236 s. Fases:
  Keystore 6 ms, clave OpenPGP 1.020 ms, proyección de 1.024 entradas 6.210 ms.
  Son tiempos del dispositivo real; no una validación con biometría simulada.
- Android aún descifra la lista completa antes de publicarla; Desktop verifica
  acceso y abre el contenido al seleccionarlo. La proyección sigue siendo el
  coste restante de esta carga.

La puerta `just verify-local-vault` encontró un hash de esquema de protocolo
incoherente en los cambios de Sync previos. La suite app tuvo 36/37 pruebas
aprobadas: falla `DebugRecoveryEndpointSelectionTest` por el orden de anuncios
modificado previamente. No se cambiaron protocolo ni descubrimiento en esta
corrección. Tras la medición, el usuario pidió ejecutar el `fresh.sh`
existente para repetir el recorrido desde cero.
El script terminó con reset Desktop, desinstalación/reinstalación y arranque
Android, y lanzamiento de `just run` para Desktop; respaldo en
`~/.local/share/KryptoPass-reset-20261024-204745`. Los logs de la ronda
anterior quedaron en el scratchpad original, directorio `logs/204630`.

## 2026-10-25 — Simulación de verificación de emojis

En builds debug, `Ajustes → Estados de prueba → Verificación de emojis`
abre una simulación local del diálogo SAS. Comparte `SasVerificationDialog`
con el emparejamiento real; las decisiones del simulador solo actualizan
su estado de presentación. Ofrece secuencias variadas, nombres largos y
emojis repetidos, cambio de secuencia y reapertura tras aceptar, rechazar
o cancelar. El laboratorio de pairing también se movió a Estados de prueba.

Verificación: `just build` y `git diff --check` aprobados;
`just install R5CW11Z9WVM` actualizó el Samsung conservando datos. Se abrió
`SAS_PREVIEW` mediante el extra `preview.page`; actividad en primer plano,
proceso activo y buffer de crash vacío después del arranque. No se escribieron
ni ejecutaron tests. La revisión visual y los flujos reales quedan para el usuario.

### Rediseño: cinta ondulada y entrada de carretes

`SasVerificationDialog` presenta los siete emojis en una cinta ondulada, con
posiciones numeradas y nombre al seleccionar. Se retiraron el escudo grande,
las filas y las cajas individuales. Usa los colores Material del tema activo,
controles de al menos 48 dp y texto escalable; si no cabe la cinta, permite
desplazamiento horizontal y lo indica. El orden visual permanece de izquierda
a derecha incluso en RTL y el recorrido accesible declara posiciones 1–7.

La entrada dura 1.050 ms a escala normal, termina en reposo y hereda
`MotionDurationScale` de Compose. Los carretes repiten únicamente el emoji
auténtico de cada posición. La confirmación exige siete valores y animación
terminada; rechazar y cancelar siguen disponibles durante la entrada.
El simulador ofrece «Animar al abrir» para comparar con la versión estática.

Verificación: `just build` y `git diff --check` aprobados. Samsung actualizado
con `just install R5CW11Z9WVM`, conservando datos, y lanzamiento de `SAS_PREVIEW`
realizado sin errores en el buffer de crash. No se ejecutaron tests ni se
cambiaron ajustes de animación o tamaño de fuente del teléfono. La evaluación
visual, TalkBack, fuentes grandes y movimiento reducido quedan para el usuario.

Referencias de implementación:
[MotionDurationScale](https://developer.android.com/reference/kotlin/androidx/compose/ui/MotionDurationScale)
y [recorrido accesible](https://developer.android.com/develop/ui/compose/accessibility/traversal).

### Ajuste de paleta, esquinas y textos

El diálogo usa ahora `LocalKryptoColors`, igual que el resto de las pantallas:
azul de KryptoPass, fondo de tarjeta y tonos de texto de la app. Se redujeron
las esquinas del contenedor a 20 dp y de los botones a 12 dp; la selección
del emoji usa esquinas de 10 dp. El cierre tiene un fondo discreto de 32 dp
dentro de su área táctil de 48 dp. La cinta y su animación se conservan.

Se retiró «Vista de prueba» del diálogo, se acortó la instrucción y las
acciones son «Coinciden» y «No coinciden». El nombre y la posición solo se
muestran al tocar un emoji. El aviso de simulación queda en la pantalla de
controles, fuera de la vista compartida con el emparejamiento real.

Verificación: `just build` y `git diff --check` aprobados; actualización con
`just install R5CW11Z9WVM` y apertura de `SAS_PREVIEW`, con proceso activo y
buffer de crash vacío. Datos conservados; no se ejecutaron tests.

### Acciones y selección translúcida

Las acciones se presentan una debajo de otra, con la misma altura mínima
de 48 dp y texto de 16 sp, peso Medium. «No coinciden» usa un rojo discreto
y «Coinciden» mantiene el azul, ligeramente oscurecido para el texto blanco.
Se retiró el fondo de la X. Solo el emoji seleccionado recibe un fondo blanco
al 12 % de opacidad; se conserva la línea ondulada y la animación existente.
La pulsación usa `indication = null`, eliminando el rectángulo nativo. Su área
de selección y semántica se limita al emoji, sin incluir el número; el foco
de teclado mantiene un borde propio dentro de esos límites.

Verificación: `just build` y `git diff --check` aprobados; Samsung actualizado
con `just install R5CW11Z9WVM` y apertura de `SAS_PREVIEW`, proceso activo y
buffer de crash vacío. Datos conservados, sin ejecución de tests.

### Padding uniforme del modal

El contenido comparte ahora un único padding interior de 12 dp en los cuatro
lados. Se retiraron los márgenes propios del encabezado, el pie y la ayuda de
desplazamiento, alineando sus cajas con la cinta. Textos y botones pasan de
20 a 12 dp de margen horizontal; los emojis reciben ese mismo margen sin
cambiar su tamaño ni sus áreas táctiles. En el Samsung (384 dp de ancho),
quedan 336 dp para los siete espacios mínimos de 48 dp.

Los bloques comparten una separación vertical de 12 dp: encabezado, cinta,
detalle opcional y botones. Título e instrucción forman un grupo con 4 dp
internos, y posición/nombre usan 8 dp horizontales. La altura de la cinta
termina en su último elemento, eliminando 8 dp vacíos que alteraban el gap
con las acciones. La ayuda de desplazamiento también usa la separación de
12 dp, sin padding vertical adicional.

Verificación: `just build`, `git diff --check` y actualización con
`just install R5CW11Z9WVM` aprobados; simulador abierto, proceso activo y
buffer de crash vacío. Datos conservados; sin ejecución de tests.

## 2026-10-25 — Reorganización de dispositivos vinculados

La pantalla principal muestra primero los equipos reales vinculados, con
tarjetas de nombre y estado, ordenadas por conexión y nombre. Se retiraron
de ella la información de claves sintéticas, las etiquetas técnicas y el
aviso obsoleto de que Sync no estaba disponible. Una sola acción «Vincular
dispositivo» reúne escaneo QR, ingreso de código y búsqueda local.

Cada tarjeta abre `DEVICE_DETAIL`, una pantalla completa con nombre local,
conexión, sincronización real y gestión de la vinculación. La huella y los
datos de transporte son desplegables; la autorización persistente no se
confunde con estar conectado. Los estados de carga, error y dispositivo
eliminado se presentan por separado. Renombrar, desconectar y olvidar usan
los mismos contratos del backend, con confirmación para desconexión y borrado.

La sincronización real se integra en `VaultSyncSettings`, sustituyendo el
antiguo panel modal. Activar sigue requiriendo acción local, bóveda abierta,
preparación del repositorio y vinculación del ledger antes del opt-in. El
estado se consulta desde el dispositivo seleccionado y los errores permiten
reintentar. Se corrigió también el enlace de ayuda en el progreso de Sync.

`DEVICE_NETWORK` contiene las preferencias de VPN y la excepción LAN, que
sigue accesible al detectar VPN aunque el modo sea Seguir sistema. El modo
relay-only se configura en el laboratorio; si ya estaba activo, la pantalla
normal lo advierte y permite volver a conexión automática con acción explícita.
No se cambian políticas de red al navegar.

`Ajustes → Estados de prueba → Pruebas de dispositivos` reúne la recepción
sintética, Sync sintético, TURN de prueba y restablecimiento global. Esta
ruta es exclusiva de debug. Los componentes de lista, detalle, privacidad,
laboratorio y Sync se separaron del coordinador de pairing. Los detalles del
transporte se consultan solo al abrir un dispositivo, y los estados previos
del backend no generan notificaciones de éxito al cambiar de pantalla.

Verificación: `just build`, `./gradlew :app:compileReleaseKotlin` y
`git diff --check` aprobados. `just install R5CW11Z9WVM` actualizó el Samsung
conservando sus datos; `DEVICES` abrió en primer plano, proceso activo y buffer
de crash vacío. No se escribieron ni ejecutaron tests ni instrumentación.
La revisión visual y los flujos de vinculación, detalle, VPN y Sync quedan
para el recorrido manual del usuario.

## 2026-10-25 — Indicador de Sync tras cambios de Desktop

El indicador mantenía pendientes al terminar una ronda porque restaba los
conteos congelados del inicio. Los logs del teléfono mostraban, por ejemplo,
`COMPLETE local=12 remote=14` después de guardar lo recibido; la UI seguía
anunciando dos cambios para otra ronda que no era necesaria.

`SyncSession.Progress` expone ahora `receivedUniqueRevisionCount`, un contador
existente de inserciones confirmadas que excluye los duplicados del historial.
`SyncActivity` lo suma al snapshot local para mostrar lo almacenado y fija los
pendientes en cero cuando el motor confirma `COMPLETE`. Se conserva la prioridad
visual de la recarga de la bóveda y no cambia el protocolo ni el inicio de rondas.
Mientras se intercambian revisiones, la diferencia de tamaños sigue siendo una
estimación, no una comparación exacta de historiales divergentes.

Verificación: `just build`, `./gradlew :app:compileReleaseKotlin` y
`git diff --check` aprobados. `just install R5CW11Z9WVM` actualizó y abrió el
Samsung conservando sus datos. Proceso activo y buffer de crash vacío; los logs
de la app actualizada muestran reconexión automática y `COMPLETE local=16
remote=16`. No se escribieron ni ejecutaron tests ni instrumentación. Queda
para el usuario comprobar el cambio de azul a verde tras una edición en Desktop;
posteriormente confirmó que ese recorrido quedó correcto.


### Revisión visual de dispositivos y acciones

La principal reúne Vincular y Privacidad en dos tarjetas de acción superiores,
con etiquetas e iconos. La lista se separa en En conexión y Sin conexión; sus
estados usan badges con icono, texto y tono propio. Las tarjetas conservan los
nombres y estados de los dispositivos autorizados, sin recrear la vinculación.

`DeviceUiComponents` unifica botones con fondo, avisos de estado e indicadores.
En el detalle, la conexión se presenta con un icono destacado y el estado real;
Desconectar y Detener usan rojo tonal y borde discreto. Los controles de huella,
detalles y reintento tienen superficie propia, y Olvidar permanece dentro de la
tarjeta de Vinculación. Las acciones conservan áreas táctiles de al menos 48 dp.

Sync muestra iconos y estados diferenciados: Todo al día, Sincronizando,
Actualizando bóveda, En pausa, falta de activación y errores. Se usa el estado
del equipo seleccionado: un COMPLETE anterior no se presenta como conexión
activa si ese equipo se desconectó. No se dibujan porcentajes inventados; los
indicadores indeterminados aparecen solo mientras hay una operación en curso.
La desactivación usa un interruptor y conserva la misma llamada al backend;
activar continúa requiriendo desbloqueo y la preparación explícita previa.

Verificación: `just build`, `./gradlew :app:compileReleaseKotlin` y
`git diff --check` aprobados. `just install R5CW11Z9WVM` actualizó el Samsung,
conservando datos, y `DEVICES` abrió en primer plano. Proceso activo y buffer
de crash vacío. No se ejecutaron tests ni instrumentación; la valoración
visual y las acciones reales del detalle quedan para el usuario.

## 2026-10-25 — Actividad continua entre rondas de Sync

Con muchas entradas, Desktop iba preparando revisiones mientras Sync ya
intercambiaba las anteriores. Los logs mostraron rondas de tres o cuatro cambios
casi cada segundo. El protocolo informa progreso por ronda y lote; COMPLETE
solo cubre su snapshot y no anuncia que Desktop haya terminado de preparar
toda una importación.

`SyncActivity` agrupa rondas y recargas próximas en una actividad con contadores
acumulados de revisiones recibidas y enviadas. Espera dos segundos sin ninguna
de esas operaciones antes de volver a reposo; los reportes repetidos de una
ronda ya completa no prolongan esa espera. Las transiciones y los callbacks
del temporizador se serializan para que un cierre anterior no termine una
actividad nueva. Desconexión y fallo cancelan la espera.

La pantalla usa esa actividad para el estado azul y muestra el acumulado con
una barra indeterminada, en lugar de un porcentaje calculado con tamaños de
historial. El conteo corresponde a revisiones transferidas, no a entradas
únicas. La recarga se solicita al terminar una ronda o quedar libre la bóveda,
conservando el sondeo existente como respaldo. Se marca desde antes del primer
elemento y abarca también los iconos, tanto en éxito como al salir por error.
La ventana agrupa lo observado; no es una confirmación remota de que terminó
una importación ni añade un total global al protocolo.

Verificación: `just build`, `./gradlew :app:compileReleaseKotlin` y
`git diff --check` aprobados. `just install R5CW11Z9WVM` actualizó el Samsung
conservando datos. Proceso activo y buffer de crash vacío; la app actualizada
reconectó con `COMPLETE local=1132 remote=1132` y luego emitió `Activity idle`.
No se escribieron ni ejecutaron tests ni instrumentación. La observación
visual de otra importación masiva queda para el usuario.


### Vincular con FAB y privacidad dentro de Conexión

La principal retira las tarjetas superiores de acciones y reutiliza
`KryptoFab`, el mismo componente de creación de la bóveda, con icono Link y
etiqueta accesible «Vincular dispositivo». Se reserva espacio al final de la
lista para que no tape tarjetas y el snackbar se sitúa por encima del botón.
El valor por defecto del FAB de la bóveda permanece igual.

En el detalle, Conexión incorpora un desplegable Avanzado con estado accesible,
contraído inicialmente. Contiene transporte, preferencias de VPN y excepción
LAN, editables sin navegar a otra pantalla. Se indica que estas preferencias
se aplican a todo el teléfono. Se retiró la ruta separada DEVICE_NETWORK.

Avanzado incluye también «Borrar todas las vinculaciones». Usa la confirmación
global y el mismo resetProfile existente; el texto aclara que afecta a todos
los dispositivos de este teléfono y conserva bóveda y claves OpenPGP. El acceso
del laboratorio sigue disponible. Añadir el acceso no ejecuta el borrado.

Verificación: `just build`, `./gradlew :app:compileReleaseKotlin` y
`git diff --check` aprobados. Tras la desconexión USB, volvió la conexión ADB
inalámbrica del mismo Samsung y `just install` completó la actualización,
conservando datos. `DEVICES` abrió en primer plano, proceso activo y buffer
de crash vacío. No se ejecutaron tests ni instrumentación; el borrado global
no se ejecutó durante esta revisión.


## 2026-10-25 — Carpetas enviadas y filtro exacto en Android

Se revisó el recorrido de carpeta sin modificar Desktop ni el protocolo:
`vault_sync/mirror.rs` reconstruye nombres de raíz a hoja desde los IDs,
los incluye en `vault-object.v1` y detecta movimientos/renombrados mediante
el digest de ruta, aunque no cambie la revisión de contenido. El codec Kotlin
preserva ese array en la proyección de cada entrada.

Auditoría de datos existentes, solo lectura y sin descifrar credenciales:
la última captura encontró 5 carpetas Desktop, 4 rutas representadas por
entradas sincronizadas y 1 carpeta vacía, sin entradas en sus descendientes.
Se comprobaron 1.114 registros del estado del mirror: ningún digest de ruta
pendiente. Las 1.121 cabezas actuales del ledger Desktop estaban presentes en
Android con record_id, content_hash y revision_hash coincidentes; cero faltantes
y cero diferencias de esos hashes. La copia temporal del ledger cifrado Android
pasó quick_check y se eliminó al terminar. No se imprimieron nombres de carpetas,
credenciales ni identificadores de registros. Una ruta pendiente en una captura
anterior ya estaba actualizada en la lectura posterior.

Límite existente: viajan las rutas de los elementos; no hay entidades de
carpeta independientes. Por eso las carpetas vacías no llegan ni aparecen
como filtros hasta que alguna entrada sincronizada utiliza su ruta.

`RealVaultList` filtraba por prefijo y acumulaba conteos de descendientes.
Ahora compara rutas completas por igualdad y cuenta solo entradas directas,
respetando el modo normal, Favoritos o Papelera. Tocar otra vez la carpeta
seleccionada mantiene la selección; Todos elimina explícitamente el filtro
y no figura seleccionado mientras se filtra una carpeta.

Verificación: `just build`, `./gradlew :app:compileReleaseKotlin` y
`git diff --check` aprobados. Samsung actualizado por la conexión ADB
inalámbrica existente con `just install`, conservando datos; VAULT abrió
en primer plano, proceso activo y buffer de crash vacío. No se desarrollaron
ni ejecutaron tests ni instrumentación. La comprobación visible del filtro
queda para el usuario tras desbloquear la bóveda.


## 2026-10-25 — Recuperación del selector original de creación

El selector de tipos original de Compose (`TypeChooserBottomSheet`, presente
ya en `d307bb1`) seguía en Components, pero la integración de la bóveda real
lo había sustituido por un AlertDialog con dos acciones de texto. El botón
«+» vuelve a abrir ese panel inferior con sus tarjetas, iconos, descripciones
y nueve tipos, conservando su diseño original.

El selector conecta con el editor y repositorio cifrado reales para Acceso
y Nota. Los otros siete tipos se muestran deshabilitados y explican que su
creación todavía no está disponible en Android; no abren editores de demo.
Se retiró la ruta muerta del selector hacia el editor de demostración.
Cada petición del FAB se consume una vez para no reabrir el panel al regresar
a la bóveda. Se conservan el cierre al bloquear y al pasar a segundo plano.

Verificación: `just build`, `./gradlew :app:compileReleaseKotlin` y
`git diff --check` aprobados. Samsung actualizado con `just install` mediante
su conexión ADB inalámbrica, conservando datos. VAULT abrió en primer plano,
proceso activo y buffer de crash vacío. No se desarrollaron ni ejecutaron
tests ni instrumentación. La revisión visual del menú y la creación manual
quedan para el usuario tras desbloquear la bóveda.


## 2026-10-25 — Campo seguro compartido al importar la clave recibida

La pantalla de recepción desde Desktop usaba OutlinedTextField con
PasswordVisualTransformation: ocultaba caracteres, pero conservaba un campo
común y no ofrecía la misma interacción que el desbloqueo. Ahora ambas vistas
reutilizan SecurePassphraseField, extraído del desbloqueo: OutlinedSecureTextField,
semántica Password, último carácter visible brevemente, botón accesible para
mostrar/ocultar y los mismos colores, borde y límite de 1.024 caracteres.
La importación manual por archivo ya usaba el diálogo de desbloqueo compartido.

La recepción mantiene la contraseña en TextFieldState recordado por transferencia,
sin estado guardable ni conversión a String al enviar; entrega CharArray al
backend existente. Limpia el campo al enviar, cancelar, abandonar la pantalla
o recibir ON_STOP. La acción del teclado usa las mismas condiciones que el
botón: transferencia IMPORT_READY, backend disponible y contraseña no vacía.
No se cambió el protocolo ni la autorización biométrica.

Verificación: `just build`, `./gradlew :app:compileReleaseKotlin` y
`git diff --check` aprobados. Actualización con `just install` en el Samsung
por ADB inalámbrico, conservando datos; proceso y actividad en primer plano,
buffer de crash vacío. No se ejecutaron tests ni instrumentación ni se inició
una transferencia nueva. La comprobación visual durante una importación real
queda para el usuario.


## 2026-10-25 — Recepción de la clave elegida en Desktop

El selector Desktop reutiliza KeyListDelegate y permite elegir entre las claves
privadas locales válidas con cifrado, en vez de imponer la principal de su
bóveda. Android ya valida contra la huella ofrecida y conserva su almacén
create-only de una identidad, sin sustituciones ni cambios de protocolo.
Se ajustaron únicamente los textos de oferta y finalización para describir
la clave elegida, sin afirmar que cualquier elección abra la bóveda Desktop.
No se modificó el receptor, el almacén ni la autorización biométrica.

Verificación: `just build`, `./gradlew :app:compileReleaseKotlin` y
`git diff --check` aprobados. `just install` completó la actualización del
Samsung por ADB inalámbrico, conservando datos; proceso activo y buffer de
crash vacío. No se iniciaron transferencias ni se exportaron claves. No se
escribieron ni ejecutaron tests o instrumentación. El almacenamiento de
varias identidades en el teléfono sigue pendiente y no se presenta como disponible.

## 2026-10-25 — Varias identidades, VaultKeys y vault_id adoptado

El almacén admite hasta 8 identidades privadas, create-only y sin sustituciones
(sustituye el límite de una identidad de la entrada anterior). La identidad
existente se lee tal cual; el almacén nuevo se escribe de forma atómica solo al
añadir una segunda clave. Se puede quitar una clave solo de este teléfono, sin
revocar ni tocar Desktop, y cada clave se desbloquea por separado. Un registro
que ninguna clave abre queda como marcador de solo lectura y no impide abrir el
resto.

El teléfono declara sus claves con `VaultKeys` (tipo 29). Los vínculos nuevos de
Sync adoptan el `vault_id` aleatorio de Desktop; los anteriores conservan el
derivado. Sin claves, Sync queda en pausa. La clave principal pasa a ser la
clave por defecto para elementos nuevos.

No se escribieron ni ejecutaron tests ni instrumentación. El almacén nuevo, su
migración y la adopción del `vault_id` se compilaron pero no se probaron
de extremo a extremo en un dispositivo.

## 2026-10-25 — Análisis y mejoras de UI/UX Android

Se revisó la aplicación Compose activa y se actualizó `docs/UI_COVERAGE.md`,
que todavía describía la antigua migración Qt. El análisis y las prioridades
están en `docs/android-ui-ux-review-2026-10-25.md`.

La navegación usa pestañas Material 3; se conserva el desplazamiento al cambiar
de sección y se ajusta el contenido a barras del sistema y teclado. Tema y
colores dinámicos se guardan como preferencias visuales, con la paleta extendida
derivada de Material You. Se mejoran los estados vacíos, filtros, búsqueda por
carpetas, mensajes de copia, formularios y etiquetas de estado sin acciones.
El interruptor biométrico ficticio se sustituye por información del flujo real.

Las rutas de importación de bóveda, copias, navegador, contactos y otras
pantallas de referencia muestran su integración pendiente. No se cambia el
protocolo ni se habilitan operaciones sobre datos de ejemplo como si fueran
reales. Los errores de importación con otra clave ya guardada permanecen
visibles. En ambas vistas de claves se corrige el aviso de envío: una respuesta
`null` del emisor significa que aceptó iniciar, y ya no se confunde con que el
emisor no exista.

Verificación final:

- `./gradlew :app:assembleDebug :app:compileReleaseKotlin :app:lintDebug`:
  **BUILD SUCCESSFUL**, 74 tareas; APK debug y compilación Kotlin release.
- Lint: **0 errores, 151 avisos y 1 sugerencia**. Los avisos siguen registrados
  en `app/build/reports/lint-results-debug.html`; no se deshabilitaron reglas.
- `git diff --check`: aprobado.
- APK debug: `138661949` bytes; SHA-256
  `4740befbd5ff16b31d5f6573bd884a9934c783bf7a0dcb35b60f842bfb8451f4`.
- `adb devices -l`: sin dispositivos conectados. No se instaló en teléfonos,
  no se borraron datos ni se iniciaron transferencias de claves.

No se escribieron ni ejecutaron tests ni instrumentación. Faltan la revisión
visual en hardware, TalkBack, escalado de fuentes, IME y los flujos manuales
con datos existentes. La compilación no valida la biometría, Keystore ni la
seguridad de producción.


## 2026-10-25 — Bóveda Android: búsqueda fija y filtros agrupados

La cabecera de la bóveda real conserva la búsqueda al desplazarse y reúne tipo
y carpeta en `VaultFiltersSheet`. La hoja permite buscar rutas, ver conteos,
elegir «Sin carpeta», descartar el borrador o aplicar ambos filtros. Las
etiquetas activas se pueden quitar por separado. Se mantiene el filtro exacto
de carpeta y la posición al volver del detalle; una búsqueda, filtro u orden
elegidos explícitamente llevan al principio de la lista. A–Z usa el idioma
observable de la configuración, sin leer el locale global durante composición.

El buscador compartido usa acción Buscar para cerrar el teclado y mejora el
contraste de su borde. Con el IME abierto se retiran controles secundarios,
navegación inferior y botón flotante para dejar espacio a resultados. Las
tarjetas tienen subtítulos más legibles y rutas de hasta dos líneas. Carga,
error, búsqueda vacía y bóveda vacía tienen estados distintos; esta última
ofrece crear un elemento mediante el selector real existente. El botón
flotante muestra «Nuevo elemento» al inicio y se contrae al desplazarse.

Verificación final de esta pasada:

- `just build`: **BUILD SUCCESSFUL**, APK debug actualizado.
- `just check`: **BUILD SUCCESSFUL**; lint sin errores. Los avisos y sugerencias
  permanecen en `app/build/reports/lint-results-debug.html`, sin suprimir reglas.
- `git diff --check`: aprobado.
- APK: `141738659` bytes; SHA-256
  `1b65a37ce34b57b4dbaca305de7b368e44624eea62996dcf84f5ef0a4ad51782`.

No se escribieron ni ejecutaron tests o instrumentación ni se instaló en
teléfonos. La comprobación visual en dispositivo, teclado, TalkBack, rotación
y fuente ampliada sigue pendiente. Las capturas anteriores son referencia,
no evidencia visual de esta entrega. No se modificó el backend ni el protocolo.

## 2026-11-07 — Bóveda móvil y preferencia de capturas

La bóveda desbloqueada integra los filtros en el buscador, simplifica el selector
Todos/Favoritos/Papelera y agrupa las entradas con separadores y esquinas en los
extremos. El usuario y la ruta de carpeta tienen líneas propias. Se mantienen
las búsquedas, el filtro exacto, los conteos, el orden y la posición al volver
del detalle. Con letra ampliada, el selector se desplaza horizontalmente, los
títulos admiten dos líneas y el botón de crear se muestra compacto. Los iconos
de las barras del sistema siguen el tema claro u oscuro elegido.

«Permitir capturas de pantalla», en Ajustes → Seguridad y privacidad, guarda una
preferencia local desactivada por defecto. `MainActivity` observa los cambios y
actualiza `FLAG_SECURE` al momento; el lector de QR aplica la misma elección al
abrirse. La descripción informa también de su efecto sobre las grabaciones.
No se modifica el bloqueo de la sesión al salir de la app.

Verificación:

- `just build`: **BUILD SUCCESSFUL**, APK debug actualizado.
- `just check`: **BUILD SUCCESSFUL**, sin errores de lint ni reglas suprimidas.
  Una ejecución inicial falló dentro de `ExperimentalDetector`; las ejecuciones
  completas posteriores aprobaron.
- `git diff --check`: aprobado.
- Revisión visual en un emulador API 36 con datos de ejemplo en memoria: claro,
  oscuro, ajustes y 320 dp con fuente al 150 %. El renderizador temporal está
  fuera del repositorio y se comprobó que su actividad no figura en el APK final.

No se escribieron ni ejecutaron tests o instrumentación ni se instaló en
teléfonos. La revisión visual no comprueba el flujo de desbloqueo ni el bloqueo
de capturas en hardware; su comprobación en el Samsung queda pendiente.

### Ajuste posterior — filtros como badges

Por petición del usuario, los modos, las carpetas y los filtros activos usan
badges ajustados al texto, de 28 dp de altura mínima y con menos margen vertical.
Se elimina la bandeja de fondo del selector y el reparto a todo el ancho. Las
filas se desplazan horizontalmente; con letra ampliada, los badges crecen para
alojar el texto. Se conservan la selección accesible, los conteos y la acción de
quitar filtros.

`just build`, `just check` y `git diff --check` aprobaron. Se revisó la vista
oscura con datos de ejemplo en el emulador, y se verificó que el renderizador
temporal no figura en el APK final. No se ejecutaron tests o instrumentación.
La primera instalación se aplazó porque el Samsung dejó de aparecer en ADB y en
el descubrimiento mDNS. El usuario reactivó la depuración inalámbrica y se
completó `just install` en su Samsung SM-S918U: instalación con `-r -d`
conservando los datos, resultado **Success**, y apertura de `MainActivity`.
La comprobación de los flujos reales de la bóveda queda a cargo del usuario.

### Corrección posterior — rebote continuo de la hoja de filtros

El usuario observó que un lanzamiento fuerte hacia arriba deja la hoja de
filtros oscilando. La revisión del código fuente publicado de Material 3 1.4.0
indica un ciclo entre el margen superior consumido según el desplazamiento, la
altura medida del contenido y el anclaje expandido. En `VaultFiltersSheet`, el
margen superior de `safeDrawing` se aplica ahora fuera de la superficie
arrastrable; el contenido solo aplica los márgenes horizontal e inferior. Así
su altura no depende del desplazamiento superior de la hoja. Se mantienen el
arrastre, el scroll, los filtros en borrador y las acciones existentes.

Fuente revisada: [fuentes oficiales de Material 3 Android 1.4.0](https://dl.google.com/dl/android/maven2/androidx/compose/material3/material3-android/1.4.0/material3-android-1.4.0-sources.jar),
`ModalBottomSheet.kt` y `SheetDefaults.kt`.

`just build`, `just check` y `git diff --check` aprobaron. `just install` completó
la actualización en el Samsung SM-S918U con **Success**, conservando los datos
con `-r -d`, y lanzó `MainActivity`. No se ejecutaron tests o instrumentación;
queda pendiente que el usuario repita el gesto fuerte en el teléfono.
