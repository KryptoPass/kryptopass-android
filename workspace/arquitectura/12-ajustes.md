# 12. D1: ajustes con un solo dueño

**Módulo nuevo** `modules/kp-settings`, Kotlin sin Android (`kotlin-jvm`), paquete `org.kryptopass.settings`.

**Hace**: recordar lo que la persona eligió, decir qué hay que obedecer y no perderlo.
**No hace**: aplicar un ajuste, validar un servidor, saber de pantallas, redes, llaves ni autorrelleno, leer versiones anteriores (se le
pasa), ni recuerdos (D2). La huella y el autorrelleno no están aquí: los saben el keystore y Android.
**Nadie lo usa hasta D3**, que lo conecta y borra lo viejo (lista en `11-piezas-datos.md`). Hasta entonces D1 no está hecha.

## API

```kotlin
data class SettingsValues(val network: NetworkChoices, val privacy: PrivacyChoices, val looks: LooksChoices, val background: Boolean) {
    companion object { val Factory: SettingsValues; val Safest: SettingsValues }
}
/** @param server null is the one of the project. @param lanInterface null uses all. Neither is shown by toString. */
data class NetworkChoices(val vpnOnly: Boolean, val lanWithVpn: Boolean, val lanInterface: String?, val server: String?)
/** @param clearAfter seconds, from 1 to 86400; null never clears. Anything else throws when it is built. */
data class PrivacyChoices(val captures: Boolean, val clearAfter: Int?)
data class LooksChoices(val theme: Theme, val phoneAccent: Boolean, val siteLogos: Boolean)
enum class Theme { System, Light, Dark }

sealed interface SettingsState {
    /** What has to be obeyed now, in any state. The network needs more than this: it only starts with [Ready]. */
    val values: SettingsValues
    data object Loading : SettingsState                      // Safest
    data class Ready(override val values: SettingsValues) : SettingsState
    data class Unavailable(val why: Why) : SettingsState     // Safest
    enum class Why { Damaged, Newer, Unreadable }
}

interface SettingsStore {
    val state: StateFlow<SettingsState>
    suspend fun change(edit: (SettingsValues) -> SettingsValues): Change
}
/** For who tells the person what happened. */
interface SettingsRepair {
    suspend fun reload()
    /** Only the person decides it: sets a damaged file aside and starts with [SettingsValues.Safest]. In any state but
     * [Why.Damaged] it does nothing and answers [Change.NotSaved]. */
    suspend fun startOver(): Change
}
sealed interface Change { data class Saved(val values: SettingsValues) : Change; data object NotSaved : Change }

/** The protections of an earlier version, read only while there is no file. Null: there was none. */
fun interface EarlierSettings { suspend fun read(): SettingsValues? }

class FileSettings(file: File, scope: CoroutineScope, earlier: EarlierSettings) : SettingsStore, SettingsRepair
```

| | vpnOnly | lanWithVpn | interfaz, servidor | captures | clearAfter | theme, accent, logos | background |
| --- | --- | --- | --- | --- | --- | --- | --- |
| `Factory` | no | sí | null | no | 30 | System, no, no | sí |
| `Safest` | **sí** | **no** | null | no | 15 | System, no, no | no |

## Contrato (lo cumplen `FileSettings` y `FakeSettings`)

- `change`, `reload` y `startOver` van de uno en uno, en orden. `edit` recibe lo último guardado y es pura.
- `startOver` en `Ready` responde `NotSaved` y no toca nada: dos toques en el botón no borran unos ajustes buenos.
- `state` sale siempre de lo que está en el disco. Al volver `Saved`, está guardado y `state` ya lo dice. Con `NotSaved` no cambió nada.
- Mientras carga, `change` y `startOver` esperan. En `Unavailable` responde `NotSaved` y el archivo queda byte a byte como estaba.
- **Cancelar**: un cambio que espera su turno no se hace; uno que ya empezó a guardarse termina y sale en `state`.
- Si `edit` lanza, sale esa excepción y no cambia nada. Lo demás no lanza, salvo la cancelación: va en `Change` o en `state`.

## En el disco

Único dueño de `settings.pb`: `FileSettings`. Con Wire, dos mensajes:

- **Sobre**, que no cambiará nunca: `format`, `body` y `sum`, el SHA-256 de `format` (4 bytes, el mayor primero) y `body`. Se comprueba antes que nada. Protobuf solo no
  basta: un bit cambiado en `vpn_only` seguiría siendo un archivo válido.
- **Contenido**: un campo **`optional`** por ajuste. Se escriben todos siempre. `clear_after`: 0 es «nunca», para no confundirlo con «falta».

| El archivo | Qué pasa |
| --- | --- |
| **Ausente** al arrancar | Se pregunta a `earlier` y se guarda lo que diga, o `Factory`. Si `earlier` lanza, se guarda `Safest`. Guardado, `Ready`. Si no se pudo guardar, `Unavailable(Unreadable)`, y `reload` empieza otra vez |
| **Desaparece** sin haber llegado a `Ready`, después de verse un archivo | `Safest`, sin preguntar a `earlier`: había algo elegido y no se sabe qué |
| **Desaparece** con la app abierta | Se parte del último `Ready`, y se vuelve a escribir entero. Nunca de `Factory` |
| **Dañado**: vacío, no se descifra, la suma no cuadra, `format` 0, falta `vpn_only` o `lan_with_vpn`, o `clear_after` pasa de un día | `Unavailable(Damaged)`, sin tocarlo |
| **Más nuevo**: la suma cuadra y `format` es mayor que 1 | `Unavailable(Newer)`, sin tocarlo. `startOver` responde `NotSaved` |
| **No se puede leer**: error del disco | `Unavailable(Unreadable)`, sin tocarlo. Nunca cuenta como ausente. `startOver` responde `NotSaved` |
| Falta otro campo | Su valor de fábrica. Los desconocidos se conservan al reescribir (`unknownFields`) |

**Orden y cortes.** Un cambio es una sola escritura, en un archivo aparte que luego se renombra: ya lo hace DataStore. Cortado, queda el de
antes. `startOver` son dos: copiar a `settings.pb.damaged-N`, el primer número libre, y reemplazar. Cortado antes del reemplazo, el dañado sigue en su sitio y sigue
siendo dañado; **nunca se borra primero**, porque ausente significa `Factory`. Si la copia falla, `NotSaved`. Si falla el
reemplazo, se borra la copia de ese intento, pero solo tras comprobar que el original sigue ahí e igual: si no, es lo único que queda. La primera vez se lee `earlier` y se
escribe una vez; cortado, se vuelve a leer, porque nadie ha borrado lo anterior.

Por dentro: `DataStoreFactory.create` de `androidx.datastore:datastore-core:1.3.0`. Cuatro piezas: modelo, sobre, contenido (los dos
forman el `Serializer`) y `FileSettings`. `earlier` entra como migración. El manejador de daños vuelve a lanzar, salvo durante `startOver`.

Avisos del crítico, leídos en el código de DataStore 1.3.0:

- `data` puede dar un valor que no llegó al disco: se actualiza antes de renombrar. No se usa. Se lee con `updateData { it }`.
- El punto de partida de un cambio es el último `Ready` confirmado, con sus campos desconocidos, no lo que `updateData` entrega.
- `defaultValue` es una marca de «ausente», distinta de `Factory`. Si no, la primera vez no se escribe nada.
- «Más nuevo» no puede ser `CorruptionException` (llegaría al manejador) ni `IOException` (DataStore las envuelve en otra).
- El estado es un `MutableStateFlow` que solo se cambia dentro del mismo `Mutex` y del mismo tramo no cancelable que escribe.

## Lo que queda para D3

- `Services.Settings.choices` siempre tiene valor: mientras carga, el de `Safest`. La primera pantalla espera a que deje de ser `Loading`.
- **La conexión solo funciona con `Ready`.** En `Loading` y en `Unavailable` no arranca. `Safest` no basta para la red: sin saber qué eligió la
  persona, usaría todas las interfaces y el servidor del proyecto. El aviso tiene que decir que mientras tanto no se conecta con otros
  dispositivos, y que al empezar de nuevo esos dos vuelven a los de fábrica.
- `app` implementa `ConnectionChoices` (`24-ajustes-dados.md`) leyendo `state.value` en cada consulta, y pasa los tests de contrato que deja C2. Depende
  de que, al volver `Saved`, `state` ya lo diga: esa línea del contrato no se cambia sin avisar a conexión.
- Su `change` no devuelve nada. D3 lo recoge: con `NotSaved` el interruptor vuelve a su sitio y se dice. Después llama a `reload`: si el
  archivo se dañó con la app abierta, `state` no lo sabe hasta que se relee. Por dónde se dice está en `decisiones.md`.

## Se acepta con

Los tests del contrato, los mismos sobre la real (archivo temporal) y la falsa (en `testFixtures`), que sabe ponerse en cada estado y fallar al
guardar. Y sobre la real:

- Primera vez con y sin `earlier`; con uno que lanza: `Ready(Safest)` guardado; sin poder escribir: `Unreadable`, y `reload` lo arregla. `earlier` no se lee si ya hay archivo. Cerrar y reabrir.
- Archivo vacío, cortado, de bytes fijos sin sentido, con cada byte cambiado de uno en uno, sin `vpn_only`, con `format` 0 y 2, y que no se
  puede leer: su estado, `Safest`, y el archivo igual.
- Guardar «nunca» y reabrir: sigue «nunca». `clearAfter` 0, -1 y 86401 lanzan desde `edit` y el archivo queda igual. Un archivo con la suma bien y
  `clear_after` de 86401: `Damaged`.
- `startOver`: copia igual al original y `Ready(Safest)`, también tras reabrir. Copia imposible: archivo intacto. En `Ready`, `Newer` y `Unreadable`: nada.
  Dos daños dejan dos copias.
- Falla el renombrado: `NotSaved`, `state` igual, `reload` da el valor viejo, y repetir el mismo cambio cuando ya se puede lo guarda de verdad.
- Archivo borrado en marcha: el siguiente cambio conserva «Solo por VPN». Un corte a mitad (queda el archivo aparte a medias): vale el de antes.
- Campo desconocido: se conserva. `reload` tras arreglar el archivo. 100 `change` a la vez: están todos. Cancelar en espera y a mitad.
- Un archivo de ejemplo de la versión 1 en los recursos de test, que toda versión futura tendrá que leer.

Dependencias nuevas: `datastore-core` 1.3.0, `kotlinx-coroutines-core` y `-test` con la versión que ya hay.
