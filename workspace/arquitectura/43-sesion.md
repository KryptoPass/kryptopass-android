# C15. Sesión

**Hace.** Mantiene una sesión autenticada: saludo, latido, límites, turno de envío, y cada mensaje a quien lo entiende. Resuelve S1 a S6, S8 y S9. Cierra los fallos 10, 11 y 12.
**No hace.** No abre canales, no reconecta (C11), no sabe de Sync, claves ni permisos. `kp-protocol` y Noise ya son del núcleo; el motor de Sync lo será, y queda tras una interfaz.
**Va después** de C9 a C14.

## `Session` y los `Handler`, en `kp-connection`

```kotlin
/** One capability of the session. It does not know the others, and only the thread of the session calls it. */
interface Handler : AutoCloseable {
    val takes: Set<MessageType>
    /** Adds to our hello what this can do. */
    fun offer(hello: SessionHello): SessionHello
    /** Both hellos are known. */
    fun met(theirs: SessionHello)
    fun on(message: Message<*, *>): Verdict              // Fine, Broken, Ends(reason)
    /** At most one, so that the others get their turn. */
    fun next(): Outgoing?
    /** When it wants to be asked again without a message. Null: only when something arrives. */
    fun wake(): Long?
    /** The session must not be renewed now. */
    val busy: Boolean
}
class Session(link: EstablishedSession, trusted: () -> Boolean, handlers: List<Handler>, clock: Clock) {
    fun run(): SessionOver
    fun close(reason: CloseReason)
    val state: StateFlow<Stage>          // Greeting, Running, Closing(reason), Closed(reason)
}
```

`run` ocupa un hilo. Lo de fuera entra por una cola y nunca toca un `Handler` desde otro hilo: desaparecen los cerrojos repartidos.

| `Handler` | Hace | Detrás de |
| --- | --- | --- |
| `RouteHandler` | Dirección del saludo y sala anunciada → `RouteBook`; anuncia la nuestra | C10, C12 |
| `CardHandler` | Nombre y claves que dice tener → `DeviceCards`. Solo para enseñar | C6 |
| `ApprovalHandler` | Peticiones y respuestas | `Approvals`, que se queda igual |
| `KeyHandler` | Clave de un equipo a otro | C14 |
| `SyncHandler` | Rondas, pausa y reintentos | `SyncEngine` |

**Turno:** respuesta al latido, permisos, clave, Sync (S4). Uno por vuelta. Es el orden de la lista: añadir algo es otra clase, no otra rama. Un tipo que no es de nadie, o antes del saludo, o de algo no acordado, es fallo de protocolo.

## Reglas

- **Saludo:** 30 s (S1), uno solo (S2), con el identificador que probó Noise. Hasta entonces no se escribe nada en ningún sitio.
- **Latido** (`Heartbeat`, puro): cada 3 s, 6 s para responder, números seguidos, 32 pendientes como mucho. Un cambio de red que renueva el pase pide uno ya.
- **Límites** por canal y tipo, los de hoy. Fragmentos de datos solo por el canal de datos.
- **Confianza:** `Forgetting` corta la sesión en el momento. Además se mira el disco al empezar, tras el saludo y cada 30 s; hoy cada segundo (S5), que solo hacía falta porque nadie avisaba.
- **Renovarse** (S8): cambia tener o no tener claves, Sync se enciende o se apaga, o la bóveda se pide o vuelve. Se cierra con `SUPERSEDED` cuando ningún `Handler` está `busy`, y espera como mucho lo que dura una clave. Si se pide la bóveda, no espera.
- **Cierre:** se manda el motivo si el canal vive, 3 s como mucho; se cierran los `Handler` en orden inverso; se cierra el canal; se responde el motivo a C11. Cerrar dos veces no hace nada (S3). Un `Handler` que falla no impide cerrar los demás.

## Sync en la sesión

```kotlin
/** What kp-sync does today, and the shared core will do. */
interface SyncEngine : AutoCloseable { /* start, on, next, tick, restart, askRound, state, progress */ }
```

`SyncHandler` pide el préstamo al empezar y lo devuelve al cerrar, después del motor. Sin claves, sin bóveda o apagado: no hay motor, se saluda con versión 0, y lo que llegue tarde se tira (S9). Si falla, la sesión sigue; se reintenta a los 5, 15, 60 y 300 s, y un saludo de Sync del otro lo adelanta, salvo en los 2 s siguientes (S6). `SyncRetry` se queda. Solo un equipo que ya no es de confianza termina la sesión.
**Lo que se ve** sale de una función pura sobre el progreso, con su reloj: sin temporizadores en el hilo principal. La última ronda se guarda en `DeviceCards`, como ahora.

| Pasa a la vez o se corta | Queda |
| --- | --- |
| Cierran dos con motivos distintos | Vale el primero, salvo que lo que pide la persona, desconectar u olvidar, gana a renovar mientras no se haya enviado el motivo |
| Se pide una ronda sin motor | Se responde que no, y no se reconecta por ello |
| Se corta en medio de una ronda | La bóveda cambia por lotes enteros; la ronda siguiente sigue |
| Muere el proceso | Nada propio en el disco |

## Lo que queda de `Connection`

Una fachada sin lógica: `Linking`, `Links` (C11), `KeyExchange`, `SyncChoices` y red. `Reply.Failed(String)` desaparece. Se construye en `app`, por constructor.

## En dos pasos, y se borra

1. `Session`, `Heartbeat` y los `Handler`, sin usar. 2. Se cambia y se borran `SessionRuntime.kt`, `Controller.kt`, `ControllerState.kt`, `SyncRounds.kt`, `SyncActivity.kt`, `Limits.kt` (cada límite va con su dueño), y lo que quede de `PairingStatus`.
