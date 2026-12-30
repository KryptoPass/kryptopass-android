# :kp-keystore

Guarda las llaves OpenPGP de la persona, pide permiso y las presta. Hace en Android lo que `gpg-agent` y `pinentry` en el
escritorio. Hay uno en toda la app: `Keystore.of`.

Es el único que abre una llave con su contraseña. No firma ni descifra: eso lo hace `:kp-openpgp`, que está por encima y le
pide la llave. Las pantallas y el resto de módulos hablan con `:kp-openpgp`; aquí solo guardan, abren y bloquean.

```kotlin
val text = keystore.use(key, Need.Read()) { lent -> messages.decrypt(message, lent.opened) }
```

Lo que toca una llave por dentro (`KeyOpener`, `KeyFormat`, `OpenKey.withOpenKey`) lleva `@KeyMaterial`: usarlo desde otro módulo
no compila sin pedirlo, y solo lo pide `:kp-openpgp`.

Todo lo que haga falta para abrirla pasa ahí: lo recordado, la huella o la contraseña. Una tarea puede ser una lista entera de
mensajes: se pregunta una vez como mucho.

## La API

| Para | Función |
| --- | --- |
| Ver | `load`, `keys` (sin abrir nada) |
| Usar | `use` |
| Abrir y cerrar | `unlock`, `unlockWithFinger`, `lock`, `lockAll` |
| Guardar | `protect`, `replace`, `remove` |
| Sacar una copia | `export`: cerrada, como está en el disco. Con partes que solo abre la huella responde `OnlyFinger` |
| Huella | `fingerState`, `remember`, `forget` |
| Preguntar | `pinentry`: lo pone `app` mientras tiene ventana |

Se llama desde cualquier hilo y no lanza: el fallo va en `KeyAnswer`. `Need` dice qué partes de la llave hacen falta. Solo
`Need.Change` presta también la contraseña, porque una llave cambiada hay que volver a cerrarla:

```kotlin
val edited = keystore.use(key, Need.Change) { lent -> lent.change { locked, password -> keyring.revokeKey(locked, password) } }
```

Lo que sale se guarda con `replace`. `:kp-openpgp` ya hace las dos cosas.

## En el disco

| | Cuándo | Qué lo cierra |
| --- | --- | --- |
| Llaves | Siempre | Su contraseña, en el formato de OpenPGP |
| Contraseñas | Solo con la huella encendida, o si la llave vino sin contraseña | Una llave del Keystore de Android que exige la huella |

**Ninguna parte de una llave se escribe sin contraseña.** `Keystore.put` es el único camino al disco y lo comprueba. A la
vista quedan la parte pública y qué partes abre la huella.

Cada llave tiene su archivo. La primera que se guardó abre la bóveda.

## Llaves sin contraseña

En OpenPGP cada parte se cierra por separado: puede haber partes con contraseña y otras sin ella. Al guardarla, la persona
elige (`Protection`):

- `Password`: la que tiene la llave o, si no tiene, una nueva.
- `Finger`: la app inventa una que nadie conoce y la sella con la huella. **Si cambian las huellas del teléfono, esa copia no
  se puede abrir** y hay que importar la llave otra vez. Hay que avisarlo antes. Sin huella en el teléfono: `NoFinger`.

`ProtectedKey.hasPassword` dice si tiene sentido ofrecer escribirla. La huella de una llave así no se puede apagar:
`OnlyFinger`.

Una parte cuyo secreto no está en el archivo (`KeyPart.Protection.Missing`) no impide guardar la llave. Sin la principal no se
puede renovar.

## Cómo se abre

1. Lo que ya está abierto.
2. La última contraseña que acertó con cualquier llave, como `gpg-agent`.
3. La huella, si abre alguna de las partes que faltan.
4. La contraseña, hasta que acierte o la persona cierre.

Si la contraseña recordada ya no vale, porque cambió o cambiaron las huellas, después de escribir la buena se pide la huella
para guardarla. Si la persona no quiere, la huella queda apagada.

`FingerState`:

| Estado | Por qué | Abre |
| --- | --- | --- |
| `Off` | No está encendida | Contraseña |
| `Ready` | | Huella o contraseña |
| `PasswordChanged` | La llave tiene otra contraseña | Contraseña |
| `FingersChanged` | Se añadió una huella o se quitaron todas | Contraseña. Android destruye lo guardado de **todas** las llaves |

`KeyAnswer`, además de `Done` y `Failed`:

| Respuesta | Qué hace quien llama |
| --- | --- |
| `Cancelled` | Nada: la persona lo cerró |
| `NeedsPerson` | No hay ventana. Lo vuelve a pedir cuando la haya |
| `Locked` | Se bloqueó mientras tanto. El bloqueo gana siempre |
| `WrongPassword` | Lo dice. Solo al dar la contraseña hecha: si la pide el almacén, vuelve a preguntar |
| `Refused` | Dice lo que dice Android, con su código |
| `NotRemembered` | La huella no abre esta llave: contraseña |
| `NoFinger`, `OnlyFinger`, `Lost` | Lo de «Llaves sin contraseña» |

`KeyList.Damaged` no es una lista vacía: hay llaves y no se leen. Se dice, y nunca se borra ni se crea otra encima.

## Cuánto dura abierta

Hasta `lock` o `lockAll`, sin tiempo. Cuándo se bloquea lo decide Acceso.

## Hasta dónde protege

- Las contraseñas recordadas están en memoria directa, que Android no mueve ni copia, y se ponen a cero al bloquear. Los bytes
  de la llave abierta, también.
- `OneUseKey` deja de servir al acabar la tarea. **Mientras dura, quien la tiene podría copiar el secreto.** Por eso solo la
  piden los módulos que operan con llaves, nunca las pantallas.
- La librería OpenPGP hace copias de paso, que se van cuando Android limpia la memoria.
- Quien controle el teléfono entero con la bóveda abierta puede leerla.
- Solo huella (biometría fuerte), sin el PIN: con él, quien lo supiera abriría la bóveda.
