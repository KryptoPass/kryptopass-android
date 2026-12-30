# 16. D3: los ajustes, conectados

**Hace**: `app` guarda y obedece los ajustes y los recuerdos por `kp-settings`; conserva las protecciones de antes; la conexión recibe lo suyo.
**No hace**: crear ni apartar bóvedas (`forgetVault` se llama desde D4 y D7), decidir la primera pantalla por claves o bóveda (D6), elegir qué clave es la de la bóveda (D6, D9), ni textos nuevos.
**Va junta con C2**: ninguna está hecha sin la otra. Depende de D1 y D2 revisadas. No depende de D4.

## La regla

**Las pantallas ven lo que se está eligiendo. Todo lo demás obedece lo que está en el disco**, `SettingsStore.state.value`. `Choices` de `:screens` solo lo leen las pantallas: capturas, portapapeles, red y segundo
plano dejan de leerlo. Así ningún cambio que luego no se pudo guardar llega a aflojar nada. `SiteLogos`, que sale a Internet y aún no lo conecta nadie, leerá `state.value.values.looks.siteLogos`.

## Piezas en `app`, paquete `org.kryptopass.android.services`

| Archivo | Una responsabilidad |
| --- | --- |
| `Earlier.kt` | Las protecciones de una versión anterior. Una función pura y un lector de Android |
| `ShownChoices.kt` | Lo que ven las pantallas, y llevar sus cambios a su dueño |
| `AppChoices.kt` | Lo que recibe la conexión (reemplaza la de C2) |
| `FingerSwitch.kt`, `AutofillSwitch.kt` | La huella (la sabe el keystore) y el autorrelleno (lo sabe Android). Se mueve lo que ya hay en `AppSettings`; dejan de guardarse |
| `VaultCopies.kt` | Guardar y restaurar una copia. Se mueve; al guardar, escribe primero el archivo y después `vaultSaved`. Si solo falla la fecha, responde «hecho»: la copia está bien |
| `AppReminders.kt` | Tres interfaces pequeñas sobre `RemindersStore`: fechas de claves, fecha de la bóveda y gestos. Cada servicio recibe solo la suya |
| `HostingTurn.kt` | Cuándo arrancar o parar el servicio. Función pura |
| `AppSettings.kt` | Solo cumple `Settings` de `:screens` pasando cada llamada a las de arriba. Sin preferencias |

`AppAccess` y `AutofillActivity` reciben `FingerSwitch`, no `AppSettings`. `AppTools` y `AppVault` reciben `clearAfter: () -> Int?`. `AppKeys` recibe las fechas de claves, y vuelve a contar su lista cuando
cambian. `AppServices` crea una sola vez `FileSettings` (`filesDir/settings/settings.pb`) y `FileReminders` (`filesDir/settings/reminders.pb`), antes que la conexión, y crea la carpeta si falta.

## Lo que ven las pantallas

```kotlin
/** What the phone says by itself. */
internal data class PhoneSwitches(val finger: Boolean, val autofill: Boolean)
internal fun shown(values: SettingsValues, reminders: Reminders, phone: PhoneSwitches): Choices
/** [this] with what [after] changed of [before]. A server that is not one leaves the one that there was. */
internal fun SettingsValues.with(before: Choices, after: Choices, origin: (String) -> String?): SettingsValues
internal fun Gestures.with(before: Choices, after: Choices): Gestures
```

- `shown`: servidor null se enseña como `SignallingServer.DEFAULT`; al revés, `DEFAULT` se guarda como null. `RemindersState` que no es `Known`: `Reminders()`.
- `change` de `:screens` es inmediata y **tiene que seguir siéndolo**: la hoja del servidor mira `choices.value` justo después de llamar, y si no ve el cambio dice «Esa dirección no sirve».
  Por eso `ShownChoices` guarda la lista de cambios en marcha y enseña `shown(lo guardado)` con ellos aplicados encima, en orden. Todo en el hilo principal.
- Un cambio con dirección inválida no entra en la lista: la hoja lo nota, como hoy.
- Cada cambio va a su dueño, según lo que toca: `SettingsStore.change`, los gestos, o ninguno. Dentro de `change { }` se vuelve a aplicar `edit` sobre **lo último guardado** y se pasan solo los campos que cambió;
  nunca se guarda la foto de la pantalla, que pisaría otro cambio. Los de un mismo interruptor se guardan en el orden de los toques.
- Los cambios corren en el ámbito de la app, nunca en el de la pantalla: tocar un interruptor y salir no cancela nada.
- **De uno en uno.** El siguiente no empieza hasta que el anterior salió de la lista. Mientras hay alguno, lo guardado que se enseña no se mueve aunque `state` avise; al terminar uno, en un mismo paso, sale de la lista y
  se toma lo guardado de ese momento. Si no, un gesto recién guardado se contaría dos veces.
- Con `Saved` se ve igual. Con `NotSaved` el interruptor vuelve solo a su sitio y después se llama a `reload`. Se registra `Setting not saved why=…`, sin valores.
- `finger`, `autofill` y `saved` que diga `edit` se ignoran, como hoy.

**Primera pantalla.** `MainActivity` no dibuja `KryptoPassScreens` mientras `state` es `Loading`: son unos milisegundos, y evita enseñar el aspecto equivocado. La ventana nace con las capturas prohibidas y sigue a
`state.value.values.captures`. `AutofillActivity` y `ApprovalActivity` no esperan: solo usan el aspecto.

## La conexión

```kotlin
internal class AppChoices(private val settings: StateFlow<SettingsState>, private val debug: Boolean) : ConnectionChoices
```

`current()` lee `settings.value` en cada llamada: null si no es `Ready`. Servidor null es `SignallingServer.DEFAULT`; el guardado pasa por `SignallingServer.origin`, y si está en blanco o no vale, null, nunca el de
KryptoPass. `changes` es un aviso por cada valor. Sin `stateIn` ni copias.

**El servicio.** `hostingTurn(state: SettingsState, linked: Boolean?, front: Boolean): Boolean?`, null es no tocarlo. `linked` null: aún no se sabe. La primera que se cumpla:

| Ajustes | Ventana | |
| --- | --- | --- |
| `Unavailable` | da igual | parar |
| `Loading` | da igual | no tocar |
| `Ready` | no | no tocar |
| `Ready`, `linked` null | sí | no tocar |
| `Ready` | sí | arrancar si hay segundo plano y alguien vinculado; si no, parar |

Hasta C6, `Connection` no sabe decir «aún no se sabe» y `app` pasa `devices.isNotEmpty()`: un servicio que Android acababa de recrear puede parar y volver a arrancar al abrir la app, como hoy.

El permiso de notificaciones se pide como hoy, y después se vuelve a mirar la tabla entera, no solo la ventana: mientras se preguntaba pudo cambiar todo.

## Lo de antes

`earlierValues(app: Map<String, *>?, network: Map<String, *>?, hosting: Map<String, *>?, older: Boolean): SettingsValues?`, pura. Cada mapa es un archivo de preferencias; null es que el archivo no existe. El lector mira si existe en `shared_prefs` (el `.xml` **o** su
`.xml.bak`, que es lo que queda tras un corte) antes de pedirlo, porque Android entrega vacío tanto lo ausente como lo roto. Solo lee; no escribe ni borra.

| Archivo | Campos |
| --- | --- |
| `settings` | `onlyVpn`, `lanWithVpn` (obligatorios); `server`, `network`, `background` |
| `kp_network_settings_v1` | `vpn_only`, `lan_with_vpn` (obligatorios). `relay_only` no se lee: era de depuración |
| `kryptopass-hosting` | `keep_alive`, solo si no existe `settings` |

- Ninguno existe: null, y queda `Factory`. `settings` o `kp_network_settings_v1` existe y falta uno obligatorio, o no es del tipo que toca, o está vacío: lanza, y D1 guarda `Safest`.
- Con `settings` y `kp_network_settings_v1`: `vpnOnly` si lo dice **alguno**; `lanWithVpn` solo si lo dicen **los dos**. Gana lo más estricto.
- `server`, `network` y `background` también dicen con quién y por dónde se conecta el teléfono: sin ellos, quien puso su servidor pasaría al de KryptoPass sin saberlo. Faltan: el de fábrica. Un servidor que no vale se
  guarda como está: la conexión lo recibe null y la pantalla lo enseña. `SignallingServer.DEFAULT` se guarda como null.
- **Segundo plano.** Con `settings`, manda su `background`. Sin él, con `kryptopass-hosting`: `keep_alive`, y si falta o no es booleano, no. Sin ninguno de esos dos pero con `kp_network_settings_v1`: no, como hacía esa
  versión. Un teléfono que no escuchaba con la app cerrada no empieza a hacerlo por actualizarse. Si solo existe `kryptopass-hosting`, las reglas de red son las de fábrica: nadie las había cambiado.
- **Más antiguos**: `kp_network_settings_v2` y `kp_network_privacy_v1`, de antes del 21-12. No se interpretan ni se borran. Si existe alguno (`older`) y no hay ni `settings` ni `kp_network_settings_v1`, lanza y queda `Safest`: había
  algo elegido y no se sabe qué, y con `Factory` «Solo por VPN» se apagaría sin decirlo. `kryptopass-hosting` no cuenta para esto, porque no dice nada de la VPN. Con `settings` o `v1`, mandan ellos.
- **No se distingue** quien usó la versión anterior sin guardar nada de esto: parece una instalación nueva, y recibe el segundo plano encendido.
- `kryptopass-connection-*` no se lee: su servidor era una copia del de `settings`. Lo demás (aspecto, portapapeles, capturas, fechas y gestos) empieza de fábrica; capturas, prohibidas.

Los archivos viejos se quedan en el disco: borrarlos es del usuario (`decisiones.md`). No vuelven a leerse en cuanto hay `settings.pb`.

## Cortes

Ninguno nuevo: cada cambio es una sola escritura de D1 o D2. Si se corta la primera lectura, se repite. Si el proceso muere con un cambio en marcha, queda el de antes o el nuevo, enteros.

## Se borra

De `app`: las preferencias `settings` y `key-backups`, salvo el lector de `Earlier.kt`; `read` y `write` de `AppSettings`; la `AppChoices` de C2; el `follow()` de `AppServices` tal como está. Al acabar,
`grep getSharedPreferences app/src/main` solo da `Earlier.kt`. Se quita la nota de `modules/README.md` de que nadie usa `kp-settings`, si la hay.

## Conectar las pantallas

El contrato está en la sección «Resultado» de `50-contexto-avisos.md` y en `api/Settings.kt`. Aquí solo se cumple; `ui/` no se toca. D3 y C2 no se dan por hechas sin esto.

| De `Settings` | Quién | Qué hace |
| --- | --- | --- |
| `health`, `reload`, `startOver` | `SettingsHealth.kt`, nueva | `health` sale de `SettingsStore.state`: `Ready` y `Loading` son `Fine`; `Unavailable`, su motivo. Es un `MutableStateFlow` propio que se pone al día al recibir cada estado **y también** antes de que `reload` y `startOver` respondan: quien recibe «hecho» ya lo ve en `Fine` |
| `reload` | | `repair.reload()`. Si sigue sin poder leerse, `Failed("Los ajustes siguen sin poder leerse.")` |
| `startOver` | | `repair.startOver()`. Con `NotSaved`, `Failed("No se pudieron restablecer los ajustes.")` |
| `notSaved` | `ShownChoices` | Un aviso por cada cambio de **ajustes** perdido, después de publicar lo que hay y de `reload`. Un gesto que no se apuntó no avisa. Sin nadie escuchando, se pierde |
| `finger(on)` | `AppSettings` | Con `health` distinto de `Fine`, `Failed("Antes hay que arreglar los ajustes.")`, sin llegar al keystore |
| `Choices.savedKnown` | `shown` | `false` solo con los recuerdos en `Unknown`. `VaultDates` pasa a decir también si se sabe; hoy junta «nunca» y «no se sabe» |

`notSaved` se manda sin esperar a quien escucha y con hueco (`extraBufferCapacity`): si no, una pantalla ocupada pararía los demás ajustes. En `SettingsHealth`, cada vez que se escribe `health` se mira `settings.state.value` en ese momento.

`openUpdates` se queda con su respuesta por defecto.

## Se acepta con

En el PC, en `app/src/test`, con `testFixtures` de `kp-settings` y de `kp-connection`:

- **`ConnectionChoicesContract` sobre `FileSettings` de verdad**, en un archivo temporal, donde `spoil` daña el archivo y llama a `reload`. Y: `Loading` da null; cada `Why` da null; servidor null, bueno, inválido y en blanco.
- `earlierValues`: todas las combinaciones de los dos archivos (no está, sí, no) para las dos protecciones; vacío; tipo cambiado; falta uno; servidor propio, por defecto e inválido; el segundo plano con cada combinación de los tres archivos, y `keep_alive` sí, no, ausente y de otro tipo. Con `FileSettings`: «Solo por VPN» de antes
  sigue encendido, también al reabrir y aunque los archivos viejos cambien después.
- El lector: archivo, solo `.bak`, y ninguno. La parte que mira si existe recibe la carpeta, para probarla sin Android.
- `ShownChoices` con `FakeSettings` y `FakeReminders`: el cambio se ve al volver de `change`; dos seguidos en ajustes distintos quedan los dos; un cambio que falla vuelve y no arrastra a otro que sí se guardó; dirección
  mala no cambia nada; tocar un gesto no escribe ajustes, y al revés; cargando, se guarda cuando se puede.
- Un gesto y dos seguidos: nunca se enseña uno de más, mirando todos los valores que salen, no solo el último. Con el ámbito de la pantalla cancelado, el cambio se guarda.
- Mientras un «permitir capturas» está sin guardar, `SettingsStore.state` sigue diciendo que no. Con «no borrar nunca» sin guardar, lo copiado se sigue borrando.
- `VaultCopies`: con la fecha que no se puede guardar, «hecho».
- `with` campo por campo: cada campo de `Choices` cambia solo el suyo. `hostingTurn`: la tabla entera.

En un teléfono o emulador, que se compila y se dice que no se ha ejecutado: actualizar encima de la versión anterior con «Solo por VPN» encendido, y que el servicio pare con el archivo dañado.
