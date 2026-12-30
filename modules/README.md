# Módulos

La lógica de la app, un trabajo por módulo. Equivale a la carpeta `crates/` de `../../kryptopass-core`: si un módulo hace lo
mismo que una crate, lleva su nombre. Lo que se ve está en `../ui`, y ningún módulo depende de ello.

| Módulo | Qué hace | Usa | En Rust |
| --- | --- | --- | --- |
| `kp-keystore` | Guarda las llaves, pide permiso (huella o contraseña), las abre y las presta para una tarea | | `kp-keystate` y `kp-pinentry`, con gpg-agent |
| `kp-openpgp` | Toda operación con claves: cifrar, descifrar, firmar, crear, renovar y revocar. Guarda las públicas de otros y las busca | `kp-keystore` | `kp-openpgp` |
| `kp-vault` | La bóveda abierta: lista, secretos, formularios, historial, conflictos y copia de seguridad | `kp-core`, `kp-store`, `kp-template`, `kp-openpgp`, `kp-icons` | |
| `kp-icons` | Los iconos de los elementos: los abre y los cierra con la bóveda, y los da dibujados. Todo lo que se decide lo decide la crate | `kp-ffi`, `kp-store`, `kp-openpgp` | `kp-icons` |
| `kp-core` | Reglas de la bóveda: elementos, versiones, conflictos y qué trae una copia de seguridad | `kp-sync` | `kp-core` |
| `kp-store` | La guarda en SQLite, y lee y escribe el archivo de las copias de seguridad | `kp-core` | `kp-store` |
| `kp-template` | Plantillas: qué campos tiene cada tipo de elemento y qué valores valen | | `kp-template` |
| `kp-autofill` | Qué campos tiene el formulario de otra app, quién lo pide de verdad y qué cuentas le corresponden | | `kp-sites` pone la regla |
| `kp-qr-scanner` | Lee códigos QR con la cámara. Trae su visor, sin el aspecto de KryptoPass | | |
| `kp-connection` | Los dispositivos vinculados: vincular, volver a conectar, mandar y recibir la clave, y Sync | `kp-net`, `kp-transport`, `kp-peers`, `kp-devices`, `kp-sync`, `kp-store`, `kp-openpgp` | |
| `kp-transport` | Por dónde sale cada conexión: red local, directa o TURN, y las reglas de la VPN | `kp-net`, `kp-ffi`, `kp-peers` | |
| `kp-net` | La red: mira las del teléfono, avisa cuando cambian y dice si la red local e Internet se pueden usar, por qué no, y desde cuándo | `kp-ffi` | `kp-net` |
| `kp-peers` | Presenta dos dispositivos: código, Noise y los dibujos | `kp-protocol`, `kp-ffi` | `kp-pairing` |
| `kp-devices` | La lista de dispositivos de confianza y el estado de cada sesión | | |
| `kp-sync` | Intercambia cambios entre dispositivos | `kp-protocol` | `kp-sync` |
| `kp-protocol` | Formato de los mensajes | | `kp-protocol` |
| `kp-ffi` | Puente con el núcleo en Rust | | `kp-ffi` |
| `kp-settings` | Lo que la persona eligió en los ajustes: lo guarda, dice qué hay que obedecer y no lo pierde. Y recuerdos que solo se enseñan, como la fecha de la última copia | | |
| `kp-sealed-file` | Un archivo pequeño que se lee entero: sellado contra daños, y reemplazado sin perder el anterior | | |

El paquete de Kotlin es el nombre sin `kp-`: `kp-keystore` es `org.kryptopass.keystore`.
