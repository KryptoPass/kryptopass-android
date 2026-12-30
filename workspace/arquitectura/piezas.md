# Piezas

| Pieza | Ficha | Crítico | Código | Revisión | Viejo borrado |
| --- | --- | --- | --- | --- | --- |
| D1 ajustes (`kp-settings`) | `12-ajustes.md` | aceptada | escrito, 51 pruebas | aceptada | con D3 |
| D2 recuerdos (`kp-settings`) | `13-recuerdos.md` | aceptada | escrito, 36 pruebas | aceptada | con D3 |
| D3 ajustes conectados (`app`) | `16-ajustes-en-app.md` | aceptada | escrito, compila; sin ejecutar | aceptada, con las pantallas | sí |
| C1 La regla de red | `23-regla-de-red.md` | aceptada | escrito | aceptada, salvo una pregunta al usuario (LAN con lectura ilegible) | sí |
| D4 archivo de la bóveda (`kp-store`, `app`) | `14-archivo-boveda.md` | aceptada | escrito, compila | aceptada | sí; se entrega con D6 y D7 |
| C2 Ajustes dados | `24-ajustes-dados.md` | aceptada | escrito; emulador sin ejecutar | aceptada (2.ª ronda) | con D3 |
| D13 archivo sellado (`kp-sealed-file`) | `17-archivo-sellado.md` | aceptada | escrito, compila; sin ejecutar | aceptada | sí |
| D5 estado de arranque (`app`) | `15-estado-arranque.md` | aceptada | escrito, compila | aceptada | con D6 |
| D6 la puerta (`app`, `kp-vault`) | `18-la-puerta.md` | aceptada (2.ª ronda) | escrito, compila; sin ejecutar | aceptada | con D7 y D14 |
| D7 apartar una bóveda | `19-apartar.md` | aceptada, reducida | escrito, compila; sin ejecutar | aceptada | con D6 y D14 |
| D14 revocaciones fuera de la bóveda (`kp-store`) | `31-revocaciones.md` | aceptada, reducida | escrito, compila; sin ejecutar | aceptada | con D6 y D7 |
| D8 partir `kp-store` | `33-partir-kp-store.md` | aceptada | paso 1 escrito, compila; paso 2 en marcha | paso 1, aceptado | |
| D9 partir `VaultRepository` (`kp-vault`) | `36-partir-la-boveda-abierta.md` | aceptada (2.ª ronda) | después de D7 y D8 | | |
| C3 La red de ahora | `25-red-de-ahora.md` | aceptada | escrito, compila, con la línea del crítico | aceptada | sí |
| C4 Pases | `26-pases.md` | aceptada | escrito, compila | aceptada | sí |
| C6 Fichas de dispositivos | `27-fichas-de-dispositivos.md` | aceptada (2.ª ronda) | escrito, compila | aceptada | sí |
| C7 Identidad | `28-identidad.md` | aceptada (2.ª ronda) | escrito, compila; abre la identidad anterior en el teléfono | leída por el coordinador, no por el crítico | sí |
| C17 Soltar la bóveda (para D7) | `29-soltar-la-boveda.md` | aceptada (2.ª ronda) | escrito, compila | aceptada | con D7 |
| C18 Retiradas de permiso perdidas | `32-confirmar-dispositivos.md` | aplazada | | | |
| C8 Confianza y olvidar | `35-confianza.md` | aceptada (2.ª ronda) | escrito, compila | leída por el coordinador, no por el crítico; un fallo corregido (permiso de contraseñas al arrancar) | sí |
| C10 Rutas | `34-rutas.md` | aceptada, con una frase por añadir | | | |

**Parado desde el 2026-12-29 por la tarde**, para gastar menos: no hay agentes en marcha. Antes de seguir con D8 (paso 2), D9, D15 y C9 a C16 hay que
llevar al usuario un plan para pasar almacén, Sync y plantillas al núcleo (`plan-openpgp-y-nucleo-compartido.md`, en Desktop): lo que se parta aquí en Kotlin se tiraría.

**Arreglos hechos en el código actual, sin esperar a C9, C10 y C11.** Quien haga esas piezas los conserva:
- Lo desconectado en este teléfono sigue desconectado hasta que se conecta aquí, también al reiniciar y si llama el otro (`RecoveryMetadataStore.stoppedHere`). Desconectar desde el otro equipo no cuenta: ese puede volver.
- Quien contesta en la red local y no prueba quién es ya no detiene la búsqueda (`EndpointDoubts`): se evita esa dirección 10 minutos y se prueba otra o Internet.
- `VaultSync.enable` vuelve a mirar la confianza después de escribir la marca.
- Vincular o leer un código aquí quita el bloqueo en memoria (`installSession`, `byPerson`).
