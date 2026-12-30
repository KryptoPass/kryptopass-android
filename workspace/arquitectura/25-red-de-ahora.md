# C3. La red de ahora

Depende de C1 y de C2 (`NetworkGate`, `NetworkReading`).

**Hace.** Mira las redes del teléfono una vez y dice, de esa mirada, qué sabe la regla, si la salida es la misma de antes y con qué se abre un socket. Aparte, avisa cuando conviene volver a mirar.
**No hace.** No decide si se permite (C1), no cuenta ediciones (`NetworkGate`, C2), no elige por qué red sale la LAN (C4) y no guarda nada.

## API, en `kp-net`

```kotlin
/** One look at the networks of the phone, without any type of Android. @param networks null: the list cannot be read. */
class NetworkLook(val wayOut: WayOut, val networks: List<SeenNetwork>?) {
    /** Whether nobody knows what the way out is: [WayOut.Unknown], or a network that does not say what it is. */
    val wayOutUnknown: Boolean
}
sealed interface WayOut {
    /** Android does not say which one it is, or what it is. The rest of the look can still be good. */
    data object Unknown : WayOut
    data object None : WayOut
    class By(val network: SeenNetwork) : WayOut
}
/** @param kind null: it does not say what it is. @param link null: it cannot be read. */
class SeenNetwork(val handle: Long, val kind: RouteKind?, val hasInternet: Boolean, val link: SeenLink?)
class SeenLink(val interfaceName: String?, val addresses: List<Prefix>, val routes: List<Route>, val dns: List<InetAddress>,
    val domains: String?, val privateDns: Boolean, val privateDnsName: String?)
/** @param length bits. */
data class Prefix(val address: InetAddress, val length: Int)
data class Route(val to: Prefix, val gateway: InetAddress?, val interfaceName: String?)

fun interface NetworkEyes { /** Never throws. Not for the main thread. */ fun look(): NetworkLook }

/** What the rule and the gate need of one look. */
fun readingOf(look: NetworkLook): NetworkReading<NetworkLook>
/** The kind of a network that says it goes by all of [transports]. */
internal fun kindOf(transports: Set<Transport>): RouteKind
internal enum class Transport { Wifi, Cellular, Ethernet, Vpn, Other }

/** When to look again. It can come late, repeated, or several as one. */
fun interface NetworkNotices { fun notices(): Flow<Unit> }

class AndroidNetworkEyes(manager: ConnectivityManager?) : NetworkEyes
class AndroidNetworkNotices(manager: ConnectivityManager?) : NetworkNotices
```

Dos interfaces con una sola implementación cada una porque separan el sistema: sin ellas, nada de esto se prueba en el PC. `AndroidNetworkEyes` solo traduce, sin ninguna decisión; las decisiones
son de `readingOf` y `kindOf`, que son puras. Quien abre el socket recupera la red con `Network.fromNetworkHandle(handle)`, así que `W` de `NetworkGate` pasa a ser `NetworkLook`.

## Reglas de `readingOf`

| Se vio | Sale |
| --- | --- |
| `wayOutUnknown`: `Unknown`, o `By` con una red que no dice qué es | `UNREADABLE_FACTS`. `way` es la mirada, con su lista: que la LAN pueda usarla es de la captura (ver abajo) |
| `None` | `route = null` |
| Salida que dice VPN junto con Wi-Fi o móvil | `VPN` (R8). Dos físicos a la vez, Bluetooth, USB o ninguno: `OTHER` |
| La lista no se lee, o una red no dice qué es | `inventoryKnown = false` (R5) |
| Cuántas hay del tipo de la salida | Todas, también las que no tienen Internet (R7). Si la salida no está en la lista, o está con otro tipo, porque cambió en medio, son 0: cerrado |
| Alguna red de tipo `OTHER` | `unknownNetworkPresent = true` |
| `link` nulo en cualquiera, o la salida sin ninguna dirección | `addressesKnown = false`. Una VPN sin direcciones no da nada contra lo que comprobar los candidatos. Como ahora: más estricto de lo que pide el Core, y no se afloja |

`path` es `WayOut`: la red de salida con su tipo, si tiene Internet y su `SeenLink` entero, comparados por igualdad y sin importar el orden de las listas. No entran la señal, el ancho de banda ni «validada» (R9),
ni las demás redes (R10): lo que importa de ellas ya está en los hechos. Se acaba el resumen con SHA-256: solo vivía en memoria. Ningún `toString` enseña direcciones, interfaces ni identificadores.

**La LAN con `wayOutUnknown` espera al usuario** (`decisiones.md`). Esa pregunta se contesta una vez, en `NetworkLook`, y la usan `readingOf` y la captura. C3 deja lo que hace C1: con `lanWithVpn`, la única Wi-Fi o Ethernet que sirva. Se decide en una sola condición dentro de
`captureLan`; C4 la lleva a `LanLane` con la tabla del crítico como casos. Si la respuesta es no, esa condición niega la captura y el registro dice `reason=way_out_unknown`. Internet, cerrado siempre.

## Avisos

Dos escuchas, la de la red por defecto y la de las que tienen Internet. Sin carga: quien recibe vuelve a mirar. Hay un aviso también al conseguir ponerlas y en cada reintento: la VPN pudo caer
mientras nadie escuchaba, y la sesión que corre tiene que cortarse sin esperar a que alguien pida un permiso. Si Android no deja registrarlas (R11), se quitan las dos y se reintenta a 1, 5, 30 y 60 s, y
después cada 60 s; mientras tanto se mira igual cada vez que se pide un permiso. Al dejar de escuchar, se quitan siempre, también si se cancela a medias. Cada recolector tiene las suyas.

`allNetworks` está obsoleto en Android, pero es la única lectura inmediata de todas; si desaparece, solo cambia `AndroidNetworkEyes`.

## Estados, cortes e hilos

Sin estado y sin disco: nada que quede a medias, ni ausente, dañado o más nuevo. Varias miradas a la vez son independientes; las ordena `NetworkGate`. `look()` no se puede cancelar a mitad: es corta y no espera.
**Nunca en el hilo principal**, con una excepción que cierra C11: `resumeConnections`, `onDurableEndpointsChanged` y reconectar a mano miran ahí hoy, y C11 borra ese código. Cambiarlo ahora de hilo
sería tocar el orden de algo que se va. C3 quita las otras dos: `Controller` al crearse, que pasa a empezar sin veredicto y mirar en su hilo de trabajo, y `AppSettings.networks`. `Connection.lanInterfaces` pasa a ser un
`StateFlow<List<String>>` que se rehace con cada aviso; el contrato de las pantallas no cambia, porque `AppSettings` devuelve su valor. Lo cambia el escritor de conexión.

## Se borra

`NetworkSnapshots.kt` y `NetworkFingerprint.kt` enteros; de `NetworkPrivacyController`, `start()` y sus escuchas. Sus capturas leen `NetworkLook` en vez de preguntar otra vez a Android:
`interfaceName`, `lanInterfaces`, las direcciones de la VPN y las rutas salen de la misma mirada. Con eso ya no queda ninguna segunda lectura.

## Pruebas

En el PC, sin Android: una por fila de la tabla y por cada combinación de `kindOf`; `path` igual con las listas en otro orden y con otra red que aparece, y distinta al cambiar dirección, ruta, DNS, tipo o la
propia red; `toString`; y con `NetworkGate`, los casos R9 y R10.
VPN con `link` y sin direcciones: Internet cerrado. La salida en la lista con otro tipo: cerrado. `Unknown` y `By` sin tipo, con lista: hechos ilegibles, la lista sigue en `way`, y los dos dan la
misma captura.
Avisos, con un registro inventado y tiempo de prueba: aviso al poner las escuchas y en cada reintento, fallo de la primera o de la segunda escucha, reintento, y cancelar en cada momento sin dejar ninguna puesta. Para eso el registro va detrás de una función
interna que recibe «poner» y «quitar».
La traducción de `AndroidNetworkEyes`, con Robolectric (ya se usa en `kp-store`), hasta donde su `ConnectivityManager` llegue: sin gestor, `activeNetwork` que lanza, capacidades nulas y la lista que lanza. Lo que no se pueda
fingir, dilo; va en los de emulador, compilado y sin ejecutar. Los casos de `canonicalFingerprint…` pasan al PC con todas sus comprobaciones, y entonces se borra ese test de emulador.
