# Publicar una versión de Android

Este repositorio **no ejecuta un workflow de verificación en cada push ni en
pull requests**. El único workflow remoto es
[`.github/workflows/release.yml`](../../.github/workflows/release.yml), y solo se
dispara cuando se empuja manualmente una etiqueta `vX.Y.Z`.

Un commit suelto, un push a `main` o un pull request no crean releases.

## Antes de etiquetar

1. Actualiza `versionCode` y `versionName` en `app/build.gradle.kts`.
2. Actualiza [CHANGELOG.md](../../CHANGELOG.md) con los cambios de la versión.
3. Ejecuta la verificación local que corresponda al alcance:

   ```bash
   just verify-sync
   ```

   Para cambios de protocolo, red o bóveda, añade las recetas específicas
   descritas en [AGENTS.md](../../AGENTS.md). Indica qué se probó en un dispositivo
   físico y qué solo se validó con fakes JVM.
4. Comprueba que no haya material privado, fixtures sintéticas, contraseñas,
   tokens TURN, capturas con datos reales ni `local.properties` en el diff.
5. Confirma los cambios en `main`.

## Crear la etiqueta

Usa una etiqueta anotada y, si es posible, firmada:

```bash
git tag -s v0.1.0 -m "KryptoPass Android 0.1.0"
git push origin v0.1.0
```

El workflow valida el formato `vX.Y.Z` y comprueba que la etiqueta coincida con
`versionName` antes de publicar. Una etiqueta con otro formato o con una versión
distinta falla sin crear la release.

## Qué hace el workflow

1. Se ejecuta únicamente con `push` de etiquetas `v*`.
2. No se dispara en ramas ni en `pull_request`; tampoco usa
   `pull_request_target`.
3. Fija `actions/checkout` y `actions/setup-java` por commit completo, no por
   etiqueta mutable. Dependabot puede proponer actualizaciones semanales.
4. No persiste credenciales del checkout y concede `contents: write` solo al
   trabajo de release, no al workflow completo.
5. Comprueba el SHA-256 del Gradle Wrapper y la suma de la distribución de
   Gradle antes de compilar.
6. Instala JDK 17 y la plataforma Android 37, y compila
   `:app:assembleDebug`.
7. Genera `app-debug.apk.sha256`.
8. Publica una **pre-release** con el APK y su checksum. No hay secretos de
   firma involucrados.

El APK es un artefacto de desarrollo:

- paquete `org.kryptopass.android.preview`;
- firma debug de Android;
- incluye el laboratorio P2P y una fixture OpenPGP sintética generada durante
  la compilación;
- no es una compilación de producción ni debe usarse con secretos reales.

## Verificar una release

Descarga el APK y el checksum desde la página de la release, y comprueba:

```bash
sha256sum -c app-debug.apk.sha256
```

Instala solo desde la release oficial del repositorio. Si el checksum no
coincide, no instales el APK.

## Actualizar las acciones fijadas

Las acciones están fijadas por SHA con un comentario de versión. Para
actualizarlas:

1. Revisa el cambio en el repositorio de la acción.
2. Sustituye el SHA y actualiza el comentario de versión.
3. Si cambia el Gradle Wrapper, actualiza también
   `distributionSha256Sum` en `gradle/wrapper/gradle-wrapper.properties` y el
   hash del jar en el workflow.
4. Abre un pull request describiendo la actualización.

No cambies una acción a una etiqueta flotante como `@main` o `@v4`.

## Limitaciones actuales

- No hay firma de APK release ni publicación de artefactos de producción.
- No hay workflow de verificación remota por push o pull request.
- La revisión de seguridad independiente y la validación de Keystore/biometría
  en hardware siguen pendientes.
- Las releases actuales son pre-releases de desarrollo y así deben presentarse.
