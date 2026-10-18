# KryptoPass Android

La aplicación activa usa **Kotlin + Jetpack Compose**. La implementación Qt
anterior se conserva en `reference-qt/` como referencia histórica.

La UI actual utiliza datos ficticios y ediciones en memoria. El backend de
seguridad se está construyendo por módulos; la existencia de sus interfaces
no convierte las pantallas de demostración en una bóveda protegida.

## Backend Kotlin

El backend y la lógica de aplicación están escritos en Kotlin, sin Rust.
El usuario autorizó el SDK WebRTC nativo C++/JNI como dependencia el 2026-10-18.
`core-protocol/`
comparte el contrato Protobuf y vectores con Desktop, genera modelos Kotlin
y contiene validación acotada y helpers canónicos. `app/.../security/`
integra las APIs de seguridad de Android, separadas de Compose.

- [Plan completo P2P](docs/p2p-implementation-plan.md).
- [Progreso y resultados de seguridad Android](docs/android-security-progress.md).
- [Contrato de bytes y límites del protocolo](docs/protocol-v1.md).
- [Fronteras y requisitos de seguridad](docs/android-security-foundation.md).
- [Guía para continuar](AGENTS.md).
- [Probar Desktop con el emulador](docs/desktop-emulator-pairing.md).
- [Transporte LAN WebRTC y descubrimiento](docs/lan-transport-v1.md).

El pairing operativo, el transporte de red, OpenPGP y la sincronización de
una bóveda real tienen sus propias puertas de integración y seguridad.

## Compilar y verificar

Se utilizan el Gradle Wrapper, JDK 17 y Android SDK configurado mediante
`local.properties` o el entorno. Las versiones están fijadas en el catálogo
`gradle/libs.versions.toml`; minSdk 23 y target/compileSdk 37.

```bash
just build              # APK Compose debug
just check              # Android lint
just check-protocol     # compilación y tests del contrato Kotlin
just test-security      # contrato y tests JVM del backend Android
just verify-security    # contrato, tests, lint y APK
just preview SERIAL     # compilar, instalar y abrir en el dispositivo elegido
```

APK: `app/build/outputs/apk/debug/app-debug.apk`.
La variante debug usa `org.kryptopass.android.preview`.
Los tests nuevos validan el backend; no restauran la antigua automatización de UI.
Las pruebas con fakes JVM no certifican hardware Keystore ni biometría real.
El adapter de almacenamiento seguro requiere API 27+; en API 23–26 devuelve
no disponible. Consultar las fronteras de seguridad antes de integrarlo en UI.

Código GPL-3.0-or-later; las dependencias y referencias conservan sus propias
licencias. Consultar `COPYING` e `icons/README.md`.
