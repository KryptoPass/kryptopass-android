# C14. Enviar y recibir una clave

**Hace.** Lleva una clave de la persona de un equipo a otro por una sesión hecha, siempre cerrada con su contraseña. Resuelve L1 a L10.
**No hace.** No enciende Sync ni crea bóvedas, no elige qué clave y no pone textos. El formato es el de `workspace/docs/key-transfer.md` y no cambia.
**Va después** de C9. Entra en la sesión como un `Handler` (C15); hasta entonces lo llama `SessionRuntime`. El plan del núcleo quita `kp-openpgp` y `kp-keystore`, no esto: quedan detrás de `KeyVault`.

## Partes, en `kp-connection`

| Parte | Su único trabajo |
| --- | --- |
| `Offering` | Enviar. Función pura: `(estado, suceso, ahora) → (estado, órdenes)` |
| `Taking` | Recibir, hasta tenerla entera y comprobada. Igual de pura |
| `KeyVault` | Lo que hace falta de las claves: ver, leer cerrada, guardar, descifrar y cifrar el reto. Es `HeldKeys` sin firmar ni verificar |
| `KeyExchange` | Une las tres con la sesión: **una operación a la vez, sumando los dos sentidos** |

Los bytes de la clave viven solo en `KeyExchange`, en un sitio que se borra al terminar por cualquier camino. Ni `toString`, ni registro, ni estado los llevan. Se registran fase, código y tamaño.

```kotlin
suspend fun send(to: DeviceId, fingerprint: String): Sent
/** Waiting is what accepts it. Cancelling the wait refuses it. */
suspend fun receive(from: DeviceId): Received        // Arrived(owner, fingerprint), or a case
/** It touches nothing but the keys. [password] is wiped. */
suspend fun keep(arrived: Arrived, password: CharArray): Keeping
fun refuse(arrived: Arrived)
```

- `Sent`: `Done` · `Refused` · `Expired` · `CancelledThere` · `Unconfirmed` · `Cut` · `Cannot(why)` (no está, huella de la versión 6, el otro no puede ahora, ya hay otra) · `Key(answer)`.
- `Received`: `Arrived` · `AlreadyHere` · `NoPassword` · `NotTheOne` · `Unusable` · `Expired` · `CancelledThere` · `Cut`.
- `Keeping`: `Kept(confirmed)` · `WrongPassword` · `Expired` · `NotKept` · `NotKnown` · `Cut`.

## Reglas

- **Nadie la esperaba:** se rechaza antes de recibir un byte, y se puede volver a ofrecer (L1). Una «clave de prueba» también, y solo va al registro.
- **Al llegar entera** se comprueba tamaño, resumen, que tenga parte privada, contraseña en todas sus partes, que sirva para cifrar y que sea la ofrecida (L2). Después se dice de quién es, y **espera sin guardarse** hasta `keep`.
- **Contraseña mala:** se pide otra vez, sin repetir el envío (L3). El `CharArray` se borra siempre.
- **Guardar solo crea**, nunca reemplaza. Si la respuesta no es clara, se mira el disco: está, `Kept`; no está, `NotKept`; no se puede leer, `NotKnown` (L5).
- **El recibo** demuestra que aquí se lee con ella: descifra el reto (L9). Lo guardado vale aunque el recibo no salga: `Kept(confirmed = false)` (L4).
- **Sync ya no va dentro.** Con `Arrived`, `app` hace tres pasos en un solo sitio (D10): bóveda si falta, `keep`, y encender Sync con quien la envió (C9). Sync va el último porque una bóveda nueva lo apaga con todos. No depende de que siga la sesión, así que un corte ya no lo deja apagado sin decirlo (L10): si falla, la clave se queda y `app` lo sabe. Cuesta una reconexión más.
- **Plazos:** 300 s en los dos sentidos. Hoy recibir caduca a los 120 aunque la persona esté escribiendo la contraseña, y el documento pide 300 también ahí (L7).
- Con la app fuera de pantalla se cancela lo que se recibe, como hoy. Durante una operación la sesión no se renueva por cambios de claves (S8).

| Se corta o se cancela | Enviando | Recibiendo |
| --- | --- | --- |
| Antes de mandar todo, o de guardar | `Cut`; allí no hay nada | `Cut`; aquí no hay nada |
| Mandado todo y sin recibo | `Unconfirmed` (L8) | Si se estaba guardando, se termina de guardar y se responde lo que haya en el disco |
| Trozos en camino tras cancelar | | Se tiran sin cerrar la sesión (L6) |
| Muere el proceso | Nada que deshacer | O está guardada entera o no está. Sync apagado, y se ve |
| Oferta mientras hay otra | Se rechaza la nueva con código 4 | Igual |

**Renovar o cerrar la sesión** corta la operación, salvo guardar, que va en un ámbito propio y acaba siempre.

## Se borra

`KeyReceiver.kt`, `KeySender.kt`, `KeyTransfers.kt`, `KeyTransferState.kt` con sus frases, y `renewSessionForSync`. Los textos pasan a `app`, con datos.
