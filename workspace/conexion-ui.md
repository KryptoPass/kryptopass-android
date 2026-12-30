# Conectar la interfaz nueva

`:screens` es la interfaz del producto y `Services` (`screens/.../api/`) es lo que pide. El core se
adapta a ella. Se va por fases y no se empieza una sin cerrar la anterior.

- [x] **1. Cascarón.** `MainActivity` abre `:screens` sobre `app/.../services/App*.kt`. Cada parte está
  vacía, y lo que no tiene nada detrás responde `unconnected(...)` y lo escribe en el registro.
- [x] **2. Necesidades.** Este documento.
- [x] **3. Core.** Cada módulo está en `modules/`; su mapa, en `modules/README.md`.
- [ ] **4. Conexión.** Todo conectado menos `settings.import`. Falta probarlo como dice el estado de abajo.
- [ ] **5. Errores y casos raros.** Autorrelleno y aprobaciones ya están en `app` y `kp-autofill`. Al final se borra `workspace/migrating` y `workspace/discarded`.

La fase 4 termina cuando nadie llama a `unconnected`.

**Está**: el core ya lo hace, solo hay que llamarlo. **Adaptar**: lo hace, pero no como lo pide la
interfaz. **Falta**: no existe.

## Estado de la migración (2026-12-29)

Se cortó por límite de uso, sin commits. Copia de antes: `~/.local/state/kryptopass-backups/android-antes-migracion-2026-12-28.tgz`.
Lo de abajo es de antes de migrar: si contradice a esta lista, manda la lista.

- Hecho: claves (`kp-keyring` está dentro de `kp-openpgp`), bóveda (`kp-vault`), conexión (`kp-transport`, `kp-connection`),
  autorrelleno (`kp-autofill`) y aprobaciones, conectados a la interfaz.
- Visto en emulador: crear, abrir, restaurar, vincular por LAN, recibir la clave, Sync y autorrelleno en Chrome.
- Sin comprobar: huella real, teléfono físico, Desktop real, Internet y TURN, cámara, aprobaciones, versión release.
- Falta: importar de otros gestores, pantalla para poner contraseña a una clave que solo abre la huella, revisión de seguridad.
- Por decidir: `ws://` de la LAN en release (el manifiesto lo prohíbe), tipo de dispositivo en el protocolo, unir solo lo que no choca.

## Acceso

| Pide | | Core |
| --- | --- | --- |
| `state` | Adaptar | Hoy vive en `LocalVaultController`, uno por pantalla. Hace falta una sesión única del proceso, que también use el autorrelleno |
| `open`, `openWithFinger`, `close` | Adaptar | El core está en `kp-keystore`: `Keystore` ya es la sesión. Faltan las pantallas de `Pinentry` y bloquear al apagar la pantalla |
| `create` | Core hecho | `Keyring.create`: Ed25519 y Curve25519, versión 4. Falta la bóveda vacía al conectarlo |
| `chooseKey` + `begin` | Adaptar | `importKey` lo hace de una vez: hay que separar mirar de quién es y guardarla |
| `receiveKey` + `begin` | Adaptar | `SyntheticKeyTransfer` funciona, pero no dice de quién es la clave antes de guardarla |

Elegir un archivo, abrir la cámara o pedir la huella no puede cerrar la bóveda.

## Bóveda

| Pide | | Core |
| --- | --- | --- |
| `items`, `templates`, `open`, `reveal`, `copy`, `code` | Adaptar | `VaultRepository` y `TemplateRules` lo tienen; falta pasarlo a los tipos de la interfaz sin sacar secretos |
| `blank`, `edit`, `save` | Adaptar | Al crear siempre guarda sin carpeta |
| `favorite`, `trash`, `restore` | Está | |
| `history` | Adaptar | `ItemRevision` no trae autor ni padres. `Version` sí los tiene |
| `past`, `recover` | Adaptar | `restoreRevision` está; falta comparar con la actual |
| `conflict`, `resolve` | Adaptar | Solo admite dos versiones. `update` ya acepta más |
| `Summary.weak` | Adaptar | Hay medidor de fuerza y se pueden comparar las repetidas. Filtradas: no hay nada |

## Sync

| Pide | | Core |
| --- | --- | --- |
| `state`, `run` | Está | `SyncActivity`, `retryVaultSync` |
| `pending` | Adaptar | Sale de los conflictos con más de una versión |
| Unir solo lo que no choca | Falta | Dos dispositivos uniendo a la vez crean otro conflicto. Se diseña antes en `contrato.md` |

## Dispositivos y Vincular

| Pide | | Core |
| --- | --- | --- |
| `linked`, `connect`, `unlink`, `unlinkAll` | Está | `ConnectionOwner` |
| `ownName`, `rename`, `renameSelf` | Adaptar | Los nombres viven en `PeerNames` y en preferencias de la interfaz vieja |
| `sync` | Adaptar | Para que Sync funcione, el dispositivo tiene que estar certificado con la clave |
| `sendKey` | Está | `KeyTransferToDesktop` |
| `Device.kind` | Falta | Ningún dispositivo dice si es teléfono, portátil u ordenador |
| `Linking` | Adaptar | Está todo, repartido entre `inviteDevice`, `connect` y `attachUi`. Falta juntarlo en una máquina de estados |

`pairing` y `sync` importan tipos de `ui`: al traerlos van a su propio sitio.

## Claves

| Pide | | Core |
| --- | --- | --- |
| `all` (propias), `renew`, `delete` | Está | `Keyring`, `OpenPgpKeyRing` |
| `backUp` | Adaptar | Falta recordar cuándo se hizo |
| `create` | Core hecho | `Keyring.create` |
| `revoke` | Adaptar | `revokeKey` existe, sin conectar |
| `choose`, `add`, `verify` y claves ajenas | Falta | No hay dónde guardar las claves públicas de otros |
| `search` | Falta | No hay cliente del servidor de claves |

## Ajustes y Herramientas

| Pide | | Core |
| --- | --- | --- |
| Portapapeles, capturas, aspecto, logos, segundo plano, VPN | Está | Preferencias sueltas, hay que juntarlas en `Choices` |
| `finger`, `autofill` | Está | `KeyPassphrases` y el ajuste de Android |
| `backUp` | Está | `exportBackup` |
| `restore` | Adaptar | Recupera en una bóveda aparte, y la interfaz espera seguir en la suya |
| `import` | Falta | No hay lectores en Android |
| `server`, `network` | Falta | El servidor es una constante y se usan todas las interfaces |
| `generate` | Adaptar | Está en `kp-generator`. Analizar tarda hasta 0,1 s: hay que guardar el plan |
| `scanCode` | Está | `:kp-qr-scanner`, falta abrirlo desde el formulario |
| `qr` | Hecho | |

## Decidido por la interfaz

La respuesta se busca primero en las pantallas; solo se pregunta lo que no esté ahí.

1. **Lo que falta entero no se oculta.** Servidor de claves, importar, servidor propio e interfaz de red
   se quedan a la vista y se hacen.
2. **Se abre con la contraseña o con la huella** (`LockPage`). La contraseña solo se guarda si la huella está
   encendida; si no, no está en ningún sitio. Para abrir no vale el PIN del teléfono. Todos los
   estados, en `modules/kp-keystore/README.md`.
3. **Una clave nueva usa la contraseña de la bóveda abierta**: `AddKeySheet` no pide otra. Una importada
   tiene la suya, y **la interfaz no tiene dónde escribirla** (`Keys.renew`, `revoke`, `Summary.locked`):
   falta una hoja que la pida. Por aprobar.
4. **Restaurar sigue en tu bóveda**: se une a la actual sin borrar nada, y dice «Bóveda restaurada».
5. **Huella o PIN también para**: vincular, desvincular, enviar la clave, copiarla, cambiar su caducidad,
   revocarla, eliminarla y guardar una copia de la bóveda.
