# 18. D6: qué hay detrás de la puerta

En `app` y `kp-vault`. Conecta D5 (`15-estado-arranque.md`) con el disco, el keystore y las pantallas. Resuelve el fallo 6.

**Hace**: mirar, saber en todo momento en qué estado está la app y **qué clave abre la bóveda**, y contarlo por `Access`.
**No hace**: apartar ni empezar bóvedas (D7), ni tocar `ui/`: el contrato ya lo pone la otra sesión (`50-contexto-avisos.md`). `setAside` y `startEmpty` siguen con su respuesta por defecto hasta D7.
**Depende de** D4 y D5. **Se entrega junto con D7, nunca antes**: las páginas nuevas tienen botones para apartar y para empezar una vacía, y sin D7 responderían siempre que no.

## API

```kotlin
/** What there is in this phone, always up to date. One in the app. */
internal class StartWatch(private val keystore: Keystore, private val place: VaultPlace, private val scope: CoroutineScope) {
    val state: StateFlow<Start>
    /** The fingerprint of the key that the vault is opened with. Null in anything but [Start.Ready]. */
    val vaultKey: StateFlow<String?>
    fun start()
    /** Reads the keys and the vault again. When it returns, [state] says what it found. */
    suspend fun look(): Start
}
```

## Cuándo se mira y cuándo se cuenta

| Pasa | Qué se hace |
| --- | --- |
| Arranca, o alguien llama a `look()` | Se cargan las claves, se mira la bóveda y se publica |
| Cambia **qué** claves hay | Primero se mira la bóveda y **después** se publica. Si no, al crear se vería un instante «Falta la bóveda» |
| Las claves pasan a dañadas | Se publica enseguida, sin esperar al disco |
| Una clave se abre o se cierra | No se mira nada: eso es de `AppAccess` |

- Mientras se vuelve a mirar sigue el estado de antes, no `Reading`: la página en la que está la persona no desaparece.
- Las miradas van de una en una (`Turn` de `kp-sealed-file`), y cada una parte de las claves de ese momento.
- `vaultKey` es la primera de la lista de `keystore` que esté en `Ready.opens`. Si la que había sigue valiendo, no cambia. Al entrar en `Ready` cambia antes que `state`; al salir, después: quien ve `Ready` siempre tiene clave.
- Al añadir una clave con la bóveda abierta sí se mira. Si sale `Unreadable`, que suele ser pasajero, sigue `Ready` y se registra: echar a la persona le haría perder lo que estaba escribiendo.
- Que Sync traiga cosas con la bóveda abierta no hace mirar: la puerta no se cierra a quien ya está dentro.
- `Kept.earlier` va vacío: buscar restos de una versión anterior espera a la respuesta del usuario (`decisiones.md`). Sin ella no hay nada que enseñar.

## Una sola «clave de la bóveda»

Hoy varios sitios usan la primera de la lista, que no tiene por qué ser la que abre. Todos pasan a `vaultKey`:

| Sitio | Cambio |
| --- | --- |
| `AppAccess` | `own()` es la de `vaultKey`. `tell` se borra: el estado sale de `StartWatch` y, en `Ready`, de si esa clave está cerrada |
| `VaultRepository` | Recibe `vaultKey: StateFlow<String?>`. `follow` lee las dos cosas con `.value` **dentro de `gate`**, nunca lo que le llega por el aviso: si no, un aviso atrasado con «clave abierta» reabriría la sesión con el teléfono ya bloqueado. En el mismo hilo que hoy, para que bloquear siga siendo inmediato. Con null, no hay sesión. Por dentro, la lista de claves se ordena con esa delante, en un solo sitio, y así valen todos los `keys.first()` que hay |
| `FingerSwitch` | Esa clave. Se refresca también cuando cambia |
| `AppKeys` | `vault`, `isVault`, crear una clave como la de la bóveda, y olvidar lo elegido al cerrarse. **Con `vaultKey` null no se sabe cuál es: revocar y eliminar una clave propia se niegan**, «No se puede hacer hasta que se lea la bóveda.». Si no, un fallo pasajero dejaría borrar la única que la abre |
| `Confirm.owner` (`platform`) | La contraseña que pide en un teléfono sin bloqueo es la de esa clave. Con null y alguna clave en el teléfono, o sin poder leerlas, `Failed`; «hecho» solo si de verdad no hay ninguna |
| `Connection.sendKey` (conexión) | `sendKey(idHex, fingerprint)` ya recibe la huella; `AppDevices.sendKey` le pasa hoy la primera. Pasa a darle `vaultKey`, y con null no llama |
| `AutofillActivity` | La abre. Espera antes a que `state` deje de ser `Reading`; si no es `Ready`, «Abre KryptoPass para ver qué pasa.», menos con `Empty`, que sigue diciendo que no hay bóveda |
| `FillService` | No ofrece nada si ya se sabe que no es `Ready`. Con `Reading`, como hoy |

Al acabar, ningún `firstOrNull()` ni `first()` sobre la lista de claves para decir cuál es la de la bóveda.

## `Access`

| `Start` | `Access.State` |
| --- | --- |
| `Reading` | `Loading` |
| `Empty` | `Missing` |
| `Ready` | `Closed` si la clave está cerrada; si no, `Open` |
| `KeyMissing` | `KeyMissing`; `otherKeys` es `others` |
| `VaultMissing` | `VaultMissing` |
| `KeysDamaged` | `Damaged` |
| `VaultUnreadable` | `VaultDamaged`, `VaultOtherVersion` o `VaultUnreadable`, según `why` |

- `otherKeys` cambia antes que `state`: la página lo pregunta una sola vez, al salir.
- Es una función pura. Cerrar sigue siendo inmediato: `close()` cambia el estado antes de que nadie mire nada.
- **`create`, `begin` y `beginWithFinger`** llaman a `look()` después de guardar la clave y responden cuando `state` ya lo dice: el contrato promete que la bóveda queda abierta.
- **`create` solo con `Empty`**, después de `look()`. En los demás, los textos que ya da `NewVault` o «Ya hay una clave en este teléfono.».
- **Si el teléfono se bloquea en medio**: `create` mira `dropped` después de `before`, como ya hace `begin`, y no crea una clave que quedaría abierta con el teléfono bloqueado. `receiveKey` lo mira cuando llega la clave, como
  `chooseKey`, y la rechaza. Las dos responden `Cancelled`.
  Generar la clave tarda, y el bloqueo puede llegar ahí: al volver de `openPgp.create`, si `dropped` cambió, `keystore.lockAll()` antes de `look()`. La clave ya está guardada: se responde lo que dijo `create`, y sale el candado.
  `chooseKey` y `receiveKey` miran `dropped` otra vez después de `fits`.
- **`retry()`** llama a `look()`. Si el estado es el mismo, `Failed("Todo sigue igual.")`.
- **`chooseKey` y `receiveKey` con `KeyMissing`** fallan antes de pedir la contraseña si la clave no abre la bóveda, con «Esa clave no abre esta bóveda.», que sustituye al texto de `NewVault`. Para eso `NewVault` se parte en dos, sobre la misma tabla: `fits(fingerprint)`, que solo mira, y `before(fingerprint)`, que es
  `fits` y crear. La recibida que no vale se rechaza (`refuseReceivedKey`); la elegida se borra de la memoria. `begin` lo vuelve a comprobar.

## Cuando algo va mal

`place.look()` no lanza. Si cargar las claves lanza algo que no sea «dañadas», se registra el tipo y cuenta como dañadas, nunca como ninguna: solo `Empty` deja crear. No escribe en disco: no hay cortes.
Al registro va el estado, por su nombre, sin huellas.

## Se borra

`AppAccess.tell` y todos los usos de «la primera clave». Se acepta leyendo y compilando `:app` y `:kp-vault`. Los casos van en `40-casos-para-probar.md`.
