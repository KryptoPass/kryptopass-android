# C4. Pases

Depende de C1, C2 y C3.

**Hace.** Da el permiso para abrir una conexión y dice por qué red. Quien no tiene un pase no abre nada: ni socket, ni DNS, ni ICE, ni credenciales TURN. **Excepción hasta C11 y C12:** buscar equipos en la red local (`MdnsQuery`, un socket sin atar a ninguna red) y anunciarse, que miran solo la regla y el permiso.
**No hace.** No abre sockets, no decide la regla (C1), no mira Android (C3) y no elige entre LAN e Internet (C11). No guarda nada.

## API, en `kp-net`, sin Android

```kotlin
sealed interface Pass { val edition: Long }
/** @param vpnAddresses with a VPN, the only ones that a local candidate can use; null without one. */
class InternetPass(override val edition: Long, val network: SeenNetwork, val vpnAddresses: Set<InetAddress>?) : Pass
/** @param network the Wi-Fi or Ethernet. @param socketsBy the handle to open sockets with: [network], or the VPN that leaves the LAN out.
 * @param end what it is for, and nothing else. */
class LanPass(override val edition: Long, val network: SeenNetwork, val socketsBy: Long, val end: LanEnd) : Pass
sealed interface LanEnd {
    class To(val address: InetAddress) : LanEnd
    /** @param at the address of [LanPass.network] to listen on. */
    class ListenAt(val at: InetAddress) : LanEnd
}

sealed interface PassAnswer<out P : Pass> {
    class Given<P : Pass>(val pass: P) : PassAnswer<P>
    data class Refused(val why: Refusal) : PassAnswer<Nothing>
}
sealed interface Refusal {
    data class Rule(val reason: BlockReason) : Refusal
    /** The settings are not known. */            data object NotKnown : Refusal
    data object WayOutUnknown : Refusal          // LAN only, if the person answers no
    /** Android 17 asks the person for it. */    data object NoPermission : Refusal
    data object NotLan : Refusal                 // the address is not of a local network
    data object Unclear : Refusal                // the list of networks does not say what they are
    data object NoNetwork : Refusal              // no Wi-Fi or Ethernet to use
    data object NotReachable : Refusal
    data object SeveralServe : Refusal
    data object SeveralOfAKind : Refusal
}
/** Which network a destination of the LAN goes by. */
internal fun laneOf(look: NetworkLook, chosen: String?, to: InetAddress?): Lane   // By(network, socketsBy, end) | No(why)

class Passes(gate: NetworkGate<NetworkLook>, permission: LanPermission) {
    fun internet(): PassAnswer<InternetPass>
    /** @param to a literal address; null to listen. It never resolves a name. */
    fun lan(to: String?): PassAnswer<LanPass>
    fun holds(pass: Pass): Boolean
}
fun interface LanPermission { fun granted(): Boolean }
```

`LanAddress.isAllowed` pasa a `kp-net` tal cual: **algoritmo que se conserva**, aceptado por el crítico; sus rangos son los del Core y nunca pregunta al DNS. `priority()` no es de la regla: se queda en
`kp-transport`, con `RecoveryEndpointSelection`.

## `laneOf`: por orden, y manda la primera que se cumpla

| | Caso | Sale |
| --- | --- | --- |
| 1 | La lista no se lee, o alguna red no dice qué es o es `OTHER` | `Unclear` |
| 2 | Se parte de una red o de varias. **De la salida**, si no hay VPN, se sabe cuál es y no hay interfaz elegida o es la suya; si la salida son datos móviles o no hay ninguna, no queda nada. **De todas las Wi-Fi y Ethernet**, con VPN, con otra elegida o con `wayOutUnknown`; la elegida deja solo la suya (R13). No queda ninguna | `NoNetwork` |
| 3 | Con destino, se quitan las que solo llegarían por su ruta por defecto (R14). No queda ninguna | `NotReachable` |
| 4 | Queda más de una: una Wi-Fi y una Ethernet que sirven las dos, y nadie ha elegido | `SeveralServe` |
| 5 | En **toda** la lista hay otra del mismo tipo que la que queda: la máscara de WebRTC no las distingue (R4). Dos Ethernet no estorban a la Wi-Fi elegida | `SeveralOfAKind` |
| 6 | Para escuchar: no tiene ninguna IPv4 de red privada. Es lo que se anuncia hoy; escuchar en IPv6 sería otra pieza | `NoNetwork` |
| 7 | Lo demás | La red que queda |

`socketsBy` es la de la VPN si hay VPN, hay destino y la VPN lo deja fuera: atarse al Wi-Fi da EPERM (R12). Si no, la propia red. Lo deja fuera si ninguna ruta suya lo cubre, ni la de por defecto, o si la **más concreta** que lo cubre
es de exclusión (R21). `Route` gana `end: RouteEnd`: `Goes`, `Leaves` (`RTN_THROW`, excluida) o `Blocks` (`RTN_UNREACHABLE`). El tipo solo se lee desde Android 13; antes no había exclusiones. `Blocks` cuenta como dentro, y si dos
igual de concretas no dicen lo mismo, también. En la fila 3 solo sirven las `Goes`. `AndroidNetworkEyes` deja entonces de quitar rutas: traduce todas.
La dirección donde se escucha la elige `laneOf` de `network.link`, la primera IPv4 privada en un orden fijo. Desaparece `DeviceHosting.localLanAddress`, que volvía a preguntar a Android. Nunca se escucha en todas.

`wayOutUnknown` queda como en C1 hasta que conteste el usuario: una condición, en la fila 2. Son casos de test las seis filas de la tabla del crítico, con interfaz elegida y sin ella.

## Cuándo deja de valer

`holds` mira otra vez, y de la edición pasa a la pregunta entera. Uno de Internet: la misma edición. Uno de LAN: la misma edición **y** `laneOf`, con la mirada nueva, vuelve a dar la misma red y el mismo `socketsBy`, y al escuchar,
la misma dirección. Así caduca si cambia el Wi-Fi debajo de la VPN (R19) o aparece otra red del mismo tipo, y no porque se renueve una IPv6 temporal. Al conectar no se compara la dirección propia: la elige el sistema, y si
desaparece, el socket se cierra solo. Uno de Internet no vale para LAN, ni al revés: son tipos distintos.
Quien usa un pase lo comprueba antes de cada paso que sale a la red, como ahora, y se corta si ya no vale. Un pase no se renueva: se pide otro.

Hilos: `Passes` no tiene estado, el orden lo pone `NetworkGate`. No espera, así que no hay cancelación. Sin disco. Un `toString` no enseña direcciones; `Refused` sí dice el motivo, y va al registro.

## Se borra

`NetworkPrivacyController.kt` y `LanRouteReachability.kt` enteros, con `InternetNetworkCapture` y `LanNetworkCapture`; `lanSocketFactory` de `WebRtcTransport`, que repetía la elección con otra lectura; y en `kp-connection`, los
`hasLanPermission()` sueltos: el permiso lo pregunta el pase. La pantalla sigue sabiendo que falta por `NoPermission`. `LocalNetworkPermission` se queda como la implementación de `LanPermission`.
`kp-transport` añade una sola función para abrir: `Pass` → `SocketFactory`, con `Network.fromNetworkHandle`. Para lo que además resuelve nombres (señalización, TURN y `Connection.internet()`), `InternetPass.androidNetwork()` da la red: el DNS tiene que salir por la misma. La fábrica de un `LanPass` solo conecta a la dirección de `To`, y con `ListenAt` a ninguna: hoy lo hacía
`targetHost`, y sin eso un pase dado para una dirección abriría otra. Esa pregunta es una función pura de `kp-net`, `fun LanPass.reaches(address: InetAddress): Boolean`; un socket creado sin dirección se comprueba al conectar. `Controller` escucha los avisos y llama a `gate.now()`; el corte por cambio de red sigue igual hasta C11.

## Pruebas

En el PC, con el Core de verdad y miradas inventadas: cada fila de `laneOf`; IPv6 y 100.64/10; destino que no es LAN, y un nombre en vez de una dirección, negados sin DNS; Internet con VPN lleva sus direcciones, y sin VPN no;
cada `Refusal`; un pase caduca al cambiar la regla, la salida, o el Wi-Fi debajo de la VPN; no caduca porque aparezca otra red de otro tipo; la red cambia y vuelve entre pedir y usar: se usa la del pase. Segunda Wi-Fi bajo la VPN: caduca. IPv6 temporal nueva: no. Salida por datos móviles con una ruta que cubre el destino (100.64/10), y sin salida: `NoNetwork` las dos. `reaches`: su dirección sí, otra no, y al escuchar ninguna; la fábrica, con una de mentira debajo,
se niega antes de conectar por las dos vías, `createSocket(host…)` y `createSocket()` con `connect`.
`LanAddress`, además de los tests que se mudan: 100.64/10 y sus bordes, 172.15 y 172.32, `fe80::1%wlan0`, `:::`, dos `::`, nueve grupos, ceros delante, IPv4 dentro de IPv6 y un nombre.
De `NetworkPrivacyPolicyTest` pasan al PC todos los casos que queden, con sus comprobaciones; el fichero se borra cuando estén. Solo queda para emulador la función que abre: compilada, sin ejecutar.
