# :kp-vault

La bóveda del teléfono mientras está abierta. Hay una en toda la app, `VaultRepository`, y se abre y se cierra con la primera
llave de `:kp-keystore`. Al bloquear, la lista y lo que se estaba haciendo desaparecen en ese momento.

No abre ni cierra el archivo: recibe un `VaultStorage` de quien lleva la conexión. No tiene textos para la persona ni pantallas.

| Para | Función |
| --- | --- |
| Ver | `content` (sin secretos; `null` si está cerrada), `open` |
| Sacar un secreto | `reveal`, `code`, `copyable` |
| Escribir | `blank`, `edit`, `save`, `favorite`, `trash` |
| Historial | `history`, `compare`, `recover` |
| Conflictos | `parting`, `join` |
| Copia de seguridad | `backUp`, `restore` (une, no borra) |

Todo responde un `VaultAnswer` y nada lanza excepciones. Quién escribió cada versión lo dice `DeviceBook`.

## Reglas

- La lista guarda qué campos hay, nunca un secreto. De las contraseñas solo queda una marca, para ver las repetidas.
- Nada pregunta por su cuenta: solo `restore` puede pedir una llave. Lo de otra llave cerrada sale en la lista como cerrado.
- `save` parte de la versión que se abrió. Si llegó otra, une lo que no choca; si choca, quedan las dos.
- En un conflicto un secreto nunca viene elegido, y la versión unida tiene por padres a todas las ramas.
- Los bytes son los mismos que en Desktop: el formato no se cambia aquí.
