# C16. El canal

**Hace.** Da un canal de tramas por WebRTC, por la red local, directo o por TURN, dentro de un pase. Resuelve W1 a W9 y W11, y R20 con C12.
**No hace.** No decide por dónde (C11) ni si se puede (C4), y no sabe quién hay al otro lado. El plan del núcleo deja el SDK de WebRTC en Android, tras `PeerTransport`: esto lo cumple.
**Va después** de C4 y C11. La parte de la LAN espera a C5. Son 2 489 líneas en una clase; se cambia en tres pasos.

## Partes, en `kp-transport`

| Parte | Su único trabajo |
| --- | --- |
| `Signalling` | Cruzar oferta y respuesta. Una clase por camino: servidor, LAN llamando (C5) y contestando |
| `SdpPolicy` | Qué puede salir en nuestra descripción y qué se acepta de la otra. Pura |
| `Gathering` | Cuándo hay bastantes candidatos. Pura |
| `IcePeer` | Una conexión de WebRTC, y cerrarla del todo |
| `FrameChannel` | Partir, unir, enviar y recibir tramas. Cumple `PeerTransport` |
| `TurnCredentials` | Credenciales temporales; es `TurnCredentialClient`, que se queda |
| `Carriers` | Las une: `open(way, pass, deadline): FrameChannel` |

```kotlin
/** The one who calls sends its description first; the one who waits receives first. The way of doing it is of each class. */
interface Signalling : AutoCloseable {
    suspend fun send(sdp: String, deadline: Long)
    suspend fun receive(deadline: Long): String
}
sealed interface SdpVerdict { class Ok(val sdp: String) : SdpVerdict; class Refused(val why: SdpProblem) : SdpVerdict }
object SdpPolicy {
    fun outgoing(sdp: String, rule: SdpRule): SdpVerdict
    fun incoming(sdp: String, rule: SdpRule): SdpVerdict
}
/** @param vpn the addresses that a pass by VPN allows. Null: the pass is not by one. */
class SdpRule(val scope: Scope, val relayOnly: Boolean, val vpn: Set<InetAddress>?)
```

## Reglas

- **El pase manda.** Se comprueba al crear cada socket, después de resolver un nombre, antes de crear la conexión, antes de enviar la descripción y al abrir. Si cae, se corta. Todo socket sale por la red del pase, sin proxy ni redirecciones.
- **Descripción propia.** Un candidato **fuera de la VPN**: no se envía nada (W3). Uno que **no se puede comprobar**: se quita solo ese (W4). Solo relay: fuera los demás; sin TURN falla, y no baja a directo (W5). Origen y conexión se normalizan para no enseñar una dirección.
- **Descripción ajena.** Estricta: un solo canal de datos, sin servidores ICE dentro, candidatos contados y todos válidos. Uno malo la tira entera.
- **Reunir (W1, W2).** «Completo» puede llegar con solo la dirección local: se espera un candidato útil, y 250 ms de calma. Con TURN, hasta 5 s por el de relay; con STUN, 3; tope 15.
- **LAN con VPN (W7).** WebRTC sin su vigilante de red, para que ate por dirección. La máscara de interfaces sale del pase, como hoy. Se conserva que el núcleo cierre Internet si hay una red de tipo desconocido (`unknown_network_present`).
- **Señalización.** Sin compresión de WebSocket y con tope de entrada (W6). Se cierra en cuanto abre el canal.
- **Tramas.** Un solo envío a la vez, plazo por envío, tamaño máximo y trozos en orden. El canal puede llegar ya abierto (W8): se mira su estado al registrarse. **Lo ya recibido se entrega antes de decir que se cerró** (W9).
- **Errores:** un caso, sin direcciones, descripciones ni textos de la biblioteca (W11).

**Cerrar** lleva siempre el mismo orden: señalización, 2 s para que salga lo pendiente si fue un cierre bueno, canal, conexión, fábrica y cliente. Lo hace un hilo suyo, y dos cierres son uno. Cancelar corta en cualquier punto y no deja nada nativo vivo. Ninguna llamada a WebRTC se hace con un cerrojo cogido: su hilo es el que da los avisos.
**Dos a la vez:** cada `open` tiene lo suyo; no comparten fábrica, porque la máscara de red es de cada pase.

## En tres pasos

1. `SdpPolicy` y `Gathering`, usados ya desde `WebRtcTransport`. 2. `Signalling`, con `HostNegotiation` y `LanSignaling` detrás. 3. `IcePeer`, `FrameChannel` y `Carriers`; se borra `WebRtcTransport.kt`.

## Se borra

`WebRtcTransport.kt`, `ConnectableTransport`, lo que tiene solo para tests, y `TcpFrameTransport` con el código `LOOPBACK_TCP`, que solo sirve al emulador. El bloque de Gradle `rustCoreHost`, si ya lo usan tres módulos, pasa a un sitio común.
