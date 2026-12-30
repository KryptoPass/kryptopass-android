# kp-connection

Los dispositivos vinculados: vincular, volver a conectar, mandar y recibir la clave, y Sync. La app solo usa `Connection`,
que es una para todo el proceso (`Connection.start` al arrancar, `Connection.get` después).

| Qué | Dónde |
| --- | --- |
| La puerta | `Connection.kt`; vincular, como máquina de estados, en `Linking.kt` |
| Lo que obedece | `ConnectionChoices.kt`: reglas de red, servidor y segundo plano, que da `app`. No guarda ninguno |
| Lo que comparte todo lo demás | `Controller.kt`: la operación en curso, la sesión y su candado |
| Vincular | `Joining.kt` (leer un código), `Hosting.kt` (enseñarlo), `PeerTrust.kt` |
| Volver a conectar | `Reconnection.kt`, `RecoveryAttempt.kt`, `RecoveryMetadataStore.kt` |
| Dejar entrar | `DeviceHosting.kt`; con la app cerrada, `HostingService.kt` |
| Una sesión | `SessionRuntime.kt` |
| La clave | `KeySender.kt`, `KeyReceiver.kt`, `KeyTransfers.kt` |
| Sync | `VaultSync.kt`, `SyncRounds.kt`, `SyncActivity.kt` |
| Lo que se guarda | `IdentityStore.kt`; en quién se confía, `TrustStore` de `:kp-peers` (aquí `IdentityLeaving.kt` y `Forgetting.kt`); los nombres y demás, que no autorizan nada, en `:kp-devices` (`FileDeviceCards`) |

## Reglas

- Un dispositivo solo pasa a ser de confianza cuando la persona dice que los dibujos son iguales en los dos.
- La identidad de este teléfono no se vuelve a generar nunca, ni al desvincular ni si está dañada.
- Una clave solo se recibe si la persona la está esperando de ese dispositivo (`receiveKey`), y solo se guarda con su
  contraseña. Nunca sustituye a otra.
- Certificar un dispositivo necesita la clave abierta. Sin nadie delante contesta `NeedsPerson` y no se insiste.
- Sync con la bóveda cerrada mueve versiones cifradas; no abre nada.
- Desvincular no borra la bóveda ni las claves, ni retira lo que una clave certificó.

`Approvals` es el hueco para los permisos y contraseñas que piden los dispositivos vinculados. Sin él, se les dice que
este teléfono no contesta.

## Pruebas

`:kp-connection:testDebugUnitTest` en el PC (compila antes el núcleo de Rust). `TwoPhonesTest`, en un Android: dos teléfonos
en un proceso, con Noise, WebRTC, claves y bóvedas de verdad, por la red local y sin tocar el servidor público.

Para probar la app con otro teléfono hacen falta dos emuladores con la Wi-Fi compartida (probado con la versión 37.1.11): el que hace de
otro teléfono escribe en el registro lo que hace, primero su código, que en la app se pone en Vincular antes de que pasen
cinco minutos. Su clave tiene la contraseña `one`.

```sh
adb -s emulator-A install -r -g modules/kp-connection/build/outputs/apk/androidTest/debug/kp-connection-debug-androidTest.apk
adb -s emulator-A shell am instrument -w -r -e otherPhoneMinutes 10 \
  -e class org.kryptopass.connection.OtherPhoneTest org.kryptopass.connection.test/androidx.test.runner.AndroidJUnitRunner &
adb -s emulator-A logcat -s OtherPhone
```
