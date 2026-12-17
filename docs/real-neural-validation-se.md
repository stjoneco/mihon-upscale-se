# 1C.1 — Superresolución neuronal sobre manhua real

Base: v1.3.24 (`b69635f62bc06add90e9780654a50b6ad3597dc0`); 2B.1
`ea0533171d8778624c54cd5dd2b332bfcf77300b`. Antecedentes:
[1C](model-benchmark-se.md), [2B.1](real-manhua-validation-se.md),
[2B](cache-presentation-se.md), [3A.1](perceptual-restoration-se.md).
Fase de decisión: no cambia código de producción, caché, precarga ni
concurrencia. No hay APK nuevo; el release sigue en 63.

## Muestras

| Muestra | Entrada al modelo | Motivo |
|---|---|---|
| `1.webp` | página 728×1030 | Referencia de baja resolución, contornos blandos e irregularidades junto al texto (única fuente degradada en 2B.1). |
| `2.webp` | página 800×1132 | Baja resolución relativamente limpia; texto sobre fondo texturado, arquitectura. |
| `5.webp`, segmento 3 | 700×2000 (`webtoon_seg_3`) | Segmento real del lector, JPEG calidad 100 producido por `ImageUtil.splitTallImageForReader`. Rostros, ojos, cabello, texto pequeño en globos, fondo oscuro y rojo saturado. Es la fuente más estrecha (ampliación 1,71× en pantalla), elegida antes de ver resultados neuronales y por contenido, no por resultado. |

No se añadió un control limpio: `6.webp` (1600 px) ya se omite por
límite de textura y ninguna otra fuente es más nítida que 2.webp. Los
originales autorizados se leyeron sin modificar, se copiaron solo a la
caché privada de `.dev` y se borraron al terminar. No están en Git ni en
el APK.

## Configuración

Redmi Pad SE `xun`, Android 15, `.dev`. Vulkan (ruta fusionada), FP32
(storage y aritmética FP16 efectivas = 0), escala 2×, bloque 128, sin tinta
ni denoise, una inferencia a la vez, sin preescalado (el fixture se
ejecutó con tamaño máximo 0 para conservar la anchura nativa). Dos vías:

- `validateRealNeural` (nueva prueba instrumentada): inferencia directa
  con `Waifu2x.initW2xEx`/`initRealESRGAN` y `processW2xEx`/`processRealESRGAN`;
  guarda la salida antes de codificar (PNG) y con la misma llamada del
  escritor neuronal (WebP con pérdida 90). Se detiene sin reintentar si
  la inferencia devuelve error.
- `benchmarkBundledModel` con `sample=real`: ruta completa del lector
  (decodificación, inferencia, caché, sustitución y dibujo), una pasada
  fría y una caliente.

El WebP de la caché real resultó byte a byte idéntico al de la prueba
directa (mismo SHA-256 en 2.webp y 5-03), así que «después de caché» es
el archivo que el lector muestra.

## Método visual

- A: original con interpolación bilineal al ancho real de lectura
  (1200 px físicos, medido en 3A.1). B: salida neuronal sin codificar,
  reducida a 1200 px. C: salida WebP90 de la caché, reducida a 1200 px.
  D: Real-ESRGAN (B y C). E: Edge WebP95 de 2B.1. Mismo encuadre en
  coordenadas de origen y misma escala final para todas.
- Ventanas: texto superior, globo inferior y ciudad (1); globo de texto y
  mano/arquitectura (2); globo y dos rostros (5-03). Coordenadas en el ZIP.
- Control de interpolación: original con Lanczos y con Lanczos + máscara
  de enfoque (radio 1,5, 80 %), simulado en el ordenador.
- El reescalado se simula en el ordenador (Pillow); no reproduce
  exactamente el muestreo de SSIV. Revisé las láminas en la pantalla del
  ordenador, a escala aproximada 1:1 con los píxeles de la tablet, no en
  la pantalla física de la tablet.

## Observaciones (IA)

| Muestra | sudo UltraCompact | Real-ESRGAN | Edge |
|---|---|---|---|
| 1 | **Mejora clara** en texto: desaparecen el moteado y los halos grises alrededor de las letras de globos y cabecera; trazos más firmes; contornos de criaturas más limpios. En la ciudad sube el contraste y dibuja contornos oscuros en tejados: más legible, pero en parte estructura inventada (reserva ligera). | Texto equivalente a sudo. En la ciudad convierte la textura en trazos oscuros sinuosos muy marcados: **regresión ligera** de textura. | Sin diferencia perceptible |
| 2 | **Mejora ligera pero útil**: letras y contornos más definidos y sin halos; la textura fina de las tejas azules queda algo más plana. | No evaluado | Sin diferencia perceptible |
| 5-03 | **Mejora clara**: pestañas, contorno de ojos, iris y mechones de pelo bien definidos frente al original blando; texto de globo más nítido. Sin deformación de letras ni rostros artificiales. | Similar a sudo, algo más suave en líneas finas; sin ventaja visible. | Sin diferencia perceptible |

- En ningún caso vi deformación de letras, cambios de color apreciables
  ni halos. El cambio medio de color es ≤ 2,2 niveles de 255.
- En negro puro, sudo genera un patrón periódico de 2 píxeles de amplitud
  0–2/255, invisible y eliminado por WebP90.
- Lanczos casi no difiere de bilineal. Lanczos + máscara de enfoque afila
  líneas, pero conserva y acentúa el moteado y los dientes de sierra del
  texto; sudo los elimina. Parte de la nitidez es imitable sin IA; la
  limpieza de artefactos alrededor de letras y líneas, no.
- Edge sigue sin diferencia perceptible frente al original (2B.1).

Ganancia de energía de gradiente a 1200 px frente al original bilineal
(indicador de definición, no de calidad):

| Muestra | sudo PNG / WebP90 | Real-ESRGAN PNG / WebP90 | Edge WebP95 |
|---|---:|---:|---:|
| 1 | +44,5 % / +43,8 % | +43,2 % / +42,6 % | +1,9 % |
| 2 | +53,2 % / +52,5 % | — | +2,8 % |
| 5-03 | +32,5 % / +31,7 % | +24,7 % / +23,9 % | +1,4 % |

**Caché:** WebP90 baja el PSNR frente a la salida sin codificar a 30–36 dB
en sudo (38–43 dB en Real-ESRGAN). Sin embargo, conserva el 97–98 % de
la ganancia de definición a tamaño de lectura y en las láminas no
distingo B de C. La pérdida de la caché no es una limitación relevante
aquí; la política neuronal no se cambió.

## Rendimiento

Inferencia directa (ms). sudo: dos pasadas por muestra (fría y caliente);
Real-ESRGAN: una pasada por muestra, solo 1 y 5-03.

| Modelo | Muestra | Entrada → salida | Init. fría | Nativo | WebP90 | Caché / origen |
|---|---|---|---:|---:|---:|---:|
| sudo | 1 | 728×1030 → 1456×2060 | 2168 | 30 333 / 30 063 | 886–900 | 733 / 209 KB |
| sudo | 2 | 800×1132 → 1600×2264 | — | 35 072 / 36 558 | 884–1413 | 413 / 114 KB |
| sudo | 5-03 | 700×2000 → 1400×4000 | — | 54 747 / 53 579 | 1285 | 461 / 677 KB* |
| Real-ESRGAN | 1 | 728×1030 → 1456×2060 | 2496 | 54 695 | 852 | 682 / 209 KB |
| Real-ESRGAN | 5-03 | 700×2000 → 1400×4000 | — | 97 841 | 1200 | 419 / 677 KB* |

\* El segmento lo recodifica el lector como JPEG calidad 100.

sudo procesa ≈ 0,026 MP/s (38,7 s por megapíxel de entrada), igual que en
1C con imágenes sintéticas; Real-ESRGAN es 1,8× más lento.

Ruta del lector con sudo (fría / caliente, ms):

| Caso | Inicio→caché | Caché→dibujo | Original→mejorado | PSS |
|---|---:|---:|---:|---:|
| 2.webp paginado (fundido 280 ms) | 38 094 / 36 089 | 740 / 715 | 38 788 / **36 783** | 342 / 394 MiB |
| 5-03 Webtoon | 57 487 / 55 551 | 437 / 434 | 57 953 / **56 004** | 338 / 404 MiB |

PSS en inferencia directa: 323–362 MiB. Estado térmico `NONE` en todas
las mediciones; batería 36,0–36,2 °C. Sin fallos, cancelaciones,
resultados obsoletos ni `VK_ERROR_DEVICE_LOST` en las 12 inferencias
(6 directas y 4 de lector con sudo, 2 directas con Real-ESRGAN). Son
pocas observaciones; no se calculan percentiles.

## Viabilidad de lectura continua (estimación)

Caudal = 1 / tiempo por unidad; cobertura máxima = mín(100 %, intervalo
de lectura / tiempo por unidad). Los segmentos de las tiras del usuario
miden 1,40–1,75 MP (media 1,54 MP de 28): ≈ 61 s por segmento medio con
sudo. No es cobertura medida.

| Tiempo por unidad | cada 2 s | cada 3 s | cada 5 s | cada 10 s |
|---|---:|---:|---:|---:|
| sudo, página 2.webp (36,1 s) | 5,5 % | 8,3 % | 13,9 % | 27,7 % |
| sudo, segmento 5-03 (55,6 s) | 3,6 % | 5,4 % | 9,0 % | 18,0 % |
| sudo, segmento medio (≈61 s) | 3,3 % | 4,9 % | 8,2 % | 16,4 % |
| Real-ESRGAN, 5-03 (≈99 s) | 2,0 % | 3,0 % | 5,1 % | 10,1 % |

Por distancia: a 1200 px de ancho, un segmento ocupa 2590–3430 px de
pantalla (1,35–1,8 pantallas). Leyendo una pantalla cada 5 s, llega un
segmento cada 7–9 s: sudo cubriría ≈ 11–16 %. Una cola más larga no
aumenta ese caudal.

## Preparación anticipada (estimación)

sudo, segmento medio ≈ 61 s. Almacenamiento WebP90 de 0,46 MB (densidad
de 5-03) a 1,5 MB (densidad de 1.webp) por segmento.

| Segmentos | Tiempo | Almacenamiento |
|---:|---:|---:|
| 5 | ≈ 5 min | 2,3–7,5 MB |
| 10 | ≈ 10 min | 4,6–15 MB |
| 20 | ≈ 20 min | 9–30 MB |
| 40 | ≈ 41 min | 18–60 MB |

Como referencia, la tira `7.webp` (8 segmentos) tardaría ≈ 8 min. La
inferencia continua más larga medida aquí es de unos 2,5 min; 40 minutos
de GPU con bloque 128 no están validados (en 1C el bloque 256 perdió el
dispositivo Vulkan a los 166 s). Batería y temperatura en esa duración
no se midieron.

- **Selectiva por página:** el usuario pide mejorar la página visible y
  espera 30–60 s; el original sigue visible. Coste acotado.
- **Capítulo por adelantado:** trabajo explícito del usuario, con el
  lector cerrado si lo pide; permite leer mejorado sin espera, a cambio de
  minutos de GPU y almacenamiento.
- **Lectura continua con inferencia simultánea:** no viable; cubre como
  mucho un 3–18 % según cadencia.

## Decisión

**B — IA visualmente útil, pero demasiado lenta.** sudo UltraCompact
mejora de forma visible a tamaño de lectura las tres muestras (dos
claras, una ligera), sobre todo texto y líneas, y conserva la mejora
tras la caché WebP90. Real-ESRGAN no aporta ventaja visible y es 1,8×
más lento, con más textura inventada en la ciudad. **Modelo recomendado:
sudo UltraCompact 2×, Vulkan FP32, bloque 128.** A 30–61 s por unidad, no
puede acompañar la lectura continua.

Respuestas: (1) sí; (2) sí, en texto y contornos de fuentes estrechas,
moderada en fuentes limpias; (3) no; (4) sí, de forma selectiva;
(5) precarga continua no, preparación explícita quizá; (6) no abandonar
la vía neuronal, pero no construir un planificador adaptativo para ella.

Siguiente fase recomendada: antes de cualquier planificador, validar una
**preparación explícita de capítulo** con sudo y bloque 128: un lote
sostenido de 20–40 segmentos reales que mida estabilidad Vulkan, térmica,
batería y almacenamiento. Si el lote no es estable, limitar la IA a la
mejora manual de la página visible. Edge puede retirarse del `.dev`.

## Limitaciones

- Tres muestras y una o dos inferencias cada una; la mejora no se
  generaliza a todo el contenido.
- La comparación visual usa reescalado simulado y una pantalla de
  ordenador; no se observó en la pantalla física de la tablet.
- Visor a 60 Hz efectivos; 90 Hz no validado.
- La estimación de cobertura asume trabajo serie a caudal medido y no
  incluye la precarga real del lector.

## Archivos y pruebas

- `ReaderEnhancementCompletionTest.kt`: prueba `validateRealNeural`;
  `benchmarkBundledModel` acepta `sample=real`, `webtoon` y `waitMs`;
  `withReader` acepta el tamaño máximo de procesamiento. Sin cambios de
  producción.
- Gradle (JDK 21, `-Pdist=local`): `assembleDebug` y
  `assembleDebugAndroidTest` correctos. En tablet: `validateRealNeural`
  para sudo y Real-ESRGAN y dos `benchmarkBundledModel` reales, todos
  correctos. La instalación de referencia (código 60) no se tocó.
- [CSV](real-neural-validation-se.csv): una fila por inferencia o pasada
  de lector, sin píxeles ni rutas. Imágenes, láminas y trazas en
  un archivo local privado (`mihon-se-1c1-evidencia-local.zip`), no publicado.
