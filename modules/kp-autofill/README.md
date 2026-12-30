# :kp-autofill

Qué se puede rellenar en la pantalla de otra app y con qué cuentas. Es solo la regla: no lee la bóveda ni dibuja nada. El
servicio de Android, la ventana y los secretos están en `app/.../autofill`.

```kotlin
val found = LoginForm.find(nodes, caller)          // qué campos hay y quién los pide
val fits = form.asker.match(entry.origins)         // null si la cuenta es de otro sitio
```

## Quién pide

| | Se cree | Recibe |
| --- | --- | --- |
| Una página en un navegador conocido | Lo que dice el navegador, si su firma es la suya (`browsers.txt`) | Las cuentas de ese sitio |
| Una página en cualquier otro navegador | Nada | Nada |
| Una página dentro de una app | Solo los sitios que Android verificó que son de esa app | Las cuentas de ese sitio |
| Una app | Su paquete y los sitios que Android verificó | Las de `androidapp://` y el paquete exacto, y las de esos sitios |

La verificación de Android necesita la versión 12. Antes, a una app solo le sirve `androidapp://`, y las páginas de dentro no reciben nada.

## Reglas

- La regla de los sitios es la de `kp-sites` en `../../kryptopass-core`. `kp-ffi` todavía no la ofrece; cuando lo haga, `Page` y la lista de
  sufijos sobran.
- `Exact`: mismo esquema, dominio y puerto. `Related`: otro dominio del mismo dueño, y la persona tiene que ver la dirección guardada.
- Por http no se rellena, salvo en el propio teléfono.
- En una pantalla con marcos de varios sitios solo se rellena el del campo donde está la persona.
- La barra de direcciones se lee solo si es del navegador, está fuera de la página y nadie la está escribiendo.
- Una contraseña nueva no se rellena con la vieja.
- Ante la duda, nada. En el registro queda el motivo, nunca el sitio.

## Listas

- `public_suffix_list.dat`: de publicsuffix.org (MPL 2.0), sin comentarios y con los nombres en ASCII. La fecha está en la cabecera.
- `browsers.txt`: la lista que publica Google para su gestor de contraseñas, reducida. Un navegador que no está no recibe nada:
  los de F-Droid, por ejemplo, tienen otra firma.
