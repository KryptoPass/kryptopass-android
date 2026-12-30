# C1. La regla de red

**Hace.** Dice si la red local e Internet se pueden usar, y si no, por qué. Una función pura sobre la regla del Core.
**No hace.** No lee Android ni los ajustes, no elige interfaz, no abre sockets y no sabe nada de WebRTC. No guarda nada.

## Dónde y API

Módulo nuevo `modules/kp-net` (biblioteca Android, paquete `org.kryptopass.net`), con `api(project(":kp-ffi"))` y nada más. Un fichero, `RouteVerdict.kt`:

```kotlin
data class RouteVerdict(val lan: LanVerdict, val internet: InternetVerdict)

sealed interface LanVerdict {
    data object Allowed : LanVerdict
    data class Blocked(val reason: BlockReason) : LanVerdict
}
sealed interface InternetVerdict {
    /** Only through this kind of network. */
    data class Allowed(val route: RouteKind) : InternetVerdict
    data class Blocked(val reason: BlockReason) : InternetVerdict
}

fun decide(settings: NetworkSettings, facts: NetworkFacts): RouteVerdict

/** Facts when Android does not say: they count as a VPN that cannot be checked. */
val UNREADABLE_FACTS: NetworkFacts
```

- `NetworkSettings`, `NetworkFacts`, `RouteKind` y `BlockReason` son los que genera `kp-ffi`. No se repiten con otro nombre. No hay interfaz: la regla es
  pura y en los tests corre la de verdad.
- El Core responde con campos que pueden ser nulos; aquí se cierran. Internet sin ruta y sin motivo, con los dos, o con `internetRoute = OTHER`: `Blocked(AMBIGUOUS_ROUTE)`.
  Una excepción del puente no se tapa.
- `UNREADABLE_FACTS`: `route = OTHER`, `hasInternet = true`, `vpn = true`, `sameKindNetworks = 0`, y lo demás desconocido
  (`unknownNetworkPresent = true`, `inventoryKnown = false`, `addressesKnown = false`). Da Internet bloqueado siempre, y LAN según `lanWithVpn` (caso R6).

## Estados, hilos y datos malos

Sin estado, sin disco y sin espera: vale desde cualquier hilo y varios a la vez; no hay nada que cancelar ni que se quede a medias. Ausente, dañado o más nuevo no se dan
aquí: son de los ajustes (datos, C2). Mientras exista `NetworkRulesStore`, su `healthy = false` sigue bloqueando LAN e Internet como hoy.

## Cambios en el prototipo, solo los necesarios

- `kp-transport` usa `decide`. `NetworkSample.snapshot` pasa a ser `NetworkFacts`; desaparecen `EffectiveNetworkSnapshot` y `NetworkRouteKind`
  (`NONE` es `route = null`; `UNKNOWN`, `OTHER`). `UNREADABLE_FACTS` si no se leen las capacidades de la red de salida, si no hay
  `ConnectivityManager`, si leer `activeNetwork` **lanza** y en la muestra de reserva de `refresh()` cuando falla el lector. Solo un nulo devuelto sin excepción es «sin ruta».
- `NetworkState` queda en `settings`, `verdict: RouteVerdict?` (nulo: aún no se ha leído o los ajustes están dañados, y nada se permite) y `generation`, con `lanAllowed` e
  `internetAllowed` calculados. Fuera `NetworkRoute`, `NetworkBlock`, `route`, `vpnDetected` y `blockReason`. El registro escribe el motivo del Core, sin direcciones, y con `verdict` nulo distingue «aún no leído» de «ajustes dañados».
- `kp-connection`: el `NetworkState` inicial de `Controller` lleva los ajustes más estrictos, `verdict = null` y `generation = 0`; `Networking.kt` registra el motivo del Core.
  `NetworkFingerprint` usa `RouteKind?`; solo vive en memoria.
- `relayOnly` sigue cerrando la LAN en `NetworkState.lanAllowed`; se va en C2.
- La máscara de WebRTC va a `kp-transport/AdapterMask.kt`: `internal fun adapterMask(route: RouteKind): Int`. `OTHER` ignora todos los tipos **conocidos**.
  Un adaptador desconocido vale 0 en WebRTC y ninguna máscara lo ignora: de él protegen el Core sin VPN (`unknownNetworkPresent`) y la comprobación de candidatos con VPN, que C16 no puede quitar.
  **Algoritmo que se conserva**, aceptado por el crítico; los subtipos de móvil (R15) salen de `AdapterType.CELLULAR_2G.bitMask` a `CELLULAR_5G`, no de números a mano.
- `settings.gradle.kts` y `modules/README.md`: el módulo nuevo (`En Rust`: `kp-net`).

**Se borra**: `NetworkPolicy.kt` entero.

## La regla de verdad en los tests del PC

`kp-connection` ya compila el Core para el PC en sus tests (`buildHostCore`, `jna.library.path` y JNA normal). Esa tarea pasa a `kp-ffi`, que es su dueño, y la usan `kp-net` y
`kp-connection`; la copia de `kp-connection` se borra. Sigue escribiendo solo en `target/` del otro repositorio, como hoy. Nada de esto entra en un APK. Si algo no carga en el PC,
el escritor me lo dice con el error exacto y no cambia los tests por una regla inventada.

## Pruebas

En `kp-net/src/test`, con el Core de verdad:

1. Tabla ajustes × hechos: sin VPN con cada tipo de red; con VPN buena; «Solo por VPN» sin VPN da LAN permitida e Internet `VPN_REQUIRED` (R1); VPN con `lanWithVpn = false` da
   LAN `LAN_OFF_WITH_VPN` y no «ambigua» (R2); VPN sin direcciones, `VPN_UNVERIFIABLE` (R3); dos redes iguales, `AMBIGUOUS_ROUTE` (R4); inventario ilegible,
   `INVENTORY_UNAVAILABLE` (R5); sin ruta, `NO_ROUTE`; ruta sin Internet, `NO_INTERNET`.
2. `UNREADABLE_FACTS` con las cuatro combinaciones de ajustes: Internet nunca permitido; LAN solo si `lanWithVpn` (R6).
3. Respuesta contradictoria del puente, o ruta `OTHER` permitida: bloqueado. La conversión es una función `internal` para poder probarla.

En `kp-transport/src/test`: `adapterMask` deja pasar solo el tipo pedido, el móvil con sus subtipos, y `OTHER` ningún tipo conocido. Y el lector: `activeNetwork` que lanza da `UNREADABLE_FACTS`, y nulo da `route = null`; si
no se puede en el PC, se escribe en los de emulador y se dice.
Los tests de emulador que tocaban los tipos borrados se adaptan sin quitar comprobaciones; se compilan (`compileDebugAndroidTestKotlin`) y se dice que no se han ejecutado.
Compila además `:app:assembleDebug` y pasan los tests de PC de `kp-transport` y `kp-connection`.
