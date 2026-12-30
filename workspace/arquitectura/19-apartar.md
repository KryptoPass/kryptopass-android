# 19. D7: apartar una bóveda y empezar otra

En `kp-store`, `kp-vault` y `app`. Da a las pantallas `Access.setAside` y `Access.startEmpty`.

**Hace**: guardar aparte la bóveda que no se puede usar y empezar una vacía con las claves que hay; y empezar una vacía cuando no hay ninguna.
**No hace**: borrar nada, volver a una apartada (no hay pantalla), ni pedir la confirmación, que es de la pantalla.
**Depende de** D6, de D14 (`31-revocaciones.md`) y de C17 (`29-soltar-la-boveda.md`).

## API

```kotlin
// kp-store, en VaultPlace
/** Keeps whatever there is under another name, whole and untouched. Only over [VaultFile.Present], [VaultFile.Damaged] and
 * [VaultFile.OtherVersion], and with nobody using it.
 * If it would forget who was taken their permission back, it touches nothing (`31-revocaciones.md`). */
suspend fun setAside(): NewVaultResult

// kp-vault, en VaultRepository
/** Forgets the vault that it had open. Only with no session. @return false if somebody is still using it. */
suspend fun letGo(): Boolean

// app. Whoever has the vault open: one is VaultRepository, the other is Connection
internal interface VaultReader {
    suspend fun letGo(): Boolean
    /** The vault can be used again, the same or another: what it could not read meanwhile is read now. */
    fun back()
}
internal interface VaultBorrower { suspend fun <T : Any> withoutVault(work: suspend () -> T): T? }

/** Runs what changes the vault for another, with nobody using it. Every vault is made inside. */
internal class VaultChange(reader: VaultReader, borrower: VaultBorrower) {
    /** Null: somebody would not let go, and [work] has not begun. */
    suspend operator fun <T : Any> invoke(work: suspend () -> T): T?
}

/** Changes the vault of the phone for an empty one. */
internal class OtherVault(place: VaultPlace, date: VaultDate, change: VaultChange, watch: StartWatch) {
    suspend fun setAside(): Outcome<Unit>
    suspend fun startEmpty(): Outcome<Unit>
}
```

## En el disco

Se renombra **la carpeta entera**, `kryptopass-vault-v1` a `kryptopass-vault-v1.aside-N`, con el primer número libre, en `no_backup`, y se asegura `no_backup`. Es un solo paso: el diario se va con su bóveda, y sirve también cuando lo dañado
es la carpeta o hay un archivo en su sitio. Nunca se pisa una anterior. `look` no mira las apartadas. Con el almacén que dio `open()` todavía abierto, `Failed`: el turno de `SqliteVaultPlace` impide que se abra a la vez.

## Orden

`setAside`, solo si `watch.look()` acaba de decir `KeyMissing`, o `VaultUnreadable` por `Damaged` u `OtherVersion`. Con `Unreadable`, nunca: puede ser pasajero.

1. `VaultChange` llama a `reader.letGo()`. Fuera de `Ready` no hay sesión (D6), así que solo falta esperar a lo que estuviera acabando, 8 s como mucho. En `VaultRepository`, cada
   trabajo, también los que solo leen, comprueba la sesión y se apunta en **un solo paso**, con `gate`, antes de abrir la bóveda; y se borra al acabar, pase lo que pase. `letGo` espera a que no quede ninguno y suelta la referencia bajo el mismo
   cerrojo. Comprobar sin apuntarse no basta: `letGo` podría no ver a nadie, y el trabajo abrirla después.
2. Después, a `borrower.withoutVault { … }`, que apaga Sync con todos antes de ejecutar nada. Null en cualquiera de los dos: la bóveda es la misma.
3. Dentro, sin que se pueda cancelar a medias, **se vuelve a mirar** con `watch.look()`, y solo se sigue si todavía es uno de esos tres: desde la primera mirada pueden pasar 16 s, y en ese rato puede llegar la clave que abre la bóveda. Después, `forgetVault`, `place.setAside()` y, si hay claves, `place.create(afterAnother = true)`.
4. `watch.look()`. **Lo que se responde sale de ahí**, no de lo que dijo cada paso: `place.setAside()` y `place.create(afterAnother = true)` pueden haberlo hecho y fallar después, al asegurarlo en el disco. Por eso, tras un `Failed` de `setAside` se vuelve a mirar, y
   solo se crea si ya no hay nada. Con `WouldForget` no ha cambiado nada, y se responde eso.
   **Entre apartar y crear se mira con `place.look()`, no con `watch.look()`**: publicar ahí enseñaría un instante «Falta la bóveda». `OtherVault` recibe aparte si hay claves. Si ya no hay bóveda, es que se apartó, aunque el paso dijera `Failed`; y se responde así.
   **Toda salida posterior a `place.setAside()` pasa por `watch.look()`**, también si `create` falla o responde `WouldForget`: si no, la pantalla seguiría con la bóveda ya apartada. Solo se libra el `WouldForget` del propio `setAside`, que no cambia nada.
   **Claves dañadas o que no se pueden leer no son «ninguna»**: no se crea nada ni se responde «hecho», y se publica lo que diga `watch.look()`.

**`VaultChange` llama siempre a `reader.back()` al terminar**, después de `withoutVault` y pase lo que pase. Dentro, `watch` puede publicar `Ready` cuando la bóveda todavía no se presta, y una clave que llega también: con la clave ya abierta, esa primera lectura
falla y nadie la repetiría, así que quedaría abierta y sin lista. En `VaultRepository`, `back` despierta la lectura; sin sesión no hace nada.

`startEmpty`, solo si acaba de decir `VaultMissing`: `forgetVault` y `place.create(afterAnother = true)`, dentro de `VaultChange`, y `watch.look()`.

`NewVault` pasa a crear también dentro de `VaultChange`, con `afterAnother = false`. Si responde `WouldForget`, el mismo texto de la tabla. El motivo de `VaultChange`: unas marcas de Sync viejas no pueden encontrarse una bóveda nueva. Con la clave que llega de otro dispositivo, la sesión que la trae sigue: sin claves, ninguna usa la bóveda.

| Falla o se corta | Queda | Qué responde |
| --- | --- | --- |
| Al volver a mirar sale `Unreadable` | Nada apartado, con Sync apagado | «No se pudo apartar la bóveda.» |
| Al volver a mirar, la bóveda ya se puede usar | La bóveda de siempre, con Sync apagado | «La bóveda ya se puede abrir. No se ha apartado.» |
| Se perdería a quién se le retiró el permiso (`WouldForget`), al apartar o en `startEmpty` | Nada apartado ni creado. Como en la fila de «antes de apartar», sin fecha de la última copia y con Sync apagado | El de `wouldForget(…)`, en `services/WouldForget.kt`: por qué no se puede, cómo empezar de cero y qué se pierde. `true` al apartar, `false` en `startEmpty` y `NewVault` |
| Antes de apartar | Todo como estaba. Como mucho, sin fecha de la última copia y con Sync apagado: se enciende en Dispositivos | «No se pudo apartar la bóveda.» |
| Apartada, sin crear, y hay claves | `VaultMissing`, que tiene su botón | «No se pudo crear la bóveda.» |
| Apartada, y no hay claves | `Empty`: la bienvenida. No es un fallo | Hecho |
| Creada | `Ready`: el candado, o abierta si la clave ya lo estaba | Hecho |

Dos toques seguidos: van de uno en uno, y el segundo vuelve a mirar y ya no encuentra nada que apartar, así que no aparta la nueva.

## Lo que se va con la bóveda apartada

Dentro de la bóveda están también los permisos que las claves dieron y quitaron a los dispositivos.

- **Los que dieron** se pierden. Por eso Sync queda apagado con todos, y encenderlo vuelve a darlos, con la contraseña de la persona (C17). Así la bóveda nueva tampoco se llena sola desde los otros dispositivos.
- **Los que quitaron** no se pierden: `place.create(afterAnother = true)` los pone en la nueva (D14). Si se perdieron, no se empieza otra.
- Los dispositivos siguen vinculados. Que la confirmación diga que Sync se apagará está pedido en `decisiones.md`.

Las apartadas se quedan en el teléfono para siempre, sin un sitio donde verlas ni borrarlas: es otra pregunta para el usuario, en `decisiones.md`.

## Se acepta con

Leerlo y compilar. Los casos van en `40-casos-para-probar.md`.
