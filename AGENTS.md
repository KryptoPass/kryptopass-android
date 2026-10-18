# Trabajo en KryptoPass Android

La aplicación activa está en `app/` y utiliza Kotlin + Compose. `reference-qt/`
es una referencia histórica, no el destino del backend actual.

## Backend y seguridad

- El usuario pidió explícitamente backend 100% Kotlin, sin Rust ni JNI.
  Reutilizar el contrato de bytes y vectores del núcleo Desktop, no su runtime.
  Excepción autorizada el 2026-10-18: permite el SDK WebRTC estándar con C++/JNI
  como dependencia. La lógica de la app permanece en Kotlin y no incorpora Rust.
- Leer `docs/p2p-implementation-plan.md` y `docs/android-security-progress.md`
  antes de ampliar el backend. La petición posterior del usuario adelanta esta
  base Android respecto al orden del plan original, que se conserva intacto.
- Conservar los cambios previos de UI; no sustituirlos por versiones antiguas.
  El estado de demostración no puede presentarse como una bóveda protegida.
- Implementación y tests se asignan por separado. Los revisores solo leen
  salvo asignación explícita de un nuevo rol de implementación.
- Usar bibliotecas de protocolo y primitivas criptográficas estándar.
  No implementar manualmente Noise, AES-GCM, HKDF o Ed25519.
- Ninguna identidad puede volverse confiable por parsing, descubrimiento,
  una bandera de UI o una confirmación remota sin aprobación humana local.
- No regenerar material privado cuando faltan claves o hay corrupción.
  No almacenar secretos en texto plano como fallback ni incluirlos en logs.
- No habilitar transferencia de claves OpenPGP de producción sin revisión
  independiente y autorización local vinculada a la operación concreta.

## Verificación

Petición vigente para la integración Desktop/emulador: mantener detenidos los
agentes de tests y seguridad hasta que el usuario indique reactivarlos. Solo
implementación y comprobaciones básicas de compilación/apertura; no presentar
este laboratorio como validado. Ver `docs/desktop-emulator-pairing.md`.

Usar las recetas de `justfile`. Las pruebas nuevas cubren el backend, no
restauran la antigua automatización de pantallas. No declarar validado el
Keystore o la biometría de un dispositivo por pasar tests con un fake JVM.
Registrar en el progreso los comandos, resultados y limitaciones reales.
No crear commits, publicar ni instalar en teléfonos sin solicitud del usuario.
