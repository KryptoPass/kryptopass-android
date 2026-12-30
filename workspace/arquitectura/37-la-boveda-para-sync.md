# C9. La bóveda para Sync

**Hace.** Sync usa la bóveda prestada, a través de `SyncPort`, y conexión deja de abrirla, cerrarla y saber dónde está. Resuelve S7, S9, S10, S11 y V15 por este lado.
**No hace.** No cambia el protocolo ni `SyncSession`: `kp-sync` lo borra el paso 3 del plan del núcleo, y queda detrás de una sola clase. No decide la sesión (C15).
**Va después** de C7 y C8, y **a la vez que D15** de datos, que hace `kp-vault` dueño de la bóveda abierta y del préstamo.

## Lo que conexión pide, en `kp-connection`

```kotlin
/** The vault, for as long as somebody uses it. `app` joins it to kp-vault. Not for the main thread. */
interface SyncPort {
    /** For one session. [renew] is called at most once, and never after closing: the vault is needed back, or it has come back. */
    fun borrow(renew: () -> Unit): VaultLoan
    /**
     * For something done in one go: only disk, because nobody else reads meanwhile. Null: the vault is away or does not
     * open, and [use] has not run. The number changes every time the vault is let go, and it is only in memory.
     */
    fun <T : Any> once(use: (store: SyncStore, number: Long) -> T): T?
}
sealed interface VaultLoan : AutoCloseable {
    /** @param keys who may write with each key. */
    interface Lent : VaultLoan { val store: SyncStore; val keys: KeyTrust }
    interface Away : VaultLoan
}
```

Es el préstamo de C17 tal cual, con sus reglas: contar, marcar, llamar a `renew`, 8 s, y siempre devolver. Solo cambia de módulo: `VaultLoans` pasa a `kp-vault` sin `SyncBinding` dentro, y también `HeldKeyTrust`, hecha sobre `Keystore` y `OpenPgp`. Si las claves no se pueden leer, sigue siendo `STORAGE`, no «no aceptada». `app` solo une los dos lados, sin lógica.

## Lo que conexión da

```kotlin
/** Who this phone is in the vault. `app` joins it to the interface of kp-vault, as with SyncPort: neither module knows the other. */
class DeviceAuthor(identities: Identities, trust: TrustStore) {
    /** To read. It makes nothing. Null: there is no identity, or it cannot be read now. */
    fun known(): SyncPublicIdentity?
    /** To write. It makes the identity if there was none. Signs, Damaged, Newer or Unavailable. */
    fun signer(): AuthorAnswer
}
/** With which devices the person has Sync on. The only owner of the marks. */
class SyncChoices(directory: File, trusted: (DeviceId) -> Boolean) {
    fun of(device: DeviceId): Choice                    // On, Off, Unknown
    fun on(device: DeviceId)                            // throws if it is not trusted, or not on the disk
    fun off(device: DeviceId)
    /** On the disk when it returns. Called by kp-vault before the vault is changed for another. */
    fun offForAll()
}
```

- **`DeviceAuthor`** tiene dos preguntas porque leer también necesita saber quién es este teléfono: «hecho aquí» y las dos ramas de un conflicto. Sin identidad la bóveda se lee igual, y nada sale como «hecho aquí». `signer` abre la confianza después de crear. Nada privado queda fuera de cada firma.
- **La señal de «ya hay identidad» es de `Identities`**, que se construye antes que todos: `made: SharedFlow<Unit>`, y conexión la escucha. Así `app` construye en línea recta: identidad y confianza, autor, bóveda, conexión.
- **`SyncChoices`** conserva los archivos de hoy. `Unknown` (no se puede leer la marca) vale como apagado y se registra; hoy termina la sesión. No se borra ni se rehace.
- **Quien cambia la bóveda** (`VaultChange` de datos) llama a `kp-vault`, que recibe `offForAll` al construirse, como una función sin nombre de Sync, y lo ejecuta en su sitio: soltada, cerrada y antes del trabajo. `Connection.withoutVault` desaparece.

## Encender Sync con un dispositivo

1. Tiene que ser de confianza y no estar en `leaving`.
2. Se certifica este teléfono con cada clave: se mira en `once` si hace falta, se firma **sin préstamo** porque la persona puede tardar, y se guarda en otro `once`. Basta una. Si la persona cancela, no se le pregunta por las demás (S7).
3. `SyncChoices.on`, dentro de `once`. Mira **otra vez** la confianza, bajo el mismo cerrojo que `off`: mientras la persona firmaba, el dispositivo pudo olvidarse. Como `leave` va siempre antes que `off`, en cualquier orden queda apagado (V15). Y si la bóveda está soltada no se enciende, y nadie puede soltarla entre comprobarlo y escribir la marca.
4. Se renueva la sesión que haya con ese dispositivo, para que la siguiente lleve Sync.

| Se corta o falla | Queda |
| --- | --- |
| Entre el 2 y el 3 | Certificado y apagado. Encender otra vez no vuelve a preguntar |
| Entre el 3 y el 4 | Encendido; empieza en la siguiente sesión |
| La bóveda se suelta mientras la persona responde | No se guarda la firma, no se enciende y se dice |
| Se cambia por otra mientras la persona responde | El número de `once` no es el de antes de firmar: como si se hubiera soltado. Cambia aunque el cambio fallara, y entonces Sync ya está apagado |
| Dos a la vez, el mismo o distinto | De uno en uno |
| La persona sale mientras firma | Nada escrito |

La respuesta es un caso, no una frase: `On`, `NoKeys`, `Revoked` (su clave le quitó el permiso a este teléfono), `Key(answer)`, `VaultAway`, `NotLinked`, `Failed`. El texto lo pone quien lo enseña.
**Apagar** quita la marca y renueva la sesión. La bóveda y los certificados se quedan.

## En la sesión, hasta C15

`SessionRuntime` pide `borrow` al empezar y lo cierra al final, después de `SyncSession`. Con `Away`, sin claves o con la marca apagada, la sesión sigue sin Sync (S9). Unir préstamo, confianza y claves en un `SyncSession` lo hace una clase, `SyncEngines`, la única que conoce `SyncSession.Binding`.

## Se borra

`VaultSync.kt`, `OpenVault`, `VaultLoans.kt` y `VaultTurn` de `kp-connection`, `SyncBinding`, `HeldKeyTrust`, `SyncMarkers` (pasa a ser `SyncChoices`), `Connection.vault()`, `withoutVault`, `openStore`, y la dependencia de `kp-connection` en `kp-store`.
`revoke`, `standing` y `certifying` no los llama nadie y ninguna pantalla los pide: no se mueven. Retirar el permiso a un dispositivo es una pieza futura, con su pantalla; `AndroidVaultStore.revokeDevice` se queda para ella.
