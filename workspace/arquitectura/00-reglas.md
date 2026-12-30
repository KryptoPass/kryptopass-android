# Arquitectura de KryptoPass Android: reglas del equipo

> **Sin tests en esta etapa** (decisión del usuario, 2026-12-29). Nadie escribe, amplía ni ejecuta tests: ni en el PC ni en emulador. Ahora
> toca diseño y código. Cada pieza se comprueba compilando y con la revisión del crítico, que lee. Los casos a probar se apuntan
> en una línea en `40-casos-para-probar.md`, para la etapa de pruebas. Los tests que ya existen se quedan como están, sin mantenerlos.
> Esto manda sobre cualquier ficha que pida tests.

Pedido el 2026-12-29. La app se **diseña de nuevo**. Lo que hay en `modules/` y `app/` (copiado o movido de la app
anterior) es un prototipo: dice qué problemas reales aparecieron, no cómo se resuelven. Copia del prototipo:
`~/.local/state/kryptopass-backups/android-prototipo-2026-12-29.tgz`.

## Quién hace qué

| Papel | Modelo | Qué hace |
| --- | --- | --- |
| Arquitecto de datos | Opus | Datos, configuración, versiones, arranque, bóveda y la capa `app` |
| Arquitecto de conexión | Opus | Vincular, sesiones, red, llaves entre dispositivos y Sync |
| Crítico | Opus | Busca los fallos de los diseños y revisa todo el código. Nada entra sin su visto bueno |
| Escritor de datos, escritor de conexión | Sonnet | Escriben lo que diseña su arquitecto |

Se hablan directamente. Diseño y código avanzan a la vez, pero **por piezas**: el arquitecto entrega una pieza pequeña con su
ficha, el crítico la acepta, y el escritor la escribe mientras el arquitecto prepara la siguiente.

## Ficha de cada pieza (antes de escribirla)

Una página como mucho, en esta carpeta: qué trabajo hace y cuál no, su API pública en Kotlin, qué guarda y quién es su dueño, sus
estados (también los malos), de quién depende y qué parte del prototipo se borra al terminar.

## SOLID, sin excepciones

- **S.** Una clase, un motivo para cambiar. Si para contar qué hace hace falta una «y», son dos. Nada de clases que lo coordinan
  todo ni de parámetros con todo el sistema dentro. Más de unas 250 líneas se justifica en la ficha.
- **O.** Un caso nuevo se añade con una pieza nueva, no con otra rama en un `when` repartido por la app.
- **L.** Toda implementación cumple el contrato entero: errores, hilos y cancelación.
- **I.** Interfaces pequeñas, definidas por quien las usa. Nadie recibe funciones que no necesita.
- **D.** La lógica depende de interfaces, nunca de Android, SQLite, la red, el reloj o `Context`. Todo se une en un solo sitio, en
  `app`, por constructor. Sin singletons, sin `Algo.get()` ni objetos globales con estado.

SOLID no es excusa para capas vacías: una interfaz con una sola implementación solo existe si separa de verdad el sistema, la
red, el disco, el tiempo o la persona.

## Lo demás que no se negocia

- **Cada dato tiene un solo dueño.** Los módulos no leen ajustes: se les pasan.
- **Todo lo que va a disco lleva versión**, y se sabe qué pasa al actualizar y si está dañado. Nunca se pierde nada en silencio, ni una
  protección se apaga sola (pasó con «Solo por VPN»).
- **El arranque mira todo antes de elegir pantalla**: vacío, bóveda sin clave, dañado o listo.
- Flujo de datos en un sentido; estados como máquinas explícitas (tipos cerrados), no banderas sueltas.
- Lo aprobado por el usuario se respeta: `kp-keystore` (diseño), `kp-qr-scanner`, la interfaz `:screens` y su contrato `Services`.
- Los formatos que se comparten con Desktop no cambian: `../kryptopass-desktop/docs/sin-revisar/sync/contrato.md`. Las reglas de identidad,
  confianza y VPN de `AGENTS.md`, tampoco.
- Está decidido compartir el núcleo en Rust por pasos: `../kryptopass-desktop/docs/plan-openpgp-y-nucleo-compartido.md`. No se
  reescribe en Kotlin algo que ese plan borra; se deja detrás de una interfaz pequeña.
- **No se copia código del prototipo ni de la app anterior.** Se lee para sacar la lista de casos reales que resolvía (tiempos,
  orden, fallos vistos en teléfonos) y cada caso queda resuelto en el diseño y apuntado para la etapa de pruebas. Si un algoritmo pequeño es correcto tal cual, se dice en la ficha
  y lo aprueba el crítico.
- Una pieza no está hecha hasta que lo viejo que sustituye está borrado. Nunca conviven dos.
- Interfaz en español llano; comentarios en inglés, pocos y sobre el porqué.

## Límites

- Ningún commit ni otra escritura en Git. Nada en un teléfono físico. No se edita ningún otro repositorio. Nada se publica.
- Compilar solo con el guion `g` (un Gradle a la vez). Un solo emulador y solo con permiso del coordinador.
- Lo que cambie el producto, el contrato con Desktop o necesite otro repositorio va a `decisiones.md` como pregunta para el
  usuario, con una recomendación. Mientras, se sigue con otra pieza.
