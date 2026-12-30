# Contribuir a KryptoPass Android

Gracias por querer mejorar KryptoPass Android. Este repositorio contiene la app
Android activa, escrita en **Kotlin + Jetpack Compose**. La implementación Qt
anterior se conserva en `workspace/reference-qt/` como referencia histórica y no recibe
funcionalidad nueva.

## Antes de empezar

- Lee [AGENTS.md](AGENTS.md) y las [fronteras de seguridad](workspace/docs/android-security-foundation.md).
- Revisa el [plan P2P](workspace/docs/p2p-implementation-plan.md) y el
  [estado del backend de seguridad](workspace/docs/android-security-progress.md).
- No reemplaces pantallas o cambios de UI existentes por versiones antiguas.
- Para cambios sensibles, abre primero una propuesta que describa el modelo de
  amenazas y la frontera de confianza que se va a tocar.

## Entorno

Requisitos:

- JDK 17.
- Android SDK con `compileSdk`/`targetSdk` 37 (`minSdk` 30).
- Python 3 y GnuPG para la fixture sintética de debug.
- [just](https://github.com/casey/just) (recomendado).

Configura el SDK en `local.properties` o mediante `ANDROID_HOME` y comprueba el
entorno:

```bash
just build
just check
just check-protocol
```

APK debug: `app/build/outputs/apk/debug/app-debug.apk`.

## Estilo y arquitectura

- La app y su lógica de seguridad se escriben en **Kotlin**. No añadas Rust,
  JNI ni un runtime nativo propio; el SDK WebRTC es la única dependencia nativa
  autorizada.
- Usa bibliotecas estándar para Noise, AES-GCM, HKDF, Ed25519 y OpenPGP. No
  implementes primitivas criptográficas a mano.
- Mantén la criptografía y el almacenamiento fuera de Compose. La UI no recibe
  material privado sin protección.
- Conserva los contratos y vectores compartidos con Desktop. Si cambias el
  protocolo, actualiza `core-protocol/` y su hash.
- No introduzcas dependencias nuevas sin justificar la necesidad, la licencia y
  el impacto en el tamaño o la superficie de ataque.
- Sigue el estilo Kotlin del código existente y evita cambios de formato
  masivos no relacionados.

## Seguridad

- Ninguna identidad puede volverse confiable por descubrimiento, parsing, un QR,
  una bandera de UI o una confirmación remota. La aprobación humana local es
  obligatoria.
- No regeneres material privado cuando faltan claves o hay corrupción. No
  guardes secretos en texto plano como fallback.
- No incluyas claves privadas, contraseñas, contenido de la bóveda, tokens TURN
  ni SDP completos en logs, capturas, issues o commits.
- Las fixtures OpenPGP sintéticas se generan localmente. No las versiones; usa
  `KP_SYNTHETIC_FIXTURE_DIR` para compartirlas entre builds debug.
- Un cambio en pairing, transporte, Sync, Keystore, biometría o transferencia
  de claves necesita revisión independiente y pruebas en dispositivo cuando
  corresponda.
- No habilites transferencia de claves OpenPGP de producción ni firmas release
  sin la autorización y revisión exigidas.

## Flujo de trabajo

1. Crea una rama descriptiva.
2. Haz cambios pequeños y revisables.
3. Ejecuta las recetas de `just` que cubran el área tocada. Indica en el pull
   request qué se ejecutó y qué no pudo probarse en hardware real.
4. Actualiza la documentación y `CHANGELOG.md` si el cambio es visible.
5. Abre un pull request explicando el problema, la solución, el impacto de
   seguridad y las limitaciones.

No hay un workflow de verificación en cada push o pull request. La verificación
se hace localmente. El único workflow remoto publica una pre-release cuando se
empuja manualmente una etiqueta `vX.Y.Z`; consulta
[workspace/docs/releasing.md](workspace/docs/releasing.md).

## Licencia

Al contribuir aceptas que tu aporte se distribuya bajo
**GPL-3.0-or-later**, salvo que un archivo indique otra licencia compatible.
Consulta [COPYING](COPYING) e [workspace/icons/README.md](workspace/icons/README.md).
