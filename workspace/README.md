# Espacio de trabajo

Todo lo que hoy no llega al APK. La app que se compila es `app`, `ui/` (lo que se ve) y
`modules/` (la lógica).

| | |
| --- | --- |
| `conexion-ui.md` | Las fases, y qué pide la interfaz frente a lo que da el core |
| `migrating/` | De referencia mientras se reescribe. **No compila** |
| `migrating/app/ui/SiteLogo.kt` | Lo único que queda: cómo se dibujaban los logos de los sitios, que la interfaz nueva aún no muestra |
| `discarded/` | Interfaz vieja y lo que ya tiene sustituto. No se vuelve a ella |
| `design-gallery/` | Demo de los componentes y las pantallas. Compila aparte: `just gallery SERIAL` |
| `docs/`, `captures/`, `icons/`, `fixtures/`, `scripts/`, `reference-qt/` | Lo que estaba en la raíz |

## Reglas

- Nada de `app` importa de aquí. Lo que hace falta **sale**: se reescribe limpio en su sitio y la
  versión vieja se borra de `migrating/` en el mismo cambio.
- Un módulo del core que ya sirve pasa a `modules/` con `git mv`, con el nombre `kp-*` de
  [`modules/README.md`](../modules/README.md), y a `settings.gradle.kts`.
- No se arregla nada dentro de `migrating/`: se arregla al sacarlo.
- Terminar es que `migrating/` quede vacío. Entonces se borra, junto con `discarded/`.
