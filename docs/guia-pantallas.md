# Guía de pantallas de Android

Estado: **propuesta** (2026-12-26). Aprobado: la fila de la lista y sus gestos (4.1).
Lista, detalle, crear, editar y generador se pueden usar en «KryptoPass demo», que instala `:design-gallery`. Dice cómo se comporta cada
pantalla y por qué. Los componentes y tokens están en `design-system/AGENTS.md`.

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

Cuatro secciones: **Bóveda, Claves, Dispositivos, Ajustes**.

«Herramientas» desaparece: era un cajón de cosas sin relación. El generador se abre desde
el campo de contraseña y desde el menú de Bóveda; importar y las copias de seguridad
van en Ajustes. Dispositivos sube a la barra porque es lo que distingue a KryptoPass.

De la lista al detalle, el icono y el nombre viajan a su nuevo sitio. El gesto de volver
los devuelve, siguiendo al dedo. Al regresar, la lista conserva posición, búsqueda y filtros.

## 4. Pantallas

### Bloqueo
Huella nada más abrir. Debajo, contraseña con el foco puesto si no hay huella; Enter
desbloquea. Un error sacude el campo, vibra y dice qué pasó. Si se bloqueó sola, dice
por qué en una línea.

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

Elegida entre cuatro estilos probados en la demo. Se ensaya en su menú, «Laboratorio de Sync».

- **Una línea fina** (`KBusyLine`) bajo la barra superior, en cualquier pantalla. No se toca.
- **Si tarda, se transforma:** desliza, gotas, latido, ola, se apila, péndulo. Es siempre la
  misma línea, que pasa de una forma a otra sin cortes.
- **Al acabar bien,** el verde la recorre y se va. Si no trajo cambios y fue un instante, no sale.
- **Si hace falta la persona,** la recorre el naranja y baja una fila que dice qué pasa, con el
  nombre del elemento. Se queda hasta resolverlo y abre la tarjeta para decidir.
- **Que un dispositivo esté apagado no es un aviso:** se ve en Dispositivos.
- Para lo largo que inicia la persona, como traer la bóveda, las Live Updates de Android 16.

Descartado: una isla que sale de la cámara (no todos los teléfonos la tienen a la vista) y que
el título de la página lo diga (dentro de un elemento no hay sitio).

### Búsqueda
Busca en toda la bóveda salvo que haya una carpeta elegida. Resalta lo que coincide y
muestra la carpeta en cada fila. Con el campo vacío enseña los usados hace poco.
Enter abre el primer resultado.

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
Contraseña grande y coloreada, copiar y otra. Longitud con deslizador; el resto son
chips. Desde un campo, el botón es «Usar».

### Claves
Una fila por clave: nombre, correo y estado en palabras. Primero las propias. En el
detalle, lo cotidiano arriba (compartir la pública, caducidad) y huella, subclaves y
operaciones expertas en «Avanzado».

### Dispositivos
Una fila por dispositivo: nombre, conectado o última vez, y si está al día. Botón
«Vincular». Al vincular, los símbolos que hay que comparar ocupan la pantalla y se
pregunta si coinciden en los dos lados.

### Ajustes
Apartados con icono y una palabra: Seguridad, Autorrelleno, Apariencia, Sincronización,
Copias de seguridad, Importar, Avanzado, Acerca de. Seguridad reúne desbloqueo, bloqueo
automático, portapapeles y capturas de pantalla.

### Bienvenida
Dos o tres láminas que siguen al dedo y se pueden saltar. Luego tres caminos: traer del
escritorio con un QR, importar una clave, crear una nueva. Tras activar el autorrelleno,
una lámina enseña dónde aparece la cuenta en el teclado.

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
`KSlider`. La hoja de acciones, los tipos y los filtros se componen con lo que ya había. Falta:

| Componente | Lo usa |
| --- | --- |
| `KPager`: láminas que siguen al dedo | bienvenida, al final |

## 7. Frontera con la lógica

Cada pantalla es una función: recibe un estado ya preparado y emite acciones.

    VaultListScreen(state: VaultListState, onAction: (VaultListAction) -> Unit)

- La pantalla no conoce `LocalVaultController`, Sync, Android Keystore ni archivos.
- El estado de una lista **no lleva secretos**: copiar es una acción con el identificador,
  y el secreto no pasa por la interfaz. Mostrarlo es una petición aparte.
- Bloquear al salir, recargar y conectar con Sync pasan a la capa de aplicación.
- La galería usa estas mismas pantallas con estados inventados.

## 8. Orden

1. Componentes del punto 6, salvo `KPager`.
2. Lista, detalle y crear en la galería. Probar en el teléfono y corregir.
3. Capa de aplicación para la bóveda, y conectar esas tres pantallas.
4. Bloqueo y búsqueda; después Claves, Dispositivos y Ajustes.
5. Bienvenida.

Cada pantalla vieja se borra al conectar la nueva.

## 9. Por decidir

1. ¿Dispositivos en la barra inferior, en lugar de Herramientas?
