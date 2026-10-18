# Progreso del backend de seguridad Android

Actualizado: 2026-10-18. Implementación por agentes `gpt-6-luna`, esfuerzo `max`;
coordinación por el agente principal. Los agentes de tests y seguridad están
pausados por petición del usuario; los resultados anteriores conservan su alcance.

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
| Keystore/biometría en dispositivo | No ejecutado | No hay dispositivo conectado; los tests JVM no lo sustituyen |
| Pairing y reconexión Desktop/emulador | Funcionamiento manual confirmado por el usuario | Noise, SAS y confianza persistente debug; suites del laboratorio pendientes |
| WebRTC y descubrimiento LAN | Implementados en debug, prueba manual satisfactoria | Desktop ↔ Samsung: descubrimiento, pairing con confianza recíproca y reconexión confirmados; suites y revisión pendientes |
| Sincronización y bóveda real | Pendiente | No se transfieren credenciales en este laboratorio |
| OpenPGP y transferencia privada | Pendiente | Operaciones independientes con autorización y revisión de seguridad |

## Integración posterior: Desktop ↔ emulador

Se añadió un laboratorio debug Kotlin con pantalla Android, identidad de
pruebas cifrada en Keystore, confianza SQLite y adaptador local hacia Desktop.
El crash del botón era ClassNotFoundException: el APK nuevo contiene la Activity
y abre desde Ajustes. Las dos apps compilan; la ruta de producción sigue inactiva.

El usuario detuvo a los agentes de tests y seguridad el 2026-10-17: no se
reactivan sin su indicación. La aceptación de esta integración queda pendiente.
Los 27 tests y hashes siguientes pertenecen a la base anterior. Torann ahora
se incluye **solo en debug**; su ausencia del APK describe el artefacto anterior.
Ver [instrucciones y límites](desktop-emulator-pairing.md).

## Alcance de esta entrega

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
El esquema coincide con Desktop y su hash fijado es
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
