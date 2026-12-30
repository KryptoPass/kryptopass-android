# Conexión: diseño

Dispositivos vinculados: presentarlos, encontrarlos, mantener la sesión y usarla. Los números `F3`, `F5`… son los fallos de
`30-fallos-del-prototipo.md`; los casos, `21-casos-conexion.md`; el orden, `22-piezas-conexion.md`.

```
 app ── monta todo por constructor y pasa los ajustes ya leídos
  │
  ├─ kp-connection   Vincular · Reconectar · Esperar · Olvidar · Sesión ─┬─ Sync   (SyncPort)
  │      │                                                               ├─ Llaves (KeyPort)
  │      │                                                               └─ Permisos (ApprovalPort)
  │      ├──────────► kp-devices    libro de dispositivos, rutas, «lo desconectó la persona»
  │      ├──────────► kp-peers      identidad, confianza, Noise y dibujos (Core)
  │      └──────────► kp-transport  un canal de tramas por LAN, directo o TURN
  │                        │
  └──────────────────► kp-net       qué red se puede usar ahora: ajustes + hechos → permiso (Core)
```

Nadie apunta hacia arriba. `kp-connection` no conoce SQLite, OpenPGP ni el almacén de la bóveda: `SyncPort`, `KeyPort` y
`ApprovalPort` son interfaces pequeñas suyas que `app` cumple. `kp-sync` no se rediseña: lo borra el plan del núcleo en Rust y
queda detrás de `SyncPort`.

## Partes

| Parte | Módulo | Su único trabajo | No hace |
| --- | --- | --- | --- |
| `decide` | kp-net | Ajustes + hechos → permitido o bloqueado, y por qué | Leer nada |
| `NetworkGate` | kp-net | Qué se permite ahora y desde cuándo; anula lo anterior si algo cambia | Leer Android |
| `NetworkEyes`, `NetworkNotices` | kp-net | Mirar las redes una vez; avisar de que conviene volver a mirar | Decidir |
| `LanLane` | kp-net | Elegir por qué red sale un destino de la LAN | Abrir sockets |
| `NetworkPass` | kp-net | Permiso para abrir; caduca cuando cambia la red o la regla | Guardarse |
| Señalización LAN, señalización por servidor | kp-transport | Cruzar oferta y respuesta. Una clase cada una | ICE |
| `SdpPolicy` | kp-transport | Qué direcciones pueden salir en una oferta y entrar en una respuesta | Hablar con WebRTC |
| `IcePeer`, `FrameChannel` | kp-transport | El canal de WebRTC; partir y unir tramas | Señalización |
| `TurnCredentials` | kp-transport | Credenciales temporales, firmadas con la identidad | Elegir ruta |
| `IdentityStore`, `TrustStore` | kp-peers | Mi identidad; en quién confío y qué olvidos quedan a medias | Nombres |
| `DeviceCards` | kp-devices | Nombres, última vez, claves anunciadas | Confianza |
| `RouteBook` | kp-devices | Última ruta buena y si la persona lo desconectó | Reconectar |
| `Linking` | kp-connection | Enseñar o leer un código, comparar dibujos | Reconectar |
| `Recovery` | kp-connection | Cuándo y por dónde volver a intentar. Función pura | Abrir canales |
| `Hosting` | kp-connection | Escuchar en la LAN y en las salas | Decidir quién entra |
| `SessionSlot` | kp-connection | Quién tiene la sesión: la única puerta para tomarla y soltarla | Protocolo |
| `Session` | kp-connection | Saludo, latido, límites y turno de envío; reparte cada mensaje a su `Handler` | Sync, llaves |
| `Handler` de Sync, llaves, rutas y permisos | kp-connection | Una capacidad del saludo cada uno. Una nueva es otro `Handler`, no otra rama | Conocerse entre sí |
| `Forgetting` | kp-connection | Olvidar un dispositivo y terminarlo si se cortó | |

## Datos y dueños (acordado con datos)

| Dato | Dueño | Ausente | Dañado | Más nuevo |
| --- | --- | --- | --- | --- |
| Reglas de red, interfaz LAN, servidor, segundo plano | datos (`kp-settings`); aquí solo llegan | lo decide datos | no se conecta; `app` dice por qué | igual que dañado |
| Identidad del dispositivo | `IdentityStore` | se crea antes de la primera escritura de la bóveda, no al vincular | no se toca; se dice; no hay conexión, sí lectura de la bóveda | igual que dañado |
| Confianza y olvidos a medias | `TrustStore` | con identidad: vacía, y queda en el registro | no se confía en nadie; se dice; no se borra | igual que dañado |
| Rutas y «lo desconectó la persona» | `RouteBook` | se puede buscar | no se reconecta solo; la persona sí puede | igual que dañado |
| Salas | `RoomBook` | se crean | se tiran y se crean otras; se anuncian | igual |
| Sync con cada dispositivo | `SyncChoices` | apagado | apagado y se dice | igual |
| Libro de dispositivos | `DeviceCards` | nombre genérico | se aparta el fichero y se empieza otro; se dice | no se escribe encima |

La bóveda es de datos: se abre y se lee sin identidad ni dispositivos. Escribir pide autor, por una interfaz de `kp-vault` que cumple `IdentityStore`; el
historial pide nombres por otra, que cumple `DeviceCards`. Sin ajustes leídos no se abre ningún socket (F8): se leen en el momento de pedir permiso (C2).

## Máquinas de estados (tipos cerrados; un dueño cada una)

- **Permiso de red.** `Allowed(route)` · `Blocked(reason)`, para LAN e Internet por separado. Cada cambio es una edición nueva y anula los pases viejos.
- **Enlace con un dispositivo** (`Recovery`; sustituye a las banderas de F11): `Off(ByPerson | NeedsPerson(problem))` →
  `Waiting(until | ForNetwork | ForPeer)` → `Connecting(route, try)` → `Online(route)` → `Waiting`. Fallo de transporte: `Waiting`; fallo de
  identidad, confianza o protocolo: `NeedsPerson`. `ByPerson` se escribe en disco **antes** de cerrar. Es `(estado, suceso, ahora) → (estado, órdenes)`,
  una sola para la reconexión automática y la manual.
- **Sesión**: `Greeting` → `Running` → `Closing(reason)` → `Closed(reason)`. La razón dice si se reintenta.
- **Turno** (`SessionSlot`): ver C11. Quien entra desde fuera pasa entre dos intentos propios; durante uno, se le rechaza y la espera al azar lo deshace.
- **Vincular**: `Idle` · `Showing(code)` · `Joining` · `Comparing(drawings)` · `Refused` · `Failed(why)` · `Linked(device)`. Cada intento lleva número; lo que llega de otro se tira.
- **Recibir una llave**: `Offered` · `Receiving(n)` · `NeedsPassword(wrong)` · `Keeping` · `Kept(confirmed)` · `Refused` · `Failed`. Enviar:
  `WaitingAcceptance` · `Sending(n)` · `WaitingReceipt` · `Done` · `Refused` · `Failed` · `Unconfirmed`.
- **Identidad**: `None` · `Creating` · `Ready` · `Damaged`.

## Escrituras que pueden cortarse

- **Crear la identidad (F5).** 1, marca `creating` con el alias; 2, llave de Android; 3, ficha en un temporal; 4, renombrar; 5, quitar la marca. La
  identidad pública no se entrega a nadie antes del 4. Al arrancar: con marca y sin ficha, nadie llegó a conocerla: se borra ese alias y se empieza de
  nuevo. Con marca y ficha: solo falta el 5. Llave sin marca ni ficha, o ficha sin llave: `Damaged`, y no se regenera nunca.
- **Olvidar (F3).** 1, en una transacción de `TrustStore`, quitar la confianza y apuntar el olvido pendiente; 2, avisar por la sesión si sigue
  abierta y cerrarla; 3, permisos, salas, Sync, ruta y notas, cada uno repetible; 4, borrar lo apuntado. Al arrancar, antes de conectar, se
  terminan los pendientes. El nombre se conserva para el historial de la bóveda.
- **Vincular.** Certificar primero y encender Sync después, con la bóveda abierta. Si se corta en medio: vinculado, Sync apagado, y se ve así.

## `ws://` en la red local

El manifiesto prohíbe el tráfico sin cifrar, y OkHttp lo obedece: en Release la LAN no conectaría (leído en el código, no probado). Propuesta: el
manifiesto se queda estricto y la señalización LAN usa un cliente WebSocket propio y pequeño sobre el socket que da `NetworkPass`, que solo acepta
direcciones IP literales de LAN, sin nombres, sin redirecciones y con topes. El formato con Desktop no cambia. Descartado: permitirlo por configuración de red
(no admite rangos de IP: habría que abrirlo para toda la app) y TLS (cambia el contrato). Como salta a propósito una prohibición propia, lo decide el
usuario: `decisiones.md`.
