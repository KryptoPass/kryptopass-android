# C17. Soltar la bóveda

**Hace.** Deja la bóveda sin usar por el lado de conexión mientras otro la aparta o la cambia (D7 de datos), y después vuelve a abrir la que haya, con Sync apagado. Resuelve S10.
**No hace.** No aparta, no crea y no decide cuándo. Tampoco suelta lo que tenga `VaultRepository`: eso lo hace datos **antes** de llamar: deja de admitir trabajo,
espera al que tiene en curso y entonces llama. `Connection.vault()` da el almacén sin contarlo hasta C9.
**Va después** del paso 2 de D4 (S9), y antes de D7. Es puente: C9 se lleva el préstamo a `SyncPort` y borra el resto.

## API, en `Connection`

```kotlin
/**
 * Runs [work], which changes the vault for another, while nothing here uses it or can open it. Sync ends up off with every device. Null if it could not be let go in time, or if
 * somebody else is already doing this: then [work] has not begun.
 */
suspend fun <T : Any> withoutVault(work: suspend () -> T): T?
```

Durante `work`, `Connection.vault()` da nulo. `work` no debe pedirla. Lo que lance `work` sale tal cual.

## Cómo: la bóveda se presta

Hoy cualquiera se queda con el almacén y nadie sabe quién lo tiene. Desde ahora, en `VaultSync`, se usa solo prestado, y se cuenta:

```kotlin
/** Null if the peer does not sync or there is no key. What it gives has to be closed; twice is harmless. */
fun borrow(peer: DeviceId, renew: () -> Unit): VaultTurn?
/** `renew` is called at most once, never after closing: the vault is needed back, or it has come back. */
sealed interface VaultTurn : AutoCloseable {
    class Lent(val binding: SyncBinding) : VaultTurn
    /** It cannot be opened, or it was let go. Sync waits, and the session goes on. */
    class Away : VaultTurn
}
/** For what is done here in one go: statements, certificates, revoking. */
private fun <T> lend(use: (AndroidVaultStore) -> T): T
```

- **La sesión** pide su turno al empezar y lo cierra al acabar, después de cerrar su `SyncSession`, también si sale antes de llegar al bucle. `renew` es `requestDisconnect(SUPERSEDED)`: al terminar, la app
  vuelve a buscar a ese equipo como ya hace hoy. No se reutiliza el `SyncBinding` de la sesión anterior: cada una pone el suyo en `syncBindings` y quita solo el suyo.
- **Certificar y retirar** firman sin préstamo, porque la persona puede tardar, y lo piden solo para escribir. Si en ese momento la bóveda está soltada, se responde que no se hizo.

`withoutVault`, en orden:

1. Marca la bóveda como soltada. Desde aquí, la sesión que la pida recibe `Away`, y lo demás falla.
2. Llama al `renew` de los préstamos que hay y espera a que no quede ninguno, 8 s como mucho.
3. Cierra el almacén y olvida la referencia.
4. Apaga Sync con todos los equipos, y lo asegura en el disco (abajo).
5. Ejecuta `work`.
6. Siempre, también con la corrutina cancelada, porque no suspende: quita la marca y se lleva la lista de los `Away` abiertos, y después llama al `renew` de cada uno.

Dar un `Away` lo apunta en la lista en el mismo paso en que se niega. Por eso ninguna sesión se queda en pausa por haber preguntado justo antes de quitar la marca, y no hay que mirar en qué estado está cada una.

La marca, los préstamos, los `Away` y la referencia cambian bajo el mismo cerrojo de `VaultSync`. Nada espera, llama a `renew` ni ejecuta `work` con el cerrojo cogido.

## Otra bóveda empieza con Sync apagado

En la bóveda van los permisos que las claves dieron y quitaron a los dispositivos (contrato, §4). Una vacía no los tiene: con Sync encendido, este teléfono escribiría sin certificado y nadie lo aceptaría, y un equipo al que se le
quitó el permiso podría entrar con su certificado viejo. Certificar pide siempre a la persona (§4.1), así que no puede hacerse solo. Por eso Sync se apaga con todos **antes** de `work`: si se corta en cualquier punto, nunca hay una bóveda nueva con Sync encendido.
Mientras la bóveda esté soltada, encender Sync se niega, también si acaba de llegar una llave. Encenderlo después certifica, y el otro equipo manda sus revocaciones antes que nada (`SyncTrust`).

Por eso **toda bóveda nueva nace dentro de `withoutVault`**: apartar, empezar vacía y la primera de todas. Crear la primera al recibir una clave no corta esa sesión: sin claves, ninguna tiene un préstamo.

Las revocaciones las conserva datos en una copia fuera de la bóveda (pieza de `kp-store`), y `place.create()` las mete en la nueva dentro de `work`. Si no se pueden recuperar, D7 no empieza otra bóveda (C18, aplazada).

En el código, los préstamos están en `VaultLoans.kt`, sin Android, y las marcas de Sync en `SyncMarkers.kt`; `VaultSync` los usa.

## Cuando algo va mal

| Caso | Qué pasa |
| --- | --- |
| Un préstamo no vuelve en 8 s | Nulo, y el almacén no se cierra: cerrarlo con alguien dentro rompería una escritura |
| Dos a la vez | El segundo recibe nulo enseguida |
| Se cancela esperando | Paso 6, y nada se ha cerrado ni apartado |
| Se cancela durante `work` | Es de `work`: datos decide qué no se puede dejar a medias. Aquí, paso 6 |
| No se puede apagar Sync con alguno | Nulo, y `work` no empieza. Los que ya se apagaron, así se quedan |
| `work` falla y no se apartó nada | La bóveda de siempre, con Sync apagado: se enciende en Dispositivos |
| La app se está cerrando | Nulo |
| Cerrar el almacén falla | Nulo, y se olvida la referencia: la siguiente vez se abre de nuevo |
| Llegaba una llave por esa sesión | Se corta como en cualquier desconexión. Sin guardar, se puede ofrecer otra vez. **Límite:** ya guardada pero sin terminar, Sync queda apagado con ese equipo y la persona lo enciende en Dispositivos; lo mejora C14 |

En disco solo borra marcas de Sync, una a una; cortado a medias, unos quedan apagados y otros no, y todavía es la bóveda de siempre. Al registro van el paso, cuántos préstamos se esperaban y el motivo, sin dispositivos.

## Se borra

Las aperturas sueltas de `openStore()` dentro de `VaultSync`, `VaultSync.binding` con `VaultNotOpenException`, a los que sustituye `VaultTurn`, y la reutilización de `syncBindings` entre sesiones.
