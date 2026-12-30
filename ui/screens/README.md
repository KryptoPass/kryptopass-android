# :screens

Las pantallas de KryptoPass Android y, en `api/`, lo que le piden a la app. No sabe nada del
controlador, Sync, el Keystore ni los archivos: solo depende de `:design-system`.

    KryptoPassScreens(services, camera, onDark)

| | Quién implementa `Services` |
| --- | --- |
| Demo | `workspace/design-gallery/.../demo/DemoServices.kt` y `DemoVault.kt`, en memoria |
| App real | `app/.../services/AppServices.kt`. Hoy es el cascarón; qué falta, en `workspace/conexion-ui.md` |

La demo es la referencia: si algo del contrato no queda claro, ahí se ve qué se espera.

## Reglas del contrato

- Se llama desde el hilo principal y no lo bloquea. Lo pesado va a otro hilo por dentro.
- **Sin secretos en listas ni fichas.** Solo salen por `reveal`, `code` y `edit`. Copiar va
  directo al portapapeles, sin pasar por la pantalla.
- **La huella la pide quien implementa**, no la pantalla. Cerrar el aviso es `Outcome.Cancelled`:
  no se dice nada.
- `Outcome.Failed(reason)` lleva el texto que lee la persona, en el idioma de la app y sin secretos.
- Un `StateFlow` tiene valor desde el principio y trae el cambio solo, sin que se lo pidan.
- `Access` empieza en `Loading` y sale en cuanto se sabe si hay bóveda. Sin tiempo mínimo: si es
  corto no se nota, y si no, el candado se dibuja solo.
- El tema de la ventana lleva el fondo de Breeze (`workspace/design-gallery/src/main/res`). Con otro, Android
  enseña un destello antes del primer dibujo.
- **Cuando no se puede entrar**, `Access.State` dice qué falta y `Trouble.kt` lo cuenta en el sitio del candado.
  `Missing` es solo «no hay nada»: es el único estado en el que se crea una bóveda desde cero.
- **Ajustes ilegibles** (`Settings.health`): sale un aviso en todas las páginas, nada intenta conectarse y
  los controles se apagan. Lo que necesite conexión pasa por `Shell.connecting`.
- Quién cierra la bóveda y cuándo lo decide `Access`. Al dejar de ser `Open`, las pantallas
  dejan de dibujarla en el acto y tiran el formulario a medias, que lleva secretos.

- **La actividad no se recrea al girar.** Copia el `android:configChanges` de `DemoActivity` en el manifiesto.
  La página, lo que se está escribiendo y un vínculo a medias viven solo en memoria, porque un
  borrador lleva secretos: nunca van a `savedInstanceState`. Si Android mata el proceso, se empieza en
  el candado.
- **Fallos a medias.** Una petición que no llega a empezar responde `Outcome.Failed`. Lo que falla
  después lo cuenta su estado: `Linking.State.Failed` y `Sync.Phase.Failed`, con el motivo. La línea
  de Sync se pone roja un momento y, si la persona lo había pedido, además se le dice. No tener a
  nadie cerca no es un fallo: es `Idle`.

## Piezas

| Interfaz | Qué da | De dónde sale hoy en la app |
| --- | --- | --- |
| `Access` | Abrir, cerrar, crear o traer la bóveda | `LocalVaultController.unlock/lock/importKey` |
| `Vault` | Lista, ficha, editor, historial y conflictos | `LocalVaultController`, `TemplateRules`, `ConflictReview` |
| `Sync` | Qué está haciendo y qué falta decidir | capa de `peers` y Sync |
| `Devices`, `Linking` | Dispositivos y vincular con los siete símbolos | `peers` |
| `Keys` | Claves propias y ajenas | `kp-keystore`, `kp-openpgp` |
| `Settings` | Lo elegido, copias e importar | preferencias |
| `Tools` | Generador, portapapeles, QR, cámara de códigos | `kp-generator`, `qrcodegen`, `:kp-qr-scanner` |

Las plantillas las da la app (`Vault.templates`) con sus nombres reales (`login`, `username`,
`password`, `urls`). Una plantilla nueva no necesita pantalla nueva.

## Idiomas

La app está en inglés, español y brasileño (`pt-BR`). Igual en cada módulo con textos (`:screens`, `app`,
`:kp-connection` y `:kp-qr-scanner`):

| Carpeta | Idioma |
| --- | --- |
| `res/values` | Inglés. Es el idioma base, como en Desktop: lo ve quien tiene el teléfono en otro idioma |
| `res/values-es` | Español |
| `res/values-pt-rBR` | Brasileño |

Un texto nuevo va en los tres, o `just check` falla. Ninguno va en el código, y los de `:design-system` llegan de aquí.

- Una frase entera por texto, con `%1$s` para lo que cambia. Nunca se arma a trozos: en otro
  idioma cambian el orden, el género y hasta las preposiciones.
- Lo que lleva una cantidad, en `plurals` y con la cifra. `many` solo existe en español y brasileño.
- En un composable, `stringResource`. Fuera, `Shell.text` y `Shell.say(R.string.…)`; en `app`, `textOf`.
- Un módulo sin pantallas da un motivo con su recurso (`Reason`, `LinkingFailure`), no una frase ya escrita.
- Lo que guarda un texto ya escrito sigue `Texts.language` y lo escribe de nuevo si cambia el idioma.
- Fechas y listas, con `textLocale`: el teléfono puede estar en un idioma que no tenemos.
- «Hace tres días» se guarda en minúscula, para ir en medio de una frase; `atStart()` la empieza.
- Los nombres empiezan por el módulo (`ui_`, `app_`, `connection_`…), porque en la app se juntan todos.
- Los registros van en inglés y no se traducen.
- El idioma se llama «brasileño», «Brasileiro» o «Brazilian». En los ajustes de Android sale «Português (Brasil)»:
  ese nombre lo pone el sistema.

### Vocabulario

El mismo concepto se dice siempre igual. El inglés es el de Desktop, pero solo con mayúscula inicial, como en Android.

| Inglés | Español | Brasileño |
| --- | --- | --- |
| vault | bóveda | cofre |
| item | elemento | item |
| password | contraseña | senha |
| key, subkey | clave, subclave | chave, subchave |
| fingerprint (de una clave) | huella | impressão digital |
| fingerprint (del dedo) | huella | digital |
| verification code | código de verificación | código de verificação |
| phone | teléfono | celular |
| computer | PC | PC |
| link, unlink | vincular, desvincular | vincular, desvincular |
| sync | sincronizar | sincronizar |
| local network | red local | rede local |
| backup | copia de seguridad | backup |
| trash | papelera | lixeira |
| delete | eliminar | excluir |
| save | guardar | salvar |
| change | cambio, cambiar | alteração, alterar |
| merge | unir | unir |
| expire | caducar | vencer |
| encrypt | cifrar | criptografar |
| settings | ajustes | ajustes |
| Try again. | Inténtalo de nuevo. | Tente de novo. |

Comillas: “ ” en inglés y brasileño, « » en español.

## Generador

`Tools.make(recipe, address)` está en `app/.../services/AppGenerator.kt`, sobre el núcleo.
Las contraseñas empiezan en «Universal» y las frases en el idioma del teléfono, hasta que la persona elige otro.

| Contrato | En `kp-ffi` |
|---|---|
| `kinds`, `languages(kind)` | `generatorProfiles()`. El perfil `password` se llama «Universal» |
| `excludes` | `true` |
| `make`: `kind` y `language` | `profile`. Sin idioma: el último usado, o el del teléfono |
| `make`: `size`, `excluded` y los tres interruptores | `size`, `excluded`, `without` |
| `make`: `address`, y `followSite` apagado | `address`, y sin ella |
| `Made.site` | `site`. Con `followSite` apagado también hace falta, o el interruptor desaparece |
| `Made.notice` | Solo si `Reduced` se debe al sitio. Más corta porque la persona movió el deslizador no es un aviso |
| `Outcome.Failed` | `Impossible` y `TooComplex`, con qué cambiar. Nunca el nombre de la regla |
| `Made.strength` | Con `entropyBits()`: menos de 50 débil, 70 aceptable, 100 fuerte. En un PIN, `null` |

Analizar puede tardar una décima: fuera del hilo principal, y un plan sirve para generar muchas.
`Made` lleva el secreto: no va a ningún registro.

## Conflictos

El núcleo clasifica y la pantalla solo pregunta. Para cada dato, contra el último antepasado común:

1. Nadie lo cambió: no aparece.
2. Un solo valor nuevo, aunque lo escribieran varios: `joined`. Se une solo.
3. Dos o más valores nuevos: `clashes`, una opción por valor. Un secreto va sin sugerencia.

Aparte, `Branch.deleted` dice quién lo mandó a la papelera. Si **nada** choca y nadie lo borró, se
une sin avisar y no llega a `Sync.pending`. `DemoVault.conflict` lo hace en unas veinte líneas para
cualquier número de versiones.

## Lo que el núcleo todavía no da

- Conflictos de más de dos versiones. Android responde `CONFLICT_UNSUPPORTED`, y Rust los une de
  dos en dos.
- Unir solo lo que no choca, sin que dos dispositivos lo hagan a la vez y creen otro conflicto.
  Se registra antes en `contrato.md`.
- Los padres de cada versión y qué cambió: `ItemRevision` solo trae `id`, reloj y si es cabeza.
  Sin los padres no se puede dibujar el historial.

## Dibujado aquí y sin nada detrás en la app

- Crear una clave y una bóveda nuevas (`Access.create`, `Keys.create`).
- Buscar una clave en un servidor (`Keys.search`). Las pantallas viejas de `KeyScreens.kt` son maquetas.
- Importar de otros gestores (`Settings.import`).

Mientras falten, mejor no enseñar su entrada que responder siempre con un fallo.

## Lo que la interfaz todavía no tiene

La app ya lo hace y aquí falta la pantalla:

- Abrir una cuenta cifrada con otra clave propia (`unlockKey`). Hoy solo se ve `Summary.locked`.
- Entrar en una bóveda recuperada de una copia (`openRecovered`).
- Lo borrado en otros dispositivos (`loadDeletedElsewhere`).
- Iconos propios y logos de los sitios. El ajuste de logos existe, pero no cambia nada.

Tampoco están crear campos propios, el QR del Wi-Fi ni cambiar la frase de una clave.
