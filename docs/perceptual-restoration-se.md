# 3A.1 — Restauración perceptual SE

Base: v1.3.24 (`b69635f62bc06add90e9780654a50b6ad3597dc0`);
prototipo 3A (`63138dfa4a90690406d63332221b9a15ab94816a`).
Esta fase reutiliza [las mediciones de 3A](fast-restoration-se.md) y
[la decisión neuronal de 1C](model-benchmark-se.md). La opción sigue
siendo experimental, exclusiva de `.dev` y apagada por defecto. El
release conserva el código 63.

## Referencia y regiones

`1.webp`: **728 × 1030, 209 208 bytes**. RIFF WebP, un cuadro VP8 con
pérdida, RGB de 8 bits al decodificar, opaco y sin perfil ICC explícito
en el contenedor (solo chunk VP8). SHA-256:
`535302a18f03ad6c4070aaecf7223ce6c0d33583da59daf732dc925ad7e9feb1`.
Se leyó el original autorizado; no se usó la previsualización del chat.

Coordenadas `(x0,y0,x1,y1)` del raster nativo, borde derecho e inferior
excluidos. Solo se usan para evaluar; los filtros no conocen las regiones.

| Región | Coordenadas | Qué se observa en el original |
|---|---|---|
| A, texto superior | `(0,12,408,126)` | Diagonales pequeñas y contornos algo irregulares sobre fondo claro. |
| B, criaturas | `(15,129,405,275)`; `(482,110,721,272)` | Ojos y trazos curvos pequeños; transiciones de tonos cálidos. |
| C, alas y cuerpo | `(7,406,717,588)` | Contornos largos, plumas internas, sombras cálidas y transiciones estrechas. |
| D, ciudad | `(295,619,478,798)` | Muy alta densidad de tejados, calles y trazos; no equivale a ruido. |
| E, hielo y montaña | `(520,521,721,656)` | Gradiente azul y sombra suave junto a bordes fuertes. |
| F, globos inferiores | `(47,658,304,825)`; `(477,668,664,785)` | Separación entre letras finas sobre blanco y pequeñas irregularidades junto a trazos. |
| G, texto y título | `(56,934,633,985)` | Letras sobre color y diferente grosor de trazo. |

Se aprecian contornos borrosos y pequeñas irregularidades alrededor de
letras y líneas. El contenedor no permite determinar si proceden de JPEG
anterior, de WebP o de reescalados; tampoco prueba que la textura de la
ciudad deba borrarse. No se presupone una cuadrícula de compresión.

## Cribado y ruta experimental

Se reprodujo primero el filtro 3A sin modificar sobre el raster de esta
fuente: luminancia de cinco muestras, paso de suavizado con contraste
3–20 y ajuste máximo de tres niveles, seguido de realce de pendientes
con contraste 24–112 y ajuste máximo de cinco. El mismo ajuste RGB
mantiene diferencias de canal. Protege extremos de la ventana, pero
no distingue una discontinuidad débil de una línea débil legítima,
y el realce axial mezclado puede dejar casi intactos trazos diagonales.
La comparación de Android usa la función 3A original, no la reproducción
de escritorio.

1. **Edge:** realce sobre el eje de mayor gradiente, solo en pendientes
   intermedias, con límite de ±7 niveles y dentro de los extremos del eje.
   No suaviza; evita extremos, texturas con gradientes cruzados y zonas planas.
2. **Balanced:** antes de Edge, atenúa discontinuidades débiles que tienen
   un lado plano y muy poca variación transversal, hasta tres niveles.
   Es un candidato de laboratorio; no añade un selector.
3. **Escala útil:** interpolación bilineal de Bitmap a la anchura dibujada,
   seguida de Edge; se prueba también el orden 3A nativo → escala → Edge.
   Es un estudio de orden y tamaño de esas mismas operaciones, no un
   nuevo interpolador.

La opción `.dev` utiliza Edge a tamaño nativo. La clave experimental pasa
a `fast2-edge-native`; también permite decodificar el WebP VP8 simple
opaco/sRGB con el decoder de Android. Se mantiene la exclusión de WebP
extendido, perfiles especiales, alfa, HDR y animación. Se reutilizan los
límites, la cola y el escritor WebP90 de 3A. No se amplían segmentos para
la caché ni se modifica la presentación.

**Anime4K:** el código existente abre contexto EGL ES 3 y compila
programas. Usa `Clamp_Highlights` y `Restore_CNN_M` (Fast),
`Restore_CNN_VL` (High) y añade `Upscale_CNN_x2_VL` (Ultra).
Los shaders llevan aviso MIT de bloc97; los `Restore_CNN` son neuronales
y la ruta C++ termina con `glReadPixels`. No se ejecutó: no hay una
variante de restauración tradicional ligera demostrada en esa integración.
No se midió su tiempo de inicialización.

## Método

El fixture `ReaderEnhancementCompletionTest` lee la referencia solo del
directorio privado de caché de `.dev`, colocado por `run-as`. No se
incluye en assets, tests, Git o APK. El ensayo de kernels guarda PNG del
raster original y de cada filtro antes de compresión; guarda también
WebP90, WebP95 y WebP sin pérdida, y pasa A y el resultado 3A por el
escritor existente. El ensayo de lector usa la misma sesión de
diagnóstico de las fases anteriores y añade tres marcas de presentación:
evento `Saved` observado, inicio y fin de sustitución. Si el visor encuentra
antes el archivo en su comprobación, no se atribuye una espera a polling.

Las comparaciones se hacen a igual raster de salida y zoom. Los recortes
son secundarios. El CSV no contiene píxeles ni rutas al contenido; el ZIP
de resultados y la clave ciega están fuera del repositorio. Los cambios
medidos en valores de píxel son indicadores de modificación, no métricas
de calidad ni una reconstrucción de la referencia limpia.

## Resultados del filtro (tablet `.dev`)

Redmi Pad SE `xun`, Android 15, HyperOS `OS2.0.209.0.VMUMIXM`. `1.webp` a
728 × 1030 nativo; mediana de cuatro pasadas calientes `[mín.–máx.]`,
la primera pasada se excluye. El ancho dibujado medido en el visor
paginado fue **1200 px** (página completa, ajuste a ancho). El visor
informó 60 Hz efectivos durante estas pasadas.

| Variante | Interpolación | Suavizado | Nitidez | Total filtro | Cambio medio RGB frente a A |
|---|---:|---:|---:|---:|---:|
| A. Original | — | — | — | 0 ms | 0 |
| 3A (base) | — | 85,0 ms | 91,9 ms | **179,0 ms** [178,2–179,9] | 1,017 |
| Edge (nativo) | — | — | 124,2 ms | **126,4 ms** [126,3–127,2] | 0,865 |
| Balanced (nativo) | — | 121,1 ms | 124,1 ms | **247,4 ms** [247,1–248,8] | ≈ Edge (0,043 entre ambos) |
| Escala a 1200 + Edge | 20,2 ms | — | 329,5 ms | **356,1 ms** [354,7–356,5] | salida 1200 × 1696 |
| 3A + escala + Edge | 20,8 ms | 84,1 ms | 421,2 ms | **534,5 ms** [531,3–535,8] | salida 1200 × 1696 |

Decodificar el WebP costó 27,3 ms. Edge cabe en el presupuesto rápido,
Balanced y escala + Edge en el equilibrado, y la combinación con escala
en el intenso. Balanced apenas difiere de Edge en esta página (0,043
niveles): su suavizado selectivo casi no encuentra discontinuidades que
cumplan sus condiciones, por lo que su coste extra no se justifica.

**Observación visual del agente (no es preferencia del usuario):** a
tamaño de lectura, Edge da trazos algo más definidos en los globos (F),
el texto superior (A) y los contornos del ave (C); en la ciudad (D)
sube el contraste local de tejados sin borrar textura, aunque también
acentúa algo de la irregularidad existente. En hielo (E) y degradados no
se observó banding ni cambio de color. La mejora es moderada; no
reconstruye letras ni detalle perdido. Escala + Edge se ve ligeramente
más nítido a 1200 px, pero almacena 2,85 veces más píxeles. 3A y
Balanced no se distinguen de Edge de forma útil. No se ejecutaron
modelos neuronales sobre `1.webp`: las referencias de 1C usan otras
fuentes y no son comparables píxel a píxel.

## Efecto de la codificación

Comparación de `A` original, `B` 3A sin codificar, `C` 3A publicado por la
caché WebP90 existente y `D` original pasado por la misma caché. `C` y `D`
son byte a byte idénticos a la salida WebP90 del codificador de Android
en el mismo ensayo.

| Cambio medio RGB (0–255) | Global | A texto | D ciudad | E hielo | F globos |
|---|---:|---:|---:|---:|---:|
| A→B, filtro 3A | 1,017 | 0,728 | 1,220 | 1,139 | 0,813 |
| A→D, solo recodificar WebP90 | 1,320 | 1,270 | 1,799 | 1,238 | 1,303 |
| B→C, recodificar 3A | 1,527 | 1,420 | 2,164 | 1,476 | 1,498 |
| A→Edge, filtro | 0,865 | 0,706 | 2,203 | 0,672 | 0,852 |
| Edge→WebP90 (caché) | 1,493 | 1,393 | 2,294 | 1,395 | 1,445 |
| Edge→WebP95 | 1,038 | 0,921 | 1,530 | 0,983 | 0,924 |
| Edge→WebP sin pérdida | 0 | 0 | 0 | 0 | 0 |

La recodificación WebP90 altera la página **más que el propio filtro**,
sobre todo en la ciudad: parte de la nitidez añadida se pierde y se suma
una segunda generación de pérdida. Coste medido sobre la salida de Edge
(mediana caliente): WebP90 244,0 ms / 263 386 B; WebP95 259,0 ms /
327 512 B; WebP sin pérdida 396,2 ms / 959 082 B; PNG 328,6 ms /
1 475 054 B. El original servido ocupa 209 208 B. WebP95 reduce la pérdida
casi a la mitad por +15 ms; sin pérdida la elimina a costa de 4,6× bytes
y +152 ms. La caché de producción no se modificó.

## Lector, presentación y estabilidad

Ruta Edge integrada (`fast2-edge-native`), cuatro pasadas calientes:

| Modo | Filtro | `STARTED`→procesado | WebP+flujo | `STARTED`→caché | Caché→dibujo | Original→mejorado | PSS |
|---|---:|---:|---:|---:|---:|---:|---:|
| Paginado 728×1030 | 128,6 ms | 166,5 ms | 254,5 ms | 425,5 ms | 431 ms | **836 ms** [818–852] | 307 MiB |
| Webtoon 728×1030 | 125,3 ms | 162 ms | 247 ms | 412,5 ms | 129,5 ms | **566,5 ms** [550–567] | 317 MiB |

En frío (primer uso en el proceso): 1351 ms paginado y 1082 ms Webtoon.
Estado térmico `NONE`, sin fallos, cancelaciones ni resultados obsoletos.

Trazas individuales del tramo caché→dibujo en paginado (medianas por
evento, no restas de agregados): `Saved` observado por el visor 2 ms;
del evento a la lectura 2 ms; lectura y validación 31,5 ms; asignación
1,5 ms; decodificación del visor hasta el inicio de la sustitución
99,5 ms; **transición de sustitución 294 ms** (constante
`PROCESSED_SWAP_DURATION_MS = 280`); fin de transición a dibujo 2 ms. No
hay espera por polling: el observador recibe el evento. El tiempo lo
dominan la animación deliberada y la decodificación del visor. En
Webtoon no hay esa transición (129,5 ms). No se modificó la presentación.

**Lote sostenido** con la receta Edge en el fixture sintético JPEG
600×900 (no `1.webp` repetida): 300,8 s, **201 páginas**, cadencia
≈1,5 s. Sin fallos, cancelaciones ni obsoletos; 201/201 mejoradas antes
de 1,5 s desde la asignación. Filtro p50 100,0 ms / p95 108,3 ms;
caché lista 209/218 ms; original→mejorado **569/602 ms**; PSS
325–389 MiB; térmico `NONE`; batería 36,3→36,4 °C, conectada. Las
primeras y últimas 20 calientes: filtro 98,4 → 103,7 ms y latencia
569 → 569 ms. Como en 3A, es una tanda bajo demanda: no mide cobertura
de precarga ni lectura prolongada real.

## Clasificación y decisión

**E, con componente C.** Edge es la configuración más simple que produce
una mejora observable sobre `1.webp` a coste rápido (126 ms en
728×1030, sin suavizado) y es la que queda en `.dev`. No se declara
preferida: falta la evaluación del usuario y otros manhuas. Además,
la recodificación WebP90 de la caché altera la imagen más que el filtro
y la transición de 280 ms domina la latencia paginada, por lo que el
beneficio visible queda limitado por almacenamiento y presentación.

No se mantiene un segundo modo: Balanced no aporta diferencia útil y la
variante con escala casi triplica coste y píxeles. No hay versión 64.

**Evaluación en la tablet sin ADB:** copia
`mihon-se-3a1-evidencia-local.zip` (en Descargas del ordenador, fuera de
Git) a la tablet y extrae `visual/ciega`. Abre `01.png` y `02.png` en la
Galería, a pantalla completa y con el mismo zoom; después los recortes
`region-*.png`. Anota cuál prefieres por región o «sin diferencia» antes
de abrir `visual/clave-ciega.txt`. Para lectura real, instala el APK
`.dev`, abre un capítulo local JPEG o WebP simple, activa
**Image enhancement** y selecciona **Fast Restoration (SE)**.

**Siguiente fase recomendada:** con confirmación del usuario, evaluar
3–5 manhuas reales más y, si la mejora se mantiene, adelantar 2B para
medir una caché con WebP95 o sin pérdida y una transición más corta o
sin animación para resultados rápidos. Mantener la IA solo selectiva.

## Verificación y archivos

- Código: `FastRestoration.kt` (receta Edge, clave `fast2-edge-native`),
  `TachiyomiImageDecoder.kt` (WebP VP8 simple), `EnhancementDiagnostics.kt`
  y `ReaderPageImageView.kt` (tres marcas de diagnóstico). Pruebas en
  `FastRestorationTest.kt` y `ReaderEnhancementCompletionTest.kt`.
- Tablet `.dev`: 4 ensayos con `1.webp` (paginado, kernels nativos,
  kernels a 1200 px, Webtoon) y 8 de validación: receta Edge, cancelación,
  aislamiento de caché, omisión PNG, zoom con perfil apagado y activo,
  caché corrupta y lote sostenido. Todos correctos. La referencia
  privada se borró de la caché de `.dev` al terminar; el release (código
  60 instalado) no se tocó.
- [CSV](perceptual-restoration-se.csv): 313 filas de kernels, códecs y
  páginas, sin píxeles ni rutas al contenido. Las imágenes de la página
  están solo en el ZIP local, fuera del repositorio.
- Gradle (JDK 21): `:app:assembleDebug`, `:app:assembleDebugAndroidTest`,
  `:app:compileReleaseKotlin` y 28 pruebas JVM con `-Pdist=local`, correctos.
  APK experimental `app/build/outputs/apk/debug/app-debug.apk`
  (`app.mihon.upscale.se.dev`), SHA-256
  `3f305aaa2bc17d17e549a44d04f6e93d20c48a7bec68988fcf8d1616340e9511`.
  No se generó release.
