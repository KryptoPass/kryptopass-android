# Análisis de UI/UX Android — 2026-10-25

## Resultado

La base visual Compose existe y la bóveda real dispone de flujos de apertura,
consulta, edición de accesos/notas, claves y dispositivos. El problema principal
era la mezcla de operaciones reales con pantallas de referencia que aparentaban
importar, respaldar o configurar funciones sin conexión al repositorio cifrado.
Esta entrega corrige esa ambigüedad y completa estados e interacciones de los
flujos disponibles. No declara completa toda la aplicación: varias capacidades
necesitan implementación funcional antes de poder cerrar su UI.

## Método y límites

Revisión de rutas de `KryptoPassApp`, componentes compartidos, ajustes,
herramientas, lista/detalle/editor reales, apertura e importación de claves.
Se respetaron las modificaciones de desplazamiento que ya estaban en curso.
No se cambió el protocolo ni se añadieron capacidades criptográficas.

`adb devices -l` no encontró dispositivos conectados durante esta ronda.
Las capturas existentes en `docs/screenshots*` pertenecen a versiones anteriores
y no se utilizaron como prueba visual del resultado. Quedan por comprobar en
hardware el teclado, TalkBack, rotación, escalado de fuente y contraste con los
colores elegidos por el sistema. Por instrucción vigente no se desarrollaron
ni ejecutaron tests ni instrumentación.

## Hallazgos y correcciones

| Prioridad | Hallazgo | Cambio entregado |
| --- | --- | --- |
| Alta | Herramientas anunciaban importación, copias, restauración, navegador y contactos sobre datos ficticios | Se indican como pendientes; un control central de rutas muestra disponibilidad y evita las pantallas simuladas |
| Alta | El interruptor biométrico solo cambiaba una variable local | Se sustituye por una explicación del comportamiento real de bloqueo y autenticación |
| Alta | Un envío de clave iniciado correctamente podía mostrar un error de versión incompatible | Se diferencia la ausencia del emisor de su respuesta `null`, que significa aceptación del inicio |
| Media | Tema y colores dinámicos se perdían al reiniciar | Preferencias visuales persistidas en `kp_display_prefs` |
| Media | Material You cambiaba MaterialTheme pero dejaba la paleta propia fija | Los colores extendidos se derivan del esquema dinámico; botones e iconos principales usan sus colores de contenido |
| Media | Contenido secundario sin protección inferior y formularios ajustados de forma insuficiente al teclado | Insets del sistema en Scaffold, consumo del padding y ajuste al IME; editor y diálogo de apertura desplazables |
| Media | Chips informativos anunciaban acciones que no hacían nada | Etiquetas de estado no interactivas para claves, carpeta, cifrado y estado de desbloqueo |
| Media | Tarjetas informativas se construían como botones deshabilitados | Se usa la variante no interactiva de Surface cuando no hay acción |
| Media | Pestañas personalizadas sin semántica estándar de selección | NavigationBarItem de Material 3 con selección y etiquetas |
| Media | Favoritos, papelera y búsquedas vacías compartían un mensaje genérico | Estados específicos, limpiar filtros y volver a todos |
| Media | Buscar una carpeta no encontraba sus entradas | Se incluyen los segmentos de la ruta en la búsqueda; el filtro exacto sigue disponible |
| Media | El orden original se llamaba «Recientes» aunque no ordenaba por fecha | Se etiqueta como «Orden original» y el alternativo como «Nombre A–Z» |
| Media | No había confirmación al copiar campos reales o limpiar logos | Avisos en la barra de mensajes, sin mostrar el valor del secreto |
| Media | Los errores al importar otra clave podían quedar ocultos si ya existía una identidad | Error visible en la página y selector disponible para volver a intentar |
| Media | Si una entrada desaparecía mientras estaba abierta se mostraba la lista con título de detalle | Estado de elemento no disponible con regreso a la bóveda |
| Media | Edición, favorito o papelera podían ofrecerse sin la clave necesaria | Las acciones respetan `canEdit`; el detalle explica la restricción |
| Baja | Filas de chips, opciones y herramientas Markdown podían desbordar con fuente grande | FlowRow en ajustes, estado de claves y barras del editor; controles compartidos con tamaño mínimo táctil y altura adaptable |
| Baja | Guardar dejaba modificar campos mientras la operación estaba en curso | Campos y herramientas del editor se deshabilitan durante el guardado; etiqueta «Guardando…» |
| Baja | UI_COVERAGE describía Qt/JNI y una bóveda ficticia | Matriz actual de Compose con alcance real y pendientes explícitos |

## Pendientes para completar el producto

1. **Edición SSH completa.** Tarjetas, TOTP independiente, identidad, Wi-Fi,
   licencias y campos personalizados ya tienen borradores tipados y validación
   compatible con Desktop. SSH permite editar usuario, hosts y notas, pero la
   importación de una clave privada nueva sigue siendo una tarea de Desktop.
2. **Importación y recuperación de bóveda.** Conectar archivos reales, formatos,
   validación, revisión previa, progreso, cancelación y errores; después activar
   las rutas de importación, backup y restauración. No presentar Sync como un
   sustituto de un respaldo recuperable.
3. **Carpetas y acceso compartido.** Crear/mover/renombrar con cambios persistentes,
   coherencia con Sync y selección de destinatarios basada en claves reales.
4. **Historial, QR y TOTP en uso.** Historial de revisiones real, QR con contenido
   seleccionado y confirmación adecuada, y códigos TOTP calculados a partir de
   los datos reales; no reutilizar códigos de demostración.
5. **Contactos y autorrelleno.** Directorio OpenPGP persistente y conexión real con
   la extensión/servicio de autorrelleno, con solicitudes y aprobación locales.
6. **Acabado visual en dispositivo.** Recorrer claro/oscuro/dinámico, 320–600 dp,
   orientación horizontal, fuentes 1×/1,5×/2×, TalkBack, IME y navegación por gestos.
   Probar cancelar, error, reintento, salida durante operaciones y retorno desde
   el selector de archivos, conservando los datos existentes.

## Verificación de esta entrega

Los comandos y resultados finales se registran en
`android-security-progress.md`. El APK debug se genera en
`app/build/outputs/apk/debug/app-debug.apk`. No se instaló en teléfonos ni se
abrieron datos privados durante esta revisión.

## Segunda pasada — búsqueda y navegación de la bóveda real

Se compacta la cabecera para dar más espacio a las entradas. El buscador queda
fuera de la lista desplazable. Todos, Favoritos y Papelera siguen visibles;
los tipos y las carpetas pasan a una hoja de filtros con búsqueda de rutas,
conteos y selección «Sin carpeta». La selección es un borrador: cerrar la hoja
la descarta y «Aplicar filtros» actualiza la lista. Las etiquetas de filtros
activos permiten quitar cada restricción por separado. El filtro de carpeta
sigue siendo exacto y el orden A–Z respeta el idioma del sistema.

La acción Buscar del teclado lo cierra. Mientras el teclado está abierto se
ocultan las opciones secundarias, la navegación inferior y el botón flotante,
para mantener espacio para los resultados. Al abrir un detalle se retira el
foco del buscador; la posición de la lista se conserva al volver. Una búsqueda,
filtro u orden elegidos explícitamente sí llevan al principio de la lista.

Las tarjetas usan texto secundario más legible y dejan dos líneas para usuario
y ruta. El estado vacío ofrece «Nuevo elemento» y distingue carga, error,
ausencia de resultados, favoritos y papelera. El botón flotante muestra su
nombre al principio y se contrae al desplazarse. Se mantienen los colores de
Material 3, el almacenamiento y las autorizaciones existentes.

Compilación, lint y límites de esta segunda pasada se registran en
`android-security-progress.md`. La revisión visual y de TalkBack en un
dispositivo sigue pendiente; las capturas antiguas no demuestran estos cambios.
