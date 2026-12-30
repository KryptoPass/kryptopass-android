# Base de seguridad Android: contrato y fronteras

Esta entrega prepara el backend Kotlin de la app Compose. El estado de UI de
demostración sigue separado del almacenamiento seguro. No se conecta una
bóveda real ni se concede confianza a dispositivos desde las pantallas actuales.
El avance y la evidencia de ejecución están en
[android-security-progress.md](android-security-progress.md).

## Responsabilidades

Actualización: existe un [laboratorio debug Desktop/emulador](desktop-emulator-pairing.md)
con perfil separado y Torann incluido únicamente en debug. Su aceptación por
tests/revisión está pendiente por petición del usuario; el backend de producción
continúa no disponible. Las referencias a Noise test-only de este documento
describen la base anterior.

```text
Compose (datos de demostración)
        │ futura integración mediante servicios
KryptoPassApplication / graph lazy
        ├─ core-protocol: Protobuf Kotlin, validación, secuencia y bytes canónicos
        ├─ seguridad Android: protección local de material privado y operación autenticada
        └─ pairing: no disponible hasta integrar y validar el motor completo
```

No hay Rust embebido, JNI ni una implementación manual de Noise. Los DTO
Protobuf se generan en Kotlin mediante [Wire](https://square.github.io/wire/).
El esquema copiado de Desktop tiene un hash comprobado en `check`. En esta
entrega también se cotejaron los hashes de los fixtures con Desktop; cambiar
el formato exige actualizar el contrato compartido de forma explícita.

## Protocolo

El contrato normativo sigue siendo `org.kryptopass.protocol.v1`. Deben coincidir
versiones, números de campos, IDs, semántica unsigned, límites, canales y orden
por dirección. Los helpers de contexto, prueba de identidad y SAS reproducen
los bytes definidos por Desktop. Protobuf no constituye una codificación
canónica para firmas y un mensaje bien formado no autentica a su emisor.
Las codificaciones y los límites están detallados en
[protocol-v1.md](protocol-v1.md).

Los modelos wire contienen campos sensibles, incluida la invitación fuera de
banda. No deben registrarse ni pasarse a una UI como estado de confianza.
Los wrappers y errores del backend deben redactar esos datos. Las transferencias
OpenPGP y la sincronización permanecen inactivas en esta entrega.

## Almacenamiento local

Android Keystore protege una clave de envoltura AES-256-GCM. Las operaciones
sensibles se vinculan a un Cipher concreto para autenticación mediante
BiometricPrompt; no se acepta una bandera `authenticated=true`. La verificación
del hardware y la política de autenticación también se aplican al cargar una
clave existente. Si no se cumplen, se devuelve un error explícito.

El APK conserva minSdk 23. En esta primera implementación, el adapter de
archivos seguros exige API 27+ para abrir sus locks con `O_NOFOLLOW` y
`O_CLOEXEC` mediante las APIs públicas usadas. En API 23–26 devuelve
`BACKEND_UNAVAILABLE`; no crea archivos ni claves como alternativa. Superar
esa versión mínima tampoco garantiza disponer de hardware y biometría válidos.

Las llamadas de almacenamiento son síncronas y deben ejecutarse fuera del
hilo principal. Tras preparar una operación se entrega su `CryptoObject` al
prompt biométrico; el resultado debe devolver el mismo Cipher. Cancelar exige
cancelar el prompt y cerrar la operación pendiente. El adapter no puede revocar
un `CryptoObject` que ya se entregó al sistema. Una preparación de escritura
exitosa transfiere la propiedad de `SecretBytes` a la operación; esta lo borra
al completarse o cerrarse. Si la preparación falla, sigue siendo del llamador.

Los registros cifrados se escriben en el directorio privado de no-backup,
con escritura atómica, versión, tamaños acotados y AAD que identifica el perfil
y el propósito. Crear y cargar son operaciones distintas: perder una clave,
corromper un registro o invalidar la biometría no genera una identidad nueva.
No hay fallback a material privado sin cifrar. El diseño sigue las APIs de
[Android Keystore](https://developer.android.com/privacy-and-security/keystore)
y [BiometricPrompt](https://developer.android.com/identity/sign-in/biometric-auth).

La limpieza de arrays propios reduce su vida útil; JVM, GC y proveedores
criptográficos pueden conservar otras copias. No se promete borrado completo
de memoria. La autenticación por uso protege material privado local, no la
recepción futura de revisiones ya cifradas mientras la bóveda está bloqueada.

Las reglas de extracción deben excluir explícitamente todos los dominios de
datos para cloud y transferencia entre dispositivos, además de `allowBackup=false`.
Android documenta que esa bandera aislada puede no impedir D2D en algunos
fabricantes: [Auto Backup](https://developer.android.com/identity/data/autobackup).

## Evaluación de Noise Kotlin

La suite exigida es `Noise_XX_25519_AESGCM_SHA256`. La evaluación inicial
descarta `sander/noise-kotlin` por ofrecer ChaChaPoly, y `trancee/noise-protocol`
por su requisito JVM 21 frente al proyecto actual. No se cambia la suite para
acomodar una biblioteca.

Se evalúa [Torann 0.3.1](https://github.com/stonygrey/torann/tree/v0.3.1/kotlin/torann),
MIT, tag `8697fdbf0100a17d5935c0f21ac65c5a01321b82`, publicada en Maven Central.
Es Kotlin, declara la suite necesaria y Android API 33+. Su dependencia se
limita a tests de interoperabilidad JVM: se comparan mensajes XX y hash final
contra los literales producidos por Snow. La app mantiene minSdk 23. El
repositorio es reciente (agosto de 2026); no se ha acreditado una auditoría
independiente. Pasar un vector no basta para aprobar su uso en producción.

Fuentes de selección: [sander/noise-kotlin](https://github.com/sander/noise-kotlin),
[trancee/noise-protocol](https://github.com/trancee/noise-protocol),
[API de Torann](https://github.com/stonygrey/torann/blob/v0.3.1/readme/torann-api.md),
[especificación Noise](https://noiseprotocol.org/noise.html).

## Puertas pendientes para pairing real

Hace falta integrar una implementación Noise aprobada, posesión Ed25519,
máquina de estados, aprobación local vinculada a la sesión, confirmación
remota autenticada, invitaciones de un solo uso y trust store transaccional.
Después vendrán transporte, descubrimiento y UI con siete emojis y nombres.
La representación SAS tiene 42 bits y su comparación es probabilística.

El fingerprint y la clave OpenPGP del usuario son distintos de la identidad
del dispositivo. Importar o transferir una clave privada será una operación
independiente con autorización local, comprobación de fingerprint y revisión
de seguridad. La revocación P2P no revoca copias privadas ya entregadas.

## Verificación

`just verify-security` agrupa contrato, tests JVM, Android lint y APK. Los
resultados concretos se registran en el progreso. Fakes de Keystore y tests
en JDK no prueban hardware, autenticación biométrica, invalidación por cambio
de credenciales ni comportamiento del proveedor en un dispositivo Android.
