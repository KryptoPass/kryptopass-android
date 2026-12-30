# Conexión: casos reales del prototipo

Cada caso lo tiene que resolver el diseño de la pieza indicada. Los que conviene probar van a `40-casos-para-probar.md`. Rutas: `T/` es `modules/kp-transport/src/main/kotlin/org/kryptopass/transport/` y `C/`, igual en
`modules/kp-connection` (`…/connection/`). Leído en el código, no reproducido.

## Red
| # | Caso | De dónde | Pieza |
| --- | --- | --- | --- |
| R1 | «Solo por VPN» sin VPN: Internet bloqueado, LAN no | `T/NetworkPolicy.kt:37-72` | C1 |
| R2 | «Red local con VPN» apagado: el motivo se perdía al traducirlo a «ruta ambigua» | `T/NetworkPolicy.kt:85` | C1 |
| R3 | VPN cuyas direcciones no se leen: Internet bloqueado | `T/NetworkPrivacyController.kt:261-269` | C1, C4 |
| R4 | Dos redes del mismo tipo: WebRTC no las distingue; bloqueado | `T/NetworkPrivacyController.kt:210,233` | C1, C4 |
| R5 | No se puede leer la lista de redes: bloqueado, con su motivo | `T/NetworkSnapshots.kt:42-48` | C1, C3 |
| R6 | No se puede leer la red de salida: cuenta como VPN, no como «sin VPN» (el prototipo dejaba la LAN aunque estuviera apagada con VPN) | `T/NetworkSnapshots.kt:28-34` | C1, C3 |
| R7 | Contar también las redes sin Internet: WebRTC las usa | `T/NetworkSnapshots.kt:49` | C3 |
| R8 | Red con VPN y Wi-Fi a la vez: manda la VPN | `T/NetworkSnapshots.kt:134` | C3 |
| R9 | Señal, ancho de banda y «validada» no son un cambio | `T/NetworkFingerprint.kt:27` | C3 |
| R10 | Un cambio en otra red no corta la sesión; uno en la de salida, sí | `T/NetworkPrivacyController.kt:307-318` | C3 |
| R11 | El registro del aviso de red falla: se lee igual al pedirlo | `T/NetworkPrivacyController.kt:86` | C3 |
| R12 | VPN que deja fuera la LAN: atarse al Wi-Fi da EPERM; se abre en la VPN y el sistema lo saca por la LAN | `T/NetworkPrivacyController.kt:30-35,172` | C4 |
| R13 | La interfaz elegida solo reduce; si ya es la de salida, no cambia nada | `T/NetworkPrivacyController.kt:123-126` | C4 |
| R14 | Tener salida a Internet no prueba que se llegue a una dirección LAN | `T/LanRouteReachability.kt:6` | C4 |
| R15 | Los bits de los subtipos de móvil faltan en la clase de WebRTC | `T/NetworkPolicy.kt:107` | C1 |
| R16 | Android 17 sin permiso de red local: solo Internet | `C/Joining.kt:120-127` | C4 |
| R17 | Cambia la red: se cancela lo que corre, y se reanuda 250 ms después | `C/Networking.kt:33-73` | C11 |
| R18 | Reglas dañadas, ausentes y «elegido que no» son tres cosas | `T/NetworkRulesStore.kt:28` | C2 |
| R19 | Con VPN, el Wi-Fi cambia sin que cambie la salida: el pase de LAN de la red anterior ya no vale | `T/NetworkPrivacyController.kt:143-154` | C4 |
| R20 | El teléfono escucha con una VPN que deja fuera la LAN: el canal se ataría al Wi-Fi (EPERM, R12). Con la conexión aceptada ya se sabe la dirección del otro, y se pide un pase para ella. Sin probar | `T/WebRtcTransport.kt:588` | C12, C16 |
| R21 | Una VPN puede excluir la LAN con rutas de exclusión (Android 13): están en su lista de rutas, y el prototipo las contaba como si pasaran por ella | `T/NetworkPrivacyController.kt`, `vpnExcludedLanNetwork` | C4 |

## Encontrarse y reconectar
| # | Caso | De dónde | Pieza |
| --- | --- | --- | --- |
| E1 | LAN primero, Internet después | `T/RecoveryRoutePolicy.kt:13` | C11 |
| E2 | Una sesión por LAN no borra la ruta de Internet conocida | `C/RecoveryMetadataStore.kt:46-51` | C10 |
| E3 | La ruta se guarda solo tras un saludo autenticado | `C/SessionRuntime.kt:1213` | C10 |
| E4 | «Desconectado por la persona» se conserva aunque no haya ruta, y se escribe antes de cerrar | `C/RecoveryMetadataStore.kt:124`, `C/SessionRuntime.kt:168` | C10, C11 |
| E5 | IPv6 local de enlace: rechazada; 100.64/10: válida | `T/LanAddress.kt:9-32` | C4 |
| E6 | Desktop reiniciado: gana su anuncio más nuevo | `T/RecoveryEndpointSelection.kt:8` | C11 |
| E7 | El descubrimiento de Android falla: hay consulta mDNS propia | `T/LanDiscovery.kt:99,323` | C11 |
| E8 | Anuncios: 32 s de vida, 5 s por resolución, máximo 16 | `T/LanDiscovery.kt:497-503` | C11 |
| E9 | 5 intentos: 2, 4, 8, 16 y 30 s, ±20 %, en 5 min; el primero a mano, inmediato | `C/Limits.kt:33-47` | C11 |
| E10 | Un aviso de red acorta una sola espera | `C/RecoveryAttempt.kt:49,91` | C11 |
| E11 | Sin Internet, la ruta de Internet espera y no gasta intentos | `C/RecoveryAttempt.kt:459` | C11 |
| E12 | Aparece en la LAN mientras se espera Internet: se cambia | `C/RecoveryAttempt.kt:411` | C11 |
| E13 | Fallo de identidad, confianza o protocolo: para hasta que la persona lo pida | `C/RecoveryAttempt.kt:207-239` | C11 |
| E14 | 30 s de sesión estable devuelven los intentos | `C/SessionRuntime.kt:1301` | C11 |
| E15 | Los dos se buscan a la vez: entra el de fuera y se espera a soltar el propio, 8 s como mucho | `C/Hosting.kt:28-38,103` | C11 |
| E16 | Se pierde la confianza mientras se espera: se deja de intentar | `C/RecoveryAttempt.kt:438` | C11 |
| E17 | Sala: 3 h más hasta 2 h al azar; el servidor corta a las 6 h; reintento 2 s a 60 s | `C/DeviceHosting.kt:303-392` | C12 |
| E18 | Latido de la sala cada 45 s: los intermediarios cortan a los 100 s | `C/DeviceHosting.kt` | C12 |
| E19 | Android niega el servicio desde segundo plano: no revienta | `C/HostingService.kt:28-35` | C12 |
| E20 | Petición HTTP rota, lenta o enorme: 5 s, 8 KiB, 256 KiB | `C/LanSignaling.kt:33-118` | C12 |
| E21 | Al arrancar, la lista de vinculados está vacía hasta que se lee: «aún no se sabe» no es «ninguno», y no puede parar el servicio | `app/…/services/AppServices.kt`, `follow()` | C6 (`Linked`), C12 |
| E22 | Cambia el servidor mientras se crea una sala: se quitan las del viejo, nunca la recién creada en el nuevo | `C/Hosting.kt`, `dropRoomsOfOtherServers` | C2, C12 |
| E23 | Cambia el servidor, o pasa a nulo, con un código en pantalla: se deja de esperar en el viejo y la LAN sigue; quien ya entró termina, sin guardar esa sala | `C/Hosting.kt`, `inviteDevice` | C2, C13 |
| E24 | Alguien llama justo después de un cambio de reglas o de servidor: no se le contesta | `C/DeviceHosting.kt`, `lanLoop` y `roomLoop` | C2, C12 |

## Vincular, identidad y olvidar
| # | Caso | De dónde | Pieza |
| --- | --- | --- | --- |
| V1 | Código caducado que nadie usaba: se hace otro; si se usaba, falla | `C/Linking.kt:72` | C13 |
| V2 | Respuesta de un intento cancelado: se tira | `C/Linking.kt:45-68` | C13 |
| V3 | «No son iguales» termina aquí enseguida y se avisa al otro | `C/Linking.kt:97` | C13 |
| V4 | «Son iguales» aún espera al otro | `C/Linking.kt` | C13 |
| V5 | Varias direcciones: carrera de 3 s, separadas 250 ms; después el servidor | `C/Joining.kt:128-222` | C13 |
| V6 | Código de reconexión de un desconocido: hay que vincular | `C/Joining.kt:109` | C13 |
| V7 | La sesión que había se cambia solo si la nueva sale bien | `C/Controller.kt:234` | C13 |
| V8 | Código que no empieza por `kp1:`, de más de 4096, o sin ninguna ruta: roto; sus direcciones se comprueban otra vez | `C/PairingBootstrap.kt:104-160` | C13 |
| V9 | Identidad a medio crear y dañada son distintas | F5, `C/IdentityStore.kt:74,155` | C7 |
| V10 | Confianza ausente con identidad: vacía, y se registra | `C/Hosting.kt:422` | C8 |
| V11 | Olvido cortado en cualquier punto: no es de confianza y se termina al arrancar | F3, `C/Forgetting.kt:106-111` | C8 |
| V12 | El otro nos olvidó (`UNPAIRED`): se olvida aquí también | `C/SessionRuntime.kt:267` | C8 |
| V13 | Nombres: 64 bytes, sin caracteres de control ni de dirección | `C/DeviceNotes.kt:96-122` | C6 |
| V14 | El nombre de un olvidado sigue en el historial | `C/DeviceNotes.kt:56` | C6 |
| V15 | Se olvidó un dispositivo y no se pudo borrar su marca de Sync: al vincularlo otra vez, Sync empieza apagado | Revisión de C6 | C8, C9 |
| V16 | Una escritura cortada de la confianza deja un `-journal`, y hoy eso cuenta como daño para siempre | `C/TrustStore.kt:427` | C8 |

## Sesión, Sync y llaves
| # | Caso | De dónde | Pieza |
| --- | --- | --- | --- |
| S1 | Saludo 30 s; latido cada 3 s y respuesta en 6 s | `C/Limits.kt` | C15 |
| S2 | Segundo saludo o mensaje desconocido: fallo de protocolo | `C/SessionRuntime.kt` | C15 |
| S3 | Cerrar dos veces no revienta | `modules/kp-peers/…/PairingApi.kt:365` | C15 |
| S4 | Un envío por turno: latido, permisos, llave, Sync | `C/SessionRuntime.kt` | C15 |
| S5 | La confianza se mira cada segundo | `C/SessionRuntime.kt:431` | C15 |
| S6 | Falla Sync: la sesión sigue; reintento a 5, 15, 60 y 300 s; un saludo del otro lo adelanta, salvo en los 2 s siguientes | `modules/kp-sync/…/SyncRetry.kt` | C15 |
| S7 | Certificar antes de encender Sync; si la persona cancela, no se le pregunta por las demás | `C/Connection.kt:286-316` | C9 |
| S8 | Ganar o perder la última llave renegocia, nunca durante un envío | `C/SessionRuntime.kt:705` | C15 |
| S9 | Hay clave y la bóveda falta o no se abre: Sync en pausa y la sesión sigue, como sin claves | `C/SessionRuntime.kt:288-292` | con el paso 2 de D4; C9, C15 |
| S10 | Se aparta la bóveda con el almacén abierto: el abierto seguiría escribiendo en el archivo apartado. Antes se cortan las sesiones y se suelta | `C/VaultSync.kt`, `store`; `C/Controller.kt`, `syncBindings` | C17 |
| S11 | Se empieza otra bóveda: sin certificados ni revocaciones, Sync no puede seguir encendido | `C/VaultSync.kt`, marcas `.bind` | C17 |
| S12 | Se perdieron las revocaciones: el certificado viejo de un retirado puede llegar por otro equipo. Por ahora no se empieza otra bóveda | D7 | C18, aplazada |
| L1 | Llega una llave que nadie espera: se rechaza y se puede ofrecer otra vez | `C/KeyReceiver.kt:122-141` | C14 |
| L2 | Llave que ya está, sin contraseña, sin parte privada o distinta de la ofrecida: rechazada | `C/KeyReceiver.kt:230-239,739` | C14 |
| L3 | Contraseña mala: se vuelve a pedir, sin repetir el envío | `C/KeyReceiver.kt:585` | C14 |
| L4 | Guardada pero sin recibo: se dice que está guardada | `C/KeyReceiver.kt:418-428` | C14 |
| L5 | Fallo al guardar: se mira el disco antes de decir que no | `C/KeyReceiver.kt:506` | C14 |
| L6 | Trozos en camino después de cancelar: se ignoran sin cerrar la sesión | `C/KeyReceiver.kt:152-158` | C14 |
| L7 | Recibir caduca a 120 s y enviar a 300 s | `C/KeyReceiver.kt:788`, `C/KeySender.kt:234` | C14 |
| L8 | Cancelar o cortar tras enviar todo: «no se sabe si llegó» | `C/KeySender.kt:152-180` | C14 |
| L9 | El recibo demuestra la llave con un reto cifrado para ella | `C/KeySender.kt:137` | C14 |
| L10 | La sesión se corta con la llave ya guardada y antes de encender Sync: hoy Sync queda apagado con ese equipo sin decirlo | `C/SessionRuntime.kt`, `enableSync` del receptor | C14 |

## Canal
| # | Caso | De dónde | Pieza |
| --- | --- | --- | --- |
| W1 | «Completo» puede llegar con solo la dirección local: se espera un candidato útil | `T/WebRtcTransport.kt:747` | C16 |
| W2 | TURN espera 5 s y STUN 3 s; tope 15 s | `T/WebRtcTransport.kt:752,2179` | C16 |
| W3 | Un candidato fuera de la VPN: se rechaza la oferta entera | `T/WebRtcTransport.kt:1147` | C16 |
| W4 | Un candidato que no se puede comprobar: se quita solo ese | `T/WebRtcTransport.kt:1153` | C16 |
| W5 | Solo relay sin TURN: falla, sin bajar a directo | `T/InternetSdpPrivacy.kt:58` | C16 |
| W6 | Compresión de WebSocket: se quita, y la entrada tiene tope | `T/WebRtcTransport.kt:847` | C5, C16 |
| W7 | LAN con VPN: WebRTC sin su vigilante de red | `T/WebRtcTransport.kt:585` | C16 |
| W8 | El canal puede llegar ya abierto | `T/WebRtcTransport.kt:1965` | C16 |
| W9 | Lo ya recibido se entrega antes de cerrar | `T/WebRtcTransport.kt:1565` | C16 |
| W10 | `ws://` en la LAN con el manifiesto de Release | `app/src/main/AndroidManifest.xml` | C5 |
| W11 | Los errores nunca llevan direcciones | `T/WebRtcTransport.kt:1514` | C16 |
