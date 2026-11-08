# Bóveda local OpenPGP Android — primer recorrido real

Estado: la bóveda local real y su adaptador opcional al ledger Sync están
implementados; ver la evidencia de la bóveda local al final de este documento.
El recorrido visible Desktop ↔ emulador con fixture DEBUG ya funciona; ver
[evidencia](vault-sync-evidence-2026-10-22.md). No se habilita Sync de credenciales
reales para producción ni se transfiere una clave privada por red.

## Responsabilidades

- `openpgp-core` es Kotlin/JVM, independiente de Android/UI/red. Usa PGPainless
  **2.0.4** y los módulos Bouncy Castle **1.86**, sin instalar ni sustituir un
  proveedor JCE global. Desktop conserva GnuPG/GPGME.
- `OpenPgpKeyRing` conserva una lista ordenada de hasta 8 identidades privadas,
  únicas por fingerprint (ver «Varias identidades» más abajo). La primera
  identidad vive, como siempre, en `SealedOpenPgpKeyStore`:
  `noBackupFilesDir/kryptopass-openpgp-v1/identity.bin`. El bloque OpenPGP debe
  estar protegido por contraseña y se sella adicionalmente con el proveedor
  Android Keystore existente: AES-256-GCM, hardware y biometría fuerte por uso.
- `VaultCiphertextRepository` guarda UUID, contador local de concurrencia y
  ciphertext OpenPGP en SQLite dentro de `noBackupFilesDir`. No tiene columnas
  para títulos, usuarios, contraseñas ni la contraseña OpenPGP.
- `LocalVaultController` coordina la importación, autenticación, cifrado,
  transacciones y proyecciones efímeras. Bóveda y Claves usan este recorrido
  real. Las antiguas pantallas de diseño se conservan en el código.

No se crean claves OpenPGP al iniciar la app. La alternativa manual usa la pantalla dedicada `Page.KEY_IMPORT` y el selector
de documentos Android, sin copiar el archivo a un temporal. El flujo habitual
priorizado será recibir la clave desde Desktop después del pairing y las
autorizaciones; su implementación sigue pendiente. Ver
[key-provisioning-flow.md](key-provisioning-flow.md). El
usuario verifica identidad/fingerprint y proporciona la contraseña; la app
verifica que desbloquea las subclaves y solicita biometría para persistir la
copia sellada. La contraseña no se guarda. No se modifica el llavero Desktop.

Al desbloquear una identidad existente se solicita su contraseña y se utiliza
el `CryptoObject` exacto de la operación Keystore en BiometricPrompt. No hay
fallback a un archivo privado sin sellar, biometría débil o clave de software.
La política actual requiere API 27+ y hardware/biometría compatibles. Una
capacidad ausente o una clave invalidada produce un error explícito.

## Varias identidades (2026-10-25)

- El teléfono guarda hasta 8 identidades privadas, únicas por fingerprint. El
  orden es el de importación. La **clave por defecto** («Por defecto» en la lista; menú
  «Usar para elementos nuevos») solo es la clave con la que se cifran los elementos
  nuevos; se guarda como preferencia (`defaultKeyFingerprint`, inicialmente la primera).
  No determina el `vault_id` ni reglas de Sync; `SyncHello` anuncia una clave que se posee.
- La importación (archivo o recepción desde Desktop) es create-only: añade una
  identidad nueva y nunca reemplaza ni modifica una guardada. Un fingerprint ya
  guardado se rechaza («Este teléfono ya tiene esa clave.») y la novena clave
  también («Límite de claves alcanzado.»). Cada archivo importado sigue
  admitiendo una sola identidad.
- Migración desde la identidad única: el archivo y el alias Keystore originales
  no se renombran, reescriben ni borran. Con una sola identidad todo queda como
  antes. Al añadir la segunda se escribe de forma atómica un anillo sellado nuevo
  (`kryptopass-openpgp-keyring-v1/identity.bin`, alias propio, AES-256-GCM con
  biometría por uso) que contiene todas las identidades, la primera copiada del
  almacén original; desde entonces el anillo es la fuente. Si la escritura se
  interrumpe, la identidad original sigue intacta y usable. Añadir una clave con
  otras ya guardadas pide dos biometrías (leer las actuales y sellar el conjunto).
- Una sola biometría y una contraseña desbloquean todas las identidades. Se
  usa la misma contraseña para todas: una clave que no la acepta queda bloqueada
  y sus registros se muestran como no disponibles; el desbloqueo solo falla si
  ninguna abre.
- Cada registro Sync se descifra con la identidad que puede abrirlo. Uno que
  ninguna clave guardada abre («Cifrado con una clave que este teléfono no
  tiene.») o que no se puede leer se muestra como entrada de solo lectura y se
  cuenta como no soportada; nunca hace fallar toda la bóveda. Una entrada
  existente se vuelve a cifrar con la clave de su sobre (`keyFingerprint`); Desktop
  conserva los demás destinatarios.

### Quitar una clave, contraseña por clave y lenguaje (2026-10-25)

- «Quitar de este teléfono» borra solo esa identidad privada (secreto sellado y
  certificado público) de este teléfono. No revoca, no publica nada, no toca
  Desktop ni GnuPG y no elimina entradas ni historial del ledger: los registros
  cifrados con ella pasan a «Cifrado con una clave que este teléfono no tiene.»
  hasta que se reciba de nuevo. Pide biometría (dos si quedan otras claves, porque el
  anillo se reescribe atómicamente sin ella). Si era la clave por defecto, la siguiente
  pasa a serlo. Al quitar la última, la app
  vuelve al estado sin clave. Orden seguro: primero el archivo, después el alias; un
  marcador `identity.removing` permite limpiar un alias huérfano tras un corte. Quitar o cambiar
  cualquier clave no toca la vinculación Sync ni el ledger si el id es opaco (vinculaciones
  nuevas); solo una vinculación legacy sigue atada a la primera clave guardada.
  Sin ninguna clave la pantalla de bóveda dice «Este teléfono no tiene ninguna clave»
  (no «vacía») y Sync queda en pausa hasta añadir una.
- Desbloquear una clave con su propia contraseña («Desbloquear» en la lista de claves)
  abre solo esa clave, sin tocar las demás; una contraseña incorrecta la deja bloqueada.
  Cada tarjeta ofrece «Enviar a Desktop» para cualquier identidad.
- Regla de lenguaje: «Quitar de este teléfono» solo para esta acción local;
  «Revocar» solo para revocación OpenPGP real, dentro de «Avanzado» y con aviso
  («Irreversible…»); no se usa «eliminar/borrar» para claves.

## API y límites

`OpenPgpEngine` ofrece `inspectPrivateKey`, `inspectPublicCertificate`,
`derivePublicCertificate`, `unlockPrivateKey`, `encrypt` y `decrypt`.
`encrypt` y `unlockPrivateKey` exigen el fingerprint completo esperado.
`UnlockedOpenPgpKey` es `AutoCloseable`; sus objetos y errores no imprimen
material privado. Los errores públicos son códigos sanitizados.

El desbloqueo deriva S2K una sola vez por componente de descifrado admitido,
incluidas las subclaves históricas y primarias capaces de descifrar, y crea
un llavero de sesión exclusivamente en memoria mediante Bouncy Castle. Las
claves de cifrado actuales deben abrir con la contraseña; los componentes
históricos solo se añaden abiertos si comparten esa contraseña. La
clave importada permanece protegida y sellada en disco; los componentes no
necesarios para descifrar conservan su protección. La sesión no retiene la
contraseña y utiliza la ruta normal de PGPainless, también para destinatarios
ocultos. Sus búferes comienzan en 8 KiB y crecen hasta el mismo límite por
mensaje, borrando cada reserva reemplazada.

La primera política admite claves v4 RSA y combinaciones habituales
Ed25519/ECDSA con subclaves ECDH, incluidas cv25519, según validación de
PGPainless. No admite llaveros con múltiples identidades, claves v6, stubs de
tarjetas, componentes secretos ausentes ni claves sin contraseña. La política
S2K exige salted+iterated y limita trabajo antes de verificar contraseñas; no
se ejecuta Argon2 importado en esta versión. Los límites no son una auditoría
de complejidad criptográfica.

Límites: clave/certificado 1 MiB cada uno, plaintext 1 MiB, ciphertext 2 MiB,
16 componentes de clave y metadatos públicos acotados. El descifrado no devuelve
plaintext hasta consumir/cerrar el mensaje y comprobar cifrado e integridad.
Las salidas nuevas son binarias, AES-256, SEIPDv1 y sin compresión. No se acepta
plaintext como si fuera un mensaje cifrado ni mensajes antiguos sin integridad.

SQLite ofrece `listIds`, `get` y `put(id, expectedRevision, ciphertext)`.
`null` crea solamente; editar exige el contador exacto y lo incrementa. Hay
límites de 1.000 objetos, 32 MiB de ciphertext y archivos/sidecars acotados.
La identidad de la base, versión y esquema se comprueban antes de acceso
escribible. La corrupción no activa borrado ni reconstrucción automáticos.

## Formato cifrado compartido y adaptación Sync

El objeto local cifrado contiene exactamente:

```json
{
  "format": "org.kryptopass.vault-object.v1",
  "recordId": "UUID canónico no nulo",
  "keyFingerprint": "fingerprint completo hexadecimal en mayúsculas",
  "title": "título privado",
  "favorite": false,
  "trashed": false,
  "content": {"schemaVersion": 1, "kind": "login o note", "fields": {}}
}
```

`fields` reproduce los campos login/note de `kp-core` (esquema 1). Login conserva
username/password/urls/notes y, en esta primera versión, TOTP nulo e
historial vacío; note conserva value/notes. No se aceptan o descartan
silenciosamente historiales o tipos aún no implementados. Este es el wrapper
completo que deben compartir Android y Desktop: Desktop necesita convertir sus
objetos a este formato, no insertar `SecretContent` directamente. La
adaptación Android al ledger está descrita en
[vault-sync-adapter-v1.md](vault-sync-adapter-v1.md).

El lector local valida versión, tipos, claves duplicadas, estructura, datos
posteriores al objeto y UUID/fingerprint. En la proyección Sync, un wrapper v1
válido con contenido que Android no pueda round-tripear aparece no editable; su
ciphertext original permanece en el ledger y Android no lo vuelve a codificar.
La migración rechaza esas filas antes de insertar el lote. El contador SQLite y
`expectedSyncHeads` no se incluyen en el ciphertext: CAS y causalidad pertenecen
al ledger, no al wrapper.

La UI local permite accesos y notas: crear, editar, abrir, enviar a papelera y
restaurar. En el adapter Sync, esas ediciones escriben revisiones firmadas con
CAS exacto. Papelera se conserva dentro del objeto cifrado y no equivale a un
tombstone; `DELETE` es una operación Sync aparte, firmada y de sólo lectura.

El ledger conserva revisiones inmutables con ID, padres, autor, operación,
ciphertext, hash y firma Ed25519. `SyncedVaultRepository` muestra todos los
heads, conserva conflictos sin elegir ganador y utiliza transacciones CAS para
guardar/borrar. La migración desde SQLite es explícita, exige destino vacío
también al commit y deja el origen como respaldo intacto. La sesión Sync manual
entre las dos apps y la validación de extremo a extremo siguen en preparación;
no hay activación durable ni sincronización de fondo para producción.

## Vida de los secretos y recuperación

La UI no usa `rememberSaveable` para claves/contraseñas/credenciales. Salir de
la app bloquea la sesión, cierra el material desbloqueado y descarta editores
y proyecciones. La ventana usa `FLAG_SECURE` por defecto; la preferencia local
«Permitir capturas de pantalla» permite quitarlo y volver a activarlo al momento.
Esta elección también afecta a las grabaciones y al lector de QR.
El frontend solo recibe secretos
durante la sesión desbloqueada; ciphertext puede persistir con la app cerrada.
El límite de 8 MiB cuenta bytes plaintext de la proyección, no el heap total
de la app ni los objetos de claves, la UI o los búferes temporales.

Se limpian los arrays propios y la contraseña de la operación al abrir la
clave, sin esperar a proyectar todos los registros. El controlador registra
la clave provisional durante la carga para revocarla al bloquear; comprueba
la vigencia de la sesión antes y después de cada descifrado. Al cerrar se
descarta la referencia al llavero de sesión. Bouncy Castle no permite borrar
físicamente esos objetos de clave Java; el material privado abierto puede
permanecer en el heap hasta su recolección. El KDF síncrono inicial no se
interrumpe dentro de Bouncy Castle: si la app se bloquea durante esa llamada,
el resultado se cierra al retornar sin publicar la sesión. Kotlin
String, ART/JVM, Compose y las bibliotecas pueden conservar copias: no se
garantiza borrado total de memoria. La clave OpenPGP desbloqueada se procesa
en el proceso; Keystore protege su envoltura, no ejecuta todas las operaciones
OpenPGP dentro de hardware. Un endpoint comprometido puede ver el plaintext.

Un archivo/alias ausente, inválido o incoherente impide reemplazo automático.
La importación es create-only y mantiene reservas durante la biometría. Un
resultado de escritura ambiguo conserva la clave necesaria para la posible
copia ya persistida. La recuperación manual de respaldos/rotación queda
pendiente; conservar el respaldo OpenPGP original fuera de la app.

Olvidar o reiniciar la vinculación P2P no elimina esta bóveda ni su clave.
WorkManager, la selección durable de vault/backend y las rondas posteriores
conservan sus fases pendientes. La revisión de seguridad independiente sigue
pausada.

## Verificación local

```bash
just verify-local-vault
just test-local-vault SERIAL_ADB
```

El primer comando prueba GnuPG/PGPainless con llaveros sintéticos aislados y
compila/linta Android. El segundo instala en el mismo paquete sin borrar datos
y ejecuta únicamente el contexto de pruebas de almacenamiento, con un
proveedor AEAD de pruebas separado. No valida hardware Keystore/biometría real.

Referencias de la dependencia:
- [PGPainless 2.0.4](https://github.com/pgpainless/pgpainless/releases/tag/2.0.4)
- [API PGPainless 2](https://pgpainless.readthedocs.io/en/latest/pgpainless-core/migration_2.0.html)

### Evidencia de esta entrega

- `just verify-local-vault`: ejecución final satisfactoria tras el ajuste de
  pantalla (1 min 27 s); 62 tests JVM
  en total (18 protocolo, 15 pairing, 23 app, 6 OpenPGP), sin fallos ni omitidos,
  junto con lint/build debug y compilación Kotlin release.
- `just test-local-vault R5CW11Z9WVM`: diez pruebas satisfactorias en Samsung,
  incluido el recorrido PGPainless sobre ART → AES-GCM de prueba → SQLite →
  reapertura → descifrado de accesos/notas. La biometría y Keystore reales
  requieren comprobación humana aparte; no se sustituyeron por fakes en producto.
- GnuPG 2.4.9 cifra/descifra con el mismo engine Kotlin en ambos sentidos, usando
  exclusivamente identidades sintéticas RSA y Ed25519/cv25519 de llaveros
  temporales aislados. Los exports del test JVM se capturan en memoria.
- Las pruebas detectaron y corrigieron la tabla `android_metadata` creada por
  Android, el modo 0660 aplicado por SQLiteOpenHelper al abrir/reabrir y la
  clasificación de errores de parsing. Las pruebas de bases corruptas/ajenas
  comparan bytes y sidecars previos; no se borraron ni recrearon.
- El hash SHA-256 del trust store normal del Samsung se conservó antes/después
  de la suite. Instalación mediante `install -r`, sin limpiar los datos.
- Tras reconectar USB se instalaron las APK finales y se repitieron las diez
  pruebas, todas satisfactorias (2,554 s). `am start -W` abrió `KEY_IMPORT`
  en arranque frío correcto (697 ms); la lectura de UI confirmó el título
  «Importar clave desde archivo» y el botón «Elegir archivo de clave».
  El hash del trust store normal continuó sin cambios. No se importaron claves
  reales ni se automatizaron contraseñas o biometría del usuario.
- Lint final: cero errores y 122 advertencias, incluidas recomendaciones KTX
  y condiciones de API necesarias para release pero redundantes en debug28.
  No se silenció la política de seguridad para ocultarlas.

La revisión de seguridad independiente sigue pausada. Estos resultados
funcionales no habilitan transferencia privada de producción ni certifican
la seguridad de toda la composición.

## Contenido de los elementos (2026-10-25)

- Los 9 tipos de Desktop (login, nota, personalizado, tarjeta, TOTP, identidad, Wi-Fi, licencia, clave SSH)
  se leen y muestran completos en la bóveda real; el editor sigue limitado a login y nota. Los campos
  secretos (contraseñas, número/CVV/PIN, secreto TOTP, clave SSH, clave de licencia, registros ocultos)
  salen ocultos y con el patrón de mostrar/copiar existente.
- El códec (`vault/EntryContent.kt`, sin dependencias de Android) es sin pérdida: conserva el texto exacto,
  el `totp` completo y el `history` del login (subárbol opaco que Android nunca edita). Un tipo o versión
  desconocidos, un campo ausente o uno extra en un tipo conocido dejan el elemento en solo lectura y nunca
  se guarda truncado.
- Contrato: `kryptopass-desktop/docs/sin-revisar/sync/formato-de-elementos-v1.md`. Vectores compartidos:
  `fixtures/content-vectors-v1.json`, verificados por `EntryContentVectorsTest` (decodificar, codificar y
  comparar árboles JSON).

## Editor de elementos (2026-10-25)

- El teléfono crea y edita **accesos, notas, tarjetas, TOTP, identidades, Wi-Fi, licencias y campos
  personalizados**. En **SSH** puede cambiar usuario, hosts y notas; la clave privada, la pública y la
  huella se derivan en Desktop. Un elemento nuevo lleva UUID aleatorio, revisión 0, carpeta raíz y se
  cifra con la clave por defecto (`DefaultKeyPreference`); el sobre guarda esa huella.
- Al editar se conservan sin tocar: carpeta, icono (salvo que se cambie), favorito, papelera, `history` del
  login y el TOTP si no se modifica. El guardado usa las cabezas Sync del elemento (compare-and-swap): si
  otro dispositivo lo cambió, aparece «Este elemento cambió en otro dispositivo. Recarga y vuelve a
  intentarlo.» y el borrador se mantiene; nunca se sobrescribe.
- Validación espejo de Desktop (`kp-core`: content, card, totp, identity, wifi, license, custom,
  ssh_key, vault_object): título no vacío y ≤512 bytes; notas y texto de nota ≤256 KiB, contenido ≤1 MiB;
  usuario/contraseña y sitios de acceso con los límites anteriores; tarjeta con 12–19 dígitos y caducidad
  válida; TOTP con Base32 canónico, 6/8 dígitos, periodo > 0, etiquetas y extensiones con los mismos
  límites; identidades y campos personalizados con IDs UUID canónicos y ≤100 filas; Wi-Fi con las reglas
  WEP/WPA/WPA3 de Desktop; licencias con producto y clave obligatorios.

## Logos de los sitios (2026-10-25)

- El teléfono descarga el favicon del primer sitio de cada acceso (ajuste «Mostrar logos de los sitios», activado
  por defecto) y lo muestra como icono automático; los iconos elegidos por el usuario no cambian. Nada de esto viaja
  por Sync. Se elige el icono de mayor tamaño real entre los declarados y `favicon.ico` (hasta 128 px, sin ampliar
  los pequeños), y se pinta en `SiteLogo`: sin tinte ni borde, con baldosa neutra y algo más pequeño si el bitmap
  es opaco o diminuto; los glifos de tipo conservan `KindBadge`.
  Detalle en `docs/entry-icons-sync-design.md` §5.
