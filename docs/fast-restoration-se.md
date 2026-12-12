# 3A — Fast Restoration (SE)

Base: Mihon Upscale `v1.3.24`, `b69635f62bc06add90e9780654a50b6ad3597dc0`;
última fase previa: 1C `127619a19f477c6b7abb6baa078d20a434918a1b`.
El punto de comparación neuronal y sus limitaciones están en el
[benchmark 1C](model-benchmark-se.md). Se adelantó la ruta CPU de 3A:
la latencia de la IA no alcanzó el ritmo de lectura y en una tanda de 1C
se observó `VK_ERROR_DEVICE_LOST`, sin causa determinada.

## Configuraciones

| Caso | Implementación |
|---|---|
| A. Original | Decodificación y ajuste habitual del visor; no se escribe una copia. |
| B. Bicúbica | Primitiva CPU `Waifu2x.scaleBitmapNative` existente, solo para comparar escalado a 960 px de ancho. No se carga una red. |
| C. Nitidez | Máscara adaptativa de cinco muestras en luminancia, limitada al rango local y a cinco niveles. Usa la interpolación habitual. |
| D. Combinada | Suaviza discontinuidades débiles con la misma ventana, sin fijar una cuadrícula JPEG. A continuación aplica la nitidez con umbral más conservador. No se amplía el bitmap. |

`ImageFilter.kt` aplica efectos de tinta, ruido o relieve con buffers de
página completa; no se reutilizan para restaurar texto y color. No hay
Lanczos2 reutilizable ni se necesita escribir otro interpolador. A igual
encuadre, el lector sigue siendo responsable de escalar C y D al tamaño
visible en la pantalla. La falta de cambio de tamaño también evita
introducir una relación distinta entre segmentos Webtoon.

## Integración

- **Fast Restoration (SE)** es una selección experimental de `.dev` en el selector
  existente y requiere **Image enhancement**. La selección conserva los
  ajustes manuales y los perfiles neuronales. Una página limpia solo se
  procesa si el lector mantiene la restauración explícitamente activa.
- Trabaja con la solicitud opcional del `ImageEnhancer` y el decoder de Coil,
  fuera del hilo principal. El original lo dibuja su propia vista. El filtro
  CPU no prepara un modelo, no consulta Vulkan ni abre EGL. Los diagnósticos
  identifican el motor como `CPU fast`.
- Para la prueba de integración se usa el JPEG estático decodificado por
  Android, con sRGB de 8 bits opaco y sin gainmap; otros formatos conservan
  el original. La extensión o las dimensiones no se tratan como medida
  de degradación. El selector es explícito.
- Usa una copia 1× y siete filas de scratch; la segunda pasada reutiliza
  esa copia. Una corrección común de R/G/B mantiene las diferencias
  cromáticas dentro del filtro. No se tocan los extremos de la página o
  tira. Conserva originales transparentes, HDR y gamut amplio sin pasarlos
  por el filtro. La codificación WebP existente sigue siendo con pérdida.
- Conserva ambos lados nativos y la identidad de variante. No aplica el
  umbral neuronal del 80 %. Se usan como límites conservadores 2048 px
  por lado, 4 MP y una estimación de memoria antes de la decodificación
  completa. También se conserva el original si Android informa presión
  térmica severa. Se comprueba la cancelación por fila.
- `fast1-light-native` distingue algoritmo, revisión e intensidad fija.
  La salida 1× viene determinada por la fuente identificada por la página
  y variante, independientemente del viewport y los ajustes del modelo.
  Conserva el escritor atómico, WebP y las reglas de reintento de 1B.

## Reproducción

En `.dev`, usando el test `ReaderEnhancementCompletionTest` y el runner
`app.mihon.upscale.se.dev.test/androidx.test.runner.AndroidJUnitRunner`:

| Método | Argumentos |
|---|---|
| `benchmarkFastKernels` | `-e fastKernels true`. A/B/C/D con JPEG fuerte, blur y control limpio de 480×720, 600×900 y 720×1280. Cinco ensayos por caso, primero separado de la mediana caliente. |
| `benchmarkFastReader` | `-e fastReader original` o `fast`, `-e resolution 600x900` (también 480×720 y 720×1280). Recorrido real de vista y caché con una fuente sintética idéntica. |
| `benchmarkFastReader` | `-e fastReader sustained -e resolution 600x900`. Cambio de página cada 1,5 s en el fixture durante hasta 300 s. No simula descargas ni navegación real. |

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -Pdist=local
adb install -t -r app/build/outputs/apk/debug/app-debug.apk
adb install -t -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r \
  -e class 'eu.kanade.tachiyomi.ui.reader.viewer.ReaderEnhancementCompletionTest#benchmarkFastReader' \
  -e fastReader fast -e resolution 600x900 \
  app.mihon.upscale.se.dev.test/androidx.test.runner.AndroidJUnitRunner
adb exec-out run-as app.mihon.upscale.se.dev tar -cf - -C cache se-fast-reader > fast-reader.tar
```

`se-fast-kernels` conserva la tabla de kernels y las imágenes del cribado.
Los tiempos `FAST_PASS` usan reloj monotónico en microsegundos y se registran
por pasada; `ENCODED−WRITE_STARTED` incluye la escritura del flujo comprimido.
`SAVED−ENCODED` mide publicación/renombrado, no una escritura independiente
ni `fsync`. Las trazas de dibujo son del visor, no del panel.

## Resultados del filtro y A/B

Redmi Pad SE 11″ `xun`, Android 15/API 35, HyperOS
`OS2.0.209.0.VMUMIXM`, RAM visible 3 796 052 KiB. Pantalla física 1200 ×
1920; medición de latencias a 60 Hz. Se usó `.dev` y la tablet conectada.

Mediana de cuatro ensayos calientes del **kernel en ms [mín.–máx.]**:
excluye decodificación, WebP y visor. A dibuja normalmente y no tiene kernel.

| Fuente | A | B: bicúbica | C: nitidez | D: combinada | D: MP/s de entrada |
|---|---|---:|---:|---:|---:|
| JPEG 480×720 | — | 23,05 [19,06–27,91] | 40,24 [40,06–40,68] | 77,12 [76,90–80,02] | 4,48 |
| JPEG 600×900 | — | 23,05 [22,38–30,24] | 58,72 [58,46–59,17] | 112,60 [111,61–113,43] | 4,80 |
| JPEG 720×1280 | — | 37,89 [36,20–43,44] | 100,20 [94,68–105,46] | 176,02 [175,75–176,09] | 5,24 |
| Borroso 720×1280 | — | 41,69 [37,95–44,19] | 102,67 [93,79–106,66] | 174,10 [174,07–174,14] | 5,29 |

En JPEG 600×900, D dedicó 55,45 ms a suavizado y 55,42 ms a nitidez
(medianas por pasada, más copia). Es **372×** más rápido que el tramo
nativo de Real-ESRGAN (41,91 s) y **202×** que el de sudo (22,75 s)
en 1C, sobre el mismo JPEG, pero las redes produjeron una salida 2×.
Estas razones comparan tramos internos, no latencia de dibujo ni calidad equivalente.

La comparación visual usa el mismo encuadre a 560 px de ancho por panel,
y recortes al doble como comprobación. D reduce ligeramente algunas
irregularidades de JPEG cerca de letras y bloques débiles, visibles sobre
todo en recorte. C y D se parecen mucho en la página completa. B genera
más píxeles sin una ganancia clara respecto a A. En el control limpio
se aprecia pérdida ligera de rayado fino tras el resultado codificado;
en el blur no se recupera información perdida. Los resultados neuronales
de 1C dan bordes más definidos en el mismo JPEG, a mayor coste.
No se asignaron puntuaciones ni se evaluó manhua real autorizado. WebP
forma parte de la comparación final y puede contribuir a las diferencias;
las pruebas de píxel del filtro antes de codificar se verifican por separado.

## Extremo a extremo

Pasadas calientes de la ruta D en la app, cuatro por dimensión. Medianas
en ms; se conservaron dimensiones de entrada y salida. El tiempo de
procesamiento parte de `STARTED` e incluye decodificación y filtro,
pero no la escritura. La latencia visible parte del dibujo original.

| Entrada | Cola | Copia y filtro | Procesamiento | WebP + flujo | Caché lista | Lectura/validación | Original → mejorado | PSS muestreada |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| JPEG 480×720 | 0,5 | 74,26 | 83,5 | 64,5 | 149 | 5 | 485,5 [484–503] | 320 MiB |
| JPEG 600×900 | 0 | 111,54 | 122,5 | 93 | 215,5 | 6,5 | 569 [567–571] | 320 MiB |
| Borroso 720×1280, Webtoon | 1 | 184,21 | 198 | 155,5 | 356,5 | 9 | 467 [450–468] | 323 MiB |

El primer dibujo mejorado en frío tomó 883, 967 y 848 ms desde el
original, respectivamente. La primera pasada de suavizado en el proceso
fue notablemente más cara (p. ej., 388 ms a 600×900 frente a 55 ms
medianos calientes); el ensayo no aísla su causa. A 600×900, el filtro
caliente alcanza el objetivo secundario de 300 ms, no el de 100 ms.
El extremo a extremo queda dentro del objetivo inicial de 1 s en estas
tandas; el objetivo ideal de 500 ms no se alcanzó a 600×900.

Terminar el filtro no equivale a que sea visible: a 600×900 WebP/flujo
costó 93 ms, y de caché a dibujo se midieron unos
370 ms, incluida la transición paginada.
La publicación atómica fue de 0–1 ms. No se cambió la transición ni la
caché. Frente a 1C, la latencia original→dibujo mejorado en el mismo
JPEG 600×900 fue aproximadamente **75×** menor que Real-ESRGAN y
**42×** menor que sudo; no se equiparan sus resultados visuales.

En Webtoon se comprobó la altura y el `scrollY` de la tira al sustituir
el resultado. El control original a 720×1280 dio 85,5 ms desde la
asignación hasta el primer dibujo frente a 80,5 ms con D; cuatro
observaciones calientes por condición no soportan una afirmación de p95.
Para el control paginado no siempre se obtuvo `ORIGINAL_DRAWN`; el
benchmark separa el evento de disponibilidad del loader si no hay
dibujo confirmado. No se usa uno en lugar del otro para afirmar una
regresión o paridad de p95.
Los controles paginados se midieron hasta el callback de disponibilidad
del loader: 44,5 ms a 480×720 y 52,5 ms a 600×900. La PSS mediana
muestreada en esos controles fue de 317 y 316 MiB respectivamente;
en el control Webtoon de 720×1280, 320 MiB. Son muestras del proceso
completo, no un pico ni la memoria atribuible únicamente al filtro.

### Lote sostenido

**300,795 s, 201 páginas JPEG 600×900**, incluida la fría, a una cadencia
del fixture de aproximadamente 1,5 s. Las 201 llegaron a dibujo
mejorado antes de 1,5 s desde asignación; no hubo fallos, cancelaciones
ni resultados obsoletos. La caché estuvo lista antes del primer dibujo
de su propio original en **0/201 elegibles y 0/201 totales**: es una
prueba bajo demanda, no mide cobertura de precarga.

| Métrica, 200 calientes | p50 | p95 | Rango |
|---|---:|---:|---:|
| Copia y filtro | 123,81 ms | 134,41 ms | 105,02–140,58 ms |
| `STARTED` → resultado procesado | 140 ms | 148 ms | 113–156 ms |
| `STARTED` → caché | 233 ms | 246 ms | 207–287 ms |
| Asignación → dibujo original | 118,5 ms | 138 ms | 96–154 ms |
| Dibujo original → mejorado | 587 ms | 636 ms | 568–670 ms |
| PSS de la app, muestreada | 367 MiB | 390 MiB | 330–395 MiB |

Entre las primeras y las últimas 20 calientes, la mediana del filtro
pasó de 125,25 a 118,47 ms y la latencia visible de 603 a 586 ms:
no se observó degradación sostenida en ese intervalo. El estado
térmico fue `NONE`; la batería pasó de 31,4 a 31,5 °C, conectada
(12→11 %, no una medida aislada de energía). `gfxinfo` a mitad de
tanda: 2512 frames de la app, 52 janky (2,07 %), p95 15 ms. No es
una prueba comparativa de jank con el lector desactivado ni durante
scroll natural. No se hizo la sesión de 20–30 min ni el corpus de
20 páginas reales autorizado.

## Decisión

**Conservar el original en producción (versión 63).** D queda como
prototipo explícito de `.dev`: valida una ruta CPU rápida sin cambios
de motor, pero en las muestras disponibles la ventaja visual a tamaño
de lectura es pequeña y no justifica publicar el filtro. No hay base
para dos intensidades ni para ampliar un bitmap por defecto.

Para probar el prototipo sin ADB, copia `app/build/outputs/apk/debug/app-debug.apk`
a la tablet, ábrelo desde Archivos e instálalo como la app separada
`app.mihon.upscale.se.dev`. En un capítulo local JPEG, abre
**Ajustes del lector → Filtros**, activa **Image enhancement** y selecciona
**Fast Restoration (SE)**. Alterna con la mejora apagada al mismo zoom.
Para medición manual sigue [la guía de diagnóstico](diagnostics-se.md).
Desactiva la mejora para volver al original. La instalación release no
se modifica.

Siguiente evaluación recomendada: A/B ciego en manhua autorizado y control
limpio; medir el coste de WebP y la transición durante desplazamiento real
antes de elegir una ruta de producción. Este trabajo no modifica la
planificación, la precarga ni la política de caché.

## Verificación y archivos

- Gradle: `:app:assembleDebug`, `:app:assembleDebugAndroidTest`,
  `:app:compileReleaseKotlin` y `:app:testDebugUnitTest`, con `-Pdist=local`.
  Pasaron 28 casos JVM de recuperación, diagnóstico, resolución y
  precisión. No se ensambló ni firmó un nuevo release.
- Tablet `.dev`: 15 pruebas focalizadas correctas, incluidos casos de
  píxel con filas rellenadas y anchura impar,
  gradiente, color, borde fuerte, transparencia, dimensiones pequeñas,
  cancelación entre pasadas y aislamiento de claves; regresiones de
  sustitución y zoom, perfil neuronal, geometría Webtoon, cancelación,
  reintento, integridad de caché y omisión sin error de un PNG. También
  pasó la comprobación adicional de Webtoon al solicitar 90 Hz, pero
  Android seguía informando 60 Hz: no se verificó a 90 Hz efectivos.
  Se restauró el ajuste de pantalla. La instalación release de la tablet
  conservó su versión de referencia, código 60.
- Código: `FastRestoration.kt`, `TachiyomiImageDecoder.kt`,
  `ImageEnhancer.kt`, `ImageEnhancementCache.kt`, `EnhancementDiagnostics.kt`,
  `ReaderPreferences.kt`, `ColorFilterPage.kt` y la etiqueta de ajustes
  en `i18n/src/commonMain/moko-resources/base/strings.xml`. Tests en
  `FastRestorationTest.kt` y `ReaderEnhancementCompletionTest.kt`.
- [CSV consolidado](fast-restoration-se.csv). El ZIP local
  `app/release/fast-restoration-se-evidence.zip` contiene las trazas 0B/1B,
  JPEG sintéticos, resultados y láminas A/B, logs y muestras de batería
  y `gfxinfo`. El CSV tiene 411 registros, 180 del cribado de kernels.
  No contiene capítulos privados.
- APK `.dev` construido para revisión: `app/build/outputs/apk/debug/app-debug.apk`,
  SHA-256 `c97a58f81d066e80e5afa3b052ca4efa23e5d2f02d1bd9350e0bb7f7b87dcaba`.
