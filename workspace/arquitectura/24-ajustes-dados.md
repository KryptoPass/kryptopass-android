# C2. La conexión recibe sus ajustes

**Hace.** Reglas de red, servidor y segundo plano se dan por constructor y se obedecen desde el primer socket. Cierra los fallos 1, 2, 8 y 13 en este lado.
**No hace.** No los guarda, no los lee de ningún fichero, no dice que algo está dañado ni devuelve un interruptor a su sitio: eso es de datos (D1, D3).

## API

En `kp-connection`, definida por quien la usa y cumplida por `app` sobre `kp-settings`:

```kotlin
/** What the connection obeys. */
interface ConnectionChoices {
    /** What holds at this moment, read from where it is kept and never from a copy that arrives later. Null: it is not known,
     * so nothing is allowed. It does not block and does not throw. */
    fun current(): Choices?
    /** That [current] may be another one: ask again. Several changes can come as one, so they are not counted. */
    val changes: Flow<Unit>
}
/** @param server an origin already checked; null: there is none that can be used. @param background with the app closed. */
data class Choices(val rules: NetworkRules, val server: String?, val background: Boolean)

Connection.start(context, keystore, openPgp, debug, choices, openStore)
```

`openStore` ya existe en el constructor interno; pasa a ser público porque datos lo necesita para D4, y se va en C9. Fuera `Connection.rules()`, `server()` y `background()`.
`HostingService.start(context)` y `stop(context)`, sin preferencias. En `kp-net`, sin Android:

```kotlin
/** Without default values: only the owner of the settings knows them. */
data class NetworkRules(val vpnOnly: Boolean, val lanWithVpn: Boolean, /** Null: the one that the system uses. */ val lanInterface: String?) {
    val settings: NetworkSettings get() = NetworkSettings(vpnOnly, lanWithVpn)
}
/** One look at the system. @param path equal to the last one while the way out is the same. @param way what a socket needs from this same look: the network and
 * its addresses. */
class NetworkReading<out W>(val facts: NetworkFacts, val path: Any?, val way: W?)
/** @param rules, @param verdict and @param way null: not known, so nothing is allowed. [way] is of the look that gave [verdict]. */
class NetworkState<out W>(val rules: NetworkRules?, val verdict: RouteVerdict?, val edition: Long, val way: W?)

/** The one that says what is allowed now, and since when. */
class NetworkGate<W>(rules: () -> NetworkRules?, read: () -> NetworkReading<W>) {
    /** Reads both again. The edition goes up if the rules, the facts or the path changed. */
    fun now(): NetworkState<W>
    /** Whether what was allowed in [edition] still is. */
    fun holds(edition: Long): Boolean
}
```

## Estados

`Quiet` cuando `current()` es nulo, `Running` cuando no. No hay `begin()` ni `rest()`: serían un segundo dueño del mismo dato. En `Quiet` no hay veredicto: no se escucha, no se
anuncia, no se busca y no se pide sala; la bóveda sí se lee. `foreground(true)` se recuerda. Pasar a `Quiet` corta como un cambio de red, pero no cuenta como «desconectado por la persona» ni toca
rutas ni confianza. Al volver a `Running` se reanuda.

- **Sin hueco.** `NetworkGate.now()` llama a `current()` cada vez que se pide permiso, y `holds()` cada vez que se comprueba uno. `changes` solo sirve para cortar antes lo que ya corría; si
  se pierde o llega tarde, lo siguiente se niega igual. `app` lee `SettingsStore.state.value` en el momento: D1 lo tiene al día antes de responder `Saved`. Nada de `map` con `stateIn`.
- **Una sola lectura.** La captura usa la red y las direcciones de la VPN de `state.way`, las de la misma lectura que dio el permiso, y no vuelve a preguntar a Android. Si no, la VPN
  puede caer y volver entre las dos preguntas, y el socket quedaría atado al Wi-Fi con «Solo por VPN». Para la LAN, la red de salida también sale de ahí; la lista de Wi-Fi y Ethernet se sigue
  mirando aparte hasta C4, y si al terminar `holds(edition)` es falso, no hay captura. `W` es `NetworkSample` hasta C3.
- `toString` de `NetworkReading`, `NetworkState` y `NetworkRules` no enseña `path`, `way` ni `lanInterface`.
- **Servidor.** `ChoicesFollower` (`kp-connection`, sin Android) compara lo nuevo con lo último que aplicó y llama a lo que toque: mirar la red, dejar las salas. Nulo: ni salas ni códigos por Internet;
  la LAN sigue. Quien crea una sala también lee `current()` en ese momento.
- **Segundo plano.** Solo `app` arranca y para el servicio, porque tiene la ventana: al pasar delante, y al cambiar la elección o si hay alguien vinculado. `Connection.foreground` deja de
  tocarlo. Si Android lo vuelve a crear solo: `startForeground` enseguida, y una función pura, `serviceTurn(choices): Wait | Stay | Stop`, decide con cada aviso. En `Wait` no entra nadie; si Android lo para
  mientras espera, la espera se cancela. Si los ajustes no se pueden leer, lo para `app`.
- Varios hilos a la vez: `NetworkGate` ordena sus lecturas y la edición solo sube.

## Datos malos

Ausentes: llega lo de fábrica, o lo anterior que encontró D3. Cargando, dañados, más nuevos o ilegibles: `current()` es nulo, y `app` dice por qué. Nunca llegan aquí como «lo más estricto».
Esta pieza no escribe en disco: no hay cortes. Los ficheros viejos (`kp_network_settings_v1`, `kryptopass-hosting`, `kryptopass-connection-*`) se dejan de usar pero **no se borran aquí**: los lee D3 una vez.

## Se borra

`NetworkRulesStore.kt`; `NetworkRules` y `NetworkState` de `kp-transport`; de `NetworkPrivacyController`, los ajustes, la edición y el veredicto, que pasan a `NetworkGate` (le quedan los avisos de Android y las capturas,
hasta C3 y C4); la preferencia `SERVER`; las de `HostingService`; en `AppServices`, el trozo de `follow()` que copiaba reglas y servidor.
También `relayOnly` de las reglas, de `InternetNetworkCapture` y de `RecoveryRoutePolicy`: ya nadie podía encenderlo. La prueba explícita de «solo relay» sigue por `InternetIceBundle.relayOnly`, sin bajar a directo.

**De paso, para D4.** `KeyOwner` lleva también `fingerprint` (40 caracteres en mayúsculas, la de la clave principal, como `ProtectedKey.fingerprint`); sale de `IncomingKey`, que sigue siendo interna, y su `toString`
no cambia. Una llave recibida nunca se guarda sola: se sigue esperando a `keepReceivedKey`. `TwoPhonesTest` comprueba también la huella.

**Orden con datos.** El escritor de conexión hace los módulos y una `ConnectionChoices` en `app` que lee `AppSettings.choices.value`; compila, pero no se entrega ni se da por hecha hasta que D3 la cambie por
`kp-settings`. `app` valida el servidor: nulo en los ajustes es `SignallingServer.DEFAULT`; uno guardado que ya no vale llega nulo, no como el de KryptoPass.

## Pruebas

| En el PC | Sobre |
| --- | --- |
| Sin elección, nada permitido con ninguna red; al llegar, según la regla; al volver a nulo, lo dado deja de valer (F8) | `NetworkGate`, con el Core de verdad y una lectura inventada |
| «Solo por VPN» guardado y **ningún aviso entregado**: la petición siguiente se niega y lo dado antes no vale (F1) | `NetworkGate` |
| Lo mismo otra vez no sube la edición; un cambio en `path`, sí; diez cambios desde dos hilos: manda el último | `NetworkGate` |
| La lectura cambia de VPN a Wi-Fi y vuelve entre el permiso y la captura: lo que se usa es la red del permiso, nunca el Wi-Fi. Sin veredicto, `way` es nulo | `NetworkGate` y la función pura que hace la captura de Internet a partir de un `NetworkState` |
| `toString` sin `path`, `way` ni interfaz | Los tres tipos |
| Cambia el servidor: se dejan las salas una vez. Cambia otra cosa: no. A nulo: se dejan | `ChoicesFollower` |
| Nulo: esperar. Segundo plano no: parar. Sí: seguir | `serviceTurn` |
| **Contrato de `ConnectionChoices`**: en cuanto el dueño dice «guardado», `current()` ya lo dice, sin esperar a ninguna corrutina; ilegible es nulo; hay aviso después | La falsa (`testFixtures`) aquí, y la de `app` sobre `FileSettings` en D3. Un `stateIn` tiene que hacerlo fallar: se comprueba una vez con una mala a propósito |

**No se puede en el PC**, porque `Controller`, `Connection`, `HostingService` y `NetworkPrivacyController` piden Android: que el corte llegue a una sesión, que con servidor nulo no se pida ninguna sala, y el servicio recreado. Van
como tests de emulador: se compilan y se dice que no se han ejecutado.

De `NetworkPrivacyPolicyTest` se borran `networkPrivacySettingsPersistAcrossFresh…` (el fichero ya no existe; guardar lo prueba D1), `relayOnlyPreferenceChange…` y el tramo `relayOnly` de `policyChangeInvalidates…` (la opción ya
no existe). `relayOnlyIceConfiguration…` se queda. En `RecoveryRoutePolicyTest` solo se quita el argumento, siempre `false`: no se pierde ningún caso.
