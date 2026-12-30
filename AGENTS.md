# KryptoPass Android — guía de trabajo

App en Kotlin + Compose. Lo que se compila es `app`, `ui/` (`screens` y
`design-system`: lo que se ve, sin lógica) y `modules/` (`kp-*`: la lógica, con el nombre de la crate de
Rust que hace lo mismo; mapa en `modules/README.md`).

Se está reescribiendo sobre la interfaz nueva (`:screens`): fases y pendientes en
`workspace/conexion-ui.md`. En `workspace/` está todo lo que no llega al APK, con sus reglas en
`workspace/README.md`. `app` no importa nada de ahí.

Android es un igual de Desktop (`../kryptopass-desktop`), nunca su cliente: tiene
identidad y bóveda propias y no depende de otro dispositivo. Mismas capas que
Desktop con prácticas de Android: `kp-sync`, `kp-core`, `kp-store`, `kp-vault`,
`kp-connection`, capa de aplicación y UI. El formato común está en
`../kryptopass-desktop/docs/sin-revisar/sync/contrato.md` (resumen en `workspace/docs/sync-contract.md`):
cualquier cambio de formato se registra ahí antes de implementarlo en un lado.
Lo pendiente está en `../kryptopass-desktop/docs/hoja-de-ruta.md`; el historial
de peticiones, en `workspace/docs/historial-peticiones.md`.

## Cómo trabajar

- Antes de editar, declara objetivo, archivos, plan y verificación. No amplíes el
  alcance sin aprobación.
- El agente no escribe ni ejecuta tests salvo que el usuario lo pida. Compila,
  instala conservando los datos, deja que el usuario pruebe los flujos reales,
  lee sus logs y corrige.
- Usa las recetas del `justfile`. Para empezar una ronda desde cero, cuando el
  usuario lo pida: `bash workspace/scripts/fresh.sh SERIAL_ADB` (ver
  `workspace/docs/fresh-development-round.md`).
- No crear commits, publicar ni instalar en teléfonos sin que el usuario lo pida.
  Commits con Conventional Commits, uno por cambio coherente.
- Revisión humana: cuando la persona está leyendo el código y corrige lo que ve, el
  tipo es `human-revision(componente): descripción`, en lugar de `feat`, `fix`,
  `refactor` o `docs`. Solo si ha dicho que está revisando el código. Lo que pide sin
  más, o un fallo que vio usando la app, lleva su tipo normal. Ante la duda, pregunta.
- Los revisores solo leen y reportan.
- Conserva los cambios de UI existentes; no los sustituyas por versiones
  antiguas. Un estado de demostración no se presenta como bóveda protegida.

## Interfaz

- La UI nueva usa los componentes `K…` y los tokens `Kirigami.*` de
  `design-system`, nunca Material directo ni medidas o colores sueltos. Si falta
  un componente, se crea allí siguiendo `ui/design-system/AGENTS.md`.

## Backend

- Núcleo compartido en Rust vía UniFFI (`kp-ffi` en `../kryptopass-core`,
  módulo Gradle `kp-ffi`): protocolo, identidad, pairing, OpenPGP, Sync,
  plantillas y bóveda, en el orden de
  `../kryptopass-desktop/docs/plan-openpgp-y-nucleo-compartido.md`. Kotlin
  implementa lo propio de Android detrás de interfaces de callback: UI,
  custodia (Keystore + biometría), transporte (SDK de WebRTC), red y VPN,
  servicios. Sin JNI escrito a mano: solo el que genera UniFFI. Sin
  migraciones: al sustituir un módulo se borra el de Kotlin y se reinstala.
- `kp-ffi` compila el `.so` y sus interfaces de Kotlin en el mismo build
  (`cargo-ndk`, NDK fijado en su `build.gradle.kts`): solo `arm64-v8a` en debug,
  varias ABI en release, `-Pkp.ffi.abis=…` para cambiarlo.
- Primitivas y protocolos con bibliotecas estándar; nunca implementar a mano
  Noise, AES-GCM, HKDF ni Ed25519.
- El teléfono invita y acepta conexiones siempre con la app abierta y, si el
  usuario lo activa, con el servicio en primer plano (`HostingService`).
- La palabra «lab» no se usa en código, UI ni disco (`peers`, `peers-v1`).

## Datos durante el desarrollo

- No hay datos en producción. Un cambio de formato o de ruta se resuelve
  volviendo a vincular, sin migraciones; avísalo en el commit como
  `BREAKING CHANGE`.
- Se puede desinstalar, reinstalar o limpiar los datos de la app (Android y
  Desktop) siempre que haga falta para probar.

## Identidad, confianza y claves

- Ninguna identidad se vuelve confiable por parsing, descubrimiento, una bandera
  de UI o una confirmación remota sin aprobación humana local (Noise + SAS).
  Segunda vía autorizada el 2026-11-11: una presentación firmada por un
  dispositivo ya confiable, recibida por su sesión autenticada, más aprobación
  local en ambos lados y comprobación de la identidad con Noise. Nunca automática.
- La identidad inicial se prepara al confirmar el emparejamiento de una
  invitación válida si no existe identidad. Nunca se regenera material privado
  existente o corrupto. Si falta el trust de una identidad existente, se recrea
  vacío (no autoriza a nadie) y se registra en el log.
- Borrar una vinculación no borra la bóveda ni las claves OpenPGP.
- La transferencia de claves privadas es una función de la app, no de debug.
  Exige confirmación local en el emisor, aceptación en el teléfono, contraseña y
  biometría al guardar, almacén create-only y recibo con desafío.
- Sin secretos en texto plano como fallback ni en logs.
- No versionar claves privadas de prueba en binarios, assets ni Base64: se
  generan localmente y se comparten entre builds debug con
  `KP_SYNTHETIC_FIXTURE_DIR`. Release no las incorpora.
- No declarar validados el Keystore o la biometría de un dispositivo por pasar
  tests con un fake JVM.

## Conexión y red

- La recuperación de conexión no repite QR/SAS para identidades autorizadas y
  nunca genera identidades ni trust al reanudar. La desconexión humana detiene la
  recuperación; olvidar o resetear elimina su estado antes de borrar claves.
- El relay de señalización no es confiable. TURN usa credenciales temporales por
  petición firmada con una identidad existente; relay-only es una prueba
  explícita sin fallback directo.
- Respetar las rutas del sistema y la VPN del usuario; no añadir interfaces
  físicas arbitrarias a ICE. Con VPN, Internet sale solo por ella y cada
  candidato local se comprueba contra sus direcciones. La regla vive en el
  núcleo (`kp-net`, vía `kp-ffi`), no en Kotlin: «Solo por VPN» bloquea Internet
  sin VPN; «Red local con VPN» (activado por defecto) permite la LAN con VPN.
  Sin VPN la LAN siempre se usa. No modificar VPN ni firewall.
- No atribuir seguridad de producción a que algo compile o funcione: pairing,
  reconexión, Sync y transferencia de claves siguen sin revisión independiente.
