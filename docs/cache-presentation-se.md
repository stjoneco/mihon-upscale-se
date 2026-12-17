# 2B — Caché y presentación de Fast Restoration (SE)

Base: v1.3.24 (`b69635f62bc06add90e9780654a50b6ad3597dc0`); 3A.1
`c30c91b2c45fb8b492a38591546e2dc9548fef16`. Antecedentes en
[restauración perceptual](perceptual-restoration-se.md),
[3A](fast-restoration-se.md), [1C](model-benchmark-se.md) y
[recuperación](recovery-se.md). Solo se modifica la ruta Edge de `.dev`;
la codificación y la transición neuronales no cambian. No hay release 64.

## Recorrido auditado

| Paso | Función real |
|---|---|
| Filtro y entrega al escritor | `TachiyomiImageDecoder.restoreFast` → `ImageEnhancementCache.enqueueSaveToCache` (canal rendezvous, propiedad del bitmap) |
| Codificación y escritura | `ImageEnhancementCache.writeToCache`: `.tmp` + `renameTo`, comprobación de generación |
| Disponibilidad | bucle de `saveScope` emite `CacheEvent.Saved` tras publicar |
| Observación y lectura | `ReaderPageImageView.startEnhancementPolling` recibe el evento; `readCachedImage` lee el archivo y valida con una decodificación a 1/32 |
| Asignación | `setProcessedSource` → paginado `animateProcessedSwap`; Webtoon `setStripImage` |
| Decodificación del visor | SSIV nuevo debajo del original hasta `onReady` |
| Transición | `startProcessedSwapTransition` (fundido de 280 ms y recorte por mitad en pliegos) → `completeProcessedSwapTransition` |
| Primer dibujo | `observeDiagnosticDraw` registra `ENHANCED_DRAWN` |

El fundido existía desde v1.3.24 para que una salida neuronal, a menudo
distinta del original, no apareciera de golpe. El SSIV de reemplazo ya
está decodificado y colocado cuando empieza; la retirada del original
ocurre en un `post`, nunca en `onDraw`. Webtoon no tiene esa transición.
`PagerPageHolder.renderPage` muestra directamente un resultado ya
almacenado en el primer enlace (`initialCache`); el fixture mide el caso
de sustitución desde caché en un visor ya abierto.

## Cambios

- `FastRestoration.Codec`: WebP90, WebP95 o WebP sin pérdida. La clave
  `fast3-edge-native-<códec>` incluye algoritmo, revisión, tamaño nativo
  y codificación; `writeToCache` toma el formato de la clave. Las
  entradas `fast1`/`fast2` (WebP90) no se reutilizan ni se borran: las
  retira el recorte existente por tamaño. **Predeterminado: WebP95.**
- Edge en paginado: **sustitución inmediata** cuando el SSIV nuevo está
  listo (0 ms). Las rutas neuronales conservan 280 ms. Webtoon no cambia.
- Los dos valores son mutables solo para el benchmark `.dev`; no hay menú.
- Se conservan escritura atómica, integridad, generación, variantes,
  marcadores, recuperación y propiedad de bitmaps. No se añaden copias
  ni referencias.

## Formato: medición y evaluación visual

Mismo bitmap Edge de `1.webp` (728×1030) antes de codificar; cuatro
pasadas calientes en la tablet. La decodificación es `BitmapFactory`
del archivo. Se comprobó por píxel que WebP sin pérdida y PNG devuelven
exactamente el bitmap (ARGB opaco).

| Códec | Codificar | Decodificar | Tamaño | PSNR vs. Edge sin codificar |
|---|---:|---:|---:|---:|
| WebP90 (anterior) | 243,4 ms | 31,7 ms | 263 386 B | 41,49 dB |
| **WebP95** | 261,2 ms | 36,6 ms | 327 512 B | 44,34 dB |
| WebP sin pérdida | 398,5 ms | 28,5 ms | 959 082 B | exacto |
| PNG | 327,2 ms | 26,3 ms | 1 475 054 B | exacto |

Control sintético limpio 600×900: WebP90 100,8 ms / 29 670 B / 44,04 dB;
WebP95 104,9 ms / 40 380 B / 45,43 dB; sin pérdida 102,8 ms / 158 166 B.
Como referencia, el propio Edge cambia `1.webp` en 41,16 dB de PSNR
(36,67 dB en la ciudad): el error WebP90 tiene la misma magnitud que la
mejora que se quiere conservar.

**Inspección visual (realizada por la IA sobre las imágenes del ZIP):**

- A escala real de lectura (728 → 1200 px), Edge oscurece y define algo
  los trazos de las letras en los globos y el texto superior. La mejora
  es pequeña: el texto ya era legible y no se recuperan detalles
  perdidos. No se observaron halos, cambios de color ni banding en hielo,
  piel o degradados; en la ciudad aumenta ligeramente el contraste de
  tejados, también el de sus irregularidades.
- Ampliado 3–4×, WebP90, WebP95 y Edge sin codificar no se distinguen
  en letras ni en tejados de `1.webp`.
- En el control limpio ampliado 3×, **WebP90 deja bloques visibles en el
  degradado azul** junto al rayado fino; WebP95 los reduce a un rastro
  apenas perceptible; el rayado se conserva en los tres. Es la diferencia
  visual concreta que justifica abandonar WebP90.
- No hay otras imágenes reales autorizadas; la evidencia real es una
  sola página más controles sintéticos.

**Decisión de formato: WebP95.** Conserva visualmente lo que Edge añade
y evita los bloques de WebP90 en degradados planos, por +18 ms de
codificación y +24 % de tamaño. WebP sin pérdida es exacto, pero no
mostró una diferencia visible frente a WebP95 a tamaño de lectura y
añade unos 190 ms en paginado, 217 ms en Webtoon y 2,9× de almacenamiento.

## Presentación: transición

`1.webp` en paginado, cuatro pasadas calientes (mediana [mín.–máx.]):

| Configuración | Caché lista | Caché→dibujo | Transición | Original→mejorado |
|---|---:|---:|---:|---:|
| WebP90 + 280 ms (3A.1) | 411,5 ms | 430,5 ms | 293,5 ms | 827 [819–836] |
| WebP95 + 280 ms | 430 ms | 439,5 ms | 295 ms | 853 [852–853] |
| WebP sin pérdida + 280 ms | 618 ms | 445 ms | 295 ms | 1045,5 [1019–1070] |
| WebP95 + 100 ms | 429,5 ms | 255,5 ms | 110,5 ms | 668,5 [668–669] |
| **WebP95 + inmediata** | 430 ms | 153,5 ms | 0 ms | **567 [565–600]** |
| WebP sin pérdida + inmediata | 611,5 ms | 163,5 ms | 0,5 ms | 758 [717–800] |

Desglose con WebP95 inmediata: procesar 162,5 ms (filtro 125,6 ms),
WebP+flujo 266,5 ms, publicación y evento ≈2 ms, lectura y validación
39 ms, decodificación del visor 100,5 ms, del fin de la sustitución al
dibujo 10,5 ms. En frío: 798 ms (antes 1066 ms).

**Selección: sustitución inmediata para Edge.** Es la de menor latencia,
y el reemplazo ya está listo antes de mostrarse, así que no hay fotograma
vacío. Las regresiones de zoom (perfil SE apagado y activo), zoom diferido,
pliego por mitades, segunda sustitución y una prueba específica de la
sustitución inmediata con zoom 2× pasaron. La diferencia visual de Edge
es sutil, por lo que el cambio instantáneo no introduce un salto
apreciable; para salidas neuronales, con diferencias mayores, se
conserva el fundido. No se pudo comprobar visualmente la ausencia de
destellos en pantalla: la verificación es estructural y por pruebas.

**Resultado ya almacenado** (página nueva con caché existente, visor
abierto): asignación→dibujo mejorado **287 ms** [253–320] inmediata
frente a 557 ms [518–619] con 280 ms; 15 observaciones cada una.

## Webtoon y sintéticos

| Caso | Original→mejorado | Caché→dibujo |
|---|---:|---:|
| `1.webp` Webtoon, WebP90 | 558,5 ms | 126 ms |
| `1.webp` Webtoon, **WebP95** | 584 ms | 138,5 ms |
| `1.webp` Webtoon, sin pérdida | 801,5 ms | 153,5 ms |
| Sintético 600×900, WebP90 + 280 ms | 552,5 ms | 379 ms |
| Sintético 600×900, **WebP95 + inmediata** | 266 ms | 89 ms |
| Segmento sintético 720×1280 Webtoon, WebP95 | 433,5 ms | 90,5 ms |

Webtoon no se modificó; WebP95 le cuesta +25,5 ms, por debajo del
objetivo de 600 ms. Se verificaron altura y ancla en la sustitución.

## Estabilidad, memoria y almacenamiento

Lote de 300,4 s con WebP95 + inmediata (sintético 600×900, cadencia
≈1,5 s, bajo demanda): **201 páginas**, sin fallos, cancelaciones ni
resultados obsoletos; 201/201 mejoradas antes de 1,5 s desde la
asignación. Filtro p50 97,5 / p95 108,6 ms; caché lista 208/221 ms;
original→mejorado **283/318 ms** [217–351] (3A.1: 569/602 ms);
primeras y últimas 20 calientes: 283 y 283,5 ms. PSS muestreada
330–392 MiB (mediana 367). Estado térmico `NONE`; batería 36,4 °C
estable, conectada. `gfxinfo` a mitad del lote: 1031 frames, 2,33 %
janky, p95 13 ms, p99 23 ms. El visor informó 60 Hz efectivos aunque
el ajuste del sistema pedía 90 Hz. No mide precarga ni lectura real
prolongada, ni cobertura antes de llegada.

PSS en los ensayos paginados: 315–333 MiB, sin diferencia relevante por
formato o transición. Caché por página de `1.webp`: 263 KB (WebP90) →
328 KB (WebP95); fuente original 209 KB.

**Copias:** la copia del bitmap antes de filtrar cuesta ≈1,5 ms y es
necesaria porque el original sigue en Coil. Ahora la codificación WebP
es el tramo mayor (≈47 % del tiempo hasta el dibujo en paginado). Entregar
el bitmap directamente al visor ahorraría codificar, leer y decodificar
(≈400 ms), pero cambia la propiedad del bitmap entre escritor y SSIV,
que decodifica desde flujo; se aplaza por invasivo.

## Pruebas

- Gradle (JDK 21, `-Pdist=local`): `assembleDebug`,
  `assembleDebugAndroidTest`, `compileReleaseKotlin` y 28 pruebas JVM.
  APK experimental `app/build/outputs/apk/debug/app-debug.apk`
  (`app.mihon.upscale.se.dev`, versionCode 63), SHA-256
  `ebf484f3cd668c1c459cd21df9a80d06d7c3e98031b6659ae0048f87ec9843e1`;
  reempaquetado con el mismo código fuente probado en la tablet.
- Tablet `.dev`, 35 ejecuciones correctas: dos cribados de códec, 14 de
  lector (paginado, caché almacenada, Webtoon, sintéticos), clave por
  códec y escritor sin pérdida exacto, receta Edge, cancelación,
  aislamiento de caché, sustitución inmediata con zoom, zoom durante la
  sustitución con perfil SE apagado y activo, zoom diferido, pliego por
  mitades, segunda sustitución, omisión de PNG, Webtoon SE, restauración
  explícita, caché corrupta, reintento, cancelación con reemplazo,
  instantánea obsoleta, error de E/S del escritor y lote sostenido.
  Ninguna inicializó ncnn. La referencia privada se borró de `.dev`; la
  instalación release (código 60) no se tocó.
- [CSV](cache-presentation-se.csv): kernels, códecs y páginas, sin
  píxeles ni rutas al contenido. Las imágenes están en
  un archivo local privado (`mihon-se-2b-evidencia-local.zip`), no publicado.

## Clasificación y siguiente fase

**B.** El recorrido quedó resuelto: WebP95 conserva visualmente la
mejora, y la sustitución inmediata baja la latencia paginada de 827 a
567 ms con `1.webp` y de 569 a 283 ms en el lote sostenido, sin errores.
Pero la mejora de Edge es pequeña a tamaño de lectura y está validada
sobre una sola página real. Por eso Edge sigue siendo experimental en
`.dev`, desactivado por defecto, y **no se publica la versión 64**.

Siguiente paso recomendado: validar Edge con varias páginas reales más
(manhua degradado y manhwa limpio de control). Si la mejora se confirma,
publicar con esta configuración. Antes de 2A, el handoff directo del
bitmap visible sería la única optimización con margen grande, y solo
compensa si Edge se adopta.
