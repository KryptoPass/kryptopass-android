# Changelog

Todos los cambios notables de KryptoPass Android se documentan aquí. El formato
sigue [Keep a Changelog](https://keepachangelog.com/es-ES/1.1.0/) y el proyecto
usa versiones `vX.Y.Z` para las publicaciones.

## [No publicado]

### Añadido

- Bóveda local OpenPGP con PGPainless y almacenamiento cifrado mediante Android
  Keystore (AES-256-GCM, autenticación biométrica por operación).
- Llavero tipado con inspección, generación, edición, revocación y exportación
  de claves.
- Sync de la bóveda real Desktop ↔ Android con ledger firmado, revisiones
  cifradas, migración de credenciales locales y copia de conflictos.
- Transferencia de la identidad OpenPGP de la bóveda Desktop → Android en builds
  debug, con aprobación en ambos extremos, contraseña, biometría y recibo.
- Pairing LAN e Internet con Noise XX, SAS de siete emojis, WebRTC, mDNS,
  señalización WSS y TURN con credenciales efímeras.
- Recuperación de sesiones autorizadas tras cambio de red, nueva dirección o
  reinicio, sin regenerar identidades ni confianza.
- Gestión de dispositivos con pantalla completa, controles de privacidad en
  línea, reconexión y eliminación explícita.
- Política de privacidad de red con modo «Seguir sistema» y «Exigir VPN».
- Interfaz Compose con tema claro/oscuro, iconos Breeze, nueve tipos de entrada,
  TOTP, generador de contraseñas y editor de notas.
- Flujo de release por etiqueta `vX.Y.Z` con GitHub Actions fijadas por SHA,
  permisos mínimos, APK debug y SHA-256 publicado.

### Cambiado

- Los filtros de carpetas de la bóveda comparan la ruta exacta.
- El progreso de Sync se mantiene preciso entre rondas y recargas de la bóveda.
- La verificación de emojis se rediseñó con una vista previa más clara.
- La app activa es Kotlin + Compose; la implementación Qt queda archivada en
  `reference-qt/` como referencia histórica.

### Seguridad

- Ninguna identidad se vuelve confiable por descubrimiento, QR, una bandera de
  UI o una confirmación remota: hace falta aprobación humana local.
- Las claves no se regeneran ante pérdida o corrupción; el material privado no
  se guarda en texto plano ni aparece en logs.
- Las fixtures OpenPGP sintéticas se generan localmente y no se versionan.
- El workflow de release no se ejecuta en pull requests ni en cada commit, no
  usa `pull_request_target` y fija las acciones por commit completo.

### Pendiente

- Validación de Keystore y biometría en hardware real.
- Revisión independiente de Sync y de la transferencia de claves.
- Transferencia de identidad OpenPGP Android → Desktop.
- Firma de APK release y publicación de artefactos de producción.
- Migración de las pantallas que todavía usan datos de ejemplo.

## Historial de versiones

Aún no hay versiones públicas. La primera etiqueta `vX.Y.Z` se documentará aquí
antes de publicar la release.
