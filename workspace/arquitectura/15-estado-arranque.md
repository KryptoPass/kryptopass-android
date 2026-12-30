# 15. D5: en qué estado está la app

En `app`, paquete `org.kryptopass.android.start`. Kotlin puro: ni Android, ni disco, ni corrutinas. Resuelve el fallo 6.

**Hace**: con lo que hay guardado, decir en cuál de unos pocos estados está la app.
**No hace**: leerlo (se lo dan), elegir pantalla ni textos (D6), arreglar nada. Los ajustes no entran: si están dañados se avisa, pero no cambian si hay
bóveda. Que la clave esté abierta o cerrada tampoco: eso es de Acceso.

## API

```kotlin
/** What is kept in this phone. Null: not read yet. @param earlier files of an older app that this one does not use. */
class Kept(val keys: KeptKeys?, val vault: VaultFile?, val earlier: Set<Earlier>?)
sealed interface KeptKeys { data class Here(val fingerprints: Set<String>) : KeptKeys; data object Damaged : KeptKeys }
/** [Unknown]: it could not be looked at. It is not the same as nothing. */
enum class Earlier { Keys, Vault, Unknown }

sealed interface Start {
    data object Reading : Start
    /** Nothing that a new vault could cover. */
    data class Empty(val earlier: Set<Earlier>) : Start
    /** @param opens the keys here that the vault is closed to. */
    data class Ready(val opens: Set<String>) : Start
    /** @param needs the keys that open it: none of them is here. @param others there are keys, for something else. */
    data class KeyMissing(val needs: Set<String>, val others: Boolean, val earlier: Set<Earlier>) : Start
    data object VaultMissing : Start
    data object KeysDamaged : Start
    data class VaultUnreadable(val why: Why) : Start
    enum class Why { Damaged, OtherVersion, Unreadable }
}
fun start(kept: Kept): Start
```

`app` traduce `KeyList` a `KeptKeys`. Las huellas son las de la clave principal, en mayúsculas, como en `ProtectedKey` y en `VaultFile.Present`.

## La tabla, entera

Manda la primera fila que se cumpla.

| # | Claves | Bóveda | Estado |
| --- | --- | --- | --- |
| 1 | Falta por leer alguna de las tres cosas | | `Reading` |
| 2 | Dañadas | cualquiera | `KeysDamaged` |
| 3 | cualquiera | dañada, de otra versión o ilegible | `VaultUnreadable` |
| 4 | ninguna | no hay, o sin objetos | `Empty` |
| 5 | ninguna | con objetos | `KeyMissing(others = false)` |
| 6 | hay | no hay | `VaultMissing` |
| 7 | hay | sin objetos | `Ready` con todas: aún no está cerrada para ninguna |
| 8 | hay, y alguna la abre | con objetos | `Ready` con esas |
| 9 | hay, y ninguna la abre | con objetos | `KeyMissing(others = true)`: es lo que dejaba el prototipo al crear encima |

- **Solo `Empty` permite crear** clave y bóveda. Los demás tienen algo que se perdería de vista.
- Los demás estados tienen salida, y su dueño es D7: `VaultMissing` empieza una bóveda vacía con la clave que ya hay, si la persona lo pide después de
  avisarle de que la anterior no está; `KeyMissing` importa la clave o aparta la bóveda; `VaultUnreadable` aparta la bóveda, menos `Unreadable`, que solo
  se reintenta porque puede ser pasajero; `KeysDamaged` reintenta, como ahora.
- Si no se pueden mirar los restos, `earlier` es `{Unknown}`: nunca null, que dejaría la app en `Reading` para siempre, ni vacío.
- «Sin objetos» cuenta también las marcas de borrado: con una sola ya no está vacía.
- Con objetos y sin ninguna huella, `KeyMissing` con `needs` vacío: se dice que falta la clave, sin inventar cuál.

## Se acepta con

Un test por fila, uno con `{Unknown}` (sale de `Reading`), uno con un solo elemento borrado y su clave (`Ready`), uno por cada par que pueda confundirse (2 y 3, 4 y 5, 7 y 9), y uno que recorre todas las combinaciones y comprueba que `Empty` nunca sale
habiendo claves, claves dañadas, objetos o una bóveda que no se puede leer. `toString` sin huellas. No toca `AppAccess`: D6 lo conecta y borra `tell`.
