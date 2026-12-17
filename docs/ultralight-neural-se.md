# 1D — Superresolución neuronal ultraligera

Base: v1.3.24 (`b69635f62bc06add90e9780654a50b6ad3597dc0`); 1C.1
`34313e68aa9c7f9b43686e56f949cd43a3f629a9`. Antecedentes:
[1C](model-benchmark-se.md), [1C.1](real-neural-validation-se.md),
[2B.1](real-manhua-validation-se.md). Fase experimental: no cambia código
de producción, perfil SE, caché, precarga ni concurrencia. No hay versión
64; el release sigue en 63.

## Inventario de modelos

`app/src/main/assets` contiene **39 `.bin` y 39 `.param`**:

| Familia | Archivos | Contenido |
|---|---:|---|
| Real-CUGAN SE | 11 | 2× (conservative, denoise 1/2/3, no-denoise), 3× (3), 4× (3) |
| Real-CUGAN Pro | 6 | 2× y 3×, conservative/denoise3x/no-denoise |
| Real-ESRGAN | 5 | anime x4, animevideov3 x2/x3/x4, general v3 x4 |
| Waifu2x CUNet | 9 | noise0–3 (1×), noise0–3 + scale 2× |
| Waifu2x UpConv7 | 5 | scale 2× y noise0–3 2× |
| Waifu2x «nose» | 1 | up2x-no-denoise |
| sudo UltraCompact | 1 | 2× (modelo 18) |
| SPAN NomosUni | 1 | 2× multijpg-ldl (fotográfico) |

- **W2xEX Omni Mini V2** (modelo 8), **Universal Fast** (6) y **Photo
  Small** (13) **no están incluidos**: el código los declara y los
  descarga en ejecución desde `huggingface.co/randomblock1/W2xEX-ESRGAN`
  (`Waifu2x.directSourceFor`).
- **AnimeJaNai v2 UltraCompact** (16): el directorio de activos existe,
  pero sin pesos; también se descarga en ejecución. No se evaluó (excluido).
- **Anime4K:** 7 shaders GLSL de bloc97 (MIT) en `assets/anime4k` y
  `anime4k.cpp` (EGL + `glReadPixels`). No contienen ACNet ni ArtCNN.
- No hay modelos exclusivos de QNN en los activos (esta compilación no usa QNN).

## Candidatos y procedencia

| Modelo | Fuente | Licencia | SHA-256 de los pesos usados |
|---|---|---|---|
| Omni Mini V2 | HF `randomblock1/W2xEX-ESRGAN`, solo `Omni-MiniV2-W2xEX.{param,bin}` | Waifu2x-Extension-GUI: **«free for PERSONAL USE ONLY»**, sin permiso de redistribución | param `9009d236…746313`, bin `85a03106…2c2b20` |
| ACNet F8B4 HDN / F8B4 / F8B8 HDN | Anime4KCPP **v3.2.0**, `core/include/AC/Core/Model/Param/ACNet.p` | MIT (núcleo; solo el módulo de vídeo es GPLv3) | `ACNet.p` `982de63c…348da` |
| ArtCNN C4F16 DS | el mismo núcleo, `Param/ArtCNN.p` (pesos de Artoriuz/ArtCNN) | MIT (Anime4KCPP y ArtCNN) | `ArtCNN.p` `92b2afdd…39d9d3` |

Hashes completos y modelos ncnn generados en el ZIP de evidencias. Solo se
descargaron esos archivos (no el paquete completo, ni FFmpeg, vídeo,
GUI, CUDA u OpenCL). Ningún peso nuevo está en Git ni en el APK. Omni
queda solo como recurso local por su licencia; ACNet y ArtCNN serían
redistribuibles con aviso MIT.

## Arquitecturas y coste teórico

MACs por píxel de entrada de la red (convoluciones; leídas del `.param`
o del código):

| Modelo | Estructura | Parámetros | MACs/px |
|---|---|---:|---:|
| sudo UltraCompact | 10 conv 3×3 de 64 canales + PReLU, PixelShuffle, residuo vecino más próximo, RGB | 304 716 | 303 552 |
| Omni Mini V2 | misma estructura con 24 canales | 45 156 | 44 712 |
| ArtCNN C4F16 DS | luminancia: conv 1→16, 4×(conv 16→16 + ReLU), conv 16→16 + residuo, conv 16→4 + PixelShuffle | 12 340 | 12 240 |
| ACNet F8B8 HDN | luminancia: conv 1→8, 8×(conv 8→8), PReLU, conv 8→4 + PixelShuffle + vecino más próximo | 5 116 | 4 968 |
| ACNet F8B4 HDN | igual con 4 bloques | 2 748 | 2 664 |

## Ruta de integración

Todas usan la ruta existente sin cambios: ncnn 20260113, Vulkan con pre y
postproceso fusionados, FP32 (storage/aritmética FP16 efectivas 0), bloque
128, padding 10, una inferencia a la vez, y el mismo JNI
(`Waifu2x.initW2xEx`/`processW2xEx`). La red recibe B, G, R en [0,1] con
padding por replicación en el borde de la imagen.

- **Omni:** archivos ncnn publicados, sin conversión.
- **ACNet y ArtCNN (ruta A, conversión a ncnn):** Anime4KCPP no publica
  ncnn. `tools/ultralight/anime4kcpp_ncnn.py` reordena los pesos de
  `[cout][ky·3+kx][cin]` a `[cout][cin][ky][kx]`, sin alterarlos, y
  añade el procesamiento de color de `Processor::process`:
  - BGR→YUV con los coeficientes de `rgb2yuv`;
  - red de luminancia;
  - croma interpolada 2×;
  - YUV→BGR con los de `yuv2rgb`.

  Todo con capas ncnn estándar: Convolution, PReLU, PixelShuffle, Interp,
  BinaryOp, Clip, Concat y Split.
- **Desviaciones documentadas frente a la referencia:**
  - La referencia escala la croma con Catmull-Rom (stb) y ncnn usa bicúbica a = −0,75. Afecta solo a la croma.
  - La referencia cuantifica Y/UV a 8 bits antes de la red y aquí se opera en float.
  - Los bordes de bloque los cubre el padding existente.
- **Verificación numérica:** `tools/ultralight/anime4kcpp_reference.py`
  reimplementa en Python el código C++ de referencia (convoluciones con
  borde replicado, PReLU/ReLU, residuo, pixel shuffle n = dy·2+dx) y lo
  compara con la salida de la tablet en recortes interiores:
  - **ACNet F8B4 HDN**, tres recortes 40×40: diferencia RGB máxima **0**.
  - **ArtCNN C4F16 DS**, dos recortes 28×28: diferencia RGB media 0 y máxima **1** nivel.

  No se compiló el binario de Anime4KCPP; la referencia es la
  transcripción de su código v3.2.0.
- **Carga en la tablet:** los `.param`/`.bin` se copiaron con `run-as` a la
  caché privada de `.dev`, en la ranura de descarga de W2xEX (modelo 8),
  y se borraron al terminar. Así no hizo falta tocar producción.
- **Descartadas sin implementar:**
  - **GLSL** (ACNetGLSL, Anime4K): requiere adaptar directivas mpv a GLES y lectura de vuelta.
  - **Núcleo CPU** de Anime4KCPP: compilar una nueva dependencia nativa.
  - **Komai:** no se necesitó.

## Rendimiento (Redmi Pad SE, Android 15, `.dev`)

Medianas de 3 pasadas calientes (más 1 fría excluida). sudo: pasadas de
1C.1 y cribado nuevo. «Total» = inferencia + WebP90 de la caché. En el
lector: de inicio a caché y de original a dibujo.

| Modelo | Backend | Precisión | Dimensiones | Parámetros | Tiempo nativo | Tiempo total | Calidad visual | PSS | Aceleración vs. sudo | Viabilidad |
|---|---|---|---|---:|---:|---:|---|---:|---:|---|
| sudo UltraCompact | ncnn Vulkan | FP32 | 700×2000 → 1400×4000 | 304 716 | 53,6–54,7 s | 55,6 s (lector: inicio→caché) | Mejor; limpia texto | 362–404 MiB | 1× | Solo preparación |
| Omni Mini V2 | ncnn Vulkan | FP32 | 700×2000 → 1400×4000 | 45 156 | 14,0 s | 15,3 s | Mejora ligera | 381 MiB | 3,8× | Insuficiente |
| ACNet F8B4 HDN | ncnn Vulkan | FP32 | 700×2000 → 1400×4000 | 2 748 | 3,07 s | 4,2 s | Mejora ligera | 377 MiB | 17,5× | Rápido, poca mejora |
| ACNet F8B8 HDN | ncnn Vulkan | FP32 | 700×2000 → 1400×4000 | 5 116 | 5,02 s | 6,2 s | ≈ F8B4 | 377 MiB | 10,7× | Sin ventaja |
| **ArtCNN C4F16 DS** | ncnn Vulkan | FP32 | 700×2000 → 1400×4000 | 12 340 | **5,05 s** | **6,2 s** (lector **6,3 s**) | **Mejor ligera** | 383–419 MiB | **10,6×** | **Selectiva / casi continua lenta** |
| Control sin red | ncnn Vulkan | FP32 | 700×2000 → 1400×4000 | 0 | 1,03 s | 2,2 s | — | 377 MiB | — | Coste de integración |

Otras dimensiones (inferencia caliente):

| Modelo | 240×360 sintético | 1.webp 728×1030 | 2.webp 800×1132 |
|---|---:|---:|---:|
| sudo | 3,52 s | 30,06 s | 36,56 s |
| Omni Mini V2 | 0,96 s | 7,92 s | 9,20 s |
| ACNet F8B4 HDN | 0,26 s | 1,77 s | 2,02 s |
| ACNet F8B8 HDN | — | 2,85 s | 3,32 s |
| ArtCNN C4F16 DS | — | 2,84 s | 3,32 s |
| Control sin red | — | 0,26 s | 0,75 s |

Inicialización en frío: 1,4–2,5 s; después 2–3 ms. WebP90 de la caché:
0,8–1,2 s por unidad, igual para todos; es ya el 19–24 % del total en
ArtCNN. Las aceleraciones se comparan en la misma imagen. El tiempo no
escala con los MACs: el control muestra un coste fijo de integración de
0,26–1,03 s, y Omni, con 3,7× más MACs que ArtCNN, tarda solo 2,8× más.

**Lector completo con ArtCNN** (modelo cargado en el lector real; fría /
calientes):

| Caso | Inicio→caché | Caché→dibujo | Original→mejorado |
|---|---:|---:|---:|
| 2.webp, paginado (fundido 280 ms) | 6,61 / 4,09–4,13 s | 0,67–0,78 s | 7,34 / **4,74–4,83 s** (sudo: 36,8 s) |
| 5-03, Webtoon | 8,71 / 6,28–6,30 s | 0,41 s | 9,14 / **6,71–6,73 s** (sudo: 56,0 s) |

**Prueba sostenida, ArtCNN** (≈ 5 min, 296 s de trabajo, 1 → 2 → 5-03 en
bucle): 63 inferencias sin fallos, sin `VK_ERROR_DEVICE_LOST` ni resultados
inválidos. La latencia no deriva:

| Muestra | Primeras 2 pasadas | Últimas 2 pasadas | Mediana |
|---|---|---|---:|
| 1.webp | 2,83 / 2,82 s | 2,84 / 2,77 s | 2,84 s |
| 5-03 | 5,08 / 5,09 s | 5,07 / 5,03 s | 5,06 s |

PSS de 332–381 MiB. Estado térmico `NONE` antes, durante y después;
batería 36,1→35,9 °C, conectada. Sin cancelaciones (la prueba directa no
cancela). No se midió consumo energético. Cinco minutos no validan
sesiones de 40 minutos.

## Evaluación visual (IA)

Para cada muestra comparé, con el mismo encuadre y al ancho de lectura de
1200 px (reescalado bilineal simulado en el ordenador):

- original;
- original con Lanczos + máscara de enfoque;
- Edge (WebP95);
- sudo (WebP90);
- cada candidato, sin codificar y tras WebP90.

Las ventanas son las mismas de 1C.1: texto, globo y ciudad (1); texto y
arquitectura (2); globo y dos rostros (5-03). Revisé las láminas en la
pantalla del ordenador, no en la de la tablet.

| Modelo | 1.webp (degradada) | 2.webp | 5-03 |
|---|---|---|---|
| sudo (referencia 1C.1) | Mejora clara: letras firmes y limpias | Mejora ligera útil; aplana textura de tejas | Mejora clara |
| Omni Mini V2 | Sin diferencia útil en texto; contornos algo más firmes | Mejora ligera | Mejora ligera; limpia como sudo, define la mitad |
| ACNet F8B4 HDN | Mejora ligera, apenas visible en texto | Mejora ligera | Mejora ligera |
| ACNet F8B8 HDN | ≈ F8B4 (algo menos moteado, no visible) | ≈ F8B4 | ≈ F8B4 |
| ACNet F8B4 neutro (control, 2 y 5-03) | — | ≈ HDN | ≈ HDN |
| **ArtCNN C4F16 DS** | **Mejora ligera pero útil**: letras y contornos casi tan definidos como sudo, pero conserva halos y moteado alrededor de las letras | **Mejora ligera pero útil**: líneas firmes y mejor conservación de la textura que sudo | **Mejora clara**: ojos, pestañas, pelo y texto muy cerca de sudo |

- **Fallos visuales:** en ningún candidato vi letras deformadas, rostros
  artificiales, halos nuevos, cambios de color (desplazamiento medio
  ≤ 0,6/255 en ArtCNN), banding, ni pérdida del desenfoque o del grano.
- **ArtCNN en la ciudad de 1.webp:** más fiel que sudo, sin contornos
  oscuros inventados.
- **Frente a Lanczos + enfoque:** ArtCNN no exagera el moteado ni los
  dientes de sierra.
- **Frente a Edge:** todos los candidatos son visibles; Edge sigue sin
  diferencia perceptible.
- **Caché:** en las láminas no distingo la salida sin codificar de la
  almacenada en WebP90 (en sudo, 1C.1 midió que conserva el 97–98 % de la
  ganancia de definición).

Indicadores a 1200 px tras WebP90, frente al original bilineal. No son
puntuaciones de calidad:

| Muestra | Indicador | Edge | sudo | Omni | ACNet B4 HDN | ACNet B8 HDN | ArtCNN DS |
|---|---|---:|---:|---:|---:|---:|---:|
| 1 | energía de gradiente | +1,9 % | +43,8 % | +32,6 % | +29,2 % | +30,9 % | **+41,4 %** |
| 1 | moteado junto al texto | +0,6 % | −12,7 % | +1,6 % | −6,4 % | −14,0 % | +2,3 % |
| 2 | energía | +2,8 % | +52,5 % | +19,8 % | +15,6 % | +15,8 % | +22,5 % |
| 5-03 | energía | +1,4 % | +31,7 % | +16,8 % | +16,9 % | +17,1 % | +22,2 % |
| 5-03 | moteado | −2,4 % | −26,6 % | −29,9 % | −26,4 % | −30,5 % | −22,5 % |

## Cobertura y preparación (estimación con ArtCNN)

No es cobertura medida. Estimación con el tiempo del lector
(inicio→caché 6,3 s para 1,40 MP ≈ 4,5 s/MP), aplicada a los segmentos
del usuario (1,40–1,75 MP, media 1,54 MP): **≈ 6,9 s por segmento medio**
(6,3–7,9 s).

| | cada 2 s | cada 3 s | cada 5 s | cada 10 s |
|---|---:|---:|---:|---:|
| ArtCNN (≈ 6,9 s) | 29 % | 43 % | 72 % | 100 % |
| sudo (≈ 61 s, 1C.1) | 3 % | 5 % | 8 % | 16 % |

Por distancia: con una pantalla cada 5 s llega un segmento cada 7–9 s.
ArtCNN cubriría ≈ 100 % con muy poco margen, frente a 11–16 % con sudo.
Preparar 5, 10, 20 y 40 segmentos con ArtCNN costaría ≈ 35 s, 1,2 min,
2,3 min y 4,6 min, y entre 0,46 y 1,6 MB por segmento en WebP90 (40
segmentos: 18–63 MB). Una cola más larga no aumenta el caudal.

## Clasificación

**B — Superresolución ultraligera selectiva.** **Modelo recomendado:
ArtCNN C4F16 DS, ncnn Vulkan FP32, bloque 128.**

- **Rendimiento:** es 10,6× más rápido que sudo en inferencia y 8,3× en
  el lector (5-03: 56,0 → 6,7 s). Es estable en 5 minutos y no necesita
  capacidades no anunciadas.
- **Calidad:** obtiene la mayor parte de la definición de sudo, con mayor
  fidelidad de textura. No iguala su limpieza de artefactos alrededor del
  texto degradado.
- **Por qué no es A:** con 6–7 s por segmento no acompaña una lectura
  rápida (2–3 s por segmento).
- **ACNet F8B4 HDN:** es la opción más rápida (3,1 s) pero aporta menos
  definición visible.
- **Omni Mini V2:** descartado por lento y por licencia.
- **ACNet F8B8 HDN:** descartado por no aportar mejora visible.
- **sudo:** sigue siendo el mejor en limpieza de texto muy degradado.

**Siguiente fase recomendada:** integración mínima de ArtCNN C4F16 DS como
modelo experimental opcional (activos MIT con aviso, misma ruta
`initW2xEx`, nueva clave de caché). Después, medir en el lector real la
cobertura de la precarga existente a ritmo moderado, antes de diseñar
cualquier planificador adaptativo (2A). Mantener sudo como opción de
máxima limpieza para páginas muy degradadas o preparación de capítulos.

## Limitaciones

- Tres muestras reales y un cribado sintético; la mejora no se
  generaliza a todo el contenido.
- Reescalado de presentación simulado; láminas vistas en el ordenador,
  no en la tablet.
- Visor a 60 Hz efectivos; 90 Hz no validado.
- El lector completo solo se midió con ArtCNN; para el resto, inferencia
  directa + WebP90.
- La croma de ACNet/ArtCNN usa bicúbica −0,75 en lugar de Catmull-Rom.
- No se evaluaron rutas GLSL ni CPU, ni dos/cuatro hilos de CPU.

## Archivos y pruebas

- `ReaderEnhancementCompletionTest.kt`:
  - `validateRealNeural` acepta el modelo 8, la entrada sintética 240×360,
    hasta 5 pasadas y un modo sostenido (`seconds`);
  - `benchmarkBundledModel` acepta el modelo 8.
- `tools/ultralight/anime4kcpp_ncnn.py` (exportador) y
  `tools/ultralight/anime4kcpp_reference.py` (verificador). Regeneran de
  forma idéntica byte a byte los modelos probados.
- Gradle (JDK 21, `-Pdist=local`): `assembleDebug` y
  `assembleDebugAndroidTest` correctos.
- **Pruebas en la tablet, todas correctas:**
  - 10 de `validateRealNeural`: cribados de sudo, Omni y ACNet; muestras de
    Omni, ACNet B4 HDN, B8 HDN, B4 y ArtCNN; control sin red; sostenida.
  - 2 de `benchmarkBundledModel` con ArtCNN (3 pasadas cada una).
- Se borraron los archivos privados y la ranura del modelo 8 de `.dev`; la
  instalación de referencia (código 60) no se tocó.
- [CSV](ultralight-neural-se.csv): 145 filas, sin píxeles ni rutas.
  Láminas, salidas, modelos ncnn y trazas en
  un archivo local privado (`mihon-se-1d-evidencia-local.zip`), no publicado.
