# :kp-icons

Los iconos de los elementos mientras la bóveda está abierta. Hay uno en toda la app, `CoreIcons`, sobre la crate `kp-icons`:
qué descargar, cuándo guardar y qué pedir lo decide ella (`../../../kryptopass-core/crates/kp-icons/README.md`). Aquí se le
da la tabla, las llaves y los momentos en que la bóveda se abre y se cierra.

| Para | Función |
| --- | --- |
| La bóveda (`VaultIcons`) | `opened`, `closed`, `settled`, `restore`, `siteOf` |
| La pantalla | `revision`, `cached`, `draw` |
| Otros dispositivos | `asks`, `request`, `answer`, `accept` |

## Reglas

- Abrir y cerrar van en una cola propia, uno detrás de otro: al cerrar puede quedar algo por guardar.
- Al bloquear se borran las imágenes dibujadas en ese momento. La memoria de Rust se borra justo después, en la cola.
- Nunca le pide a la persona una llave: solo usa las que ya están abiertas.
- Sin permiso para descargar no sale nada a Internet, y se siguen viendo los que traen los otros dispositivos.
- Guardar iconos no avisa a nadie: ni se relee la bóveda ni empieza una ronda de Sync.
