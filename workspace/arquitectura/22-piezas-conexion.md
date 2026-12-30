# Conexión: piezas en orden

Cada una se puede escribir de una vez, deja la app funcionando y borra lo que sustituye. Ficha propia para cada una, `23-…` en adelante.
La columna «Falla» son los fallos del crítico que cierra.

| Pieza | Qué queda | Depende de | Se borra | Falla |
| --- | --- | --- | --- | --- |
| C1 La regla de red | `kp-net`: `decide` sobre el Core | | `NetworkPolicy.kt` | |
| C2 Ajustes dados | Reglas, servidor y segundo plano entran por constructor | C1; entra junto con la D3 de datos, nunca sola | `NetworkRulesStore`, preferencias de servidor y de `HostingService` | 1, 2, 8, 13 |
| C3 La red de ahora | `NetworkLook`, `readingOf` y avisos | C1, C2 | `NetworkSnapshots`, `NetworkFingerprint` | 14 |
| C4 Pases | `LanLane` y `NetworkPass` | C2, C3 | `NetworkPrivacyController`, `LanRouteReachability` | 14 |
| C5 Señalización LAN | Cliente WebSocket propio | C4 y el sí del usuario | `ws://` por OkHttp en `WebRtcTransport` | |
| C6 Fichas de dispositivos | `DeviceCards` y `Linked` | D3 y D13 de datos | `DeviceNotes` | 2 |
| C8 Confianza y olvidar | `TrustStore` y `Forgetting` | C6; va antes que C7 por el caso V16 | el `TrustStore` viejo y `Forgetting.kt` | 3 |
| C7 Identidad | `IdentityStore` con creación que se puede cortar | | el `IdentityStore` viejo | 5 |
| C9 El almacén se da | Sync recibe la bóveda por `SyncPort` | C7; entra junto con la D15 de datos | la apertura en `VaultSync` | 15 |
| C10 Rutas | `RouteBook` | C8 | `RecoveryMetadataStore` | 2 |
| C11 Reconectar | `Recovery` y `SessionSlot` | C4, C10 | `Reconnection`, `RecoveryAttempt` y la recuperación de `SessionRuntime` | 10, 11 |
| C12 Esperar | `Hosting` y `RoomBook` | C4, C11 | `Hosting`, `DeviceHosting`, `Connection.get()` | 9 |
| C13 Vincular | `Linking` | C7, C8, C11 | `Joining`, `PairingBootstrap` | 10 |
| C14 Llaves | Los dos `Handler` de llaves | | `KeyReceiver`, `KeySender` | 12 |
| C15 Sesión | `Session` y el resto de `Handler` | C9 a C14 | `SessionRuntime` y `Controller` | 10, 11, 12 |
| C16 Canal | `SdpPolicy`, `IcePeer`, `FrameChannel`, en tres fichas | C4, C5 | `WebRtcTransport` | 12 |
| C17 Soltar la bóveda | `withoutVault` y préstamos en `VaultSync`; se hace en cuanto datos la necesite para D7, no al final | paso 2 de D4 | aperturas sueltas de `VaultSync` | |

C6 y C7 no dependen de la red.

## Lo que piden las pantallas y otras piezas

- **El caso y no la frase** (`50-contexto-avisos.md`). Al acabar, ningún texto que lea la persona sale de `kp-connection`: cada fallo es un valor con nombre, y las palabras las pone `app`, como en `Answers.kt` y `VaultWords.kt`. No se hace
  de golpe ahora: las frases están en `Reconnection`, `KeySender` y `KeyReceiver`, que se borran. Cada pieza trae sus casos y quita las suyas: **C11**, no poder conectar; **C13**, `LinkingFailure` sin su `text`; **C14**, enviar y recibir llaves;
  **C15**, lo que quede en `Connection`, y `Reply.Failed` deja de llevar un `String`. Quien las escriba avisa a datos, que lleva los textos de `app`.
- **C14:** «clave de prueba» no es un caso que se enseñe: esa oferta se rechaza y solo va al registro. `sendKey` recibe la huella de la clave de la bóveda (`vaultKey`, D6), nunca la primera de la lista; puede entrar antes, con D6.
- **C12:** el anuncio en la red local sale hoy por todas las redes, aunque se escuche solo en la del pase. Desde Android 13 se puede pedir una: `NsdServiceInfo.setNetwork`. Buscar tampoco pide pase, solo mira la regla y el permiso; decidir ahí y en C11
  qué hace si las redes no se pueden leer.
- **C11, como tarde:** en `Hosting.kt`, la invitación por el servidor vuelve a mirar `passes.holds(pass)`, y no solo el servidor, antes de abrir `RelayHostSocket` y de `announceSession`. Hoy lo tapa la cancelación, unos 200 ms tarde.
