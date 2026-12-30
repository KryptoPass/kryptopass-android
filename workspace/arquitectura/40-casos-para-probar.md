# Casos para probar

Para la etapa de pruebas, que todavía no toca. Una línea por caso: pieza, situación y qué debe pasar.

| Pieza | Situación | Qué debe pasar |
| --- | --- | --- |
| D1, D2 | Teléfono sin espacio, o proceso muerto a mitad de guardar | Queda lo de antes o lo nuevo, entero; nunca un archivo dañado |
| C2 | Los ajustes dejan de poder leerse con una sesión abierta, y luego vuelven | La sesión se corta; al volver, se reanuda sola |
| C2 | Se cambia el servidor, o se queda sin ninguno, con un código en pantalla | El teléfono sale de la sala vieja en unos segundos; el código sigue para la red local |
| C2 | Un equipo vinculado llama justo tras perderse los ajustes, con el teléfono libre y no ocupado con otra llamada | No se le acepta |
| C2 | Se guarda una sala nueva mientras se quitan las del servidor viejo | La nueva se queda |
| C2 | Android recrea solo el servicio antes de que se lean los ajustes | Aviso visible enseguida, y no entra nadie hasta saberlos |
| D3 | Actualizar desde la versión anterior con «Solo por VPN» encendido y el segundo plano apagado | Los dos siguen igual, también al reabrir |
| D3 | «No borrar nunca» o «permitir capturas» tocado y sin poder guardarse | Se sigue borrando y sin capturas; el interruptor vuelve a su sitio |
| D3 | La copia de la bóveda se guarda y su fecha no | Responde «hecho» |
| D3 | Un gesto de la lista mientras se guarda | El contador nunca enseña +2 |
| D4 | `forgetVault` responde que no, al crear la bóveda | No se crea ni la bóveda ni la clave |
| D4 | Corte entre crear la bóveda y guardar la clave | Queda una bóveda vacía sin clave, y se puede seguir desde ahí |
| D4 | Corte de luz justo después de crear la primera bóveda, en un teléfono de verdad | La bóveda sigue ahí, con su carpeta |
| D4 | Un diario junto a un archivo que no lleva nuestra marca | «Dañada», y ninguno de los dos archivos cambia |
| D4 | Se mira la bóveda justo cuando se está cerrando | Dice lo que hay en el disco, no «no se puede leer» |
| D4 | Con la bóveda abierta, se añade otra clave que no la abre | Se guarda, y la bóveda sigue abriéndose con la primera |
| D4 | Se abre la bóveda cuando el archivo no se puede leer | Falla como error del disco, no como bóveda inválida |
| D4 | Se abre la bóveda desde el hilo principal | Se niega sin tocar el disco |
| C6 | El archivo de fichas está dañado al arrancar | Se aparta, los nombres empiezan de nuevo y los dispositivos siguen vinculados |
| C6 | Actualizar desde la versión anterior con un dispositivo renombrado a mano | Conserva ese nombre |
| C6 | Android recrea el servicio y la app se abre antes de leer la confianza | El servicio no se para ni parpadea |
| C6 | Se olvida un dispositivo que escribió en la bóveda | El historial sigue diciendo su nombre |
| D4 | La app muere a mitad de un cambio que toca casi toda una bóveda cercana a 256 MiB: el diario pasa de ese tamaño | SQLite la recupera; no sale «Dañada» |
| D13 | Los ejemplos `settings-v1.pb` y `reminders-v1.pb`, leídos después de sacar el módulo | Se leen igual que antes |
| D13 | Los tests de `kp-settings` que usaban el sobre, el turno y el apartado internos | Hay que apuntarlos al módulo nuevo: hasta entonces no compilan |
| D13 | Un archivo ausente con datos de una versión anterior, y luego dañado | Lo anterior solo cuenta si no hay archivo |
| C6 | Se desvincula un dispositivo con el archivo de fichas de una versión más nueva | Deja de ser de confianza igual, y no puede entrar |
| C3 | Se enciende, se apaga o cambia de VPN con una sesión abierta, también recién abierta la app | La sesión se corta y vuelve por lo que las reglas permitan |
| C3 | La app recién abierta, sin tocar nada | El veredicto llega solo, y Ajustes enseña las interfaces Wi-Fi y Ethernet, que cambian al cambiar la red |
| C3 | VPN que deja la red local fuera de sus rutas, en Android 11 y en uno reciente | La red local sigue funcionando por la VPN |
| C3 | Android no deja registrar las escuchas | Se reintenta, no queda ninguna a medias y cada permiso sigue mirando |
| D13 | Sin archivo, con un nombre de una versión anterior: se quita y se reabre | Sigue quitado |
| D13 | Un archivo de un formato anterior conocido, tras subir el formato | Se lee entero, no sale dañado |
| D13 | Archivo más nuevo, disco lleno, y se va a crear una bóveda | No se crea, y el archivo vuelve a su sitio |
| C4 | VPN que excluye la red local con rutas de exclusión (Android 13 o posterior), sin permitir saltársela | La red local conecta |
| C8, C9 | Se olvida un dispositivo que sincronizaba, falla borrar su marca, y se vuelve a vincular | Sync empieza apagado |
| D4 | Contraseña equivocada al traer la primera clave, y luego la buena | Se crea una sola bóveda, y se abre |
| D4 | Tests viejos de `kp-store` y `kp-connection` que abrían con `AndroidVaultStore.open` | Hay que pasarlos a `SqliteVaultPlace`: hasta entonces no compilan |
| D4 | Hay clave, falta la bóveda y un equipo vinculado con Sync se conecta | La sesión se mantiene, sin Sync; con la bóveda de vuelta, sincroniza en la siguiente |
| D7 | Se aparta la bóveda mientras un equipo está sincronizando | Nada se escribe en la apartada, y la nueva se usa sin reiniciar |
| C7 | El proceso muere en cada paso de crear la identidad | Al volver, o hay una identidad entera o se crea otra; nunca «dañada» |
| C7 | Actualizar un teléfono que ya tenía identidad | Es la misma, y los vinculados siguen reconociéndolo |
| C7 | El almacén de llaves de Android falla un momento | Se dice que se puede repetir, y no se borra ni se crea nada |
| D13 | Tests de `kp-settings` que ya no compilan: `Disk`, `RemindersDisk`, `FileSettingsTest`, `FileRemindersTest`, `FileRemindersContractTest` | Pasarlos a `kp-sealed-file`, sin perder ningún caso |
| S9 | Vincular o reconectar con un equipo que sincroniza teniendo clave pero sin bóveda creada | La sesión sigue con Sync en pausa, sin SyncHello; en la siguiente sesión, con bóveda, sincroniza |
| D3 | Cambiar dos interruptores distintos muy seguidos, con el disco lento | Ninguno vuelve atrás ni un momento; igual con dos gestos seguidos |
| C17 | Una sesión pide la bóveda justo antes de quitarse la marca, y se apunta en pausa justo después | Se renueva sola y vuelve a sincronizar |
| C7 | Android responde con un error al preguntar por la llave, con el registro en su sitio | `Unavailable`, nunca `Damaged` |
| D4 | `TestVault.kt` de `kp-vault` y `TestPhone.kt` de `kp-connection` abren con `AndroidVaultStore.open` | Pasarlos a `SqliteVaultPlace` |
| D5 | Las nueve filas de la tabla, y todas las combinaciones | `Empty` nunca sale habiendo claves, objetos o algo que no se puede leer |
| D6 | Crear la primera bóveda | De la bienvenida a abierta, sin verse «Falta la bóveda» |
| D6 | Con otra clave delante, se importa la que abre la bóveda | Se abre con la buena, y lo nuevo se cifra con ella |
| D6 | Clave que no abre la bóveda, elegida o recibida | Se rechaza antes de pedir su contraseña, y no queda guardada |
| D6 | Se bloquea el teléfono mientras se mira | Se cierra al momento |
| D7 | «Empezar otra» con la bóveda abierta por Sync | La apartada no cambia más, y Sync usa la nueva |
| D7 | Corte entre apartar y crear | Sale «Falta la bóveda», con su botón |
| D7 | Dos toques seguidos en «Empezar otra» | Se aparta una sola |
| D7 | Bóveda nueva, con un dispositivo al que se le había retirado el permiso | Sigue sin permiso |
| C4 | Conectar y escuchar por la red local con y sin VPN, con una VPN que excluye la red local por rutas, y en Android 17 sin el permiso | Se conecta por donde dice la regla; sin permiso o sin red que sirva no se abre ningún socket, y la pantalla dice que falta el permiso |
| C4 | El Wi-Fi cambia bajo la VPN con una sesión o un código abiertos | El pase caduca y se corta |
| D3 | Solo queda `kp_network_settings_v2` o `kp_network_privacy_v1`, con o sin `kryptopass-hosting` | «Solo por VPN» encendido |
| D13 | Un `settings.pb` y un `reminders.pb` de verdad, de antes del módulo, comparados byte a byte al reescribirse | Iguales |
| D6 | La pantalla se apaga mientras se crea la clave, o mientras llega la de otro dispositivo | No queda ninguna clave abierta ni esperando |
| D3 | Ajustes dañados: «Restablecer ajustes» | El aviso desaparece, y el teléfono vuelve a conectarse según los ajustes seguros |
| D3 | Recuerdos que no se pueden leer | «No se sabe cuándo fue la última», no «ninguna» |
| D6 | La primera clave del teléfono no abre la bóveda y la segunda sí; teléfono sin bloqueo de pantalla | Confirmar pide la contraseña de la segunda, «Enviar clave» manda la segunda, y la segunda no se puede eliminar ni revocar, tampoco si la bóveda no se puede leer un momento |
| D6 | Se bloquea el teléfono justo cuando cambia la clave de la bóveda | No queda ninguna sesión ni contenido en memoria |
| D7 | Apartar mientras una lectura de la bóveda está empezando | O termina antes de apartar, o no llega a abrirla; nunca se abre la apartada |
| C17 | Empezar otra bóveda con Sync encendido en dos equipos, y uno con el permiso retirado | Sync apagado con los dos; al encender el otro, el retirado sigue sin poder escribir |
| D14 | Retirar un permiso con el disco lleno, justo al escribir la copia | Se dice que no se hizo, y no queda en la bóveda |
| D14 | Teléfono con revocaciones de antes de esta pieza; se abre la bóveda y se aparta | La nueva las tiene |
| D14 | Copia dañada, con la bóveda bien | Se rehace al abrir, y la dañada queda aparte |
| D7 | Bóveda y claves desaparecidas, con marcas de Sync viejas, y se crea la primera | Nace con Sync apagado con todos |
| D14 | Copia dañada o borrada y bóveda ilegible, y se intenta empezar otra dos veces | Se niega las dos, con el motivo, y no cambia nada en el disco |
| D14 | Retirar un permiso con una clave RSA de 4096, cuya firma pasa de 255 bytes | Se retira, y la copia se vuelve a leer igual |
| D7 | Apartar una bóveda dañada sin claves en el teléfono y sin copia de revocaciones | Se niega con el motivo; no se toma por un teléfono que nunca retiró ningún permiso |
| D7 | Entra la clave que abre la bóveda mientras se está apartando | No se aparta: se abre |
| C4 | Encender «Solo por VPN» sin VPN, con un código de vincular en pantalla | La espera en el servidor se corta y no sale nada más |
| D6 | `TestVault.kt` de `kp-vault` no compila: `VaultRepository` pide `vaultKey` | Dárselo, sin perder ningún caso |
| C17 | Soltar la bóveda con una sesión sincronizando, y con una sin bóveda abierta | La sesión se corta y vuelve; ninguna queda en pausa; Sync apagado con todos antes de que empiece el trabajo |
| C17 | Un préstamo que no vuelve en 8 s; dos llamadas a la vez; cancelar esperando o durante el trabajo | Nulo o cancelado, el almacén no se cierra con alguien dentro, y la bóveda se puede volver a usar |
| C17 | Encender Sync, o llegar una clave, con la bóveda soltada | Se niega; la marca no aparece |
| C17 | Certificar o retirar cuando la persona contesta con la bóveda soltada | Se responde que no se hizo y no se escribe |
| C8 | El proceso muere mientras se guarda un vínculo nuevo, o en cada paso de olvidar | La lista se sigue leyendo; el olvidado no entra, y al volver se termina |
| C8 | Desvincular con la app del otro lado abierta, y volver a vincularlo | El otro también lo olvida; Sync empieza apagado |
| C10 | Desconectar a mano, matar la app y volver a abrirla; después, conectar desde el otro equipo | No se le busca ni entra, y el otro deja de buscar. Conectar aquí lo arregla |
| C10 | Desconectar en el otro equipo y conectar después desde ese mismo equipo | Entra, y desde ahí se le vuelve a buscar |
| C10 | Actualizar un teléfono con rutas guardadas | Se reconecta sin volver a buscar en la red |
| C6 | Nombres con controles, caracteres de dirección, U+061C, U+00AD, U+2028 o más de 64 bytes | Se ven limpios y cortados en un carácter entero; vacío es sin nombre |
| C6 | Sin archivo de fichas y con nombres puestos a mano en la versión de Git; uno inválido entre ellos | Salen los buenos; no se escribe hasta el primer cambio |
| C6 | Archivo dañado, de una versión posterior o que no se puede escribir | Apartado y vacío; o intacto, renombrar dice que no se pudo y la conexión sigue |
| C6 | Desvincular con la confianza, Sync o la ruta fallando | Se intentan todos los pasos, se dice que falló, el nombre queda |
| C6 | Antes de leer la lista, sin identidad, e identidad ilegible | El servicio se deja como está, se para y se para |
| C6 | `DeviceNotesTest`, `Profiles.kt`, `ReconnectTrustRequirementTest`, `TestPhone.kt` y `TwoPhonesTest` de `kp-connection` no compilan | Pasar los casos de limpieza a `DeviceName`; `Connection` pide `cards` y `phoneName`; `devices` es `Linked` |
| D14 | `FakeVaultPlace`, en las testFixtures de `kp-store`, no compila con la interfaz nueva | Ponerle `create(afterAnother)` y, con D7, `setAside` |
| D14 | Primer arranque tras actualizar, sin abrir la bóveda y también sin ninguna clave | La copia ya está hecha |
| D14 | Crear sin copia, habiendo tenido otra bóveda | `WouldForget`, y el disco igual que antes |
| C8 | Olvidar con un paso que falla, con la sesión atascada más de 8 s, o cortado tras `leave` | Queda como saliendo; `finish` lo termina; no se puede volver a vincular hasta entonces |
| C8 | Dos olvidos a la vez; quien llama cancela la espera | De uno en uno y en orden; lo empezado termina |
| C8 | El otro nos olvida con la sesión abierta | No se le manda `UNPAIRED` de vuelta; se limpia todo |
| D7 | Apartar con claves en el teléfono | De la página del fallo al candado, sin verse «Falta la bóveda» entre medias |
| D7 | Apartar en «Falta la clave», dañada y de otra versión, con y sin claves | Con claves, una vacía; sin ellas, la bienvenida. La apartada está entera |
| D7 | Tabla de revocaciones ilegible y sin copia sana | `WouldForget`, y el disco igual que antes |
| D7 | `letGo` con un trabajo en curso que tarda más de 8 s | `false`, y no se aparta nada |
| D7 | Falla el asegurado del disco justo después de renombrar | Se crea la vacía, y responde que está hecho |
| D7 | Empezar otra bóveda con la clave ya abierta | Queda abierta y con su lista vacía, no cargando sin fin |
| D8 | `VaultFolder.kt` de los tests de `kp-store` declara una clase con el nombre de la nueva; `AndroidVaultStoreTest` y `DesktopBackupRoundTripTest` abren con `AndroidVaultStore.open` | Renombrar la de los tests y abrir con `SqliteVaultPlace`, sin perder ningún caso |
| C6 | `DeviceNotesTest` y los `androidTest` de `kp-connection` que ya no compilan | Se rehacen contra `DeviceName` y `DeviceCards` |
| C8 | `Profiles.kt`, `ReconnectTrustRequirementTest` y `TestPhone.kt` usan el `TrustStore` viejo | Pasarlos a `TrustStore(file)` de `kp-peers` |
| C8 | Lista con `-journal` de una escritura cortada; archivo de 0 bytes o de versión 0 sin tablas; `-wal` suelto con y sin base de datos | Se deshace; cuenta como ausente; dañada o se borra |
| C8 | Lista de hoy (versión 1) y primer olvido | Se lee tal cual; pasa a versión 2 en esa transacción |
| C8 | El otro nos olvida y vuelve a vincularse enseguida | El olvido va antes; el vínculo nuevo queda |

## Arreglos del 2026-12-29 por la tarde, sin ejecutar

- Desconectar el PC en el teléfono, cerrar la app del todo y abrirla: no se conecta, ni con el PC llamando. Al pulsar «Conectar» aquí, sí.
- Desconectar desde el PC y volver a conectar desde el PC: el teléfono lo admite.
- Dos anuncios del mismo dispositivo en la red, uno falso: falla el falso y conecta con el bueno, o por Internet.
- Olvidar un dispositivo y vincularlo otra vez sin cerrar la app: se reconecta solo después, y Sync empieza apagado.
- El otro equipo se desvincula mientras aquí se enciende Sync: al vincularlo otra vez, Sync está apagado.
- Cortar la app a mitad de olvidar: al vincularlo otra vez no conserva el permiso de contraseñas recordadas.

## Carpetas (2026-12-29), sin ejecutar

- Crear una carpeta en el teléfono, dentro de otra y en el nivel principal: aparece igual en Desktop.
- Renombrar y mover una que creó Desktop: conserva su icono, su color y a quién más se lee.
- Mover una carpeta dentro de una de sus subcarpetas: se niega. A la vez en dos equipos, cada una dentro de la otra: las dos se ven, y en el mismo sitio en ambos.
- Borrar una con elementos, algunos en la papelera, y subcarpetas: todo pasa a la que la contenía. Con elementos de versiones separadas: quedan sin carpeta hasta elegir.
- Cerrar la app a mitad de borrar una grande y repetir: no falta nada.

## Generador (2026-12-29), sin ejecutar en el teléfono

- Contraseña sin sitio: 20 caracteres, «Muy fuerte». Frase: 6 palabras en el idioma del teléfono. PIN: 6 cifras y sin medidor.
- Elegir otro idioma, usar o copiar, cerrar la app y volver: sigue elegido. Elegirlo y salir sin usar: no.
- Cuenta de `airfrance.com`: como máximo 12 y lo avisa; con «Seguir las reglas» apagado, vuelve a 20 y el interruptor sigue ahí.
- Frase para `163.com`: baja a las palabras que caben y lo avisa.
- «No usar» con todas las cifras y las cifras encendidas, y con todas las letras y lo demás apagado: genera o dice qué cambiar.
