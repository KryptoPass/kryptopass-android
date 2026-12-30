# kp-qr-scanner

Lector de códigos QR para Jetpack Compose: lee al instante, se acerca solo a los códigos lejanos y sus esquinas
persiguen al código. Sin ML Kit, sin Play Services, sin OpenCV y sin red. No impone Material ni ningún diseño.

## Usarla

```kotlin
QrScanner(onRead = { code -> println(code.text) })
```

Pide el permiso, abre la cámara y la suelta al salir. Al leer se queda quieta sobre el código; para seguir:

```kotlin
val scanner = rememberQrScannerState()
var read by remember { mutableStateOf<QrCode?>(null) }

QrScanner({ read = it }, Modifier.fillMaxWidth().aspectRatio(1f), scanner)
read?.let { code -> ResultSheet(code) { read = null; scanner.resume() } }
```

`QrCode` trae `text`, `picture` (el código solo, enderezado) y `frame` (lo que se veía).
Para leer sin parar, llamar a `resume()` dentro de `onRead`.

### Aspecto

```kotlin
QrScanner(
    onRead, state = scanner,
    style = QrScannerStyle(color = Color.Magenta, readColor = Color.Green, shape = CircleShape, arm = 24.dp),
    denied = { permission -> MyButton("Permitir", permission::ask) },
    overlay = { MyTorch(scanner.torch, Modifier.align(Alignment.BottomEnd)) { scanner.torch = !scanner.torch } },
)
```

`QrScannerStyle` cambia colores, forma, grosor, aire, respiración y muelles. `overlay` son los botones propios; sin él
sale solo la linterna. Los textos son recursos `qr_scanner_…`, en inglés, español y brasileño, y la app puede sustituirlos.

### Comportamiento

| `QrScannerConfig` | Por defecto | |
| --- | --- | --- |
| `autoZoom` | `QrAutoZoom()` | `null` lo quita; dentro, `below`, `fill`, `max`, `lostAfter`, `giveUpAfter`, `handsOff` |
| `pinchToZoom`, `tapToFocus`, `haptics` | `true` | |
| `focusFor` | 4 s | cuánto dura el enfoque de un toque |
| `celebrate` | 420 ms | cuánto luce el código antes de `onRead` |
| `detector` | WeChat · ncnn | `null` lo quita, y con él el auto-zoom |
| `detectEvery`, `trust` | 3, 0,5 | cada cuántos frames, y desde qué confianza |
| `resolution` | 1440×1080 | mayor lee más lejos y más despacio |

`QrScannerState`: `code`, `stats`, `hasTorch`, `torch`, `pause()`, `resume()`.
Además: `QrImage(text)` dibuja un código y `QrScannerHud(scanner)` enseña fps, tiempos y zoom.

## En este repositorio

```kotlin
implementation(project(":kp-qr-scanner"))
```

La primera compilación descarga zxing-cpp y ncnn, fijados por SHA-256 (`scripts/fetch-deps.sh`). `minSdk` 30, `arm64-v8a` y
`x86_64`; `-Pqr.abis=…` lo cambia. No conoce `:design-system`: el visor con el aspecto de KryptoPass está en
`app/.../services/Viewfinder.kt`.

## Cómo funciona

En cada frame, sobre el plano Y y sin copiarlo:

1. `zxing-cpp` lo intenta siempre; uno de cada cuatro frames, a fondo (también códigos invertidos).
2. Si no lee, uno de cada tres pasa por `QrDetector`, alternando el cuadro entero y su centro. El modelo ve códigos
   desde un 7 % del lado de lo que recibe, así que en el centro llega el doble de lejos. Donde encuentra algo,
   `zxing-cpp` vuelve a mirar a fondo.
3. La caja va a `AutoZoom`: por debajo del 22 % del cuadro se acerca hasta que ocupa un 42 %, sin sacarlo del borde.
   Dos dedos mandan durante 4 s; sin código, 2,5 s y vuelve; si se acercó y en 6 s no lo lee, desiste.

La vista y el análisis comparten `ViewPort`: el `cropRect` del frame es justo lo que se ve, y pasar de uno a otro es
dividir por su tamaño y girar.

Un toque en el visor enfoca y mide la luz ahí durante 4 s; después vuelve el enfoque continuo.

## Probar otro detector

Implementar `QrDetector` y ponerlo en la configuración: `QrScannerConfig(detector = { OtroDetector(it) })`, con la
lambda guardada fuera del composable para que no reinicie la cámara en cada recomposición. Para comparar modelos ncnn en el
ordenador, sin teléfono, `src/main/cpp` compila también `qrbench` con el CMake normal.

`scripts/convert-model.sh` rehace el modelo desde el de Caffe.

## Licencias

- [zxing-cpp](https://github.com/zxing-cpp/zxing-cpp) 3.2.2, Apache-2.0
- [ncnn](https://github.com/Tencent/ncnn) 20261020, BSD-3-Clause
- Modelo de [WeChatQRCode](https://github.com/WeChatCV/opencv_3rdparty/tree/wechat_qrcode), Apache-2.0
