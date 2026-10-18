# Migración móvil a Kirigami

La migración se entrega por módulos para revisión manual en el teléfono.
No hay pruebas automatizadas, por petición del usuario.

| Módulo | Estado |
| --- | --- |
| Estructura QtActivity / JNI / QML / Kirigami | Implementada |
| NavigationTabBar inferior, FormCard y PromptDialog; sin sidebar | Primera entrega |
| Bóveda por carpetas, búsqueda global con rutas y chips, tipos, orden, favoritos, papelera | Primera entrega |
| Detalle y editor de nueve tipos | Primera entrega |
| Carpetas y selectores de destino, destinatarios e icono/color | Primera entrega |
| Claves y contactos | Pendiente |
| Herramientas, importación, copias, navegador, generador | Pendiente |
| Preferencias completas, historial, QR y estados auxiliares | Pendiente |

La referencia anterior permanece en `legacy-compose/`. Sus 38 rutas y capturas
no representan la cobertura de esta entrega Qt. El editor inicial conserva los
campos principales por tipo; los controles avanzados (Markdown, campos repetibles,
relaciones, imágenes y reordenación) se migrarán en otra entrega.
El estado es ficticio y vive en memoria; no se ha implementado un backend real.

La revisión activa se limita a la principal. Se retiró el aviso de vista previa
de la cabecera y se centralizó el tema claro/oscuro. Ver `../style/README.md`.
