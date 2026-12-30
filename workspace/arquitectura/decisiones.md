# Decisiones

## Para el usuario

- **Conexión por la red local en Release.** La app prohíbe el tráfico sin cifrar, y eso también corta el primer contacto por la red local con Desktop, que va por
  `ws://`. Lo que se cruza ahí es la oferta de conexión (incluye direcciones de la red local); las contraseñas y las llaves van después, cifradas. **Recomendación:**
  mantener la prohibición para toda la app y permitir solo ese contacto, desde una única clase que solo acepta direcciones de la red local. Desktop no cambia. La
  alternativa es cifrarlo, que obliga a cambiar también Desktop. En la versión de pruebas no se nota, porque ahí sí está
  permitido. ¿Vale la recomendación? (Conexión, pieza C5; no frena a las demás.)

- **Red local cuando Android no dice qué red usa** (conexión, C1 y C4). A veces Android no contesta cuál es la red de salida. Internet se queda cerrado siempre. Con «Red local con
  VPN» encendida, ¿se puede usar aun así la única red Wi-Fi o Ethernet que haya? La app anterior no la usaba, salvo que se hubiera elegido una interfaz. **Recomendación:** sí, porque con ese ajuste encendido la
  red local vale haya VPN o no. Con el ajuste apagado, queda cerrada: ahora es más estricto que antes. C1 no se cierra hasta la respuesta; si es no, es un cambio pequeño.

### Datos de una versión anterior (datos)

En el teléfono hay una bóveda y una clave de antes. La bóveda tiene el mismo formato; la clave está en otro sitio y cerrada de otra forma.
¿Se pasan solas a la app nueva o solo se reconocen y se explica qué hacer?

**Recomendación: reconocer y explicar.** La app dice que hay una bóveda y qué clave la abre; al importar esa clave, se abre con todo
dentro. No se escribe código para leer el almacén de claves viejo, porque la app no está publicada y solo serviría una vez. Las protecciones
(«Solo por VPN» y «Red local con VPN») sí se conservan solas. El diseño permite añadir el traspaso después.

### Aviso de los nombres de dispositivos (conexión)

«No se pudieron leer los nombres de tus dispositivos: se han quitado». Sale si se daña ese archivo (C6). Los dispositivos siguen vinculados y queda una copia del
archivo. **Recomendación:** un aviso que se cierra, en Dispositivos.

### Una clave dañada entre varias (datos)

Hoy, si se daña una clave, `kp-keystore` no enseña ninguna, aunque la que abre la bóveda esté bien. Su diseño está aprobado, así que no se
toca sin preguntar. **Recomendación:** que cuente qué clave está dañada y deje usar las demás.

### Un teléfono con la identidad dañada (conexión, C7)

Cada teléfono tiene una identidad propia, con la que los demás dispositivos lo reconocen. Si se daña, la app nunca crea otra por su cuenta, y así debe seguir. Pero hoy tampoco hay forma de pedirlo: ese teléfono
no podría volver a vincularse ni sincronizar, salvo borrando los datos de la app, y la bóveda con ellos. **Recomendación:** ofrecer «Empezar de nuevo con los dispositivos», con confirmación. Quita todos los vínculos y hay
que volver a vincular cada uno; la bóveda y las claves no se tocan. Necesita una pantalla, y no frena C7.

### Sync, al empezar otra bóveda (conexión, C17)

Al apartar la bóveda y empezar otra, Sync queda apagado con todos los dispositivos. Los permisos que dieron tus claves estaban en la anterior, y volver a darlos pide siempre tu contraseña. **Recomendación:** decirlo en la
confirmación, «Sync se apagará: podrás volver a encenderlo en Dispositivos». Es texto de la pantalla; no frena el código.

### Las bóvedas apartadas se quedan para siempre (datos)

Al empezar otra bóveda, la anterior se guarda aparte en el teléfono, cifrada, y puede ocupar cientos de megas. Hoy no hay ningún sitio donde verlas, recuperarlas ni borrarlas. **Recomendación:** no frenar la entrega por esto, y pedir
después una pantalla en Ajustes que diga cuántas hay y cuánto ocupan, y deje volver a una o borrarla. Nunca se borran solas.

### Una bóveda nueva se vuelve a llenar desde los otros dispositivos (datos y conexión)

Si la persona aparta la bóveda y empieza otra, los dispositivos vinculados siguen vinculados. Con Sync encendido, traerían otra vez sus contraseñas a la bóveda nueva. ¿Es lo que se quiere? **Recomendación:** que no pase solo. Al empezar
una bóveda nueva, Sync queda apagado con todos, siguen vinculados, y la persona lo enciende con quien quiera. Quien perdió la bóveda la recupera con un toque, y quien quería empezar de cero lo consigue. La pantalla tendría que decirlo.
Conexión ya lo ha diseñado así (C17); si se prefiere que se llene sola, cambia esa pieza.

## Tomadas por el equipo

- **Ajustes en DataStore y no en una `app.db` con Room (datos, pendiente del crítico).** Cambia lo que se contó al principio. Son una docena de
  valores que se leen enteros, justo para lo que Android lo recomienda. Juntarlos con los dispositivos mezclaría dos dueños, y al detectar
  daños el comportamiento de fábrica de esa vía es borrar el archivo, con «Solo por VPN» dentro. Detalle en `10-datos.md`.
- **Pantallas para cuando algo va mal (respondida por el usuario, 2026-12-29: sí).** Las diseña y las crea otra sesión en `:screens`, contrato incluido; el equipo las conecta después. El contexto está en
  `50-contexto-avisos.md`. D3 y D6 se escriben sin esperar, y se entregan cuando ese archivo tenga su sección «Resultado». Nadie del equipo toca `ui/` ni `workspace/design-gallery/`.
- **Retiradas de permiso perdidas (C18): aplazada** (coordinador, 2026-12-29). Si se dañan o faltan a la vez la bóveda y la copia de esa lista, no se empieza otra bóveda, y se explica. Las opciones están en `32-confirmar-dispositivos.md`. Queda por mirar si Desktop pierde la
  lista con su bóveda.

- **Para el núcleo: saber quién es el otro antes de los dibujos** (conexión, C8 y C13). Al vincular, `kp-ffi` llama a `confirm_sas` solo con los emojis, y el identificador del otro llega con el `commit`. Con él antes, se
  podría rechazar a tiempo a un dispositivo que aún se está olvidando, y decir «ya estaba vinculado». **Recomendación:** que `confirm_sas` lleve también la identidad pública del otro. No cambia el formato en la red. No frena nada: sin
  ello, un caso raro deja al otro equipo creyendo que está vinculado, y se arregla vinculando otra vez.
