# Los 15 fallos del prototipo que importan

Del crítico, 2026-12-29. Leído en el código, sin ejecutarlo: los casos son deducidos del código, no reproducidos. Ordenados por
el daño a la persona y después por lo que estorban al cambio. Cada caso debe acabar en un test de la pieza que lo sustituya.

Rutas cortas: `connection/` es `modules/kp-connection/src/main/kotlin/org/kryptopass/connection/`; `transport/`, `store/`, `vault/` y
`keystore/`, igual con su módulo; `app/` es `app/src/main/java/org/kryptopass/android/`.

## Protecciones que se apagan o datos que se pierden

1. **«Solo por VPN» se apaga sola.** El dato se guarda dos veces: `app/services/AppSettings.kt:104` (fichero `settings`) y
   `transport/NetworkRulesStore.kt:21` (`kp_network_settings_v1`). Al arrancar, `app/services/AppServices.kt:85` copia el primero sobre
   el segundo. Casos: (a) una actualización en la que `settings` aún no existe y la red sí tenía `vpn_only=true`: gana el valor
   por defecto, `false`; (b) `settings` ilegible: igual; (c) el proceso muere entre el `commit` de la red y el `apply` de
   `AppSettings.kt:111`: al volver gana el valor viejo.
2. **La defensa contra ajustes dañados no se activa con un fichero dañado.** `transport/NetworkRulesStore.kt:28` dice que cierra si hay
   corrupción, pero solo ve excepciones de tipo. Con el XML roto, Android lo escribe en el registro y entrega un mapa vacío
   (`SharedPreferencesImpl.java:182`, API 37): sale `vpnOnly=false` y `healthy=true`. Ausente, dañado y «elegido que no» tienen que ser
   tres respuestas distintas. Lo mismo vale para todo lo que hoy está en `SharedPreferences`.
3. **Desvincular a medias deja el dispositivo autorizado.** `connection/Forgetting.kt:106-111` borra el Sync, las rutas y las notas, y la
   confianza al final. Si muere o falla antes de la línea 111, sigue siendo de confianza y además se perdió el «desconectado» que
   lo frenaba: sin ficha de ruta, `connection/RecoveryMetadataStore.kt:96` permite volver a conectar solo. Quitar la confianza va
   primero, y el resto tiene que poder terminarse al arrancar.
4. **Un corte la primera vez deja la bóveda inservible.** `store/AndroidVaultStore.kt:642-659`: crea el fichero vacío y después el esquema.
   Si muere en medio o no hay espacio, la próxima vez existe, no pasa `validateHeader` y no se abre nunca más. Un fichero a medio
   crear no es una bóveda dañada: hace falta distinguirlos o crearla aparte y renombrarla.
5. **Lo mismo con la identidad, y arrastra a la bóveda.** `connection/IdentityStore.kt:74-84` crea la llave de Android y luego escribe la
   ficha. Con la llave y sin ficha, `:155` responde `PROFILE_MISMATCH` para siempre. `connection/VaultSync.kt:100-106` no abre la bóveda
   sin identidad, así que una avería de la conexión impide leer las contraseñas propias.
6. **Una bóveda sin su clave se enseña como app nueva.** `app/services/AppAccess.kt:69-70` solo mira las llaves: sin ninguna, `Missing`, y la
   pantalla ofrece crear. `create` (`:104`) tampoco mira si ya hay bóveda: la clave nueva queda delante de datos cifrados para otra.
   Y al revés: con la llave abierta y la bóveda ilegible, el estado es `Open`; `vault/VaultRepository.kt:85` tira la respuesta de `read`
   y la lista se queda en nulo, que `VaultPage.kt:64` pinta como nada. Ni error ni salida.
7. **Una llave dañada cierra todas.** `keystore/KeyShelf.kt:36-42` lee todas en un `map` y cualquier fallo da `DamagedKeysException`, aunque su
   propio comentario dice que lo que le pasa a una no toca a las demás. Una clave secundaria rota impide abrir la bóveda con la
   primera, que está bien. El diseño aprobado de `kp-keystore` no se toca: es cómo se cuenta el daño, y si cambia
   `KeyList.Damaged` hay que preguntarlo.
8. **Las reglas de red llegan tarde y sin respuesta.** `Connection.start` pone en marcha la conexión en `app/services/AppServices.kt:39` y las
   reglas entran después en una corrutina (`:84-87`). Si no se guardan, la persona solo tiene una línea en el registro y el
   interruptor sigue marcado. Las reglas deben ser un dato de construcción, y un cambio que falla tiene que volver a la pantalla.

## Lo que impide cambiar

9. **Globales con estado.** `connection/Connection.kt:451-462` (`only`, `get()`), del que cuelga `connection/HostingService.kt:36,55`;
   `app/platform/Windows.kt:36` (la ventana de delante, usada desde ajustes, claves, acceso, portapapeles, preguntas y avisos);
   `app/platform/Questions.kt:15` y `keystore/Keystore.kt:599`. Con dos ventanas (app y autorrelleno) la pregunta sale en la que esté
   delante, no en la que la pidió. Ninguno se puede probar sin Android.
10. **`Controller` es una bolsa de estado compartido.** `connection/Controller.kt:63-125`: unas 50 propiedades, casi todas visibles en el módulo, un `operationLock` que toman
    13 ficheros y extensiones de `Controller` repartidas por la carpeta. Está partido en ficheros, no en responsabilidades:
    cualquiera cambia `activeSession` o `blockedDurablePeerIds`. Repartirlo otra vez en más ficheros sería el mismo fallo.
11. **Estados que son combinaciones de banderas.** El de una conexión sale de `operation`, `activeSession`, `durableAttempt`,
    `resumeRequested`, `profileReady`, `hostingForeground`, `hostingKeepAlive` y cuatro mapas de pendientes (`connection/Controller.kt:91-116`),
    más `request`, `completed` y `humanStopRequested` de cada sesión (`connection/SessionRuntime.kt:83-91`). Nadie puede enumerar los válidos.
12. **Clases que lo hacen todo.** `transport/WebRtcTransport.kt` (2534 líneas: señalización, SDP, ICE, privacidad, tramas y estadísticas),
    `connection/SessionRuntime.kt` (1650: saludo, mensajes, Sync, llaves, aprobaciones y recuperación), `store/AndroidVaultStore.kt` (1049:
    esquema, permisos de ficheros, consultas y reglas de qué guardar), `connection/KeyReceiver.kt` (790).
13. **Los módulos leen sus propios ajustes, y hay dos dueños.** Servidor: `connection/Connection.kt:87-90` y `AppSettings.kt:105`. Segundo
    plano: `connection/HostingService.kt:68`, por defecto `false`, y `Choices.background`, por defecto `true`. Red: el punto 1. TURN:
    `transport/TurnBrokerConfig.kt:43` lee un fichero propio que puede cambiar la política (`connection/Networking.kt:127`). Cada copia nueva
    puede repetir el punto 1.
14. **La lógica pide `Context` y sistema de verdad.** `vault/VaultRepository.kt:56`, `connection/VaultSync.kt:34`, `connection/Controller.kt:53` y
    `transport/NetworkPrivacyController.kt:42`; la hora se lee en medio (`VaultRepository.kt:164`, `AndroidVaultStore.kt:504,511`). Por eso los
    casos de arriba (corte, sin espacio, reloj cambiado) no tienen test: hoy no se pueden provocar.
15. **La conexión es dueña de la bóveda.** `connection/VaultSync.kt:185-188` abre y guarda el `AndroidVaultStore`, y la app se lo pide a la conexión
    (`AppServices.kt:41-43`). `kp-connection` conoce así el almacén, las llaves, Sync y el transporte. La bóveda tiene que abrirse sin
    saber que existen otros dispositivos; Sync la recibe por una interfaz pequeña. Afecta a los dos arquitectos: hay que decidir
    entre ambos quién es dueño del almacén y quién de la identidad que firma.

## Lo que voy a exigir en las fichas por esto

- Qué se ve con el dato **ausente, dañado y de una versión más nueva**, por separado. «Valor por defecto» solo vale para ausente.
- El orden de las escrituras cuando hay más de una, y qué queda si se corta entre cada dos.
- Quién es el dueño de cada dato, con el fichero. Si aparece en dos fichas, se devuelven las dos.
- Una protección que no se puede leer o guardar queda en lo más estricto y se dice en pantalla.
