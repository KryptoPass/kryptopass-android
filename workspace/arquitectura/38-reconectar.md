# C11. Reconectar

**Hace.** Decide a quién se busca, cuándo y por dónde, y quién tiene la única sesión. Una sola regla para lo automático y lo que pide la persona. Resuelve F11, R17, E1 y E4 a E16.
**No hace.** No escucha (C12), no vincula (C13), no habla el protocolo (C15). El plan del núcleo no lo toca: las rutas de `kp-peers` se quedan en Kotlin sin fecha.
**Va después** de C4 y C10. Hay **una sesión a la vez**, como hoy: conectado uno, no se busca a los demás.

## Cuatro partes, en `kp-connection`

| Parte | Su único trabajo |
| --- | --- |
| `Recovery` | Función pura: `(Plan, Event, now, chance) → (Plan, List<Order>)`. Sin hilos, reloj, red ni registro |
| `SessionSlot` | Quién tiene el sitio. La única puerta para tomarlo y soltarlo |
| `Dialler` | Un intento: pase, canal, Noise y confianza. Devuelve una sesión o un caso |
| `LanSearch` | Oír anuncios en la LAN. Un dueño de mDNS; no decide nada |

`RecoveryLoop` las une: una cola, un hilo suyo que nunca es el principal, cumple las órdenes y devuelve sucesos. Es lo único que cambia el `Plan`.

```kotlin
sealed interface Link {
    class Off(val why: OffReason) : Link                    // ByPerson, ByOther, Needs(problem)
    class Waiting(val until: Instant?, val why: WaitReason, val tries: Tries) : Link   // Retry, Network, Peer
    class Connecting(val way: Way, val tries: Tries) : Link
    class Online(val way: Way, val since: Instant, val tries: Tries) : Link
}
sealed interface Way { class Lan(val route: LanRoute) : Way; class Relay(val route: RelayRoute) : Way }
```

**Sucesos:** `Known` (de confianza, y `Routes`), `Asked`, `Left`, `Net` (qué se permite, y edición), `Seen` (quién se anuncia y dónde), `Ended(motivo)`, `Entered`, `Failed(caso)`, `Open` (la app a la vista o en segundo plano elegido), `Clock`.
**Órdenes:** `Dial(device, way)`, `StopDial`, `Search(on)`, `WakeAt`. Cada intento y cada sesión llevan número, y sus sucesos también: el final de una sesión ya sustituida se tira.
**Dos relojes:** `now` es `elapsedRealtime`, que no salta con la hora y cuenta con el teléfono dormido. `Online.since` es la hora, solo para enseñarla.

## Reglas de `Recovery`

- **Por dónde.** LAN si está anunciado o hay dirección guardada, y las reglas la dejan; si no, el relay (E1). Una vía que falla pasa detrás de la otra en este ciclo; hoy se repite cinco veces la LAN muerta antes de probar Internet. Ninguna permitida: `Waiting(Network)`. Ninguna conocida: `Waiting(Peer)`, y se busca.
- **Cuándo.** 5 intentos: 2, 4, 8, 16 y 30 s, ±20 %, en 5 min; a mano, el primero ya (E9). Agotados, `Waiting(Peer)`: otro ciclo empieza si aparece en la LAN, cambia la red, se abre la app o lo pide la persona. 30 s conectado devuelven los intentos (E14).
- **Esperar no ocupa el sitio.** Hoy un aparato apagado retiene cinco minutos a los demás. Ahora marca quien antes venza; primero lo que pidió la persona. Un intento cada vez.
- **Sin red permitida no se gastan intentos** (E11), ni corren los 5 min. Un cambio adelanta una sola espera, y los que lleguen en 250 ms cuentan como uno (E10, R17). Aparecer en la LAN corta un intento por relay solo si aún no llegó a Noise (E12).
- **A quién.** `Wanted.Yes`, y que sea de confianza. `Asked` sí puede con `Routes.Unusable`. `Left`, olvidar o perder la confianza lo quitan en el acto (E16).
- **La app deja de estar abierta:** no empiezan ciclos nuevos ni búsquedas; el que corre se termina.

| La sesión o el intento acaba por | Pasa a |
| --- | --- |
| Canal, latido, plazo, cierre de la app del otro | `Waiting(Retry)` |
| Renovarla a propósito, aquí o allí (`SUPERSEDED`: Sync, bóveda, claves) | Vuelve enseguida, sin gastar intento. Desktop cuenta con ello. Si ese primero falla, o si se repite antes de 30 s de sesión, `Waiting(Retry)` |
| Lo que sea **antes de que Noise pruebe quién es** | `Waiting(Retry)`, y esa dirección pasa detrás. Cualquiera en la Wi-Fi puede anunciarse como tu ordenador: su fallo no dice nada de él. Hoy apaga la búsqueda |
| La persona, aquí | `Off(ByPerson)`. `RouteBook.leave` se escribe antes de cerrar (E4) |
| La persona, en el otro equipo | `Off(ByOther)`, con `leftThere`. Entra si llama |
| La identidad o la confianza **de aquí** no se pueden leer, el autenticado nos rechaza, o fallo de protocolo en una sesión ya autenticada | `Off(Needs)`, hasta que lo pida la persona (E13) |
| `UNPAIRED` dentro de la sesión | `Forgetting`, con `theyLeft` |
| TURN obligatorio y sin credenciales | `Waiting(Retry)`, y si lo pidió la persona se le dice |

## `SessionSlot`

`Free` · `Dialling(device)` · `Linking` · `Taken(device, session)` · `Leaving(device)`. Todo cambio va bajo su cerrojo, y nada espera ni llama a nadie con él cogido. Quien toma el sitio recibe un papel; soltarlo dos veces no hace nada, y un papel viejo no suelta el de otro.

| Quiere entrar | Se le deja |
| --- | --- |
| Un intento propio | Solo con `Free` |
| Uno de confianza que llama (E15) | **No ocupa el sitio hasta pasar Noise** (C12): decir un identificador no prueba nada. Entonces, y si `RouteBook.admits` lo deja, entra con `Free`; con `Dialling` a **otro**, que se cancela, porque un canal hecho vale más que un intento; o si la sesión que hay es con él: pudo reiniciarse. Con `Dialling` a él mismo se le rechaza antes de Noise: los dos lo hacen y el azar de la espera lo deshace, como hoy |
| La persona, para vincular o conectar | Quita `Dialling` y espera a que suelte. Una sesión que hay sigue hasta que la nueva sale bien (V7) |
| La app se cierra | Nadie más |

**Soltar siempre acaba.** `Dialling` cancelado y `Leaving` tienen 8 s para terminar bien; después se corta el canal, el sitio queda libre y el papel viejo no vale: si trae una sesión tarde, se cierra. `end` sí espera al final de verdad, y si no llega, C8 no da el olvido por hecho.
La sesión vieja se cierra con `SUPERSEDED` solo cuando la nueva ya pasó Noise y se comprobó la confianza. `end(device, unpaired)` es el `SessionEnd` de C8: vuelve cuando no queda nada suyo.

## `Dialler` y la red

Identidad con `read`, nunca crea. Confianza antes de marcar y otra vez con la sesión hecha. Pide el pase, y lo entrega con la sesión: al cambiar la red o las reglas, `RecoveryLoop` llama a `Passes.renewed(pass)`, nueva en `kp-net`: pide otra vez el mismo destino con las reglas de ahora, y da un pase nuevo solo si salen la misma red, la misma dirección propia, la misma forma de atar y las mismas direcciones de VPN. Si lo da, la sesión sigue con él; si no, o si algo no se puede leer, **se corta**. Hoy `holds` cae con cualquier edición. Mientras se pregunta no se envía nada. Un anuncio solo elige dirección; Noise sigue probando quién es. Direcciones: solo LAN literal, y gana el anuncio más nuevo (E6).
30 s para abrir el canal, u 8 s si es la LAN y además hay relay. Se cancela cerrando el canal, y al volver no queda nada abierto.
Buscar no abre sockets con pase: `Search(on)` solo con LAN permitida y redes leídas (R5). Respaldo propio de mDNS, 32 s de vida, 5 s por resolución y 16 como máximo, igual que hoy (E7, E8). Su vigilante de red se borra: avisa C3.

## Lo que se ve

`links: StateFlow<Map<DeviceId, Link>>`, sin direcciones en `toString` ni en el registro. `connect` responde `Connected`, `OtherConnected(device)`, `NotFound`, `NoWay(Refusal)`, `Needs(problem)` o `NotLinked`: casos, no frases. A los 45 s contesta `NotFound` y la búsqueda sigue. Cancelar la espera de `connect` no la para; `Left` sí.
Nada va al disco salvo `RouteBook`: si muere el proceso, al abrir se empieza con intentos nuevos.

## En dos pasos

1. `Recovery`, `LanSearch` y `Dialler`, sin usar todavía. 2. `SessionSlot` y `RecoveryLoop`, y se borra lo viejo en el mismo paso.

## Se borra

`Reconnection.kt`, `RecoveryAttempt.kt`, `Stopping.kt`, `recover` y `reconnectOnce` de `SessionRuntime`, `installSession`, y de `Controller`: `durableAttempt`, `durableEndpoints`, `pendingManual*`, `manualReconnectTimeouts`, `blockedDurablePeerIds`, `autoTriedEndpointKeys`, `resumeRequested`, `lastReconnectFailure`.
En `kp-transport`: `RecoverySignal`, `RecoveryRoutePolicy`, `RecoveryEndpointSelection`, `DurableRecoveryDiscovery`. Con ello se van las miradas a la red desde el hilo principal: `onDurableEndpointsChanged`, `resumeConnections` y `startDurableRecoveryDiscovery`.
En `Hosting.kt`, la invitación por relay vuelve a comprobar `passes.holds(pass)` antes de contestar, como ya hace la LAN.
