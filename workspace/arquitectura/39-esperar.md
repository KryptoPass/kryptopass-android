# C12. Esperar

**Hace.** Escucha en la red local y en las salas del servidor para que los dispositivos de confianza entren. Resuelve E17 a E22, E24 y R20.
**No hace.** No admite a nadie nuevo (C13), no decide quién tiene la sesión (`SessionSlot`) ni autentica: abre una vía, y Noise dice quién es. El plan del núcleo no lo toca.
**Va después** de C11.

## Partes, en `kp-connection`

| Parte | Su único trabajo |
| --- | --- |
| `Hosting` | Qué puertas tienen que estar abiertas ahora, y abrir o cerrar solo la diferencia |
| `LanDoor` | Un oyente en una dirección, con su anuncio mDNS |
| `RoomDoor` | Esperar en una sala, y volver. Cuánto espera lo dice una función pura, `roomPause` |
| `RoomBook` | Qué sala tiene cada dispositivo. Único dueño del archivo |
| `Entrance` | De una llamada a una sesión: sitio, canal, Noise, confianza, `RouteBook.admits` |
| `HostingService` | Que Android no mate el proceso. No sabe de puertas |

```kotlin
/** What decides the doors. Null in [rooms] or [server]: it is not known, or there is none that can be used. */
class Wants(val open: Boolean, val linked: Linked, val rooms: Rooms, val server: String?, val net: NetworkState<*>)
fun doorsOf(wants: Wants): Set<DoorSpec>          // pure: Lan(edition), Room(device, origin, room)
class RoomBook(file: File, scope: CoroutineScope, earlier: () -> Map<DeviceId, Room>) {
    val state: StateFlow<Rooms>
    /** The one that there is in [server], or a new one, already on the disk. Null: it could not be kept. */
    suspend fun of(device: DeviceId, server: String): Room?
    suspend fun forget(device: DeviceId): Boolean      // the ForgetStep of C8
    suspend fun keepOnly(server: String): Boolean
}
```

`open` es la app a la vista, o el servicio en marcha con la elección encendida. `Hosting` compara lo que debe haber con lo que hay: cambiar una sala no toca las otras ni el oyente. Hoy cualquier cambio cierra y abre todo.

## Quién entra

1. **Antes de Noise**, con el identificador que dice traer, que no prueba nada: es de confianza y no está en `leaving`; `Routes` no lo da por desconectado; el pase y el servidor siguen valiendo **en ese momento** (E24); y no hay un intento nuestro a él, ni sesión con otro, ni vínculo en marcha. Si no, se cierra sin explicar, y en el registro va el motivo sin identificador.
2. Se negocia **sin tomar el sitio**, una llamada a la vez: 30 s para el canal y 15 s para Noise. Hoy ocupa 120 s y para todo lo demás, y cualquiera en la red local puede hacerlo con un identificador que se anuncia. Tres llamadas seguidas que no llegan a Noise cierran la puerta de la LAN durante 5, 10, 20 y hasta 60 s.
3. Después de Noise: que sea quien dijo, confianza otra vez, `admits` (C10), y entonces el sitio (C11). Si no se le da, se cierra con `APP_CLOSING`, y vuelve con su espera; con `SUPERSEDED` volvería enseguida, sin parar. La sesión se entrega con su pase.

**R20.** Al aceptar en la LAN ya se sabe la dirección del otro: el canal pide un pase para **esa** dirección, no el de escuchar. Con una VPN que deja fuera la LAN, el de escuchar ataría el canal al Wi-Fi y Android lo rechazaría.

## Puertas

- **LAN.** Un puerto libre, en la dirección del pase. Cae con su pase. Petición: 5 s, 8 KiB de cabecera, 256 KiB en total (E20). Una a la vez.
- **Anuncio.** Mismo nombre y datos que hoy. Sale solo por la red del pase con `NsdServiceInfo.setNetwork`, desde Android 13. Antes no se puede elegir: sale por todas, y solo dice que hay un KryptoPass, su identificador y su puerto. Que falle no cierra la puerta.
- **Sala.** 3 h y hasta 2 h más al azar, porque el servidor corta a las 6 (E17). Latido cada 45 s (E18). Fallos: de 2 a 60 s. Si duró más de un minuto y nadie vino, es normal: 2 s y hasta 10 más al azar, para no volver todos a la vez.

## Salas en el disco

`no_backup/kryptopass-rooms-v1`, `DisposableFile`: perderlas no protege nada. Ausente o dañado, se empieza otro y se crean al necesitarse; más nuevo, no se escribe y no hay salas. Orden: **guardar, esperar en ella y anunciarla al otro**. Cortado entre dos, hay una sala que nadie conoce, y sirve en la siguiente sesión. El número de sala no va al registro: quien lo tenga puede molestar, aunque no entrar.
Las de hoy se leen una vez, como las rutas en C10. Cambia el servidor: `keepOnly` compara con el servidor al ejecutarse, así que nunca quita una recién creada en el nuevo (E22). Dos piden la misma a la vez: la segunda recibe la primera.

## El servicio

- Mira `Linked`: con `Loading`, espera; solo `Known` vacío lo para (E21). `Unreadable`, se para y se dice.
- Si Android no lo deja empezar desde segundo plano, se registra, se para y la app lo intenta al abrirse (E19). Si el proceso vuelve solo, mientras no se sepan los ajustes no entra nadie.
- Recibe lo que necesita de una interfaz pequeña que cumple la aplicación, no de `Connection.get()`.

| Pasa a la vez o se corta | Queda |
| --- | --- |
| Se cierra mientras alguien entra | Se cancela el intento y suelta el sitio; una sesión hecha sigue |
| Dos llaman a la vez | Una negocia; la otra vuelve con su espera |
| Cambia la red con alguien dentro | Sigue solo si su pase se renueva igual (C11) |
| Muere el proceso | Nada en marcha; las salas están guardadas |

## Se borra

`DeviceHosting.kt` con `HostedRoomStore`, `hostingGuests`, `acceptResume`, `hostedRoomFor`, `dropRoomsOfOtherServers`, `Connection.get()` y los hilos sueltos `kp-host-*`.
