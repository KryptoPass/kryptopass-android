# Recuperación de conexión LAN v1

Actualizado: 2026-10-18. Recuperación implementada en el laboratorio debug;
pruebas automáticas satisfactorias, comprobación completa en LAN real pendiente.
La evidencia de compilación, pruebas y dispositivo se registra en el progreso.
No agrega sincronización de bóveda ni operaciones OpenPGP.

## Identidad y destino

El adaptador Android actual conserva una sola sesión activa; Desktop acota
sus sesiones entrantes concurrentes. No es un servicio Android en segundo plano.

La autorización sigue exclusivamente en SQLite y las claves privadas en el
almacén protegido existente. Un destino de red o anuncio mDNS nunca autoriza
un dispositivo. Cada reconexión abre transporte y Noise XX nuevos, verifica
las claves estática X25519 y de firma Ed25519 contra el registro persistente,
y exige SessionHello válido antes de publicar Conectado. No se repite SAS
para la misma identidad autorizada ni se simula aprobación humana.

Los arranques solo cargan perfiles existentes. Una identidad ausente, corrupta,
una clave perdida o trust incoherente no se reparan ni regeneran automáticamente.
Un Android sin vinculación rechaza códigos de reconexión con needs_pairing.
Olvidar/reset requieren pairing nuevo; wrong_device sigue siendo otro error.

## Escucha independiente de la sesión

Desktop mantiene una escucha de reconexión a nivel del proceso, fuera del
modal y del worker que muestra QR. Se inicia al recuperar un perfil existente
y tras el primer pairing válido. No crea una escucha por cada peer.

Acepta TCP en IPv4 y, cuando está disponible, IPv6. El WebRTC nuevo usa la
IP local concreta del socket aceptado; nunca publica una dirección wildcard
como candidato. Se conservan las restricciones LAN y host/UDP, sin STUN/TURN.
La actualización de anuncios tras cambios de interfaces no cancela una
negociación SDP/ICE que esté en curso.

La escucha anuncia _kryptopass._tcp.local. con TXT:

- v=1
- transport=webrtc
- mode=resume
- device=<DeviceId Desktop: 64 caracteres hex minúsculos, no nulo>

El identificador público permite seleccionar candidatos para un peer ya
conocido. Exponerlo en la LAN permite correlacionar sus anuncios; no es un
secreto ni una prueba de identidad. mDNS puede ser falsificado o bloqueado.
Las interfaces físicas se prefieren a Docker/VPN. IPv6 link-local con scope
sigue fuera del contrato actual; se admiten ULA, IPv4 privada y loopback local.

## Señalización durable

Android abre ws://<host>:<port>/kp/lan/v1/resume/<initiator_device_id>.
El selector tiene exactamente 64 caracteres hex minúsculos, no es nulo y
no admite query. IPv6 utiliza corchetes. Desktop comprueba el selector contra
su autorización local antes de enviar el aviso o crear WebRTC, y vuelve a
comprobar la identidad exacta al ejecutar Noise. El selector por sí solo
nunca concede confianza ni reemplaza una comprobación criptográfica.

El servidor envía primero, con límite de tamaño, el mismo aviso existente:

```json
{"v":1,"type":"resume","session":"<32 caracteres hex minúsculos>"}
```

La sesión contiene 16 bytes aleatorios nuevos, no nulos, por intento. Después
se usa el intercambio SDP/ICE/DataChannel existente. SessionHello conserva
session_version=1 y reconnect_port; el esquema Protobuf no cambia.

La variante anterior /kp/lan/v1/resume, sin selector, queda limitada al
ReconnectHost legacy ligado a la sesión. La ruta durable se identifica por
mode=resume en descubrimiento; no se supone que un puerto legacy admita la
ruta nueva. El QR manual anterior continúa como compatibilidad.

## Android: intención persistente y ciclo de vida

Android conserva solo metadatos de routing: ID remoto, vínculo con el ID local,
host/puerto, modalidad y la intención de reconectar. No persiste invitaciones,
tokens, sesión Noise, contraseñas ni claves en este registro. Los destinos
nuevos se guardan después del Hello remoto autenticado; candidatos mDNS se
mantienen en memoria hasta verificar la conexión. El registro es acotado.

MainActivity.onStart invoca resumeConnections. El backend comprueba permisos
existentes y no abre diálogos de permisos por su cuenta. Si hay una operación
manual en curso, el arranque no debe desplazarla. Abrir la app desde otra
pantalla también permite reanudar, sin depender de entrar en Dispositivos.

Un cambio de conectividad o un anuncio nuevo permite buscar otra dirección
para el mismo DeviceId autorizado. Siempre se autentica de nuevo contra todas
sus claves guardadas. La búsqueda de recuperación está separada de la búsqueda
para vinculación y tiene límites de resultados, tiempo y reintentos. El monitor
observa Wi-Fi/Ethernet sin exigir Internet, y la señalización usa la red LAN
con una ruta local coincidente sin cambiar globalmente la red de la app.
Si varios servicios anuncian el mismo DeviceId, Android elige la dirección de
mayor prioridad LAN y desempata de forma estable; el orden de callbacks no
sustituye una dirección preferida por otra de menor prioridad. La elección
solo usa los anuncios presentes, no retiene un destino que haya desaparecido.
Un cambio real de red permite intentar de nuevo el mismo destino tras volver
la Wi-Fi; también se admite cuando el Desktop desaparece y vuelve a anunciarse.
No se borra por ello la intención humana de desconexión ni un bloqueo causado
por error criptográfico. Los destinos guardados de modalidad durable permiten
un intento sin esperar a mDNS; los puertos legacy no se usan con la ruta nueva.

Cada peer conserva una sola ruta durable. Una ruta Internet autenticada mantiene
preferencia sobre anuncios LAN: mDNS no reemplaza esa ruta ni inicia una
recuperación LAN para ese peer. La ruta solo cambia cuando una nueva operación
completa autenticación y confirma el destino realmente usado.

Los peers guardados por versiones previas pueden localizarse mediante su ID
sin solicitar otro QR. Una desconexión humana registra la intención desactivada,
incluso sin un destino previo; esa decisión no se borra por onStart, mDNS ni un
cambio de IP. Registros de intención corruptos o ligados a otro ID local no
permiten recuperación automática; ausencia real admite migrar peers ya
autorizados por versiones anteriores. Reconectar es la acción explícita para
habilitarla otra vez.
Olvidar y reset eliminan estos metadatos antes de eliminar identidad/trust,
y esperan a que se detengan las tareas que podrían escribirlos de nuevo.

## Límites, cancelación y estados

Los episodios de red tienen timeout, backoff y cotas. Agotar un episodio deja
la recuperación esperando un cambio de red/descubrimiento o una acción manual;
no crea un bucle ocupado ni requiere automáticamente repetir el pairing.
La escucha Desktop conserva un intervalo mínimo entre aceptaciones y una
negociación WebRTC acotada. Ver las constantes del backend para los límites
concretos vigentes y el progreso para su evidencia de ejecución.

Desconectar/Detener reconexión cancela la sesión, negociación y búsqueda del
peer indicado. Un cierre humano remoto también detiene la intención local.
Cerrar/reiniciar una app conserva la autorización y permite localizarla después;
no equivale a borrar o aprobar dispositivos. Fallos criptográficos, de protocolo
o de autorización detienen la recuperación y muestran error; no disparan pairing.

La UI usa snapshots reales: Desconectado, Conectando, Reconectando, Conectado,
Cerrando o Fallo. Connected solo aparece tras autenticación y Hello. Los callbacks
viejos no pueden reemplazar una sesión nueva ni revivir una autorización borrada.

No hay servicio Android en primer plano ni garantía de ejecución con el proceso
terminado por el sistema. Reabrir la app permite reanudar. Si mDNS está bloqueado,
el destino conocido se intenta cuando corresponde y la entrada manual sigue
siendo el mecanismo de respaldo. La sustitución de una identidad requiere nueva
verificación explícita, no una actualización automática del trust.

## API de UI y verificación

DeviceBackendBridge agrega reconnectDevice(DeviceId): Boolean y
resumeConnections(). El primero acepta reconectar al peer autorizado sin código;
false indica que no se inició un intento y muestra error. La entrada Manual y QR
sigue disponible para clientes legacy. disconnectDevice(DeviceId) también detiene
una recuperación de ese peer aunque todavía no haya una sesión activa.

Ver [API para pantallas](device-backend-api.md), [sesión autenticada](device-session-v1.md)
y [transporte LAN](lan-transport-v1.md). Los resultados anteriores de pairing
no certifican por sí solos esta recuperación nueva. La revisión de seguridad
independiente continúa pausada; las pruebas funcionales fueron autorizadas.
