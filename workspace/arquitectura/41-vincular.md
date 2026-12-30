# C13. Vincular

**Hace.** Presenta un dispositivo nuevo: enseña un código o lee el del otro, compara los dibujos y deja la confianza hecha. Resuelve V1 a V8, V15 y E23.
**No hace.** No enciende Sync ni envía claves. El Noise y los dibujos ya son del núcleo (`kp-ffi`, paso 1 del plan), y aquí no se tocan.
**Va después** de C7, C8, C11 y C12.

## Partes, en `kp-connection`

| Parte | Su único trabajo |
| --- | --- |
| `LinkingMachine` | Los estados. Se conserva: es pequeña, pura y ya numera los intentos. Pierde los textos |
| `CodeOffer` | Un código: sus puertas, su caducidad y el primero que llega |
| `CodeReader` | De un código a un canal: LAN, y el servidor detrás |
| `Agreement` | Lo común a los dos lados: Noise, dibujos, confianza y sesión |
| `Linking` | La API. Une las anteriores |

```kotlin
class Linking {
    val state: StateFlow<LinkingState>
    suspend fun show(): LinkingState
    suspend fun read(code: String)
    fun answer(same: Boolean): Boolean
    fun cancel()
}
```

`LinkingFailure` se queda sin `text`: es un caso, y la frase la pone `app`. `Showing` dice también si por Internet no se puede llegar.

## El código

- **Enseñar no para lo demás.** Hoy, mientras hay un código en pantalla, nadie se reconecta en cinco minutos. Ahora el sitio (`SessionSlot`, `Linking`) se toma cuando alguien responde al código, o al leer uno.
- Vale 5 min. Si caduca sin que nadie lo use, se hace otro; si se estaba usando, falla (V1). Lleva la LAN, la sala del servidor o las dos; sin ninguna, `NoNetwork`. El primero que llega gana, y la otra puerta se cierra enseguida.
- **Cambia la red o el servidor** con el código en pantalla: caen las puertas de ese pase. Queda otra: el código sigue, y se dice cuál falta. No queda ninguna: se hace otro código. Quien ya entró termina, y si el servidor es otro no se guarda esa sala (E23). El pase y el servidor se comprueban justo antes de contestar, en las dos puertas.
- **Leer** comprueba todo lo que trae como si viniera de un extraño (V8): prefijo, 4096 caracteres, al menos una ruta, solo direcciones literales de la LAN, origen válido. Varias direcciones: carrera de 3 s, separadas 250 ms (V5). Después el servidor, si lo trae; con la LAN prohibida, directo a él. Un código de reconexión de alguien desconocido: hay que vincular (V6).
- El código es secreto: ni en el registro ni en `toString`.

## `Agreement`, en orden

1. `Forgetting.finish()`. Si no se puede leer la confianza, `Damaged`, y no se conecta.
2. Identidad con `readOrCreate`, y `TrustStore.open`. Leer un código de reconexión usa `read`: no crea.
3. Tomar el sitio. La sesión que haya sigue viva (V7).
4. Noise. El núcleo no dice aún quién es el otro, así que el que sigue en `leaving` se rechaza en el `commit` (límite de C8).
5. Dibujos. «No son iguales» termina aquí enseguida; al otro se le avisa aparte, 5 s como mucho (V3). «Son iguales» aún espera al otro (V4), y la persona puede cancelar.
6. `commit`, que llama el protocolo, ya con quién es: si no era de confianza, primero `SyncChoices.off` con él (V15), y si falla no se vincula.
7. `RouteBook.want`, y la sala si entró por ella. Si no se guarda, el vínculo vale y se registra.
8. Se entrega la sesión. La anterior se cierra ahora, no antes.

| Se corta o falla | Queda |
| --- | --- |
| Antes del `commit` | Nada, salvo la identidad si se creó, que se queda |
| Aquí se guardó y allí no | Aquí vinculado, y al conectar el otro lo rechaza: `Needs`, «vincúlalo otra vez». Repetir arregla los dos lados |
| Entre 6 y 8 | Vinculado; al abrir se le busca. Sin fila en `RouteBook` cuenta como que sí, salvo tras un archivo dañado |
| Ya era de confianza | Se renueva la sesión; Sync se queda como estaba |

**Dos a la vez:** empezar otro cancela el anterior, y lo que llegue de uno viejo se tira (V2). **Cancelar** después del `commit` no deshace el vínculo, y el estado lo dice: `Linked`. **La app pasa a segundo plano:** el código sigue hasta caducar; sin nadie delante, los dibujos no se aceptan solos.
**A la vez que olvidar el mismo:** van por el turno de `Forgetting` (C8).

## Se borra

`Joining.kt`, `inviteDevice` y lo que queda de `Hosting.kt`, `Invitation.kt`, `sasApproval`, `PairingStatus`, `loadOrCreateIdentity`, `Operation` y el resto de operaciones de `Controller`: ya no hay «ocupado». `PairingBootstrap.kt` se queda: es el formato que comparte con Desktop. El transporte por `127.0.0.1` sale de `main` si Desktop no lo escribe nunca en un código; quien lo haga lo comprueba antes.
