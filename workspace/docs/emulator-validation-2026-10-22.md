# Pruebas en emulador — 2026-10-22

## Entorno y alcance

Android API36 x86_64, AVD `kryptopass-ui-api36`, serial `emulator-5580`.
Instancia temporal con `-read-only -no-snapshot-load -no-snapshot-save`, sin
modificar la imagen base ni instalar en el Samsung. Las pruebas usan perfiles,
namespaces SQLite e identidades sintéticas independientes de la bóveda normal.
No se modificaron VPN, firewall ni servicios públicos.

La suite completa se ejecuta con:

```bash
PATH="$HOME/Android/Sdk/platform-tools:$PATH" just test-emulator emulator-5580
```

La receta exige un serial de emulador y `ro.kernel.qemu=1`, instala ambas APK
con `install -r` y ejecuta todos los casos instrumentados. No utiliza
`connectedDebugAndroidTest`, desinstalación ni `pm clear`. Comprueba el resultado
JUnit porque `am instrument` puede devolver exit0 incluso si hay fallos.

## Resultado Android

**57/57 aprobados, cero fallos**, en 6,744 s de ejecución instrumentada:

| Suite | Casos |
| --- | ---: |
| BootstrapInputTest | 3 |
| DebugNetworkPrivacyPolicyTest | 7 |
| InternetBootstrapTest | 6 |
| PairingCoreRuntimeTest | 1 |
| PairingLabActivityLaunchTest | 1 |
| ReconnectTrustRequirementTest | 2 |
| RecoveryMetadataStoreTest | 5 |
| TurnCredentialClientTest | 7 |
| WebRtcSdpPolicyTest | 7 |
| SyncLedgerStorageTest | 7 |
| SyncTwoNodeIntegrationTest | 1 |
| LocalVaultStorageTest | 10 |

`MainActivity` también abrió después de un `force-stop` con `Status: ok`.
El buffer de crashes del emulador permaneció vacío. Esto acredita arranque,
no una inspección visual exhaustiva de las pantallas.

### Nuevos recorridos

- `PairingCoreRuntimeTest`: motor Kotlin y proveedor Noise en ART, dos identidades
  sintéticas, mismo SAS, decisiones humanas simuladas independientes y ausencia
  de confianza antes del intercambio final autenticado. Usa el trust store
  SQLite debug real, lo vuelve a abrir, reconecta con pinning sin SAS, comprueba
  rechazo al olvidar un peer e intercambia ping/pong/cierre cifrados. El segundo
  participante es un fixture del test sobre transporte en memoria.
- `SyncTwoNodeIntegrationTest`: dos stores SQLite Android aislados, ciphertext
  PGPainless real generado con una clave ECC sintética y revisiones Ed25519.
  Conserva ambas ediciones offline, exige resolución explícita, preserva un
  conflicto entre borrado y edición, resuelve con tombstone y rechaza la
  resurrección por replay de ancestros. Verifica reintentos idempotentes,
  descifrado del contenido transferido y estado tras reabrir ambos stores.
  La reconciliación pasa por el codec; no utiliza sockets ni WebRTC.

## Fallo descubierto y corrección

El ensayo de ping cifrado con nonce `0x4b50544c` encontró un defecto real en
`SessionCodec.preflightPayload`: los selectores internos para validar puerto
de reconexión y nonce compartían el valor `3`. El `when` aplicaba el límite de
puerto 65535 a los nonces, rechazando identificadores de latido válidos.

Los selectores ahora son distintos. No cambian tags Protobuf, mensajes,
versiones, firmas ni representación canónica. `SessionControlCodecTest`
comprueba typed encode/decode y encodePayload con nonces 1, 65535, 65536,
`0x4b50544c`, `Long.MAX_VALUE`, `Long.MIN_VALUE` y -1, conservando sus bits
uint64. Cero sigue rechazado. También conserva límites de puerto y motivos
de cierre válidos. El recorrido ART completo pasa después de corregirlo.

La antigua tarea `desktopInteropTest` incluía una clase inexistente y podía
terminar `NO-SOURCE`. Ahora selecciona el test con un filtro que falla si no
encuentra casos. Se añadió `RustDesktopInteropTest`: ejecuta el host Rust real
por loopback, compara índices/emojis/nombres del SAS, aprueba ambos lados,
comprueba las identidades fijadas, rechaza un peer desconocido antes de enviar
y reconecta sin SAS. Sus perfiles/procesos son temporales y acotados.

## Comprobaciones complementarias

Las recetas `test-backend`, `verify-sync`, `verify-sync-interop` y
`test-desktop-pairing <host>` permiten repetir los checks JVM, lint, compilación
y puentes sintéticos Rust/Kotlin. `test-backend` y los tests explícitos de
interoperabilidad fuerzan ejecución, aunque existan resultados de Gradle.
Los resultados finales se registran también en
[android-security-progress.md](android-security-progress.md).

- `just test-backend`: **105 aprobados** (core-protocol 26, pairing-lab 15,
  openpgp-core 6, app 37, sync-core 21); cero fallos. Tres opt-in de Rust se
  omiten deliberadamente en la suite normal y se ejecutan abajo.
- `just verify-sync-interop`: **3/3 aprobados**, cero omitidos.
- `just test-desktop-pairing <host>`: **1/1 aprobado**, cero omitidos. Host Rust
  compilado en esta ejecución; la receta separada permite probarlo sin competir
  con builds Desktop paralelos. En total, **109 casos JVM ejecutados**.
- `just verify-sync`: **BUILD SUCCESSFUL**, APK debug/test, compilación Kotlin
  release y lint. El gate de lint terminó con **0 errores y 130 advertencias**
  en el proyecto; no se presenta como un proyecto sin advertencias.

Logs locales de esta ejecución: `/tmp/kryptopass-emulator-all-final.log`,
`/tmp/kryptopass-emulator-backend-final.log`,
`/tmp/kryptopass-emulator-sync-interop-final.log`,
`/tmp/kryptopass-emulator-pairing-interop-final.log` y
`/tmp/kryptopass-emulator-final-gate.log`. Los informes JUnit JVM permanecen
en `build/test-results/` de cada módulo. Los archivos de `/tmp` son temporales.

## Límites

- Solo API36/x86_64: no acredita compatibilidad en todos los Android/ABI.
- Las políticas de red se prueban con estados y rutas sintéticos. No se ensayó
  un cambio físico Wi-Fi/datos/VPN, un TURN público ni descubrimiento multicast
  entre redes en esta ejecución.
- El parser de invitaciones está cubierto; no se prueba la cámara ni el escaneo
  físico del QR.
- La bóveda usa cifrado OpenPGP real, pero su AEAD de pruebas no acredita
  biometría ni respaldo hardware del Keystore de un teléfono.
- Sync conserva datos al reabrir stores dentro del test; no se ejecutó una
  transferencia de credenciales de usuario entre procesos Desktop/Android.
  Faltan negociación de bóveda/autores, dispatcher Sync sobre Noise e integración
  transaccional con las bóvedas de las apps. Tampoco existe Worker de Sync.
- No se transfirieron claves privadas reales ni se reactivó la revisión
  independiente de seguridad.
