# C18. Cuando se perdieron las retiradas de permiso

> **Aplazada** (coordinador, 2026-12-29). No se escribe. Mientras, en este caso D7 se niega a empezar otra bóveda, y lo explica.
> Lo de abajo es la segunda propuesta; el crítico no la ha revisado. La primera, confirmar cada dispositivo uno a uno, la rechazó con tres bloqueos, y quien retome esto tiene que contestarlos:
> 1. **Confirmar puede no pedir nada.** Encender Sync no siempre pide la contraseña: `VaultSync.certify` sale con `Done` si este teléfono ya está certificado, `AppDevices.sync` no llama a `confirm.owner` y la pantalla es un interruptor. Vale también para la segunda propuesta: elegir equipo
>    tiene que comprobar siempre que es la persona.
> 2. **Lo escrito por equipos que ya no existen** se quedaba apartado para siempre: un Desktop roto no se puede volver a vincular.
> 3. **Lo restaurado de una copia no se ofrecía a los demás,** porque `vouched` no ofrece lo de un autor sin confirmar si nadie escribió encima, y nadie lo decía.

Caso raro: falta o está dañada la copia de D14, **y** la bóveda anterior no se puede leer. Al empezar otra, el teléfono no sabe a qué dispositivos les quitó el permiso la persona.

**Regla.** El teléfono hace lo mismo que uno recién instalado: aprende las retiradas de otro equipo antes de fiarse de nadie. La persona elige **con cuál empezar**, y hasta que termine una ronda completa con ese, no se puede encender Sync con ningún otro.
**No hace.** No cambia `Authority`, ni el formato, ni `contrato.md`, ni `SyncSession`. No guarda nada por dispositivo.
**Entra junto con D14**, y va después de C17, que ya deja Sync apagado con todos.

## Por qué basta

En cada ronda, el otro equipo manda sus declaraciones antes que el manifiesto, y las revocaciones primero (`SyncSession.queueTrust`). Cuando llega el primer cambio, el teléfono ya sabe a quién retiró el permiso ese equipo, y lo de un retirado se aparta por la regla de siempre.

| Lo que preguntó el crítico | Con esta regla |
| --- | --- |
| Equipos que la persona ya no tiene | Su certificado llega y no está retirado: lo suyo entra, como en un teléfono nuevo |
| Copia de seguridad restaurada | Nada especial: sin una regla por dispositivo, se ofrece a los demás como siempre |
| Sesión abierta | No hay ninguna con Sync: está apagado con todos |
| Certificado de un retirado que llega por un tercero | Si el equipo elegido conoce la retirada, llega antes. Si no la conoce, ver el límite |

## API

```kotlin
// kp-sync, SyncStore; la guarda kp-store (D14)
/** Whether what the keys took back was lost. True too with a damaged mark. @throws SyncException [SyncError.STORAGE] if it cannot be known. */
fun withdrawalsLost(): Boolean
/** Another device told them. Durable when it returns. */
fun withdrawalsLearned()

// Connection
sealed interface Withdrawals {
    data object Known : Withdrawals
    /** Nobody was chosen. Also when it cannot be known. */
    data object Lost : Withdrawals
    data class Learning(val fromIdHex: String) : Withdrawals
}
val withdrawals: StateFlow<Withdrawals>
```

- **Elegir es encender Sync** con ese equipo, con la contraseña, como siempre. `VaultSync.enable`, con la marca puesta, se niega si ya hay otro encendido. El elegido es el único que tiene Sync: no se apunta en ningún otro sitio.
- **Al acabar una ronda completa** con la marca puesta, `VaultSync` llama a `withdrawalsLearned()`. Desde ahí se enciende Sync con los demás.
- **Si ese equipo no aparece,** se apaga Sync con él y se elige otro. La marca sigue.
- **Llega una llave** con la marca puesta: se guarda, y Sync no se enciende solo. Elegir es de la persona.

Si se corta antes de quitar la marca, la siguiente ronda completa la quita. Si no se puede leer, `enable` falla y no se enciende con nadie. Dos que encienden a la vez los ordena el cerrojo de `VaultSync`: gana uno. `sync(on)` mira al empezar cuántas veces se ha cambiado de bóveda, y `enable` se
niega si cambió mientras se escribía la contraseña.

## Límite

Si la persona retiró un permiso en este teléfono y se perdió todo **antes de sincronizar con el equipo elegido**, ese equipo no lo sabe, y el retirado podría volver a escribir. Lo mismo si elige al propio retirado. Es lo que ya le pasa hoy a un teléfono nuevo. La pantalla lo tiene que decir: elegir uno que siga usando, y volver a retirar
el permiso a quien haga falta.

## Lo que se descartó

- **Confirmar cada dispositivo, uno a uno.** Cierra también ese límite, pero pide guardar confirmados, otra regla en `Authority`, volver a firmar lo restaurado y otra pantalla para aceptar lo escrito por equipos que ya no existen. Demasiado para un caso tan raro, y con más sitios donde fallar.
- **Volver a vincular.** No enseña las retiradas: el certificado viejo sigue llegando por otro equipo.
- **No dejar empezar otra bóveda.** Cerrado, pero el teléfono se queda sin bóveda. La única salida sería borrar los datos de la app, y después estaría en el mismo punto que con esta regla.
