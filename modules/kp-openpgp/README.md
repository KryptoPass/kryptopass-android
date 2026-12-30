# :kp-openpgp

Todo lo que se hace con claves OpenPGP. Pide cada llave a `:kp-keystore`, que pregunta a la persona si hace falta:

```kotlin
val openPgp = OpenPgp(Keystore.of(context))
val text = openPgp.decrypt(message, key)                                    // KeyAnswer<ByteArray>
val all = openPgp.reading(key) { reader -> list.map(reader::decrypt) }      // un permiso para toda la lista
```

| Para | Función |
| --- | --- |
| Leer | `decrypt`, `reading`, `decryptBackup` |
| Firmar | `signStatement`, `signing` |
| Claves propias | `create`, `createLike` (con la contraseña de otra), `renew`, `revoke`, `changePassword` |
| Sin clave privada | `encrypt`, `encryptBackup`, `recipients`, `verifyStatement`, `isRevoked`, `inspect`, `hasPassword`, `keygrips`, `publicCertificate`, `publicKeyArmored`, `armored` |
| Claves de otras personas | `PublicKeys` |
| Buscar una por correo | `KeyServer` |

Lo que necesita una clave privada no lanza: el fallo va en `KeyAnswer`. El resto lanza `OpenPgpException` o `KeyringException` y se
llama fuera del hilo principal.

- `renew` renueva también las subclaves en uso que tienen caducidad propia. No revive una que se sustituyó y caducó.
- Una clave revocada o caducada sigue leyendo lo que ya se cifró para ella.
- `PublicKeys` guarda un archivo por clave, aparte de las privadas, y rechaza las privadas. Al añadir una que ya estaba une las dos: una
  copia vieja no deshace una revocación. Hay un objeto en todo el proceso.
- `KeyServer` pregunta a keys.openpgp.org **solo cuando la persona busca**: el servidor se entera del correo. No sigue
  redirecciones, no dice qué teléfono es y comprueba que la clave sea de ese correo. Encontrarla no la hace de fiar: hay que comparar la huella.

La librería es PGPainless. `Messages`, `Statements` y `Keyring` trabajan con la llave ya abierta y son internos. Las pruebas usan un
GnuPG con carpeta propia, nunca el de la persona.
