# kp-transport

Por dónde sale cada conexión. No sabe quién está al otro lado: quién es se comprueba en `:kp-peers` y `:kp-connection`.

- Un socket solo se abre con un pase de `:kp-net` (`Passes`), que dice si se permite, por qué red y hasta cuándo. Aquí,
  `Pass.socketFactory()` lo abre; el de la red local solo conecta a la dirección para la que se dio.
- `WebRtcTransport` lleva los mensajes por la red local, directos por Internet o por TURN. Se ata a la red con la que se
  creó: si la red cambia, se cierra.
- `LanDiscovery` y `DirectMdns` buscan en la red local a quien ya está vinculado.
- `TurnCredentialClient` pide credenciales temporales de TURN, firmadas con la identidad del dispositivo.

La señalización por la red local es `ws://`, sin TLS: lo que pasa por ella va cifrado con Noise. Android la bloquea si el
manifiesto de la app no permite tráfico sin cifrar.

Pruebas: `:kp-transport:testDebugUnitTest` en el PC; las de `androidTest` necesitan un Android.
