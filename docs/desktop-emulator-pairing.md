# Desktop y Android: laboratorio debug

Implementación experimental, todavía sin aceptación por pruebas ni revisión.
El usuario detuvo a los agentes de tests y seguridad el 2026-10-17; no se
reactivan hasta que lo indique. Se comprobó compilación y apertura para
corregir el crash del botón, sin declarar validado el pairing completo.

El usuario confirmó manualmente pairing y reconexión por el transporte anterior
del emulador. La ampliación actual ofrece WebRTC LAN y descubrimiento; consultar
[el contrato y las instrucciones LAN](lan-transport-v1.md). Esa ampliación cuenta
con comprobación manual Desktop ↔ Samsung; las suites siguen pausadas.

## Cómo probar

1. Desktop: `just pairing-lab`, o **Ayuda → Vincular con Android (pruebas)**
   en un build debug. Para el transporte anterior del emulador, desactivar
   **Conectar por LAN con WebRTC**. Pulsar **Nueva invitación** y copiar el código.
2. Android: **Ajustes → Emparejar con Desktop**. Crear explícitamente
   el perfil de pruebas la primera vez; después se carga la misma identidad.
3. Pegar el código y pulsar **Vincular con Desktop**. Comparar los siete emojis
   y su orden. Confirmar individualmente en las dos pantallas.
4. Para reconectar, incluso después de reiniciar ambas apps, abrir el mismo
   perfil de Desktop. El diálogo recupera sus dispositivos autorizados; si hay
   uno lo selecciona y si hay varios permite elegir. Pulsar **Reconectar**, pegar
   el código nuevo en Android y usar **Reconectar con Desktop verificado**.
   Android carga su identidad y registro existentes. Se ejecuta otro Noise XX,
   con pinning de ambas identidades y sin repetir SAS.

Las invitaciones duran cinco minutos y el intento se consume en Desktop antes
del handshake. Un fallo requiere una invitación nueva. No incluir códigos en
logs. Cerrar la pantalla Android cancela el proceso y limpia los buffers propios.

## Límites

- La lógica Android sigue 100% Kotlin, sin Rust. El SDK nativo WebRTC fue
  autorizado como dependencia por el usuario. `pairing-lab` usa Torann 0.3.1 **solo en debug**;
  esta pantalla requiere Android 13 / API 33+. La app conserva minSdk 23.
- El perfil `emulator-pairing-test-v1` cifra su identidad KPID con AES-256-GCM
  y Android Keystore sin biometría, únicamente en debug y con aviso visible.
  No cambia la política del almacenamiento de producción. Registro cifrado y
  confianza SQLite están en noBackupFilesDir, separados de la bóveda.
- Crear y cargar son operaciones distintas; corrupción o pérdida del alias
  no regeneran identidad. La confianza está vinculada al dispositivo local;
  la reconexión comprueba las mismas claves. No acepta una sustitución.
- Desktop reutiliza sus crates de identidad/pairing. Su subperfil
  `emulator-pairing-lab-v1` guarda la identidad en Secret Service del SO y la
  confianza en SQLite. Si falta el llavero, falla sin fallback en archivo.
- El adaptador anterior de desarrollo abre `127.0.0.1` en Desktop; Android
  conecta a `10.0.2.2`, alias del host en el emulador. El framing es canal u8
  (0 control, 1 data), longitud u32 big endian y hasta 65.536 bytes. Después
  de XX se cifra el Envelope completo. LAN usa el adaptador separado WebRTC,
  con señalización en una IP local elegida; el motor criptográfico es el mismo.
- Bootstrap: `kpdev1:<puerto>:<sessionHex>:<inviteProtobufBase64url>`;
  reconexión: `kpdevr1:<puerto>:<sessionHex>:<deviceIdDesktopHex>`.
  No contienen claves privadas. No se transfieren contraseñas ni material GPG.

El motor exige identidad/proof Ed25519 vinculados al rol y contexto, hash Noise,
aprobación humana local, confirmación remota cifrada y PairingComplete antes
del commit local. Eso no prueba que el disco remoto también haya escrito:
no hay commit distribuido atómico. Falta revisión independiente antes de usar
secretos de usuarios; el backend de producción sigue no disponible.

## Comprobación actual

Compilan módulo Kotlin, APK debug y Desktop. Clippy Desktop pasó antes de
detener agentes. El APK contiene `PairingLabActivity`, `exported=false`, y
abre desde Ajustes en `emulator-5554` API 36 sin ClassNotFoundException.
Se creó y solicitó cargar el perfil cifrado con el Keystore del emulador.
Esto no valida biometría, hardware real ni seguridad del motor completo.

Se abrió Desktop con directorios XDG/GnuPG de prueba y `--pairing-lab`.
Las nuevas suites adversariales, interop dinámica y pruebas instrumentadas
quedaron pendientes. Al reanudar: terminar y ejecutar `just verify-security`,
`just verify-desktop-pairing`, `just test-pairing-emulator` y gates Desktop.
Los 27 tests de la base anterior no validan esta integración.

### Avance manual del 2026-10-18

El usuario confirmó que la pantalla ya muestra éxito al repetir el pairing.
Una lectura posterior del registro público de Android confirmó application_id
1263555660, versión 1 y **un dispositivo autorizado persistido**, con sus tres
campos públicos de 32 bytes. No se leyeron las claves privadas ni se automatizó
la aprobación SAS. Esto es evidencia del intento manual, no aceptación de las
suites pendientes.

Se corrigieron dos problemas de SQLite: la validación del esquema rechazaba
la tabla interna `android_metadata`, y una configuración de journal mediante
PRAGMA no se conservaba al reabrir un escritor con los valores predeterminados
de Android. Todas las aperturas usan ahora OpenParams con DELETE/FULL explícitos.
La preparación local comprueba el registro antes del handshake y no añade peers.
La corrupción falla sin usar el borrado automático del manejador predeterminado.
Los dos archivos de inicialización fallida, sin peers y con versión/app_id cero,
se conservaron íntegros como `.failed-initialization` y `.failed-initialization-2`.
Se mantuvieron la misma identidad cifrada y su alias Keystore.

También se corrigió **Cerrar conexión**: permanece disponible durante el intento,
cancela el transporte y la aprobación pendiente, limpia código/emojis/diálogo y
espera la liberación del worker antes de habilitar otro intento. Los resultados
tardíos no sustituyen el estado de cierre. El diálogo SAS ofrece Cancelar.
Se compiló `:app:assembleDebug` y se instaló la APK en el emulador; no se
ejecutaron suites ni se reactivaron los agentes de tests y seguridad.

### Recuperación de dispositivos tras reinicio

Desktop recupera ahora el registro persistido al abrir el diálogo. La lista solo
incluye dispositivos autorizados, con IDs/claves válidos, hasta un máximo de
1024. Cualquier registro inválido hace fallar la carga completa. Actualizar vuelve
a consultar SQLite; seleccionar una fila no modifica la confianza. Antes del
handshake se vuelve a comprobar el peer seleccionado contra el trust store.
La carga y reconexión usan una apertura que nunca crea perfiles ni identidades.
Cancelar invalida los callbacks de la operación anterior.

El perfil aislado debe conservar la misma ruta y llavero. Desde el repositorio
Desktop puede reabrirse con `just pairing-lab-profile /ruta/al/perfil`, donde ya
existen las carpetas data/config/cache/gnupg. Para la prueba actual, esa ruta es
`/tmp/kryptopass-pairing-preview-7sl8pknw`. No borrar ese directorio al cerrar las
apps: es temporal y no sustituye la futura gestión de perfiles de producción.
Abrir el perfil habitual de Desktop muestra su propio registro, no el aislado.

El usuario confirmó que la reconexión descrita funcionó en su prueba manual
el 2026-10-18. Esa comprobación deja de estar pendiente; las suites detenidas
y la revisión independiente siguen pendientes. No se requiere repetir pairing
cuando las identidades siguen autorizadas y coinciden.

Comprobación de apertura: el Desktop recompilado se reinició con el mismo perfil
y recuperó un dispositivo autorizado, sin errores QML en el log. También se
confirmó la confianza recíproca mediante los IDs públicos persistidos de ambos
registros. `just build` y formato Rust/QML pasaron en Desktop; Android no necesita
una APK nueva para este ajuste, porque el contrato de reconexión no cambia.

### Actualización LAN — 2026-10-18

El laboratorio añade WebRTC LAN, señalización WebSocket local y búsqueda NSD.
El transporte anterior del emulador sigue disponible desactivando LAN en
Desktop. Formato y procedimiento: [contrato LAN](lan-transport-v1.md).

Desktop y la APK debug compilaron. La APK se actualizó con `adb install -r`
en el Samsung SM-S918U / API 36 conectado, conservando sus datos. Se observó
«Desktop y red local», sin error de arranque en los diagnósticos seleccionados.
Desktop abrió el perfil aislado anterior y recuperó un peer autorizado. Ese peer
puede ser el emulador: un teléfono con otra identidad necesita su propio pairing
con **Nueva invitación** y SAS. No se automatizó la confirmación.

Posteriormente se confirmó la conexión WebRTC, pairing y reconexión LAN entre
ambos. Se corrigieron el proveedor DTLS deshabilitado y el candidato ICE 2 extra
del SDP local Desktop. Los registros públicos contienen confianza recíproca
persistida, y el usuario confirmó reconexión con el dispositivo ya autorizado.
Esta evidencia es manual. Las suites del transporte y revisión independiente
siguen pendientes, con sus agentes detenidos; no se ejecutaron tests o lint.
