# Cobertura de UI Android

Actualizado: 2026-11-07. La aplicación activa es Kotlin + Compose en `app/`.
`reference-qt/` conserva una referencia histórica; sus pantallas no describen
la cobertura funcional actual.

| Área | Cobertura actual |
| --- | --- |
| Navegación | Cuatro pestañas Material 3: Bóveda, Claves, Herramientas y Ajustes; pantallas secundarias con regreso |
| Inicio sin claves | Vincular con Desktop para recibir la identidad o importar una clave privada desde archivo |
| Bóveda real | Apertura con contraseña y autenticación del sistema; bloqueo al salir de la app |
| Lista | Búsqueda por título, usuario, sitio y carpeta; favoritos, papelera, tipo y carpeta exacta; orden original o nombre A–Z |
| Estados de lista | Carga, error, bóveda vacía, favoritos vacíos, papelera vacía y búsqueda sin resultados con limpieza de filtros |
| Detalle | Campos reales, ocultar/revelar secretos, copiar con aviso, favoritos y papelera/restauración según permisos |
| Crear y editar | Formularios basados en las plantillas integradas; validación por campo, iconos del tema y Markdown básico |
| SSH | Edita frase de paso, usuario, hosts y notas; la clave privada, la pública y la huella se gestionan en Desktop |
| Carpetas | Consulta, filtro y creación de carpetas; movimiento de elementos. Renombrar y mover carpetas completas sigue en Desktop |
| Claves | Varias identidades, clave por defecto, desbloqueo, importación, quitar del teléfono y envío a Desktop cuando hay backend disponible |
| OpenPGP avanzado | Operaciones reales del llavero en el detalle de la identidad principal; la ruta antigua de demostración no se ofrece como operación real |
| Dispositivos y Sync | Listado, vinculación, conexión, detalle, política de red y progreso con el backend disponible en debug |
| Generador | Contraseñas y frases de paso con generador real y portapapeles temporal |
| Apariencia | Tema sistema/claro/oscuro y colores dinámicos persistidos; paleta dinámica aplicada a componentes compartidos |
| Privacidad | Ajuste real del portapapeles y logos; explicación del bloqueo y autenticación, sin interruptor biométrico ficticio |
| Copias | Creación de `.kpb` cifrado con revisiones y carpetas; restauración a un almacén separado sin Sync automático. Copias con imágenes de icono o vínculos locales de Desktop se rechazan; falta comprobar el intercambio real entre dispositivos |
| Importar bóvedas externas | Integración pendiente; pantalla de disponibilidad en lugar de archivos o resultados simulados |
| Navegador y contactos | Integración pendiente; pantalla de disponibilidad |
| Historial y conflictos | Consulta y restauración de revisiones; comparación y combinación de dos cabezas con los mismos destinatarios y plantilla |
| Actividad de entrada y destinatarios | Integración pendiente; las antiguas rutas de referencia no manipulan la bóveda real |
| QR de Wi-Fi | Disponible para redes abiertas, WEP y WPA; WPA3 no se representa |
| Servicios online y atajos configurables | Pendientes; no se ofrecen controles que simulan guardar ajustes |
| Diagnóstico | Laboratorios y estados de ejemplo agrupados en Ajustes de debug |

Los borradores reales permanecen en memoria y se descartan al bloquear/salir.
La conservación del desplazamiento de las pantallas no sustituye la apertura
de la bóveda ni conserva claves desbloqueadas.

Ver [análisis de UI/UX y trabajo pendiente](android-ui-ux-review-2026-10-25.md).
La compilación y lint no equivalen a una revisión visual en dispositivo ni a
una validación de seguridad de producción.
