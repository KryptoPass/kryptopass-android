# Transferencia de clave v3: teléfono → Desktop

Autorizada por el usuario el 2026-10-25 («si dale»), junto con permitir que el
teléfono reemplace su clave guardada por una versión editada de la misma clave.
Sigue sujeta a la revisión de seguridad independiente pedida para el final.

## Negociación

`SessionHello.synthetic_key_transfer_version`:

- `1`: fixture sintética, Desktop → teléfono.
- `2`: además la identidad de la bóveda (`key_purpose = 1`), Desktop → teléfono.
- `3`: además la identidad de la bóveda en sentido **teléfono → Desktop**.

La versión efectiva es el mínimo de ambos lados. El sentido inverso solo se
permite con versión efectiva ≥ 3 y solo con `key_purpose = 1`.

## Roles y mensajes

No hay mensajes nuevos. Se reutilizan los `SyntheticKey*` existentes. En cada
`transfer_id`, quien envía `SyntheticKeyOffer` es el **emisor** y el otro el
**receptor**.

| Mensaje | Sentido |
|---|---|
| `SyntheticKeyOffer` | emisor → receptor |
| `SyntheticKeyDecision` | receptor → emisor |
| `SyntheticKeyChunk` | emisor → receptor |
| `SyntheticKeyComplete` | emisor → receptor |
| `SyntheticKeyReceipt` | receptor → emisor |
| `SyntheticKeyAbort` | cualquiera, para su `transfer_id` |

Enrutado al recibir: `Offer`, `Chunk` y `Complete` van al actor receptor local;
`Decision` y `Receipt` al actor emisor local; `Abort` al actor que tenga ese
`transfer_id`. Un mensaje para un actor sin esa operación activa es error de
protocolo de la transferencia (no de la sesión).

Una sola operación activa por sesión, sumando ambos sentidos. Si llega una
oferta mientras hay otra activa, se responde `SyntheticKeyAbort` con
`code = 4` para el `transfer_id` ofrecido y no se toca la activa. Terminada una
operación (completa, rechazada, cancelada, caducada o fallida) puede empezar
otra en la misma sesión.

## Contenido de la oferta (teléfono → Desktop)

- `transfer_id`: 16 bytes aleatorios, no todos cero.
- `openpgp_fingerprint`: 20 bytes (v4) de la clave primaria.
- `total_size`: tamaño del bloque, 1..1 MiB.
- `sha256_digest`: SHA-256 del bloque completo.
- `encrypted_challenge`: mensaje OpenPGP binario, 1..16 KiB, que cifra 32 bytes
  aleatorios para la propia clave ofrecida.
- `key_purpose = 1`.

El bloque es la **clave privada protegida por su contraseña OpenPGP** en
formato binario (paquetes OpenPGP), exactamente la guardada en el teléfono.
Nunca va descifrada.

Los fragmentos van en orden estricto, 1..32 KiB cada uno, con el mismo
`total_size` y `sha256_digest` que la oferta.

## Receptor Desktop

1. Valida la oferta: versión, propósito, tamaños, id y huella.
2. Muestra el emisor (dispositivo de confianza de la sesión) y la huella
   completa. Indica también:
   - si la clave ya existe en GnuPG, en cuyo caso se combinará;
   - si es nueva;
   - si **no coincide** con la clave principal de la bóveda activa, en cuyo
     caso se rechaza.
3. Solo tras aceptar envía `SyntheticKeyDecision{accepted=true}`; si se rechaza,
   `accepted=false`.
4. Recibe los fragmentos y comprueba tamaño y digest al completar. Comprueba que
   es exactamente una clave privada protegida, con todas sus partes secretas
   protegidas por contraseña, y cuya huella primaria es la ofrecida.
5. Importa en GnuPG:
   - si no existe, la crea;
   - si existe, la combina con `gpg --import`, que añade identidades, subclaves
     y firmas nuevas y no borra nada.
   Nunca borra ni reemplaza material existente.
6. Descifra el desafío con GnuPG (pinentry puede pedir la contraseña) y
   comprueba que la clave usada pertenece a la huella ofrecida.
7. Envía `SyntheticKeyReceipt{transfer_id, openpgp_fingerprint,
   challenge_sha256 = SHA-256(texto del desafío)}`, solo tras importar y
   descifrar con éxito.

Cualquier fallo envía `SyntheticKeyAbort` con `code = 4`, borra los bytes
recibidos y no deja temporales persistentes.

## Emisor teléfono

- Inicio solo por acción local explícita, con huella dactilar. Nunca automático
  al reconectar ni junto con Sync.
- Caduca a los 300 s desde la oferta, incluida la decisión humana y pinentry
  en Desktop. El receptor usa el mismo límite.
- Completa solo con un recibo cuya huella y `challenge_sha256` coincidan. Si se
  cierra la conexión tras enviar todo sin recibo, el resultado es «incierto».

## Reemplazo de la clave en el teléfono

El almacén sellado pasa de «solo crear» a permitir **reemplazar por la misma
huella** tras autenticación biométrica de esa operación. Se usa para guardar la
versión editada por `keyring-core` (caducidad, identidades, subclaves,
contraseña, revocación). Una huella distinta sigue rechazándose: cambiar de
identidad exige borrar el perfil explícitamente.

## Registro

Solo fases, códigos y tamaños. Nunca claves, contraseñas, desafíos, IDs de
usuario ni payloads.
