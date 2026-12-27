# :screens

Las pantallas de KryptoPass Android y, en `api/`, lo que le piden a la app. No sabe nada del
controlador, Sync, el Keystore ni los archivos: solo depende de `:design-system`.

    KryptoPassScreens(services, camera, onDark)

| | Quién implementa `Services` |
| --- | --- |
| Demo | `design-gallery/.../demo/DemoServices.kt` y `DemoVault.kt`, en memoria |
| App real | Falta: un adaptador en `:app` sobre `LocalVaultController` y los demás |

La demo es la referencia: si algo del contrato no queda claro, ahí se ve qué se espera.

## Reglas del contrato

- Se llama desde el hilo principal y no lo bloquea. Lo pesado va a otro hilo por dentro.
- **Sin secretos en listas ni fichas.** Solo salen por `reveal`, `code` y `edit`. Copiar va
  directo al portapapeles, sin pasar por la pantalla.
- **La huella la pide quien implementa**, no la pantalla. Cerrar el aviso es `Outcome.Cancelled`:
  no se dice nada.
- `Outcome.Failed(reason)` lleva el texto que lee la persona, en español y sin secretos.
- Un `StateFlow` tiene valor desde el principio y trae el cambio solo, sin que se lo pidan.
- `Access` empieza en `Loading` y sale en cuanto se sabe si hay bóveda. Sin tiempo mínimo: si es
  corto no se nota, y si no, el candado se dibuja solo.
- El tema de la ventana lleva el fondo de Breeze (`design-gallery/src/main/res`). Con otro, Android
  enseña un destello antes del primer dibujo.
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
| `Keys` | Claves propias y ajenas | `OpenPgpKeyRing`, `keyring-core` |
| `Settings` | Lo elegido, copias e importar | preferencias |
| `Tools` | Generador, portapapeles, QR, cámara de códigos | `kp-generator`, `qrcodegen`, zxing |

Las plantillas las da la app (`Vault.templates`) con sus nombres reales (`login`, `username`,
`password`, `urls`). Una plantilla nueva no necesita pantalla nueva.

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

- Crear y gestionar carpetas (`createFolder`).
- Abrir una cuenta cifrada con otra clave propia (`unlockKey`). Hoy solo se ve `Summary.locked`.
- Entrar en una bóveda recuperada de una copia (`openRecovered`).
- Lo borrado en otros dispositivos (`loadDeletedElsewhere`).
- Iconos propios y logos de los sitios. El ajuste de logos existe, pero no cambia nada.

Tampoco están crear campos propios, el QR del Wi-Fi ni cambiar la frase de una clave. Los textos
están en español dentro del código: falta pasarlos a recursos.
