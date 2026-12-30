# Sync: contrato común

El contrato canónico está en
`kryptopass-desktop/docs/sin-revisar/sync/contrato.md`. Android lo implementa en `sync-core`,
`vault-core` y `vault-store` con el mismo formato y las mismas reglas; cualquier
cambio se registra allí primero. Sin validar todavía entre dos dispositivos reales.

Android es un igual de Desktop, no su cliente: tiene identidad y bóveda propias y
funciona sin ningún otro dispositivo. A diferencia de Desktop no guarda un índice
en claro: abre el estado en memoria al desbloquear.

Lo que cambia para Android respecto al ledger actual:

- **No hay `vault_id` ni clave ancla.** Las versiones se enrutan por las claves
  de cada vinculación: se envía una versión si alguno de sus destinatarios está
  en las claves de la vinculación, o si ya se envió alguno de sus padres. Los
  padres se nombran por id y hash.
- **Los permisos salen de la clave OpenPGP.** Cada dispositivo se certifica a sí
  mismo con ella; sin certificado no se envía ni se aplica nada. Lo que llega sin
  prueba queda apartado. Autorizar y revocar piden siempre la contraseña escrita:
  aquí no vale la guardada tras la huella. La certificación se firma al activar
  Sync o al recibir la clave de otro dispositivo; revocar está en «Olvidar».
  Las claves de 32 bytes (v6) aún no certifican en Android.
- **Lo que borra otro dispositivo** se puede restaurar 30 días desde la papelera,
  como un elemento nuevo.
- **La versión sustituye a la revisión.** Lleva el tipo de registro (ítem o
  carpeta), el reloj híbrido y los destinatarios en la cabecera firmada.
- **Estado y contenido van separados.** El título, la carpeta, los flags, el
  icono y la plantilla van en un estado cifrado pequeño dentro de la versión. El
  contenido es un blob cifrado y referenciado por SHA-256, que no se reenvía si
  no cambió.
- **Versiones opacas.** Las que el teléfono no puede abrir se guardan y se
  reenvían, y se muestran como «no legible en este dispositivo».
- **Carpetas** se sincronizan. Los **iconos** van aparte, en `IconsPart`: se piden
  cuando faltan y no cambian ninguna versión (§6.1 del contrato).
- **Borrar definitivamente borra todo:** todas las versiones, blobs e índice del
  registro, en todos los dispositivos. Solo queda una marca de borrado firmada
  (id del registro, sin contenido) que impide resucitarlo; una edición sin
  conexión de un registro borrado se descarta. Solo se ofrece desde la papelera.
- **Un conflicto** se decide campo por campo con el diff, nunca por reloj.

Quedan sustituidos, sin migración (se empieza con datos de desarrollo nuevos):
`sync-model.md`, `vault-sync-adapter-v1.md`, `vault-sync-real-v1.md` y el
formato de revisión de `sync-session-v1.md`. La sesión, los fragmentos y las
rondas siguen como están, salvo los mensajes que nombra el contrato.
