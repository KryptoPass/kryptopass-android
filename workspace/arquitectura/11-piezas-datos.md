# 11. Piezas de datos, en orden

Entre paréntesis, los fallos de `30-fallos-del-prototipo.md` que resuelve cada una.

| | Pieza | Depende de | Borra |
| --- | --- | --- | --- |
| D1 | `kp-settings`: ajustes con un dueño (`12-ajustes.md`) (1, 2) | | Nada: nadie lo usa hasta D3, y hasta entonces no se da por hecha |
| D2 | Recuerdos, en el mismo módulo (`13-recuerdos.md`) | D1 | |
| D3 | `app`: ajustes conectados y protecciones anteriores (1, 8, 13) | D1, D2, y que conexión reciba las reglas | Ver abajo |
| D4 | `kp-store`: mirar la bóveda sin crearla, y crearla solo si se pide, entera o nada (`14-archivo-boveda.md`) (4) | La parte de `AppAccess`, C2 | `AndroidVaultStore.open` que crea |
| D5 | Estado de arranque: función pura, con todos los casos (`15-estado-arranque.md`) (6) | D4 | |
| D6 | `app`: el arranque elige pantalla (6) | D3, D5, y respuesta del usuario | La decisión de `AppAccess.tell` |
| D7 | Las salidas: apartar una bóveda sin clave, dañada o de otra versión (`Unreadable` no: puede ser pasajero), y empezar una vacía con la clave que hay si falta la bóveda. Quita antes la fecha de la última copia | D2, D4, D5 | |
| D8 | `kp-store` partido: esquema, archivo, lectura, escritura, apartados (12, 14) | D4 | `AndroidVaultStore` (1049 líneas) |
| D9 | `kp-vault` partido (`36-partir-la-boveda-abierta.md`) (12, 14) | D7 | `VaultRepository` (481 líneas) |
| D10 | Servicios de `app`, uno por parte del contrato | D3, D6, D9, conexión | `App*` del prototipo |
| D11 | Autorrelleno sobre la bóveda de D9 | D9, D10 | `FillService` y `AutofillActivity` actuales |
| D12 | Un solo sitio que lo une todo (9) | todas | `AppServices`, `Keystore.of`, `Connection.get` |
| D13 | `kp-sealed-file`: el archivo sellado, compartido con conexión (`17-archivo-sellado.md`) | D1, D2, D3 | Las copias internas de `kp-settings` |
| D14 | Las revocaciones no se van con la bóveda: copia fuera de su carpeta, que entra en toda bóveda nueva (`31-revocaciones.md`). Antes de D7 | D4, D13 | |
| D15 | `kp-vault`, dueño de la bóveda abierta: se lee sin identidad, y Sync la recibe por `SyncPort` (5, 15) | D9, y a la vez que C9 | `Connection.vault()`, `OpenVault` y `VaultLoans` de conexión |

D4 y D5 no dependen de D1–D3: si conexión tarda, se adelantan. El fallo 7 toca `kp-keystore`, que está aprobado: es pregunta en `decisiones.md`.

**Qué borra D3, exactamente.** En `app`, leer y escribir las preferencias `settings` (`AppSettings`) y `key-backups` (`AppKeys`). En conexión,
con su arquitecto: `NetworkRulesStore` (`kp_network_settings_v1`), las preferencias de `HostingService` (`kryptopass-hosting`) y el
servidor guardado en `Connection`. Queda un solo lector, de una vez, de los `onlyVpn` y `lanWithVpn` de `settings` y de
`kp_network_settings_v1`, para que un teléfono que se actualiza no pierda la protección.

**Para D6, D9 y D10.** La clave que abre la bóveda es una de `Start.Ready.opens`, nunca «la primera» de la lista. Tras importar la buena detrás de otra, el
código de hoy usaría la equivocada para abrir y para cifrar lo nuevo (`AppAccess.kt:69` y `:160`, `VaultRepository.kt:200`).

**Para D10: recibir una clave** (con C14 de conexión). Un solo sitio de `app` lleva los tres pasos, en este orden: la bóveda (`NewVault.before`, solo si falta), guardar la clave, y encender Sync con quien la envió. La bóveda va antes que la clave, como en D6: si se corta, queda una bóveda vacía,
que se trata como un teléfono sin estrenar; al revés quedaría una clave sin bóveda. Sync va el último, porque crear la bóveda lo apaga con todos. Si falla solo Sync, la clave está guardada y se entra; se enciende en Dispositivos.

**Para D9 y D10: `SiteLogos`.** Hoy sale a Internet con `URL.openConnection()`, sin pase, y nadie lo usa. Quien lo conecte le da `Connection.internet()`, como a `KeyServer`; si no, se saltaría «Solo por VPN».

**Para `kp-openpgp`.** `OpenPgp.create` y `createLike` generan la clave antes de llamar a `keystore.protect`, que solo cuenta los bloqueos desde ahí: un bloqueo mientras se genera deja la clave nueva abierta. D6 lo tapa en `AppAccess.create`. Lo
limpio es contar desde antes de generar, y así queda cubierto también `AppKeys.create`, donde solo quedaría abierta esa clave, que no abre la bóveda.

**Para D8.** Los permisos se comprueban en dos sitios, `VaultInspection` y `ensureDatabaseFilesSafe`, y `VaultLayout` y `AndroidVaultStore` se usan entre sí: que quede uno solo de cada, y sin ciclo.

**Para D7.** Apartar una bóveda habiendo claves en el teléfono dejaría «Falta la bóveda», y la app diría que no está la que la persona acaba de apartar. Por eso la misma acción aparta y, si hay claves, empieza una vacía con
ellas; sin claves, queda `Empty`. Cortado entre las dos cosas, al volver sale «Falta la bóveda», que es verdad y tiene salida.

**Orden de D7: antes de D9 y C9.** Los botones de las pantallas nuevas la necesitan. En «Falta la clave» la bóveda está sana y casi seguro abierta: renombrarla sin más dejaría a Sync escribiendo en la apartada. Por eso, apartar es: conexión corta
las sesiones que la usan, suelta sus referencias y la cierra; `VaultRepository` suelta la suya; `SqliteVaultPlace` la aparta solo si está cerrada; y mientras dura nadie puede volver a abrirla. Después se empieza la vacía. Si algo
no la suelta, no se aparta y se dice. La parte de conexión la da su arquitecto en una pieza pequeña.
