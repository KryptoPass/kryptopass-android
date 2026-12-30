# Iconos de entradas: almacenamiento estable, transportable y sincronizable

Estado: fases 1–4 implementadas (2026-10-24); fases 5–7 pendientes. Fecha: 2026-10-24.
Alcance: Desktop (Rust + Qt/QML) y Android (Kotlin + Compose) sobre el ledger firmado de `kp-sync`.

## 1. Situación actual

### 1.1 Desktop

**Modelo de dominio** (`kryptopass-desktop/crates/kp-core/src/domain/entry_icon.rs`):

- `EntryIcon` (l. 10-23): `#[serde(tag = "kind", rename_all = "camelCase", deny_unknown_fields)]` con tres variantes:
  - `Favicon { host }`: el host se valida con `valid_favicon_host` (l. 122-148). Solo acepta ASCII en minúsculas, exige un punto y rechaza `localhost`, `.local`, `.internal`, `.test`, `.invalid`, `.example`, `.onion` y `example.*`.
  - `Theme { name }`: cualquier `[A-Za-z0-9-]{1,128}` (l. 29-36). Son nombres de iconos de tema freedesktop/Kirigami. El selector ofrece 43 nombres en `kp-desktop/ui/qml/EntryIconWindow.qml:19`, y además existe `network-server`.
  - `Image { assetId: Uuid }`: apunta a una fila de `entry_icon_assets` (l. 19-22).
- `EntryIconAsset { id: Uuid, png: Vec<u8> }` (l. 43-99). `validate()` comprueba lo siguiente:
  - tamaño entre 45 B y `MAX_ENTRY_ICON_BYTES` = 512 KiB (l. 7);
  - firma PNG y `IHDR` con dimensiones de 1 a 256 px (`MAX_ENTRY_ICON_DIMENSION`, l. 8);
  - profundidad 8 y tipo de color 2 o 6, sin entrelazado (l. 71-74);
  - recorrido de chunks que rechaza `acTL` (APNG) y exige `IDAT` y un `IEND` final (l. 75-97).
  - **No verifica CRC ni usa una lista blanca de chunks.**
- `automatic_entry_icon` (l. 159-174): para un login toma `urls[0]` y aplica `favicon_for_url` (solo http/https, sin puerto, l. 150-157). Si el host es una IP literal usa `Theme{"network-server"}` (l. 179-190). Los demás tipos de entrada no tienen icono automático.
- `SecretMetadata.icon` y `Secret.icon` son `Option<EntryIcon>` (`kp-core/src/domain/mod.rs:247` y `:262`).
- **El favicon nunca es una elección del usuario.** En `kp-core/src/service.rs:346-360`, `Theme` e `Image` se conservan, mientras que `Favicon` o la ausencia de icono se recalculan con `automatic_entry_icon(&content)`. En la práctica, Favicon equivale a "automático, derivado de la URL".

**SQLite** (`kp-desktop/src/storage/schema.rs:70-100`, `SCHEMA_VERSION = 1` en l. 6; el código exige que la versión sea exactamente esa en l. 47):

- `entry_icon_assets(id TEXT PK, png BLOB CHECK length BETWEEN 45 AND 524288)` (l. 73-74). El identificador es un UUID aleatorio (`Uuid::new_v4()` en `infrastructure/entry_icons.rs:74-76`), **no un hash**. Dos imágenes iguales crean dos filas.
- `secrets.icon_theme`, `icon_favicon_host` y `icon_asset_id` (FK `ON DELETE RESTRICT`) (l. 91-93). Como mucho una de las tres columnas tiene valor; si no, se produce un error (`storage/icons.rs:12-30`). Se guardan en claro, igual que `title`.
- Escritura con `set_secret_icon` (`storage/icons.rs:43-61`), alta con `insert_icon_asset` (l. 32-41) y recolección de imágenes huérfanas con `collect_unused_icons` (l. 63-72).
- `read_icon_assets` (l. 74-107) limita el total a `MAX_BACKUP_PLAINTEXT_BYTES / 2`. Las copias de seguridad ya incluyen las imágenes (`backup/format/mod.rs:35-50, 89-123`).

**Carga de imágenes** (`infrastructure/entry_icons.rs:62-80` y `native/entry_icon_image.cpp`):

- La entrada admite como máximo 4 MiB, en formato PNG, JPEG o WebP, con un máximo de 4096 px y un solo fotograma (`decodeEntryIcon`, l. 19-35).
- `normalizeEntryIcon` (l. 75-89) convierte a sRGB, reduce a 256 px como máximo y copia los píxeles a un `QImage` RGBA8888 nuevo, lo que descarta los metadatos.
- `encodeEntryIcon` (l. 91-101) produce un PNG de 512 KiB como máximo.
- Al leer se vuelve a validar con `decodeEntryIcon(..., normalized=true)` (`native/entry_icons.cpp:170-173`). Es una buena base: **el productor recodifica y el consumidor solo valida**.

**Favicons** (`native/favicon_service.cpp`, `native/entry_icons.cpp:63-108`):

- Cada vez que se publica una instantánea, se precargan los favicons de **todos** los hosts de la bóveda (`ui_adapters/secrets_controller.rs:2236-2242`). No hay opción para desactivarlo.
- Primero pide `https://<host>/favicon.ico` (1 MiB como máximo). Si falla, pide `https://<host>/` (256 KiB) y analiza los `<link rel=icon>` (`favicon_service.cpp:60-93, 166, 232-260`). Usa User-Agent de Chrome, sin cookies, solo https y sin SVG (l. 85, 188-196). Hay un tiempo límite de 5 s y un reintento a los 60 s.
- La caché de disco es **PNG en claro** en `CacheLocation/favicons/<sha256(appId ‖ 0 ‖ host)>.png` (l. 270-278). El hash es de un dato público (host y appId), así que se invierte por diccionario. Revela en qué sitios tiene cuenta el usuario aunque la bóveda esté bloqueada, y además las peticiones exponen esos hosts al sitio y a quien observe la red (DNS/SNI).

**Sync actual** (`kp-desktop/src/vault_sync/mirror.rs`):

- La cabecera (l. 5-10) dice: "Folders, icons and links stay Desktop-only".
- `upsert_main` (l. 652-708) conserva el icono de Desktop al aplicar un cambio que viene del teléfono. Cuando crea un registro nuevo pone `icon: None` (l. 693), así que **un login creado en el teléfono no tiene favicon automático en Desktop** hasta que se edita.
- `RecordState` (l. 218-226) ya guarda un *digest* de carpeta. Es el patrón que se reutiliza aquí para el icono.
- Los registros del ledger que no se pueden descifrar o decodificar se saltan uno a uno (l. 367-369).

### 1.2 Android

- **La bóveda real no tiene ningún modelo de icono.** `LocalVaultEntry` (`app/.../vault/LocalVaultEntry.kt:17-35`) no tiene campo de icono. El codec estricto acepta solo `format, recordId, keyFingerprint, title, favorite, trashed, content` y el opcional `folder` (l. 63-66, 259). Cualquier otra clave lanza `invalid_vault_object` (l. 208). `decodeForSync` admite como máximo 8 claves (`require(seen.size < 8)`, l. 187).
- **Un objeto inválido rompe la apertura de toda la bóveda.** En `SyncedVaultRepository.kt:85-137`, la excepción de `decodeForSync` no se captura por registro, a diferencia de Desktop. Por eso **cualquier campo o registro nuevo exige actualizar primero el lector Android**.
- Además, Android reescribe el objeto completo al editar (`encode`, l. 80-...). Hoy perdería cualquier campo que no conozca.
- El presupuesto de apertura es `MAX_OPEN_PLAINTEXT_BYTES = 8 MiB` (`SyncedVaultRepository.kt:335`).
- La UI de vista previa (`ui/PreviewModels.kt:172`) define `EntryAppearance(icon, color, image, favicon)` con cadenas sueltas (`"kp-google"`, URL de favicon), solo para la demostración (`Components.kt:170-224`, `OrganizationScreens.kt:533-535`).

### 1.3 Límites de sync relevantes

- Objeto en claro: `MAX_VAULT_OBJECT_BYTES` = 1 MiB (`kp-core/src/vault_object.rs:20`) y `MAX_PLAINTEXT_BYTES` en Kotlin (`LocalVaultEntry.kt:62`).
- Revisión: `SYNC_MAX_CIPHERTEXT_BYTES` = 2 MiB.
- Lote: `SYNC_MAX_BATCH_BYTES` = 8 MiB y `SYNC_MAX_REVISIONS_PER_BATCH` = 32.
- Ledger: `SYNC_MAX_LEDGER_REVISIONS` = 10 000 y `SYNC_MAX_LEDGER_CIPHERTEXT_BYTES` = 64 MiB (`kp-sync/src/model.rs:25-37`). Los mismos valores están en `sync-core/.../Ledger.kt:87-96, 344-349, 418`.
- Cada revisión es `Write` o `Delete` sobre un `record_id` opaco de 16 bytes (`model.rs:44-90`).

## 2. Decisiones

1. **Representación canónica.** Hay tres casos:
   - sin campo `icon`: el icono es **automático**;
   - `theme`: icono integrado elegido por nombre;
   - `image`: imagen direccionada por contenido, `sha256` + `mediaType`.

   El favicon **no se transporta como elección**. Se deriva en cada lado de `content.urls[0]`, que ya viaja cifrado, con las mismas reglas que `favicon_for_url` y `valid_favicon_host`. Así no hay dos fuentes de verdad que puedan divergir: el host del favicon y la URL. El tipo `favicon` queda **reservado ya en los lectores** (con una instantánea opcional) para la fase 5.
2. **Dónde vive.**
   - La *referencia* va dentro del objeto cifrado `vault-object.v1`, como campo opcional `icon` que se omite cuando no hay icono.
   - Los *bytes* van en **revisiones de recurso separadas** del ledger (`org.kryptopass.vault-asset.v1`), cifradas a la misma clave primaria e inmutables. No se meten en línea porque cada edición del registro volvería a subir hasta 683 KiB en base64 y agotaría el ledger de 64 MiB.
3. **Deduplicación.** El `record_id` del recurso se deriva del hash, así que la misma imagen tiene el mismo id en todos los dispositivos.
4. **Producción frente a consumo.** Solo el productor decodifica formatos arbitrarios y recodifica. En el cable solo hay PNG normalizado, que el receptor valida de forma estricta y **nunca recodifica**, porque recodificar cambiaría el hash.
5. **Favicons.** El teléfono los descarga por sí mismo (ajuste activado por defecto, desactivable); ver §5. Sin logo se muestra el icono del tipo. Desktop no cambia en este diseño, pero ver §8.
6. **Cualquier lado puede ser la fuente de verdad.** El icono es parte del objeto, igual que el título. Lo manda quien edita el registro, con las reglas de conflicto que ya existen.

## 3. Formato en el cable

### 3.1 Campo `icon` en `org.kryptopass.vault-object.v1`

Es opcional. El orden de serialización es `format, recordId, keyFingerprint, title, favorite, trashed, folder?, icon?, content`. Si falta, el icono es automático, de modo que los objetos existentes no cambian ni un byte.

```json
"icon": {"kind": "theme", "name": "network-server"}
"icon": {"kind": "image", "sha256": "<64 hex minúsculas>", "mediaType": "image/png"}
"icon": {"kind": "favicon", "host": "github.com", "sha256": "<64 hex>"}
```

El tercer caso está reservado: los lectores lo aceptan desde la fase 1, pero ningún escritor lo emite hasta la fase 5. `sha256` es opcional.

Reglas:

- `theme.name`: `[a-z0-9-]{1,128}`, más estricto que hoy (en minúsculas). Desktop lo usa tal cual. Android lo traduce con una tabla compartida (los 43 nombres de `EntryIconWindow.qml:19` más `network-server`) a iconos Material. **Un nombre desconocido se conserva y se pinta el icono del tipo.**
- `image.mediaType`: solo `"image/png"` en la v1. El campo existe para ampliar a otros formatos en el futuro sin cambiar el formato del objeto.
- `favicon` (reservado): el receptor lo trata como **automático** (recalcula a partir de la URL e ignora `host` si no coincide). El `sha256` opcional apunta a una instantánea PNG que se usa solo para mostrarla.
- Un `kind` desconocido o claves desconocidas dentro de `icon` **no invalidan el objeto**:
  - Rust guarda el icono como `IconState::Unsupported` y no toca el icono de Desktop.
  - Kotlin marca la entrada como no editable (`contentSupported = false`, igual que con un contenido no soportado), para no perder el valor al reescribir.
  - El resto del objeto sigue siendo estricto.

**Rust** (`kp-core/src/vault_object.rs`):

- En `BorrowedVaultObject` (l. 78-91) se añade:

  ```rust
  #[serde(default, borrow)]
  icon: Option<&'a RawValue>,
  ```

  y se analiza aparte.
- Tipo de cable, separado de `EntryIcon` porque ese tipo usa `assetId` local:

  ```rust
  #[derive(Serialize, Deserialize)]
  #[serde(tag = "kind", rename_all = "camelCase", deny_unknown_fields)]
  pub enum VaultIcon {
      Theme { name: String },
      Image { sha256: String, #[serde(rename = "mediaType")] media_type: String },
      Favicon { host: String, #[serde(default, skip_serializing_if = "Option::is_none")] sha256: Option<String> },
  }
  pub enum IconState { Automatic, Known(VaultIcon), Unsupported }
  ```

- `VaultObject` gana `pub icon: IconState`. `encode_vault_object` (l. 104-...) escribe `"icon"` a mano después de `folder` y omite el campo si el estado es `Automatic`. Si el estado es `Unsupported`, no se puede codificar.

**Kotlin** (`LocalVaultEntry.kt`):

- Modelo:

  ```kotlin
  sealed interface VaultIcon {
      data class Theme(val name: String) : VaultIcon
      data class Image(val sha256: String, val mediaType: String) : VaultIcon
      data class Favicon(val host: String, val sha256: String?) : VaultIcon
      object Unsupported : VaultIcon
  }
  ```

- `LocalVaultEntry` gana `val icon: VaultIcon? = null` (con `null` el icono es automático), que hay que propagar en `withTrash` y `withFavorite` (l. 44-52).
- `REQUIRED_OBJECT_KEYS + "folder" + "icon"` en las l. 259 y 213. El límite de l. 187 pasa a `seen.size < 9`.
- `readIcon(JsonReader)` lee el objeto, admite como máximo 3 claves y aplica `require` por tipo. Un `kind` desconocido devuelve `Unsupported` tras `skipValue` de los campos restantes, y el JSON tiene que estar bien formado.
- `encode` escribe `icon` después de `folder`.

### 3.2 Recurso `org.kryptopass.vault-asset.v1`

Es un registro propio del ledger, cifrado OpenPGP a la clave primaria y escrito una sola vez:

```json
{"format":"org.kryptopass.vault-asset.v1","sha256":"<hex>","mediaType":"image/png",
 "width":64,"height":64,"data":"<base64 estándar con relleno>"}
```

- **`record_id` determinista y reconocible sin descifrar:**

  ```text
  id = SHA-256("org.kryptopass.vault-asset-id.v1\0" ‖ vault_id(16) ‖ sha256(32))[..16]
  ```

  Después se fijan la **versión 8** y la variante RFC 4122 (`uuid::Builder::from_custom_bytes`). Los registros de entradas son v4: `SecretId::new` (`kp-core/src/domain/mod.rs:44,60`), las copias de `mirror.rs:722-728` (`from_random_bytes`) y Android (`UUID.randomUUID`). Por eso la versión 8 identifica un recurso sin descifrarlo.
  - Contrapartida: quien vea los metadatos del ledger puede comprobar si una imagen concreta está en la bóveda. Solo los dispositivos emparejados ven esos metadatos, y ya tienen la clave, así que es aceptable.
- **Validación al recibir:**
  - `sha256(data) == sha256 == hash al que apunta el id`. Si no coincide, el recurso se ignora y no se propaga.
  - `width` y `height` coinciden con `IHDR`.
  - PNG estricto (§4).
  - Tope del objeto en claro: 768 KiB.
- **Límites:**
  - 512 KiB de PNG como máximo por recurso, igual que `MAX_ENTRY_ICON_BYTES`. Una imagen RGBA de 256×256 sin comprimir ocupa unos 263 KiB, así que el límite sobra.
  - En el ledger, como mucho 512 recursos y **16 MiB de texto cifrado sumando todos los recursos**, una cuarta parte del tope del ledger.
  - Si se supera, el emisor no sube la imagen y el objeto viaja sin `icon` (automático). Se registra el motivo con `reason=icon_budget` (ver `feedback-log-generously`).
- **Inmutabilidad:** un `Write` sobre un id que ya existe con otro contenido es inválido. Un `Delete` es la recolección de basura (§6).

## 4. Formatos admitidos y saneamiento

- **En el cable:** solo PNG con profundidad 8 y tipo de color 2 o 6, sin entrelazar, de 1 a 256 px, un solo fotograma y sin `acTL`.
- **Comprobaciones nuevas, en ambos lados:**
  - CRC de cada chunk;
  - lista blanca `IHDR, IDAT, IEND, sRGB, gAMA, pHYs`; cualquier otro chunk (`iCCP`, `tEXt`, `zTXt`, `iTXt`, `eXIf`...) se rechaza;
  - un único bloque contiguo de `IDAT`.
  - La lista se debe contrastar al implementar con la salida real del codificador PNG de Qt y de `Bitmap.compress`.
- **Rust:** se refuerza `EntryIconAsset::validate` (`entry_icon.rs:50-98`) y se mantiene además `valid_entry_icon` de Qt (`native/entry_icons.cpp:170-173`).
- **Productor Desktop:** sin cambios (`prepare_image` y `normalize_entry_icon`).
- **Productor Android:**
  - Selector de fotos del sistema, sin permiso de almacenamiento. Entrada de 4 MiB como máximo.
  - `ImageDecoder` con `setTargetSize` de 256 px como máximo, `ALLOCATOR_SOFTWARE`, primer fotograma y rechazo de imágenes animadas.
  - Se copian los píxeles a un `Bitmap` `ARGB_8888` nuevo y se ejecuta `compress(PNG, 100)`.
  - El resultado se valida con el mismo validador estricto antes de calcular el hash.
- **Consumidor Android:**
  - Primero el validador estricto. Después `BitmapFactory` con `inJustDecodeBounds` y luego la decodificación real.
  - Caché solo en memoria (LRU de 8 MiB). **No se escriben imágenes en claro a disco.**

## 5. Resolución de favicons sin filtrar datos de navegación

- **Android (decisión del usuario, 2026-10-25; sustituye el diseño anterior):** el teléfono descarga los favicons por sí mismo, como Desktop, y **nada viaja por Sync ni por el ledger**.
  - El host se calcula en local con la versión Kotlin de `favicon_for_url` y `valid_favicon_host` (`vault/Favicons.kt`, `FaviconRules`); una IP literal conserva el glifo `network-server` y no genera peticiones.
  - Ajuste «Mostrar logos de los sitios» (activado por defecto; apagarlo detiene las descargas y oculta los logos) y acción «Borrar logos descargados».
  - Primero pide la página (256 KiB) y reúne todos los `<link rel=icon|shortcut icon|apple-touch-icon[-precomposed]>` con sus `sizes`, más `https://<host>/favicon.ico` (1 MiB). Descarga como máximo los 3 mejores y decodifica cada uno: gana el de mayor tamaño real. A igualdad gana el icono normal. El de iPhone solo sustituye al normal si el normal mide menos de 32 px y el de iPhone al menos el doble, para no cambiar un logo transparente por un cuadrado opaco. En un `.ico` se usa el fotograma mayor (PNG extraído del directorio; si es BMP, lo resuelve el decodificador de la plataforma). Se guarda hasta 128 px y nunca se amplían los pequeños. Solo https, sin SVG, sin cookies, 5 s, máximo 3 redirecciones https.
  - El logo se pinta en `SiteLogo`, separado de `KindBadge`: sin tinte ni borde, con `FilterQuality.High`. Los bitmaps opacos y los diminutos llevan una baldosa neutra redondeada; los diminutos se dibujan más pequeños en vez de estirarse (tope de ampliación 4x), y los transparentes normales quedan sin fondo. Solo se recorta con esquinas suaves el bitmap opaco. Los glifos de tipo y los iconos de tema conservan `KindBadge`.
  - Caché en memoria (LRU) y en `noBackupFilesDir/favicons/<sha256(host)>.png` (versión v3; las cachés anteriores de 64 px o de la selección previa se borran al actualizar); reintento tras 60 s con espera creciente hasta 4 h; máximo 4 descargas a la vez, sin duplicar hosts.
  - Con «Exigir VPN» activo y sin poder verificarla no se descarga.
- **Fase 5 (opcional): instantánea desde Desktop.**
  - Al escribir un objeto que ya se iba a escribir por otro motivo, Desktop puede adjuntar `{"kind":"favicon","host":...,"sha256":...}` con el favicon que ya descargó, subido como recurso.
  - Así el teléfono ve el favicon sin hacer peticiones de red. No se generan revisiones solo para refrescar instantáneas, para evitar movimiento inútil en el ledger.

## 6. Conflictos, recolección de basura y casos borde

- **Conflictos.** El icono es parte del objeto, así que se aplican las reglas actuales sin cambios:
  - Si cambian ambos lados, gana Desktop y la versión del teléfono se guarda como copia con su icono (`mirror.rs:8-10, 719-728`).
  - En Android, un registro con varias cabezas es de solo lectura.
  - Mejora opcional: si se añade `RecordState.icon` (ver más abajo), el *mirror* puede hacer una fusión a tres bandas solo del icono. Si únicamente un lado cambió el icono y el otro cambió el contenido, se combinan sin crear una copia.
- **Recurso que falta:** se pinta el icono automático o el del tipo y se reintenta en la siguiente sincronización. Desktop no puede guardar un `icon_asset_id` sin su fila (FK), así que deja el icono que tenía y no avanza `RecordState.icon` hasta que llega el recurso.
- **Orden de escritura:** en el mismo lote, primero la revisión del recurso y después la del objeto. Antes de subir, el emisor comprueba si el id derivado ya tiene una cabeza `Write`. Si la tiene, no sube nada (deduplicación).
- **Recolección de basura:** solo Desktop marca con `Delete` los recursos que ninguna cabeza viva referencia en el ledger durante 7 días. Si un dispositivo todavía referencia el recurso y lo tiene, lo vuelve a escribir encima de la lápida. Como el contenido es inmutable y está direccionado por hash, esa resurrección es segura. Un recurso con lápida se trata como ausente.
- **`Unsupported`:** nunca se sobrescribe. Desktop conserva su icono y Android no permite editar la entrada.

## 7. Compatibilidad y migración

- **Objetos existentes:** sin `icon` son automáticos y sus bytes no cambian.
- **Lectores viejos:**
  - Desktop salta el registro (l. 367-369), así que se degrada sin romperse.
  - **Android viejo rompe la apertura completa** (§1.2). Por eso los lectores se publican primero (fase 1).
  - En Desktop, la escritura de iconos queda detrás de un interruptor interno hasta que el teléfono emparejado tenga la fase 1. Mientras el producto siga en fase de laboratorio, basta con actualizar los dos a la vez.
- **Bucles por registro:** tanto el *mirror* como la proyección de Android tienen que **excluir los ids v8 del bucle de entradas** y nunca intentar decodificarlos como `vault-object`.
- **Presupuesto de Android:** los recursos no cuentan en `MAX_OPEN_PLAINTEXT_BYTES`. Se descifran de forma perezosa al pintarlos: se calcula el id a partir del `sha256` y se busca su cabeza.
- **Migración de iconos de Desktop, sin cambiar el esquema SQLite:**
  - El *mirror* calcula SHA-256 de cada `entry_icon_assets.png` al vuelo. El volumen está acotado por `read_icon_assets` (`storage/icons.rs:74-107`).
  - Al recibir, se busca una fila con ese hash. Si no hay ninguna, se inserta con un UUID nuevo.
  - `RecordState` gana `#[serde(default)] icon: u64`, el digest del `icon` canónico enviado, igual que `folder` (l. 223-225).
  - En la primera ejecución tras la actualización, los registros con `Theme` o `Image` tienen un digest distinto de 0 y se vuelven a publicar una vez. Los automáticos (`Favicon` o `None`) no generan revisiones nuevas.
  - Como mejora posterior opcional, `SCHEMA_VERSION` 2 añadiría `entry_icon_assets.sha256 UNIQUE` y deduplicaría filas. Exige una ruta de migración, porque hoy `schema.rs:47` exige la versión exacta.
- **Corrección de paso:** al crear un registro que viene del teléfono, `upsert_main` debe poner `automatic_entry_icon(&content)` en lugar de `None` (l. 693).

## 8. Fuera de alcance, pero detectado en Desktop

- La caché de favicons está en claro en disco y su nombre se puede invertir (`favicon_service.cpp:270-278`). Se propone moverla a memoria o al almacén cifrado, o derivar el nombre con una clave de la bóveda, y borrarla al bloquear.
- No hay forma de desactivar la descarga de favicons, y la precarga de todos los hosts ocurre en cada instantánea (`secrets_controller.rs:2236-2242`). Se propone un ajuste "Descargar favicons" (activado o desactivado) por coherencia con Android.

## 9. Archivos que cambiarían

**Desktop (`kryptopass-desktop/crates/`):**

- `kp-core/src/vault_object.rs`: `VaultIcon` e `IconState`, el campo `icon` en `VaultObject` y `BorrowedVaultObject`, y la codificación y validación. *Lo está editando otra sesión ahora: hay que coordinarse.*
- `kp-core/src/vault_asset.rs` (nuevo): formato `vault-asset.v1`, codificación y decodificación, `asset_record_id(vault_id, sha256)` y `is_asset_record_id`.
- `kp-core/src/domain/entry_icon.rs`: reforzar `validate` (CRC y lista blanca), función de ayuda `sha256()` y nombres de tema en minúsculas.
- `kp-core/src/lib.rs`: exportaciones.
- `kp-core/src/ports.rs` y `kp-desktop/src/storage/{icons.rs,repository.rs}`: `list_icon_assets` y `find_icon_asset_by_sha256` (cálculo al vuelo).
- `kp-desktop/src/vault_sync/mirror.rs`: filtro de ids v8, `RecordState.icon`, asignación de `EntryIcon` ↔ `VaultIcon`, subida y bajada de recursos, `upsert_main` aplicando el icono con `replace_secret_with_icon` y el icono automático al insertar. *Lo está editando otra sesión ahora.*
- `kp-desktop/src/infrastructure/entry_icons.rs`: llamar a `valid_normalized_image` al recibir.
- Pruebas: `kp-core/tests/vault_object.rs`, `kp-core/tests/entry_icons.rs`, y fixtures compartidas en `kryptopass-android/fixtures/`. Se escriben en una sesión aparte, no en sesiones de corrección.

**Android (`kryptopass-android/app/src/main/java/org/kryptopass/android/`):**

- `vault/LocalVaultEntry.kt`: `VaultIcon`, el campo `icon`, el codec, el límite de claves y la propagación en `with*`. *Lo está editando otra sesión ahora.*
- `vault/VaultIconAsset.kt` (nuevo): codec del recurso, validador PNG estricto, normalizador con `ImageDecoder`, derivación del id y versión Kotlin de `favicon_for_url`.
- `vault/SyncedVaultRepository.kt`: excluir los ids v8 de la proyección, `readAsset(sha256)` perezoso y escritura del recurso antes del objeto.
- `vault/LocalVaultController.kt`: operaciones para cambiar el icono y caché LRU en memoria.
- UI: `ui/PreviewModels.kt` (sustituir `EntryAppearance` por `VaultIcon` en las entradas reales), `ui/Components.kt` (`KindBadge`), `ui/EditorScreens.kt` y `ui/OrganizationScreens.kt` (selector de tema y foto) y `ui/PreferencesScreens.kt` (opción de favicons).
- `sync-core`: sin cambios. El texto cifrado es opaco y solo hace falta buscar la cabeza por `record_id`.
- Documentación: `docs/vault-sync-real-v1.md` (formato del objeto y del recurso).

## 10. Plan ordenado

1. **Lectores y preservación (Rust y Kotlin):**
   - analizar `icon` (incluidos `favicon` y desconocidos);
   - codec de `vault-asset.v1` y derivación del id v8;
   - validador PNG reforzado;
   - excluir los ids v8 de los bucles;
   - Android conserva `icon` al editar.

   Desktop todavía no escribe nada. Esta fase se publica en los dos lados.
2. **Desktop escribe:**
   - el *mirror* emite `theme` e `image` y sube los recursos con deduplicación y presupuesto;
   - `RecordState.icon` hace la migración de una sola vez;
   - el interruptor interno se activa.
3. **Desktop aplica:**
   - `upsert_main` aplica el `icon` recibido, con resolución de recursos y estado pendiente;
   - icono automático al insertar.
4. **Android escribe:**
   - selector de tema con la tabla compartida y selector de foto con normalización;
   - subida del recurso y luego del objeto;
   - pintado real en las listas.
5. **Favicons:** opción en Android (desactivada por defecto) e instantáneas opcionales de Desktop con `kind: favicon`.
6. **Recolección de basura** de recursos en Desktop y, opcionalmente, fusión del icono a tres bandas y `SCHEMA_VERSION` 2 con índice por `sha256`.
7. **Endurecer la caché de favicons de Desktop** y añadir su ajuste (§8).
