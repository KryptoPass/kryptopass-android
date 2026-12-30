# 10. Mapa de los datos

Dueño: arquitecto de datos. Lo de conexión lo decide su arquitecto en `20-conexion.md`; aquí se apunta para que el mapa esté entero.

## Decisión: un almacén por dueño, no una `app.db` para todo

| Opción | A favor | En contra | |
| --- | --- | --- | --- |
| Una `app.db` con Room (idea de partida) | Un solo archivo y versiones comprobadas al compilar | Una clase tendría que conocer las tablas de todos: dos dueños en un archivo (contra S). Si se daña la parte de dispositivos, caen los ajustes. Al detectar daño, el comportamiento de fábrica de `SupportSQLiteOpenHelper.Callback.onCorruption` es **borrar el archivo**: «Solo por VPN» se apagaría sola | No |
| **DataStore con esquema propio**, para ajustes | Es lo que Android recomienda para datos pequeños que se leen y se escriben enteros. Escritura atómica, corrutinas, y ante un daño avisa y no toca nada si no se le dice | No sirve para listas grandes ni cambios parciales | **Ajustes y recuerdos** |
| Preferences DataStore | Lo mismo, sin esquema | Claves sueltas: ni tipos ni versión | No |
| SharedPreferences | Ya está | Android desaconseja usarlo en código nuevo; un archivo roto se lee como vacío y `apply()` no dice si falló | No |
| SQLite | Relaciones y cambios parciales | | La bóveda. Para dispositivos lo decide conexión |

Fuentes: guía de DataStore y de la capa de datos de developer.android.com, y referencia de `SupportSQLiteOpenHelper.Callback`.
Formato de los ajustes: Protocol Buffers con Wire, que el proyecto ya usa (`kp-protocol`).

Quien use Room o SQLite tiene que poner su propio manejador de daños: nunca el de fábrica.

## Dónde vive cada cosa

Todo en `no_backup/`, fuera de las copias de Android, menos lo que diga `cache/`. **Sens.**: 1 da igual, 2 dice cosas de la persona, 3 secreto.

| Dato | Dueño | Sitio | Versión | Sens. | Si falta | Si está dañado |
| --- | --- | --- | --- | --- | --- | --- |
| Ajustes elegidos (red, capturas, portapapeles, aspecto, segundo plano) | `kp-settings`, `SettingsStore` | `settings/settings.pb` | campo `format` | 2 | De fábrica, más las protecciones que hubiera antes | Se obedece lo **más seguro**, se dice, y no se toca hasta que la persona decida |
| Recuerdos (última copia de la bóveda y de cada clave, gestos ya usados) | `kp-settings`, `RemindersStore` | `settings/reminders.pb` | campo `format` | 2 | «Ninguna» | Se aparta, y vuelve a «ninguna» |
| Abrir con la huella | `kp-keystore` | su carpeta | la suya | | Apagada | Contraseña |
| App de autorrelleno elegida | Android | No se guarda: se pregunta | | | | |
| Claves privadas | `kp-keystore` (aprobado) | `keystore/key-*` | cabecera del archivo | 3, cerradas | Ver arranque | `KeyList.Damaged`: no se borra ni se tapa |
| Claves públicas de otros | `kp-openpgp` | `public-keys/` | por revisar | 2 | Lista vacía | Por revisar |
| Bóveda | `kp-store`, abierta por `kp-vault` y nunca por la conexión | `kryptopass-vault-v1/vault.db` | `application_id` y `user_version` | 2 lo que se ve, 3 cerrado | Ver arranque | Se niega a abrir y no se toca |
| Copia a medio restaurar | `kp-store` | `kryptopass-backup-staging/` | no | 3, cerrada | Nada | Se borra al empezar: el original es el archivo de la persona |
| Iconos de sitios | `kp-vault` | `favicons/` | no | 2: dicen qué webs usa | Se bajan otra vez | Se borra. También al apagar el ajuste |
| Archivo para compartir | `app` | `cache/shared` | no | 1 | | Se vacía en cada uso |
| Identidad del dispositivo y confianza; rutas, «desconectado» y salas; Sync con cada dispositivo; libro de dispositivos (nombres, última vez, claves anunciadas) | **Conexión** | `20-conexion.md` | una por archivo | 2 y 3 | conexión | conexión |

Un archivo de una versión más nueva que la app: no se lee, no se escribe y se dice. Nunca cuenta como ausente ni como dañado.

Reglas que salen de aquí:

1. `kp-connection` y `kp-transport` no guardan ni leen ajustes. Conexión define `ConnectionChoices` y la implementa `app`: `current()` mira
   `SettingsStore.state.value` en ese momento, sin copias ni flujos derivados que puedan ir por detrás. Sin `Ready` es null, y sin saber qué
   eligió la persona no se conecta. Un cambio se guarda primero y se aplica después.
2. Un valor que decide otro (huella, autorrelleno) no se copia a los ajustes.
3. Lo que no se reconoce no se borra ni se sobrescribe.
4. **Bóveda e identidad.** La bóveda se abre y se lee sin identidad ni dispositivos. Escribir necesita al autor que firma: `kp-vault` define
   una interfaz pequeña y la implementa conexión. La identidad se crea antes de la primera escritura, no al vincular.
5. Sync recibe la bóveda por una interfaz pequeña que define conexión. El historial pide el nombre de un dispositivo por otra de `kp-vault`.

## Versiones

- Más vieja: la actualiza su dueño, con un paso por versión y un archivo de ejemplo de cada una en los tests.
- Un ajuste nuevo es opcional en el esquema, y su valor de fábrica lo pone el código.

**Lo que pasó con «Solo por VPN».** El dato estaba en `kp_network_settings_v1` y la app nueva lo leía de `settings`. Como ahí no
había nada, usó «apagado» y al arrancar lo escribió encima del bueno. Por eso ahora hay un dueño, y la primera vez se miran los dos sitios
anteriores: si en alguno estaba encendida, sigue encendida; si uno no se puede leer, también. Un archivo de SharedPreferences que existe y
sale vacío cuenta como ilegible. Si el prototipo ya la había apagado en los dos, no hay forma de saberlo.

## Arranque

Se decide con tres cosas leídas sin escribir nada: claves, bóveda y restos de una versión anterior. Los ajustes también se esperan, pero solo dan
un aviso. La tabla completa está en `15-estado-arranque.md`; esta es el resumen.

| Claves | Bóveda | Estado |
| --- | --- | --- |
| Ninguna | No hay, o está vacía | **Vacío**. Si hay restos anteriores, se dice antes de crear |
| Ninguna | Con contenido | **Bóveda sin su clave**. Se sabe cuáles la abren: están en `version_recipients` y `deletion_recipients` |
| Hay | Correcta, y alguna la abre | **Listo** |
| Hay | Con contenido, y ninguna la abre | **Bóveda sin su clave** |
| Hay | No hay | **Clave sin bóveda**. Al crear va primero la bóveda, así que esto no es un corte normal |
| Dañadas | Cualquiera | **Claves dañadas** |
| Cualquiera menos dañadas | Dañada o más nueva | **Bóveda ilegible** |

Crear una bóveda solo es posible desde Vacío. Desde los demás, lo que hay se aparta antes con permiso de la persona. Una bóveda nueva se
prepara en otro archivo y se renombra al final: un corte a medio crear no deja una que parezca dañada.
