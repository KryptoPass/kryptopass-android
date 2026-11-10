# Una contraseña recordada por clave

Petición: 2026-11-10. La bóveda y las aprobaciones a Desktop comparten una sola
contraseña opcional por identidad OpenPGP. La huella biométrica autoriza cada uso;
una bóveda abierta no autoriza ninguna solicitud remota.

La contraseña vive junto al bloque OpenPGP protegido dentro del anillo cifrado
por Android Keystore, fuera de las copias de seguridad. Una lectura biométrica
abre ambos, de modo que desbloquear localmente no exige dos huellas. Se conserva
la protección OpenPGP del bloque privado. Las lecturas para una aprobación borran
los bloques privados sin entregarlos a la capa de transporte.

El anillo local pasa a versión 2 al escribirlo explícitamente. Sigue leyendo la
versión 1 y el almacén original de una identidad; no se regeneran claves ni se
reinicia la bóveda. La AAD usa la versión real del sobre. Tras los bloques
`u32 longitud || bloque` se añade una sección versionada de credenciales, en el
mismo orden: presencia, contraseña UTF-8 acotada, uso local y permisos por PC.
Cada permiso contiene identidad del dispositivo, nombre visible y generación de
consentimiento. Todo ello queda autenticado por el mismo cifrado del anillo.

Los permisos se conceden expresamente en la solicitud del PC y se administran en
«Claves → Contraseña y huella». Olvidar un PC invalida su generación de permiso
sin borrar la contraseña compartida ni necesitar biometría. Volver a vincularlo
requiere conceder permiso otra vez. Cambiar una clave invalida su contraseña
recordada; quitarla elimina también su credencial.

El keygrip de GnuPG se calcula desde el certificado local con Bouncy Castle,
incluidas las subclaves. No se emparejan contraseñas por nombre, descripción o
texto remoto. Antes de guardar se valida la contraseña contra la identidad local.
La contraseña se conserva una vez por identidad, aunque se soliciten distintas
subclaves. No hay cambios del contrato P2P ni de los objetos sincronizados.

El almacén anterior por equipo y `key_info` se elimina al arrancar (archivos y
clave del Keystore), sin migración: no hay datos en producción. La configuración
y el guardado requieren lectura y escritura biométricas; los usos ordinarios
requieren una sola lectura.

Al desbloquear escribiendo, «Recordar y abrir con huella» guarda la contraseña
para todas las claves que abrió, en una sola escritura; si el guardado falla, la
bóveda queda abierta y no se guarda nada. Desde una solicitud del PC, «Recordar
para esta clave» la guarda y permite ese equipo; el uso para la bóveda se activa
si la contraseña abre la clave local. La contraseña escrita se envía al PC aunque
no se guarde.

La UI lee pistas sin biometría (`key-passphrase-hints-v1`: guardada, uso local,
equipos permitidos); nunca conceden acceso. La política autoritativa es la del
anillo, comprobada en cada lectura. Las generaciones de permiso viven en
`key-passphrase-consents-v1`.

Verificación: compilar con `just build`. Comprobar en el teléfono guardar desde
la bóveda y usar desde Desktop, y viceversa; activar/desactivar uso local,
revocar permisos de un PC, olvidar contraseña, contraseña incorrecta, cancelar
biometría, caducar la petición, bloquear durante la operación y editar/quitar la
clave. No ejecutar pruebas automatizadas sin solicitud del usuario.
