# 1C — Modelos existentes en la Redmi Pad SE

Base de rendimiento: `v1.3.24` upstream, `b69635f62bc06add90e9780654a50b6ad3597dc0`;
aplicación de prueba `.dev` de 1B, `3a5102276c55288e104fc19fb128de5b8da65860`;
ncnn `20260113`, compilado sin un SDK QNN instalado. Todos los modelos
se ejecutaron en la misma compilación de la app; se corrigió únicamente
el fixture de selección inicial del segmento Webtoon.

## Dispositivo

Redmi Pad SE de 11″ (`xun`, 23073RPBFL), Snapdragon 680, ARM64,
Adreno 610, 3 887 157 248 bytes de RAM detectada. Android 15/API 35,
HyperOS `OS2.0.209.0.VMUMIXM`, build `AQ3A.240829.003`, parche 2026-06-01.
Pantalla física 1200 × 1920; límite de refresco configurado de 60 Hz durante
la prueba. Vulkan 1.1.128, versión de driver cruda `2150002786`.
Las mediciones se hicieron con la tablet conectada y cargando.

## Auditoría acotada

Los nombres de archivo son relativos a `app/src/main/assets`. Cada nombre
de la tabla representa un par `.param`/`.bin`; los bytes y SHA-256 son del
`.bin` seleccionado. Los 39 pesos empaquetados incluyen variantes de escala,
ruido y estilo, no 39 arquitecturas.

| Candidato / ID | Par existente / bytes | Grafo y variante efectiva | Borde por lado |
|---|---|---|---:|
| Real-ESRGAN animevideov3 / 2, estilo anime | `realesrgan-models/v3-anime/x2` / 1 247 368 | Red residual compacta, PixelShuffle, rama de interpolación y salida interna 4× reescalada a 2× **dentro del grafo**. También hay archivos 3× y 4×. Sin selector de denoise. | 10 px |
| Waifu2x Fast / 5 | `waifu2x-models-upconv7/noise0_scale2.0x_model` / 1 106 248 | UpConv7: seis convoluciones válidas y una deconvolución con stride 2. RGB, 2×, niveles 0–3. El JNI elige `noise0_…` con el valor 0: el `.bin` de escala pura `scale2.0x_model` también existe, pero **no** es el archivo que abre esa opción. | 7 px |
| sudo UltraCompact / 18 | `sudo-ultracompact/2x-sudo-UltraCompact/2x-sudo-UltraCompact` / 1 218 904 | Red compacta con PixelShuffle 2× y rama residual de vecino más próximo. Conversión ncnn FP32 con canales permutados para el pipeline de la app. Sin selector de denoise. | 10 px |
| Real-CUGAN SE / 0 | `realcugan-models/up2x-{no-denoise,denoise1x,conservative}` / 2 573 648 cada uno | Grafo tipo U-Net en cascada, reducción espacial y conexiones de salto. A 2× existen no-denoise, niveles 1–3 y conservative; los `.bin` cambian aunque el `.param` de los tres citados sea idéntico. Hay variantes 3× y 4×, no una restauración SE 1× expuesta. | 18 px a 2× |
| W2xEX Omni Mini V2 / 8 | `w2xex-esrgan/Omni-MiniV2-W2xEX/Omni-MiniV2-W2xEX` / no empaquetado | La configuración ofrece 2×. Solo se encontró la ruta de descarga bajo demanda; sin pesos locales verificados, queda fuera. | 10 px configurados |
| AnimeJaNai v2 UltraCompact / 16 | `animejanai-ncnn-vulkan/animejanai-v2-ultra-compact-x2/animejanai-v2-ultra-compact-x2` / no empaquetado | La configuración ofrece 2×. Se incluye la atribución, no el par de pesos. Queda fuera. | 10 px configurados |

Firmas de `x2` anime `548a36f9c3f4ab8da56cd3b13badf23968bee207b396dad14d04b830e5f2ab2d`,
Fast `noise0` `e1d2c4d91be98e72c0d48d08626cbe7d879aa2b80f740133dcc0d860eabb4189`,
sudo `9ed1184eeaad5993d56bce6679d6c0c755e1109ef7fb6285f09c1cb5cd1f2e96`,
CUGAN sin denoise `7f135a712830b16678cb8247b9517308c5f3858fca9b10e1c3ad5ef6e261de0c`,
CUGAN nivel 1 `09373c4fddfd2a57fb4af5e516eba1b4c9caa132fd52ffd01bcaefee543bf7f6`.

- Procedencia anotada en `Waifu2x.kt`: Real-ESRGAN/Xintao, demostración ncnn
  20220424 (proyecto BSD-3-Clause); modelos SE de `nihui/realcugan-ncnn-vulkan`
  20220728 y UpConv7 `anime_style_art_rgb` de `nihui/waifu2x-ncnn-vulkan`
  20250915 (repositorios MIT). Esas licencias de proyecto no sustituyen
  una declaración separada sobre los pesos cuando no está en el árbol.
  El `ATTRIBUTION.txt` de sudo documenta CC BY-NC-SA 4.0 de los pesos y su
  conversión; el de AnimeJaNai también indica CC BY-NC-SA 4.0.
- Los cuatro probados usan ncnn y la misma entrada de bitmap de la app.
  El JNI elige GPU 0; usa la ruta fusionada cuando está disponible o
  Vulkan por etapas cuando el resultado/las capas no permiten fusionar.
  El padding indicado es el de esta integración, no una prueba del campo
  receptivo. No se cambia el guard de texturas periódicas ni se fuerzan
  dimensiones de tiras completas.
- `Waifu2x::load` pide `use_fp16_packed` **y** `use_fp16_storage` en la
  opción FP16. `Net::load_param` de ncnn 20260113 filtra esas banderas
  de forma independiente; la GPU anuncia packed, pero no storage ni
  arithmetic. Aun con ese filtrado, el selector FP16 cambia a la ruta por
  etapas: los shaders fusionados FP16 exigen storage. No hay dos ajustes
  existentes que cambien solo packed y mantengan la misma ruta. La ventaja
  aislada queda **sin medir**. Las muestras FP32 observadas reportan
  storage y arithmetic efectivos en 0.
- No hay backend CPU seleccionable en el lector para estos modelos. El
  constructor nativo admite `gpuid=-1` y hay ruta CPU/fallback, pero
  los inicializadores JNI de los cuatro pasan `0`. Los hilos auxiliares de
  Vulkan no equivalen a inferencia CPU. No se modificó JNI para comparar
  dos o cuatro hilos. No se probaron NPU, variantes grandes ni conversiones.

## Método y reproducción

`ReaderEnhancementCompletionTest.benchmarkBundledModel` amplía el fixture
existente del lector y usa el CSV 0B/1B. Arranca con el modelo descargado de
RAM, genera una caché nueva por página con identificadores sintéticos y
repite con el modelo retenido en RAM. «Frío» significa primer uso del modelo
en el proceso, no almacenamiento borrado; la extracción puede haber
quedado en disco. El primero de cada grupo también calienta gráficos y no
entra en la mediana caliente. Se verifica entrada sin reducción, salida
nativa y guardada de 2×, un solo intento y dibujo mejorado. Los hits no
cuentan como inferencia.

La comparación es interna a `.dev`: el CMake de esa variante no añade el
`-O2` del JNI release. En particular, los costes de la preparación y el
acabado CPU no deben trasladarse tal cual al APK firmado.

1. **A:** mismo JPEG de calidad 28, a 240 × 360 y 480 × 720, modelo 2×,
   Vulkan FP32, bloque 128, selector 0, tinta desactivada, pausa de bloque
   0 ms y perfil SE desactivado para variar solo la configuración ensayada.
   Se omite 480 × 720 con mediana nativa ≥8 s a 240 × 360. Un intento se
   corta a los 55 s de espera tras la carga del original.
2. **B:** finalistas por tiempo de procesamiento caliente en A y
   Real-ESRGAN como referencia, a 600 × 900. Caso adicional de segmento
   720 × 1280 borroso (escalado bilineal de una ilustración generada a mitad
   de tamaño) y control limpio para el finalista más rápido. El caso
   borroso ya se entrega al lector con la resolución declarada: no se
   reduce para la inferencia. Nivel 1 de CUGAN como comparación de
   restauración, contra el mismo JPEG de A.
3. **C:** solo el más rápido a 600 × 900; bloques 64, 192 y 256 a
   480 × 720 con el 128 de A como control. Todas las demás opciones se
   fijan. Lote corto posterior con el bloque de menor mediana.

Ejemplo (tablet de pruebas `.dev`; no usar el paquete release):

```sh
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest -Pdist=local
adb install -t -r app/build/outputs/apk/debug/app-debug.apk
adb install -t -r app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
adb shell am instrument -w -r \
  -e class 'eu.kanade.tachiyomi.ui.reader.viewer.ReaderEnhancementCompletionTest#benchmarkBundledModel' \
  -e name jpeg_sudo_480 -e model 18 -e resolution 480x720 -e tile 128 \
  -e trials 3 -e sample jpeg -e noise 0 app.mihon.upscale.se.dev.test/androidx.test.runner.AndroidJUnitRunner
adb exec-out run-as app.mihon.upscale.se.dev tar -cf - \
  -C cache/se-model-benchmark jpeg_sudo_480 > jpeg_sudo_480.tar
```

`sample`: `jpeg`, `blur`, `clean`; `seconds=300` ejecuta el lote térmico
con interrupción al alcanzar `SEVERE`. Para zoom/rotación no hay cambios de
producto: el fixture de zoom calcula la clave **después** del layout,
y repite el mismo caso con el perfil activo.

## Interpretación de las métricas

- **Nativo** = `PROCESSED − INFER_STARTED`: transferencias, inferencia y
  acabado nativo; no es tiempo puro de red. **Total** =
  `POSTPROCESSED − STARTED` y excluye la espera de cola y la escritura.
  **Caché** = `SAVED − STARTED`. **Dibujo** = `ENHANCED_DRAWN − ORIGINAL_DRAWN`.
- El CSV por ensayo conserva cada una de esas ventanas, dimensiones
  decodificadas/entrada/salida, backend solicitado y observado, fallos y
  muestras. La PSS es el máximo de las muestras del proceso durante el
  ensayo (mediana de esos máximos para la tabla), no el pico de RAM ni
  un contador de VRAM. Estado térmico 0 = `NONE`; 1 = `LIGHT`.
- Aceleración = mediana nativa de Real-ESRGAN / mediana nativa del
  candidato, solo para la misma fuente, resolución y bloque. Caudal =
  MEGApíxeles **de entrada** / segundos nativos. Con tres repeticiones
  se publican mínimo y máximo, no p95 de inferencia.

## Resultados comparables

Medianas de tres pasadas calientes por fila. Nativo: mediana
`[mín.–máx.]`. Todos los grupos A completados usaron Vulkan fusionado y
FP32, sin fallos, cancelaciones ni resultados obsoletos en esas pasadas.
La viabilidad de la última columna es una **estimación** para una sola
inferencia concurrente, no cobertura medida en un capítulo.

| Modelo | Backend | Precisión | Bloque | Entrada | Nativo (s) | Total (s) | Dibujo (s) | MP/s nativo | PSS (MiB) | Térmico | Calidad observada sobre JPEG sintético | Aceleración | Lectura rápida |
|---|---|---|---:|---|---:|---:|---:|---:|---:|---:|---|---:|---|
| Real-ESRGAN | Vulkan f. | FP32 | 128 | 240×360 | 6,30 [6,21–6,32] | 6,32 | 6,81 | 0,0137 | 379 | 0 | Contornos limpios; no recupera la línea de texto diminuto | 1,00× | No continua |
| Waifu2x Fast | Vulkan f. | FP32 | 128 | 240×360 | 5,18 [5,14–5,23] | 5,22 | 5,69 | 0,0167 | 382 | 0 | Persiste ruido junto a los contornos y el texto | 1,22× | No continua |
| sudo UltraCompact | Vulkan f. | FP32 | 128 | 240×360 | 3,41 [3,39–3,43] | 3,45 | 3,94 | 0,0253 | 371 | 0 | Atenúa bloques, pero tampoco reconstruye texto diminuto | 1,84× | Solo a cadencia baja con este tamaño |
| Real-CUGAN SE, sin denoise | Vulkan f. | FP32 | 128 | 240×360 | 9,96 [9,96–10,07] | 10,00 | 10,47 | 0,0087 | 400 | 0 | Bordes limpios, simplifica el rayado fino | 0,63× | No continua |
| Real-ESRGAN | Vulkan f. | FP32 | 128 | 480×720 | 25,18 [25,11–25,24] | 25,22 | 25,95 | 0,0137 | 384 | 0 | Texto y contorno nítidos; preserva mejor el rayado visible | 1,00× | No continua |
| Waifu2x Fast | Vulkan f. | FP32 | 128 | 480×720 | 20,46 [20,43–20,50] | 20,49 | 21,20 | 0,0169 | 382 | 0 | Mejora moderada; queda bandeado en el fondo | 1,23× | No continua |
| sudo UltraCompact | Vulkan f. | FP32 | 128 | 480×720 | 13,70 [13,69–13,78] | 13,74 | 14,49 | 0,0252 | 379 | 0 | Contornos limpios; halo claro leve cerca de ojos y piel | 1,84× | No continua |
| Real-ESRGAN | Vulkan f. | FP32 | 128 | 600×900 | 41,91 [41,90–41,99] | 41,96 | 42,89 | 0,0129 | 388 | 0 | Bordes más uniformes, halo poco visible | 1,00× | No continua |
| Waifu2x Fast | Vulkan f. | FP32 | 128 | 600×900 | 34,45 [34,40–34,48] | 34,51 | 35,40 | 0,0157 | 390 | 0 | Texto principal legible, limpieza moderada | 1,22× | No continua |
| sudo UltraCompact | Vulkan f. | FP32 | 128 | 600×900 | 22,75 [22,74–22,81] | 22,80 | 23,79 | 0,0237 | 377 | 0 | Suaviza el fondo y conserva el texto principal; halo leve | 1,84× | No continua |
| sudo UltraCompact | Vulkan f. | FP32 | 128 | 720×1280, borroso | 33,23 [33,23–33,26] | 33,29 | 34,38 | 0,0277 | 387 | 0 | Texto y bordes más claros, con halo y pérdida de rayado | — | No continua |

Inicialización fría, a 240 × 360: Real-ESRGAN 2,585 s, Fast 4,236 s,
sudo 1,896 s y CUGAN 4,813 s. Retenido el modelo, las medianas fueron
0, 0, 4 y 0 ms respectivamente. Caché lista en A a 480 × 720:
25,55 s (Real-ESRGAN), 20,79 s (Fast), 14,06 s (sudo).
El coste de CUGAN a 240 × 360 superó el corte de A, por lo que no se
midió a 480 × 720 en esta fase.
Al multiplicar por cuatro el área de entrada, el tramo nativo aumentó
aproximadamente cuatro veces en los tres modelos comparables. El binario
de Fast es menor que el de sudo, pero Fast tardó más: los bytes de pesos
por sí solos no ordenan el coste real del grafo y su integración.

El primer intento de Real-ESRGAN a 600 × 900 midió **42,623 s nativos**
y llegó a caché en **45,574 s** desde `STARTED`. Se asignó al visor,
pero no se registró un dibujo mejorado antes del límite de 55 s.
Es una traza parcial fría, no una mediana ni una prueba de fallo nativo.
Una repetición independiente alcanzó tres dibujos calientes válidos;
la tabla usa esas medidas, con caché en 42,42 s. En 600 × 900 guardaron
caché en 34,95 s (Fast) y 23,31 s (sudo).

El primer fixture de 720 × 1280 no encoló inferencia. Tras seleccionar
el segmento una vez visible, se obtuvieron tres trazas calientes válidas
con el renderizador de tiras. Caché en 34,10 s. No se extrapola la
aceleración a esta fuente borrosa: no hay referencia Real-ESRGAN a igual
resolución y contenido.

CUGAN nivel 1 / bloque 128 / 240 × 360: **10,328 s** nativos en el
ensayo frío que sí llegó a dibujo. En el primer ensayo caliente hizo
**10,133 s** nativos y publicó la caché, pero sin confirmación de dibujo
antes del límite. No hay una mediana caliente comparable de nivel 1.
En la lámina JPEG el nivel 1 limpia contornos sin volver legible el
texto diminuto; también atenúa líneas finas. No justifica subir denoise
por defecto. No hay restauración nativa 1× en los candidatos probados.

### Barrido de bloque: sudo, JPEG 480 × 720, Vulkan fusionado FP32

| Bloque | Nativo (s), mediana [mín.–máx.] | Total (s) | Dibujo (s) | MP/s nativo | PSS (MiB) | Térmico |
|---:|---:|---:|---:|---:|---:|---:|
| 64 | 18,16 [18,11–18,19] | 18,19 | 18,96 | 0,0190 | 370 | 0 |
| 128 | 13,70 [13,69–13,78] | 13,74 | 14,49 | 0,0252 | 379 | 0 |
| 192 | 14,10 [14,02–14,11] | 14,14 | 14,91 | 0,0245 | 376 | 0 |
| 256 | 11,80 [11,77–11,82] | 11,83 | 12,59 | 0,0293 | 377 | 0 |

256 es el bloque más rápido **para este candidato y esta dimensión**:
−13,9 % de tiempo nativo frente a 128, con PSS muestreada similar.
Los WebP 128/256, ambos de 960 × 1440, difieren en menos de
0,015 niveles de 255 por canal RGB de error absoluto medio en esta
muestra. Esa media no descarta costuras o cambios locales en otras
fuentes; se adjuntan las láminas. No se midió Real-ESRGAN con bloque 256,
así que no se publica una aceleración frente a él para esa fila.

### Lote sostenido: interrumpido por error de Vulkan

Objetivo de 300 s con sudo / 256 / 480 × 720. Duración observada de
instrumentación: **165,792 s**. Diez páginas llegaron a dibujo (una fría,
nueve calientes). El primer tiempo nativo fue 11,898 s; entre las
tres primeras y las tres últimas pasadas calientes la mediana cambió
de 11,757 a 11,740 s (−0,14 %; sin caída medible antes del fallo).
En pasadas calientes, PSS muestreada **374–378 MiB** y dibujo
**12,54 s** mediano. Estado térmico `NONE` en todas las muestras y
temperatura de batería 31,3→31,5 °C.

En la undécima página, `vkQueueSubmit` devolvió `-4`
(`VK_ERROR_DEVICE_LOST`) tras completar cinco de seis bloques; el
fallback por etapas también falló. El diagnóstico registró
`native_status=-6`, `unknown;reason=native_inference_or_output`
y sin reintento automático. El original ya estaba visible. La
instrumentación se detuvo; no se atribuye el fallo a temperatura,
ni se demuestra que el tamaño de bloque sea su causa. El bloque 256
no queda validado para uso sostenido. Tampoco se obtuvo una captura
`gfxinfo` final válida. No se completaron los cinco minutos previstos.

## Lectura continua: límite de capacidad

Para ritmo hipotético de un segmento cada `d` segundos y mediana de
procesamiento de `T`, el máximo sostenible aproximado es `min(1, d/T)`.
Es un techo de cómputo: el lector puede entregar menos por descargas,
cola, cancelación, escritura, temperatura, variación de tamaños y
velocidad de scroll. En Webtoon no hay equivalencia entre todos los
segmentos; faltan datos de posición vertical y velocidad reales.

| sudo UltraCompact, FP32 | Capacidad teórica | Cada 1 s | Cada 2 s | Cada 3 s | Cada 5 s |
|---|---:|---:|---:|---:|---:|
| 240×360 / 128, `T=3,450 s` | 0,290 imágenes/s | 29 % | 58 % | 87 % | 100 % |
| 480×720 / 128, `T=13,739 s` | 0,073 imágenes/s | 7 % | 15 % | 22 % | 36 % |
| 480×720 / 256, `T=11,834 s` | 0,085 imágenes/s | 8 % | 17 % | 25 % | 42 % |
| 600×900 / 128, `T=22,803 s` | 0,044 imágenes/s | 4 % | 9 % | 13 % | 22 % |
| 720×1280 / 128, `T=33,293 s` | 0,030 imágenes/s | 3 % | 6 % | 9 % | 15 % |

El 100 % del parche pequeño no demuestra que el archivo llegue antes
de visualizarse, ni se extiende a una página de manhua: su primera
presentación mejorada aun con el modelo caliente tarda 3,94 s desde
el original. La cobertura medida antes de llegada y el p95 de primer
frame durante lectura real requieren una traza de navegación independiente.

## Calidad, alcance y decisión de perfil

Sin originales o segmentos de manhua/manhwa autorizados en el corpus de
prueba, no se validó la restauración en contenido real ni se asignaron
puntuaciones. Las láminas A/B muestran el mismo JPEG original (interpolación
bicúbica) y el WebP que guardó la aplicación, con idéntico encuadre y tamaño.
Se compararon letras, borde de las caras, degradados, líneas paralelas y halos.
El texto más pequeño a 240 × 360 queda deformado o ilegible incluso en los
resultados que más limpian JPEG. En el JPEG a 480 × 720, Real-ESRGAN
mostró el mejor equilibrio visual de la lámina: contorno limpio, texto
principal legible y mejor separación del rayado fino. sudo es el candidato
eficiente en esas láminas, pero deja un borde claro donde Real-ESRGAN lo
atenúa. La observación no equivale a una clasificación ciega en la tablet
ni a un ganador de calidad para manhua real.

En el control limpio de 480 × 720, sudo conserva el texto principal,
pero añade un borde claro junto a los ojos y atenúa el rayado del parche
central que aún se veía en el original. Se consumió prácticamente el
mismo tiempo nativo que con JPEG fuerte (13,72 frente a 13,70 s).
Procesar automáticamente un original limpio en este caso tiene coste
y pérdida de detalle sin una mejora clara.

No hubo medición eléctrica aislada: el contador de carga mientras el
dispositivo carga no mide energía consumida por los modelos. No se
completó la matriz real de 16 manhuas y 4 controles manhwa, su A/B ciego,
la sesión de 20–30 min ni un benchmark de jank en scroll real.

**Categoría C provisional para lectura continua rápida.** sudo UltraCompact
es el candidato más eficiente medido y merece una revisión selectiva
con manhua real; no hay base para declararlo ganador visual ni para
reemplazar el perfil actual. Su ventaja no elimina el déficit de caudal.

Con esta evidencia, conservar el perfil de producción opcional y apagado:
animevideov3 2×, FP32, bloque 128, sin cambios a umbral, caps, caché ni
restauración explícita. El resultado no justifica publicar otra APK. Para
la siguiente fase, medir primero una ruta rápida de restauración
tradicional sobre fuentes autorizadas: interpolación como control,
deblocking ligero en JPEG y realce suave solo para fuentes limpias
borrosas. Conservar la IA como opción selectiva pendiente de A/B real.

## Verificación y artefactos

- `./gradlew :app:assembleDebugAndroidTest :app:testDebugUnitTest -Pdist=local`
  con `--tests` para `EnhancementRecoveryTest`, `EnhancementDiagnosticsTest`,
  `SeResolutionPolicyTest` y `QnnPrecisionPolicyTest`: 28 casos JVM
  correctos y APK de pruebas construido.
- 13 regresiones instrumentadas correctas en `.dev`: zoom con perfil apagado
  y activo, zoom de vista reciclada, selección y sustitución de pliego,
  restauración explícita tras omisión, altura y ancla de Webtoon, caché sin
  evento, reintento tras origen temporal, invalidación de caché corrupta,
  OOM sin reintento automático, cancelación con reemplazo de intento,
  marcador antiguo e I/O del escritor. Se conservó la instalación
  release de referencia (versionCode 60 en la tablet) y los cuatro APK
  anteriores. Las pruebas de zoom pasaron sin ampliar sus esperas;
  no aíslan la causa histórica de los timeouts de 1A.
- [CSV por ensayo](model-benchmark-se.csv). El ZIP local
  `app/release/model-benchmark-se-evidence.zip` incluye los CSV originales
  0B/1B, registros de las tandas y las láminas sintéticas con sus claves.
  Hay 75 filas, 71 válidas de extremo a extremo. El CSV conserva las
  cuatro trazas no válidas: dos sin dibujo tras guardar, una sin inferencia
  y el fallo de Vulkan. No se promedian con las ejecuciones válidas.
- Los cambios se limitan al fixture de benchmark, el fixture de zoom,
  este documento y el CSV. `git revert <commit-de-1C>` revierte la fase
  sin actualizar ni modificar la instalación release.
