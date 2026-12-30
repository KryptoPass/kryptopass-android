# Política de seguridad

## Versiones soportadas

KryptoPass Android está en **desarrollo temprano**. Solo se revisa la última
compilación de `main` y la pre-release publicada más reciente. No hay versiones
de producción ni soporte a largo plazo.

| Versión | Soporte |
|---|---|
| `main` / última pre-release | Sí, con las limitaciones de esta política |
| Versiones anteriores | No |

## Reportar una vulnerabilidad

No abras un issue público con detalles explotables. Usa el aviso privado de
seguridad de GitHub:

<https://github.com/KryptoPass/kryptopass-android/security/advisories/new>

Incluye, si es posible:

- versión o commit afectado;
- dispositivo y versión de Android;
- pasos para reproducirlo;
- impacto esperado y qué secreto o frontera de confianza se vería afectada;
- logs **redactados**, sin claves, contraseñas, contenido de la bóveda, tokens
  TURN, SDP completos ni datos personales.

No envíes material privado real. Para pruebas usa claves sintéticas y perfiles
aislados. Si necesitas compartir una prueba de concepto, describe primero el
impacto y espera instrucciones.

## Alcance

Son relevantes, entre otros:

- la bóveda local OpenPGP, el almacenamiento Keystore y el ciclo de vida de
  secretos en memoria;
- el pairing Noise/SAS, la confianza persistente y la recuperación de sesiones;
- WebRTC, señalización, STUN/TURN y la política de privacidad de red;
- el ledger de Sync, sus firmas, la reconciliación y los conflictos;
- la transferencia de identidad OpenPGP Desktop ↔ Android;
- el workflow de release, sus permisos y la cadena de suministro de acciones;
- cualquier ruta que permita saltarse una aprobación humana local.

Quedan fuera del alcance las pantallas que todavía muestran datos ficticios y
no tocan secretos reales. Las pruebas con fakes JVM no certifican el Keystore ni
la biometría de un dispositivo físico.

## Modelo de seguridad y límites

- Ninguna identidad se vuelve confiable por descubrimiento, parsing, un QR, una
  bandera de UI o una confirmación remota. La aprobación humana local es
  obligatoria.
- Las claves existentes no se regeneran si faltan o están corruptas. No hay
  fallback de secretos en texto plano.
- El material privado no debe aparecer en logs, issues ni artefactos.
- Las builds debug usan fixtures sintéticas y el paquete
  `org.kryptopass.android.preview`; no son una bóveda de producción.
- La política «Exigir VPN» reduce el riesgo, pero no sustituye un kill switch
  del sistema ni garantiza ausencia de fugas por sí sola.
- La revisión independiente, la validación en hardware y la firma de APK
  release siguen pendientes.

Consulta [workspace/docs/android-security-foundation.md](workspace/docs/android-security-foundation.md)
y [workspace/docs/android-security-progress.md](workspace/docs/android-security-progress.md) para el
detalle y las evidencias.

## Respuesta

La respuesta es de mejor esfuerzo, sin bug bounty ni plazos garantizados. Se
priorizan los informes que afecten secretos reales, la confianza entre
dispositivos o la cadena de suministro del release. Cuando corresponda, se
documentará la corrección y se pedirá revisión independiente antes de publicar.

## Licencia

GPL-3.0-or-later. Consulta [COPYING](COPYING).
