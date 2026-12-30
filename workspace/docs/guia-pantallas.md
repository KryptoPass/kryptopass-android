# Guía de pantallas de Android

Estado: **propuesta** (2026-12-26). Aprobado: la fila de la lista y sus gestos (4.1).
Lista, detalle, crear, editar y generador se pueden usar en «KryptoPass demo», que instala `:design-gallery`. Dice cómo se comporta cada
pantalla y por qué. Los componentes y tokens están en `ui/design-system/AGENTS.md`.

Sale de usar Keyguard, 1Password y Proton Pass y de leer quejas de sus usuarios. Las
capturas están en `captures/referencias/`, fuera de git.

## 1. A qué viene la persona

| Viene a | Medida |
| --- | --- |
| **Usar** una contraseña | abrir, encontrar y copiar en 3 toques o menos |
| **Guardar** una cuenta | nombre, usuario y guardar; la contraseña ya está puesta |
| **Arreglar** algo | saber qué pasa y qué hacer sin leer un párrafo |
| **Conectar** sus dispositivos y claves | entender qué cambia antes de aceptar |

Una idea de otra app entra solo si mejora una de estas cuatro y cumple el punto 2.

## 2. Una sola forma de hacer cada cosa

| Acción | Siempre así |
| --- | --- |
| Abrir | tocar la fila; en la bóveda, la flecha o doble toque (4.1) |
| Actuar sin abrir | deslizar la fila, siempre con otra vía a la vista |
| Más acciones | mantener pulsado, o el menú de la barra: la misma hoja de acciones |
| Copiar | tocar el dato; vibra y sale la caja verde con el dibujo de lo copiado |
| Mostrar un secreto | el ojo; se oculta al salir de la pantalla |
| Elegir entre pocas opciones | hoja inferior |
| Confirmar algo que se pierde | diálogo que nombra lo que se pierde |
| Deshacer | aviso con «Deshacer», si es reversible; entonces no se pregunta antes |
| Crear | «+» en la barra superior; un botón flotante taparía la flecha de alguna fila |
| Guardar | botón en la barra superior, o Enter en el último campo |

- Un secreto oculto muestra siempre los mismos puntos: su longitud también es un dato.
- Un usuario que parece número de tarjeta o documento enseña en la lista solo el final.
- Texto de ayuda: una línea, y solo para contar una consecuencia.
- El color de estado va con icono o palabra.

## 3. Navegación

Cuatro secciones: **Bóveda, Generador, Claves, Ajustes**.

«Herramientas» desaparece: era un cajón de cosas sin relación. El generador tiene su sección, y
se abre también desde el campo de contraseña. Dispositivos, importar y las copias de seguridad
van en Ajustes: se vincula una vez y se mira poco.

De la lista al detalle, el icono y el nombre viajan a su nuevo sitio. El gesto de volver
los devuelve, siguiendo al dedo. Al regresar, la lista conserva posición, búsqueda y filtros.

### Lo mismo en todas partes

Cada cosa tiene un solo sitio y un solo gesto. Una pantalla nueva no inventa otro.

| Para | Siempre |
| --- | --- |
| Sincronizar | deslizar hacia abajo: dos flechas se dibujan girando y la línea crece; completas, se ponen azules, dan media vuelta y se suelta (`KPullDown`) |
| Saber cómo va | la línea bajo la barra superior; sin círculos ni botones de recargar |
| Saber que falló | la línea se pone roja y se va; el motivo sale en un aviso solo si la persona lo había pedido |
| Decidir algo pendiente | la fila de aviso que baja de la línea |
| Añadir | «+» en la barra superior |
| Lo poco frecuente y lo que borra | menú de tres puntos |
| Confirmar quién eres | la huella del sistema, al pulsar: vincular, desvincular, enviar la clave, guardar su copia, cambiar su caducidad, revocarla o eliminarla |
| Volver | flecha o gesto del sistema |

«Sincronizar ahora» queda además en el menú de la pantalla principal, para quien no puede hacer
el gesto. Los formularios no tienen el gesto: ahí se está escribiendo.

## 4. Pantallas

### Bloqueo
Aprobada.

- **La huella sale sola** al abrir, una vez. Si se cancela o falla, queda la contraseña, sin abrir el
  teclado. Con la huella apagada en Ajustes, solo hay contraseña. Enter desbloquea.
- **Un error** sacude el candado y el campo, vibra y dice qué pasó.
- **Al acertar,** el candado se abre y la bóveda sale de él hasta llenar la pantalla.
- **Se bloquea siempre al salir,** y vuelve al mismo sitio al abrir. También a mano, en el menú.
  Mientras está bloqueada no se dibuja nada de la bóveda debajo.

### Lista de la bóveda
- **Arriba:** búsqueda fija. Los filtros van en una sola
  línea que se desplaza: Favoritos, tipos presentes en la bóveda, Papelera.
- **Cajón «Ordenar y filtrar»:** se abre desde el buscador, con un botón que gira entre carpeta
  y filtro. Lleva orden, carpeta y filtros que no están en la línea de chips. Con algo
  elegido, el botón se queda quieto y en azul.
- **Orden:** favoritos primero, luego el resto por nombre; o por último cambio, en tramos de fecha. Nada de tarjetas de avisos
  encima; un problema de verdad ocupa una línea y se puede cerrar.
- **Fila:** icono, nombre, identificador y flecha. Se copia sin abrir, como dice 4.1. Una
  nota no tiene nada que copiar: se abre con un toque.
- **Hoja de acciones:** copiar usuario, copiar contraseña, abrir sitio, favorito,
  editar, mover, papelera, seleccionar varios.
- **Vacía:** crear, importar o traer del escritorio.

### 4.1 Copiar desde la lista

Aprobado probándolo en el teléfono. Se ve en «KryptoPass demo».

| Gesto | Hace siempre |
| --- | --- |
| Un toque | copia lo que la fila enseña: usuario, red, número de tarjeta |
| Flecha o doble toque | abre |
| Deslizar hacia el final | copia el secreto: contraseña, CVV, frase, licencia |
| Deslizar hacia el principio | copia el código temporal |
| Reloj | copia el código; solo sale cuando es el paso siguiente |

- **Lo que no tiene un dato principal** (nota, identidad, otro) no lleva flecha: se abre con un toque.
- **Ningún gesto cambia según lo que se hizo antes.** Se probó un toque que a veces copiaba
  y a veces abría, y confundía.
- **Se saca el dato mismo:** la fila destapa los puntos de la contraseña o las cifras del
  código. La contraseña real nunca se dibuja. Copia al soltar; volver atrás lo cancela.
- **Encaje:** resistencia de goma y, a los 60 dp, clic con vibración y bloqueo.
- **El código no se queda a la vista.** El reloj lleva el tiempo que falta.
- **Confirmación:** la caja verde de Breeze, 1,4 s, con persona, candado o cronómetro. Si
  se copia otra cosa mientras se ve, el dibujo se transforma. Verde es siempre «hecho».
- **El texto «copiado» lo pone Android** desde la versión 13; antes, un aviso breve.
- **Pistas:** tras copiar, la fila se asoma hacia el paso siguiente, hasta usar ese gesto
  tres veces. El reloj abre la fila sola, y así también enseña el gesto.
- **Memoria:** solo la última fila usada recuerda su paso: 60 s, o 5 s tras el código.

Por comprobar: que quien no lo conoce sepa abrir una cuenta, TalkBack, letra al 200 %, el
gesto de Atrás con el pulgar, y si Samsung envía lo copiado a otros equipos.

### 4.2 Sincronización

Elegida entre cuatro estilos probados en la demo. Ahí sale al guardar, con «Sincronizar ahora»,
y con su cajón al editar «Banco».

- **Una línea fina** (`KBusyHeader` alrededor de `KTopBar`) bajo la barra superior, en cualquier pantalla. No se toca.
- **Si tarda, se transforma:** desliza, gotas, latido, ola, se apila, péndulo. Es siempre la
  misma línea, que pasa de una forma a otra sin cortes.
- **Al acabar bien,** el verde la recorre y se va. Si dura menos de 0,3 s, no sale.
- **Si hace falta la persona,** la recorre el naranja y baja una fila que dice qué pasa, con el
  nombre del elemento. Se queda hasta resolverlo y abre la tarjeta para decidir. Al editar, solo la línea.
- **Que un dispositivo esté apagado no es un aviso:** se ve en Dispositivos.
- Para lo largo que inicia la persona, como traer la bóveda, las Live Updates de Android 16.

Descartado: una isla que sale de la cámara (no todos los teléfonos la tienen a la vista) y que
el título de la página lo diga (dentro de un elemento no hay sitio).

### Búsqueda
Busca en toda la bóveda salvo que haya una carpeta elegida. Resalta lo que coincide y
muestra la carpeta en cada fila. Con el campo vacío enseña los usados hace poco.
Enter abre el primer resultado.

### Carpetas
Se abre desde el cajón «Ordenar y filtrar» y desde el menú. Un árbol: cada carpeta bajo la que
la contiene, con cuántos elementos y cuántas carpetas tiene. Tocarla enseña en la lista solo lo
suyo, no lo de sus subcarpetas: si no, no habría forma de verlo aparte. Su menú, o mantenerla pulsada: nueva dentro, cambiar nombre, mover y eliminar.

- **Un solo selector de carpeta** para el editor, para mover un elemento y para mover una
  carpeta. Al final lleva «Nueva carpeta», que la crea y la elige.
- **Al mover una carpeta** no se ofrecen ella ni las que tiene dentro.
- **Al eliminar** se dice adónde va lo que contiene. Mientras tarda, su fila espera apagada.
- **Mover un elemento** está en sus acciones, y se puede deshacer.

### Detalle
1. Icono, nombre y carpeta. En la barra: favorito, editar y menú.
2. **Un bloque con lo que se usa:** usuario, contraseña y código temporal. Cada fila se
   copia al tocarla. El código lleva su anillo y, en los últimos segundos, el siguiente.
3. Sitios, campos propios y notas.
4. Al final, en pequeño: cambios, historial y quién tiene acceso.

Un problema del elemento (contraseña repetida, conflicto, solo lectura) va **junto al dato
afectado**, no encima de todo. «Texto grande» muestra los caracteres numerados y colorea
cifras y símbolos, para teclearla en otro equipo.

### Crear y editar
- Primero el tipo: cuadrícula de icono y una palabra. Los seis habituales y «Más».
- **Misma disposición que el detalle.** Editar no mueve las cosas de sitio.
- La contraseña nueva ya viene generada, visible mientras se edita, con «Otra» y
  «Opciones» debajo.
- Lo que no hace falta queda en «Añadir campo».
- Al salir se pregunta solo si hubo cambios de la persona.

### Generador
Es una sección y también la hoja de un campo, con lo mismo dentro. En la sección, lo generado se
olvida al cambiar de sección, al salir de la app y al bloquear; no hay historial.

Contraseña grande y coloreada con su fuerza, y otra. Tres pestañas: contraseña, frase y
PIN. La hoja mide siempre lo mismo: la contraseña y el botón no se mueven, y lo de en
medio se desplaza. «Letras» y «No usar» ocupan el sitio de las opciones, y «Atrás» vuelve
a ellas. Desde un campo el botón es «Usar», y se siguen las reglas conocidas de su sitio;
si por ellas sale más débil, se dice y el botón pasa a «Usar igualmente».

### Claves
Dibujada y aprobada en la demo.

- **Lista:** primero «Mías» y después «De otras personas». Cada fila lleva nombre, correo y, solo si
  importa, el estado: «Abre tu bóveda», «Caduca en 12 días», «Caducada», «Sin comprobar». El icono
  de aviso es solo para lo revocado, lo caducado y lo que caduca en 30 días.
- **Añadir**, en el «+»: crear, importar un archivo o buscar por correo. Lo que viene de fuera
  enseña nombre, correo y huella antes de añadirse.
- **Detalle:** copiar y compartir la pública, en la barra. Un solo aviso arriba, con su remedio.
  Debajo, huella, caducidad y copia de seguridad; en las ajenas, comprobar la huella. Tipo, subclaves
  y revocar, en «Avanzado», plegado.
- **La clave que abre la bóveda no se elimina ni se revoca.**
- Falta dibujar: cambiar la frase, añadir otro correo y un buscador para listas largas.

### Dispositivos
Dibujada y aprobada en la demo. Es la primera fila de Ajustes, con cuántos hay vinculados.

- **Lista:** una fila por dispositivo, con su estado en palabras: «Conectado, al día» o «Sin
  conexión. Última vez: ayer». No se dice «apagado», porque desde aquí no se sabe. Debajo,
  «Este teléfono» con el nombre que ven los demás. «Vincular» es el «+» de arriba.
- **Vincular:** se abre la cámara. Debajo, escribir el código o mostrar el propio. No se listan
  equipos detectados mientras el protocolo no lo permita con seguridad.
- **Comparar:** siete puntos corren entre los dos aparatos, y después salen los siete emojis con
  su nombre. Los botones esperan a que estén todos. Si no coinciden, no se vincula.
- **Si se corta:** los aparatos se separan, se dice el motivo y queda «Intentar de nuevo».
- **Vinculado:** los dos aparatos se juntan. Ahí mismo se activa la sincronización y se envía la clave.
- **Sin dispositivos:** este teléfono, los siete puntos apagados y un hueco punteado.
- **Ficha:** sincronizar, clave, conexión y huella. Nombre, desconectar y desvincular, en el menú.
- **Conflicto** (dibujado y aprobado; menú, «Ver un conflicto»): el aviso abre su propia página.
  Dos caminos salen de la versión común, pasan por cada dispositivo y se juntan. Solo se pregunta por
  el dato que cambió en los dos; el resto ya está unido y se puede mirar. Un secreto nunca viene
  elegido: se comparan los dos a la vez y se copian para probarlos. Lo descartado queda en el historial.
  Lo que no choca se une solo, sin preguntar.
- **Conflicto de tres** (dibujado y aprobado): tres caminos y una sola elección. Dos dispositivos con el mismo
  valor son una opción.
- **Conflicto con borrado** (dibujado y aprobado): «Conservar» o «Borrar», sin nada elegido. El camino de quien
  borró va a trazos. Borrar es ir a la papelera. Si además cambió en otros dos, al elegir «Conservar» se abre
  la elección entre sus cambios.
- **Historial** (dibujado y aprobado; en la ficha de cada registro): las versiones de arriba abajo, con los
  caminos que se separaron y volvieron. Cada una dice qué cambió, dónde y cuándo. Dentro, primero lo distinto de
  ahora; un toque copia, como en la ficha. Recuperar escribe una versión nueva: nada se borra.

### Ajustes
Dibujada y aprobada en la demo.

- **Lista:** Seguridad, Autorrelleno, Apariencia, Sincronización, Copias de seguridad, Importar,
  Avanzado y Acerca de. Debajo de cada una, cómo está puesta ahora, no para qué sirve.
- **Un cambio se aplica al tocarlo;** no hay «Guardar». Una lista de opciones sube desde abajo.
- **Seguridad:** abrir con la huella, borrar lo copiado y capturas de pantalla. La bóveda se bloquea
  siempre al salir, así que no hay ajuste para eso.
- **Apariencia:** los tres temas se ven en miniatura.
- **Sincronización:** con la app cerrada y los dos interruptores de VPN. Servidor, interfaz de red local
  y desvincular todo, en Avanzado.
- **Copias:** dicen qué clave las abre, y llevan a ella.

### Bienvenida
Aprobada. En la demo: menú, «Ver la bienvenida».

- **Una sola pantalla:** tres láminas arriba, que siguen al dedo, y debajo los tres caminos, siempre a
  la vista. Así no hace falta botón de saltar.
- **Traer del PC:** la pantalla de Vincular; al acabar, la contraseña de la clave recibida.
- **Crear:** nombre, correo y contraseña dos veces. Avisa de que nadie puede recuperarla.
- **Importar:** el archivo y su contraseña.
- **Final común:** abrir con la huella y rellenar en otras apps, con un dibujo de dónde sale la cuenta.
  «Abrir la bóveda» abre el mismo candado que el desbloqueo.

## 5. Lo que no hacemos

| Visto en | Qué | Por qué no |
| --- | --- | --- |
| Proton, Keyguard | menú para copiar la contraseña, o entrar al detalle | es la acción más frecuente |
| Proton | avisos por encima de la contraseña | tapan aquello a lo que se vino |
| Proton | cada dato en su tarjeta | mucho espacio, poca información |
| 1Password | inicio separado de la lista | dos sitios para lo mismo |
| 1Password | nota de seguridad con marcador | importa qué cambiar, no la nota |
| 1Password | preguntar al salir sin haber escrito nada | enseña a ignorar la pregunta |
| Keyguard | párrafo bajo casi cada ajuste | nadie los lee |
| Keyguard | dos botones flotantes | tapan filas |
| Keyguard | seis opciones al tocar un dato | lo normal es copiar |

## 6. Componentes

Hechos para la lista: `KPullRow` (deslizar), `KSuccessMark` (caja verde) y `KOneTimeCode`
(código con anillo). Para el detalle y el generador: `KAvatar`, `KFieldRow`, `KSecretText` y
`KSlider`. Para Sync: `KBusyHeader` (línea y aviso), `KPullDown` (tirar de la página) y
`KRefreshArrows` (sus dos flechas, que nunca se tocan).
Para no repetir en cada pantalla: `KNavigationItem` (fila que lleva a otro sitio), `KListSection`,
`KPageHeader`, `KExpandableItem` («Avanzado»), `KPromptDialog`, `KOptionSheet`, `KTextSheet`,
`KChoiceTiles` (elegir por el aspecto), `KTimeRing` y `KMarkedIcon`. Para desbloquear: `KPadlock` y `Modifier.shake`. Se quedan en la app las piezas
de una sola pantalla: visor de la cámara, los siete puntos, los emojis y las miniaturas del tema. La hoja de acciones, los tipos y los filtros se componen con lo que ya había. Para la bienvenida:
`KPager`, láminas que siguen al dedo.

## 7. Frontera con la lógica

Las pantallas están en `:screens` y solo conocen `org.kryptopass.screens.api`. La app implementa
esas interfaces sobre la bóveda real; la demo, con datos inventados. Reglas, estado y lo que falta
en el núcleo: `screens/README.md`.

## 8. Orden

1. Componentes del punto 6.
2. Lista, detalle y crear en la galería. Probar en el teléfono y corregir.
3. Capa de aplicación para la bóveda, y conectar esas tres pantallas.
4. Bloqueo y búsqueda; después Claves, Dispositivos y Ajustes.
5. Bienvenida.

Cada pantalla vieja se borra al conectar la nueva.

## 9. Por decidir

1. Dispositivos en la barra inferior: decidido que no, va en Ajustes y su sitio es del Generador.
