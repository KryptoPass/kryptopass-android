<p align="center">
  <img src="docs/assets/kryptopass-logo.svg" width="104" height="104" alt="Logotipo de KryptoPass">
</p>

<h1 align="center">KryptoPass Android</h1>

<p align="center">
  <strong>Tus secretos, contigo.</strong><br>
  Una bóveda OpenPGP que vive en tu teléfono y se encuentra con tus dispositivos<br>
  sin entregar tus datos a una nube central.
</p>

<p align="center">
  <img src="https://img.shields.io/badge/Kotlin-2.x-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin">
  <img src="https://img.shields.io/badge/Android-6.0%2B-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android 6.0+">
  <img src="https://img.shields.io/badge/Licencia-GPL--3.0--or--later-blue?style=for-the-badge" alt="GPL-3.0-or-later">
  <img src="https://img.shields.io/badge/Estado-desarrollo%20temprano-orange?style=for-the-badge" alt="Desarrollo temprano">
  <a href="https://github.com/KryptoPass/kryptopass-android/releases"><img src="https://img.shields.io/badge/Descargar-pre--release-1b6ca8?style=for-the-badge" alt="Descargar pre-release"></a>
</p>

<p align="center">
  <img src="docs/screenshots/s23-vault.png" width="760" alt="Pantalla principal de KryptoPass Android">
</p>

<p align="center">
  <sub>Interfaz de referencia en un Samsung S23 Ultra · datos de ejemplo</sub>
</p>

> **Desarrollo temprano.** KryptoPass Android todavía no es una versión de
> producción ni una bóveda blindada. La bóveda local y los flujos P2P existen,
> pero mantienen puertas de seguridad, revisión independiente y validación en
> hardware pendientes. Algunas pantallas siguen siendo de demostración.

## La idea

La mayoría de los gestores de contraseñas te piden confiar en su nube. KryptoPass
propone lo contrario: **tu bóveda se queda en tus dispositivos**. Android e
Desktop se emparejan con una verificación visual de siete emojis, se autentican
con Noise y sincronizan credenciales cifradas cuando ambos están abiertos. Si no
hay red, no hay problema: la bóveda local sigue funcionando.

El resultado es una experiencia pensada para KDE: interfaz Compose limpia,
tema claro y oscuro, iconos Breeze y controles que explican lo que hacen antes de
tocar una clave.

## Lo que ya puedes ver

| Capacidad | Qué aporta |
|---|---|
| **Bóveda local** | OpenPGP con PGPainless y almacenamiento protegido con Android Keystore (AES-256-GCM). |
| **Pairing humano** | Noise XX, SAS de siete emojis y confianza persistente solo después de confirmar en ambos dispositivos. |
| **LAN e Internet** | Descubrimiento mDNS, WebRTC, señalización WSS, STUN/TURN y credenciales TURN efímeras. |
| **Reconexión** | Cambio de Wi-Fi, nueva dirección o reinicio sin repetir QR/SAS para identidades ya autorizadas. |
| **Sync de bóveda** | Ledger firmado, revisiones cifradas, conflictos visibles y nada de pérdidas silenciosas. |
| **Claves OpenPGP** | Transferencia Desktop → Android en debug con aprobación local, contraseña, biometría y recibo con desafío. |
| **Privacidad de red** | Con VPN, Internet sale solo por ella (comprobado candidato a candidato); «Solo por VPN» bloquea Internet sin VPN; «Red local con VPN» decide la LAN mientras hay VPN. La regla vive en el núcleo (`kp-net`). |
| **Interfaz** | Nueve tipos de entrada, TOTP, generador de contraseñas, bóveda por carpetas y pantallas de dispositivos. |

### Estado de madurez

| Área | Estado |
|---|---|
| Bóveda local OpenPGP / Keystore | Implementada; validación de hardware pendiente |
| Pairing LAN y reconexión | Implementado y probado manualmente |
| Internet / WSS / TURN | Implementado; quedan sesiones largas y selección automática |
| Sync de bóveda real | Implementado en builds debug; revisión independiente pendiente |
| Identidad OpenPGP Desktop → Android | Implementada en debug; revisión pendiente |
| Identidad OpenPGP Android → Desktop | Pendiente |
| Pantallas de demostración restantes | En migración |

### Próximos hitos

- Validar Keystore y biometría en hardware real.
- Cerrar la revisión independiente de Sync y de la transferencia de claves.
- Completar la transferencia de identidad OpenPGP Android → Desktop.
- Añadir firma de APK release y artefactos de producción.
- Terminar la migración de las pantallas que aún usan datos de ejemplo.

## Capturas

<p align="center">
  <img src="docs/screenshots/s23-new-entry.png" width="240" alt="Selector de tipo de elemento">
  <img src="docs/screenshots/s23-entry.png" width="240" alt="Detalle de un inicio de sesión">
  <img src="docs/screenshots/s23-note-editor.png" width="240" alt="Editor de notas">
</p>

<p align="center">
  <sub>Elige el tipo · detalle del elemento · editor de notas</sub>
</p>

<p align="center">
  <img src="docs/screenshots/s23-keys.png" width="240" alt="Llavero OpenPGP">
  <img src="docs/screenshots/s23-tools.png" width="240" alt="Herramientas">
  <img src="docs/screenshots/s23-settings-light.png" width="240" alt="Ajustes en modo claro">
</p>

<p align="center">
  <sub>Llavero · herramientas · ajustes</sub>
</p>

Las capturas son de la interfaz de referencia y pueden no coincidir con la
compilación actual. El conjunto completo está en
[`docs/screenshots/`](docs/screenshots/).

## Cómo se construye

KryptoPass Android está escrito en **Kotlin + Jetpack Compose**. La lógica de
seguridad vive fuera de la UI. Se está trasladando al núcleo Rust que comparte
con Desktop (`kryptopass-core`, a través de `kp-ffi` y UniFFI). El
emparejamiento (Noise XX, SAS, identidad del dispositivo y códec de sesión) ya
corre allí; el resto sigue en módulos Kotlin hasta su paso del plan. Las
dependencias nativas son esa librería y el SDK WebRTC.

```text
app/            → aplicación Android, UI Compose y laboratorio debug
core-ffi/       → núcleo Rust compartido (kp-ffi): .so y bindings de Kotlin
core-protocol/  → contrato Protobuf compartido con Desktop
peers/          → emparejamiento y sesión sobre el núcleo Rust; señalización LAN
device-core/    → directorio y sesión de dispositivos
openpgp-core/   → API OpenPGP local
keyring-core/   → operaciones tipadas sobre el llavero
sync-core/      → ledger firmado, reconciliación y Sync
reference-qt/   → implementación Qt/QML histórica, sin desarrollo activo
docs/           → protocolo, amenazas, evidencias y guías
```

## Compilar

### Requisitos

- JDK 17.
- Android SDK con `compileSdk`/`targetSdk` 37 (`minSdk` 30).
- Python 3 y GnuPG para la fixture sintética de las builds debug.
- [just](https://github.com/casey/just) (recomendado).
- Gradle Wrapper incluido en el repositorio.

Configura el SDK en `local.properties` o mediante `ANDROID_HOME`:

```properties
sdk.dir=/ruta/a/Android/Sdk
```

### Comandos habituales

| Comando | Descripción |
|---|---|
| `just build` | Compila el APK debug. |
| `just check` | Ejecuta lint de Android. |
| `just check-protocol` | Compila y comprueba el contrato Kotlin/Protobuf. |
| `just test-backend` | Ejecuta las suites JVM del backend. |
| `just verify-sync` | Checks, tests, lint y APKs de debug. |
| `just preview SERIAL` | Compila, instala y abre la app en un dispositivo. |

APK debug: `app/build/outputs/apk/debug/app-debug.apk`.

La variante debug usa el paquete `org.kryptopass.android.preview`, incluye el
laboratorio P2P y genera una fixture OpenPGP sintética local. **No uses esa
build con secretos reales.** La fixture no se versiona; puedes compartirla entre
builds debug con `KP_SYNTHETIC_FIXTURE_DIR`.

La variante release todavía no tiene configuración de firma: `assembleRelease`
no produce un APK listo para distribuir.

## Descargar

Las compilaciones se publican en
[GitHub Releases](https://github.com/KryptoPass/kryptopass-android/releases)
**solo cuando se empuja manualmente una etiqueta `vX.Y.Z`**. Ningún commit ni
push a `main` crea una release.

El [workflow de release](.github/workflows/release.yml) compila un APK debug,
publica su SHA-256 y marca la versión como pre-release. Es un artefacto de
desarrollo, no una compilación de producción. Antes de instalar:

```bash
sha256sum -c app-debug.apk.sha256
```

El proceso completo, incluidas las recomendaciones para firmar etiquetas y las
comprobaciones de seguridad del workflow, está en
[docs/releasing.md](docs/releasing.md). No hay un workflow de verificación en
cada push o pull request: la verificación se hace localmente con las recetas de
`just`.

## Changelog

Los cambios notables se documentan en [CHANGELOG.md](CHANGELOG.md). Las
versiones publicadas se etiquetan como `vX.Y.Z`; el changelog se actualiza antes
de crear la etiqueta.

## Documentación

- [Cobertura actual de la UI Android](docs/UI_COVERAGE.md)
- [Análisis de UI/UX y mejoras del 2026-10-25](docs/android-ui-ux-review-2026-10-25.md)
- [Plan P2P](docs/p2p-implementation-plan.md)
- [Progreso del backend de seguridad](docs/android-security-progress.md)
- [Fronteras de seguridad](docs/android-security-foundation.md)
- [Contrato de protocolo](docs/protocol-v1.md)
- [Flujo de provisión de claves](docs/key-provisioning-flow.md)
- [Sync de la bóveda real](docs/vault-sync-real-v1.md)
- [Política de privacidad de red](docs/network-privacy-policy-v1.md)
- [Recuperación de conexión](docs/connection-recovery-v1.md)
- [Transporte por Internet](docs/internet-transport-v1.md)
- [Credenciales TURN](docs/turn-credentials-v1.md)
- [Probar Desktop con el emulador](docs/desktop-emulator-pairing.md)
- [Publicar una versión](docs/releasing.md)
- [Guía para agentes](AGENTS.md)

## Contribuir

Lee [CONTRIBUTING.md](CONTRIBUTING.md). Los cambios de seguridad, pairing,
criptografía o transporte necesitan revisión independiente y pruebas en
dispositivo cuando corresponda. No publiques claves privadas, contraseñas,
contenido de la bóveda ni tokens en issues, logs o pull requests.

## Seguridad

Para vulnerabilidades usa el aviso privado de GitHub descrito en
[SECURITY.md](SECURITY.md). No abras un issue público con detalles explotables.

## Licencia

GPL-3.0-or-later. Consulta [COPYING](COPYING). Los iconos Breeze y Material
conservan sus licencias; consulta [icons/README.md](icons/README.md).
